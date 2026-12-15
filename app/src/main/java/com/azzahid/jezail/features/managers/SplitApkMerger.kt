package com.azzahid.jezail.features.managers

import com.reandroid.apk.ApkBundle
import com.reandroid.apk.ApkModule
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Turns whatever the user has of an installed app into one APK: a single APK, a base APK plus its split APKs (`split_config.*.apk`,
 * `config.*.apk`, feature splits), or a bundle archive (`.apks`, `.xapk`, `.apkm`, or any zip that holds `.apk` files). The merge is done
 * by ARSCLib (resources, resource tables, manifest and split metadata are combined; the "split required" markers are removed), then the
 * archive is normalised ([ApkArchive]) so Android accepts it.
 *
 * Nothing is guessed: every file must be an APK or a bundle of APKs, all must be for one package and one version code, there must be one
 * base, and no split may appear twice. Anything else is refused with a message that names the file. The merged APK is a different archive
 * from the original, so any signature is gone; sign it afterwards (the patch workspace does, with the user's key).
 *
 * Pure JVM, no `android.*`: the patch workspace and the `tools/apk-tool` command line use this same file.
 */
internal object SplitApkMerger {
    const val MAX_FILES = 128
    const val MAX_FILE_BYTES = 1024L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 512L * 1024 * 1024

    class Merged(
        val output: File,
        /** The package every input belongs to. */
        val packageName: String,
        val versionCode: Int?,
        /** The APK files that went in, as named inside bundles. */
        val inputs: List<String>,
        /** Split names merged into the base (empty when the input was a single APK). */
        val splits: List<String>,
        /** True when more than one APK was combined; false when a single APK was only copied. */
        val merged: Boolean,
        val notes: List<String>,
    ) {
        /** One line for a status row: "5 APKs merged into one (com.example, versionCode 12)". */
        fun summary(): String = if (merged) {
            "${inputs.size} APKs merged into one ($packageName${versionCode?.let { ", versionCode $it" } ?: ""})"
        } else {
            "$packageName${versionCode?.let { ", versionCode $it" } ?: ""}"
        }
    }

    /** True when [file] is a zip with `.apk` entries and no manifest of its own: a bundle of APKs, not an APK. */
    fun looksLikeBundle(file: File): Boolean = try {
        ZipFile(file).use { zip -> zip.getEntry("AndroidManifest.xml") == null && zip.entries().asSequence().any { isApkName(it.name) } }
    } catch (_: IOException) {
        false
    }

    /**
     * Combine [inputs] into [output]. [scratch] is an empty or absent directory for the extracted splits; it is deleted afterwards.
     * Throws [IllegalArgumentException] with a user-readable message for anything that is not a coherent set of APKs.
     */
    fun merge(
        inputs: List<File>, output: File, scratch: File,
        /** Told which step is running and how far the whole merge has got (0 to 1), so a screen can show it. */
        onStep: (label: String, fraction: Float) -> Unit = { _, _ -> },
    ): Merged {
        require(inputs.isNotEmpty()) { "Choose an APK, a base APK with its splits, or a bundle (.apks, .xapk, .apkm)." }
        require(inputs.all { it.isFile }) { "A chosen file is missing." }
        scratch.deleteRecursively()
        require(scratch.mkdirs()) { "Cannot create scratch space." }
        val notes = ArrayList<String>()
        var bundle: ApkBundle? = null
        try {
            onStep("Reading", 0.05f)
            val apks = expand(inputs, scratch, notes)
            val loaded = apks.mapIndexed { i, apk -> load(apk).also { onStep("Reading", 0.05f + 0.35f * (i + 1) / apks.size) } }
            val modules = ArrayList<ApkModule>()
            try {
                for (entry in loaded) modules += entry.module
                val facts = loaded.map { it.facts }
                val checked = validate(facts)
                if (modules.size == 1) {
                    // One plain APK: nothing to merge. It is still normalised, so what comes out of here is always installable.
                    modules.single().close()
                    onStep("Aligning", 0.6f)
                    ApkArchive.normalize(apks.single().file, output)
                    return Merged(output, checked.packageName, checked.versionCode, apks.map { it.label }, emptyList(), false, notes)
                }
                // ARSCLib recognises the base of a bundle by its launcher activity; without one it cannot merge, and says so unhelpfully.
                require(modules.any { it.isBaseModule }) {
                    "The base APK has no launcher activity, which the merger needs to recognise it. Merge this app with bundletool or APKEditor instead."
                }
                bundle = ApkBundle().also { b -> modules.forEachIndexed { i, m -> m.setModuleName(facts[i].moduleName); b.addModule(m) } }
                onStep("Merging", 0.45f)
                val merged = bundle.mergeModules()
                val raw = File(scratch, "merged.apk")
                onStep("Writing", 0.7f)
                merged.writeApk(raw)
                merged.close()
                onStep("Aligning", 0.85f)
                ApkArchive.normalize(raw, output)
                return Merged(
                    output, checked.packageName, checked.versionCode, apks.map { it.label },
                    facts.filter { it.split != null }.map { it.split!! }, true, notes,
                )
            } finally {
                runCatching { bundle?.close() }
                modules.forEach { runCatching { it.close() } }
            }
        } finally {
            scratch.deleteRecursively()
        }
    }

    // ---- reading the inputs --------------------------------------------------------------------------------------------------

    private class Apk(val file: File, val label: String)

    private class Facts(val label: String, val moduleName: String, val packageName: String, val versionCode: Int?, val split: String?, val isBase: Boolean)

    private class Loaded(val module: ApkModule, val facts: Facts)

    private fun isApkName(name: String) = !name.endsWith("/") && name.lowercase().endsWith(".apk")

    /** Every APK among [inputs]: plain APKs as they are, bundles extracted into [scratch]. */
    private fun expand(inputs: List<File>, scratch: File, notes: MutableList<String>): List<Apk> {
        val apks = ArrayList<Apk>()
        var total = 0L
        var counter = 0
        fun room(bytes: Long) {
            total += bytes
            require(apks.size < MAX_FILES) { "Too many APK files (limit $MAX_FILES)." }
            require(total <= MAX_TOTAL_BYTES) { "The APKs are too large to merge here (limit ${MAX_TOTAL_BYTES / (1024 * 1024)} MiB in total)." }
        }
        for (input in inputs) {
            val isZip = try {
                ZipFile(input).use { true }
            } catch (_: IOException) {
                false
            }
            require(isZip) { "${input.name} is not an APK or a bundle of APKs." }
            if (ZipFile(input).use { it.getEntry("AndroidManifest.xml") != null }) {
                room(input.length())
                apks += Apk(input, input.name)
                continue
            }
            ZipFile(input).use { zip ->
                val found = zip.entries().asSequence().filter { isApkName(it.name) }.toList()
                require(found.isNotEmpty()) { "${input.name} is not an APK and holds no APK files." }
                val skipped = zip.entries().asSequence().count { !it.isDirectory && !isApkName(it.name) }
                if (skipped > 0) notes += "${input.name}: $skipped files that are not APKs (manifest, expansion data) were left out."
                for (entry in found) {
                    val leaf = entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val target = File(scratch, "${counter++}-$leaf")
                    require(target.canonicalPath.startsWith(scratch.canonicalPath + File.separator)) { "Unsafe entry name: ${entry.name}" }
                    zip.getInputStream(entry).use { copyBounded(it, target, MAX_FILE_BYTES) }
                    room(target.length())
                    apks += Apk(target, entry.name.substringAfterLast('/'))
                }
            }
        }
        return apks
    }

    private fun copyBounded(input: InputStream, target: File, limit: Long) {
        var total = 0L
        target.outputStream().buffered().use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= limit) { "An APK in the bundle is larger than ${limit / (1024 * 1024)} MiB." }
                out.write(buffer, 0, n)
            }
        }
    }

    private fun load(apk: Apk): Loaded {
        val module = try {
            ApkModule.loadApkFile(apk.file, apk.label.removeSuffix(".apk"))
        } catch (e: Exception) {
            throw IllegalArgumentException("${apk.label} could not be read as an APK: ${e.message ?: e.javaClass.simpleName}")
        }
        try {
            module.setLoadDefaultFramework(false)
            val manifest = module.androidManifest ?: throw IllegalArgumentException("${apk.label} has no AndroidManifest.xml.")
            val pkg = manifest.packageName ?: throw IllegalArgumentException("${apk.label} declares no package name.")
            val split = if (manifest.isSplit) manifest.split else null
            val facts = Facts(apk.label, split ?: "base", pkg, manifest.versionCode, split, isBase = !manifest.isSplit)
            return Loaded(module, facts)
        } catch (e: Throwable) {
            runCatching { module.close() }
            if (e is IllegalArgumentException) throw e
            throw IllegalArgumentException("${apk.label} could not be read as an APK: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private class Checked(val packageName: String, val versionCode: Int?)

    /** The inputs must be one app: one package, one version code, exactly one base, every split once. */
    private fun validate(facts: List<Facts>): Checked {
        val packages = facts.map { it.packageName }.distinct()
        require(packages.size == 1) { "The APKs belong to different apps: ${packages.joinToString(", ")}." }
        val versions = facts.mapNotNull { it.versionCode }.distinct()
        require(versions.size <= 1) { "The APKs are different versions of the app (version codes ${versions.joinToString(", ")})." }
        val bases = facts.filter { it.isBase }
        require(bases.size <= 1) { "More than one base APK: ${bases.joinToString(", ") { it.label }}." }
        require(bases.isNotEmpty()) { "No base APK: every file declares a split (${facts.joinToString(", ") { it.label }})." }
        val names = facts.map { it.moduleName }
        val duplicate = names.groupBy { it }.filterValues { it.size > 1 }.keys.firstOrNull()
        require(duplicate == null) { "The split \"$duplicate\" appears more than once." }
        return Checked(packages.single(), versions.singleOrNull())
    }
}
