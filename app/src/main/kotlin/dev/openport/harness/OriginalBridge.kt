package dev.openport.harness

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import java.lang.ref.WeakReference

/** Original host's compiled drawer composable is still the sole renderer of this entry. */
object OriginalBridge {
    private var host = WeakReference<Activity>(null)
    @JvmStatic fun install(activity: Activity) { host = WeakReference(activity) }
    @JvmStatic fun drawerEntry(composer: G.p, busy: Boolean, close: A1.a) {
        m1.e1.b("Terminal e ferramentas", m1.E.l, false, object : A1.a {
            override fun a(): Any? {
                host.get()?.takeUnless { it.isFinishing || it.isDestroyed }?.let { activity ->
                    if (busy) Toast.makeText(activity, "Pare o agente antes de abrir o terminal avançado.", Toast.LENGTH_LONG).show()
                    else { close.a(); activity.startActivity(Intent(activity, WorkbenchActivity::class.java)) }
                }
                return null
            }
        }, composer, 54)
    }
}
