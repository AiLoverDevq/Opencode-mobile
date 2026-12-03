package dev.openport.harness;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Bounded command execution used by the bash tool, distinct from the interactive console. */
public final class ProcessRunner {
  private ProcessRunner() {}

  public static String run(ProcessBuilder builder, int timeoutSeconds) throws Exception {
    Process process = builder.redirectErrorStream(true).start();
    ExecutorService reader = Executors.newSingleThreadExecutor();
    Future<String> output =
        reader.submit(
            () -> {
              StringBuilder result = new StringBuilder();
              char[] buffer = new char[2048];
              int count;
              try (Reader in =
                  new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
                while ((count = in.read(buffer)) != -1) {
                  int remaining = 64000 - result.length();
                  if (remaining > 0) result.append(buffer, 0, Math.min(remaining, count));
                  // Continue draining after truncation so a verbose command cannot deadlock.
                }
              }
              return result.toString();
            });
    try {
      if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS))
        throw new TimeoutException("Comando excedeu " + timeoutSeconds + " segundos.");
      return "exit="
          + process.exitValue()
          + "\n"
          + output.get(5, TimeUnit.SECONDS)
          + "\n[saída limitada a 64 mil caracteres]";
    } finally {
      process.destroyForcibly();
      output.cancel(true);
      reader.shutdownNow();
    }
  }
}
