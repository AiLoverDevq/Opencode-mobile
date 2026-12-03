package dev.openport.harness;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import org.json.JSONArray;

/**
 * Independently testable bounded delegation, no Android/UI dependency. Each child has fresh
 * context.
 */
public final class ChildSessions implements HarnessTools.Delegate {
  private final Workspace workspace;
  private final Provider provider;
  private final String system;
  private final AgentSession.Events events;
  private final File directory, todoFile;
  private int spawned;

  public ChildSessions(
      Workspace workspace,
      Provider provider,
      String system,
      AgentSession.Events events,
      File directory,
      File todoFile) {
    this.workspace = workspace;
    this.provider = provider;
    this.system = system;
    this.events = events;
    this.directory = directory;
    this.todoFile = todoFile;
  }

  @Override
  public String task(String description, String prompt) throws Exception {
    if (description.length() > 200 || prompt.length() > 20000)
      throw new IllegalArgumentException("Objetivo do subagente muito extenso.");
    if (++spawned > 3)
      throw new IllegalStateException(
          "Limite de 3 subagentes por sessão. Integre os resultados antes de continuar.");
    String id = "child_" + UUID.randomUUID().toString().substring(0, 8);
    events.emit(
        "Explore · " + id, "Iniciando: " + description + "\nSomente leitura · sessão isolada");
    JSONArray history = new JSONArray();
    HarnessTools tools =
        new HarnessTools(
            workspace,
            (t, d) -> false,
            c -> {
              throw new SecurityException();
            },
            c -> {
              throw new SecurityException();
            },
            (d, p) -> {
              throw new SecurityException("Sem delegação aninhada.");
            },
            true,
            todoFile);
    AgentSession child =
        new AgentSession(
            provider,
            tools,
            system
                + "\n"
                + "You are Explore, a read-only child. Investigate only the assigned objective."
                + " Cite file paths and return a concise summary. No writes/shell/nesting.",
            (actor, text) -> events.emit("Explore " + id + " · " + actor, text),
            history);
    child.maxTurns = 8;
    Files.createDirectories(directory.toPath());
    try {
      return "session_id=" + id + "\n" + child.run(description + "\n" + prompt);
    } finally {
      if (history.toString().length() < 600000)
        Files.write(
            new File(directory, id + ".json").toPath(),
            history.toString().getBytes(StandardCharsets.UTF_8));
      events.emit(
          "Explore · " + id, "Investigação encerrada. Histórico separado salvo no dispositivo.");
    }
  }
}
