package dev.openport.harness.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContractTest {
    private fun assertStrict(schema: JsonValue, where: String) {
        schema as JsonValue.Obj
        val type = schema.string("type")
        assertTrue("$where sem type", type != null)
        if (type == "object") {
            assertEquals("$where precisa additionalProperties=false", JsonValue.Bool(false), schema["additionalProperties"])
            val props = schema["properties"] as JsonValue.Obj
            val required = schema.array("required")!!.map { (it as JsonValue.Str).value }
            assertTrue("$where required fora de properties", props.fields.keys.containsAll(required))
            props.fields.forEach { (k, v) -> assertStrict(v, "$where.$k") }
        }
        if (type == "array") assertStrict(schema["items"]!!, "$where[]")
    }

    @Test fun everyRegisteredToolHasStrictSchemaAndEffectClass() {
        val f = Fixture()
        val specs = f.host.registry.all()
        assertEquals(
            setOf("read", "write", "edit", "patch", "glob", "grep", "todowrite", "todoread", "bash", "webfetch", "task"),
            specs.map { it.name }.toSet(),
        )
        for (d in f.host.definitions()) assertStrict(Json.parse(d.parametersSchemaJson), d.name)
    }

    @Test fun restrictedByDefaultAndDisabledToolsAreDeniedNotHidden() {
        val f = Fixture(capabilities = ToolHostConfig.DEFAULT_CAPABILITIES)
        val names = f.host.definitions().map { it.name }.toSet()
        assertFalse("bash" in names); assertFalse("webfetch" in names); assertFalse("task" in names)
        val r = f.call("bash", "command" to "echo oi")
        assertEquals(ToolStatus.DENIED, r.status)
        assertEquals("capability_disabled", r.errorCode)
        assertEquals(0, f.shell.runs.get())
    }

    @Test fun defaultModeIsAsk() {
        val config = ToolHostConfig(java.io.File("a"), java.io.File("b"))
        assertEquals(PermissionMode.ASK, config.mode)
        assertEquals(ToolHostConfig.DEFAULT_CAPABILITIES, config.capabilities)
    }

    @Test fun envelopeIsStructuredJson() {
        val f = Fixture()
        val r = f.call("nope")
        val json = Json.parse(r.toModelJson()) as JsonValue.Obj
        assertEquals("erro", json.string("status"))
        assertEquals("unknown_tool", json.string("error"))
        assertEquals("nope", json.string("tool"))
    }

    @Test fun nonZeroExitIsErrorWithExitCode() {
        val f = Fixture(approvals = ScriptedApprovals { ApprovalDecision.ALLOW_ONCE })
        f.shell.exit = 3
        val r = f.call("bash", "command" to "false")
        assertEquals(ToolStatus.ERROR, r.status)
        assertEquals(3, r.exitCode)
    }

    @Test fun jsonRoundTripAndCanonicalOrder() {
        val v = Json.parse("""{"b":[1,2.5,"x\n\u00e9"],"a":{"z":null,"y":true}}""")
        assertEquals(v, Json.parse(Json.write(v)))
        assertEquals("""{"a":{"y":true,"z":null},"b":[1,2.5,"x\né"]}""", Json.write(v, sortKeys = true))
    }
}
