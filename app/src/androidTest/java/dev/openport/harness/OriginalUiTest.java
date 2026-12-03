package dev.openport.harness;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Uses one accessibility connection for the whole flow, not repeated uiautomator processes. */
@RunWith(AndroidJUnit4.class)
public final class OriginalUiTest {
  private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
  private final UiAutomation automation = instrumentation.getUiAutomation();
  private final Context context = instrumentation.getTargetContext();

  private void idle() throws Exception {
    instrumentation.waitForIdleSync();
    automation.waitForIdle(500, 15000);
  }

  private AccessibilityNodeInfo awaitRoot(String label) throws Exception {
    java.util.concurrent.CompletableFuture<AccessibilityNodeInfo> answer = new java.util.concurrent.CompletableFuture<>();
    Runnable inspect = () -> {
      AccessibilityNodeInfo current = automation.getRootInActiveWindow();
      if (current != null && (label == null || search(current, label) != null)) answer.complete(current);
    };
    automation.setOnAccessibilityEventListener(event -> inspect.run());
    try {
      inspect.run();
      return answer.get(30, java.util.concurrent.TimeUnit.SECONDS);
    } finally {
      automation.setOnAccessibilityEventListener(null);
    }
  }

  private AccessibilityNodeInfo root() throws Exception {
    idle();
    return awaitRoot(null);
  }

  private AccessibilityNodeInfo search(AccessibilityNodeInfo node, String label) {
    if (label.contentEquals(node.getText() == null ? "" : node.getText())
        || label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription())) return node;
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        AccessibilityNodeInfo result = search(child, label);
        if (result != null) return result;
      }
    }
    return null;
  }

  private AccessibilityNodeInfo require(String label) throws Exception {
    AccessibilityNodeInfo node = search(awaitRoot(label), label);
    assertNotNull("Visible control: " + label, node);
    return node;
  }

  private void tap(String label) throws Exception {
    AccessibilityNodeInfo node = require(label);
    while (!node.isClickable() && node.getParent() != null) node = node.getParent();
    AccessibilityNodeInfo target = node;
    assertTrue("Enabled: " + label, target.isEnabled());
    // Block on an actual accessibility event, not timed sleeps or stale XML files.
    automation.executeAndWaitForEvent(
        () -> assertTrue("Clickable: " + label, target.performAction(AccessibilityNodeInfo.ACTION_CLICK)),
        event -> event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            || event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        15000);
    idle();
  }

  private void snapshot(String name, String expected) throws Exception {
    require(expected);
    File folder = new File(context.getExternalFilesDir(null), "original-ui-proof");
    assertTrue(folder.isDirectory() || folder.mkdirs());
    Bitmap image = automation.takeScreenshot();
    assertNotNull("Real display screenshot", image);
    try (OutputStream out = new FileOutputStream(new File(folder, "patched-" + name + ".png"))) {
      assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out));
    }
    image.recycle();
  }

  private String allText(AccessibilityNodeInfo node) {
    StringBuilder text = new StringBuilder();
    if (node.getText() != null) text.append(node.getText()).append('\n');
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) text.append(allText(child));
    }
    return text.toString();
  }

  @Test public void originalScreensAndAdditiveTerminal() throws Exception {
    Intent launch = new Intent().setClassName("dev.openport.mobile", "dev.openport.mobile.MainActivity")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    context.startActivity(launch);
    snapshot("home", "O que vamos\nconstruir hoje?");
    tap("Abrir menu");
    snapshot("drawer", "Terminal e ferramentas");
    tap("Provedores");
    snapshot("providers", "+  Adicionar provedor");
    tap("Abrir menu");
    tap("Ambiente Linux");
    snapshot("linux", "Alpine Linux");
    tap("Abrir menu");
    tap("Projetos");
    snapshot("files", "README.md");
    tap("Abrir menu");
    tap("Terminal e ferramentas");
    require("Chat");
    tap("Terminal");
    // Starting an idle shell need not produce a UI event, so do not demand one here.
    AccessibilityNodeInfo start = require("Iniciar");
    assertTrue(start.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    AccessibilityNodeInfo input = require("$ comando ou entrada do programa");
    Bundle value = new Bundle();
    value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "echo ORIGINAL_HOST_OK");
    assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value));
    tap("Enviar ↵");
    assertTrue("Actual Android shell stdout, not just echoed input", allText(root()).contains("\nORIGINAL_HOST_OK\n"));
    snapshot("terminal", "Interromper");
    tap("Interromper");
    instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
    require("README.md");
    File folder = new File(context.getExternalFilesDir(null), "original-ui-proof");
    try (Writer proof = new FileWriter(new File(folder, "smoke-result.txt"))) {
      proof.write("PASS: original home/drawer/providers/Linux/files; added drawer entry; real Android shell stdout; Back returns to original UI\n");
      proof.write("Android SDK=" + android.os.Build.VERSION.SDK_INT + " ABI=" + android.os.Build.SUPPORTED_ABIS[0] + "\n");
    }
  }
}
