package dev.openport.harness;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/** Provider contracts recovered from m1.C0594d.b/c; one canonical OpenAI-style transcript. */
public final class Provider {
  public interface Transport {
    JSONObject post(Connection config, String path, JSONObject body) throws Exception;
  }

  final Connection config;
  final Transport transport;

  public Provider(Connection config) {
    this(config, Provider::http);
  }

  public Provider(Connection config, Transport transport) {
    this.config = config;
    this.transport = transport;
  }

  public JSONObject next(String system, JSONArray history, JSONArray definitions) throws Exception {
    JSONObject body;
    String path;
    if (config.wire == Connection.Wire.OPENAI) {
      JSONArray messages = Json.arr(Json.obj("role", "system", "content", system));
      for (int i = 0; i < history.length(); i++) {
        JSONObject source = history.getJSONObject(i), clean = new JSONObject();
        for (String key :
            new String[] {
              "role", "content", "tool_calls", "tool_call_id", "name", "reasoning_content"
            }) if (source.has(key)) clean.put(key, source.get(key));
        messages.put(clean);
      }
      JSONArray tools = new JSONArray();
      for (int i = 0; i < definitions.length(); i++)
        tools.put(Json.obj("type", "function", "function", definitions.get(i)));
      body = Json.obj("model", config.model, "messages", messages);
      if (tools.length() > 0) body.put("tools", tools);
      path = "/chat/completions";
    } else if (config.wire == Connection.Wire.ANTHROPIC) {
      JSONArray messages = new JSONArray(), tools = new JSONArray();
      for (int i = 0; i < history.length(); i++) {
        JSONObject message = history.getJSONObject(i);
        String role = message.getString("role");
        JSONArray content = new JSONArray();
        if (role.equals("tool")) {
          role = "user";
          content.put(
              Json.obj(
                  "type",
                  "tool_result",
                  "tool_use_id",
                  message.getString("tool_call_id"),
                  "content",
                  message.optString("content")));
        } else {
          if (!message.optString("content").isEmpty())
            content.put(Json.obj("type", "text", "text", message.optString("content")));
          JSONArray calls = message.optJSONArray("tool_calls");
          if (calls != null)
            for (int j = 0; j < calls.length(); j++) {
              JSONObject call = calls.getJSONObject(j), fn = call.getJSONObject("function");
              content.put(
                  Json.obj(
                      "type",
                      "tool_use",
                      "id",
                      call.getString("id"),
                      "name",
                      fn.getString("name"),
                      "input",
                      new JSONObject(fn.getString("arguments"))));
            }
        }
        if (messages.length() > 0
            && messages.getJSONObject(messages.length() - 1).getString("role").equals(role)) {
          JSONArray previous =
              messages.getJSONObject(messages.length() - 1).getJSONArray("content");
          for (int j = 0; j < content.length(); j++) previous.put(content.get(j));
        } else messages.put(Json.obj("role", role, "content", content));
      }
      for (int i = 0; i < definitions.length(); i++) {
        JSONObject fn = definitions.getJSONObject(i);
        tools.put(
            Json.obj(
                "name",
                fn.getString("name"),
                "description",
                fn.getString("description"),
                "input_schema",
                fn.getJSONObject("parameters")));
      }
      body =
          Json.obj(
              "model", config.model, "max_tokens", 4096, "system", system, "messages", messages);
      if (tools.length() > 0) body.put("tools", tools);
      path = "/messages";
    } else {
      JSONArray contents = new JSONArray();
      for (int i = 0; i < history.length(); i++) {
        JSONObject message = history.getJSONObject(i);
        JSONArray parts = new JSONArray();
        String role = message.getString("role");
        if (role.equals("tool"))
          parts.put(
              Json.obj(
                  "functionResponse",
                  Json.obj(
                      "name",
                      message.getString("name"),
                      "response",
                      Json.obj("output", message.optString("content")))));
        else {
          if (!message.optString("content").isEmpty())
            parts.put(Json.obj("text", message.optString("content")));
          JSONArray calls = message.optJSONArray("tool_calls");
          if (calls != null)
            for (int j = 0; j < calls.length(); j++) {
              JSONObject fn = calls.getJSONObject(j).getJSONObject("function");
              parts.put(
                  Json.obj(
                      "functionCall",
                      Json.obj(
                          "name",
                          fn.getString("name"),
                          "args",
                          new JSONObject(fn.getString("arguments")))));
            }
        }
        if (role.equals("assistant") && message.has("gemini_parts"))
          parts = message.getJSONArray("gemini_parts");
        String targetRole = role.equals("assistant") ? "model" : "user";
        if (contents.length() > 0
            && contents.getJSONObject(contents.length() - 1).getString("role").equals(targetRole)) {
          JSONArray prev = contents.getJSONObject(contents.length() - 1).getJSONArray("parts");
          for (int j = 0; j < parts.length(); j++) prev.put(parts.get(j));
        } else contents.put(Json.obj("role", targetRole, "parts", parts));
      }
      body =
          Json.obj(
              "systemInstruction",
              Json.obj("parts", Json.arr(Json.obj("text", system))),
              "contents",
              contents);
      if (definitions.length() > 0)
        body.put("tools", Json.arr(Json.obj("functionDeclarations", definitions)));
      path = "/models/" + config.model + ":generateContent";
    }
    JSONObject response = transport.post(config, path, body);
    if (config.wire == Connection.Wire.OPENAI)
      return response.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
    StringBuilder text = new StringBuilder();
    JSONArray calls = new JSONArray();
    JSONArray parts =
        config.wire == Connection.Wire.ANTHROPIC
            ? response.getJSONArray("content")
            : response
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts");
    for (int i = 0; i < parts.length(); i++) {
      JSONObject part = parts.getJSONObject(i);
      if (part.has("text") && !part.optBoolean("thought")) text.append(part.getString("text"));
      JSONObject fn = part.optJSONObject("functionCall");
      if (part.optString("type").equals("tool_use"))
        calls.put(call(part.getString("id"), part.getString("name"), part.getJSONObject("input")));
      if (fn != null) calls.put(call("call_" + i, fn.getString("name"), fn.getJSONObject("args")));
    }
    JSONObject result = Json.obj("role", "assistant", "content", text.toString());
    if (calls.length() > 0) result.put("tool_calls", calls);
    if (config.wire == Connection.Wire.GEMINI) result.put("gemini_parts", parts);
    return result;
  }

  private static JSONObject call(String id, String name, JSONObject args) {
    return Json.obj(
        "id",
        id,
        "type",
        "function",
        "function",
        Json.obj("name", name, "arguments", args.toString()));
  }

  static JSONObject http(Connection config, String path, JSONObject body) throws Exception {
    config.validate();
    HttpsURLConnection http = (HttpsURLConnection) new URL(config.base + path).openConnection();
    try {
      http.setInstanceFollowRedirects(false);
      http.setRequestMethod("POST");
      http.setDoOutput(true);
      http.setConnectTimeout(15000);
      http.setReadTimeout(90000);
      http.setRequestProperty("Content-Type", "application/json; charset=utf-8");
      if (config.wire == Connection.Wire.ANTHROPIC) {
        http.setRequestProperty("x-api-key", config.key);
        http.setRequestProperty("anthropic-version", "2023-06-01");
      } else if (config.wire == Connection.Wire.GEMINI)
        http.setRequestProperty("x-goog-api-key", config.key);
      else http.setRequestProperty("Authorization", "Bearer " + config.key);
      try (OutputStream out = http.getOutputStream()) {
        out.write(body.toString().getBytes(StandardCharsets.UTF_8));
      }
      int status = http.getResponseCode();
      if (status < 200 || status >= 300)
        throw new IOException(
            "API retornou HTTP " + status + ". Verifique modelo, URL e credenciais.");
      try (InputStream in = http.getInputStream()) {
        return new JSONObject(readBounded(in, 2 * 1024 * 1024));
      }
    } finally {
      http.disconnect();
    }
  }

  static String readBounded(InputStream in, int limit) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    int count;
    while ((count = in.read(buffer)) != -1) {
      if (out.size() + count > limit) throw new IOException("Resposta acima do limite.");
      out.write(buffer, 0, count);
    }
    return out.toString(StandardCharsets.UTF_8.name());
  }
}
