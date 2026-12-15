package com.azzahid.jezail.features.managers

import java.io.File
import java.security.MessageDigest

/**
 * The one Frida server build Rifling will install and run.
 *
 * The version and SHA-256 digests below were computed from the official release assets
 * (`https://github.com/frida/frida/releases/download/17.31.1/`) on 2026-12-14. They were not
 * cross-checked against an independent source: the release page did not list asset digests when
 * queried. Updating Frida means changing this pin in an app release, never following "latest".
 *
 * Both the downloaded archive and the extracted binary are pinned, so an install is verified before
 * anything is written to the device and an installed binary is re-verified before it is started.
 */
internal object FridaPin {

    const val VERSION = "17.31.1"

    /** Larger than the biggest pinned archive (x86_64, ~45 MB) with headroom; bounds a hostile download. */
    const val MAX_DOWNLOAD_BYTES = 80L * 1024 * 1024

    data class Build(val archiveSha256: String, val binarySha256: String)

    /** Keyed by the Frida ABI name (`arm64`, `x86_64`). Other ABIs have no pinned build and are refused. */
    val builds: Map<String, Build> = mapOf(
        "arm64" to Build(
            archiveSha256 = "5ea825e7c352bb883a95acf9a18884655864f10db9428ccf42cc5035b09d04da",
            binarySha256 = "a5438558278e88dcdc5d870f3d7ee6d0b8fd290c4aac54819d4e96b9fce3958d",
        ),
        "x86_64" to Build(
            archiveSha256 = "d10054badd8d5558bae804d53611a6021ec47a9a24cc74d59c96c8909c2963d6",
            binarySha256 = "e08fe2b40393c61d1e32d41ea04f85fd8d1eec0d9037c5eec6781cb3613c0fde",
        ),
    )

    /**
     * `frida-inject` of the same release: the on-device client that attaches to an app and runs the capture script. Digests computed from
     * the official release assets on 2026-12-15 (`frida-inject-17.31.1-android-<abi>.xz`), not cross-checked against an independent source.
     */
    val injectBuilds: Map<String, Build> = mapOf(
        "arm64" to Build(
            archiveSha256 = "bcc456084b5377d41108f41feff10db712bcfcbbf26231f4253ef4c724de3ee2",
            binarySha256 = "858e8806b03aae9edbd11f8c416ea7bb340491d3899eb27117a6b375c35d4f27",
        ),
        "x86_64" to Build(
            archiveSha256 = "0fbb6dacb5f4541d0168bb6d0bdb88fae4072d56e0f77b03d4841bd0cd3506b1",
            binarySha256 = "000d16f7b8aa74c9b86d788ffc536aed043be10c53da822953977f2857181127",
        ),
    )

    fun injectDownloadUrl(abi: String): String =
        "https://github.com/frida/frida/releases/download/$VERSION/frida-inject-$VERSION-android-$abi.xz"

    fun verifyInjectArchive(abi: String, file: File): Boolean {
        val expected = injectBuilds[abi]?.archiveSha256 ?: return false
        return matches(sha256Hex(file), expected)
    }

    fun verifyInjectBinary(abi: String, file: File): Boolean {
        val expected = injectBuilds[abi]?.binarySha256 ?: return false
        return matches(sha256Hex(file), expected)
    }

    /** Maps `ro.product.cpu.abi` to a pinned Frida ABI, or null when there is no pinned build. */
    fun abiFor(cpuAbi: String): String? = when {
        cpuAbi.trim().startsWith("arm64") -> "arm64"
        cpuAbi.trim() == "x86_64" -> "x86_64"
        else -> null
    }

    fun downloadUrl(abi: String): String =
        "https://github.com/frida/frida/releases/download/$VERSION/frida-server-$VERSION-android-$abi.xz"

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun matches(actualHex: String, expectedHex: String): Boolean =
        MessageDigest.isEqual(actualHex.lowercase().toByteArray(), expectedHex.lowercase().toByteArray())

    fun verifyArchive(abi: String, file: File): Boolean {
        val expected = builds[abi]?.archiveSha256 ?: return false
        return matches(sha256Hex(file), expected)
    }

    fun verifyBinary(abi: String, file: File): Boolean {
        val expected = builds[abi]?.binarySha256 ?: return false
        return matches(sha256Hex(file), expected)
    }

    /** Parses the first field of `sha256sum` output (`<hex>  <path>`); null if it is not a SHA-256 hex digest. */
    fun parseSha256Sum(output: String): String? =
        output.trim().substringBefore(' ').lowercase().takeIf { Regex("^[0-9a-f]{64}$").matches(it) }
}
