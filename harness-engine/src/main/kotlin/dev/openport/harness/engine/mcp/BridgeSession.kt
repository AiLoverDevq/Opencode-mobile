package dev.openport.harness.engine.mcp

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Consentimento explícito por sessão para a ponte ChatGPT web → ferramentas do celular.
 * Sem [grant] com consentimento nada é executado; a sessão expira sozinha e pode ser revogada a qualquer momento.
 */
public class BridgeSession(private val clock: () -> Long = System::currentTimeMillis) {
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    @Volatile private var expiresAt: Long = 0

    /** Muda a cada autorização ou revogação; trabalho iniciado numa geração antiga não vale na seguinte. */
    @Volatile public var generation: Long = 0
        private set

    /** Autoriza uma nova sessão. Exige o "sim" explícito do usuário na tela e duração entre 1 e 60 min. */
    @Synchronized
    public fun grant(userConsented: Boolean, durationMs: Long) {
        require(userConsented) { "A sessão só começa com o consentimento explícito do usuário." }
        require(durationMs in MIN_DURATION_MS..MAX_DURATION_MS) { "Duração deve ficar entre 1 e 60 minutos." }
        generation++
        expiresAt = clock() + durationMs
    }

    public fun isActive(): Boolean = expiresAt > clock()

    public fun remainingMs(): Long = (expiresAt - clock()).coerceAtLeast(0)

    /** Revoga agora (botão, saída da tela, expiração ou erro de autenticação). Idempotente. */
    @Synchronized
    public fun revoke(reason: String) {
        val wasActive = expiresAt != 0L
        expiresAt = 0
        generation++
        if (wasActive) listeners.forEach { runCatching { it(reason) } }
    }

    /** Chamado uma vez por revogação: o app fecha o túnel e limpa aprovações "nesta sessão". */
    public fun onRevoke(listener: (String) -> Unit) {
        listeners += listener
    }

    public companion object {
        public const val MIN_DURATION_MS: Long = 60_000
        public const val MAX_DURATION_MS: Long = 60 * 60_000
    }
}
