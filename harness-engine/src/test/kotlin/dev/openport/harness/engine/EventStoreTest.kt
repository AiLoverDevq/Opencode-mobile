package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.concurrent.thread

class EventStoreTest {
    private fun db(f: Fixture) = JdbcSqlDriver(File(f.base, "harness.db").absolutePath)

    private fun assertNoOrphans(history: List<ChatMessage>) {
        val calls = history.filter { it.role == Role.ASSISTANT }.flatMap { it.toolCalls }.map { it.id }
        val results = history.filter { it.role == Role.TOOL }.map { it.toolCallId }
        assertEquals("cada chamada tem exatamente um resultado", calls.sorted(), results.filterNotNull().sorted())
    }

    private fun argsFor(tool: String): Array<Pair<String, Any?>> = when (tool) {
        "write" -> arrayOf("path" to "novo.txt", "content" to "conteúdo")
        "edit" -> arrayOf("path" to "a.txt", "oldString" to "um", "newString" to "UM")
        "patch" -> arrayOf("edits" to listOf(mapOf("path" to "a.txt", "oldString" to "um", "newString" to "UM")))
        "bash" -> arrayOf("command" to "echo efeito >> contador.txt")
        "read" -> arrayOf("path" to "a.txt")
        else -> error(tool)
    }

    /** F2: 6 pontos de falha × 4 ferramentas com efeito → 0 repetições automáticas; leituras sempre refeitas. */
    @Test fun faultMatrixNeverRepeatsEffectsAndAlwaysRedoesReads() {
        var effectCases = 0
        var readsRedone = 0
        var readCasesNeedingRedo = 0
        for (tool in listOf("write", "edit", "patch", "bash", "read")) for (point in FaultPoint.entries) {
            val shell = CountingShell()
            val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE }, shell = shell)
            f.file("a.txt", "um\ndois\n")
            val driver = db(f)
            val store = EventStore(driver)
            val model = ScriptedModel.of(
                ChatMessage.assistant("vou agir", listOf(ScriptedModel.call("c1", tool, *argsFor(tool)))),
                ChatMessage.assistant("pronto"),
            )
            val fault = OneShotFault(point)
            val k1 = RunKernel(store, "s1", f.host, model, "sys", faults = fault)
            val died = runCatching { k1.run("faça") }.exceptionOrNull()
            assertTrue("$tool/$point deveria morrer", died is SimulatedDeath)
            val executedBefore = f.handlers

            // "Reabre o app": host novo (aprovações em memória perdidas), mesmo banco.
            val reopened = HarnessToolHost(ToolHostConfig(f.root, f.state), ScriptedApprovals { ApprovalDecision.ALLOW_ONCE }, shell = shell)
            val k2 = RunKernel(EventStore(driver), "s1", reopened, ScriptedModel.of(), "sys")
            val actions = k2.reconcile()
            val total = executedBefore + reopened.registry.handlerInvocations.get()
            assertNoOrphans(k2.history())
            assertTrue(store.runs("s1").none { it.state == "running" })
            if (tool == "read") {
                if (point != FaultPoint.AFTER_RESULT) {
                    readCasesNeedingRedo++
                    if (actions.any { it.action == "repetido" }) readsRedone++
                }
            } else {
                effectCases++
                assertTrue("$tool/$point executou $total vezes", total <= 1)
                assertTrue("$tool/$point repetiu automaticamente", reopened.registry.handlerInvocations.get() == 0)
                if (tool == "bash") assertTrue(shell.runs.get() <= 1)
                val expected = when (point) {
                    FaultPoint.BEFORE_INTENT, FaultPoint.AFTER_RESPONSE -> "nao_iniciado"
                    FaultPoint.AFTER_INTENT, FaultPoint.AFTER_START, FaultPoint.AFTER_EFFECT -> "desconhecido"
                    FaultPoint.AFTER_RESULT -> null
                }
                assertEquals("$tool/$point", expected, actions.firstOrNull { it.callId == "c1" }?.action)
                if (expected == "desconhecido") {
                    val msg = k2.history().last { it.toolCallId == "c1" }.content!!
                    assertTrue(msg.contains("unknown_outcome"))
                    assertTrue(msg.contains("NÃO foi repetido"))
                }
            }
            driver.close()
        }
        assertEquals(24, effectCases)
        assertEquals(readCasesNeedingRedo, readsRedone)
        assertEquals(5, readCasesNeedingRedo)
    }

    /** F2: cancelar com 2 edições concluídas mantém as 2 chamadas com resultado (antes: 0, por rollback). */
    @Test fun cancelKeepsCompletedEffectsInHistory() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE }, shellRunner = JvmShellRunner())
        f.file("a.txt", "a\n"); f.file("b.txt", "b\n")
        val driver = db(f)
        val model = ScriptedModel.of(
            ChatMessage.assistant(
                null,
                listOf(
                    ScriptedModel.call("e1", "edit", "path" to "a.txt", "oldString" to "a", "newString" to "A"),
                    ScriptedModel.call("e2", "edit", "path" to "b.txt", "oldString" to "b", "newString" to "B"),
                    ScriptedModel.call("e3", "bash", "command" to "sleep 10"),
                    ScriptedModel.call("e4", "read", "path" to "a.txt"),
                ),
            ),
        )
        val kernel = RunKernel(EventStore(driver), "s", f.host, model, "sys")
        val cancel = CancellationSignal()
        thread { Thread.sleep(700); cancel.cancel() }
        val outcome = kernel.run("edite e rode", cancel)
        assertEquals(RunState.CANCELLED, outcome.state)
        val tools = kernel.history().filter { it.role == Role.TOOL }
        val status = tools.associate { it.toolCallId to (Json.parse(it.content!!) as JsonValue.Obj).string("status") }
        assertEquals(mapOf("e1" to "ok", "e2" to "ok", "e3" to "cancelado", "e4" to "cancelado"), status)
        assertEquals("A\n", f.text("a.txt")); assertEquals("B\n", f.text("b.txt"))
        assertNoOrphans(kernel.history())
        driver.close()
    }

    @Test fun providerErrorKeepsHistoryAndTypedState() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.file("a.txt", "a\n")
        val driver = db(f)
        val model = ScriptedModel(
            listOf(
                { _ -> ChatMessage.assistant(null, listOf(ScriptedModel.call("w", "edit", "path" to "a.txt", "oldString" to "a", "newString" to "z"))) },
                { _ -> throw java.io.IOException("HTTP 503") },
            ),
        )
        val kernel = RunKernel(EventStore(driver), "s", f.host, model, "sys")
        val outcome = kernel.run("x")
        assertEquals(RunState.PROVIDER_ERROR, outcome.state)
        assertEquals(3, kernel.history().size)
        assertEquals("z\n", f.text("a.txt"))
        driver.close()
    }

    @Test fun turnLimitAndDuplicateProviderIdsAreHandled() {
        val f = Fixture()
        f.file("a.txt", "a\n")
        val driver = db(f)
        val gemini = ScriptedModel((1..3).map { { _: List<ChatMessage> -> ChatMessage.assistant(null, listOf(ScriptedModel.call("call_0", "read", "path" to "a.txt"))) } })
        val kernel = RunKernel(EventStore(driver), "s", f.host, gemini, "sys", limits = KernelLimits(maxTurns = 3))
        val outcome = kernel.run("leia")
        assertEquals(RunState.TURN_LIMIT, outcome.state)
        val ids = kernel.history().filter { it.role == Role.ASSISTANT }.flatMap { it.toolCalls }.map { it.id }
        assertEquals(3, ids.toSet().size)
        assertNoOrphans(kernel.history())
        driver.close()
    }

    @Test fun approvalsArePersisted() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.DENY })
        val driver = db(f)
        val store = EventStore(driver)
        val model = ScriptedModel.of(ChatMessage.assistant(null, listOf(ScriptedModel.call("b", "bash", "command" to "ls"))), ChatMessage.assistant("ok"))
        RunKernel(store, "s", f.host, model, "sys").run("rode")
        val rows = store.approvals("s")
        assertEquals(1, rows.size)
        assertEquals("DENY", rows[0]["decision"])
        driver.close()
    }

    /** F2: session-v1.json do 0.9.0-preview migra sem perda (mesma contagem e mesmo conteúdo). */
    @Test fun sessionV1MigratesWithoutLoss() {
        val f = Fixture()
        val v1 = """
            {"history":[
              {"role":"user","content":"crie hello.txt"},
              {"role":"assistant","content":null,"tool_calls":[{"id":"call_0","type":"function","function":{"name":"write","arguments":"{\"path\":\"hello.txt\",\"content\":\"olá ✓\"}"}}]},
              {"role":"tool","tool_call_id":"call_0","name":"write","content":"Arquivo gravado."},
              {"role":"assistant","content":"Pronto: hello.txt criado.\nLinha 2 \"aspas\""}
            ],
            "entries":[{"title":"Você","body":"crie hello.txt"},{"title":"Tool · write","body":"Arquivo gravado."}]}
        """.trimIndent()
        val driver = db(f)
        val store = EventStore(driver)
        val report = SessionV1Migration.import(v1, store, "v1")
        assertEquals(4, report.messages)
        assertEquals(2, report.entries)
        val original = (Json.parse(v1) as JsonValue.Obj).array("history")!!.map { ChatMessage.fromJson(it) }
        assertEquals(original, store.history("v1"))
        assertEquals(4, store.messageCount("v1"))
        assertTrue(SessionV1Migration.import(v1, store, "v1").skipped)
        assertEquals(4, store.messageCount("v1"))
        driver.close()
    }

    /** F2: banco com 10 mil eventos abre a sessão em menos de 300 ms. */
    @Test fun tenThousandEventsOpenFast() {
        val f = Fixture()
        val path = File(f.base, "big.db").absolutePath
        JdbcSqlDriver(path).use { d ->
            val s = EventStore(d)
            s.ensureSession("big")
            s.transaction {
                s.startRun("r", "big", "carga")
                repeat(10_000) { s.event("big", "r", "carga", "evento $it") }
                repeat(500) { s.appendMessage("big", "r", ChatMessage.user("mensagem $it com algum texto")) }
                s.finishRun("r", "big", "concluido", null)
            }
        }
        // Aquece o caminho de código (JIT) num banco pequeno, como acontece numa abertura real após o primeiro uso.
        JdbcSqlDriver(File(f.base, "warm.db").absolutePath).use { d ->
            val k = RunKernel(EventStore(d), "w", f.host, ScriptedModel.of(), "sys"); k.reconcile(); k.history()
        }
        val t0 = System.nanoTime()
        JdbcSqlDriver(path).use { d ->
            val kernel = RunKernel(EventStore(d), "big", f.host, ScriptedModel.of(), "sys")
            kernel.reconcile()
            assertEquals(500, kernel.history().size)
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("abertura com 10k eventos: $ms ms")
        assertTrue("abriu em $ms ms", ms < 300)
    }
}
