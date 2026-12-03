package dev.openport.harness

import dev.openport.harness.engine.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class AdapterTest {
    @get:Rule val temp = TemporaryFolder()
    private fun host(workspace: Workspace, approvals: ApprovalGateway = ApprovalGateway { ApprovalDecision.DENY }) =
        HarnessToolHost(ToolHostConfig(workspace.root, temp.newFolder()), approvals)

    @Test fun providerLoopActuallyCallsF1AndFeedsStructuredResultBack() {
        val workspace = Workspace(temp.newFolder())
        workspace.write("README.md", "hello")
        var turns = 0
        val provider = Provider(Connection(Connection.Wire.OPENAI, "https://example.com", "test", "fake")) { _, path, body ->
            assertEquals("/chat/completions", path)
            val reply = if (turns++ == 0)
                Json.obj("role", "assistant", "content", "", "tool_calls", Json.arr(
                    Json.obj("id", "c1", "type", "function", "function", Json.obj("name", "read", "arguments", """{"path":"README.md"}"""))))
            else {
                val messages = body.getJSONArray("messages")
                val result = org.json.JSONObject(messages.getJSONObject(messages.length() - 1).getString("content"))
                assertEquals("ok", result.getString("status"))
                assertTrue(result.getString("output").contains("1: hello"))
                Json.obj("role", "assistant", "content", "done")
            }
            Json.obj("choices", Json.arr(Json.obj("message", reply)))
        }
        assertEquals("done", AgentSession(provider, host(workspace), "system", { _, _ -> }, JSONArray()).run("read it"))
        assertEquals(2, turns)
    }

    @Test fun childHasFreshHistoryOnlyReadToolsAndThreeChildBudget() {
        val workspace = Workspace(temp.newFolder())
        workspace.write("src.txt", "evidence")
        var count = 0
        val provider = Provider(Connection(Connection.Wire.OPENAI, "https://example.com", "fake", "fake")) { _, _, body ->
            val tools = body.getJSONArray("tools")
            assertEquals(3, tools.length()) // read/glob/grep; unlike old code, no mutable plan in child.
            for (i in 0 until tools.length()) assertTrue(tools.getJSONObject(i).getJSONObject("function").getString("name") in setOf("read", "glob", "grep"))
            val messages = body.getJSONArray("messages")
            val reply = if (count++ % 2 == 0) {
                assertEquals(2, messages.length())
                Json.obj("role", "assistant", "content", "", "tool_calls", Json.arr(
                    Json.obj("id", "read1", "type", "function", "function", Json.obj("name", "read", "arguments", """{"path":"src.txt"}"""))))
            } else {
                assertTrue(messages.getJSONObject(messages.length() - 1).getString("content").contains("1: evidence"))
                Json.obj("role", "assistant", "content", "src.txt: evidence")
            }
            Json.obj("choices", Json.arr(Json.obj("message", reply)))
        }
        val directory = temp.newFolder()
        val children = ChildSessions(workspace, provider, "system", { _, _ -> }, directory)
        repeat(3) { assertTrue(children.run("Inspect", "read src.txt", CancellationSignal()).contains("src.txt: evidence")) }
        assertEquals(3, directory.listFiles()!!.count { it.extension == "json" })
        assertThrows(IllegalStateException::class.java) { children.run("More", "no", CancellationSignal()) }
        assertEquals(6, count)
    }

    @Test fun editorKeepsContainmentAtomicWriteAndSizeBoundary() {
        val workspace = Workspace(temp.newFolder())
        workspace.write("src/main.txt", "hello\r\nworld\r\n")
        assertEquals("hello\r\nworld\r\n", workspace.read("src/main.txt"))
        workspace.write("src/main.txt", "new")
        assertEquals("new", workspace.read("src/main.txt"))
        assertEquals(listOf("src/main.txt"), workspace.files("."))
        for (path in listOf("../outside", "/etc/passwd", "a" + 0.toChar() + "b")) {
            assertThrows(Exception::class.java) { workspace.resolve(path) }
        }
        val outside = temp.newFolder()
        Files.createSymbolicLink(File(workspace.root, "escape").toPath(), outside.toPath())
        assertThrows(Exception::class.java) { workspace.write("escape/key", "no") }
        assertThrows(Exception::class.java) { workspace.write("big", "x".repeat(Workspace.MAX_FILE + 1)) }
    }

    @Test fun migrationPreservesTodoAndDoesNotOverwriteNewerPlan() {
        val legacy = temp.newFile().apply { writeText("""[{"content":"Do not lose","status":"in_progress"}]""") }
        val state = temp.newFolder()
        val plan = PlanMigration.migrate(legacy, state)
        assertEquals(legacy.readText(), plan.readText())
        assertTrue(legacy.isFile)
        plan.writeText("[]")
        assertEquals("[]", PlanMigration.migrate(legacy, state).readText())
    }

    @Test fun malformedLegacyPlanIsNotSilentlyDeleted() {
        val legacy = temp.newFile().apply { writeText("broken") }
        val state = temp.newFolder()
        assertThrows(Exception::class.java) { PlanMigration.migrate(legacy, state) }
        assertEquals("broken", legacy.readText())
        assertFalse(File(state, "todos.json").exists())
    }

    @Test fun cancelledAndroidShellBridgeDoesNotReportSuccess() {
        val cancel = CancellationSignal().apply { cancel() }
        val result = AndroidShell.run(ProcessBuilder("/bin/sh", "-c", "exec sleep 30"), 5000, cancel)
        assertTrue(result.cancelled)
    }
}
