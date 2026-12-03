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

public class HarnessTest {
  @Rule public TemporaryFolder temp = new TemporaryFolder();

  @Test
  public void childCannotEscalateEvenWithForgedToolCall() throws Exception {
    Workspace workspace = new Workspace(temp.newFolder());
    HarnessTools child =
        new HarnessTools(
            workspace,
            (t, d) -> true,
            c -> {
              throw new AssertionError();
            },
            c -> {
              throw new AssertionError();
            },
            (d, p) -> {
              throw new AssertionError();
            },
            true,
            temp.newFile());
    for (String name :
        new String[] {"write", "edit", "bash", "alpine", "webfetch", "task", "todowrite"}) {
      try {
        child.execute(name, new JSONObject());
        fail(name);
      } catch (SecurityException expected) {
      }
    }
    JSONArray defs = child.definitions();
    assertEquals(4, defs.length());
  }

  @Test
  public void todosPersistAndShellNeedsApproval() throws Exception {
    Workspace workspace = new Workspace(temp.newFolder());
    File todos = temp.newFile();
    HarnessTools tools =
        new HarnessTools(
            workspace,
            (t, d) -> false,
            c -> "",
            c -> {
              throw new AssertionError();
            },
            (d, p) -> "child",
            false,
            todos);
    assertTrue(tools.execute("bash", Json.obj("command", "touch no")).contains("recusou"));
    tools.execute(
        "todowrite",
        Json.obj("todos", Json.arr(Json.obj("content", "test", "status", "in_progress"))));
    assertTrue(tools.execute("todoread", new JSONObject()).contains("in_progress"));
  }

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
  public void webfetchBlocksPrivateAddresses() throws Exception {
    for (String address :
        new String[] {
          "127.0.0.1",
          "10.0.0.1",
          "172.16.0.1",
          "192.168.1.1",
          "169.254.169.254",
          "100.64.0.1",
          "::1",
          "fc00::1",
          "fe80::1"
        }) {
      assertFalse(address, WebFetch.publicAddress(InetAddress.getByName(address)));
    }
    assertTrue(WebFetch.publicAddress(InetAddress.getByName("1.1.1.1")));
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
}
