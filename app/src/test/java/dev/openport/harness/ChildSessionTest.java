package dev.openport.harness;

import static org.junit.Assert.*;

import java.io.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class ChildSessionTest {
  @Rule public TemporaryFolder temp = new TemporaryFolder();

  @Test
  public void childGetsFreshHistoryAndOnlyReadTools() throws Exception {
    Workspace workspace = new Workspace(temp.newFolder());
    workspace.write("src.txt", "evidence");
    int[] count = {0};
    Provider provider =
        new Provider(
            new Connection(Connection.Wire.OPENAI, "https://example.com", "fake", "fake"),
            (c, p, b) -> {
              JSONArray tools = b.getJSONArray("tools");
              assertEquals(4, tools.length());
              for (int i = 0; i < tools.length(); i++)
                assertFalse(
                    tools
                        .getJSONObject(i)
                        .getJSONObject("function")
                        .getString("name")
                        .equals("task"));
              JSONArray messages = b.getJSONArray("messages");
              JSONObject reply;
              if (count[0]++ % 2 == 0) {
                assertEquals(
                    2, messages.length()); // system + assigned objective, no parent transcript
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
                                "read1",
                                "type",
                                "function",
                                "function",
                                Json.obj("name", "read", "arguments", "{\"path\":\"src.txt\"}"))));
              } else {
                assertTrue(
                    messages
                        .getJSONObject(messages.length() - 1)
                        .getString("content")
                        .contains("1: evidence"));
                reply = Json.obj("role", "assistant", "content", "src.txt: evidence");
              }
              return Json.obj("choices", Json.arr(Json.obj("message", reply)));
            });
    File histories = temp.newFolder();
    ChildSessions children =
        new ChildSessions(workspace, provider, "system", (a, t) -> {}, histories, temp.newFile());
    for (int i = 0; i < 3; i++)
      assertTrue(children.task("Inspect", "read src.txt").contains("src.txt: evidence"));
    assertEquals(3, histories.list().length);
    try {
      children.task("More", "no");
      fail();
    } catch (IllegalStateException expected) {
    }
    assertEquals(6, count[0]);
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
