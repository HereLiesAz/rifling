package com.azzahid.jezail.features.managers

import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.security.MessageDigest

/**
 * Fetches the pinned Frida Gadget release assets. Only compressed archives with the published SHA-256 are extracted;
 * extracted cache entries are keyed by that digest and re-checked against a private cache marker and ELF header.
 *
 * The release is deliberately not mirrored into the app repository. The caller supplies an app-private cache directory.
 */
internal object FridaGadgetAssets {
    const val VERSION = "17.32.3"
    const val RELEASE_TAG = "frida-gadget-v17.32"
    private const val RELEASE_BASE =
        "https://github.com/HereLiesAz/rifling/releases/download/$RELEASE_TAG/"
    private const val MAX_COMPRESSED_BYTES = 32L * 1024 * 1024
    private const val MAX_LIBRARY_BYTES = 128L * 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private val lock = Any()

    internal data class Asset(val abi: String, val fileName: String, val sha256: String, val elfClass: Int, val machine: Int)

    private val assets = listOf(
        Asset("armeabi-v7a", "frida-gadget-$VERSION-android-arm.so.xz",
            "6b1e5388f09c3f635e3b577ae6a8337e591205d08080c45c1018e857c2462dc6", 1, 40),
        Asset("arm64-v8a", "frida-gadget-$VERSION-android-arm64.so.xz",
            "de1d6a38eae89605f2df9cfb20cb082c10a2f20599094d789558a4259e00353e", 2, 183),
        Asset("x86", "frida-gadget-$VERSION-android-x86.so.xz",
            "92af43bf25e497732f38fbcb6f188c25c8554f575d2574d7b3d980b3928a19c8", 1, 3),
        Asset("x86_64", "frida-gadget-$VERSION-android-x86_64.so.xz",
            "537d186b94cbec168d1cf3505113928766a3abee3d10f75f865613e1ba2fe44a", 2, 62),
    ).associateBy { it.abi }

    fun supportedAbis(): Set<String> = assets.keys

    fun assetFor(abi: String): Asset =
        assets[abi] ?: throw IllegalArgumentException("No Frida Gadget asset is published for ABI $abi")

    fun downloadUrl(abi: String): String = RELEASE_BASE + assetFor(abi).fileName

    /** Progress labels are suitable for the Patch workspace's control-local progress display. */
    fun acquire(
        abi: String,
        cacheRoot: File,
        onProgress: (String, Float?) -> Unit = { _, _ -> },
        connectionFactory: (URL) -> URLConnection = { it.openConnection() },
    ): File = synchronized(lock) {
        val asset = assetFor(abi)
        val cacheDir = File(cacheRoot, "$VERSION/$abi-${asset.sha256.take(12)}")
        val library = File(cacheDir, "libgadget.so")
        val marker = File(cacheDir, "verified.sha256")
        if (isVerifiedCache(library, marker, asset)) {
            onProgress("Using verified Frida Gadget cache", 1f)
            return@synchronized library
        }

        cacheDir.deleteRecursively()
        require(cacheDir.mkdirs() || cacheDir.isDirectory) { "Cannot create the Frida Gadget cache" }
        val compressed = File(cacheDir, ".gadget.so.xz.part")
        val extracted = File(cacheDir, ".libgadget.so.part")
        try {
            onProgress("Downloading Frida Gadget $VERSION ($abi)", 0f)
            val connection = connectionFactory(URL(downloadUrl(abi)))
            try {
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                if (connection is HttpURLConnection) connection.instanceFollowRedirects = true
                connection.connect()
                if (connection is HttpURLConnection) {
                    require(connection.responseCode in 200..299) {
                        "Frida Gadget download returned HTTP ${connection.responseCode}"
                    }
                }
                val declaredSize = connection.contentLengthLong
                require(declaredSize <= MAX_COMPRESSED_BYTES) { "Frida Gadget archive exceeds the download limit" }
                var received = 0L
                connection.getInputStream().use { input ->
                    FileOutputStream(compressed).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            require(received <= MAX_COMPRESSED_BYTES) { "Frida Gadget archive exceeds the download limit" }
                            output.write(buffer, 0, count)
                            val fraction = if (declaredSize > 0) (received.toFloat() / declaredSize).coerceIn(0f, 0.75f) else null
                            onProgress("Downloading Frida Gadget $VERSION ($abi)", fraction)
                        }
                    }
                }
            } finally {
                if (connection is HttpURLConnection) connection.disconnect()
            }

            onProgress("Verifying Frida Gadget archive", 0.78f)
            require(sha256(compressed) == asset.sha256) { "Frida Gadget archive SHA-256 mismatch for $abi" }

            onProgress("Extracting Frida Gadget ($abi)", 0.82f)
            var expanded = 0L
            XZInputStream(BufferedInputStream(FileInputStream(compressed))).use { input ->
                FileOutputStream(extracted).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        expanded += count
                        require(expanded <= MAX_LIBRARY_BYTES) { "Extracted Frida Gadget exceeds the size limit" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            verifyElf(extracted, asset)
            val extractedSha = sha256(extracted)
            require(extracted.renameTo(library)) { "Cannot finalize the verified Frida Gadget library" }
            marker.writeText(asset.sha256 + "\n" + extractedSha + "\n", Charsets.US_ASCII)
            compressed.delete()
            onProgress("Frida Gadget ready ($abi)", 1f)
            library
        } catch (e: Exception) {
            compressed.delete()
            extracted.delete()
            library.delete()
            marker.delete()
            throw e
        }
    }

    private fun isVerifiedCache(library: File, marker: File, asset: Asset): Boolean {
        if (!library.isFile || !marker.isFile) return false
        return runCatching {
            val lines = marker.readLines(Charsets.US_ASCII)
            lines.size >= 2 && lines[0] == asset.sha256 && lines[1].matches(Regex("[a-f0-9]{64}")) &&
                sha256(library) == lines[1] && verifyElf(library, asset)
        }.getOrDefault(false)
    }

    private fun verifyElf(file: File, asset: Asset): Boolean {
        require(file.isFile && file.length() >= 20) { "Extracted Gadget is not a valid ELF library" }
        val header = ByteArray(20)
        FileInputStream(file).use { input ->
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                require(count > 0) { "Truncated Gadget ELF header" }
                offset += count
            }
        }
        verifyElfHeader(header, asset.abi)
        return true
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    internal fun verifyElfHeader(header: ByteArray, abi: String) {
        require(header.size >= 20) { "Truncated Gadget ELF header" }
        val asset = assetFor(abi)
        require(header[0] == 0x7f.toByte() && header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte()) { "Extracted Gadget has no ELF header" }
        require((header[4].toInt() and 0xff) == asset.elfClass && (header[5].toInt() and 0xff) == 1 &&
            (header[6].toInt() and 0xff) == 1) {
            "Extracted Gadget has the wrong ELF class, byte order or version for $abi"
        }
        val type = (header[16].toInt() and 0xff) or ((header[17].toInt() and 0xff) shl 8)
        require(type == 3) { "Extracted Gadget is not an ELF shared object for $abi" }
        val machine = (header[18].toInt() and 0xff) or ((header[19].toInt() and 0xff) shl 8)
        require(machine == asset.machine) { "Extracted Gadget has the wrong ELF machine for $abi" }
    }
}
