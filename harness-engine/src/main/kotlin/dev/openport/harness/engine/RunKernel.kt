package dev.openport.harness.engine

import java.util.UUID

/** Estado final de uma execução. A F3 acrescenta parcial e limite de orçamento, com evidência. */
public enum class RunState(public val wire: String) {
    COMPLETED("concluido"),
    CANCELLED("cancelado"),
    FAILED("falhou"),
    TURN_LIMIT("limite_rodadas"),
    PROVIDER_ERROR("erro_provedor"),
    /** Execução encontrada "rodando" ao reabrir: o processo morreu no meio. */
    INTERRUPTED("interrompido"),
}

public data class RunOutcome(val runId: String, val state: RunState, val text: String, val reason: String? = null)

/** Pontos onde o injetor de falhas pode simular a morte do processo (testes F2). */
public enum class FaultPoint { BEFORE_INTENT, AFTER_INTENT, AFTER_START, AFTER_EFFECT, AFTER_RESULT, AFTER_RESPONSE }

public fun interface FaultInjector {
    public fun at(point: FaultPoint, callId: String?)

    public companion object {
        public val NONE: FaultInjector = FaultInjector { _, _ -> }
    }
}

/** O que a reconciliação fez com um efeito sem recibo. */
public data class Reconciliation(val callId: String, val tool: String, val action: String, val detail: String)

public data class KernelLimits(val maxTurns: Int = 32, val maxCallsPerResponse: Int = 12, val maxHistoryChars: Int = 600_000)

/**
 * Loop do agente como máquina de estados persistida (motivo de parada do Claude Code + flush por
 * mensagem do Hermes). Nunca desfaz o histórico: cancelar ou falhar mantém os efeitos já registrados.
 */
public class RunKernel(
    private val store: EventStore,
    public val sessionId: String,
    private val host: HarnessToolHost,
    private val model: ModelClient,
    private val system: String,
    private val events: EngineEventSink = EngineEventSink.NONE,
    private val limits: KernelLimits = KernelLimits(),
    private val faults: FaultInjector = FaultInjector.NONE,
    private val newRunId: () -> String = { "run-" + UUID.randomUUID().toString() },
) {
    init {
        store.ensureSession(sessionId)
        host.approvalListener = { req, decision -> store.recordApproval(sessionId, req.callId, req.tool, req.argsHash, decision.name) }
    }

    public fun history(): List<ChatMessage> = store.history(sessionId)

    /**
     * Chame ao abrir a sessão (antes de um novo pedido). Fecha execuções interrompidas e decide cada
     * efeito sem recibo: leituras são refeitas; escrita, shell, rede e delegação viram "resultado
     * desconhecido" e **nunca** são repetidas sozinhas.
     */
    public fun reconcile(): List<Reconciliation> {
        val actions = ArrayList<Reconciliation>()
        val history = store.history(sessionId)
        val answered = history.filter { it.role == Role.TOOL }.mapNotNull { it.toolCallId }.toSet()
        for (run in store.runningRuns(sessionId)) {
            val calls = history.filter { it.role == Role.ASSISTANT }.flatMap { it.toolCalls }.filter { it.id !in answered }
            val runCalls = calls.filter { store.effect(sessionId, it.id)?.runId == run.id || store.effect(sessionId, it.id) == null }
            for (call in runCalls) {
                val record = store.effect(sessionId, call.id)
                val spec = host.spec(call.name)
                val readOnly = spec != null && (spec.effect == EffectClass.READ)
                if (readOnly) {
                    if (record == null) store.recordIntent(sessionId, run.id, call, spec!!.effect, HarnessToolHost.argsHash(call))
                    val result = host.execute(call)
                    store.recordResult(sessionId, run.id, result)
                    actions += Reconciliation(call.id, call.name, "repetido", "leitura refeita automaticamente")
                } else if (record == null) {
                    if (spec != null) store.recordIntent(sessionId, run.id, call, spec.effect, HarnessToolHost.argsHash(call))
                    store.recordResult(sessionId, run.id, ToolResult(call.id, call.name, ToolStatus.CANCELLED,
                        "Não executado: o app foi encerrado antes de iniciar esta chamada.", errorCode = "not_started"))
                    actions += Reconciliation(call.id, call.name, "nao_iniciado", "nunca começou; nada a repetir")
                } else {
                    val detail = unknownDetail(call)
                    store.recordResult(sessionId, run.id, ToolResult(call.id, call.name, ToolStatus.ERROR, detail, errorCode = "unknown_outcome"))
                    actions += Reconciliation(call.id, call.name, "desconhecido", detail)
                    emit(EngineEvent.Status("Resultado desconhecido: ${call.name} ${summarize(call.argumentsJson)}. Não foi repetido."))
                }
            }
            store.finishRun(run.id, sessionId, RunState.INTERRUPTED.wire, "process_death")
        }
        // Recibos órfãos fora de runs abertas (ex.: run fechada mas efeito sem done) também ficam desconhecidos.
        for (pending in store.pendingEffects(sessionId)) {
            val call = ToolCall(pending.callId, pending.tool, pending.argumentsJson)
            store.recordResult(sessionId, pending.runId, ToolResult(call.id, call.name, ToolStatus.ERROR, unknownDetail(call), errorCode = "unknown_outcome"))
            actions += Reconciliation(call.id, call.name, "desconhecido", "efeito sem recibo")
        }
        return actions
    }

    private fun unknownDetail(call: ToolCall): String {
        val path = (runCatching { Json.parse(call.argumentsJson) }.getOrNull() as? JsonValue.Obj)?.string("path")
        val hash = path?.let { runCatching { host.currentHash(it) }.getOrNull() }
        return "Resultado desconhecido: o app foi encerrado durante ${call.name} ${summarize(call.argumentsJson)}. " +
            "O efeito pode ou não ter acontecido e NÃO foi repetido automaticamente. " +
            (if (hash != null) "Hash atual de '$path': $hash. " else "") +
            "Verifique o estado antes de tentar de novo; uma nova tentativa passa pela aprovação outra vez."
    }

    public fun run(request: String, cancel: CancellationSignal = CancellationSignal()): RunOutcome {
        val runId = newRunId()
        store.transaction {
            store.startRun(runId, sessionId, request)
            store.appendMessage(sessionId, runId, ChatMessage.user(request))
        }
        fun finish(state: RunState, text: String, reason: String? = null): RunOutcome {
            store.finishRun(runId, sessionId, state.wire, reason)
            emit(EngineEvent.Status("Fim: ${state.wire}" + (reason?.let { " ($it)" } ?: "")))
            return RunOutcome(runId, state, text, reason)
        }

        var lastText = ""
        for (turn in 1..limits.maxTurns) {
            if (cancel.isCancelled) return finish(RunState.CANCELLED, lastText, "cancelado pelo usuário")
            val history = store.history(sessionId)
            if (history.sumOf { (it.content?.length ?: 0) + it.toolCalls.sumOf { c -> c.argumentsJson.length } } > limits.maxHistoryChars) {
                return finish(RunState.FAILED, lastText, "contexto_extenso")
            }
            emit(EngineEvent.Status("Analisando · rodada $turn/${limits.maxTurns}"))
            val reply = try {
                model.next(system, history, host.definitions(), cancel)
            } catch (e: Exception) {
                if (cancel.isCancelled) return finish(RunState.CANCELLED, lastText, "cancelado pelo usuário")
                return finish(RunState.PROVIDER_ERROR, lastText, "${e.javaClass.simpleName}: ${e.message}")
            }
            val calls = normalizeIds(reply.toolCalls, runId, turn)
            val message = ChatMessage.assistant(reply.content, calls)
            store.appendMessage(sessionId, runId, message)
            faults.at(FaultPoint.AFTER_RESPONSE, null)
            lastText = reply.content.orEmpty()
            if (lastText.isNotEmpty()) emit(EngineEvent.Status("Assistente: $lastText"))
            if (calls.isEmpty()) return finish(RunState.COMPLETED, lastText)
            if (calls.size > limits.maxCallsPerResponse) {
                calls.forEach { recordUnexecuted(runId, it, "Resposta excedeu o limite de ${limits.maxCallsPerResponse} ferramentas; nada executado.") }
                return finish(RunState.FAILED, lastText, "limite_chamadas")
            }
            for ((index, call) in calls.withIndex()) {
                if (cancel.isCancelled) {
                    calls.drop(index).forEach { recordUnexecuted(runId, it, "Cancelado antes de executar.", ToolStatus.CANCELLED) }
                    return finish(RunState.CANCELLED, lastText, "cancelado pelo usuário")
                }
                emit(EngineEvent.Status("Executando ${call.name} · ferramenta ${index + 1}/${calls.size}"))
                val spec = host.spec(call.name)
                faults.at(FaultPoint.BEFORE_INTENT, call.id)
                store.recordIntent(sessionId, runId, call, spec?.effect ?: EffectClass.READ, HarnessToolHost.argsHash(call))
                faults.at(FaultPoint.AFTER_INTENT, call.id)
                store.recordStarted(sessionId, runId, call.id)
                faults.at(FaultPoint.AFTER_START, call.id)
                val result = host.execute(call, cancel)
                faults.at(FaultPoint.AFTER_EFFECT, call.id)
                store.recordResult(sessionId, runId, result)
                faults.at(FaultPoint.AFTER_RESULT, call.id)
                if (result.status == ToolStatus.CANCELLED || cancel.isCancelled) {
                    calls.drop(index + 1).forEach { recordUnexecuted(runId, it, "Cancelado antes de executar.", ToolStatus.CANCELLED) }
                    return finish(RunState.CANCELLED, lastText, "cancelado pelo usuário")
                }
            }
        }
        return finish(RunState.TURN_LIMIT, lastText, "limite de ${limits.maxTurns} rodadas")
    }

    /** IDs vazios ou repetidos (ex.: Gemini `call_0` em toda rodada) viram IDs únicos gerados pelo motor. */
    private fun normalizeIds(calls: List<ToolCall>, runId: String, turn: Int): List<ToolCall> {
        val seen = HashSet<String>()
        return calls.mapIndexed { i, call ->
            val ok = call.id.isNotBlank() && call.id.length <= 128 && seen.add(call.id) && store.effect(sessionId, call.id) == null &&
                !historyHasCall(call.id)
            if (ok) call else call.copy(id = "${runId.takeLast(12)}-$turn-$i").also { seen.add(it.id) }
        }
    }

    private fun historyHasCall(id: String): Boolean =
        store.history(sessionId).any { m -> m.toolCallId == id || m.toolCalls.any { it.id == id } }

    /** Chamada que nunca vai rodar: registra resultado para manter os pares chamada/resultado coerentes. */
    private fun recordUnexecuted(runId: String, call: ToolCall, text: String, status: ToolStatus = ToolStatus.ERROR) {
        val spec = host.spec(call.name)
        store.transaction {
            store.recordIntent(sessionId, runId, call, spec?.effect ?: EffectClass.READ, HarnessToolHost.argsHash(call))
            store.recordResult(
                sessionId, runId,
                ToolResult(call.id, call.name, status, text, errorCode = if (status == ToolStatus.CANCELLED) "cancelled" else "not_executed"),
            )
        }
    }

    private fun emit(event: EngineEvent) {
        runCatching { events.emit(event) }
    }

    private fun summarize(args: String): String = if (args.length <= 160) args else args.take(160) + "…"
}
