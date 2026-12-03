package dev.openport.harness.engine

/** Papel de uma mensagem do histórico canônico (estilo OpenAI, como o session-v1.json atual). */
public enum class Role(public val wire: String) {
    SYSTEM("system"), USER("user"), ASSISTANT("assistant"), TOOL("tool");

    public companion object {
        public fun of(wire: String): Role = entries.firstOrNull { it.wire == wire }
            ?: throw IllegalArgumentException("Papel desconhecido: $wire")
    }
}

/** Mensagem do histórico. Chamadas de ferramenta usam IDs gerados ou validados pelo motor. */
public data class ChatMessage(
    val role: Role,
    val content: String?,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    /** Uso de tokens informado pelo provedor nesta resposta (não vai para o histórico persistido). */
    val usage: Usage? = null,
) {
    /** Forma OpenAI usada no histórico persistido e pelos adaptadores de provedor. */
    public fun toJson(): JsonValue.Obj {
        val fields = LinkedHashMap<String, JsonValue>()
        fields["role"] = JsonValue.Str(role.wire)
        fields["content"] = content?.let { JsonValue.Str(it) } ?: JsonValue.Null
        if (toolCalls.isNotEmpty()) {
            fields["tool_calls"] = JsonValue.Arr(
                toolCalls.map {
                    Json.obj("id" to it.id, "type" to "function", "function" to Json.obj("name" to it.name, "arguments" to it.argumentsJson))
                },
            )
        }
        toolCallId?.let { fields["tool_call_id"] = JsonValue.Str(it) }
        toolName?.let { fields["name"] = JsonValue.Str(it) }
        return JsonValue.Obj(fields)
    }

    public companion object {
        public fun user(text: String): ChatMessage = ChatMessage(Role.USER, text)
        public fun assistant(text: String?, calls: List<ToolCall> = emptyList()): ChatMessage = ChatMessage(Role.ASSISTANT, text, calls)
        public fun tool(result: ToolResult): ChatMessage =
            ChatMessage(Role.TOOL, result.toModelJson(), toolCallId = result.callId, toolName = result.tool)

        public fun fromJson(value: JsonValue): ChatMessage {
            val obj = value as? JsonValue.Obj ?: throw IllegalArgumentException("Mensagem não é objeto.")
            val role = Role.of(obj.string("role") ?: throw IllegalArgumentException("Mensagem sem role."))
            val calls = obj.array("tool_calls")?.map { raw ->
                val call = raw as JsonValue.Obj
                val fn = call["function"] as JsonValue.Obj
                val args = when (val a = fn["arguments"]) {
                    is JsonValue.Str -> a.value
                    null, JsonValue.Null -> "{}"
                    else -> Json.write(a)
                }
                ToolCall(call.string("id") ?: "", fn.string("name") ?: "", args)
            } ?: emptyList()
            return ChatMessage(role, obj.string("content"), calls, obj.string("tool_call_id"), obj.string("name"))
        }
    }
}

/**
 * Provedor de modelo. O app adapta os wires OpenAI/Anthropic/Gemini a esta interface.
 * Devolve a próxima mensagem do assistente (com ou sem chamadas de ferramenta).
 */
public fun interface ModelClient {
    public fun next(system: String, history: List<ChatMessage>, tools: List<ToolDefinition>, cancel: CancellationSignal): ChatMessage
}
