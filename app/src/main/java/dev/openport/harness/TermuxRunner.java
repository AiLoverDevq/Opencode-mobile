package dev.openport.harness;

import android.app.PendingIntent;
import android.content.*;
import android.net.Uri;
import java.util.UUID;
import java.util.concurrent.*;

/** Original external Alpine execution route, with bounded waiting and callback cleanup. */
final class TermuxRunner {
  @android.annotation.SuppressLint(
      "SdCardPath") // External Termux RUN_COMMAND contract, not local app storage.
  static String execute(Context context, String command) throws Exception {
    String id = UUID.randomUUID().toString();
    CompletableFuture<String> result = new CompletableFuture<>();
    AlpineCallback.PENDING.put(id, result);
    Intent callback =
        new Intent(context, AlpineCallback.class)
            .setAction("dev.openport.harness.ALPINE_RESULT")
            .setData(Uri.parse("openport://alpine/" + id));
    PendingIntent pending =
        PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            callback,
            PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
    Intent run =
        new Intent("com.termux.RUN_COMMAND")
            .setClassName("com.termux", "com.termux.app.RunCommandService");
    run.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
    run.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[] {"-lc", command});
    run.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
    run.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pending);
    try {
      context.startService(run);
      return result.get(90, TimeUnit.SECONDS);
    } finally {
      AlpineCallback.PENDING.remove(id);
      pending.cancel();
    }
  }
}
