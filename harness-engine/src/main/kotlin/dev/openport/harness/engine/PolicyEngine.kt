package dev.openport.harness.engine

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

public sealed interface PolicyOutcome {
    public data class Allow(val reason: String) : PolicyOutcome
    public data class Deny(val code: String, val reason: String) : PolicyOutcome
}

/**
 * Ponto único de decisão para TODAS as ferramentas.
 * Ordem (precedência do Claude Code, "deny vence sempre"): deny fixo → negado antes → modo →
 * aprovação de sessão → pergunta ao usuário. Aprovação ligada ao hash dos argumentos.
 *
 * Limite declarado (Hermes SECURITY.md): só o isolamento do SO é fronteira. A regra "negado antes"
 * para shell é heurística; PRoot não é sandbox.
 */
public class PolicyEngine(
    @Volatile public var mode: PermissionMode,
    private val approvals: ApprovalGateway,
    private val events: EngineEventSink,
    private val approvalTimeoutMs: Long,
    private val confirmReads: Boolean = false,
) {
    private val sessionGrants = ConcurrentHashMap.newKeySet<String>()
    private val deniedHashes = ConcurrentHashMap.newKeySet<String>()
    private val deniedTargets = ConcurrentHashMap.newKeySet<String>()
    private val askLock = ReentrantLock(true)
    private val executor = Executors.newCachedThreadPool(DaemonFactory)

    public fun evaluate(call: ToolCall, spec: ToolSpec, invocation: ToolInvocation, argsHash: String): PolicyOutcome {
        val effect = spec.effect
        // 1. Mesmo efeito negado antes (por esta ou por outra ferramenta).
        if (argsHash in deniedHashes) return PolicyOutcome.Deny("denied_before", "O usuário já negou esta mesma chamada nesta sessão.")
        invocation.writeTargets.firstOrNull { it in deniedTargets }?.let {
            return PolicyOutcome.Deny("denied_before", "O usuário negou antes a alteração de '$it'; não tente por outro caminho.")
        }
        invocation.command?.let { cmd ->
            deniedTargets.firstOrNull { shellMayMutate(cmd, it) }?.let {
                return PolicyOutcome.Deny("denied_before", "O comando parece alterar '$it', cuja alteração foi negada (heurística).")
            }
        }
        // 2. Modo.
        val readOnly = effect == EffectClass.READ || effect == EffectClass.PLAN_STATE
        if (readOnly && !confirmReads) return PolicyOutcome.Allow("leitura")
        if (!readOnly) {
            if (mode == PermissionMode.PLAN) return PolicyOutcome.Deny("plan_mode", "Modo plano: nenhum efeito de ${effect.wire} é executado.")
            if (effect == EffectClass.DELEGATION && !confirmReads) return PolicyOutcome.Allow("delegacao_somente_leitura")
            if (mode == PermissionMode.ACCEPT_EDITS && effect == EffectClass.WORKSPACE_WRITE && !confirmReads) {
                return PolicyOutcome.Allow("modo_aceitar_edicoes")
            }
        }
        // 3. Aprovação de sessão para exatamente estes argumentos.
        if (argsHash in sessionGrants) return PolicyOutcome.Allow("aprovado_nesta_sessao")
        // 4. Pergunta ao usuário (falha fechada).
        val decision = ask(ApprovalRequest(call.id, spec.name, effect, invocation.title, invocation.detail, argsHash))
        return when (decision) {
            ApprovalDecision.ALLOW_ONCE -> PolicyOutcome.Allow("aprovado_uma_vez")
            ApprovalDecision.ALLOW_SESSION -> { sessionGrants += argsHash; PolicyOutcome.Allow("aprovado_nesta_sessao") }
            ApprovalDecision.DENY -> {
                deniedHashes += argsHash
                deniedTargets += invocation.writeTargets
                PolicyOutcome.Deny("user_denied", "O usuário negou. Não repita nem contorne; explique e pergunte o que fazer.")
            }
        }
    }

    private fun ask(request: ApprovalRequest): ApprovalDecision = askLock.withLock {
        val future = executor.submit<ApprovalDecision> { approvals.request(request) }
        try {
            future.get(approvalTimeoutMs, TimeUnit.MILLISECONDS) ?: ApprovalDecision.DENY
        } catch (_: TimeoutException) {
            future.cancel(true)
            runCatching { events.emit(EngineEvent.ApprovalTimedOut(request.callId)) }
            ApprovalDecision.DENY
        } catch (_: ExecutionException) {
            ApprovalDecision.DENY
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            ApprovalDecision.DENY
        }
    }

    /** Fim da sessão: aprovações "nesta sessão" e negações memorizadas expiram. */
    public fun closeSession() {
        sessionGrants.clear()
        deniedHashes.clear()
        deniedTargets.clear()
    }

    public companion object {
        private val MUTATORS = Regex(
            """(>|\btee\b|\bsed\b|\brm\b|\bmv\b|\bcp\b|\bdd\b|\btruncate\b|\binstall\b|\bln\b|\bchmod\b|\bchown\b|""" +
                """\bperl\b|\bpython3?\b|\bnode\b|\bruby\b|\bawk\b|\bed\b|\bvi\b|\bvim\b|\bpatch\b|\bgit\b|\btouch\b|\bunzip\b|\btar\b)""",
        )

        /** Heurística: o comando cita o caminho e tem algum construtor de escrita. */
        public fun shellMayMutate(command: String, target: String): Boolean {
            val name = target.substringAfterLast('/')
            val mentions = command.contains(target) || (name.length >= 3 && command.contains(name))
            return mentions && MUTATORS.containsMatchIn(command)
        }

        private object DaemonFactory : ThreadFactory {
            override fun newThread(r: Runnable): Thread = Thread(r, "harness-approval").apply { isDaemon = true }
        }
    }
}
