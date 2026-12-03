package dev.openport.harness.engine

/** Uso de tokens de uma resposta (ou soma). Valor em moeda só se o usuário informar o preço. */
public data class Usage(
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cachedInputTokens: Long = 0,
    val calls: Long = 0,
) {
    val totalTokens: Long get() = inputTokens + outputTokens

    public operator fun plus(other: Usage): Usage = Usage(
        inputTokens + other.inputTokens, outputTokens + other.outputTokens,
        cachedInputTokens + other.cachedInputTokens, calls + other.calls,
    )

    public companion object {
        public val ZERO: Usage = Usage()

        /** OpenAI Chat Completions: `usage.prompt_tokens`, `completion_tokens`, `prompt_tokens_details.cached_tokens`. */
        public fun fromOpenAi(response: JsonValue): Usage? {
            val u = (response as? JsonValue.Obj)?.get("usage") as? JsonValue.Obj ?: return null
            val cached = (u["prompt_tokens_details"] as? JsonValue.Obj)?.long("cached_tokens") ?: 0
            return Usage(u.long("prompt_tokens") ?: 0, u.long("completion_tokens") ?: 0, cached, 1)
        }

        /** Anthropic Messages: entrada total = `input_tokens` + `cache_read_input_tokens` + `cache_creation_input_tokens`. */
        public fun fromAnthropic(response: JsonValue): Usage? {
            val u = (response as? JsonValue.Obj)?.get("usage") as? JsonValue.Obj ?: return null
            val read = u.long("cache_read_input_tokens") ?: 0
            val created = u.long("cache_creation_input_tokens") ?: 0
            return Usage((u.long("input_tokens") ?: 0) + read + created, u.long("output_tokens") ?: 0, read, 1)
        }

        /** Gemini: `usageMetadata.promptTokenCount`, `candidatesTokenCount` + `thoughtsTokenCount`, `cachedContentTokenCount`. */
        public fun fromGemini(response: JsonValue): Usage? {
            val u = (response as? JsonValue.Obj)?.get("usageMetadata") as? JsonValue.Obj ?: return null
            val out = (u.long("candidatesTokenCount") ?: 0) + (u.long("thoughtsTokenCount") ?: 0)
            return Usage(u.long("promptTokenCount") ?: 0, out, u.long("cachedContentTokenCount") ?: 0, 1)
        }
    }
}

/** Registro de verificação (ideia do `verification_evidence` do Hermes): comando, exit e hash dos arquivos cobertos. */
public data class Evidence(
    val id: Long,
    val runId: String,
    val command: String,
    val exitCode: Int?,
    val files: Map<String, String>,
    val stale: Boolean,
) {
    val passed: Boolean get() = exitCode == 0
}

/** Relatório final: separa o que foi feito do que foi testado e do que foi validado no aparelho. */
public data class RunReport(
    val editedFiles: List<String>,
    val testsRun: List<String>,
    /** null = nenhum teste rodou depois da última edição. */
    val testsPassed: Boolean?,
    val evidenceFresh: Boolean,
    /** O motor nunca afirma validação em aparelho; só o usuário/roteiro de aparelho pode. */
    val deviceValidated: Boolean = false,
) {
    public fun render(): String = buildString {
        append("Implementado: ").append(if (editedFiles.isEmpty()) "nenhum arquivo alterado" else editedFiles.joinToString()).append('\n')
        append("Testes rodados: ").append(if (testsRun.isEmpty()) "nenhum" else testsRun.joinToString(" | ")).append('\n')
        append("Testes passaram: ").append(
            when (testsPassed) { null -> "sem teste após a última edição"; true -> "sim"; false -> "não" },
        ).append(if (!evidenceFresh && editedFiles.isNotEmpty()) " (evidência velha ou ausente)" else "").append('\n')
        append("Validado no aparelho: ").append(if (deviceValidated) "sim" else "não")
    }
}
