package dev.openport.harness;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** The upgraded workbench; recovery entry point remains small and independently reviewable. */
public final class WorkbenchActivity extends MainActivity {
  private LocalRuntime runtime;
  private final TerminalSession terminal = new TerminalSession();
  private final StringBuilder terminalBuffer = new StringBuilder();
  private TextView terminalOutput, modelLabel;
  private ScrollView chatScroll, terminalScroll;
  private String currentPage = "Chat";
  private final List<String> commandHistory = new ArrayList<>();
  private int historyIndex;
  private boolean alpineMode;
  private long startedAt;
  private String phase = "Pronto";
  private final Handler timer = new Handler(Looper.getMainLooper());
  private final Runnable tick =
      new Runnable() {
        @Override
        public void run() {
          if (busy) {
            status.setText(
                String.format(
                    java.util.Locale.ROOT, "%s · %ds",
                    phase,
                    (System.currentTimeMillis() - startedAt) / 1000));
            timer.postDelayed(this, 1000);
          }
        }
      };

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    if (workspace == null) return;
    runtime = new LocalRuntime(this, workspace);
    try (InputStream in = getAssets().open("prompts/harness.txt")) {
      system += "\n" + Provider.readBounded(in, 32768);
    } catch (Exception e) {
      toast(e.getMessage());
    }
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private GradientDrawable background(int color, int stroke) {
    GradientDrawable shape = new GradientDrawable();
    shape.setColor(color);
    shape.setCornerRadius(dp(Design.RADIUS));
    if (stroke != 0) shape.setStroke(dp(1), stroke);
    return shape;
  }

  @Override
  protected TextView text(String value) {
    TextView view = super.text(value);
    view.setTextColor(Design.TEXT);
    view.setTextSize(15);
    view.setLineSpacing(dp(3), 1);
    return view;
  }

  @Override
  protected EditText input(String hint, String value) {
    EditText field = super.input(hint, value);
    field.setTextColor(Design.TEXT);
    field.setHintTextColor(Design.MUTED);
    field.setTextSize(15);
    field.setPadding(dp(12), dp(10), dp(12), dp(10));
    field.setBackground(background(Design.SURFACE, Design.LINE));
    return field;
  }

  @Override
  protected Button button(String title, Runnable action) {
    Button view = super.button(title, action);
    view.setAllCaps(false);
    view.setTextSize(12);
    view.setTextColor(Design.ACCENT);
    view.setMinWidth(0);
    view.setMinimumWidth(0);
    view.setPadding(dp(10), dp(4), dp(10), dp(4));
    view.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Design.SURFACE));
    return view;
  }

  @Override
  protected void createLayout() {
    getWindow().setStatusBarColor(Design.BACKGROUND);
    getWindow().setNavigationBarColor(Design.BACKGROUND);
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(dp(12), dp(8), dp(12), dp(8));
    root.setBackgroundColor(Design.BACKGROUND);
    setContentView(root);
    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = text("✳  OpenCode");
    title.setTextSize(22);
    title.setTextColor(Design.ACCENT);
    title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    header.addView(button("Conexão", this::showSettings));
    root.addView(header);
    modelLabel = text(preferences.getString("model", "Configure um modelo para começar"));
    modelLabel.setTextSize(12);
    modelLabel.setTextColor(Design.MUTED);
    root.addView(modelLabel);
    LinearLayout nav = new LinearLayout(this);
    for (String name : new String[] {"Chat", "Terminal", "Arquivos", "Plano"})
      nav.addView(button(name, () -> navigate(name)), new LinearLayout.LayoutParams(0, -2, 1));
    root.addView(nav);
    status = text("● Pronto · ações sensíveis pedem aprovação");
    status.setTextSize(12);
    status.setTextColor(Design.SUCCESS);
    root.addView(status);
    page = new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
  }

  private void navigate(String name) {
    switch (name) {
      case "Chat":
        showChat();
        break;
      case "Terminal":
        showTerminal();
        break;
      case "Plano":
        showPlan();
        break;
      default:
        showFiles();
    }
  }

  private View card(String actor, String value) {
    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(dp(8), dp(6), dp(8), dp(6));
    card.setBackground(background(actor.equals("Você") ? 0xff302a24 : Design.SURFACE, 0));
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.bottomMargin = dp(10);
    card.setLayoutParams(params);
    TextView label = text(actor.toUpperCase(Locale.ROOT));
    label.setTextSize(11);
    label.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    label.setTextColor(actor.startsWith("Explore") ? Design.SUCCESS : Design.ACCENT);
    card.addView(label);
    TextView body = text(value);
    body.setTextSize(actor.contains("Tool") ? 12 : 15);
    if (actor.contains("Tool")) body.setTypeface(Typeface.MONOSPACE);
    if (value.length() > 2000) {
      body.setMaxLines(10);
      body.setEllipsize(android.text.TextUtils.TruncateAt.END);
      Button expand =
          button(
              "Expandir / recolher",
              () -> {
                body.setMaxLines(body.getMaxLines() == 10 ? Integer.MAX_VALUE : 10);
                body.setEllipsize(
                    body.getMaxLines() == 10 ? android.text.TextUtils.TruncateAt.END : null);
              });
      card.addView(body);
      card.addView(expand);
    } else card.addView(body);
    return card;
  }

  @Override
  protected void showChat() {
    currentPage = "Chat";
    page.removeAllViews();
    chatScroll = new ScrollView(this);
    chatScroll.setFillViewport(true);
    transcript = new LinearLayout(this);
    transcript.setOrientation(LinearLayout.VERTICAL);
    transcript.setPadding(0, dp(10), 0, 0);
    chatScroll.addView(transcript);
    page.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1));
    if (entries.length() == 0) {
      transcript.addView(text("Seu espaço de construção"));
      TextView welcome =
          text(
              "Leia o código. Planeje os passos. Execute e confira.\n\n"
                  + "Comece criando um arquivo em Arquivos ou explore a pasta pelo Terminal. O"
                  + " agente pede aprovação antes de alterar ou executar.");
      welcome.setTextColor(Design.MUTED);
      transcript.addView(welcome);
      transcript.addView(
          button("Explorar esta pasta", () -> composer.setText("Explore os arquivos desta pasta e sugira um plano. Não altere nada ainda.")));
    }
    for (int i = 0; i < entries.length(); i++) {
      JSONObject e = entries.optJSONObject(i);
      if (e != null) transcript.addView(card(e.optString("title"), e.optString("body")));
    }
    composer = input("Descreva o que você quer construir…", "");
    composer.setMaxLines(5);
    page.addView(composer);
    LinearLayout actions = new LinearLayout(this);
    actions.addView(button("↑ Enviar", this::send));
    actions.addView(button("■ Parar", this::cancel));
    actions.addView(
        button(
            "Nova conversa",
            () -> {
              if (busy) return;
              new AlertDialog.Builder(this)
                  .setMessage("Limpar a conversa? Arquivos permanecem.")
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
    chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
  }

  @Override
  protected void emit(String actor, String value) {
    runOnUiThread(
        () -> {
          if (actor.equals("Status") || actor.endsWith("· Status")) {
            phase = actor.equals("Status") ? value : actor + " · " + value;
            status.setText(phase);
            return;
          }
          entries.put(Json.obj("title", actor, "body", value));
          if (entries.length() > 300) entries.remove(0);
          if (currentPage.equals("Chat") && transcript != null) {
            transcript.addView(card(actor, value));
            chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
          }
        });
  }

  @Override
  protected void setBusy(boolean value) {
    busy = value;
    if (value) {
      startedAt = System.currentTimeMillis();
      phase = "Preparando contexto";
      timer.post(tick);
    } else {
      timer.removeCallbacks(tick);
      phase = "Pronto";
      status.setText(
          String.format(java.util.Locale.ROOT, "● Pronto · %ds", (System.currentTimeMillis() - startedAt) / 1000));
    }
  }

  @Override
  protected Tools createTools() {
    File todos = new File(getFilesDir(), "todo.json");
    return new HarnessTools(
        workspace,
        this::approve,
        c -> TermuxRunner.execute(this, c),
        c -> ProcessRunner.run(runtime.command(c, runtime.installed()), 90),
        new ChildSessions(
            workspace,
            new Provider(connection()),
            system,
            this::emit,
            new File(getFilesDir(), "child-sessions"),
            todos),
        false,
        todos);
  }

  @Override
  protected void showSettings() {
    currentPage = "Conexão";
    super.showSettings();
    LinearLayout fields = new LinearLayout(this);
    fields.setOrientation(LinearLayout.VERTICAL);
    while (page.getChildCount() > 0) {
      View child = page.getChildAt(0);
      page.removeViewAt(0);
      fields.addView(child);
    }
    ScrollView scroll = new ScrollView(this);
    scroll.addView(fields);
    page.addView(scroll);
  }

  @Override
  protected boolean approve(String title, String detail) throws Exception {
    emit("Status", "Aguardando sua aprovação · " + title);
    return super.approve(title, detail);
  }

  @Override
  protected void showFiles() {
    currentPage = "Arquivos";
    super.showFiles();
    page.addView(
        button(
            "Exportar pasta como ZIP",
            () -> {
              if (busy) {
                toast("Pare o agente antes de exportar.");
                return;
              }
              startActivityForResult(
                  new Intent(Intent.ACTION_CREATE_DOCUMENT)
                      .setType("application/zip")
                      .putExtra(Intent.EXTRA_TITLE, "opencode-workspace.zip")
                      .addCategory(Intent.CATEGORY_OPENABLE),
                  21);
            }));
    page.addView(
        button(
            "Importar arquivo",
            () -> {
              if (busy) return;
              startActivityForResult(
                  new Intent(Intent.ACTION_OPEN_DOCUMENT)
                      .setType("*/*")
                      .addCategory(Intent.CATEGORY_OPENABLE),
                  22);
            }));
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (result != RESULT_OK || data == null || data.getData() == null) return;
    final android.net.Uri uri = data.getData();
    if (request == 21)
      executor.submit(
          () -> {
            try (java.util.zip.ZipOutputStream zip =
                new java.util.zip.ZipOutputStream(getContentResolver().openOutputStream(uri))) {
              long total = 0;
              for (String path : workspace.files(".")) {
                File file = workspace.resolve(path);
                total += file.length();
                if (total > 50L * 1024 * 1024) throw new IOException("Exportação excedeu 50 MiB.");
                zip.putNextEntry(new java.util.zip.ZipEntry(path));
                Files.copy(file.toPath(), zip);
                zip.closeEntry();
              }
              runOnUiThread(() -> toast("Pasta exportada."));
            } catch (Exception e) {
              runOnUiThread(() -> toast(e.getMessage()));
            }
          });
    if (request == 22) {
      EditText path = input("Caminho de destino relativo", "importado.txt");
      new AlertDialog.Builder(this)
          .setTitle("Importar texto UTF-8 (máx. 512 KiB)")
          .setView(path)
          .setNegativeButton("Voltar", null)
          .setPositiveButton(
              "Importar",
              (d, w) -> {
                if (busy) {
                  toast("Pare o agente primeiro.");
                  return;
                }
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                  workspace.write(
                      path.getText().toString(), Provider.readBounded(in, Workspace.MAX_FILE));
                  toast("Arquivo importado.");
                  showFiles();
                } catch (Exception e) {
                  toast(e.getMessage());
                }
              })
          .show();
    }
  }

  private void showPlan() {
    currentPage = "Plano";
    page.removeAllViews();
    ScrollView scroll = new ScrollView(this);
    LinearLayout plan = new LinearLayout(this);
    plan.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(plan);
    page.addView(scroll);
    plan.addView(text("Plano do agente"));
    try {
      File file = new File(getFilesDir(), "todo.json");
      JSONArray todos =
          file.isFile() && file.length() < 64000
              ? new JSONArray(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8))
              : new JSONArray();
      if (todos.length() == 0)
        plan.addView(
            text(
                "Nenhum passo registrado. Peça ao agente um plano para uma tarefa com várias"
                    + " etapas."));
      for (int i = 0; i < todos.length(); i++) {
        JSONObject todo = todos.getJSONObject(i);
        plan.addView(card(todo.getString("status"), todo.getString("content")));
      }
    } catch (Exception e) {
      plan.addView(text(e.getMessage()));
    }
    plan.addView(button("Atualizar", this::showPlan));
  }

  private void showTerminal() {
    currentPage = "Terminal";
    page.removeAllViews();
    page.addView(
        text(
            "Terminal · "
                + (alpineMode ? "Alpine Linux" : "Android shell")
                + " · console sem PTY"));
    LinearLayout controls = new LinearLayout(this);
    controls.addView(button("Iniciar", () -> startTerminal()));
    controls.addView(
        button(
            "Interromper",
            () -> {
              terminal.stop();
              appendTerminal("\n[interrompido; reinicie para continuar]\n");
            }));
    controls.addView(
        button(
            "Limpar",
            () -> {
              terminalBuffer.setLength(0);
              terminalOutput.setText("");
            }));
    page.addView(controls);
    LinearLayout setup = new LinearLayout(this);
    setup.addView(
        button(
            "Instalar Alpine offline",
            () -> {
              if (busy) {
                toast("Pare o agente primeiro.");
                return;
              }
              terminal.stop();
              setBusy(true);
              running =
                  executor.submit(
                      () -> {
                        try {
                          emit("Status", "Extraindo Alpine e validando PRoot");
                          runtime.install();
                          runOnUiThread(
                              () -> {
                                alpineMode = true;
                                appendTerminal("\n[Alpine instalado e validado]\n");
                                showTerminal();
                              });
                        } catch (Exception e) {
                          appendTerminal(
                              "\n[Alpine indisponível: "
                                  + e.getMessage()
                                  + ". O shell Android continua disponível.]\n");
                        } finally {
                          runOnUiThread(() -> setBusy(false));
                        }
                      });
            }));
    setup.addView(
        button(
            "Trocar shell",
            () -> {
              terminal.stop();
              alpineMode = !alpineMode;
              if (alpineMode && !runtime.installed()) {
                alpineMode = false;
                toast("Instale Alpine primeiro.");
              }
              showTerminal();
            }));
    page.addView(setup);
    terminalScroll = new ScrollView(this);
    terminalOutput = text(terminalBuffer.toString());
    terminalOutput.setTypeface(Typeface.MONOSPACE);
    terminalOutput.setTextSize(12);
    terminalOutput.setTextColor(Design.SUCCESS);
    terminalScroll.addView(terminalOutput);
    page.addView(terminalScroll, new LinearLayout.LayoutParams(-1, 0, 1));
    EditText line = input("$ comando ou entrada do programa", "");
    line.setSingleLine(true);
    line.setTypeface(Typeface.MONOSPACE);
    page.addView(line);
    Runnable send =
        () -> {
          if (busy) {
            toast("Pare o agente antes de usar o terminal.");
            return;
          }
          String command = line.getText().toString();
          try {
            startTerminal();
            terminal.send(command);
            appendTerminal("$ " + command + "\n");
            if (!command.isEmpty()) {
              commandHistory.add(command);
              if (commandHistory.size() > 50) commandHistory.remove(0);
            }
            historyIndex = commandHistory.size();
            line.setText("");
          } catch (Exception e) {
            toast(e.getMessage());
          }
        };
    LinearLayout actions = new LinearLayout(this);
    actions.addView(button("Enviar ↵", send));
    actions.addView(
        button(
            "Anterior",
            () -> {
              if (!commandHistory.isEmpty()) {
                historyIndex = Math.max(0, historyIndex - 1);
                line.setText(commandHistory.get(historyIndex));
                line.setSelection(line.length());
              }
            }));
    page.addView(actions);
    line.setOnEditorActionListener(
        (v, a, event) -> {
          if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) {
            send.run();
            return true;
          }
          return false;
        });
    terminalScroll.post(() -> terminalScroll.fullScroll(View.FOCUS_DOWN));
  }

  private void startTerminal() {
    if (busy) {
      toast("Pare o agente primeiro.");
      return;
    }
    try {
      terminal.start(runtime.interactive(alpineMode), this::appendTerminal);
    } catch (Exception e) {
      toast(e.getMessage());
    }
  }

  private void appendTerminal(String value) {
    runOnUiThread(
        () -> {
          terminalBuffer.append(value);
          if (terminalBuffer.length() > 128000)
            terminalBuffer.delete(0, terminalBuffer.length() - 128000);
          if (currentPage.equals("Terminal") && terminalOutput != null) {
            terminalOutput.setText(terminalBuffer);
            terminalScroll.post(() -> terminalScroll.fullScroll(View.FOCUS_DOWN));
          }
        });
  }

  @Override
  protected void send() {
    terminal.stop();
    super.send();
  }

  @Override
  protected void onDestroy() {
    timer.removeCallbacks(tick);
    terminal.close();
    super.onDestroy();
  }
}
