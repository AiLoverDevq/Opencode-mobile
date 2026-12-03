package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ConfirmReadsTest {
    private fun host(approvals: ScriptedApprovals, confirmReads: Boolean, mode: PermissionMode = PermissionMode.ASK): Pair<HarnessToolHost, File> {
        val base = Files.createTempDirectory("confirm-reads").toFile()
        val root = File(base, "w").apply { mkdirs() }
        File(root, "a.txt").writeText("a")
        return HarnessToolHost(ToolHostConfig(root, File(base, "s"), mode, confirmReads = confirmReads), approvals) to root
    }

    @Test fun localAgentKeepsFreeReads() {
        val approvals = ScriptedApprovals()
        val (h, _) = host(approvals, confirmReads = false)
        assertEquals(ToolStatus.OK, h.execute(ToolCall("1", "read", """{"path":"a.txt"}""")).status)
        assertEquals(0, approvals.requests.size)
    }

    @Test fun remoteCallerMustBeApprovedEvenForReads() {
        val approvals = ScriptedApprovals { ApprovalDecision.DENY }
        val (h, _) = host(approvals, confirmReads = true)
        val r = h.execute(ToolCall("1", "read", """{"path":"a.txt"}"""))
        assertEquals(ToolStatus.DENIED, r.status)
        assertEquals("user_denied", r.errorCode)
        // Negado uma vez: repetir não pergunta de novo e não executa.
        assertEquals("denied_before", h.execute(ToolCall("2", "read", """{"path":"a.txt"}""")).errorCode)
        assertEquals(1, approvals.requests.size)
    }

    @Test fun acceptEditsDoesNotSkipApprovalForRemoteCaller() {
        val approvals = ScriptedApprovals { ApprovalDecision.ALLOW_SESSION }
        val (h, root) = host(approvals, confirmReads = true, mode = PermissionMode.ACCEPT_EDITS)
        assertEquals(ToolStatus.OK, h.execute(ToolCall("1", "write", """{"path":"b.txt","content":"x"}""")).status)
        assertEquals(1, approvals.requests.size)
        assertEquals("x", File(root, "b.txt").readText())
        h.closeSession()
    }
}
