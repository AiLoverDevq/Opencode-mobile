package dev.openport.harness;

import org.json.*;

/** Recovery of the bounded tool loop that JADX could not produce as valid Java. */
public class AgentSession {
  public interface Events {
    void emit(String actor, String text);
  }

  final Provider provider;
  final Tools tools;
  final String system;
  final Events events;
  final JSONArray history;
  public int maxTurns = 32;

  public AgentSession(
      Provider provider, Tools tools, String system, Events events, JSONArray history) {
    this.provider = provider;
    this.tools = tools;
    this.system = system;
    this.events = events;
    this.history = history;
  }

  public String run(String request) throws Exception {
    if (history.toString().length() > 600000)
      throw new IllegalStateException("Sessão extensa. Inicie uma nova conversa.");
    history.put(Json.obj("role", "user", "content", request));
    for (int turn = 0; turn < maxTurns; turn++) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Cancelado.");
      if (history.toString().length() > 600000)
        throw new IllegalStateException("Contexto extenso. Inicie uma nova conversa.");
      events.emit("Status", "Analisando · rodada " + (turn + 1) + "/" + maxTurns);
      JSONObject message = provider.next(system, history, tools.definitions());
      history.put(message);
      String text = message.isNull("content") ? "" : message.optString("content");
      if (!text.isEmpty()) events.emit("Assistente", text);
      JSONArray calls = message.optJSONArray("tool_calls");
      if (calls == null || calls.length() == 0) return text;
      if (calls.length() > 12)
        throw new IllegalStateException("Resposta excedeu o limite de 12 ferramentas.");
      for (int i = 0; i < calls.length(); i++) {
        JSONObject call = calls.getJSONObject(i), fn = call.getJSONObject("function");
        String name = fn.getString("name"), output;
        events.emit(
            "Status", "Executando " + name + " · ferramenta " + (i + 1) + "/" + calls.length());
        try {
          output = tools.execute(name, new JSONObject(fn.getString("arguments")));
        } catch (InterruptedException e) {
          throw e;
        } catch (Exception e) {
          output = "Erro: " + e.getMessage();
        }
        if (output.length() > 32000) output = output.substring(0, 32000) + "\n[saída truncada]";
        history.put(
            Json.obj(
                "role",
                "tool",
                "tool_call_id",
                call.getString("id"),
                "name",
                name,
                "content",
                output));
        events.emit("Tool · " + name, output);
      }
    }
    throw new IllegalStateException(
        "Limite de rodadas atingido. Revise o plano antes de continuar.");
  }
}
