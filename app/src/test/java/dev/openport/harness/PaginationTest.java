package dev.openport.harness;

import static org.junit.Assert.*;

import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class PaginationTest {
  @Rule public TemporaryFolder temp = new TemporaryFolder();

  @Test
  public void readHasStableOneBasedOffsets() throws Exception {
    Workspace workspace = new Workspace(temp.newFolder());
    workspace.write("file.txt", "one\ntwo\nthree");
    Tools tools = new Tools(workspace, (t, d) -> false, c -> "");
    assertEquals(
        "1: one\n2: two\n[nextOffset=3]",
        tools.execute("read", Json.obj("path", "file.txt", "limit", 2)));
    assertEquals(
        "3: three\n[nextOffset=0]",
        tools.execute("read", Json.obj("path", "file.txt", "offset", 3)));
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
}
