package dev.openport.harness.engine

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Contrato público do motor para a UI (Compose) e para o loop do agente.
 * Tudo aqui é bloqueante: chame fora da main thread.
 */

/** Modos de permissão (ideia do Claude Code). Não existe modo "pular tudo". */
public enum class PermissionMode {
    /** Só leitura e plano: nenhum efeito de escrita, shell ou rede é executado. */
    PLAN,
    /** Padrão: leitura livre; escrita, shell e rede pedem aprovação. */
    ASK,
    /** Edições no workspace sem perguntar; shell e rede continuam pedindo. */
    ACCEPT_EDITS,
}

/** Classe de efeito de cada ferramenta: é ela que a política avalia, não o nome. */
public enum class EffectClass(public val wire: String) {
    READ("leitura"),
    PLAN_STATE("plano"),
    WORKSPACE_WRITE("escrita-workspace"),
    SHELL("shell"),
    NETWORK("rede"),
    DELEGATION("delegacao"),
}

public enum class ToolStatus(public val wire: String) {
    OK("ok"), ERROR("erro"), DENIED("negado"), CANCELLED("cancelado"), TIMEOUT("timeout"),
}

public data class ToolCall(val id: String, val name: String, val argumentsJson: String)

/** Envelope único de resultado (sem mais "Erro: …" em texto livre). */
public data class ToolResult(
    val callId: String,
    val tool: String,
    val status: ToolStatus,
    val output: String,
    val exitCode: Int? = null,
    val durationMs: Long = 0,
    val truncated: Boolean = false,
    /** Referência para a saída completa quando ela foi desviada para arquivo (`read` com `ref`). */
    val ref: String? = null,
    /** Código estável de erro/negação: invalid_arguments, conflict, outside_workspace, denied_before... */
    val errorCode: String? = null,
) {
    public fun toModelJson(): String = Json.write(
        Json.obj(
            "id" to callId,
            "tool" to tool,
            "status" to status.wire,
            "output" to output,
            "exit" to exitCode,
            "durationMs" to durationMs,
            "truncated" to truncated,
            "ref" to ref,
            "error" to errorCode,
        ),
    )
}

public data class ToolDefinition(
    val name: String,
    val description: String,
    val effect: EffectClass,
    val parametersSchemaJson: String,
)

public data class ApprovalRequest(
    val callId: String,
    val tool: String,
    val effect: EffectClass,
    val title: String,
    val detail: String,
    /** sha256(ferramenta + argumentos canônicos): a aprovação vale só para estes argumentos. */
    val argsHash: String,
)

public enum class ApprovalDecision { DENY, ALLOW_ONCE, ALLOW_SESSION }

/**
 * Implementado pela UI. Fechar o diálogo ou não responder deve resultar em [ApprovalDecision.DENY].
 * O motor também impõe [ToolHostConfig.approvalTimeoutMs] e trata exceção como negação.
 */
public fun interface ApprovalGateway {
    public fun request(request: ApprovalRequest): ApprovalDecision
}

public sealed interface EngineEvent {
    public data class ToolStarted(val call: ToolCall, val effect: EffectClass, val summary: String) : EngineEvent
    /** outcome: "allow", "allow_session", "ask", "deny". */
    public data class PolicyDecided(val callId: String, val tool: String, val outcome: String, val reason: String) : EngineEvent
    /** O motor desistiu de esperar a aprovação (contou como negação): a UI deve fechar o diálogo. */
    public data class ApprovalTimedOut(val callId: String) : EngineEvent
    public data class ToolFinished(val result: ToolResult) : EngineEvent
    public data class Status(val text: String) : EngineEvent
    /** Fim de uma execução com estado tipado, texto distinto por estado, uso e relatório. */
    public data class RunFinished(
        val runId: String,
        val state: String,
        val label: String,
        val reason: String?,
        val runUsage: Usage,
        val sessionUsage: Usage,
        val report: String,
    ) : EngineEvent
}

public fun interface EngineEventSink {
    public fun emit(event: EngineEvent)

    public companion object {
        public val NONE: EngineEventSink = EngineEventSink { }
    }
}

/** Cancelamento cooperativo; ouvintes são chamados uma vez. */
public class CancellationSignal {
    private val cancelled = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    public val isCancelled: Boolean get() = cancelled.get()

    public fun cancel() {
        if (cancelled.compareAndSet(false, true)) listeners.forEach { runCatching(it) }
    }

    /** Registra [listener]; se já estiver cancelado, chama na hora. */
    public fun onCancel(listener: () -> Unit) {
        listeners += listener
        if (isCancelled && listeners.remove(listener)) runCatching(listener)
    }
}

public data class ShellOutcome(
    val exitCode: Int?,
    val output: String,
    val timedOut: Boolean = false,
    val cancelled: Boolean = false,
)

/** O app fornece a implementação Android/PRoot. PRoot não é fronteira de segurança. */
public fun interface ShellRunner {
    public fun run(command: String, workingDir: File, timeoutMs: Long, cancel: CancellationSignal): ShellOutcome
}

public fun interface WebFetcher {
    public fun fetch(url: String): String
}

/** Delegação para subagente (ex.: Explore). O filho deve usar um host com `capabilities = setOf(READ)`. */
public fun interface TaskDelegate {
    public fun run(description: String, prompt: String, cancel: CancellationSignal): String
}

public data class ToolHostConfig(
    val workspaceRoot: File,
    /** Estado privado do motor (spill, plano). Fica fora do alcance das ferramentas de arquivo. */
    val stateDir: File,
    val mode: PermissionMode = PermissionMode.ASK,
    val capabilities: Set<EffectClass> = DEFAULT_CAPABILITIES,
    val approvalTimeoutMs: Long = 120_000,
    val shellTimeoutMs: Long = 90_000,
    /** Máximo de caracteres que o modelo recebe por resultado; o resto vai para spill com `ref`. */
    val maxModelOutputChars: Int = 32_000,
) {
    public companion object {
        /** Restrito por padrão: shell, rede e delegação só quando a UI ligar explicitamente. */
        public val DEFAULT_CAPABILITIES: Set<EffectClass> =
            setOf(EffectClass.READ, EffectClass.PLAN_STATE, EffectClass.WORKSPACE_WRITE)
        public val READ_ONLY: Set<EffectClass> = setOf(EffectClass.READ)
    }
}
