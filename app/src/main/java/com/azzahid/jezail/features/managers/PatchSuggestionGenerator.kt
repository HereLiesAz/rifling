package com.azzahid.jezail.features.managers

import com.azzahid.jezail.core.data.models.DiscoveredLiteral
import com.azzahid.jezail.core.data.models.SuggestedPatchOp
import java.io.File
import java.util.zip.ZipFile

/**
 * Finds literal occurrences of a capture's discovered values inside an APK's DEX entries, for [com.azzahid.jezail.core.data.models.PatchSuggestionDocument]
 * to turn into a draft patch set. It only locates and verifies bytes already in the file; it never writes to the APK and never
 * invents a replacement. Scanning is bounded: entries over [MAX_ENTRY_BYTES] are skipped, and it stops at [MAX_SUGGESTIONS].
 */
internal object PatchSuggestionGenerator {
    const val MAX_ENTRY_BYTES = 64L * 1024 * 1024
    const val MAX_SUGGESTIONS = 60

    private val DEX_NAME = Regex("classes[0-9]*\\.dex")

    fun scan(apk: File, literals: List<DiscoveredLiteral>): List<SuggestedPatchOp> {
        if (literals.isEmpty()) return emptyList()
        val found = ArrayList<SuggestedPatchOp>()
        ZipFile(apk).use { zip ->
            val entries = zip.entries().asSequence().filter { !it.isDirectory && DEX_NAME.matches(File(it.name).name) }
            for (entry in entries) {
                if (found.size >= MAX_SUGGESTIONS) break
                if (entry.size < 0 || entry.size > MAX_ENTRY_BYTES) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                for (literal in literals) {
                    if (found.size >= MAX_SUGGESTIONS) break
                    val needle = literal.text.toByteArray(Charsets.UTF_8)
                    if (needle.isEmpty()) continue
                    val offset = indexOf(bytes, needle)
                    if (offset < 0) continue
                    found += SuggestedPatchOp(entry.name, offset.toLong(), toHex(bytes, offset, needle.size), literal.source, literal.text)
                }
            }
        }
        return found
    }

    /** The first occurrence only, so one representative location is proposed rather than every repeat of a common value. */
    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun toHex(bytes: ByteArray, offset: Int, length: Int): String {
        val sb = StringBuilder(length * 2)
        for (i in offset until offset + length) sb.append("%02x".format(bytes[i]))
        return sb.toString()
    }
}
