package dev.openport.harness;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Line-oriented live shell. It preserves cwd/environment, but deliberately does not pretend to be a
 * PTY.
 */
public final class TerminalSession implements AutoCloseable {
  private Process process;
  private Writer stdin;
  private final ExecutorService reader = Executors.newSingleThreadExecutor();

  public synchronized void start(ProcessBuilder builder, Consumer<String> output)
      throws IOException {
    if (process != null && process.isAlive()) return;
    Process current = builder.redirectErrorStream(true).start();
    process = current;
    stdin = new OutputStreamWriter(current.getOutputStream(), StandardCharsets.UTF_8);
    reader.submit(
        () -> {
          char[] chars = new char[1024];
          int n;
          try (Reader in =
              new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8)) {
            while ((n = in.read(chars)) != -1) output.accept(new String(chars, 0, n));
            output.accept("\n[shell encerrado]\n");
          } catch (IOException e) {
            output.accept("\n[shell interrompido]\n");
          }
        });
  }

  public synchronized void send(String command) throws IOException {
    if (process == null || !process.isAlive()) throw new IOException("Inicie o shell primeiro.");
    stdin.write(command + "\n");
    stdin.flush();
  }

  public synchronized void stop() {
    if (process != null) process.destroyForcibly();
    if (stdin != null)
      try {
        stdin.close();
      } catch (IOException ignored) {
      }
    process = null;
  }

  @Override
  public void close() {
    stop();
    reader.shutdownNow();
  }
}
