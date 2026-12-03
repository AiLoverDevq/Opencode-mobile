package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class SpillAndShellTest {
    /** F1: saída de 5 MB gera ref; o modelo recebe ≤ 32 000 caracteres; read(ref) pagina tudo sem perda. */
    @Test fun fiveMegabyteOutputSpillsAndPagesLosslessly() {
        val big = buildString { var i = 0; while (length < 5_000_000) append("linha ").append(i++).append(" ✓ ").append('\n') }
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE }, shell = CountingShell(big))
        val r = f.call("bash", "command" to "gerar")
        assertTrue(r.truncated)
        assertNotNull(r.ref)
        val ref = r.ref!!
        assertTrue("saída ao modelo: ${r.output.length}", r.output.length <= 32_000)
        assertTrue(r.toModelJson().contains(ref))
        val rebuilt = StringBuilder()
        var offset = 0
        var pages = 0
        while (offset >= 0) {
            val page = f.call("read", "ref" to ref, "offset" to offset)
            assertEquals(page.output.take(200), ToolStatus.OK, page.status)
            assertTrue(page.output.length <= 32_000)
            val marker = page.output.lastIndexOf("\n[nextOffset=")
            rebuilt.append(page.output, 0, marker)
            offset = page.output.substring(marker + 13, page.output.length - 1).toInt()
            pages++
        }
        assertEquals(Workspace.sha256(big), Workspace.sha256(rebuilt.toString()))
        assertTrue(pages > 100)
        assertEquals("invalid_ref", f.call("read", "ref" to "spill:../../etc").errorCode)
    }

    @Test fun realShellTimeoutAndCancelAreTyped() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE }, shellRunner = JvmShellRunner())
        val ok = f.call("bash", "command" to "echo ola; pwd")
        assertEquals(ToolStatus.OK, ok.status)
        assertEquals(0, ok.exitCode)
        assertTrue(ok.output.contains("ola"))
        assertTrue(ok.output.contains(f.root.canonicalPath))

        val slow = f.call("bash", "command" to "sleep 5", "timeoutSeconds" to 1)
        assertEquals(ToolStatus.TIMEOUT, slow.status)
        assertTrue(slow.durationMs < 4_500)

        val signal = CancellationSignal()
        thread { Thread.sleep(300); signal.cancel() }
        val t0 = System.nanoTime()
        val cancelled = f.host.execute(ToolCall("k", "bash", """{"command":"sleep 10"}"""), signal)
        assertEquals(ToolStatus.CANCELLED, cancelled.status)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 4_000)
    }

    @Test fun cancelledBeforeRunNeverExecutes() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        val s = CancellationSignal().apply { cancel() }
        assertEquals(ToolStatus.CANCELLED, f.host.execute(ToolCall("z", "bash", """{"command":"ls"}"""), s).status)
        assertEquals(0, f.shell.runs.get())
    }

    @Test fun eventsArriveInOrder() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.call("bash", "command" to "ls")
        val kinds = f.events.events.map { it::class.simpleName }
        assertEquals(listOf("ToolStarted", "PolicyDecided", "ToolFinished"), kinds)
    }
}
