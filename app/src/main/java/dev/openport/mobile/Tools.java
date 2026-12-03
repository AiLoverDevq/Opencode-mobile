package dev.openport.mobile;

import org.json.*;

/** Explicit equivalents of the recovered tool schemas; mutations always request approval. */
public class Tools {
    public interface Approval { boolean allow(String title, String detail) throws Exception; }
    public interface Shell { String run(String command) throws Exception; }
    final Workspace workspace;
    final Approval approval;
    final Shell shell;
    private JSONArray todos = new JSONArray();
    public Tools(Workspace workspace, Approval approval, Shell shell) { this.workspace = workspace; this.approval = approval; this.shell = shell; }
    static JSONObject def(String name, String description, String... properties) {
        JSONObject props = new JSONObject();
        for (String key : properties) {
            try { props.put(key, Json.obj("type", "string")); } catch (JSONException e) { throw new IllegalArgumentException(e); }
        }
        return Json.obj("name", name, "description", description, "parameters", Json.obj("type", "object", "properties", props, "required", new JSONArray(java.util.Arrays.asList(properties)), "additionalProperties", false));
    }
    public JSONArray definitions() {
        return Json.arr(
            def("read", "Read a relative UTF-8 file (512 KiB maximum) or list directory.", "path"),
            def("write", "Create or overwrite a relative text file after user approval.", "path", "content"),
            def("edit", "Replace a unique exact text fragment after user approval.", "path", "oldString", "newString"),
            def("glob", "Find files by glob, relative to the workspace.", "pattern"),
            def("grep", "Search text using a regular expression; returns file and line.", "pattern"),
            def("todowrite", "Replace the plan. todos is a JSON array string with content and status.", "todos"),
            def("todoread", "Read the current plan."),
            def("alpine", "Run a command through external Termux, after approval. Requires Termux and allow-external-apps.", "command"));
    }
    public String execute(String name, JSONObject args) throws Exception {
        switch (name) {
            case "read": return workspace.read(args.getString("path"));
            case "write":
                if (!approval.allow("Gravar " + args.getString("path"), args.getString("content"))) return "Usuário recusou a gravação.";
                workspace.write(args.getString("path"), args.getString("content")); return "Arquivo gravado.";
            case "edit":
                if (!approval.allow("Editar " + args.getString("path"), "- " + args.getString("oldString") + "\n+ " + args.getString("newString"))) return "Usuário recusou a edição.";
                workspace.edit(args.getString("path"), args.getString("oldString"), args.getString("newString"), false); return "Arquivo editado.";
            case "glob": return workspace.glob(args.getString("pattern"), ".");
            case "grep": return workspace.grep(args.getString("pattern"), ".", false, true);
            case "todowrite":
                JSONArray updated = new JSONArray(args.getString("todos"));
                if (updated.length() > 100) throw new IllegalArgumentException("Plano muito extenso.");
                for (int i=0;i<updated.length();i++) {
                    JSONObject todo = updated.getJSONObject(i);
                    todo.getString("content");
                    if (!java.util.Arrays.asList("pending","in_progress","completed","cancelled").contains(todo.getString("status"))) throw new IllegalArgumentException("Status inválido.");
                }
                todos = updated; return todos.toString();
            case "todoread": return todos.toString();
            case "alpine":
                if (!approval.allow("Executar no Termux", args.getString("command"))) return "Usuário recusou o comando.";
                return shell.run(args.getString("command"));
            default: throw new IllegalArgumentException("Ferramenta desconhecida: " + name);
        }
    }
}
