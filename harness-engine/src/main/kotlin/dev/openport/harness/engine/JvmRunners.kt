package dev.openport.harness.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Shell para JVM (testes e desktop). No Android o app injeta a implementação PRoot/Android.
 * Não usa ProcessHandle (ausente na API 26).
 */
public class JvmShellRunner(private val maxOutputChars: Int = 5_000_000) : ShellRunner {
    override fun run(command: String, workingDir: File, timeoutMs: Long, cancel: CancellationSignal): ShellOutcome {
        val process = ProcessBuilder("/bin/sh", "-c", command).directory(workingDir).redirectErrorStream(true).start()
        process.outputStream.close()
        val buffer = ByteArrayOutputStream()
        val reader = Thread {
            val chunk = ByteArray(8192)
            process.inputStream.use { input ->
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    synchronized(buffer) { if (buffer.size() < maxOutputChars * 4) buffer.write(chunk, 0, n) }
                }
            }
        }.apply { isDaemon = true; start() }
        cancel.onCancel { process.destroyForcibly() }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
        reader.join(2_000)
        val text = synchronized(buffer) { buffer.toString(Charsets.UTF_8.name()) }.let {
            if (it.length > maxOutputChars) it.take(maxOutputChars) + "\n[saída cortada em $maxOutputChars caracteres]" else it
        }
        return ShellOutcome(
            exitCode = if (finished && !cancel.isCancelled) process.exitValue() else null,
            output = text,
            timedOut = !finished && !cancel.isCancelled,
            cancelled = cancel.isCancelled,
        )
    }
}

/** HTTPS público, sem redirecionamento automático (cada salto é rechecado), no máximo 256 KiB de texto. */
public class JvmWebFetcher(private val maxBytes: Int = 256 * 1024, private val timeoutMs: Int = 20_000) : WebFetcher {
    override fun fetch(url: String): String {
        var current = url
        repeat(4) {
            val uri = UrlPolicy.check(current)
            InetAddress.getAllByName(uri.host).forEach {
                if (UrlPolicy.isPrivate(it)) throw PolicyViolation("network_denied", "Host resolve para endereço privado.")
            }
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("User-Agent", "OpenCode-Mobile-harness")
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    current = URL(URL(current), connection.getHeaderField("Location") ?: error("Redirecionamento sem destino")).toString()
                    return@repeat
                }
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val bytes = stream?.use { it.readNBytesCompat(maxBytes) } ?: ByteArray(0)
                return "HTTP $code\n" + String(bytes, Charsets.UTF_8)
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("Redirecionamentos demais.")
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(chunk, 0, minOf(chunk.size, limit - out.size()))
            if (n < 0) break
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }
}
