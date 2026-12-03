package dev.openport.harness;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.*;
import org.json.*;

/** Readable Android entry point reconstructed from MainActivity + obfuscated Compose state. */
public class MainActivity extends Activity {
  protected LinearLayout root, page, transcript;
  protected TextView status;
  protected EditText composer;
  protected Workspace workspace;
  protected final ExecutorService executor = Executors.newSingleThreadExecutor();
  protected Future<?> running;
  protected JSONArray history = new JSONArray(), entries = new JSONArray();
  protected AgentSession session;
  protected Tools tools;
  protected String system;
  protected android.content.SharedPreferences preferences;
  protected boolean busy;

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    preferences = getSharedPreferences("harness-connection", MODE_PRIVATE);
    try {
      workspace = new Workspace(new File(getFilesDir(), "project"));
      if (!new File(getFilesDir(), "initialized").exists()) {
        workspace.write("README.md", "# Projeto local\n\nPasta de trabalho do OpenCode Mobile.\n");
        Files.write(new File(getFilesDir(), "initialized").toPath(), new byte[0]);
      }
      try (InputStream in = getAssets().open("prompts/android.txt")) {
        system = Provider.readBounded(in, 32768);
      }
      File file = new File(getFilesDir(), "harness-session-v1.json");
      if (file.isFile() && file.length() <= 800000) {
        JSONObject stored =
            new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        history =
            stored.optJSONArray("history") == null
                ? new JSONArray()
                : stored.getJSONArray("history");
        entries =
            stored.optJSONArray("entries") == null
                ? new JSONArray()
                : stored.getJSONArray("entries");
      }
      createLayout();
      showChat();
    } catch (Exception e) {
      TextView error = text("Falha ao iniciar: " + e.getMessage());
      setContentView(error);
    }
  }

  protected void createLayout() {
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(16, 24, 16, 16);
    setContentView(root);
    root.addView(text("OpenCode Mobile"));
    LinearLayout nav = new LinearLayout(this);
    nav.addView(button("Chat", this::showChat));
    nav.addView(button("Arquivos", this::showFiles));
    nav.addView(button("Conexão", this::showSettings));
    root.addView(nav);
    status = text("Pronto");
    root.addView(status);
    page = new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
  }

  protected TextView text(String value) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextIsSelectable(true);
    view.setPadding(8, 8, 8, 8);
    return view;
  }

  protected Button button(String title, Runnable action) {
    Button view = new Button(this);
    view.setText(title);
    view.setOnClickListener(v -> action.run());
    return view;
  }

  protected EditText input(String hint, String value) {
    EditText field = new EditText(this);
    field.setHint(hint);
    field.setText(value);
    return field;
  }

  protected void showChat() {
    page.removeAllViews();
    ScrollView scroll = new ScrollView(this);
    transcript = new LinearLayout(this);
    transcript.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(transcript);
    page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    for (int i = 0; i < entries.length(); i++) {
      JSONObject entry = entries.optJSONObject(i);
      if (entry != null)
        transcript.addView(text(entry.optString("title") + "\n" + entry.optString("body")));
    }
    composer = input("O que vamos construir?", "");
    composer.setMaxLines(5);
    page.addView(composer);
    LinearLayout actions = new LinearLayout(this);
    actions.addView(button("Enviar", this::send));
    actions.addView(button("Parar", this::cancel));
    actions.addView(
        button(
            "Nova",
            () -> {
              if (busy) return;
              new AlertDialog.Builder(this)
                  .setMessage("Limpar a conversa? Os arquivos serão mantidos.")
                  .setNegativeButton("Voltar", null)
                  .setPositiveButton(
                      "Limpar",
                      (d, w) -> {
                        history = new JSONArray();
                        entries = new JSONArray();
                        session = null;
                        save();
                        showChat();
                      })
                  .show();
            }));
    page.addView(actions);
    scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
  }

  protected Tools createTools() {
    return new Tools(workspace, this::approve, command -> TermuxRunner.execute(this, command));
  }

  protected AgentSession createSession() throws Exception {
    Connection config = connection();
    config.validate();
    tools = createTools();
    return new AgentSession(new Provider(config), tools, system, this::emit, history);
  }

  protected Connection connection() {
    return new Connection(
        Connection.Wire.valueOf(preferences.getString("wire", "OPENAI")),
        preferences.getString("base", "https://api.openai.com/v1"),
        preferences.getString("model", ""),
        preferences.getString("key", ""));
  }

  protected void send() {
    String request = composer.getText().toString().trim();
    if (busy || request.isEmpty()) return;
    try {
      if (session == null) session = createSession();
    } catch (Exception e) {
      toast(e.getMessage());
      showSettings();
      return;
    }
    composer.setText("");
    emit("Você", request);
    setBusy(true);
    final AgentSession current = session;
    final String checkpoint = history.toString();
    running =
        executor.submit(
            () -> {
              try {
                current.run(request);
              } catch (Exception e) {
                emit(
                    "Erro",
                    e instanceof InterruptedException
                        ? "Execução interrompida. Inicie uma nova conversa."
                        : String.valueOf(e.getMessage()));
                session = null;
                try {
                  history = new JSONArray(checkpoint);
                } catch (JSONException ignored) {
                  history = new JSONArray();
                }
              } finally {
                runOnUiThread(
                    () -> {
                      setBusy(false);
                      save();
                    });
              }
            });
  }

  protected void setBusy(boolean value) {
    busy = value;
    status.setText(value ? "Trabalhando…" : "Pronto");
  }

  protected void cancel() {
    if (running != null) running.cancel(true);
  }

  protected void emit(String actor, String value) {
    runOnUiThread(
        () -> {
          entries.put(Json.obj("title", actor, "body", value));
          if (entries.length() > 300) entries.remove(0);
          if (transcript != null) transcript.addView(text(actor + "\n" + value));
        });
  }

  protected boolean approve(String title, String detail) throws Exception {
    CompletableFuture<Boolean> answer = new CompletableFuture<>();
    final AlertDialog[] dialog = new AlertDialog[1];
    runOnUiThread(
        () -> {
          if (isFinishing() || isDestroyed()) {
            answer.complete(false);
            return;
          }
          dialog[0] =
              new AlertDialog.Builder(this)
                  .setTitle(title)
                  .setMessage(detail)
                  .setPositiveButton("Permitir", (d, w) -> answer.complete(true))
                  .setNegativeButton("Negar", (d, w) -> answer.complete(false))
                  .setOnCancelListener(d -> answer.complete(false))
                  .create();
          dialog[0].show();
        });
    try {
      return answer.get(120, TimeUnit.SECONDS);
    } finally {
      answer.complete(false);
      runOnUiThread(
          () -> {
            if (dialog[0] != null) dialog[0].dismiss();
          });
    }
  }

  protected void save() {
    try {
      String data = Json.obj("history", history, "entries", entries).toString();
      if (data.length() > 780000) throw new IOException("Sessão excedeu o limite de persistência.");
      android.util.AtomicFile file =
          new android.util.AtomicFile(new File(getFilesDir(), "harness-session-v1.json"));
      FileOutputStream out = file.startWrite();
      try {
        out.write(data.getBytes(StandardCharsets.UTF_8));
        file.finishWrite(out);
      } catch (IOException e) {
        file.failWrite(out);
        throw e;
      }
    } catch (Exception e) {
      toast("Não foi possível salvar a sessão: " + e.getMessage());
    }
  }

  protected void showSettings() {
    page.removeAllViews();
    page.addView(text("Conexão com o modelo · chave somente neste dispositivo"));
    Spinner wire = new Spinner(this);
    wire.setAdapter(
        new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_dropdown_item, Connection.Wire.values()));
    wire.setSelection(Connection.Wire.valueOf(preferences.getString("wire", "OPENAI")).ordinal());
    page.addView(wire);
    EditText base =
        input("URL da API com versão", preferences.getString("base", "https://api.openai.com/v1"));
    EditText model = input("ID do modelo", preferences.getString("model", ""));
    EditText key = input("Chave da API", preferences.getString("key", ""));
    key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    page.addView(base);
    page.addView(model);
    page.addView(key);
    page.addView(
        text(
            "OpenAI / OpenRouter / OpenCode: formato OPENAI.\n"
                + "Anthropic: https://api.anthropic.com/v1\n"
                + "Gemini: https://generativelanguage.googleapis.com/v1beta\n"
                + "Não há modelo ou crédito de API incluído."));
    page.addView(
        button(
            "Salvar",
            () -> {
              if (busy) {
                toast("Pare a execução primeiro.");
                return;
              }
              try {
                new Connection(
                        (Connection.Wire) wire.getSelectedItem(),
                        base.getText().toString().trim(),
                        model.getText().toString().trim(),
                        key.getText().toString().trim())
                    .validate();
                preferences
                    .edit()
                    .putString("wire", wire.getSelectedItem().toString())
                    .putString("base", base.getText().toString().trim())
                    .putString("model", model.getText().toString().trim())
                    .putString("key", key.getText().toString().trim())
                    .apply();
                session = null;
                toast("Conexão salva.");
                showChat();
              } catch (Exception e) {
                toast(e.getMessage());
              }
            }));
  }

  protected void showFiles() {
    page.removeAllViews();
    page.addView(text("Pasta local privada · caminhos relativos"));
    EditText path = input("Caminho do arquivo", "README.md");
    page.addView(path);
    EditText content = input("Conteúdo", "");
    content.setGravity(Gravity.TOP);
    content.setTypeface(android.graphics.Typeface.MONOSPACE);
    content.setTextSize(13);
    page.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
    page.addView(
        button(
            "Abrir",
            () -> {
              try {
                content.setText(workspace.read(path.getText().toString()));
              } catch (Exception e) {
                toast(e.getMessage());
              }
            }));
    page.addView(
        button(
            "Salvar arquivo",
            () -> {
              if (busy) {
                toast("Pare o agente antes de editar.");
                return;
              }
              new AlertDialog.Builder(this)
                  .setMessage("Gravar " + path.getText() + "?")
                  .setNegativeButton("Voltar", null)
                  .setPositiveButton(
                      "Gravar",
                      (d, w) -> {
                        try {
                          workspace.write(path.getText().toString(), content.getText().toString());
                          toast("Gravado.");
                        } catch (Exception e) {
                          toast(e.getMessage());
                        }
                      })
                  .show();
            }));
    page.addView(
        button(
            "Listar arquivos",
            () -> {
              try {
                content.setText(String.join("\n", workspace.files(".")));
              } catch (Exception e) {
                toast(e.getMessage());
              }
            }));
  }

  protected void toast(String message) {
    Toast.makeText(this, message, Toast.LENGTH_LONG).show();
  }

  @Override
  protected void onDestroy() {
    cancel();
    executor.shutdownNow();
    super.onDestroy();
  }
}
