package dev.openport.harness.console

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** One non-interactive shell command. No provider, Compose, Android or persistent shell. */
class ConsoleRunner(
    private val root: File,
    private val shell: String,
    private val setsid: String?,
    private val timeoutMs: Long = 30_000,
    private val maxOutput: Int = 32_768,
) {
    data class Result(val output: String, val exit: Int?, val cancelled: Boolean, val timedOut: Boolean)
    private val cancelled = AtomicBoolean()
    private val finished = CountDownLatch(1)
    @Volatile private var process: Process? = null
    @Volatile private var groupFile: File? = null

    fun cancel() {
        cancelled.set(true)
        Thread({ terminate() }, "original-console-cancel").apply { isDaemon = true; start() }
    }

    fun awaitStopped(timeout: Long): Boolean = finished.await(timeout, TimeUnit.MILLISECONDS)

    private fun terminate() {
        // setsid + private PID file avoids hidden Android Process.pid/reflection APIs.
        val group = runCatching { groupFile?.readText()?.trim()?.toLongOrNull() }.getOrNull()
        if (setsid != null && group != null && group > 1) {
            runCatching {
                ProcessBuilder(shell, "-c", "kill -KILL -$group").start().waitFor(1, TimeUnit.SECONDS)
            }
        }
        process?.destroyForcibly()
    }

    fun run(command: String, progress: (String) -> Unit = {}): Result {
        require(command.isNotBlank() && command.length <= 8000 && !command.contains('\u0000')) {
            "Digite um comando de até 8000 caracteres."
        }
        require(root.isDirectory) { "Pasta de trabalho indisponível." }
        val output = StringBuilder()
        var truncated = false
        var timedOut = false
        val pid = File.createTempFile(".console-", ".pid", root)
        groupFile = pid
        var reader: Thread? = null
        try {
            if (cancelled.get()) return Result("", null, true, false)
            val args = if (setsid != null) listOf(
                setsid, shell, "-c", "echo \$\$ > \"\$1\"; exec \"\$2\" -c \"\$3\"",
                "console", pid.absolutePath, shell, command,
            ) else listOf(shell, "-c", command)
            val builder = ProcessBuilder(args).directory(root).redirectErrorStream(true)
            builder.environment().apply {
                clear()
                put("PATH", if (shell.startsWith("/system/")) "/system/bin:/system/xbin" else "/usr/bin:/bin")
                put("HOME", root.absolutePath)
                put("TMPDIR", root.absolutePath)
                put("LANG", "C.UTF-8")
            }
            val p = builder.start()
            process = p
            p.outputStream.close() // Non-interactive console; no stdin/PTY claim.
            if (cancelled.get()) terminate()
            reader = Thread({
                p.inputStream.bufferedReader().use { source ->
                    val buffer = CharArray(2048)
                    try {
                        while (true) {
                            val n = source.read(buffer)
                            if (n < 0) break
                            synchronized(output) {
                                val keep = minOf(n, maxOutput - output.length)
                                if (keep > 0) output.append(buffer, 0, keep)
                                if (keep < n) truncated = true
                                progress(output.toString() + if (truncated) "\n[saída limitada]" else "")
                            }
                        }
                    } catch (_: java.io.IOException) {
                        // Cancellation closes the pipe. Final state carries the reason.
                    }
                }
            }, "original-console-output").apply { isDaemon = true; start() }
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                timedOut = true
                terminate()
            }
            p.waitFor(2, TimeUnit.SECONDS)
            reader.join(1500)
            p.inputStream.close()
            val text = synchronized(output) { output.toString() + if (truncated) "\n[saída limitada]" else "" }
            return Result(text, if (p.isAlive) null else p.exitValue(), cancelled.get(), timedOut)
        } finally {
            terminate()
            process = null
            reader?.join(250)
            pid.delete()
            groupFile = null
            finished.countDown()
        }
    }
}
