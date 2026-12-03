package dev.openport.harness

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import android.view.ContextThemeWrapper
import java.io.File
import java.security.MessageDigest

/**
 * The host's shrunk resource IDs are NOT the new AndroidX runtime's IDs.
 * Load the additive resource table independently via Android's public archive
 * resource API. No host resource merging, reflection or hidden API is used.
 */
class HarnessResourceContext(base: Context) :
    ContextThemeWrapper(base, android.R.style.Theme_Material_NoActionBar) {
    private val isolated: Resources by lazy {
        val bytes = base.assets.open("harness-resources.apk").use { it.readBytes() }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val archive = File(base.codeCacheDir, "harness-resources-$hash.apk")
        if (!archive.isFile) {
            val pending = File.createTempFile("harness-resources-", ".tmp", base.codeCacheDir)
            try {
                pending.writeBytes(bytes)
                check(pending.renameTo(archive)) { "Falha ao preparar os recursos da interface." }
            } finally { pending.delete() }
        }
        val info = base.packageManager.getPackageArchiveInfo(archive.absolutePath, 0)
            ?.applicationInfo ?: error("Arquivo de recursos inválido.")
        info.sourceDir = archive.absolutePath
        info.publicSourceDir = archive.absolutePath
        base.packageManager.getResourcesForApplication(info)
    }
    override fun getResources(): Resources = isolated
    // Prompts, licenses and Alpine remain the host's exact original assets.
    override fun getAssets(): AssetManager = baseContext.assets
}
