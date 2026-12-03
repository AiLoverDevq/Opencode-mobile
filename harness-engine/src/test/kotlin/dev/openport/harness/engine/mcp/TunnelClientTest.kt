package dev.openport.harness.engine.mcp

import dev.openport.harness.engine.CancellationSignal
import dev.openport.harness.engine.Json
import dev.openport.harness.engine.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

private const val ID = "tunnel_0123456789abcdef0123456789abcdef"
private const val KEY = "sk-test-NAO-E-REAL"

class FakeHttp(vararg polls: HttpReply) : TunnelHttp {
    class Sent(val method: String, val url: String, val headers: Map<String, String>, val body: String?)
    val sent = CopyOnWriteArrayList<Sent>()
    val polls = ArrayDeque(polls.toList())
    val postCodes = ArrayDeque<Int>()
    override fun exchange(method: String, url: String, headers: Map<String, String>, body: String?, readTimeoutMs: Int): HttpReply {
        sent += Sent(method, url, headers, body)
        if (method == "POST") return HttpReply(postCodes.removeFirstOrNull() ?: 200, """{"status":"ok"}""")
        if (url.endsWith("/$ID")) return HttpReply(200, "{}")
        return polls.removeFirstOrNull() ?: HttpReply(204)
    }
    fun posts() = sent.filter { it.method == "POST" }
}

private fun command(type: String, rpc: String?, timeout: String? = null, requestId: String = "req_1") = Json.write(
    Json.obj(
        "commands" to listOf(
            Json.obj(
                *listOfNotNull(
                    "request_id" to requestId, "shard_token" to "shard-opaco", "command_type" to type, "channel" to "main",
                    "created_at" to "2026-01-01T00:00:00Z", "headers" to Json.obj(),
                    rpc?.let { "jsonrpc" to Json.parse(it) }, timeout?.let { "response_timeout" to it },
                ).toTypedArray(),
            ),
        ),
    ),
)

class TunnelClientTest {
    private val echo: (JsonValue) -> JsonValue.Obj? = { m ->
        val o = m as JsonValue.Obj
        o["id"]?.let { Json.obj("jsonrpc" to "2.0", "id" to it, "result" to Json.obj("tools" to emptyList<Any>())) }
    }

    private fun client(http: FakeHttp, states: MutableList<TunnelState> = mutableListOf(), server: (JsonValue) -> JsonValue.Obj? = echo) =
        TunnelClient(TunnelConfig(ID, KEY, "0.9-test"), server, http, { states += it }, sleeper = {})

    @Test fun pollsOfficialEndpointWithBearerAndServerInfo() {
        val http = FakeHttp(HttpReply(204))
        assertTrue(client(http).pollOnce())
        val poll = http.sent.single()
        assertEquals("GET", poll.method)
        assertEquals("https://api.openai.com/v1/tunnels/$ID/poll?limit=10&timeout_ms=15000", poll.url)
        assertEquals("Bearer $KEY", poll.headers["Authorization"])
        assertEquals(TunnelClient.SERVER_INFO, poll.headers["X-Tunnel-MCP-Server-Info"])
        assertTrue(poll.headers["X-Tunnel-Client-Name"]!!.isNotBlank())
    }

    @Test fun jsonRpcCommandIsAnsweredWithShardInHeaderOnly() {
        val http = FakeHttp(HttpReply(200, command("jsonrpc", """{"jsonrpc":"2.0","id":"rpc_123","method":"tools/list","params":{}}""")))
        val c = client(http)
        c.pollOnce(); c.drain(5_000)
        val post = http.posts().single()
        assertEquals("https://api.openai.com/v1/tunnels/$ID/response", post.url)
        assertEquals("shard-opaco", post.headers["X-Tunnel-Shard-Token"])
        assertFalse(post.body!!.contains("shard-opaco"))
        val body = Json.parse(post.body!!) as JsonValue.Obj
        assertEquals("req_1", body.string("request_id"))
        assertEquals("main", body.string("channel"))
        assertEquals(200L, body.long("resp_code"))
        assertEquals("jsonrpc_response", body.string("resp_type"))
        assertEquals("rpc_123", (body["resp_json"] as JsonValue.Obj).string("id"))
    }

    @Test fun notificationGetsNotifyAckAndTerminationGets204() {
        val http = FakeHttp(
            HttpReply(200, command("jsonrpc", """{"jsonrpc":"2.0","method":"notifications/initialized"}""")),
            HttpReply(200, command("session_termination", null, requestId = "req_2")),
        )
        val c = client(http)
        c.pollOnce(); c.pollOnce(); c.drain(5_000)
        val bodies = http.posts().map { Json.parse(it.body!!) as JsonValue.Obj }.sortedBy { it.string("request_id") }
        assertEquals("notify_ack", bodies[0].string("resp_type"))
        assertNull(bodies[0]["resp_json"])
        assertEquals("session_termination_response", bodies[1].string("resp_type"))
        assertEquals(204L, bodies[1].long("resp_code"))
    }

    @Test fun unknownCommandTypeAndExpiredCommandsAreNotAnswered() {
        val http = FakeHttp(
            HttpReply(200, command("future_kind", null)),
            HttpReply(200, command("jsonrpc", """{"jsonrpc":"2.0","id":1,"method":"ping"}""", timeout = "0s")),
        )
        var served = 0
        val c = client(http, server = { served++; echo(it) })
        assertTrue(c.pollOnce()); assertTrue(c.pollOnce()); c.drain(5_000)
        assertEquals(0, http.posts().size)
        assertEquals(0, served)
    }

    @Test fun serverCrashBecomesSynthesizedInternalError() {
        val http = FakeHttp(HttpReply(200, command("jsonrpc", """{"jsonrpc":"2.0","id":7,"method":"tools/call"}""")))
        val c = client(http, server = { throw IllegalStateException("boom com dado privado") })
        c.pollOnce(); c.drain(5_000)
        val body = http.posts().single().body!!
        assertTrue(body.contains("-32603"))
        assertTrue(body.contains("client_internal"))
        assertFalse(body.contains("dado privado"))
    }

    @Test fun authFailureStopsWithoutLeakingKey() {
        val states = mutableListOf<TunnelState>()
        val http = FakeHttp(HttpReply(401, """{"error":"bad key"}"""))
        assertFalse(client(http, states).pollOnce())
        val stopped = states.last() as TunnelState.Stopped
        assertTrue(stopped.authProblem)
        assertFalse(stopped.reason.contains(KEY))
        assertFalse(TunnelConfig(ID, KEY, "x").toString().contains(KEY))
    }

    @Test fun transientErrorsBackOffAndKeepPolling() {
        val states = mutableListOf<TunnelState>()
        val http = object : TunnelHttp {
            var n = 0
            override fun exchange(method: String, url: String, headers: Map<String, String>, body: String?, readTimeoutMs: Int): HttpReply {
                n++
                if (n == 1) throw IOException("rede caiu")
                return if (n == 2) HttpReply(503, "", mapOf("Retry-After" to listOf("2"))) else HttpReply(204)
            }
        }
        val sleeps = mutableListOf<Long>()
        val c = TunnelClient(TunnelConfig(ID, KEY, "t"), echo, http, { states += it }, sleeper = { sleeps += it })
        assertTrue(c.pollOnce()); assertTrue(c.pollOnce()); assertTrue(c.pollOnce())
        assertTrue(states[0] is TunnelState.Retrying)
        assertTrue(sleeps[1] >= 2_000)
        assertEquals(TunnelState.Online, states.last())
    }

    @Test fun responsePostRetriesTransientButNot404() {
        val http = FakeHttp(HttpReply(200, command("jsonrpc", """{"jsonrpc":"2.0","id":1,"method":"ping"}""")))
        http.postCodes.addAll(listOf(503, 502, 200))
        val c = client(http); c.pollOnce(); c.drain(5_000)
        assertEquals(3, http.posts().size)
        assertEquals(1, http.posts().map { it.body }.toSet().size)

        val again = FakeHttp(HttpReply(200, command("jsonrpc", """{"jsonrpc":"2.0","id":1,"method":"ping"}""")))
        again.postCodes.add(404)
        val c2 = client(again); c2.pollOnce(); c2.drain(5_000)
        assertEquals(1, again.posts().size)
    }

    @Test fun revokedSessionAnswersErrorWithoutCallingServer() {
        val http = FakeHttp(HttpReply(200, command("jsonrpc", """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"read"}}""")))
        var served = 0
        val c = client(http, server = { served++; echo(it) })
        c.pollOnce { false }; c.drain(5_000)
        assertEquals(0, served)
        assertTrue(http.posts().single().body!!.contains("revogada"))
    }

    @Test fun runStopsWhenSessionEnds() {
        val http = FakeHttp()
        var left = 3
        client(http).run(CancellationSignal()) { left-- > 0 }
        assertEquals(3, http.sent.size)
    }

    @Test fun configValidation() {
        assertTrue(TunnelConfig.isValidTunnelId(ID))
        assertTrue(TunnelConfig.isValidTunnelId("tunnel_ab12_0123456789abcdef0123456789abcdef"))
        assertFalse(TunnelConfig.isValidTunnelId("tunnel_ABC"))
        assertFalse(TunnelConfig.isValidTunnelId("https://evil.example/mcp"))
        assertTrue(runCatching { TunnelConfig(ID, " ", "x") }.isFailure)
        assertTrue(runCatching { JvmTunnelHttp().exchange("GET", "http://api.openai.com/x", emptyMap(), null, 1) }.isFailure)
        assertTrue(runCatching { JvmTunnelHttp().exchange("GET", "https://api.openai.com.evil.example/x", emptyMap(), null, 1) }.isFailure)
    }

    @Test fun responseTimeoutGrammar() {
        assertEquals(30_000L, TunnelClient.parseResponseTimeout("30s"))
        assertEquals(4_500L, TunnelClient.parseResponseTimeout("4500ms"))
        assertEquals(0L, TunnelClient.parseResponseTimeout("0s"))
        listOf("4.5s", "-1s", "1m30s", " 1s", "1e3s", "30d", "999999999999999999h", null).forEach {
            assertNull(it, TunnelClient.parseResponseTimeout(it))
        }
    }
}
