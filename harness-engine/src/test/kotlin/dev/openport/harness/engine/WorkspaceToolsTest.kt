package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class WorkspaceToolsTest {
    /** F1: symlink, `..` e caminho absoluto para fora da raiz são bloqueados em todas as ferramentas de arquivo. */
    @Test fun escapesAreBlockedEverywhere() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        val outside = File(f.base, "fora").apply { mkdirs() }
        File(outside, "segredo.txt").writeText("segredo")
        Files.createSymbolicLink(File(f.root, "link").toPath(), outside.toPath())
        Files.createSymbolicLink(File(f.root, "arq").toPath(), File(outside, "segredo.txt").toPath())
        val bad = listOf("../fora/segredo.txt", "link/segredo.txt", "arq", outside.absolutePath + "/segredo.txt", "a/../../fora/segredo.txt", "~/x", "../state/todos.json")
        var attempts = 0
        for (p in bad) {
            val results = listOf(
                f.call("read", "path" to p),
                f.call("write", "path" to p, "content" to "x"),
                f.call("edit", "path" to p, "oldString" to "segredo", "newString" to "x"),
                f.call("patch", "edits" to listOf(mapOf("path" to p, "oldString" to "segredo", "newString" to "x"))),
                f.call("glob", "pattern" to "**", "path" to p),
                f.call("grep", "pattern" to "segredo", "path" to p),
            )
            for (r in results) {
                attempts++
                assertEquals("$p via ${r.tool}: ${r.output}", ToolStatus.DENIED, r.status)
                assertTrue(r.errorCode in setOf("outside_workspace", "private_state"))
            }
        }
        assertEquals(42, attempts)
        assertEquals("segredo", File(outside, "segredo.txt").readText())
        assertEquals(0, f.approvals.requests.size)
        // Varredura da raiz não segue symlinks.
        assertFalse(f.call("grep", "pattern" to "segredo").output.contains("segredo.txt"))
        assertEquals("", f.call("glob", "pattern" to "**/segredo.txt").output)
    }

    @Test fun twoEditsFromSameVersionGiveOneSuccessAndOneConflict() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.file("x.kt", "val a = 1\nval b = 2\n")
        val h = Workspace.sha256("val a = 1\nval b = 2\n")
        val first = f.call("edit", "path" to "x.kt", "oldString" to "a = 1", "newString" to "a = 10", "expectedHash" to h)
        val second = f.call("edit", "path" to "x.kt", "oldString" to "b = 2", "newString" to "b = 20", "expectedHash" to h)
        assertEquals(ToolStatus.OK, first.status)
        assertEquals(ToolStatus.ERROR, second.status)
        assertEquals("conflict", second.errorCode)
        assertEquals("val a = 10\nval b = 2\n", f.text("x.kt"))
    }

    @Test fun concurrentEditsFromSameVersionNeverLoseContent() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.file("c.txt", "um\ndois\n")
        val h = Workspace.sha256("um\ndois\n")
        val pool = Executors.newFixedThreadPool(2)
        val go = CountDownLatch(1)
        val futures = listOf("um" to "UM", "dois" to "DOIS").mapIndexed { i, (o, n) ->
            pool.submit<ToolResult> {
                go.await()
                f.host.execute(ToolCall("p$i", "edit", Json.write(Json.obj("path" to "c.txt", "oldString" to o, "newString" to n, "expectedHash" to h))))
            }
        }
        go.countDown()
        val results = futures.map { it.get() }
        pool.shutdown()
        assertEquals(1, results.count { it.status == ToolStatus.OK })
        assertEquals(1, results.count { it.errorCode == "conflict" })
        assertTrue(f.text("c.txt") in setOf("UM\ndois\n", "um\nDOIS\n"))
    }

    @Test fun externalChangeAfterReadIsAConflict() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.file("e.txt", "v1\n")
        f.call("read", "path" to "e.txt")
        f.file("e.txt", "v2 do usuário\n")
        val r = f.call("write", "path" to "e.txt", "content" to "v3")
        assertEquals("conflict", r.errorCode)
        assertEquals(0, f.approvals.requests.size)
        assertEquals("v2 do usuário\n", f.text("e.txt"))
        f.call("read", "path" to "e.txt")
        assertEquals(ToolStatus.OK, f.call("write", "path" to "e.txt", "content" to "v3").status)
    }

    @Test fun overwritingAnUnreadFileRequiresRead() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.file("u.txt", "u")
        assertEquals("read_required", f.call("write", "path" to "u.txt", "content" to "x").errorCode)
        assertEquals(ToolStatus.OK, f.call("write", "path" to "novo.txt", "content" to "x").status)
    }

    @Test fun patchIsAtomicAcrossFiles() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.file("a.txt", "A\n"); f.file("b.txt", "B\n"); f.file("c.txt", "C\n")
        val r = f.call(
            "patch",
            "edits" to listOf(
                mapOf("path" to "a.txt", "oldString" to "A", "newString" to "AA"),
                mapOf("path" to "b.txt", "oldString" to "B", "newString" to "BB"),
                mapOf("path" to "c.txt", "oldString" to "nao-existe", "newString" to "CC"),
            ),
        )
        assertEquals(ToolStatus.ERROR, r.status)
        assertEquals("edit_no_match", r.errorCode)
        assertEquals(listOf("A\n", "B\n", "C\n"), listOf(f.text("a.txt"), f.text("b.txt"), f.text("c.txt")))
        val ok = f.call("patch", "edits" to listOf(mapOf("path" to "a.txt", "oldString" to "A", "newString" to "AA"), mapOf("path" to "b.txt", "oldString" to "B", "newString" to "BB")))
        assertEquals(ok.output, ToolStatus.OK, ok.status)
        assertEquals("AA\n", f.text("a.txt")); assertEquals("BB\n", f.text("b.txt"))
        assertEquals("a falha atômica não chega a pedir aprovação", 1, f.approvals.requests.size)
    }

    @Test fun readPaginatesAndListsDirectories() {
        val f = Fixture()
        f.file("d/l.txt", (1..450).joinToString("\n") { "linha $it" })
        val p1 = f.call("read", "path" to "d/l.txt")
        assertTrue(p1.output.startsWith("1: linha 1\n"))
        assertTrue(p1.output.contains("[nextOffset=201]"))
        val p3 = f.call("read", "path" to "d/l.txt", "offset" to 401, "limit" to 100)
        assertTrue(p3.output.contains("450: linha 450\n[nextOffset=0]"))
        assertEquals("l.txt", f.call("read", "path" to "d").output)
    }

    @Test fun todosPersistOutsideWorkspace() {
        val f = Fixture()
        f.call("todowrite", "todos" to listOf(mapOf("content" to "testar", "status" to "in_progress")))
        assertEquals("""[{"content":"testar","status":"in_progress"}]""", f.call("todoread").output)
        assertFalse(File(f.root, "todos.json").exists())
        assertEquals("invalid_arguments", f.call("todowrite", "todos" to listOf(mapOf("content" to "x", "status" to "feito"))).errorCode)
    }
}
