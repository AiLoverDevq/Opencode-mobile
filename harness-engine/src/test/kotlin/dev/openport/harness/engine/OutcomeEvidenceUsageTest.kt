package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OutcomeEvidenceUsageTest {
    private fun c(id: String, name: String, vararg a: Pair<String, Any?>) = ScriptedModel.call(id, name, *a)
    private fun turn(vararg calls: ToolCall, usage: Usage? = null) = ChatMessage(Role.ASSISTANT, null, calls.toList(), usage = usage)
    private fun say(text: String, usage: Usage? = null) = ChatMessage(Role.ASSISTANT, text, usage = usage)

    private class Env(shellExit: Int = 0, val clock: LongArray = longArrayOf(1_700_000_000_000)) {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE }, shell = CountingShell("saída", shellExit))
        val driver = JdbcSqlDriver(File(f.base, "h.db").absolutePath)
        val store = EventStore(driver, clock = { clock[0] })
        val events = RecordingEvents()
        fun kernel(model: ModelClient, limits: KernelLimits = KernelLimits(), session: String = "s") =
            RunKernel(store, session, f.host, model, "sys", events, limits)
        init { f.file("a.txt", "um\n") }
    }

    /** F3: os 7 motivos de parada chegam à UI com texto distinto; nunca "concluído" após erro/limite. */
    @Test fun sevenStopReasonsHaveDistinctLabels() {
        val outcomes = LinkedHashMap<RunState, RunOutcome>()
        // concluído
        Env().run { outcomes[RunState.COMPLETED] = kernel(ScriptedModel.of(say("oi"))).run("x") }
        // parcial: editou sem verificar, mesmo após 1 pedido
        Env().run {
            outcomes[RunState.PARTIAL] = kernel(ScriptedModel.of(turn(c("1", "edit", "path" to "a.txt", "oldString" to "um", "newString" to "1")), say("feito"), say("não dá pra testar"))).run("x")
        }
        // falhou: limite de chamadas por resposta
        Env().run {
            outcomes[RunState.FAILED] = kernel(ScriptedModel.of(turn(*Array(13) { c("r$it", "read", "path" to "a.txt") })), KernelLimits()).run("x")
        }
        // cancelado
        Env().run { outcomes[RunState.CANCELLED] = kernel(ScriptedModel.of(say("x"))).run("x", CancellationSignal().apply { cancel() }) }
        // limite de rodadas
        Env().run {
            outcomes[RunState.TURN_LIMIT] = kernel(ScriptedModel((1..2).map { i -> { _: List<ChatMessage> -> turn(c("t$i", "read", "path" to "a.txt")) } }), KernelLimits(maxTurns = 2)).run("x")
        }
        // limite de orçamento
        Env().run {
            outcomes[RunState.BUDGET_LIMIT] = kernel(
                ScriptedModel.of(turn(c("1", "read", "path" to "a.txt"), usage = Usage(900, 100)), say("resumo", Usage(10, 10))),
                KernelLimits(maxRunTokens = 1000),
            ).run("x")
        }
        // erro do provedor (inclui JSON inválido vindo do provedor: o adaptador lança)
        Env().run {
            outcomes[RunState.PROVIDER_ERROR] = kernel(ModelClient { _, _, _, _ -> throw IllegalArgumentException("JSON inválido na resposta") }).run("x")
        }
        outcomes.forEach { (expected, outcome) -> assertEquals(expected, outcome.state) }
        assertEquals(7, outcomes.values.map { it.state.label }.toSet().size)
        assertEquals(7, outcomes.values.map { it.state.wire }.toSet().size)
    }

    @Test fun completedNeverFollowsProviderErrorOrLimits() {
        val e = Env()
        val flaky = ScriptedModel(listOf({ _ -> turn(c("1", "read", "path" to "a.txt")) }, { _ -> throw java.io.IOException("HTTP 500") }))
        val o = e.kernel(flaky).run("x")
        assertEquals(RunState.PROVIDER_ERROR, o.state)
        val finished = e.events.events.filterIsInstance<EngineEvent.RunFinished>().single()
        assertEquals("erro_provedor", finished.state)
        assertNotEquals("concluido", finished.state)
    }

    /** F3: edição + fim sem teste dispara exatamente 1 pedido de verificação. */
    @Test fun editWithoutTestTriggersExactlyOneVerificationRequest() {
        val e = Env()
        val model = ScriptedModel.of(
            turn(c("1", "edit", "path" to "a.txt", "oldString" to "um", "newString" to "UM")),
            say("pronto"),
            say("continua pronto"),
        )
        val o = e.kernel(model).run("mude")
        assertEquals(RunState.PARTIAL, o.state)
        assertEquals("sem_evidencia", o.reason)
        val nudges = e.store.events("s", "verify.nudge")
        assertEquals(1, nudges.size)
        assertEquals(1, e.kernel(model).history().count { it.role == Role.USER && it.content!!.startsWith("[guarda de verificação]") })
        assertEquals(listOf("a.txt"), o.report!!.editedFiles)
        assertEquals(null, o.report!!.testsPassed)
        assertTrue(o.report!!.render().contains("Validado no aparelho: não"))
    }

    @Test fun editThenPassingTestCompletesWithReport() {
        val e = Env()
        val model = ScriptedModel.of(
            turn(c("1", "edit", "path" to "a.txt", "oldString" to "um", "newString" to "UM")),
            turn(c("2", "bash", "command" to "./gradlew test")),
            say("pronto e testado"),
        )
        val o = e.kernel(model).run("mude e teste")
        assertEquals(RunState.COMPLETED, o.state)
        assertEquals(true, o.report!!.testsPassed)
        assertTrue(o.report!!.render().contains("Testes rodados: ./gradlew test (exit 0)"))
        assertTrue(o.report!!.render().contains("Validado no aparelho: não"))
        assertEquals(0, e.store.events("s", "verify.nudge").size)
    }

    @Test fun failingTestIsPartialNotCompleted() {
        val e = Env(shellExit = 1)
        val o = e.kernel(ScriptedModel.of(
            turn(c("1", "edit", "path" to "a.txt", "oldString" to "um", "newString" to "UM")),
            turn(c("2", "bash", "command" to "pytest")),
            say("pronto"),
        )).run("x")
        assertEquals(RunState.PARTIAL, o.state)
        assertEquals("verificacao_falhou", o.reason)
        assertEquals(false, o.report!!.testsPassed)
    }

    /** F3: editar depois de testar deixa a evidência velha (stale=true). */
    @Test fun editAfterTestMakesEvidenceStale() {
        val e = Env()
        val o = e.kernel(ScriptedModel.of(
            turn(c("1", "edit", "path" to "a.txt", "oldString" to "um", "newString" to "UM")),
            turn(c("2", "bash", "command" to "make test")),
            turn(c("3", "edit", "path" to "a.txt", "oldString" to "UM", "newString" to "Um")),
            say("pronto"),
            say("pronto mesmo"),
        )).run("x")
        val ev = e.store.evidence("s")
        assertEquals(1, ev.size)
        assertTrue(ev.single().stale)
        assertEquals(RunState.PARTIAL, o.state)
        assertEquals(1, e.store.events("s", "verify.nudge").size)
    }

    /** F3: o uso dos 3 wires é somado sem erro; "nova conversa" não zera o total da conversa nem o diário. */
    @Test fun usageFromThreeWiresIsSummedAndSurvivesNewConversation() {
        val openAi = Usage.fromOpenAi(Json.parse("""{"usage":{"prompt_tokens":120,"completion_tokens":30,"prompt_tokens_details":{"cached_tokens":100}}}"""))!!
        val anthropic = Usage.fromAnthropic(Json.parse("""{"usage":{"input_tokens":50,"cache_read_input_tokens":200,"cache_creation_input_tokens":10,"output_tokens":40}}"""))!!
        val gemini = Usage.fromGemini(Json.parse("""{"usageMetadata":{"promptTokenCount":300,"candidatesTokenCount":20,"thoughtsTokenCount":5,"cachedContentTokenCount":0}}"""))!!
        assertEquals(Usage(120, 30, 100, 1), openAi)
        assertEquals(Usage(260, 40, 200, 1), anthropic)
        assertEquals(Usage(300, 25, 0, 1), gemini)

        val e = Env()
        val k = e.kernel(ScriptedModel.of(turn(c("1", "read", "path" to "a.txt"), usage = openAi), turn(c("2", "todoread"), usage = anthropic), say("ok", gemini)))
        val o = k.run("x")
        val expected = openAi + anthropic + gemini
        assertEquals(expected, o.usage)
        assertEquals(expected, e.store.sessionUsage("s"))
        k.newConversation()
        assertEquals("nova conversa não zera a conversa", expected, e.store.sessionUsage("s"))
        assertEquals("nem o diário", expected, e.store.dayUsage())
        val k2 = e.kernel(ScriptedModel.of(say("de novo", Usage(1, 1))))
        k2.run("y")
        assertEquals(expected + Usage(1, 1, 0, 1), e.store.sessionUsage("s"))
        assertEquals(expected + Usage(1, 1, 0, 1), e.store.dayUsage())
        // O contexto enviado ao modelo recomeçou; o histórico completo continua salvo.
        assertEquals(2, e.store.contextHistory("s").size)
        assertTrue(e.store.history("s").size > 2)
        val finished = e.events.events.filterIsInstance<EngineEvent.RunFinished>().last()
        assertEquals(expected + Usage(1, 1, 0, 1), finished.sessionUsage)
    }

    /** F3: com teto de N tokens, o uso final fica em no máximo N + uma resposta; uma rodada fica reservada para fechar. */
    @Test fun budgetCeilingReservesClosingRound() {
        val e = Env()
        val perTurn = Usage(800, 200)
        val seenTools = mutableListOf<Int>()
        val model = ModelClient { _, history, tools, _ ->
            seenTools += tools.size
            if (tools.isEmpty()) ChatMessage(Role.ASSISTANT, "Resumo: li a.txt 3 vezes; nada testado.", usage = perTurn)
            else ChatMessage(Role.ASSISTANT, null, listOf(ToolCall("x${history.size}", "read", """{"path":"a.txt"}""")), usage = perTurn)
        }
        val n = 3_500L
        val o = e.kernel(model, KernelLimits(maxRunTokens = n)).run("leia até acabar")
        assertEquals(RunState.BUDGET_LIMIT, o.state)
        assertTrue("uso ${o.usage.totalTokens} > N + 1 resposta", o.usage.totalTokens <= n + perTurn.totalTokens)
        assertEquals("a última chamada é o fechamento sem ferramentas", 0, seenTools.last())
        assertEquals(1, seenTools.count { it == 0 })
        assertTrue(o.text.startsWith("Resumo"))
    }

    @Test fun deniedLastToolIsPartial() {
        val e = Env()
        e.f.approvals.decide = { ApprovalDecision.DENY }
        val o = e.kernel(ScriptedModel.of(turn(c("1", "bash", "command" to "rm -rf build")), say("o usuário negou"))).run("x")
        assertEquals(RunState.PARTIAL, o.state)
        assertEquals("ultima_ferramenta_falhou", o.reason)
        assertFalse(o.report!!.render().contains("Validado no aparelho: sim"))
    }

    @Test fun schemaV1DatabaseUpgradesToV2() {
        val f = Fixture()
        val path = File(f.base, "v1.db").absolutePath
        JdbcSqlDriver(path).use { d ->
            d.execute("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            d.execute("INSERT INTO meta VALUES('schema_version','1')")
        }
        JdbcSqlDriver(path).use { d ->
            val store = EventStore(d)
            assertEquals("2", d.query("SELECT value FROM meta WHERE key='schema_version'").single()["value"])
            store.recordUsage("s", "r", Usage(1, 2))
            assertEquals(Usage(1, 2, 0, 0), store.sessionUsage("s"))
        }
    }
}
