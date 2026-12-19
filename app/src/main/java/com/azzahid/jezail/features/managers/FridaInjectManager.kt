package com.azzahid.jezail.features.managers

import android.content.Context
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.services.withRootFS
import com.azzahid.jezail.core.utils.downloadFile
import com.azzahid.jezail.core.utils.extractXZFile
import java.io.File

/**
 * Installs the pinned `frida-inject`, the on-device client that [FridaCapture] runs to attach to an app. Same rules as the server install:
 * the download and the extracted binary are both checked against the pin before anything is written to the device, and the installed
 * binary is checked again before every run. Large (about 85 MB on arm64), so it is installed only when call capture is first used.
 */
object FridaInjectManager {
    private val rootPath = File("/data/local/tmp/.jezail/frida")
    val binaryPath: File get() = File(rootPath, "frida-inject")

    internal var shell: ShellRunner = LibsuShellRunner

    private fun abi(): String =
        FridaPin.abiFor(shell.run("getprop ro.product.cpu.abi").out.joinToString(" "))
            ?: error("No pinned Frida build for this device's ABI")

    /** The installed binary's SHA-256 matches the pin for this device. */
    fun isInstalledAndVerified(): Boolean = runCatching {
        // Root-own and close the directory before the digest is read, so the file cannot be swapped between the check and the run.
        runCatching { shell.run(FridaCommands.restrictInstallDirCommand(binaryPath.absolutePath)) }
        val expected = FridaPin.injectBuilds[abi()]?.binarySha256 ?: return@runCatching false
        val result = shell.run("sha256sum ${FridaCommands.quote(binaryPath.absolutePath)}")
        result.isSuccess && FridaPin.parseSha256Sum(result.out.joinToString(" "))?.let { FridaPin.matches(it, expected) } == true
    }.getOrDefault(false)

    /**
     * [onProgress] says which step is running and how far the whole install has got (0 to 1; the download is most of it), so the screen
     * can show it on the control that started it.
     */
    suspend fun install(context: Context, onProgress: (stage: String, fraction: Float) -> Unit = { _, _ -> }) {
        try {
            val pinnedAbi = abi()
            val tmp = File(context.cacheDir, "frida-inject").apply { deleteRecursively(); mkdirs() }
            try {
                val xz = File(tmp, "frida-inject.xz")
                onProgress("Downloading", 0f)
                downloadFile(FridaPin.injectDownloadUrl(pinnedAbi), xz, FridaPin.MAX_DOWNLOAD_BYTES) { received, total ->
                    onProgress("Downloading", if (total > 0) 0.75f * (received.toFloat() / total).coerceIn(0f, 1f) else 0f)
                }
                onProgress("Checking", 0.76f)
                if (!FridaPin.verifyInjectArchive(pinnedAbi, xz)) throw SecurityException("The download failed its integrity check; nothing was installed")
                val binary = File(tmp, "frida-inject")
                onProgress("Unpacking", 0.80f)
                extractXZFile(xz, binary)
                onProgress("Checking", 0.88f)
                if (!FridaPin.verifyInjectBinary(pinnedAbi, binary)) throw SecurityException("The extracted binary failed its integrity check; nothing was installed")
                onProgress("Installing", 0.92f)
                withRootFS { fs ->
                    val target = fs.getFile(binaryPath.absolutePath)
                    target.parentFile?.mkdirs()
                    binary.inputStream().use { input -> target.newOutputStream().use { output -> input.copyTo(output) } }
                    target.setExecutable(true, false)
                }
            } finally {
                tmp.deleteRecursively()
            }
            onProgress("Installing", 1f)
            Audit.record("frida.inject.install", "success")
        } catch (t: Throwable) {
            Audit.record("frida.inject.install", "failure", mapOf("error" to (t::class.simpleName ?: "error")))
            throw t
        }
    }
}
