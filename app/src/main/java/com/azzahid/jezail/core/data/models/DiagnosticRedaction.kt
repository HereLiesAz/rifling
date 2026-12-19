package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.core.data.TextRedactor

/** What redaction did to a session; exported so a reader knows the document was redacted and how much. */
data class RedactionReport(val policy: String, val customPatterns: Int, val replacements: Int)

/**
 * Applies a [TextRedactor] to the free-form text a session persists: process names, folded-profile labels and
 * logcat tags and messages (messages get the stricter free-text detectors).
 *
 * Out of scope on purpose: trace symbol names and static symbols are not rewritten, because offline native
 * matching and mapping lookups depend on exact names; they come from typed, bounded readers and are
 * documented as not secret-scanned. The input session is never modified.
 */
object DiagnosticRedaction {
    private const val CALL_SUMMARY_LIMIT = 1500


    data class Result(val session: DiagnosticSession, val report: RedactionReport)

    fun apply(session: DiagnosticSession, redactor: TextRedactor): Result {
        redactor.resetCount()
        val names = HashMap<String, String>()
        // Process names repeat across samples: redact each distinct name once (so it is counted once).
        fun name(value: String) = names.getOrPut(value) { redactor.redact(value, TextRedactor.Mode.SYMBOL) }

        val samples = session.samples.map { sample ->
            val snapshot = sample.processSnapshot ?: return@map sample
            sample.copy(
                processSnapshot = snapshot.copy(processes = snapshot.processes.map { it.copy(name = name(it.name)) })
            )
        }
        val profile = session.foldedProfile?.let { redactProfile(it, redactor) }
        val logcat = session.logcat?.map {
            it.copy(
                tag = redactor.redact(it.tag, TextRedactor.Mode.SYMBOL).take(LogcatParser.MAX_TAG),
                message = redactor.redact(it.message, TextRedactor.Mode.FREE_TEXT).take(LogcatParser.MAX_MESSAGE)
            )
        }
        // Redaction can lengthen text ("a@b.co" becomes "[REDACTED]"), and a saved session has hard length limits: clip again after it.
        val calls = session.calls?.map { call ->
            call.copy(
                summary = redactor.redact(call.summary, TextRedactor.Mode.FREE_TEXT).take(CALL_SUMMARY_LIMIT),
                detail = call.detail.mapValues { redactor.redact(it.value, TextRedactor.Mode.FREE_TEXT).take(CaptureLineParser.MAX_FIELD) },
            )
        }
        val callNotes = session.callNotes?.map { redactor.redact(it, TextRedactor.Mode.FREE_TEXT).take(CALL_SUMMARY_LIMIT) }
        val bookmarks = session.bookmarks?.map { it.copy(label = redactor.redact(it.label, TextRedactor.Mode.FREE_TEXT).take(DiagnosticBookmark.MAX_LABEL)) }
        val comparison = session.previousComparison?.let { c ->
            c.copy(hotspotShareDeltas = c.hotspotShareDeltas.map { it.copy(label = redactor.redact(it.label, TextRedactor.Mode.SYMBOL)) })
        }
        val redacted = session.copy(
            samples = samples, foldedProfile = profile, logcat = logcat, calls = calls, callNotes = callNotes, bookmarks = bookmarks, previousComparison = comparison
        )
        return Result(
            redacted,
            RedactionReport(TextRedactor.POLICY_ID, redactor.customPatternCount, redactor.replacements)
        )
    }

    /** Redact labels, then merge stacks that became identical so the profile still validates. */
    private fun redactProfile(profile: DiagnosticFoldedProfile, redactor: TextRedactor): DiagnosticFoldedProfile {
        val merged = LinkedHashMap<List<String>, Long>()
        for (stack in profile.stacks) {
            val frames = stack.frames.map { redactor.redact(it, TextRedactor.Mode.SYMBOL) }
            merged[frames] = (merged[frames] ?: 0L) + stack.weight
        }
        return profile.copy(stacks = merged.map { (frames, weight) -> DiagnosticFoldedStack(frames, weight) })
    }
}
