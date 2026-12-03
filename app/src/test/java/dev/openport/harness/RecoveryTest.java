package dev.openport.harness;

import static org.junit.Assert.*;

import java.io.*;
import java.nio.file.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class RecoveryTest {
  @Rule public TemporaryFolder temp = new TemporaryFolder();

  @Test
  public void workspaceContainsAndAtomicallyEdits() throws Exception {
    Workspace workspace = new Workspace(temp.newFolder("workspace"));
    workspace.write("src/main.txt", "hello\r\nworld\r\n");
    workspace.edit("src/main.txt", "world", "Android", false);
    assertEquals("hello\r\nAndroid\r\n", workspace.read("src/main.txt"));
    assertTrue(workspace.glob("**/*.txt", ".").contains("src/main.txt"));
    assertTrue(workspace.grep("Android", ".", true, true).contains(":2:Android"));
    for (String path : new String[] {"../outside", "/etc/passwd", "a\0b"}) {
      try {
        workspace.resolve(path);
        fail(path);
      } catch (IOException expected) {
      }
    }
    Path outside = temp.newFolder("outside").toPath();
    Files.createSymbolicLink(workspace.root.toPath().resolve("escape"), outside);
    try {
      workspace.write("escape/key", "no");
      fail();
    } catch (IOException expected) {
    }
  }

  @Test
  public void mutationRequiresApproval() throws Exception {
    Workspace workspace = new Workspace(temp.newFolder());
    Tools tools =
        new Tools(
            workspace,
            (title, detail) -> false,
            command -> {
              throw new AssertionError();
            });
    assertTrue(
        tools.execute("write", Json.obj("path", "no.txt", "content", "x")).contains("recusou"));
    assertFalse(workspace.resolve("no.txt").exists());
    assertTrue(tools.execute("alpine", Json.obj("command", "rm -rf /")).contains("recusou"));
  }

  @Test
  public void agentActuallyUsesToolsAndReturnsResults() throws Exception {
    Workspace workspace = new Workspace(temp.newFolder());
    workspace.write("README.md", "hello");
    int[] turns = {0};
    Provider provider =
        new Provider(
            new Connection(Connection.Wire.OPENAI, "https://example.com/v1", "test", "not-real"),
            (config, path, body) -> {
              assertEquals("/chat/completions", path);
              JSONObject reply;
              if (turns[0]++ == 0)
                reply =
                    Json.obj(
                        "role",
                        "assistant",
                        "content",
                        "",
                        "tool_calls",
                        Json.arr(
                            Json.obj(
                                "id",
                                "c1",
                                "type",
                                "function",
                                "function",
                                Json.obj(
                                    "name", "read", "arguments", "{\"path\":\"README.md\"}"))));
              else {
                JSONArray messages = body.getJSONArray("messages");
                assertTrue(
                    messages
                        .getJSONObject(messages.length() - 1)
                        .getString("content")
                        .contains("1: hello"));
                reply = Json.obj("role", "assistant", "content", "done");
              }
              return Json.obj("choices", Json.arr(Json.obj("message", reply)));
            });
    String result =
        new AgentSession(
                provider,
                new Tools(workspace, (t, d) -> true, c -> ""),
                "system",
                (a, t) -> {},
                new JSONArray())
            .run("read it");
    assertEquals("done", result);
    assertEquals(2, turns[0]);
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
}
