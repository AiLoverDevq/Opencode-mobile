package dev.openport.harness;

import org.json.*;

/** Explicit equivalents of the recovered tool schemas; mutations always request approval. */
public class Tools {
  public interface Approval {
    boolean allow(String title, String detail) throws Exception;
  }

  public interface Shell {
    String run(String command) throws Exception;
  }

  final Workspace workspace;
  final Approval approval;
  final Shell shell;
  private JSONArray todos = new JSONArray();

  public Tools(Workspace workspace, Approval approval, Shell shell) {
    this.workspace = workspace;
    this.approval = approval;
    this.shell = shell;
  }

  static JSONObject def(String name, String description, String... properties) {
    JSONObject props = new JSONObject();
    for (String key : properties) {
      try {
        props.put(key, Json.obj("type", "string"));
      } catch (JSONException e) {
        throw new IllegalArgumentException(e);
      }
    }
    return Json.obj(
        "name",
        name,
        "description",
        description,
        "parameters",
        Json.obj(
            "type",
            "object",
            "properties",
            props,
            "required",
            new JSONArray(java.util.Arrays.asList(properties)),
            "additionalProperties",
            false));
  }

  public JSONArray definitions() {
    return Json.arr(
        Json.obj(
            "name",
            "read",
            "description",
            "Read a relative UTF-8 file with numbered lines or list directory. offset is one-based,"
                + " default limit 200; use nextOffset to continue.",
            "parameters",
            Json.obj(
                "type",
                "object",
                "required",
                Json.arr("path"),
                "properties",
                Json.obj(
                    "path",
                    Json.obj("type", "string"),
                    "offset",
                    Json.obj("type", "integer", "minimum", 1),
                    "limit",
                    Json.obj("type", "integer", "minimum", 1, "maximum", 500)))),
        def(
            "write",
            "Create or overwrite a relative text file after user approval.",
            "path",
            "content"),
        def(
            "edit",
            "Replace a unique exact text fragment after user approval.",
            "path",
            "oldString",
            "newString"),
        def("glob", "Find files by glob, relative to the workspace.", "pattern"),
        def("grep", "Search text using a regular expression; returns file and line.", "pattern"),
        def(
            "todowrite",
            "Replace the plan. todos is a JSON array string with content and status.",
            "todos"),
        def("todoread", "Read the current plan."),
        def(
            "alpine",
            "Run a command through external Termux, after approval. Requires Termux and"
                + " allow-external-apps.",
            "command"));
  }

  public String execute(String name, JSONObject args) throws Exception {
    switch (name) {
      case "read":
        String path = args.getString("path"), content = workspace.read(path);
        if (workspace.resolve(path).isDirectory()) return content;
        String[] lines = content.split("\\n", -1);
        int offset = Math.max(1, args.optInt("offset", 1)),
            limit = Math.min(500, Math.max(1, args.optInt("limit", 200)));
        StringBuilder page = new StringBuilder();
        int end = Math.min(lines.length, offset - 1 + limit);
        for (int i = offset - 1; i < end; i++) {
          if (page.length() + lines[i].length() > 28000) {
            end = i;
            break;
          }
          page.append(i + 1).append(": ").append(lines[i]).append('\n');
        }
        if (page.length() == 0 && offset <= lines.length && lines[offset - 1].length() > 28000)
          return "Linha muito longa para leitura paginada. Use grep com escopo ou um comando"
                     + " aprovado.";
        page.append("[nextOffset=").append(end < lines.length ? end + 1 : 0).append("]");
        return page.toString();
      case "write":
        if (!approval.allow("Gravar " + args.getString("path"), args.getString("content")))
          return "Usuário recusou a gravação.";
        workspace.write(args.getString("path"), args.getString("content"));
        return "Arquivo gravado.";
      case "edit":
        if (!approval.allow(
            "Editar " + args.getString("path"),
            "- " + args.getString("oldString") + "\n+ " + args.getString("newString")))
          return "Usuário recusou a edição.";
        workspace.edit(
            args.getString("path"),
            args.getString("oldString"),
            args.getString("newString"),
            false);
        return "Arquivo editado.";
      case "glob":
        return workspace.glob(args.getString("pattern"), ".");
      case "grep":
        return workspace.grep(args.getString("pattern"), ".", false, true);
      case "todowrite":
        JSONArray updated = new JSONArray(args.getString("todos"));
        if (updated.length() > 100) throw new IllegalArgumentException("Plano muito extenso.");
        for (int i = 0; i < updated.length(); i++) {
          JSONObject todo = updated.getJSONObject(i);
          todo.getString("content");
          if (!java.util.Arrays.asList("pending", "in_progress", "completed", "cancelled")
              .contains(todo.getString("status")))
            throw new IllegalArgumentException("Status inválido.");
        }
        todos = updated;
        return todos.toString();
      case "todoread":
        return todos.toString();
      case "alpine":
        if (!approval.allow("Executar no Termux", args.getString("command")))
          return "Usuário recusou o comando.";
        return shell.run(args.getString("command"));
      default:
        throw new IllegalArgumentException("Ferramenta desconhecida: " + name);
    }
  }
}
