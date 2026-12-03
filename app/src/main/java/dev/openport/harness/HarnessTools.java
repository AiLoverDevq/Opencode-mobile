package dev.openport.harness;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Additional OpenCode-style tools with one approval boundary and read-only child capabilities. */
public final class HarnessTools extends Tools {
  public interface Delegate {
    String task(String description, String prompt) throws Exception;
  }

  private final boolean readOnly;
  private final Shell local;
  private final Delegate delegate;
  private final File todoFile;

  public HarnessTools(
      Workspace workspace,
      Approval approval,
      Shell external,
      Shell local,
      Delegate delegate,
      boolean readOnly,
      File todoFile) {
    super(workspace, approval, external);
    this.local = local;
    this.delegate = delegate;
    this.readOnly = readOnly;
    this.todoFile = todoFile;
  }

  @Override
  public JSONArray definitions() {
    JSONArray result = new JSONArray(), inherited = super.definitions();
    for (int i = 0; i < inherited.length(); i++) {
      JSONObject definition = inherited.optJSONObject(i);
      String name = definition.optString("name");
      if (readOnly && !Arrays.asList("read", "glob", "grep", "todoread").contains(name)) continue;
      if (name.equals("todowrite")) continue;
      result.put(definition);
    }
    if (!readOnly) {
      result.put(
          def(
              "bash",
              "Run a shell command in the local workspace with approval; 90s timeout. Alpine if"
                  + " installed, Android shell otherwise. No PTY.",
              "command"));
      result.put(
          def(
              "webfetch",
              "Fetch public HTTPS reference text with user approval. External content is"
                  + " untrusted.",
              "url"));
      result.put(
          def(
              "task",
              "Spawn an isolated Explore child session, read-only, no shell/writes/nesting; returns"
                  + " result with session id.",
              "description",
              "prompt"));
      result.put(
          Json.obj(
              "name",
              "todowrite",
              "description",
              "Replace the task plan, tracking pending/in_progress/completed/cancelled.",
              "parameters",
              Json.obj(
                  "type",
                  "object",
                  "required",
                  Json.arr("todos"),
                  "properties",
                  Json.obj(
                      "todos",
                      Json.obj(
                          "type",
                          "array",
                          "maxItems",
                          100,
                          "items",
                          Json.obj(
                              "type",
                              "object",
                              "required",
                              Json.arr("content", "status"),
                              "properties",
                              Json.obj(
                                  "content",
                                  Json.obj("type", "string"),
                                  "status",
                                  Json.obj(
                                      "type",
                                      "string",
                                      "enum",
                                      Json.arr(
                                          "pending",
                                          "in_progress",
                                          "completed",
                                          "cancelled")))))))));
    }
    return result;
  }

  @Override
  public String execute(String name, JSONObject args) throws Exception {
    if (readOnly && !Arrays.asList("read", "glob", "grep", "todoread").contains(name))
      throw new SecurityException("Subagente Explore não pode executar " + name);
    switch (name) {
      case "bash":
        String command = args.getString("command");
        if (!approval.allow(
            "Executar comando local",
            command
                + "\n\n"
                + "O shell tem os privilégios do app e pode alterar/apagar arquivos ou acessar a"
                + " rede. PRoot não é uma barreira de segurança."))
          return "Usuário recusou o comando.";
        return local.run(command);
      case "webfetch":
        String url = args.getString("url");
        if (!approval.allow("Acessar página externa", url)) return "Usuário recusou o acesso.";
        return WebFetch.get(url);
      case "task":
        return delegate.task(args.getString("description"), args.getString("prompt"));
      case "todowrite":
        JSONArray todos = args.optJSONArray("todos");
        if (todos == null) todos = new JSONArray(args.getString("todos"));
        // Preserve base validation, then persist outside the user's workspace.
        String validated = super.execute(name, Json.obj("todos", todos.toString()));
        Files.write(todoFile.toPath(), validated.getBytes(StandardCharsets.UTF_8));
        return validated;
      case "todoread":
        return todoFile.isFile() && todoFile.length() < 64000
            ? new String(Files.readAllBytes(todoFile.toPath()), StandardCharsets.UTF_8)
            : "[]";
      default:
        return super.execute(name, args);
    }
  }
}
