package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** F1: argumento desconhecido ou com tipo errado é rejeitado antes do handler (500 chamadas). */
class FuzzValidationTest {
    private val wrongValues: List<Any?> = listOf(null, 1, -7, 2.5, true, false, listOf(1), mapOf("x" to 1), "", "texto")

    @Test fun fiveHundredInvalidCallsNeverReachAHandler() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.file("a.txt", "a\n")
        val rnd = Random(20261203)
        val specs = f.host.registry.all()
        var rejected = 0
        repeat(500) { i ->
            val spec = specs[rnd.nextInt(specs.size)]
            val props = spec.schema.properties
            val args = LinkedHashMap<String, Any?>()
            // Começa com argumentos válidos mínimos e então estraga um.
            for (req in spec.schema.required) args[req] = validFor(props.getValue(req))
            val json: String = when (i % 5) {
                0 -> Json.write(Json.obj(*(args + ("extra_${rnd.nextInt(1000)}" to "x")).toList().toTypedArray()))
                1 -> if (props.isEmpty()) "{\"x\":1}" else {
                    val key = props.keys.elementAt(rnd.nextInt(props.size))
                    val bad = wrongValues.filter { !accepts(props.getValue(key), it) }
                    args[key] = bad[rnd.nextInt(bad.size)]
                    Json.write(Json.obj(*args.toList().toTypedArray()))
                }
                2 -> if (spec.schema.required.isEmpty()) "[]" else {
                    args.remove(spec.schema.required.first()); Json.write(Json.obj(*args.toList().toTypedArray()))
                }
                3 -> listOf("{", "{\"a\":}", "nul", "{\"path\":\"a\",\"path\":\"b\"}", "\"str\"", "{} x")[rnd.nextInt(6)]
                else -> listOf("[]", "1", "null", "true")[rnd.nextInt(4)]
            }
            val r = f.raw(spec.name, json)
            assertEquals("chamada $i ${spec.name} $json -> ${r.output}", ToolStatus.ERROR, r.status)
            assertEquals("invalid_arguments", r.errorCode)
            rejected++
        }
        assertEquals(500, rejected)
        assertEquals("nenhum handler pode rodar", 0, f.handlers)
        assertEquals("nenhuma aprovação pedida", 0, f.approvals.requests.size)
        assertEquals(0, f.shell.runs.get())
        assertEquals(0, f.fetcher.fetches.get())
    }

    private fun validFor(s: Schema): Any? = when (s) {
        is Schema.Str -> s.enum?.first() ?: "a.txt".padEnd(maxOf(s.minLength, 5), 'x')
        is Schema.Int64 -> s.minimum ?: 1
        is Schema.Bool -> true
        is Schema.Arr -> listOf(validFor(s.items))
        is Schema.Obj -> s.required.associateWith { validFor(s.properties.getValue(it)) }
    }

    private fun accepts(s: Schema, v: Any?): Boolean = s.validate(Json.of(v)).isEmpty()
}
