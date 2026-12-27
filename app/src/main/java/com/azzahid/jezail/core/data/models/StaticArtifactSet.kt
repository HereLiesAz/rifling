package com.azzahid.jezail.core.data.models

import java.io.File
import java.security.MessageDigest

enum class ArtifactRole { BASE, SPLIT }

/** One APK of an installed app with its own identity; entries from different artifacts are never merged by path. */
data class StaticArtifactEntry(val name: String, val role: ArtifactRole, val inventory: StaticArtifactInventory)

data class StaticArtifactClassBytes(val artifact: String, val classBytes: DexClassBytes)

/**
 * A base APK and its split APKs analysed together. Each artifact keeps its own name, role, digest and inventory
 * (splits repeat paths such as `AndroidManifest.xml`), and [combinedSha256] identifies the whole set. Package
 * identity of the set is a claim that all artifacts came from one install directory, not a signature check.
 */
data class StaticArtifactSet(val entries: List<StaticArtifactEntry>, val combinedSha256: String) {

    val dexFileCount: Int get() = entries.sumOf { it.inventory.dexFiles.size }
    val nativeLibraryCount: Int get() = entries.sumOf { it.inventory.nativeLibraries.size }
    val symbolCount: Int get() = entries.sumOf { it.inventory.symbols.size }
    /** ABI directories actually present in native-library paths across the APK set. */
    fun mergedAbis(): List<String>? {
        if (entries.any { it.inventory.abis == null }) return null
        return entries.flatMap { it.inventory.abis.orEmpty() }.distinct().sorted()
    }
    /** Exact DEX class structures with the owning APK/split retained. */
    fun mergedClassBytes(): List<StaticArtifactClassBytes>? {
        if (entries.any { it.inventory.dexClassBytes == null }) return null
        return entries.flatMap { entry ->
            entry.inventory.dexClassBytes.orEmpty().map { StaticArtifactClassBytes(entry.name, it) }
        }
    }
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

    /** Resolve the base manifest's declared Application class against definitions from every split. */
    fun mergedApplicationClass(): ApplicationClassAnalysis? {
        val declaration = entries.firstOrNull { it.role == ArtifactRole.BASE }?.inventory?.applicationClass ?: return null
        val declared = declaration.resolvedName ?: return declaration
        if (entries.any { it.inventory.dexClasses == null }) {
            return declaration.copy(status = "DEX_CLASS_INVENTORY_UNAVAILABLE", classFound = false)
        }
        val grouped = entries.flatMap { it.inventory.dexClasses.orEmpty() }.groupBy { it.name }
        if (grouped[declared].orEmpty().size > 1) return declaration.copy(status = "DUPLICATE_CLASS_DEFINITION", classFound = false)
        val classes = grouped.mapValues { it.value.first() }
        val chain = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        var current: String? = declared
        repeat(64) {
            val name = current ?: return declaration.copy(status = "SUPERCLASS_UNRESOLVED", superclassChain = chain)
            if (!seen.add(name)) return declaration.copy(status = "HIERARCHY_CYCLE", superclassChain = chain)
            if (grouped[name].orEmpty().size > 1) return declaration.copy(status = "DUPLICATE_CLASS_DEFINITION", classFound = true, superclassChain = chain)
            chain += name
            if (name == "android.app.Application") return declaration.copy(status = "CUSTOM_APPLICATION_SUBCLASS", classFound = true, superclassChain = chain)
            val parent = classes[name]?.superclass
                ?: return declaration.copy(status = when {
                    name == declared -> "CLASS_NOT_FOUND"
                    entries.any { it.inventory.truncated } -> "DEX_CLASS_INVENTORY_INCOMPLETE"
                    else -> "SUPERCLASS_UNRESOLVED"
                }, classFound = name != declared, superclassChain = chain)
            current = parent
        }
        return declaration.copy(status = "HIERARCHY_TOO_DEEP", classFound = true, superclassChain = chain)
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
    const val MAX_TOTAL_CLASS_BYTES = 16 * 1024 * 1024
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
        var classBytesTotal = 0
        val entries = files.sortedWith(compareBy({ it.first != BASE_NAME }, { it.first })).map { (name, file) ->
            val inventory = StaticArtifactReader.read(file, MAX_TOTAL_CLASS_BYTES - classBytesTotal)
            classBytesTotal += inventory.dexClassBytes.orEmpty().sumOf { record ->
                record.classDefBytes.size + record.classDataBytes.size + record.methodCodeBytes.sumOf { it.instructionsBytes.size }
            }
            StaticArtifactEntry(name, role(name), inventory)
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
