package dev.openport.harness

import android.app.PendingIntent
import android.content.*
import android.net.Uri
import android.os.Build
import java.io.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.*
import java.util.UUID
import java.util.concurrent.*
import java.util.function.Consumer
import java.util.zip.GZIPInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

/** Android file editor boundary. The engine separately enforces its own workspace policy. */
class Workspace(@JvmField val root: File) {
    init { Files.createDirectories(root.toPath()) }
    fun resolve(path: String): File {
        require(!File(path).isAbsolute) { "Use um caminho relativo." }
        val base = root.canonicalFile.toPath()
        val target = File(root, path).canonicalFile
        require(target.toPath().startsWith(base)) { "Caminho fora da pasta de trabalho." }
        return target
    }
    fun read(path: String): String {
        val file = resolve(path)
        require(file.length() <= MAX_FILE) { "Arquivo acima do limite." }
        return file.readText(UTF_8)
    }
    fun write(path: String, content: String) {
        val bytes = content.toByteArray(UTF_8)
        require(bytes.size <= MAX_FILE) { "Arquivo acima do limite." }
        val target = resolve(path).toPath()
        Files.createDirectories(target.parent)
        val temp = Files.createTempFile(target.parent, ".openport-", ".tmp")
        try {
            Files.write(temp, bytes)
            try { Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING) }
        } finally { Files.deleteIfExists(temp) }
    }
    fun files(path: String): List<String> = Files.walk(resolve(path).toPath()).use { stream ->
        stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
            .map { root.toPath().relativize(it).toString() }.sorted().limit(10000).collect(java.util.stream.Collectors.toList())
    }
    companion object { const val MAX_FILE = 512 * 1024 }
}

object ProcessRunner {
    @JvmStatic @Throws(TimeoutException::class, IOException::class, InterruptedException::class) fun run(builder: ProcessBuilder, seconds: Int): String {
        val process = builder.redirectErrorStream(true).start()
        val pool = Executors.newSingleThreadExecutor()
        val output = pool.submit<String> {
            val text = StringBuilder()
            process.inputStream.reader().use { reader ->
                val chars = CharArray(4096)
                while (true) {
                    val count = reader.read(chars)
                    if (count < 0) break
                    if (text.length < 60000) text.append(chars, 0, minOf(count, 60000 - text.length))
                }
            }
            text.toString()
        }
        try {
            if (!process.waitFor(seconds.toLong(), TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw TimeoutException("Comando excedeu o tempo limite.")
            }
            return "exit=${process.exitValue()}\n${output.get(5, TimeUnit.SECONDS)}"
        } catch (e: InterruptedException) {
            process.destroyForcibly()
            throw e
        } finally {
            if (process.isAlive) process.destroyForcibly()
            process.inputStream.close()
            pool.shutdownNow()
        }
    }
}

/** Persistent line-oriented shell; intentionally no PTY/ANSI or hidden background service. */
class TerminalSession : AutoCloseable {
    private var process: Process? = null
    private var stdin: Writer? = null
    private val reader = Executors.newSingleThreadExecutor()
    @Synchronized fun start(builder: ProcessBuilder, output: Consumer<String>) {
        if (process?.isAlive == true) return
        val current = builder.redirectErrorStream(true).start()
        process = current
        stdin = current.outputStream.writer(UTF_8)
        reader.submit {
            try {
                current.inputStream.reader(UTF_8).use { stream ->
                    val chars = CharArray(1024)
                    while (true) {
                        val size = stream.read(chars)
                        if (size < 0) break
                        output.accept(String(chars, 0, size))
                    }
                }
                output.accept("\n[shell encerrado]\n")
            } catch (_: IOException) { output.accept("\n[shell interrompido]\n") }
        }
    }
    @Synchronized fun send(command: String) {
        check(process?.isAlive == true) { "Inicie o shell primeiro." }
        stdin!!.apply { write(command + "\n"); flush() }
    }
    @Synchronized fun stop() {
        process?.destroyForcibly()
        runCatching { stdin?.close() }
        process = null
        stdin = null
    }
    override fun close() { stop(); reader.shutdownNow() }
}

object RootfsInstaller {
    @JvmStatic @Throws(IOException::class) fun extract(compressed: InputStream, directory: File) {
        val root = directory.canonicalFile.toPath()
        Files.createDirectories(root)
        val symbolic = mutableListOf<Pair<String, String>>()
        val hard = mutableListOf<Pair<String, String>>()
        var total = 0L
        var entries = 0
        TarArchiveInputStream(GZIPInputStream(compressed)).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                if (Thread.currentThread().isInterrupted) throw InterruptedException("Instalação interrompida.")
                total += entry.size
                require(++entries <= 50000 && total <= 256L * 1024 * 1024) { "Rootfs excedeu os limites." }
                val file = contained(root, entry.name)
                when {
                    entry.isDirectory -> Files.createDirectories(file)
                    entry.isSymbolicLink -> symbolic.add(entry.name to entry.linkName)
                    entry.isLink -> hard.add(entry.name to entry.linkName)
                    entry.isFile -> {
                        Files.createDirectories(file.parent)
                        Files.newOutputStream(file).use { tar.copyTo(it) }
                        val f = file.toFile()
                        check(f.setReadable(entry.mode and 292 != 0, true) && f.setWritable(true, true) && f.setExecutable(entry.mode and 73 != 0, true)) { "Não foi possível ajustar permissões." }
                    }
                }
            }
        }
        hard.forEach { (name, target) ->
            val path = contained(root, name)
            Files.createDirectories(path.parent)
            Files.createLink(path, contained(root, target))
        }
        symbolic.forEach { (name, link) ->
            val path = contained(root, name)
            val target = if (link.startsWith('/')) contained(root, link.drop(1)) else path.parent.resolve(link).normalize()
            require(target.startsWith(root)) { "Link fora do rootfs." }
            Files.createDirectories(path.parent)
            Files.createSymbolicLink(path, path.parent.relativize(target))
        }
    }
    @JvmStatic fun contained(root: Path, path: String): Path {
        val target = root.resolve(path).normalize()
        if (!(!Paths.get(path).isAbsolute && target.startsWith(root) && '\u0000' !in path)) throw IOException("Entrada fora do rootfs.")
        return target
    }
}

class LocalRuntime(private val context: Context, private val workspace: Workspace) {
    private val rootfs = File(context.filesDir, "harness-alpine-rootfs")
    private val temp = File(context.cacheDir, "harness-proot")
    fun installed() = File(rootfs, ".openport-ready").isFile
    @Synchronized fun install() {
        if (installed()) return
        val arch = when (Build.SUPPORTED_ABIS.first()) { "arm64-v8a" -> "aarch64"; "armeabi-v7a" -> "armv7"; "x86_64" -> "x86_64"; else -> error("ABI não suportada.") }
        val staging = File(context.filesDir, "harness-alpine-staging")
        staging.deleteRecursively()
        try {
            context.assets.open("alpine/alpine-minirootfs-3.24.4-$arch.tgz").use { RootfsInstaller.extract(it, staging) }
            listOf("workspace", "tmp", "root").forEach { File(staging, it).mkdirs() }
            File(staging, "etc/resolv.conf").writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
            rootfs.deleteRecursively()
            check(staging.renameTo(rootfs)) { "Não foi possível concluir a instalação." }
            val test = ProcessRunner.run(alpine(arrayOf("/bin/sh", "-c", "printf OPENPORT_OK")), 15)
            check(test.startsWith("exit=0\n") && test.contains("OPENPORT_OK")) { "PRoot indisponível neste Android: $test" }
            File(rootfs, ".openport-ready").writeBytes(byteArrayOf(1))
        } catch (e: Exception) { staging.deleteRecursively(); throw e }
    }
    fun command(command: String, alpine: Boolean): ProcessBuilder = if (alpine) {
        check(installed()) { "Instale Alpine primeiro." }; alpine(arrayOf("/bin/sh", "-lc", command))
    } else androidShell(arrayOf("/system/bin/sh", "-c", command))
    fun interactive(alpine: Boolean): ProcessBuilder = if (alpine) {
        check(installed()) { "Instale Alpine primeiro." }; alpine(arrayOf("/bin/sh"))
    } else androidShell(arrayOf("/system/bin/sh"))
    private fun androidShell(command: Array<String>) = ProcessBuilder(*command).directory(workspace.root).apply {
        environment().putAll(mapOf("HOME" to workspace.root.absolutePath, "TMPDIR" to context.cacheDir.absolutePath, "TERM" to "dumb"))
    }
    private fun alpine(command: Array<String>): ProcessBuilder {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libproot_loader.so")
        check(proot.canExecute() && loader.isFile) { "Bibliotecas PRoot não extraídas pelo Android." }
        Files.createDirectories(temp.toPath())
        return ProcessBuilder(listOf(proot.absolutePath, "--kill-on-exit", "--link2symlink", "-0", "-r", rootfs.absolutePath, "-b", "/dev", "-b", "/proc", "-b", "${workspace.root.absolutePath}:/workspace", "-w", "/workspace") + command).directory(workspace.root).apply {
            environment().remove("LD_PRELOAD")
            environment().putAll(mapOf("PROOT_LOADER" to loader.absolutePath, "PROOT_TMP_DIR" to temp.absolutePath, "HOME" to "/root", "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "TERM" to "dumb", "LANG" to "C.UTF-8"))
        }
    }
}

object TermuxRunner {
    @android.annotation.SuppressLint("SdCardPath")
    fun execute(context: Context, command: String): String {
        val id = UUID.randomUUID().toString()
        val result = CompletableFuture<String>()
        AlpineCallback.pending[id] = result
        val callback = Intent(context, AlpineCallback::class.java).setAction("dev.openport.harness.ALPINE_RESULT").setData(Uri.parse("openport://alpine/$id"))
        val pending = PendingIntent.getBroadcast(context, id.hashCode(), callback, PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE)
        val run = Intent("com.termux.RUN_COMMAND").setClassName("com.termux", "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true).putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pending)
        return try { context.startService(run); result.get(90, TimeUnit.SECONDS) }
        finally { AlpineCallback.pending.remove(id); pending.cancel() }
    }
}
class AlpineCallback : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "dev.openport.harness.ALPINE_RESULT") return
        val future = pending.remove(intent.data?.lastPathSegment) ?: return
        val result = intent.getBundleExtra("result") ?: return
        future.complete("exit=${result.getInt("exitCode", -1)}\n${result.getString("stdout", "")}${result.getString("stderr", "")}${result.getString("errmsg", "")}")
    }
    companion object { val pending = ConcurrentHashMap<String, CompletableFuture<String>>() }
}
