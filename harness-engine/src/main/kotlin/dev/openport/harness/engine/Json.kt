package dev.openport.harness.engine

/**
 * JSON mínimo e estrito, sem dependências (o motor precisa rodar igual na JVM e no Android).
 * Números guardam o texto original para não perder precisão ao validar inteiros.
 */
public sealed interface JsonValue {
    public data object Null : JsonValue
    public data class Bool(val value: Boolean) : JsonValue
    public data class Num(val raw: String) : JsonValue {
        public val isInteger: Boolean get() = raw.none { it == '.' || it == 'e' || it == 'E' }
        public fun toLongOrNull(): Long? = if (isInteger) raw.toLongOrNull() else null
        public fun toDouble(): Double = raw.toDouble()
    }
    public data class Str(val value: String) : JsonValue
    public data class Arr(val items: List<JsonValue>) : JsonValue
    public data class Obj(val fields: Map<String, JsonValue>) : JsonValue {
        public operator fun get(key: String): JsonValue? = fields[key]
        public fun string(key: String): String? = (fields[key] as? Str)?.value
        public fun long(key: String): Long? = (fields[key] as? Num)?.toLongOrNull()
        public fun bool(key: String): Boolean? = (fields[key] as? Bool)?.value
        public fun array(key: String): List<JsonValue>? = (fields[key] as? Arr)?.items
    }

    public fun typeName(): String = when (this) {
        Null -> "null"
        is Bool -> "boolean"
        is Num -> if (isInteger) "integer" else "number"
        is Str -> "string"
        is Arr -> "array"
        is Obj -> "object"
    }
}

public class JsonParseException(message: String) : IllegalArgumentException(message)

public object Json {
    private const val MAX_DEPTH = 64

    public fun parse(text: String): JsonValue {
        val parser = Parser(text)
        val value = parser.value(0)
        parser.skipWs()
        if (parser.pos != text.length) throw JsonParseException("Conteúdo extra após o JSON na posição ${parser.pos}")
        return value
    }

    public fun obj(vararg pairs: Pair<String, Any?>): JsonValue.Obj =
        JsonValue.Obj(linkedMapOf(*pairs.map { it.first to of(it.second) }.toTypedArray()))

    public fun of(value: Any?): JsonValue = when (value) {
        null -> JsonValue.Null
        is JsonValue -> value
        is Boolean -> JsonValue.Bool(value)
        is Int, is Long, is Short, is Byte -> JsonValue.Num(value.toString())
        is Double, is Float -> JsonValue.Num(value.toString())
        is String -> JsonValue.Str(value)
        is List<*> -> JsonValue.Arr(value.map { of(it) })
        is Map<*, *> -> JsonValue.Obj(value.entries.associate { it.key.toString() to of(it.value) })
        else -> throw IllegalArgumentException("Tipo sem JSON: ${value::class.java.name}")
    }

    /** Serialização estável: com [sortKeys] gera a forma canônica usada nos hashes de aprovação. */
    public fun write(value: JsonValue, sortKeys: Boolean = false): String =
        StringBuilder().also { append(it, value, sortKeys) }.toString()

    private fun append(out: StringBuilder, value: JsonValue, sortKeys: Boolean) {
        when (value) {
            JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(value.value)
            is JsonValue.Num -> out.append(value.raw)
            is JsonValue.Str -> quote(out, value.value)
            is JsonValue.Arr -> {
                out.append('[')
                value.items.forEachIndexed { i, item -> if (i > 0) out.append(','); append(out, item, sortKeys) }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                val entries = if (sortKeys) value.fields.entries.sortedBy { it.key } else value.fields.entries
                entries.forEachIndexed { i, e ->
                    if (i > 0) out.append(',')
                    quote(out, e.key); out.append(':'); append(out, e.value, sortKeys)
                }
                out.append('}')
            }
        }
    }

    private fun quote(out: StringBuilder, s: String) {
        out.append('"')
        for (c in s) when (c) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else -> if (c < ' ' || c == '\u2028' || c == '\u2029') out.append("\\u%04x".format(c.code)) else out.append(c)
        }
        out.append('"')
    }

    private class Parser(val s: String) {
        var pos = 0

        fun skipWs() { while (pos < s.length && s[pos] in " \t\r\n") pos++ }

        fun fail(msg: String): Nothing = throw JsonParseException("$msg na posição $pos")

        fun value(depth: Int): JsonValue {
            if (depth > MAX_DEPTH) fail("JSON aninhado demais")
            skipWs()
            if (pos >= s.length) fail("JSON incompleto")
            return when (val c = s[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> JsonValue.Str(str())
                't' -> literal("true", JsonValue.Bool(true))
                'f' -> literal("false", JsonValue.Bool(false))
                'n' -> literal("null", JsonValue.Null)
                else -> if (c == '-' || c.isDigit()) num() else fail("Caractere inesperado '$c'")
            }
        }

        fun literal(word: String, v: JsonValue): JsonValue {
            if (!s.startsWith(word, pos)) fail("Literal inválido")
            pos += word.length
            return v
        }

        fun obj(depth: Int): JsonValue.Obj {
            pos++
            val map = LinkedHashMap<String, JsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == '}') { pos++; return JsonValue.Obj(map) }
            while (true) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') fail("Esperava chave")
                val key = str()
                if (map.containsKey(key)) fail("Chave duplicada '$key'")
                skipWs()
                if (pos >= s.length || s[pos] != ':') fail("Esperava ':'")
                pos++
                map[key] = value(depth + 1)
                skipWs()
                if (pos >= s.length) fail("Objeto incompleto")
                when (s[pos++]) {
                    ',' -> continue
                    '}' -> return JsonValue.Obj(map)
                    else -> { pos--; fail("Esperava ',' ou '}'") }
                }
            }
        }

        fun arr(depth: Int): JsonValue.Arr {
            pos++
            val list = ArrayList<JsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == ']') { pos++; return JsonValue.Arr(list) }
            while (true) {
                list += value(depth + 1)
                skipWs()
                if (pos >= s.length) fail("Lista incompleta")
                when (s[pos++]) {
                    ',' -> continue
                    ']' -> return JsonValue.Arr(list)
                    else -> { pos--; fail("Esperava ',' ou ']'") }
                }
            }
        }

        fun str(): String {
            pos++
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) fail("Texto sem fim")
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= s.length) fail("Escape incompleto")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) fail("Escape unicode incompleto")
                                val hex = s.substring(pos, pos + 4)
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: fail("Escape unicode inválido"))
                                pos += 4
                            }
                            else -> fail("Escape inválido '\\$e'")
                        }
                    }
                    c < ' ' -> fail("Caractere de controle em texto")
                    else -> sb.append(c)
                }
            }
        }

        fun num(): JsonValue.Num {
            val start = pos
            if (s[pos] == '-') pos++
            if (pos >= s.length) fail("Número inválido")
            if (s[pos] == '0') pos++ else if (s[pos].isDigit()) { while (pos < s.length && s[pos].isDigit()) pos++ } else fail("Número inválido")
            if (pos < s.length && s[pos] == '.') {
                pos++
                if (pos >= s.length || !s[pos].isDigit()) fail("Número inválido")
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= s.length || !s[pos].isDigit()) fail("Número inválido")
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            return JsonValue.Num(s.substring(start, pos))
        }
    }
}
