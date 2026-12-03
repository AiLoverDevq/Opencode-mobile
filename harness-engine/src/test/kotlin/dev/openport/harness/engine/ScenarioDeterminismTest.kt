package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** F0: 10 roteiros determinísticos com provedor falso; mesma saída byte a byte em 3 execuções. */
class ScenarioDeterminismTest {
    private fun c(id: String, name: String, vararg a: Pair<String, Any?>) = ScriptedModel.call(id, name, *a)
    private fun turn(vararg calls: ToolCall) = ChatMessage.assistant(null, calls.toList())
    private val end = ChatMessage.assistant("fim")

    private val scenarios: List<Pair<PermissionMode, List<ChatMessage>>> = listOf(
        PermissionMode.ASK to listOf(turn(c("1", "read", "path" to "a.txt")), end),
        PermissionMode.ASK to listOf(turn(c("1", "write", "path" to "n.txt", "content" to "novo")), end),
        PermissionMode.ASK to listOf(turn(c("1", "read", "path" to "a.txt"), c("2", "edit", "path" to "a.txt", "oldString" to "um", "newString" to "1")), end),
        PermissionMode.ASK to listOf(turn(c("1", "patch", "edits" to listOf(mapOf("path" to "a.txt", "oldString" to "dois", "newString" to "2")))), end),
        PermissionMode.ASK to listOf(turn(c("1", "glob", "pattern" to "**/*.txt"), c("2", "grep", "pattern" to "dois")), end),
        PermissionMode.ASK to listOf(turn(c("1", "todowrite", "todos" to listOf(mapOf("content" to "x", "status" to "pending")))), turn(c("2", "todoread")), end),
        PermissionMode.ASK to listOf(turn(c("1", "bash", "command" to "make test")), end),
        PermissionMode.PLAN to listOf(turn(c("1", "write", "path" to "p.txt", "content" to "p")), end),
        PermissionMode.ASK to listOf(turn(c("1", "edit", "path" to "../fora", "oldString" to "a", "newString" to "b"), c("2", "read", "bogus" to 1)), end),
        PermissionMode.ACCEPT_EDITS to listOf(
            turn(c("1", "edit", "path" to "a.txt", "oldString" to "um", "newString" to "UM", "expectedHash" to "0".repeat(64))),
            turn(c("2", "write", "path" to "secreto.txt", "content" to "x")), end,
        ),
    )

    private fun runOnce(index: Int): String {
        val (mode, script) = scenarios[index]
        val base = Files.createTempDirectory("cenario").toFile()
        val root = File(base, "w").apply { mkdirs() }
        File(root, "a.txt").writeText("um\ndois\n")
        val approvals = ScriptedApprovals { if (it.tool == "write" && it.title.contains("secreto")) ApprovalDecision.DENY else ApprovalDecision.ALLOW_ONCE }
        var tick = 0L
        val host = HarnessToolHost(
            ToolHostConfig(root, File(base, "s"), mode, EffectClass.entries.toSet()), approvals,
            shell = CountingShell("PASS 3 testes"), ticker = { tick += 1_000_000; tick },
        )
        var runs = 0
        JdbcSqlDriver(File(base, "h.db").absolutePath).use { d ->
            val kernel = RunKernel(EventStore(d, clock = { 0L }), "s", host, ScriptedModel.of(*script.toTypedArray()), "sys", limits = KernelLimits(verificationNudges = 0), newRunId = { "run-${runs++}" })
            val outcome = kernel.run("cenário $index")
            val files = root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.joinToString("\n") { it.relativeTo(root).path + "=" + Workspace.sha256(it.readBytes()) }
            return outcome.state.wire + "\n" + kernel.history().joinToString("\n") { Json.write(it.toJson()) } + "\n" + files
        }
    }

    @Test fun tenScriptsAreByteIdenticalAcrossThreeRuns() {
        assertEquals(10, scenarios.size)
        for (i in scenarios.indices) {
            val first = runOnce(i)
            repeat(2) { assertEquals("cenário $i", first, runOnce(i)) }
        }
    }
}
