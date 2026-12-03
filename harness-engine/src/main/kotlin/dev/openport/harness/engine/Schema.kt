package dev.openport.harness.engine

/**
 * Subconjunto estrito de JSON Schema usado pelos contratos de ferramenta.
 * Ideia do registro do Hermes (validar argumentos antes do handler), reimplementada aqui.
 * Todo objeto é fechado: propriedade desconhecida é erro (additionalProperties=false).
 */
public sealed class Schema {
    public abstract val description: String?
    public abstract fun toJson(): JsonValue.Obj

    public data class Str(
        override val description: String? = null,
        val minLength: Int = 0,
        val maxLength: Int = Int.MAX_VALUE,
        val enum: List<String>? = null,
    ) : Schema() {
        override fun toJson(): JsonValue.Obj = Json.obj(
            *listOfNotNull(
                "type" to "string",
                description?.let { "description" to it },
                if (minLength > 0) "minLength" to minLength else null,
                if (maxLength != Int.MAX_VALUE) "maxLength" to maxLength else null,
                enum?.let { "enum" to it },
            ).toTypedArray(),
        )
    }

    public data class Int64(
        override val description: String? = null,
        val minimum: Long? = null,
        val maximum: Long? = null,
    ) : Schema() {
        override fun toJson(): JsonValue.Obj = Json.obj(
            *listOfNotNull(
                "type" to "integer",
                description?.let { "description" to it },
                minimum?.let { "minimum" to it },
                maximum?.let { "maximum" to it },
            ).toTypedArray(),
        )
    }

    public data class Bool(override val description: String? = null) : Schema() {
        override fun toJson(): JsonValue.Obj =
            Json.obj(*listOfNotNull("type" to "boolean", description?.let { "description" to it }).toTypedArray())
    }

    public data class Arr(
        val items: Schema,
        override val description: String? = null,
        val maxItems: Int = Int.MAX_VALUE,
    ) : Schema() {
        override fun toJson(): JsonValue.Obj = Json.obj(
            *listOfNotNull(
                "type" to "array",
                description?.let { "description" to it },
                "items" to items.toJson(),
                if (maxItems != Int.MAX_VALUE) "maxItems" to maxItems else null,
            ).toTypedArray(),
        )
    }

    public data class Obj(
        val properties: Map<String, Schema>,
        val required: Set<String> = emptySet(),
        override val description: String? = null,
    ) : Schema() {
        init {
            require(properties.keys.containsAll(required)) { "required fora de properties: ${required - properties.keys}" }
        }

        override fun toJson(): JsonValue.Obj = Json.obj(
            *listOfNotNull(
                "type" to "object",
                description?.let { "description" to it },
                "properties" to JsonValue.Obj(properties.mapValues { it.value.toJson() }),
                "required" to required.toList(),
                "additionalProperties" to false,
            ).toTypedArray(),
        )
    }

    /** Retorna a lista de erros (vazia = válido). Nunca lança. */
    public fun validate(value: JsonValue, path: String = "$"): List<String> {
        val errors = ArrayList<String>()
        check(this, value, path, errors)
        return errors
    }

    private companion object {
        fun check(schema: Schema, value: JsonValue, path: String, errors: MutableList<String>) {
            when (schema) {
                is Str -> {
                    if (value !is JsonValue.Str) { errors += "$path: esperava string, veio ${value.typeName()}"; return }
                    if (value.value.length < schema.minLength) errors += "$path: texto curto demais"
                    if (value.value.length > schema.maxLength) errors += "$path: texto maior que ${schema.maxLength}"
                    if (schema.enum != null && value.value !in schema.enum) errors += "$path: valor fora de ${schema.enum}"
                }
                is Int64 -> {
                    val n = (value as? JsonValue.Num)?.toLongOrNull()
                    if (n == null) { errors += "$path: esperava inteiro, veio ${value.typeName()}"; return }
                    if (schema.minimum != null && n < schema.minimum) errors += "$path: menor que ${schema.minimum}"
                    if (schema.maximum != null && n > schema.maximum) errors += "$path: maior que ${schema.maximum}"
                }
                is Bool -> if (value !is JsonValue.Bool) errors += "$path: esperava boolean, veio ${value.typeName()}"
                is Arr -> {
                    if (value !is JsonValue.Arr) { errors += "$path: esperava array, veio ${value.typeName()}"; return }
                    if (value.items.size > schema.maxItems) errors += "$path: mais de ${schema.maxItems} itens"
                    value.items.forEachIndexed { i, item -> check(schema.items, item, "$path[$i]", errors) }
                }
                is Obj -> {
                    if (value !is JsonValue.Obj) { errors += "$path: esperava object, veio ${value.typeName()}"; return }
                    for (key in value.fields.keys) if (key !in schema.properties) errors += "$path: propriedade desconhecida '$key'"
                    for (key in schema.required) if (key !in value.fields) errors += "$path: falta '$key'"
                    for ((key, sub) in schema.properties) value.fields[key]?.let { check(sub, it, "$path.$key", errors) }
                }
            }
        }
    }
}
