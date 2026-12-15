package com.azzahid.jezail.ui.app

import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.PatchProvenance
import com.azzahid.jezail.features.managers.PatchBuild
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest

/**
 * Keeps a built patched APK and its provenance across process death, in a directory the caller places under the app's no-backup files
 * directory (never cache, which the system may empty while the user still needs the file). [PatchWorkspace.build] writes the APK straight
 * into this directory; [commit] then writes the provenance beside it, and the provenance's presence marks the pair as complete.
 * [restore] checks both files against each other before it hands them back, and deletes the directory if they do not agree.
 *
 * Plain files and Gson only, so it is tested on the JVM.
 */
internal object PatchResultStore {
    const val OUTPUT_NAME = "patched.apk"
    const val PROVENANCE_NAME = "patched.apk.provenance.json"
    private const val MAX_PROVENANCE_BYTES = 8L * 1024 * 1024
    private val gson = Gson()
    private val sha256 = Regex("[a-f0-9]{64}")

    /** Mark the build in [dir] complete by writing its provenance next to the APK. The APK must already be at [dir]/[OUTPUT_NAME]. */
    fun commit(dir: File, build: PatchBuild) {
        require(build.output.name == OUTPUT_NAME && build.output.parentFile?.absoluteFile == dir.absoluteFile) { "The APK is not in the store" }
        val temporary = File(dir, "$PROVENANCE_NAME.part")
        temporary.writeText(build.provenanceJson, Charsets.UTF_8)
        check(temporary.renameTo(File(dir, PROVENANCE_NAME))) { "Could not write the provenance record" }
    }

    /** The saved build, or null when there is none or it does not check out (then the directory is removed). */
    fun restore(dir: File): PatchBuild? {
        if (!dir.exists()) return null
        val restored = runCatching { read(File(dir, OUTPUT_NAME), File(dir, PROVENANCE_NAME)) }.getOrNull()
        if (restored == null) clear(dir)
        return restored
    }

    /** Delete the saved build and anything half-written beside it. */
    fun clear(dir: File) {
        dir.deleteRecursively()
    }

    private fun read(apk: File, provenanceFile: File): PatchBuild {
        require(apk.isFile && provenanceFile.isFile && provenanceFile.length() in 1..MAX_PROVENANCE_BYTES)
        val text = provenanceFile.readText(Charsets.UTF_8)
        val tree = JsonParser.parseString(text).asJsonObject
        val comparisonJson = tree.remove("buildComparison")
        val provenance = requireNotNull(gson.fromJson(tree, PatchProvenance::class.java))
        // Touch what the screen reads: a record that lacks them would otherwise fail later, far from here.
        require(sha256.matches(provenance.outputSha256) && provenance.applied.isNotEmpty())
        require(provenance.signerCertificateSha256.size >= 0 && provenance.notes.size >= 0)
        require(apk.length() == provenance.outputBytes)
        require(digest(apk) == provenance.outputSha256)
        val comparison = comparisonJson?.let { runCatching { gson.fromJson(it, BuildComparison::class.java) }.getOrNull() }
        return PatchBuild(apk, provenance, text, comparison)
    }

    private fun digest(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
