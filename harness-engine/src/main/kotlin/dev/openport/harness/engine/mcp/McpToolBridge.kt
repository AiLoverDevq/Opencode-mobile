package dev.openport.harness.engine.mcp

import dev.openport.harness.engine.EffectClass
import dev.openport.harness.engine.HarnessToolHost
import dev.openport.harness.engine.Json
import dev.openport.harness.engine.JsonParseException
import dev.openport.harness.engine.JsonValue
import dev.openport.harness.engine.ToolCall
import dev.openport.harness.engine.ToolStatus
import java.util.concurrent.atomic.AtomicLong

/** O que o app mostra no registro da sessão. Só nome, efeito e status: nunca argumentos ou saídas. */
public data class BridgeAuditEntry(val tool: String, val status: String, val errorCode: String?, val durationMs: Long)

/**
 * Servidor MCP (JSON-RPC 2.0) em processo. Não abre porta: recebe mensagens do túnel oficial.
 * Toda chamada `tools/call` passa por [HarnessToolHost.execute] — validação, capacidade e o motor de
 * permissões (modo "ask") — e só roda com [BridgeSession] ativa. Ferramentas fora de [exposedTools] não existem.
 */
public class McpToolBridge(
    private val host: HarnessToolHost,
    private val session: BridgeSession,
    exposedTools: Set<String>,
    private val serverVersion: String,
    private val audit: (BridgeAuditEntry) -> Unit = {},
) {
    private val exposed: Set<String> = exposedTools.filter { it in ALLOWED_TOOLS }.toSet()
    private val seq = AtomicLong()

    /** Devolve a resposta JSON-RPC, ou `null` para notificações (sem `id`). */
    public fun handle(message: JsonValue): JsonValue.Obj? {
        val msg = message as? JsonValue.Obj ?: return error(JsonValue.Null, -32600, "Mensagem JSON-RPC inválida.")
        val id = msg["id"]
        val method = msg.string("method")
        if (msg.string("jsonrpc") != "2.0" || method == null) {
            return if (id == null) null else error(id, -32600, "Mensagem JSON-RPC inválida.")
        }
        if (id == null) return null // notifications/initialized, notifications/cancelled…
        val params = msg["params"] as? JsonValue.Obj ?: JsonValue.Obj(emptyMap())
        return when (method) {
            "initialize" -> result(id, initialize(params))
            "ping" -> result(id, JsonValue.Obj(emptyMap()))
            "tools/list" -> result(id, Json.obj("tools" to tools()))
            "tools/call" -> call(id, params)
            else -> error(id, -32601, "Método não suportado: $method")
        }
    }

    private fun initialize(params: JsonValue.Obj): JsonValue.Obj {
        val asked = params.string("protocolVersion")
        val version = if (asked in SUPPORTED_PROTOCOLS) asked else SUPPORTED_PROTOCOLS.first()
        return Json.obj(
            "protocolVersion" to version,
            "capabilities" to Json.obj("tools" to Json.obj("listChanged" to false)),
            "serverInfo" to Json.obj("name" to "opencode-mobile", "title" to "OpenCode Mobile", "version" to serverVersion),
            "instructions" to INSTRUCTIONS,
        )
    }

    private fun tools(): List<JsonValue> = host.definitions().filter { it.name in exposed }.map { def ->
        val readOnly = def.effect == EffectClass.READ || def.effect == EffectClass.PLAN_STATE
        Json.obj(
            "name" to def.name,
            "description" to def.description + " Cada chamada precisa ser aprovada no celular.",
            "inputSchema" to Json.parse(def.parametersSchemaJson),
            "annotations" to Json.obj(
                "readOnlyHint" to readOnly,
                "destructiveHint" to (def.effect == EffectClass.WORKSPACE_WRITE || def.effect == EffectClass.SHELL),
                "openWorldHint" to false,
            ),
        )
    }

    private fun call(id: JsonValue, params: JsonValue.Obj): JsonValue.Obj {
        val name = params.string("name") ?: return error(id, -32602, "Parâmetro 'name' ausente.")
        if (name !in exposed || host.definitions().none { it.name == name }) {
            return error(id, -32602, "Ferramenta desconhecida ou não liberada nesta sessão: $name")
        }
        val args = params["arguments"] ?: JsonValue.Obj(emptyMap())
        if (args !is JsonValue.Obj) return error(id, -32602, "'arguments' deve ser um objeto.")
        if (!session.isActive()) {
            audit(BridgeAuditEntry(name, "bloqueado", "session_inactive", 0))
            return toolError(id, "Sessão não autorizada no celular. Peça ao usuário para autorizar uma nova sessão no app OpenCode.")
        }
        val generation = session.generation
        val outcome = host.execute(ToolCall("chatgpt-${seq.incrementAndGet()}", name, Json.write(args)))
        if (session.generation != generation || !session.isActive()) {
            // Revogada durante a aprovação/execução: não devolver saída a uma sessão que não existe mais.
            audit(BridgeAuditEntry(name, "revogado", "session_revoked", outcome.durationMs))
            return toolError(id, "A sessão foi revogada no celular durante a chamada.")
        }
        audit(BridgeAuditEntry(name, outcome.status.wire, outcome.errorCode, outcome.durationMs))
        return result(
            id,
            Json.obj(
                "content" to listOf(Json.obj("type" to "text", "text" to outcome.toModelJson())),
                "isError" to (outcome.status != ToolStatus.OK),
            ),
        )
    }

    private fun toolError(id: JsonValue, text: String) = result(
        id,
        Json.obj("content" to listOf(Json.obj("type" to "text", "text" to text)), "isError" to true),
    )

    public companion object {
        /** Ferramentas que a ponte pode oferecer. Rede (webfetch) e delegação (task) nunca saem do celular. */
        public val ALLOWED_TOOLS: Set<String> = setOf("read", "glob", "grep", "todoread", "write", "edit", "patch", "bash")
        public val READ_TOOLS: Set<String> = setOf("read", "glob", "grep", "todoread")
        public val EDIT_TOOLS: Set<String> = setOf("write", "edit", "patch")
        public val SHELL_TOOLS: Set<String> = setOf("bash")
        public val SUPPORTED_PROTOCOLS: List<String> = listOf("2025-06-18", "2025-03-26", "2024-11-05")

        private const val INSTRUCTIONS =
            "Ferramentas da pasta de trabalho do app OpenCode Mobile no celular do usuário. " +
                "Toda chamada espera a aprovação do usuário no aparelho e pode ser negada; não repita uma chamada negada."

        public fun parse(text: String): JsonValue? = try {
            Json.parse(text)
        } catch (_: JsonParseException) {
            null
        }

        private fun result(id: JsonValue, value: JsonValue.Obj) = Json.obj("jsonrpc" to "2.0", "id" to id, "result" to value)

        internal fun error(id: JsonValue, code: Int, message: String): JsonValue.Obj =
            Json.obj("jsonrpc" to "2.0", "id" to id, "error" to Json.obj("code" to code, "message" to message))
    }
}
