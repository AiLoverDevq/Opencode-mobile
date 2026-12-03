package dev.openport.harness;

import android.app.Activity;
import android.content.Intent;
import java.lang.ref.WeakReference;

/** Two narrow hooks; the host's compiled Compose code still draws every original screen. */
public final class OriginalBridge {
  private static WeakReference<Activity> host = new WeakReference<>(null);
  private OriginalBridge() {}

  public static void install(Activity activity) {
    host = new WeakReference<>(activity);
    dev.openport.harness.console.LinuxConsoleAdapter.install(activity);
  }

  /** Calls the original APK's own drawer-row composable, not a re-created row. */
  public static void drawerEntry(G.p composer, boolean busy, A1.a close) {
    m1.e1.b("Terminal e ferramentas", m1.E.l, false, new OpenHarness(busy, close), composer, 54);
  }

  private static final class OpenHarness implements A1.a {
    private final boolean busy;
    private final A1.a close;
    OpenHarness(boolean busy, A1.a close) { this.busy = busy; this.close = close; }
    @Override public Object a() {
      Activity activity = host.get();
      if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
        if (busy) {
          android.widget.Toast.makeText(activity, "Pare o agente antes de abrir o terminal avançado.", android.widget.Toast.LENGTH_LONG).show();
        } else {
          close.a();
          activity.startActivity(new Intent(activity, WorkbenchActivity.class));
        }
      }
      return null;
    }
  }
}
