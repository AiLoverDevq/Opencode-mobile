package dev.openport.harness.engine

import java.util.concurrent.atomic.AtomicInteger

/** Resultado de um handler, antes de virar envelope. */
public data class HandlerOutput(
    val output: String,
    val exitCode: Int? = null,
    val status: ToolStatus = ToolStatus.OK,
    val errorCode: String? = null,
)

/**
 * Chamada já validada e resolvida, ainda sem efeito. É o que a política avalia.
 * [writeTargets] são as chaves de workspace que a chamada altera; [command] é o comando de shell, se houver.
 */
public class ToolInvocation(
    public val title: String,
    public val detail: String,
    public val summary: String,
    public val writeTargets: List<String> = emptyList(),
    public val command: String? = null,
    public val url: String? = null,
    public val run: (ExecutionContext) -> HandlerOutput,
)

public class ExecutionContext(public val callId: String, public val cancel: CancellationSignal)

/** Contrato de uma ferramenta: schema estrito, classe de efeito e preparação sem efeito. */
public class ToolSpec(
    public val name: String,
    public val description: String,
    public val effect: EffectClass,
    public val schema: Schema.Obj,
    /** Resolve e valida a chamada; não pode ter efeito. Pode lançar [PolicyViolation] ou [VersionConflict]. */
    public val prepare: (JsonValue.Obj) -> ToolInvocation,
) {
    public fun definition(): ToolDefinition =
        ToolDefinition(name, description, effect, Json.write(schema.toJson()))
}

/** Registro único de ferramentas (ideia do ToolRegistry do Hermes). */
public class ToolRegistry {
    private val specs = LinkedHashMap<String, ToolSpec>()

    /** Quantas vezes algum handler rodou (usado pelos testes para provar "0 handlers"). */
    internal val handlerInvocations: AtomicInteger = AtomicInteger()

    @Synchronized
    public fun register(spec: ToolSpec) {
        require(NAME.matches(spec.name)) { "Nome de ferramenta inválido: ${spec.name}" }
        require(spec.name !in specs) { "Ferramenta duplicada: ${spec.name}" }
        specs[spec.name] = spec
    }

    @Synchronized
    public operator fun get(name: String): ToolSpec? = specs[name]

    @Synchronized
    public fun all(): List<ToolSpec> = specs.values.toList()

    private companion object {
        val NAME = Regex("^[a-z][a-z0-9_]{0,63}$")
    }
}
