package dev.openport.harness.engine

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Executor de ferramentas: validação → capacidade → deny fixo → política → handler → envelope/spill.
 * É o ponto que a UI e o loop usam; nenhum handler roda sem passar por aqui.
 */
public class HarnessToolHost(
    config: ToolHostConfig,
    approvals: ApprovalGateway,
    private val events: EngineEventSink = EngineEventSink.NONE,
    shell: ShellRunner? = null,
    fetcher: WebFetcher? = null,
    delegate: TaskDelegate? = null,
    /** Relógio para `durationMs` (injetável para roteiros determinísticos). */
    private val ticker: () -> Long = System::nanoTime,
) {
    private val stateDir: File = config.stateDir.absoluteFile.also { it.mkdirs() }
    private val capabilities: Set<EffectClass> = config.capabilities
    internal val workspace: Workspace = Workspace(config.workspaceRoot, listOf(stateDir))
    internal val registry: ToolRegistry = ToolRegistry()
    private val policy = PolicyEngine(config.mode, approvals, events, config.approvalTimeoutMs)
    private val spill = OutputSpill(stateDir, config.maxModelOutputChars)

    /** Último hash conhecido de cada arquivo (leitura ou escrita própria): base do `expectedHash`. */
    internal val knownHashes: ConcurrentHashMap<String, String> = ConcurrentHashMap()
    internal val writeLock: Any = Any()

    init {
        BuiltinTools(this, workspace, spill, stateDir, config.shellTimeoutMs, shell, fetcher, delegate).registerAll(registry)
    }

    /** Chamado a cada decisão do usuário (o RunKernel registra no SQLite). */
    public var approvalListener: ((ApprovalRequest, ApprovalDecision) -> Unit)?
        get() = policy.decisionListener
        set(value) { policy.decisionListener = value }

    public fun spec(name: String): ToolSpec? = registry[name]

    /** Hash atual de um arquivo do workspace (ou "absent"); usado ao reconciliar efeitos sem recibo. */
    public fun currentHash(path: String): String = workspace.hash(path)

    /** Caminho relativo normalizado (o mesmo usado pela política). */
    public fun workspaceKey(path: String): String = workspace.key(path)

    public var mode: PermissionMode
        get() = policy.mode
        set(value) { policy.mode = value }

    /** Ferramentas oferecidas ao modelo: só as com capacidade ligada e dependência presente. */
    public fun definitions(): List<ToolDefinition> = registry.all().filter { it.effect in capabilities }.map { it.definition() }

    public fun closeSession() {
        policy.closeSession()
        knownHashes.clear()
    }

    public fun execute(call: ToolCall, cancel: CancellationSignal = CancellationSignal()): ToolResult {
        val started = ticker()
        fun done(
            status: ToolStatus, output: String, code: String? = null, exit: Int? = null, shaped: Boolean = true,
        ): ToolResult {
            val s = if (shaped) spill.shape(call.id, output) else OutputSpill.Shaped(output, false, null)
            val result = ToolResult(
                callId = call.id, tool = call.name, status = status, output = s.text, exitCode = exit,
                durationMs = (ticker() - started) / 1_000_000, truncated = s.truncated, ref = s.ref, errorCode = code,
            )
            runCatching { events.emit(EngineEvent.ToolFinished(result)) }
            return result
        }

        val spec = registry[call.name]
            ?: return done(ToolStatus.ERROR, "Ferramenta desconhecida: ${call.name}", "unknown_tool")
        if (spec.effect !in capabilities) {
            return done(ToolStatus.DENIED, "A ferramenta ${spec.name} (${spec.effect.wire}) não está habilitada neste agente.", "capability_disabled")
        }
        val args = try {
            Json.parse(call.argumentsJson.ifBlank { "{}" }) as? JsonValue.Obj
                ?: return done(ToolStatus.ERROR, "Argumentos devem ser um objeto JSON.", "invalid_arguments")
        } catch (e: JsonParseException) {
            return done(ToolStatus.ERROR, "JSON inválido: ${e.message}", "invalid_arguments")
        }
        val errors = spec.schema.validate(args)
        if (errors.isNotEmpty()) return done(ToolStatus.ERROR, "Argumentos inválidos:\n" + errors.joinToString("\n"), "invalid_arguments")
        if (cancel.isCancelled) return done(ToolStatus.CANCELLED, "Cancelado antes de executar.", "cancelled")

        val invocation = try {
            spec.prepare(args)
        } catch (e: PolicyViolation) {
            emitPolicy(call, "deny", e.code)
            return done(ToolStatus.DENIED, e.message ?: "Negado pela política.", e.code)
        } catch (e: VersionConflict) {
            return done(ToolStatus.ERROR, e.message ?: "Conflito de versão.", "conflict")
        } catch (e: ToolFailure) {
            return done(ToolStatus.ERROR, e.message ?: "Falha.", e.code)
        } catch (e: Exception) {
            return done(ToolStatus.ERROR, "${e.javaClass.simpleName}: ${e.message}", "tool_failed")
        }
        runCatching { events.emit(EngineEvent.ToolStarted(call, spec.effect, invocation.summary)) }

        val hash = argsHash(spec.name, args)
        when (val outcome = policy.evaluate(call, spec, invocation, hash)) {
            is PolicyOutcome.Deny -> {
                emitPolicy(call, "deny", outcome.code)
                return done(ToolStatus.DENIED, outcome.reason, outcome.code)
            }
            is PolicyOutcome.Allow -> emitPolicy(call, "allow", outcome.reason)
        }
        if (cancel.isCancelled) return done(ToolStatus.CANCELLED, "Cancelado antes de executar.", "cancelled")

        return try {
            registry.handlerInvocations.incrementAndGet()
            val out = invocation.run(ExecutionContext(call.id, cancel))
            done(out.status, out.output, out.errorCode, out.exitCode)
        } catch (e: PolicyViolation) {
            done(ToolStatus.DENIED, e.message ?: "Negado pela política.", e.code)
        } catch (e: VersionConflict) {
            done(ToolStatus.ERROR, e.message ?: "Conflito de versão.", "conflict")
        } catch (e: ToolFailure) {
            done(ToolStatus.ERROR, e.message ?: "Falha.", e.code)
        } catch (e: IOException) {
            done(ToolStatus.ERROR, e.message ?: "Erro de E/S.", "io_error")
        } catch (e: Exception) {
            done(ToolStatus.ERROR, "${e.javaClass.simpleName}: ${e.message}", "tool_failed")
        }
    }

    private fun emitPolicy(call: ToolCall, outcome: String, reason: String) {
        runCatching { events.emit(EngineEvent.PolicyDecided(call.id, call.name, outcome, reason)) }
    }

    public companion object {
        /** sha256(ferramenta + "\n" + argumentos em JSON canônico). */
        public fun argsHash(tool: String, args: JsonValue): String =
            Workspace.sha256(tool + "\n" + Json.write(args, sortKeys = true))

        public fun argsHash(call: ToolCall): String =
            runCatching { argsHash(call.name, Json.parse(call.argumentsJson.ifBlank { "{}" })) }
                .getOrElse { Workspace.sha256(call.name + "\n" + call.argumentsJson) }
    }
}

/** Falha esperada de ferramenta com código estável (ex.: edit sem correspondência). */
public class ToolFailure(public val code: String, message: String) : Exception(message)
