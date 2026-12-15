package com.azzahid.jezail.core.data.models

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Aggregated root-to-leaf labels from an operator-supplied, single-event folded profile. */
data class DiagnosticFoldedStack(val frames: List<String>, val weight: Long)

/** Inclusive counts each label once per stack; self counts only the leaf. Neither is a call count. */
data class DiagnosticProfileHotspot(val label: String, val inclusiveWeight: Long, val selfWeight: Long)

/**
 * How an operator-claimed build digest relates to the supplied baseline artifact. Both sides are supplied by the
 * operator, so a match means the two claims agree, never that the profile was captured from that build.
 */
enum class ProfileBuildClaimStatus { NOT_CLAIMED, NO_BASELINE, AGREES_WITH_BASELINE, DIFFERS_FROM_BASELINE }

data class ProfileBuildCheck(
    val status: ProfileBuildClaimStatus,
    val claimedSha256: String?,
    val baselineSha256: String?,
    val note: String
)

object ProfileBuildClaim {
    private val hex64 = Regex("[a-f0-9]{64}")

    /** Trimmed, lower-cased 64-hex digest, or null when [text] is not one. */
    fun normalize(text: String): String? = text.trim().lowercase().takeIf { hex64.matches(it) }

    /** Null when there is no profile to check. */
    fun check(session: DiagnosticSession): ProfileBuildCheck? {
        val profile = session.foldedProfile ?: return null
        val claimed = profile.claimedBuildSha256
        val baseline = session.staticArtifact?.sha256
        val (status, note) = when {
            claimed == null -> ProfileBuildClaimStatus.NOT_CLAIMED to "No build identity was claimed for the profile."
            baseline == null -> ProfileBuildClaimStatus.NO_BASELINE to "A build identity was claimed but no baseline artifact was supplied to compare it with."
            claimed == baseline -> ProfileBuildClaimStatus.AGREES_WITH_BASELINE to
                "The operator's claim equals the baseline digest. Both are operator-supplied; this does not prove the profile came from that build."
            else -> ProfileBuildClaimStatus.DIFFERS_FROM_BASELINE to
                "The claimed build differs from the baseline artifact. Symbol names and hotspots may not correspond."
        }
        return ProfileBuildCheck(status, claimed, baseline, note)
    }
}

/** Source format determines the meaning of weights; neither proves target identity. */
enum class DiagnosticProfileSource { SIMPLEPERF_FOLDED, PERFETTO_SAMPLE_COUNTS }

/** Folded weights have no timestamps or independently established package/build identity. */
data class DiagnosticFoldedProfile(
    val sha256: String,
    val stacks: List<DiagnosticFoldedStack>,
    val totalWeight: Long,
    val source: DiagnosticProfileSource? = null,
    /** SHA-256 of the build the operator says the profile was captured from. A claim; nothing here verifies it. */
    val claimedBuildSha256: String? = null
) {
    /** Recheck the bounded private checkpoint, including weight overflow and duplicate stacks. */
    fun validate() {
        require(sha256.matches(Regex("[a-f0-9]{64}")))
        require(claimedBuildSha256 == null || claimedBuildSha256.matches(Regex("[a-f0-9]{64}")))
        require(stacks.size in 1..DiagnosticFoldedProfileReader.MAX_ROWS)
        require(stacks.map { it.frames }.distinct().size == stacks.size)
        var frames = 0
        var total = 0L
        for (stack in stacks) {
            require(stack.frames.size in 1..DiagnosticFoldedProfileReader.MAX_DEPTH)
            frames += stack.frames.size
            require(frames <= DiagnosticFoldedProfileReader.MAX_FRAMES)
            require(stack.frames.all(DiagnosticFoldedProfileReader::validLabel))
            require(stack.weight > 0 && stack.weight <= Long.MAX_VALUE - total)
            total += stack.weight
        }
        require(totalWeight == total)
    }

    /** Derive weighted hotspots without treating recursion as additional samples. */
    fun hotspots(): List<DiagnosticProfileHotspot> {
        validate()
        val inclusive = mutableMapOf<String, Long>()
        val self = mutableMapOf<String, Long>()
        for (stack in stacks) {
            for (label in stack.frames.distinct()) inclusive[label] = (inclusive[label] ?: 0L) + stack.weight
            val leaf = stack.frames.last()
            self[leaf] = (self[leaf] ?: 0L) + stack.weight
        }
        return inclusive.map { (label, weight) ->
            DiagnosticProfileHotspot(label, weight, self[label] ?: 0L)
        }.sortedWith(compareByDescending<DiagnosticProfileHotspot> { it.inclusiveWeight }
            .thenByDescending { it.selfWeight }.thenBy { it.label })
    }
}

/** Read Simpleperf folded text or Rifling's Perfetto SQL CSV; no process access or execution. */
internal object DiagnosticFoldedProfileReader {
    const val MAX_BYTES = 512 * 1024
    const val MAX_ROWS = 2048
    const val MAX_DEPTH = 64
    const val MAX_FRAMES = 16384
    private const val MAX_LABEL = 160
    private val PERFETTO_ROW = Regex("\"([0-9A-Fa-f;]+)\",([0-9]+)")

    /** Accept printable symbol labels, not paths, controls or additional folded delimiters. */
    internal fun validLabel(label: String): Boolean =
        label.length in 1..MAX_LABEL && label == label.trim() &&
            label.all { it in ' '..'~' && it != '/' && it != '\\' && it != ';' }

    /**
     * Simpleperf emits the thread label as the first frame; omit it and aggregate across threads.
     * Perfetto CSV has a distinct header and hexadecimal frame labels, with sample counts.
     * Require a single-event, pre-sanitized export. Never guess timestamps or identity.
     * Reject rather than silently drop malformed/oversized rows.
     */
    fun read(input: InputStream): DiagnosticFoldedProfile {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(n > 0 && n <= MAX_BYTES - out.size()) { "Folded profile exceeds size limit" }
            out.write(buffer, 0, n)
        }
        val bytes = out.toByteArray()
        val source = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
        val lines = source.lineSequence().filter { it.isNotBlank() }.iterator()
        require(lines.hasNext()) { "Empty profile" }
        val first = lines.next()
        val perfetto = first == "\"rifling_stack_hex\",\"sample_count\"" ||
            first == "rifling_stack_hex,sample_count"
        val rowsToRead = if (perfetto) lines.asSequence() else sequenceOf(first) + lines.asSequence()
        val merged = linkedMapOf<List<String>, Long>()
        var rows = 0
        var frames = 0
        var total = 0L
        for (line in rowsToRead) {
            require(++rows <= MAX_ROWS)
            val (stack, digits) = if (perfetto) {
                val match = requireNotNull(PERFETTO_ROW.matchEntire(line)) { "Invalid Perfetto CSV row" }
                val encoded = match.groupValues[1].split(';')
                require(encoded.size in 1..MAX_DEPTH)
                encoded.map(::decodeLabel) to match.groupValues[2]
            } else {
                val split = line.lastIndexOf(' ')
                require(split > 0)
                val labels = line.substring(0, split).split(';')
                require(labels.size in 2..MAX_DEPTH + 1 && labels.first().isNotBlank())
                labels.drop(1) to line.substring(split + 1)
            }
            require(digits.isNotEmpty() && digits.all { it in '0'..'9' })
            val weight = requireNotNull(digits.toLongOrNull())
            require(weight > 0 && weight <= Long.MAX_VALUE - total)
            require(stack.all(::validLabel))
            frames += stack.size
            require(frames <= MAX_FRAMES)
            total += weight
            merged[stack] = (merged[stack] ?: 0L) + weight
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return DiagnosticFoldedProfile(sha, merged.map { (stack, weight) ->
            DiagnosticFoldedStack(stack, weight)
        }, total, if (perfetto) DiagnosticProfileSource.PERFETTO_SAMPLE_COUNTS
            else DiagnosticProfileSource.SIMPLEPERF_FOLDED).also { it.validate() }
    }

    /** Decode only bounded ASCII labels. Hex avoids CSV quoting ambiguity in symbol names. */
    private fun decodeLabel(encoded: String): String {
        require(encoded.length in 2..MAX_LABEL * 2 && encoded.length % 2 == 0)
        return buildString(encoded.length / 2) {
            for (index in encoded.indices step 2) {
                val code = encoded.substring(index, index + 2).toInt(16)
                require(code in 32..126)
                append(code.toChar())
            }
        }
    }
}
