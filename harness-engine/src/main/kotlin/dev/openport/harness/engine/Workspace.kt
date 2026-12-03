package dev.openport.harness.engine

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Erro de política detectado ao resolver um caminho (vira status `negado`, nunca chega ao handler). */
public class PolicyViolation(public val code: String, message: String) : Exception(message)

/** Conflito de versão: o arquivo mudou desde a última leitura (`expectedHash` não bate). */
public class VersionConflict(message: String) : Exception(message)

/**
 * Pasta de trabalho com contenção canônica (resolve symlinks), caminhos relativos,
 * limite de 512 KiB e gravação atômica. Port em Kotlin das regras do Workspace.java original,
 * mais hash de conteúdo para a precondição de versão.
 */
public class Workspace(root: File, private val privateDirs: List<File> = emptyList()) {
    public val root: File = root.canonicalFile

    init {
        if (!this.root.isDirectory && !this.root.mkdirs()) throw IOException("Não foi possível criar a pasta de trabalho.")
    }

    private val privateCanonical = privateDirs.map { it.canonicalFile }

    public fun resolve(path: String): File {
        if (path.indexOf('\u0000') >= 0) throw PolicyViolation("invalid_path", "Caminho com byte nulo.")
        if (path.isBlank()) throw PolicyViolation("invalid_path", "Caminho vazio.")
        if (File(path).isAbsolute || path.startsWith("~")) throw PolicyViolation("outside_workspace", "Use um caminho relativo à pasta de trabalho.")
        val target = File(root, path).canonicalFile
        if (target != root && !target.toPath().startsWith(root.toPath())) {
            throw PolicyViolation("outside_workspace", "Caminho fora da pasta de trabalho: $path")
        }
        for (dir in privateCanonical) {
            if (target == dir || target.toPath().startsWith(dir.toPath())) {
                throw PolicyViolation("private_state", "Caminho reservado ao estado interno do motor.")
            }
        }
        return target
    }

    /** Caminho relativo normalizado (chave estável para política e precondição de versão). */
    public fun key(path: String): String = relative(resolve(path))

    public fun relative(file: File): String =
        if (file == root) "." else root.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/')

    public fun exists(path: String): Boolean = resolve(path).isFile

    public fun readText(path: String): String {
        val file = resolve(path)
        if (!file.isFile) throw IOException("Arquivo inexistente: $path")
        if (file.length() > MAX_FILE) throw IOException("Arquivo maior que 512 KiB.")
        return decode(Files.readAllBytes(file.toPath()))
    }

    public fun list(path: String): List<String> {
        val dir = resolve(path)
        if (!dir.isDirectory) throw IOException("Não é pasta: $path")
        return (dir.list() ?: emptyArray()).sorted()
    }

    public fun isDirectory(path: String): Boolean = resolve(path).isDirectory

    /** Hash do conteúdo atual, ou [ABSENT] se o arquivo não existe. */
    public fun hash(path: String): String {
        val file = resolve(path)
        return if (file.isFile) sha256(Files.readAllBytes(file.toPath())) else ABSENT
    }

    public fun writeText(path: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE) throw IOException("Texto maior que 512 KiB.")
        val file = resolve(path)
        if (file == root || file.isDirectory) throw IOException("Informe um arquivo, não uma pasta.")
        val parent = file.toPath().parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, ".openport-", ".tmp")
        try {
            Files.write(temp, bytes)
            Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    public fun delete(path: String) {
        Files.deleteIfExists(resolve(path).toPath())
    }

    /** Arquivos regulares sob [path], sem seguir symlinks, ordenados, no máximo 10 000. */
    public fun files(path: String): List<String> {
        val start = resolve(path).toPath()
        val found = ArrayList<String>()
        Files.walk(start, 24).use { stream ->
            val it = stream.iterator()
            while (it.hasNext() && found.size < 10_000) {
                val entry: Path = it.next()
                if (Files.isSymbolicLink(entry) || !Files.isRegularFile(entry)) continue
                val rel = root.toPath().relativize(entry).toString().replace(File.separatorChar, '/')
                if (privateCanonical.any { entry.toFile().canonicalFile.toPath().startsWith(it.toPath()) }) continue
                found += rel
            }
        }
        found.sort()
        return found
    }

    public fun glob(pattern: String, path: String, limit: Int = 200): List<String> {
        val fs = FileSystems.getDefault()
        val matcher = fs.getPathMatcher("glob:$pattern")
        val tail = if (pattern.startsWith("**/")) fs.getPathMatcher("glob:" + pattern.substring(3)) else null
        val out = ArrayList<String>()
        for (file in files(path)) {
            val p = Paths.get(file)
            if (matcher.matches(p) || tail?.matches(p) == true) out += file
            if (out.size >= limit) break
        }
        return out
    }

    public fun grep(regex: Regex, path: String, limit: Int = 200): List<String> {
        val out = ArrayList<String>()
        for (file in files(path)) {
            val text = try { readText(file) } catch (_: IOException) { continue }
            text.split('\n').forEachIndexed { i, line ->
                if (out.size < limit && regex.containsMatchIn(line)) out += "$file:${i + 1}:${line.take(500)}"
            }
            if (out.size >= limit) break
        }
        return out
    }

    public companion object {
        public const val MAX_FILE: Int = 512 * 1024
        public const val ABSENT: String = "absent"

        public fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        public fun sha256(text: String): String = sha256(text.toByteArray(Charsets.UTF_8))

        internal fun decode(bytes: ByteArray): String {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            if (text.indexOf('\u0000') >= 0) throw IOException("Arquivo binário.")
            return text
        }
    }
}
