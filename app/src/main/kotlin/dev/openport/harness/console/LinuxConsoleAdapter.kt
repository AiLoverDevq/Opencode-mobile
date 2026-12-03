package dev.openport.harness.console

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.io.File
import java.lang.ref.WeakReference

/**
 * UI-less adapter to the original APK snapshot state and callback ABI.
 * Rendering stays in original compiled components, not Kotlin @Composable/Views.
 */
object LinuxConsoleAdapter {
    private val main = Handler(Looper.getMainLooper())
    private var owner = WeakReference<Activity>(null)
    private var input: G.c0? = null
    private var output: G.c0? = null
    private var busy: G.c0? = null
    private var runner: ConsoleRunner? = null
    private var generation = 0L
    private var registered = false
    private var started = true

    @JvmStatic fun install(activity: Activity) {
        if (owner.get() === activity) return
        runner?.cancel()
        generation++
        owner = WeakReference(activity)
        input = G.d.J("", G.W.i)
        output = G.d.J("Pronto · shell Android · pasta privada do app\nSem PTY/entrada interativa; comandos limitados a 30 s.", G.W.i)
        busy = G.d.J(false, G.W.i)
        started = true
        if (!registered) {
            registered = true
            activity.application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStopped(a: Activity) {
                    if (owner.get() === a) { started = false; cancel() }
                }
                override fun onActivityStarted(a: Activity) { if (owner.get() === a) started = true }
                override fun onActivityDestroyed(a: Activity) {
                    if (owner.get() === a) {
                        cancel()
                        generation++
                        owner.clear()
                        input = null; output = null; busy = null
                    }
                }
                override fun onActivityCreated(a: Activity, b: Bundle?) {}
                override fun onActivityResumed(a: Activity) {}
                override fun onActivityPaused(a: Activity) {}
                override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            })
        }
    }

    @JvmStatic fun input(): String = input?.value as? String ?: ""
    @JvmStatic fun output(): String = output?.value as? String ?: ""
    @JvmStatic fun busy(): Boolean = busy?.value == true
    @JvmStatic fun onInput(): A1.c = A1.c { value ->
        if (!busy() && value is String) input?.value = value
        n1.l.a
    }
    @JvmStatic fun onRun(): A1.a = A1.a { run(); n1.l.a }
    @JvmStatic fun onCancel(): A1.a = A1.a { cancel(); n1.l.a }
    @JvmStatic fun onEnter(): A1.c = A1.c { G.H { cancel() } }

    private fun run() {
        val activity = owner.get() ?: return
        if (!started || busy()) return
        val command = input()
        if (command.isBlank() || command.length > 8000 || command.contains('\u0000')) {
            output?.value = "Digite um comando de até 8000 caracteres."
            return
        }
        val folder = File(activity.filesDir, "project")
        if (!folder.isDirectory && !folder.mkdirs()) {
            output?.value = "Pasta de trabalho indisponível."
            return
        }
        val setsid = File("/system/bin/setsid").takeIf { it.canExecute() }?.absolutePath
        // Fail closed if process groups cannot be cancelled on this Android image.
        if (setsid == null) {
            output?.value = "Console indisponível: setsid não encontrado; cancelamento seguro exige grupos de processos."
            return
        }
        val task = ConsoleRunner(folder, "/system/bin/sh", setsid)
        runner = task
        val token = ++generation
        busy?.value = true
        output?.value = "Executando…"
        Thread({
            var lastUpdate = 0L
            try {
                val result = task.run(command) { text ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastUpdate > 100) {
                        lastUpdate = now
                        main.post { if (token == generation && busy()) output?.value = "Executando…\n$text" }
                    }
                }
                main.post {
                    if (token == generation) {
                        output?.value = when {
                            result.cancelled -> "Cancelado"
                            result.timedOut -> "Tempo limite (30 s)"
                            else -> "Código de saída: ${result.exit}"
                        } + "\n" + result.output
                        busy?.value = false
                        runner = null
                    }
                }
            } catch (e: Exception) {
                main.post {
                    if (token == generation) {
                        output?.value = "Falha ao executar: ${e.message}"
                        busy?.value = false
                        runner = null
                    }
                }
            }
        }, "original-linux-console").start()
    }

    private fun cancel() {
        if (!busy()) return
        // Do not enable another execution until the runner actually finishes.
        runner?.cancel()
        output?.value = "Cancelando…"
    }
}
