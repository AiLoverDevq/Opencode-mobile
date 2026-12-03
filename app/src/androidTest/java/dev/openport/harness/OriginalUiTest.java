package dev.openport.harness;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Real original Compose screen, no workbench/deep-link or rendering fixture. */
@RunWith(AndroidJUnit4.class)
public final class OriginalUiTest {
  private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
  private final UiAutomation automation = instrumentation.getUiAutomation();
  private final Context context = instrumentation.getTargetContext();
  private final boolean baseline = "true".equals(InstrumentationRegistry.getArguments().getString("baseline"));
  private final boolean verifyUpgrade = "true".equals(InstrumentationRegistry.getArguments().getString("verifyUpgrade"));

  private void idle() throws Exception {
    instrumentation.waitForIdleSync();
    automation.waitForIdle(250, 15000);
  }
  private AccessibilityNodeInfo search(AccessibilityNodeInfo node, String label) {
    if (node == null) return null;
    if (label.contentEquals(node.getText() == null ? "" : node.getText())
        || label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription())) return node;
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfo found = search(node.getChild(i), label);
      if (found != null) return found;
    }
    return null;
  }
  private String allText(AccessibilityNodeInfo node) {
    if (node == null) return "";
    StringBuilder text = new StringBuilder();
    if (node.getText() != null) text.append(node.getText()).append('\n');
    for (int i = 0; i < node.getChildCount(); i++) text.append(allText(node.getChild(i)));
    return text.toString();
  }
  private AccessibilityNodeInfo waitText(String label, boolean exact) throws Exception {
    CompletableFuture<AccessibilityNodeInfo> ready = new CompletableFuture<>();
    Runnable inspect = () -> {
      AccessibilityNodeInfo current = automation.getRootInActiveWindow();
      if (current != null && (exact ? search(current, label) != null : allText(current).contains(label))) ready.complete(current);
    };
    automation.setOnAccessibilityEventListener(event -> inspect.run());
    try { inspect.run(); return ready.get(40, TimeUnit.SECONDS); }
    finally { automation.setOnAccessibilityEventListener(null); }
  }
  private AccessibilityNodeInfo scrollable(AccessibilityNodeInfo node) {
    if (node == null) return null;
    if (node.isScrollable()) return node;
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfo result = scrollable(node.getChild(i));
      if (result != null) return result;
    }
    return null;
  }
  private void scroll(int action) throws Exception {
    AccessibilityNodeInfo target = scrollable(automation.getRootInActiveWindow());
    assertNotNull("Original scroll container", target);
    target.performAction(action);
    idle();
  }
  private AccessibilityNodeInfo reveal(String label) throws Exception {
    for (int direction : new int[] { AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD }) {
      for (int i = 0; i < 6; i++) {
        AccessibilityNodeInfo node = search(automation.getRootInActiveWindow(), label);
        Rect bounds = new Rect();
        if (node != null) node.getBoundsInScreen(bounds);
        if (node != null && node.isVisibleToUser() && bounds.height() > 0) return node;
        scroll(direction);
      }
    }
    throw new AssertionError("Visible original control: " + label);
  }
  private void tap(String label) throws Exception {
    waitText(label, true);
    AccessibilityNodeInfo node = reveal(label);
    while (!node.isClickable() && node.getParent() != null) node = node.getParent();
    assertTrue("Enabled: " + label, node.isEnabled());
    assertTrue("Clickable: " + label, node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    idle();
  }
  private AccessibilityNodeInfo editable(AccessibilityNodeInfo node) {
    if (node == null) return null;
    if (node.isEditable() && node.isVisibleToUser()) return node;
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfo result = editable(node.getChild(i));
      if (result != null) return result;
    }
    return null;
  }
  private void command(String text) throws Exception {
    reveal("Executar comando");
    AccessibilityNodeInfo field = editable(automation.getRootInActiveWindow());
    if (field == null) {
      scroll(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
      field = editable(automation.getRootInActiveWindow());
    }
    assertNotNull("APK original editable command field", field);
    Bundle value = new Bundle();
    value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
    assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value));
    idle();
    tap("Executar comando");
    reveal("Cancelar comando");
    // The original page is a scrollable Column. Tool output lives below the
    // controls and is not an accessibility node until it intersects the viewport.
    scroll(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
  }
  private File folder() { return new File(context.getExternalFilesDir(null), "original-ui-proof"); }
  private void screenshot(String name) throws Exception {
    assertTrue(folder().isDirectory() || folder().mkdirs());
    Bitmap image = automation.takeScreenshot();
    assertNotNull("Real emulator display", image);
    try (OutputStream out = new FileOutputStream(new File(folder(), (baseline ? "before-" : "after-") + name + ".png"))) {
      assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out));
    }
    image.recycle();
  }
  @Test public void originalLinuxCommandConsole() throws Exception {
    try {
      if (baseline) {
        File workspace = new File(context.getFilesDir(), "project");
        assertTrue(workspace.isDirectory() || workspace.mkdirs());
        try (Writer seed = new FileWriter(new File(workspace, ".console-preservation.txt"))) { seed.write("WORKSPACE_FIXTURE"); }
        try (Writer seed = new FileWriter(new File(context.getFilesDir(), "console-preservation-session.json"))) { seed.write("{\"fixture\":\"SESSION\"}"); }
        assertTrue(context.getSharedPreferences("console-preservation-fixture", 0).edit().putString("value", "PREFERENCE_FIXTURE").commit());
      }
      if (verifyUpgrade) {
        assertEquals("WORKSPACE_FIXTURE", new String(java.nio.file.Files.readAllBytes(new File(context.getFilesDir(), "project/.console-preservation.txt").toPath()), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("{\"fixture\":\"SESSION\"}", new String(java.nio.file.Files.readAllBytes(new File(context.getFilesDir(), "console-preservation-session.json").toPath()), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("PREFERENCE_FIXTURE", context.getSharedPreferences("console-preservation-fixture", 0).getString("value", null));
      }
      context.startActivity(new Intent().setClassName("dev.openport.mobile", "dev.openport.mobile.MainActivity")
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
      waitText("O que vamos\nconstruir hoje?", true);
      tap("Abrir menu");
      tap("Ambiente Linux");
      waitText("Alpine Linux", true);
      idle();
      screenshot("linux");
      if (baseline) return;
      waitText("Console Android", true);
      command("echo ORIGINAL_LINUX_OK");
      waitText("Código de saída: 0\nORIGINAL_LINUX_OK\n", false);
      screenshot("echo");
      command("echo EXPECTED_STDERR >&2; exit 7");
      waitText("Código de saída: 7\nEXPECTED_STDERR\n", false);
      screenshot("error");
      command("echo LONG_START; sleep 6; echo LONG_END");
      waitText("Executando…\nLONG_START", false);
      screenshot("running");
      waitText("Código de saída: 0\nLONG_START\nLONG_END\n", false);
      screenshot("long");
      command("echo $$ > .console-group-test; echo CANCELLABLE; sleep 20; echo BAD > .console-late-test");
      waitText("Executando…\nCANCELLABLE", false);
      tap("Cancelar comando");
      waitText("Cancelado", false);
      screenshot("cancel");
      command("echo AFTER_CANCEL; if kill -0 -$(cat .console-group-test) 2>/dev/null; then echo GROUP_ALIVE; else echo GROUP_STOPPED; fi");
      waitText("Código de saída: 0\nAFTER_CANCEL\nGROUP_STOPPED\n", false);
      command("echo LEAVE_PAGE; sleep 20; echo BAD > .console-leave-late-test");
      waitText("Executando…\nLEAVE_PAGE", false);
      tap("Abrir menu");
      tap("Provedores");
      waitText("+  Adicionar provedor", true);
      screenshot("providers");
      tap("Abrir menu");
      tap("Ambiente Linux");
      waitText("Alpine Linux", true);
      reveal("Cancelar comando");
      scroll(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
      waitText("Cancelado", false);
      screenshot("cancel-on-leave");
      tap("Abrir menu");
      tap("Projetos");
      waitText("README.md", true);
      screenshot("files");
      assertFalse("Cancelled descendant cannot write later", new File(context.getFilesDir(), "project/.console-late-test").exists());
      assertFalse(new File(context.getFilesDir(), "project/.console-leave-late-test").exists());
      try (Writer proof = new FileWriter(new File(folder(), "smoke-result.txt"))) {
        proof.write("PASS: original Linux UI; actual echo/stdout, stderr/exit7, long progress/completion, group cancellation, subsequent command, cancellation on leaving original composition, original provider/files navigation; no separate Activity\n");
        if (verifyUpgrade) proof.write("PASS: real install -r upgrade preserved workspace/session/preferences fixtures\n");
        proof.write("Android SDK=" + android.os.Build.VERSION.SDK_INT + " ABI=" + android.os.Build.SUPPORTED_ABIS[0] + "\n");
      }
    } finally {
      if (!folder().isDirectory()) assertTrue(folder().mkdirs());
      screenshot("final-display");
      try (Writer debug = new FileWriter(new File(folder(), "final-tree.txt"))) {
        debug.write(allText(automation.getRootInActiveWindow()));
      }
    }
  }
}
