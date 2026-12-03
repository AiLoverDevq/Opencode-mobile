package dev.openport.harness

import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class Connection(@JvmField val wire: Wire, base: String, @JvmField val model: String, @JvmField val key: String) {
    enum class Wire { OPENAI, ANTHROPIC, GEMINI }
    @JvmField val base = base.trimEnd('/')
    fun validate() {
        val url = URL(base)
        require(url.protocol == "https" && url.host.isNotEmpty() && url.userInfo == null && url.query == null && url.ref == null) {
            "A URL da API deve usar HTTPS, sem credenciais, query ou fragmento."
        }
        require(model.isNotBlank() && key.isNotBlank()) { "Configure o modelo e a chave da API." }
        require(wire != Wire.GEMINI || model.matches(Regex("[a-zA-Z0-9._-]+"))) { "Modelo Gemini inválido." }
    }
    override fun toString() = "$wire / $model" // Never expose credentials in logs.
}

object Json {
    @JvmStatic fun obj(vararg pairs: Any?): JSONObject = JSONObject().apply {
        for (i in pairs.indices step 2) put(pairs[i] as String, pairs[i + 1])
    }
    @JvmStatic fun arr(vararg values: Any?): JSONArray = JSONArray().apply { values.forEach { put(it) } }
}

/** Same canonical transcript and three wire protocols as the previous Android adapter. */
class Provider @JvmOverloads constructor(private val config: Connection, private val transport: Transport = Transport(::http)) {
    fun interface Transport { @Throws(Exception::class) fun post(config: Connection, path: String, body: JSONObject): JSONObject }

    fun next(system: String, history: JSONArray, definitions: JSONArray): JSONObject {
        val body: JSONObject
        val path: String
        when (config.wire) {
            Connection.Wire.OPENAI -> {
                val messages = Json.arr(Json.obj("role", "system", "content", system))
                for (i in 0 until history.length()) {
                    val source = history.getJSONObject(i)
                    messages.put(JSONObject().apply {
                        for (key in listOf("role", "content", "tool_calls", "tool_call_id", "name", "reasoning_content"))
                            if (source.has(key)) put(key, source.get(key))
                    })
                }
                val tools = JSONArray()
                for (i in 0 until definitions.length()) tools.put(Json.obj("type", "function", "function", definitions.get(i)))
                body = Json.obj("model", config.model, "messages", messages)
                if (tools.length() > 0) body.put("tools", tools)
                path = "/chat/completions"
            }
            Connection.Wire.ANTHROPIC -> {
                val messages = JSONArray()
                val tools = JSONArray()
                for (i in 0 until history.length()) {
                    val message = history.getJSONObject(i)
                    var role = message.getString("role")
                    val content = JSONArray()
                    if (role == "tool") {
                        role = "user"
                        content.put(Json.obj("type", "tool_result", "tool_use_id", message.getString("tool_call_id"), "content", message.optString("content")))
                    } else {
                        if (message.optString("content").isNotEmpty()) content.put(Json.obj("type", "text", "text", message.optString("content")))
                        message.optJSONArray("tool_calls")?.let { calls ->
                            for (j in 0 until calls.length()) {
                                val call = calls.getJSONObject(j)
                                val fn = call.getJSONObject("function")
                                content.put(Json.obj("type", "tool_use", "id", call.getString("id"), "name", fn.getString("name"), "input", JSONObject(fn.getString("arguments"))))
                            }
                        }
                    }
                    if (messages.length() > 0 && messages.getJSONObject(messages.length() - 1).getString("role") == role) {
                        val previous = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
                        for (j in 0 until content.length()) previous.put(content.get(j))
                    } else messages.put(Json.obj("role", role, "content", content))
                }
                for (i in 0 until definitions.length()) {
                    val fn = definitions.getJSONObject(i)
                    tools.put(Json.obj("name", fn.getString("name"), "description", fn.getString("description"), "input_schema", fn.getJSONObject("parameters")))
                }
                body = Json.obj("model", config.model, "max_tokens", 4096, "system", system, "messages", messages)
                if (tools.length() > 0) body.put("tools", tools)
                path = "/messages"
            }
            Connection.Wire.GEMINI -> {
                val contents = JSONArray()
                for (i in 0 until history.length()) {
                    val message = history.getJSONObject(i)
                    val role = message.getString("role")
                    var parts = JSONArray()
                    if (role == "tool") parts.put(Json.obj("functionResponse", Json.obj("name", message.getString("name"), "response", Json.obj("output", message.optString("content")))))
                    else {
                        if (message.optString("content").isNotEmpty()) parts.put(Json.obj("text", message.optString("content")))
                        message.optJSONArray("tool_calls")?.let { calls ->
                            for (j in 0 until calls.length()) {
                                val fn = calls.getJSONObject(j).getJSONObject("function")
                                parts.put(Json.obj("functionCall", Json.obj("name", fn.getString("name"), "args", JSONObject(fn.getString("arguments")))))
                            }
                        }
                    }
                    // Gemini's opaque thoughtSignature must round-trip unchanged.
                    if (role == "assistant" && message.has("gemini_parts")) parts = message.getJSONArray("gemini_parts")
                    val targetRole = if (role == "assistant") "model" else "user"
                    if (contents.length() > 0 && contents.getJSONObject(contents.length() - 1).getString("role") == targetRole) {
                        val previous = contents.getJSONObject(contents.length() - 1).getJSONArray("parts")
                        for (j in 0 until parts.length()) previous.put(parts.get(j))
                    } else contents.put(Json.obj("role", targetRole, "parts", parts))
                }
                body = Json.obj("systemInstruction", Json.obj("parts", Json.arr(Json.obj("text", system))), "contents", contents)
                if (definitions.length() > 0) body.put("tools", Json.arr(Json.obj("functionDeclarations", definitions)))
                path = "/models/${config.model}:generateContent"
            }
        }
        val response = transport.post(config, path, body)
        if (config.wire == Connection.Wire.OPENAI) return response.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val parts = if (config.wire == Connection.Wire.ANTHROPIC) response.getJSONArray("content")
            else response.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        val text = StringBuilder()
        val calls = JSONArray()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            if (part.has("text") && !part.optBoolean("thought")) text.append(part.getString("text"))
            if (part.optString("type") == "tool_use") calls.put(call(part.getString("id"), part.getString("name"), part.getJSONObject("input")))
            part.optJSONObject("functionCall")?.let { calls.put(call("call_$i", it.getString("name"), it.getJSONObject("args"))) }
        }
        return Json.obj("role", "assistant", "content", text.toString()).apply {
            if (calls.length() > 0) put("tool_calls", calls)
            if (config.wire == Connection.Wire.GEMINI) put("gemini_parts", parts)
        }
    }

    companion object {
        private fun call(id: String, name: String, args: JSONObject) =
            Json.obj("id", id, "type", "function", "function", Json.obj("name", name, "arguments", args.toString()))
        private fun http(config: Connection, path: String, body: JSONObject): JSONObject {
            config.validate()
            val http = URL(config.base + path).openConnection() as HttpsURLConnection
            try {
                http.instanceFollowRedirects = false
                http.requestMethod = "POST"
                http.doOutput = true
                http.connectTimeout = 15000
                http.readTimeout = 90000
                http.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                when (config.wire) {
                    Connection.Wire.ANTHROPIC -> { http.setRequestProperty("x-api-key", config.key); http.setRequestProperty("anthropic-version", "2023-06-01") }
                    Connection.Wire.GEMINI -> http.setRequestProperty("x-goog-api-key", config.key)
                    else -> http.setRequestProperty("Authorization", "Bearer ${config.key}")
                }
                http.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val status = http.responseCode
                if (status !in 200..299) throw IOException("API retornou HTTP $status. Verifique modelo, URL e credenciais.")
                return http.inputStream.use { JSONObject(readBounded(it, 2 * 1024 * 1024)) }
            } finally { http.disconnect() }
        }
        @JvmStatic fun readBounded(input: InputStream, limit: Int): String {
            val out = ByteArrayOutputStream()
            val bytes = ByteArray(8192)
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                if (out.size() + count > limit) throw IOException("Resposta acima do limite.")
                out.write(bytes, 0, count)
            }
            return out.toString("UTF-8")
        }
    }
}
