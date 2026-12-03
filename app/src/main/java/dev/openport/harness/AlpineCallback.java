package dev.openport.harness;

import android.content.*;
import android.os.Bundle;
import java.util.concurrent.*;

/** Readable recovery of the original Termux result receiver. */
public final class AlpineCallback extends BroadcastReceiver {
  static final ConcurrentHashMap<String, CompletableFuture<String>> PENDING =
      new ConcurrentHashMap<>();

  @Override
  public void onReceive(Context context, Intent intent) {
    if (!"dev.openport.harness.ALPINE_RESULT".equals(intent.getAction()) || intent.getData() == null)
      return;
    CompletableFuture<String> future = PENDING.remove(intent.getData().getLastPathSegment());
    Bundle result = intent.getBundleExtra("result");
    if (future == null || result == null) return;
    future.complete(
        "exit="
            + result.getInt("exitCode", -1)
            + "\n"
            + result.getString("stdout", "")
            + result.getString("stderr", "")
            + result.getString("errmsg", ""));
  }
}
