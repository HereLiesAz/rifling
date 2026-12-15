package com.azzahid.jezail.core.data.models

import java.io.File
import java.security.MessageDigest

enum class ArtifactRole { BASE, SPLIT }

/** One APK of an installed app with its own identity; entries from different artifacts are never merged by path. */
data class StaticArtifactEntry(val name: String, val role: ArtifactRole, val inventory: StaticArtifactInventory)

/**
 * A base APK and its split APKs analysed together. Each artifact keeps its own name, role, digest and inventory
 * (splits repeat paths such as `AndroidManifest.xml`), and [combinedSha256] identifies the whole set. Package
 * identity of the set is a claim that all artifacts came from one install directory, not a signature check.
 */
data class StaticArtifactSet(val entries: List<StaticArtifactEntry>, val combinedSha256: String) {

    val dexFileCount: Int get() = entries.sumOf { it.inventory.dexFiles.size }
    val nativeLibraryCount: Int get() = entries.sumOf { it.inventory.nativeLibraries.size }
    val symbolCount: Int get() = entries.sumOf { it.inventory.symbols.size }
    val truncated: Boolean get() = entries.any { it.inventory.truncated }

    /**
     * Declared libraries across every artifact, one row per distinct (group, name, version, source), sorted. Null
     * when no artifact carries a dependency list (inventories read before dependency scanning existed).
     */
    fun mergedDependencies(): List<DeclaredDependency>? {
        val lists = entries.mapNotNull { it.inventory.dependencies }
        if (lists.isEmpty()) return null
        return lists.flatten().distinct().sortedWith(
            compareBy({ it.group.orEmpty() }, { it.name }, { it.version.orEmpty() }, { it.source })
        )
    }

    /** Native library entries across every artifact, distinct and sorted. */
    fun mergedNativeLibraries(): List<String> = entries.flatMap { it.inventory.nativeLibraries }.distinct().sorted()

    /** Exact container within one named artifact; never a search across artifacts. */
    fun resolveNative(artifact: String, container: String, address: Long): List<StaticSymbol> =
        entries.firstOrNull { it.name == artifact }?.inventory?.resolveNative(container, address).orEmpty()

    /** Recheck a private checkpoint or a freshly built set. */
    fun validate() {
        require(entries.size in 1..StaticArtifactSetReader.MAX_ARTIFACTS)
        require(entries.count { it.role == ArtifactRole.BASE } == 1)
        require(entries.map { it.name }.distinct().size == entries.size)
        require(entries.all { StaticArtifactSetReader.validName(it.name) && it.inventory.sha256.matches(sha) })
        require(combinedSha256 == StaticArtifactSetReader.combine(entries))
    }

    private companion object {
        val sha = Regex("[a-f0-9]{64}")
    }
}

internal object StaticArtifactSetReader {
    const val MAX_ARTIFACTS = 32
    const val MAX_TOTAL_BYTES = 512L * 1024 * 1024
    const val BASE_NAME = "base.apk"
    private val namePattern = Regex("[A-Za-z0-9_.-]{1,128}")

    fun validName(name: String) = namePattern.matches(name) && name.endsWith(".apk") && !name.startsWith(".")

    fun role(name: String) = if (name == BASE_NAME) ArtifactRole.BASE else ArtifactRole.SPLIT

    /** A digest over the sorted `name:sha256` lines, so the set's identity does not depend on read order. */
    fun combine(entries: List<StaticArtifactEntry>): String {
        val text = entries.sortedBy { it.name }.joinToString("") { it.name + ":" + it.inventory.sha256 + "\n" }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** [files] pairs an APK file name (as listed on the device) with a readable copy. Exactly one must be `base.apk`. */
    fun read(files: List<Pair<String, File>>): StaticArtifactSet {
        require(files.size in 1..MAX_ARTIFACTS) { "Unsupported number of APKs" }
        require(files.all { validName(it.first) }) { "Unsupported APK name" }
        require(files.map { it.first }.distinct().size == files.size) { "Duplicate APK name" }
        require(files.count { it.first == BASE_NAME } == 1) { "Exactly one base.apk is required" }
        require(files.sumOf { it.second.length() } <= MAX_TOTAL_BYTES) { "APK set exceeds the size limit" }
        val entries = files.sortedWith(compareBy({ it.first != BASE_NAME }, { it.first })).map { (name, file) ->
            StaticArtifactEntry(name, role(name), StaticArtifactReader.read(file))
        }
        return StaticArtifactSet(entries, combine(entries)).also { it.validate() }
    }
}

/** Validates the `pm path` output for an installed package before any file is copied. */
internal object InstalledApkPaths {
    private val pathPattern = Regex("^/[A-Za-z0-9_./=~+-]+\\.apk$")

    /** All paths must be plain absolute `.apk` paths in one directory, with exactly one `base.apk`. */
    fun validate(paths: List<String>): List<String> {
        require(paths.size in 1..StaticArtifactSetReader.MAX_ARTIFACTS) { "Unsupported number of APK paths" }
        require(paths.all { pathPattern.matches(it) && !it.contains("..") }) { "Unsupported APK path" }
        require(paths.map { it.substringBeforeLast('/') }.distinct().size == 1) { "APKs are not in one install directory" }
        require(paths.all { StaticArtifactSetReader.validName(it.substringAfterLast('/')) }) { "Unsupported APK name" }
        require(paths.count { it.substringAfterLast('/') == StaticArtifactSetReader.BASE_NAME } == 1) { "Exactly one base.apk is required" }
        return paths
    }
}
