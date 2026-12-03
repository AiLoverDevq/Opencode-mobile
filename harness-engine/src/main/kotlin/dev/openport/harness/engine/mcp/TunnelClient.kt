package dev.openport.harness.engine.mcp

import dev.openport.harness.engine.CancellationSignal
import dev.openport.harness.engine.Json
import dev.openport.harness.engine.JsonParseException
import dev.openport.harness.engine.JsonValue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Resposta HTTP mínima usada pelo cliente do túnel (e falsificada nos testes). */
public class HttpReply(public val code: Int, public val body: String = "", public val headers: Map<String, List<String>> = emptyMap())

/** Transporte HTTPS do túnel. Implementações nunca registram cabeçalhos (contêm a chave). */
public fun interface TunnelHttp {
    public fun exchange(method: String, url: String, headers: Map<String, String>, body: String?, readTimeoutMs: Int): HttpReply
}

/**
 * Identidade do túnel criada pelo usuário em platform.openai.com/settings/organization/tunnels.
 * A chave de runtime (permissão Tunnels Read + Use) fica só no aparelho; [toString] nunca a mostra.
 */
public class TunnelConfig(public val tunnelId: String, private val apiKey: String, public val clientVersion: String) {
    init {
        require(isValidTunnelId(tunnelId)) { "tunnel_id inválido: use o formato tunnel_ seguido de 32 letras minúsculas ou dígitos." }
        require(apiKey.isNotBlank() && apiKey.none { it.isWhitespace() || it.code < 0x21 }) { "Chave de runtime ausente ou inválida." }
    }

    internal fun authorization(): String = "Bearer $apiKey"

    override fun toString(): String = "TunnelConfig(tunnelId=$tunnelId, apiKey=***)"

    public companion object {
        /** Único destino aceito: o plano de controle oficial, sempre HTTPS. Sem URL configurável. */
        public const val CONTROL_PLANE: String = "https://api.openai.com"
        private val TUNNEL_ID = Regex("^tunnel_(?:[a-z0-9]{4}_)?[a-z0-9]{32}$")

        public fun isValidTunnelId(value: String): Boolean = TUNNEL_ID.matches(value)
    }
}

public sealed interface TunnelState {
    public data object Connecting : TunnelState
    public data object Online : TunnelState
    public data class Retrying(val reason: String, val delayMs: Long) : TunnelState
    /** Fim definitivo; [reason] é texto para o usuário, sem segredos. */
    public data class Stopped(val reason: String, val authProblem: Boolean = false) : TunnelState
}

/**
 * Cliente do Secure MCP Tunnel conforme o protocolo publicado em openai/tunnel-client (docs/protocol.md):
 * long-poll `GET /v1/tunnels/{id}/poll`, encaminha cada JSON-RPC ao [server] em processo e devolve o
 * resultado em `POST /v1/tunnels/{id}/response`. Só conexões de saída; nenhuma porta é aberta no celular.
 */
public class TunnelClient(
    private val config: TunnelConfig,
    private val server: (JsonValue) -> JsonValue.Obj?,
    private val http: TunnelHttp = JvmTunnelHttp(),
    private val onState: (TunnelState) -> Unit = {},
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val nanoTime: () -> Long = System::nanoTime,
    workers: Int = 3,
) {
    private val base = "${TunnelConfig.CONTROL_PLANE}/v1/tunnels/${config.tunnelId}"
    private val instanceId = UUID.randomUUID().toString()
    private val executor: ExecutorService = Executors.newFixedThreadPool(workers, Daemon)
    private var failures = 0

    /** Confere chave e tunnel_id antes do primeiro poll, para dar um erro claro na tela. */
    public fun checkTunnel(): TunnelState {
        val reply = try {
            http.exchange("GET", base, headers(), null, CONNECT_TIMEOUT_MS)
        } catch (e: IOException) {
            return TunnelState.Retrying("Sem conexão com api.openai.com (${e.javaClass.simpleName}).", 0)
        }
        return when (reply.code) {
            in 200..299 -> TunnelState.Online
            401, 403 -> TunnelState.Stopped("A chave não tem acesso a este túnel (precisa de Tunnels Read + Use na organização do túnel).", authProblem = true)
            404 -> TunnelState.Stopped("tunnel_id não encontrado nesta organização.")
            else -> TunnelState.Retrying("Plano de controle respondeu HTTP ${reply.code}.", 0)
        }
    }

    /** Loop até [stop] ser cancelado ou [keepRunning] ficar falso (sessão expirada/revogada). */
    public fun run(stop: CancellationSignal, keepRunning: () -> Boolean) {
        onState(TunnelState.Connecting)
        try {
            while (!stop.isCancelled && keepRunning()) {
                if (!pollOnce(keepRunning)) return
            }
            onState(TunnelState.Stopped("Sessão encerrada."))
        } finally {
            executor.shutdown()
        }
    }

    /** Um ciclo de poll. Devolve `false` quando o túnel deve parar (erro de autenticação ou túnel inexistente). */
    public fun pollOnce(keepRunning: () -> Boolean = { true }): Boolean {
        val reply = try {
            http.exchange("GET", "$base/poll?limit=$POLL_LIMIT&timeout_ms=$POLL_TIMEOUT_MS", headers(), null, POLL_TIMEOUT_MS + 15_000)
        } catch (e: IOException) {
            return backoff("Sem conexão (${e.javaClass.simpleName}).", null)
        }
        val receivedAt = nanoTime()
        when (reply.code) {
            204 -> { failures = 0; onState(TunnelState.Online); return true }
            200 -> Unit
            401, 403 -> {
                onState(TunnelState.Stopped("A chave foi recusada pelo túnel (HTTP ${reply.code}). Confira Tunnels Read + Use.", authProblem = true))
                return false
            }
            404 -> { onState(TunnelState.Stopped("tunnel_id não encontrado (HTTP 404).")); return false }
            429, in 500..599 -> return backoff("Plano de controle ocupado (HTTP ${reply.code}).", retryAfter(reply))
            else -> return backoff("Resposta inesperada do poll (HTTP ${reply.code}).", null)
        }
        failures = 0
        onState(TunnelState.Online)
        val commands = try {
            (Json.parse(reply.body) as? JsonValue.Obj)?.array("commands").orEmpty()
        } catch (_: JsonParseException) {
            emptyList()
        }
        for (raw in commands) {
            val command = raw as? JsonValue.Obj ?: continue
            val deadline = parseResponseTimeout(command.string("response_timeout"))?.let { receivedAt + it * 1_000_000 }
            if (deadline != null && nanoTime() >= deadline) continue // já expirado: sem MCP e sem resposta
            if (!keepRunning()) {
                executor.execute { answerRevoked(command, deadline) }
                continue
            }
            executor.execute { process(command, deadline) }
        }
        return true
    }

    /** Espera os comandos em andamento terminarem (testes e encerramento). */
    public fun drain(timeoutMs: Long) {
        executor.shutdown()
        executor.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun process(command: JsonValue.Obj, deadline: Long?) {
        val requestId = command.string("request_id") ?: return
        val shard = command.string("shard_token") ?: return
        val channel = command.string("channel") ?: "main"
        val body: JsonValue.Obj = when (command.string("command_type")) {
            "jsonrpc" -> {
                val message = command["jsonrpc"] ?: return
                val response = try {
                    server(message)
                } catch (_: Exception) {
                    internalFailure(message)
                }
                if (response == null) {
                    Json.obj("request_id" to requestId, "channel" to channel, "resp_code" to 202, "resp_type" to "notify_ack")
                } else {
                    Json.obj(
                        "request_id" to requestId, "channel" to channel, "resp_json" to response,
                        "resp_headers" to Json.obj("Content-Type" to listOf("application/json")),
                        "resp_code" to 200,
                        "resp_type" to "jsonrpc_response",
                    )
                }
            }
            "session_termination" ->
                Json.obj("request_id" to requestId, "channel" to channel, "resp_code" to 204, "resp_type" to "session_termination_response")
            else -> return // tipo futuro: não reinterpretar como JSON-RPC; seguir com o poll
        }
        post(shard, body, deadline)
    }

    private fun answerRevoked(command: JsonValue.Obj, deadline: Long?) {
        val message = command["jsonrpc"] as? JsonValue.Obj
        if (command.string("command_type") != "jsonrpc" || message == null) return process(command, deadline)
        val id = message["id"] ?: return process(command, deadline)
        val response = McpToolBridge.error(id, -32000, "Sessão revogada no celular.")
        post(
            command.string("shard_token") ?: return,
            Json.obj(
                "request_id" to (command.string("request_id") ?: return), "channel" to (command.string("channel") ?: "main"),
                "resp_json" to response, "resp_headers" to Json.obj("Content-Type" to listOf("application/json")),
                "resp_code" to 200, "resp_type" to "jsonrpc_response",
            ),
            deadline,
        )
    }

    private fun internalFailure(message: JsonValue): JsonValue.Obj {
        val id = (message as? JsonValue.Obj)?.get("id") ?: JsonValue.Null
        return Json.obj(
            "jsonrpc" to "2.0", "id" to id,
            "error" to Json.obj(
                "code" to -32603, "message" to "Internal error",
                "data" to Json.obj(
                    "tunnel_failure" to Json.obj("version" to 1, "source" to "client_internal", "upstream_response_received" to false),
                ),
            ),
        )
    }

    private fun post(shard: String, body: JsonValue.Obj, deadline: Long?) {
        val text = Json.write(body)
        val headers = headers() + mapOf("Content-Type" to "application/json", "X-Tunnel-Shard-Token" to shard)
        var delay = 500L
        repeat(MAX_POST_ATTEMPTS) { attempt ->
            if (deadline != null && nanoTime() >= deadline) return // nunca entregar resposta atrasada
            val code = try {
                http.exchange("POST", "$base/response", headers, text, CONNECT_TIMEOUT_MS).code
            } catch (_: IOException) {
                -1
            }
            if (code in 200..299 || code == 404) return // 404: já concluído no servidor, não repetir
            if (code != -1 && code !in RETRYABLE_POST) return
            if (attempt < MAX_POST_ATTEMPTS - 1) { sleeper(delay + Random.nextLong(0, 250)); delay *= 2 }
        }
    }

    private fun backoff(reason: String, retryAfterMs: Long?): Boolean {
        failures++
        val exp = (1_000L shl minOf(failures - 1, 5)).coerceAtMost(30_000)
        val delay = maxOf(exp + Random.nextLong(0, 500), retryAfterMs ?: 0).coerceAtMost(60_000)
        onState(TunnelState.Retrying(reason, delay))
        sleeper(delay)
        return true
    }

    private fun retryAfter(reply: HttpReply): Long? =
        reply.headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
            ?.value?.firstOrNull()?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let { it * 1000 }

    private fun headers(): Map<String, String> = mapOf(
        "Authorization" to config.authorization(),
        "X-Tunnel-Client-Name" to CLIENT_NAME,
        "X-Tunnel-Client-Version" to config.clientVersion,
        "X-Tunnel-Client-Instance-Id" to instanceId,
        "X-Tunnel-MCP-Server-Info" to SERVER_INFO,
    )

    public companion object {
        public const val CLIENT_NAME: String = "opencode-mobile-kotlin"
        /** Canal `main` em memória (processo do app): `proc_affinity`, como o protocolo pede para estado local. */
        public const val SERVER_INFO: String = """{"version":1,"channels":[{"name":"main","proc_affinity":true}]}"""
        private const val POLL_LIMIT = 10
        private const val POLL_TIMEOUT_MS = 15_000
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val MAX_POST_ATTEMPTS = 4
        private val RETRYABLE_POST = setOf(408, 429, 502, 503, 504)
        private val RESPONSE_TIMEOUT = Regex("^([0-9]{1,18})(ns|us|ms|s|m|h)$")

        /** `response_timeout` em milissegundos; `null` (formato inválido ou ausente) mantém o comportamento legado. */
        public fun parseResponseTimeout(value: String?): Long? {
            val match = RESPONSE_TIMEOUT.matchEntire(value ?: return null) ?: return null
            val n = match.groupValues[1].toLongOrNull() ?: return null
            val factorNs = when (match.groupValues[2]) {
                "ns" -> 1L; "us" -> 1_000L; "ms" -> 1_000_000L; "s" -> 1_000_000_000L; "m" -> 60_000_000_000L; else -> 3_600_000_000_000L
            }
            if (n > Long.MAX_VALUE / factorNs) return null
            return n * factorNs / 1_000_000
        }

        private object Daemon : ThreadFactory {
            override fun newThread(r: Runnable): Thread = Thread(r, "mcp-tunnel-worker").apply { isDaemon = true }
        }
    }
}

/** HTTPS via HttpURLConnection (Android e JVM). Recusa qualquer destino fora do plano de controle oficial. */
public class JvmTunnelHttp(private val maxBodyBytes: Int = 10 * 1024 * 1024) : TunnelHttp {
    override fun exchange(method: String, url: String, headers: Map<String, String>, body: String?, readTimeoutMs: Int): HttpReply {
        require(url.startsWith(TunnelConfig.CONTROL_PLANE + "/")) { "Destino fora do plano de controle oficial." }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = method
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        try {
            if (body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { String(it.readBounded(maxBodyBytes), Charsets.UTF_8) }.orEmpty()
            val replyHeaders = connection.headerFields.filterKeys { it != null }.mapValues { it.value.toList() }
            return HttpReply(code, text, replyHeaders)
        } finally {
            connection.disconnect()
        }
    }

    private fun InputStream.readBounded(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val n = read(chunk)
            if (n < 0) break
            if (out.size() + n > limit) throw IOException("Resposta do túnel excedeu ${limit / (1024 * 1024)} MiB.")
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }
}
