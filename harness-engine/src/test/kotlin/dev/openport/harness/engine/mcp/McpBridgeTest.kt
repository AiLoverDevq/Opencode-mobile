package dev.openport.harness.engine.mcp

import dev.openport.harness.engine.ApprovalDecision
import dev.openport.harness.engine.CountingShell
import dev.openport.harness.engine.EffectClass
import dev.openport.harness.engine.HarnessToolHost
import dev.openport.harness.engine.Json
import dev.openport.harness.engine.JsonValue
import dev.openport.harness.engine.PermissionMode
import dev.openport.harness.engine.ScriptedApprovals
import dev.openport.harness.engine.ToolHostConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class BridgeFixture(
    exposed: Set<String> = McpToolBridge.READ_TOOLS,
    capabilities: Set<EffectClass> = setOf(EffectClass.READ, EffectClass.PLAN_STATE),
    val approvals: ScriptedApprovals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE },
    var now: Long = 1_000_000,
) {
    val base: File = Files.createTempDirectory("mcp-bridge").toFile()
    val root: File = File(base, "workspace").apply { mkdirs() }
    val shell = CountingShell("saida")
    val host = HarnessToolHost(
        ToolHostConfig(File(base, "workspace"), File(base, "state"), PermissionMode.ASK, capabilities, 2_000, confirmReads = true),
        approvals, shell = shell,
    )
    val session = BridgeSession { now }
    val audit = CopyOnWriteArrayList<BridgeAuditEntry>()
    val bridge = McpToolBridge(host, session, exposed, "test", { audit += it })
    private var id = 0

    fun rpc(method: String, params: JsonValue.Obj = JsonValue.Obj(emptyMap())): JsonValue.Obj =
        bridge.handle(Json.obj("jsonrpc" to "2.0", "id" to ++id, "method" to method, "params" to params))!!

    fun callTool(name: String, vararg args: Pair<String, Any?>): JsonValue.Obj =
        rpc("tools/call", Json.obj("name" to name, "arguments" to Json.obj(*args)))
}

private fun JsonValue.Obj.obj(key: String) = this[key] as JsonValue.Obj
private fun JsonValue.Obj.isError() = obj("result").bool("isError") == true
private fun JsonValue.Obj.text() = ((obj("result").array("content")!![0]) as JsonValue.Obj).string("text")!!

class McpBridgeTest {
    @Test fun initializeNegotiatesProtocolAndAdvertisesOnlyTools() {
        val f = BridgeFixture()
        val r = f.rpc("initialize", Json.obj("protocolVersion" to "2025-03-26", "capabilities" to Json.obj())).obj("result")
        assertEquals("2025-03-26", r.string("protocolVersion"))
        assertEquals(setOf("tools"), r.obj("capabilities").fields.keys)
        val unknown = f.rpc("initialize", Json.obj("protocolVersion" to "1999-01-01")).obj("result")
        assertEquals(McpToolBridge.SUPPORTED_PROTOCOLS.first(), unknown.string("protocolVersion"))
    }

    @Test fun notificationsGetNoResponseAndUnknownMethodsFail() {
        val f = BridgeFixture()
        assertNull(f.bridge.handle(Json.obj("jsonrpc" to "2.0", "method" to "notifications/initialized")))
        assertEquals(-32601L, f.rpc("resources/list").obj("error").long("code"))
        assertEquals(-32600L, f.bridge.handle(Json.obj("id" to 9, "method" to "ping"))!!.obj("error").long("code"))
    }

    @Test fun toolsListOnlyShowsExposedAndEnabledToolsWithHints() {
        val f = BridgeFixture(exposed = McpToolBridge.ALLOWED_TOOLS + "webfetch" + "task")
        val tools = f.rpc("tools/list").obj("result").array("tools")!!.map { it as JsonValue.Obj }
        // Capacidades da sessão: só leitura. Escrita, shell, rede e delegação não aparecem.
        assertEquals(setOf("read", "glob", "grep", "todoread"), tools.map { it.string("name") }.toSet())
        tools.forEach {
            assertEquals("object", it.obj("inputSchema").string("type"))
            assertEquals(true, it.obj("annotations").bool("readOnlyHint"))
        }
    }

    @Test fun nothingRunsWithoutConsentedSession() {
        val f = BridgeFixture()
        File(f.root, "a.txt").writeText("segredo")
        val r = f.callTool("read", "path" to "a.txt")
        assertTrue(r.isError())
        assertFalse(r.text().contains("segredo"))
        assertEquals(0, f.approvals.requests.size)
        assertEquals("session_inactive", f.audit.single().errorCode)
    }

    @Test fun everyCallIncludingReadsAsksThePhone() {
        val f = BridgeFixture()
        File(f.root, "a.txt").writeText("conteudo")
        f.session.grant(userConsented = true, durationMs = 10 * 60_000)
        val ok = f.callTool("read", "path" to "a.txt")
        assertFalse(ok.isError())
        assertTrue(ok.text().contains("conteudo"))
        assertEquals(1, f.approvals.requests.size)
        assertEquals("read", f.approvals.requests.single().tool)

        f.approvals.decide = { ApprovalDecision.DENY }
        val denied = f.callTool("glob", "pattern" to "*.txt")
        assertTrue(denied.isError())
        assertTrue(denied.text().contains("negado"))
        assertEquals(listOf("ok", "negado"), f.audit.map { it.status })
    }

    @Test fun shellIsNotReachableUnlessUserEnabledIt() {
        val f = BridgeFixture()
        f.session.grant(true, 5 * 60_000)
        val r = f.callTool("bash", "command" to "id")
        assertEquals(-32602L, r.obj("error").long("code"))
        assertEquals(0, f.shell.runs.get())
        assertEquals(0, f.approvals.requests.size)
    }

    @Test fun enabledShellStillGoesThroughAskAndDenyRunsNothing() {
        val f = BridgeFixture(
            exposed = McpToolBridge.READ_TOOLS + McpToolBridge.SHELL_TOOLS,
            capabilities = setOf(EffectClass.READ, EffectClass.PLAN_STATE, EffectClass.SHELL),
            approvals = ScriptedApprovals { ApprovalDecision.DENY },
        )
        f.session.grant(true, 5 * 60_000)
        repeat(3) { assertTrue(f.callTool("bash", "command" to "rm -rf /sdcard").isError()) }
        assertEquals(0, f.shell.runs.get())
        f.approvals.decide = { ApprovalDecision.ALLOW_ONCE }
        assertFalse(f.callTool("bash", "command" to "echo oi").isError())
        assertEquals(1, f.shell.runs.get())
    }

    @Test fun expiredOrRevokedSessionBlocksCalls() {
        val f = BridgeFixture()
        File(f.root, "a.txt").writeText("x")
        f.session.grant(true, 60_000)
        f.now += 60_001
        assertTrue(f.callTool("read", "path" to "a.txt").isError())
        f.session.grant(true, 60_000)
        // Revogada enquanto o usuário ainda decidia: a saída não volta para o ChatGPT.
        f.approvals.decide = { f.session.revoke("teste"); ApprovalDecision.ALLOW_ONCE }
        val r = f.callTool("read", "path" to "a.txt")
        assertTrue(r.isError())
        assertTrue(r.text().contains("revogada"))
        assertEquals(1, f.approvals.requests.size)
    }
}

class BridgeSessionTest {
    @Test fun requiresConsentAndBoundedDuration() {
        val s = BridgeSession { 0 }
        assertFalse(s.isActive())
        assertTrue(runCatching { s.grant(false, 60_000) }.isFailure)
        assertTrue(runCatching { s.grant(true, 61 * 60_000L) }.isFailure)
        assertTrue(runCatching { s.grant(true, 59_000) }.isFailure)
        assertFalse(s.isActive())
    }

    @Test fun expiresAndRevokeNotifiesOnce() {
        var now = 0L
        val s = BridgeSession { now }
        val reasons = mutableListOf<String>()
        s.onRevoke { reasons += it }
        s.grant(true, 120_000)
        now = 60_000
        assertTrue(s.isActive())
        assertEquals(60_000, s.remainingMs())
        s.revoke("botão")
        s.revoke("de novo")
        assertFalse(s.isActive())
        assertEquals(listOf("botão"), reasons)
        s.grant(true, 60_000)
        now += 60_000
        assertFalse(s.isActive())
    }
}
