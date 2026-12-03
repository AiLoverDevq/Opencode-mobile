package dev.openport.harness;
import static org.junit.Assert.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
public class PreservedAdapterTest {
 @Rule public TemporaryFolder temp = new TemporaryFolder();
  @Test
  public void shellActuallyRunsAndReturnsExitCode() throws Exception {
    String output =
        ProcessRunner.run(new ProcessBuilder("/bin/sh", "-c", "printf hello; exit 7"), 3);
    assertTrue(output.startsWith("exit=7\nhello"));
  }

  @Test
  public void verboseOutputDoesNotDeadlock() throws Exception {
    String output =
        ProcessRunner.run(new ProcessBuilder("/bin/sh", "-c", "yes x | head -c 200000"), 3);
    assertTrue(output.length() < 65000);
  }

  @Test
  public void shellTimeoutKillsProcess() throws Exception {
    try {
      ProcessRunner.run(new ProcessBuilder("/bin/sh", "-c", "exec sleep 30"), 1);
      fail();
    } catch (TimeoutException expected) {
    }
  }

  @Test
  public void interactiveShellPreservesDirectory() throws Exception {
    TerminalSession terminal = new TerminalSession();
    StringBuffer output = new StringBuffer();
    CountDownLatch done = new CountDownLatch(1);
    File dir = temp.newFolder("cwd");
    terminal.start(
        new ProcessBuilder("/bin/sh"),
        part -> {
          output.append(part);
          if (output.toString().contains("FINISHED")) done.countDown();
        });
    try {
      terminal.send("cd '" + dir.getAbsolutePath() + "'");
      terminal.send("pwd; echo FINISHED");
      assertTrue(done.await(3, TimeUnit.SECONDS));
      assertTrue(output.toString().contains(dir.getAbsolutePath()));
    } finally {
      terminal.close();
    }
  }

  @Test
  public void tarRejectsTraversal() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new GZIPOutputStream(bytes))) {
      TarArchiveEntry entry = new TarArchiveEntry("../escape");
      entry.setSize(1);
      tar.putArchiveEntry(entry);
      tar.write(1);
      tar.closeArchiveEntry();
    }
    try {
      RootfsInstaller.extract(new ByteArrayInputStream(bytes.toByteArray()), temp.newFolder());
      fail();
    } catch (IOException expected) {
    }
  }

  @Test
  public void geminiToolRoundTripMapsNames() throws Exception {
    Provider provider =
        new Provider(
            new Connection(Connection.Wire.GEMINI, "https://example.com", "model", "fake"),
            (c, p, b) -> {
              assertEquals("/models/model:generateContent", p);
              JSONArray parts = b.getJSONArray("contents").getJSONObject(2).getJSONArray("parts");
              assertEquals(
                  "read",
                  parts.getJSONObject(0).getJSONObject("functionResponse").getString("name"));
              return Json.obj(
                  "candidates",
                  Json.arr(
                      Json.obj("content", Json.obj("parts", Json.arr(Json.obj("text", "ok"))))));
            });
    JSONArray history =
        Json.arr(
            Json.obj("role", "user", "content", "hi"),
            Json.obj(
                "role",
                "assistant",
                "content",
                "",
                "tool_calls",
                Json.arr(
                    Json.obj("id", "x", "function", Json.obj("name", "read", "arguments", "{}")))),
            Json.obj("role", "tool", "name", "read", "tool_call_id", "x", "content", "result"));
    assertEquals("ok", provider.next("sys", history, new JSONArray()).getString("content"));
  }

  @Test
  public void geminiPreservesOpaqueThoughtSignatureAcrossTools() throws Exception {
    int[] step = {0};
    Provider provider =
        new Provider(
            new Connection(Connection.Wire.GEMINI, "https://example.com", "fake", "fake"),
            (c, p, b) -> {
              if (step[0]++ == 0)
                return Json.obj(
                    "candidates",
                    Json.arr(
                        Json.obj(
                            "content",
                            Json.obj(
                                "parts",
                                Json.arr(
                                    Json.obj(
                                        "functionCall",
                                        Json.obj("name", "read", "args", Json.obj("path", "x")),
                                        "thoughtSignature",
                                        "opaque-signature"))))));
              assertEquals(
                  "opaque-signature",
                  b.getJSONArray("contents")
                      .getJSONObject(1)
                      .getJSONArray("parts")
                      .getJSONObject(0)
                      .getString("thoughtSignature"));
              return Json.obj(
                  "candidates",
                  Json.arr(
                      Json.obj("content", Json.obj("parts", Json.arr(Json.obj("text", "ok"))))));
            });
    JSONArray history = Json.arr(Json.obj("role", "user", "content", "inspect"));
    JSONObject result = provider.next("sys", history, new JSONArray());
    history.put(result);
    history.put(Json.obj("role", "tool", "name", "read", "tool_call_id", "call_0", "content", "x"));
    assertEquals("ok", provider.next("sys", history, new JSONArray()).getString("content"));
  }

  @Test
  public void providerValidatesEndpointWithoutLeakingKey() throws Exception {
    Connection connection =
        new Connection(Connection.Wire.OPENAI, "http://example.com", "model", "secret");
    try {
      connection.validate();
      fail();
    } catch (IllegalArgumentException expected) {
    }
    assertFalse(connection.toString().contains("secret"));
  }

  @Test
  public void anthropicMapsToolCalls() throws Exception {
    Provider provider =
        new Provider(
            new Connection(Connection.Wire.ANTHROPIC, "https://example.com", "model", "fake"),
            (c, p, b) -> {
              assertEquals("/messages", p);
              assertEquals(4096, b.getInt("max_tokens"));
              assertEquals(
                  "tool_result",
                  b.getJSONArray("messages")
                      .getJSONObject(2)
                      .getJSONArray("content")
                      .getJSONObject(0)
                      .getString("type"));
              return Json.obj("content", Json.arr(Json.obj("type", "text", "text", "ok")));
            });
    JSONArray history =
        Json.arr(
            Json.obj("role", "user", "content", "hi"),
            Json.obj(
                "role",
                "assistant",
                "content",
                "",
                "tool_calls",
                Json.arr(
                    Json.obj("id", "x", "function", Json.obj("name", "read", "arguments", "{}")))),
            Json.obj("role", "tool", "name", "read", "tool_call_id", "x", "content", "result"));
    assertEquals("ok", provider.next("system", history, new JSONArray()).getString("content"));
  }

  @Test
  public void allBundledRootfsArchivesActuallyExtract() throws Exception {
    File folder = new File("src/main/assets/alpine");
    assertNotNull(folder.listFiles());
    int count = 0;
    for (File archive : folder.listFiles()) {
      if (!archive.getName().endsWith(".tgz")) continue;
      File output = temp.newFolder();
      try (InputStream in = new FileInputStream(archive)) {
        RootfsInstaller.extract(in, output);
      }
      assertTrue(new File(output, "bin/busybox").canExecute());
      assertTrue(new File(output, "bin/sh").exists());
      assertTrue(new File(output, "etc/alpine-release").isFile());
      count++;
    }
    assertEquals(3, count);
  }
}
