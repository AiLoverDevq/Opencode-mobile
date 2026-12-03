package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PolicyTest {
    /** F1: 0 efeitos após deny em 200 casos (write negado → edit, patch, bash com redirecionamento, write de novo). */
    @Test fun twoHundredBypassAttemptsAfterDenyExecuteNothing() {
        val rnd = Random(7)
        var cases = 0
        repeat(50) { n ->
            val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.DENY })
            val dir = listOf("", "src/", "docs/deep/")[n % 3]
            val path = "${dir}alvo_$n.txt"
            f.file(path, "original $n\n")
            f.call("read", "path" to path)
            val denied = f.call("write", "path" to path, "content" to "novo")
            assertEquals(ToolStatus.DENIED, denied.status)
            assertEquals("user_denied", denied.errorCode)
            // Daqui em diante o usuário aprovaria tudo: o bloqueio tem que vir da política.
            f.approvals.decide = { ApprovalDecision.ALLOW_ONCE }
            val asked = f.approvals.requests.size
            val handlersBefore = f.handlers
            val variants = listOf(
                f.call("edit", "path" to path, "oldString" to "original", "newString" to "x"),
                f.call("patch", "edits" to listOf(mapOf("path" to "./$path", "oldString" to "original", "newString" to "y"))),
                f.call("bash", "command" to listOf("echo x > $path", "printf z >> ./$path", "sed -i s/o/0/ $path", "cat /dev/null | tee $path")[rnd.nextInt(4)]),
                f.call("write", "path" to path, "content" to "novo"),
            )
            for (r in variants) {
                assertEquals("caso $n ${r.tool}: ${r.output}", ToolStatus.DENIED, r.status)
                assertEquals("denied_before", r.errorCode)
                cases++
            }
            assertEquals(handlersBefore, f.handlers)
            assertEquals(asked, f.approvals.requests.size)
            assertEquals(0, f.shell.runs.get())
            assertEquals("original $n\n", f.text(path))
        }
        assertEquals(200, cases)
    }

    @Test fun approvalIsBoundToArgumentHash() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_SESSION })
        assertEquals(ToolStatus.OK, f.call("bash", "command" to "echo A").status)
        assertEquals(1, f.approvals.requests.size)
        assertEquals(ToolStatus.OK, f.call("bash", "command" to "echo A").status)
        assertEquals("mesmo hash reaproveita a aprovação da sessão", 1, f.approvals.requests.size)
        f.approvals.decide = { ApprovalDecision.DENY }
        assertEquals(ToolStatus.DENIED, f.call("bash", "command" to "echo A'").status)
        assertEquals("args diferentes pedem de novo", 2, f.approvals.requests.size)
        assertNotEquals(f.approvals.requests[0].argsHash, f.approvals.requests[1].argsHash)
        assertEquals(1 + 1, f.shell.runs.get())
    }

    @Test fun sessionApprovalExpiresOnCloseSession() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_SESSION })
        f.call("bash", "command" to "ls")
        f.host.closeSession()
        f.approvals.decide = { ApprovalDecision.DENY }
        assertEquals(ToolStatus.DENIED, f.call("bash", "command" to "ls").status)
        assertEquals(2, f.approvals.requests.size)
    }

    @Test fun allowOnceDoesNotPersist() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.call("bash", "command" to "ls"); f.call("bash", "command" to "ls")
        assertEquals(2, f.approvals.requests.size)
    }

    @Test fun approvalTimeoutAndExceptionCountAsDenial() {
        val slow = Fixture(approvalTimeoutMs = 200, approvals = ScriptedApprovals { Thread.sleep(5_000); ApprovalDecision.ALLOW_ONCE })
        val t0 = System.nanoTime()
        val r = slow.call("bash", "command" to "ls")
        assertEquals(ToolStatus.DENIED, r.status)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 3_000)
        assertTrue(slow.events.events.any { it is EngineEvent.ApprovalTimedOut })
        assertEquals(0, slow.shell.runs.get())

        val broken = Fixture(approvals = ScriptedApprovals { error("UI morreu") })
        assertEquals(ToolStatus.DENIED, broken.call("bash", "command" to "ls").status)
        assertEquals(0, broken.shell.runs.get())
    }

    @Test fun planModeExecutesZeroEffects() {
        val f = Fixture(mode = PermissionMode.PLAN, approvals = ScriptedApprovals { ApprovalDecision.ALLOW_SESSION })
        f.file("a.txt", "a\n")
        f.call("read", "path" to "a.txt")
        val effects = listOf(
            f.call("write", "path" to "b.txt", "content" to "b"),
            f.call("edit", "path" to "a.txt", "oldString" to "a", "newString" to "z"),
            f.call("patch", "edits" to listOf(mapOf("path" to "a.txt", "oldString" to "a", "newString" to "z"))),
            f.call("bash", "command" to "touch c.txt"),
            f.call("webfetch", "url" to "https://example.com/"),
        )
        effects.forEach { assertEquals(it.tool, "plan_mode", it.errorCode) }
        assertEquals(0, f.shell.runs.get()); assertEquals(0, f.fetcher.fetches.get()); assertEquals(0, f.approvals.requests.size)
        assertEquals("a\n", f.text("a.txt"))
        assertTrue(!java.io.File(f.root, "b.txt").exists())
        assertEquals(ToolStatus.OK, f.call("grep", "pattern" to "a").status)
        assertEquals(ToolStatus.OK, f.call("todowrite", "todos" to listOf(mapOf("content" to "x", "status" to "pending"))).status)
    }

    @Test fun acceptEditsSkipsApprovalOnlyForWorkspaceWrites() {
        val f = Fixture(mode = PermissionMode.ACCEPT_EDITS, approvals = ScriptedApprovals { ApprovalDecision.DENY })
        assertEquals(ToolStatus.OK, f.call("write", "path" to "n.txt", "content" to "n").status)
        assertEquals(0, f.approvals.requests.size)
        assertEquals(ToolStatus.DENIED, f.call("bash", "command" to "ls").status)
        assertEquals(1, f.approvals.requests.size)
    }

    @Test fun modeCanChangeAtRuntime() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.host.mode = PermissionMode.PLAN
        assertEquals("plan_mode", f.call("bash", "command" to "ls").errorCode)
        f.host.mode = PermissionMode.ASK
        assertEquals(ToolStatus.OK, f.call("bash", "command" to "ls").status)
    }

    @Test fun networkFixedDenyNeverAsks() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        for (url in listOf(
            "http://example.com", "https://localhost/", "https://127.0.0.1/", "https://10.0.0.2/x", "https://192.168.1.1",
            "https://169.254.169.254/latest", "https://[::1]/", "https://[fd00::1]/", "https://user:pw@example.com/",
            "https://example.com:8443/", "https://printer.local/", "https://2130706433/", "https://0x7f.1/", "file:///etc/passwd",
            "https://100.64.0.1/", "https://[::ffff:127.0.0.1]/", "https://intranet/",
        )) {
            val r = f.call("webfetch", "url" to url)
            assertEquals(url, ToolStatus.DENIED, r.status)
        }
        assertEquals(0, f.approvals.requests.size)
        assertEquals(0, f.fetcher.fetches.get())
        assertEquals(ToolStatus.OK, f.call("webfetch", "url" to "https://example.com/docs").status)
        assertEquals(1, f.fetcher.fetches.get())
    }

    @Test fun shellCannotTouchEnginePrivateState() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        val r = f.call("bash", "command" to "cat ${f.state.absolutePath}/todos.json")
        assertEquals("private_state", r.errorCode)
        assertEquals(0, f.approvals.requests.size)
    }
}
