package dev.openport.harness.engine

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Saída grande vai inteira para `stateDir/spill/<id>.txt`; o modelo recebe começo + fim + `ref`
 * e pagina com `read(ref=…)`. Ideia do spill do executor do Hermes.
 */
public class OutputSpill(stateDir: File, private val maxChars: Int) {
    private val dir = File(stateDir, "spill")

    public data class Shaped(val text: String, val truncated: Boolean, val ref: String?)

    public fun shape(callId: String, output: String): Shaped {
        if (output.length <= maxChars) return Shaped(output, false, null)
        val ref = "spill:" + safeId(callId)
        val file = fileFor(ref)
        dir.mkdirs()
        val temp = File(dir, file.name + ".tmp")
        temp.writeText(output, Charsets.UTF_8)
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        val marker = "\n\n[… saída de ${output.length} caracteres truncada; leia tudo com read(ref=\"$ref\", offset=N) …]\n\n"
        val budget = (maxChars - marker.length).coerceAtLeast(0)
        val head = output.take(budget * 2 / 3)
        val tail = output.takeLast(budget - head.length)
        return Shaped(head + marker + tail, true, ref)
    }

    /** Página de caracteres [offset, offset+limit); `next` = -1 quando acabou. */
    public fun page(ref: String, offset: Int, limit: Int): Pair<String, Int> {
        val file = fileFor(ref)
        if (!file.isFile) throw IOException("Referência inexistente: $ref")
        val text = file.readText(Charsets.UTF_8)
        if (offset > text.length) throw IOException("offset além do fim ($offset > ${text.length})")
        val end = minOf(text.length, offset + limit)
        return text.substring(offset, end) to (if (end < text.length) end else -1)
    }

    private fun fileFor(ref: String): File {
        if (!ref.startsWith("spill:")) throw PolicyViolation("invalid_ref", "Referência inválida: $ref")
        val id = ref.removePrefix("spill:")
        if (id != safeId(id) || id.isEmpty()) throw PolicyViolation("invalid_ref", "Referência inválida: $ref")
        return File(dir, "$id.txt")
    }

    private fun safeId(id: String): String = id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(96)
}
