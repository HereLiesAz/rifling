package com.azzahid.jezail.core.data.models

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest

/** Supplied name candidates, not verified build identities. */
data class StaticNameCandidate(val obfuscated: String, val original: String)
data class StaticNameMapping(val sha256: String, val candidates: List<StaticNameCandidate>, val truncated: Boolean) {
    /** Exact name matches only. Multiple originals remain ambiguous. */
    fun originals(name: String): List<String> =
        candidates.filter { it.obfuscated == name }.map { it.original }.distinct()
}

enum class MappingAssociationStatus { NO_DEX_CLASSES, OVERLAPS_DEX_CLASSES, NO_OVERLAP }

/**
 * Whether a supplied mapping plausibly belongs to the supplied APK: how many of the APK's DEX class names appear as an
 * obfuscated name in the mapping. Overlap is a plausibility check, not proof of identity (a mapping that keeps common
 * names overlaps with unrelated builds); no overlap with a complete class list is strong evidence of a mismatch.
 */
data class MappingAssociation(
    val status: MappingAssociationStatus,
    val dexClassCount: Int,
    val dexClassesInMapping: Int,
    val classListTruncated: Boolean,
    val note: String
) {
    companion object {
        /** Null unless both a mapping and a static artifact are present. */
        fun check(mapping: StaticNameMapping?, artifact: StaticArtifactInventory?): MappingAssociation? {
            if (mapping == null || artifact == null) return null
            val classes = artifact.dexClasses
            if (classes.isNullOrEmpty()) return MappingAssociation(
                MappingAssociationStatus.NO_DEX_CLASSES, 0, 0, false,
                "The artifact has no DEX class list to compare with the mapping."
            )
            val names = mapping.candidates.mapTo(HashSet()) { it.obfuscated }
            val inMapping = classes.map { it.name }.distinct().count { it in names }
            val cut = artifact.truncated || classes.size >= StaticArtifactReader.MAX_DEX_CLASSES
            val status = if (inMapping > 0) MappingAssociationStatus.OVERLAPS_DEX_CLASSES else MappingAssociationStatus.NO_OVERLAP
            val note = when {
                inMapping > 0 -> "$inMapping of ${classes.size} DEX classes appear in the mapping. Plausible, not proof of the same build."
                cut -> "No listed DEX class appears in the mapping, but the class list was cut off, so this is weak evidence."
                else -> "No DEX class appears in the mapping. The mapping probably belongs to a different build."
            }
            return MappingAssociation(status, classes.size, inMapping, cut, note)
        }
    }
}

/** Name-level subset of R8/ProGuard mapping; not a full line-aware retrace implementation. */
internal object StaticNameMappingReader {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_CANDIDATES = 8192
    private val name = Regex("[A-Za-z0-9_.$<>]+")
    private val classLine = Regex("([^\\s]+) -> ([^\\s]+):")
    private val methodLine = Regex("(?:[0-9]+:[0-9]+:)?[^\\s]+ ([^\\s(]+)\\([^)]*\\)(?::[0-9]+(?::[0-9]+)?)? -> ([^\\s]+)")

    /** Preserve bounded static identifiers; ignore comments, fields and unsupported lines. */
    fun read(input: InputStream): StaticNameMapping {
        val buffer = ByteArray(8192)
        val bytes = ByteArrayOutputStream()
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= MAX_BYTES)
            bytes.write(buffer, 0, count)
        }
        val data = bytes.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val matches = linkedSetOf<StaticNameCandidate>()
        var truncated = false
        var originalClass: String? = null
        var obfuscatedClass: String? = null
        fun add(obfuscated: String, original: String) {
            if (obfuscated.length > 160 || original.length > 160 ||
                !name.matches(obfuscated) || !name.matches(original)) return
            val candidate = StaticNameCandidate(obfuscated, original)
            if (candidate !in matches && matches.size >= MAX_CANDIDATES) truncated = true
            else matches.add(candidate)
        }
        data.toString(Charsets.UTF_8).lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            if (!raw.first().isWhitespace()) {
                val match = classLine.matchEntire(line)
                originalClass = match?.groupValues?.get(1)
                obfuscatedClass = match?.groupValues?.get(2)
                if (originalClass != null && obfuscatedClass != null) add(obfuscatedClass!!, originalClass!!)
            } else {
                val owner = originalClass ?: return@forEach
                val obfuscatedOwner = obfuscatedClass ?: return@forEach
                val method = methodLine.matchEntire(line) ?: return@forEach
                val original = method.groupValues[1]
                add(obfuscatedOwner + "." + method.groupValues[2], if ('.' in original) original else "$owner.$original")
            }
        }
        require(matches.isNotEmpty())
        return StaticNameMapping(digest, matches.toList(), truncated)
    }
}
