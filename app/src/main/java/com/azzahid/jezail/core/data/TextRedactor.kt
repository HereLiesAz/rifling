package com.azzahid.jezail.core.data

import java.util.regex.PatternSyntaxException

/**
 * Replaces sensitive-looking text before it is persisted or exported.
 *
 * Built-in detectors cover bearer values, JWTs, `key=value` pairs for sensitive keys and e-mail addresses.
 * [Mode.FREE_TEXT] additionally replaces long opaque runs (hex/base64 of 40+ characters); [Mode.SYMBOL]
 * does not, because long mangled symbol names must stay readable and matchable. Operator-supplied
 * patterns apply in both modes. Redaction is best-effort: unusual formats are not detected.
 */
class TextRedactor(customPatterns: List<Regex> = emptyList()) {

    enum class Mode { FREE_TEXT, SYMBOL }

    /** Number of replacements made since construction (or the last [resetCount]). */
    var replacements: Int = 0
        private set

    private val custom = customPatterns.take(MAX_CUSTOM_PATTERNS)

    val customPatternCount: Int get() = custom.size

    fun resetCount() {
        replacements = 0
    }

    fun redact(text: String, mode: Mode = Mode.FREE_TEXT): String {
        var out = text
        val detectors = if (mode == Mode.FREE_TEXT) builtIn + blob else builtIn
        for (detector in detectors) {
            out = detector.replace(out) {
                replacements++
                REDACTED
            }
        }
        for (detector in custom) {
            // An operator pattern can be catastrophic: past the deadline the whole text is withheld rather than left unredacted.
            out = try {
                detector.replace(DeadlineText(out, CUSTOM_DEADLINE_MILLIS)) {
                    replacements++
                    REDACTED
                }
            } catch (_: PatternTimeout) {
                replacements++
                REDACTED
            }
        }
        return out
    }

    companion object {
        const val REDACTED = "[REDACTED]"
        const val MAX_CUSTOM_PATTERNS = 20
        const val MAX_PATTERN_LENGTH = 200
        const val POLICY_ID = "builtin-v2"
        private const val CUSTOM_DEADLINE_MILLIS = 250L

        private val builtIn = listOf(
            // A whole Cookie / Set-Cookie header, to the end of the line: every pair in it is a credential.
            Regex("(?i)\\b(?:set-)?cookie\"?\\s*:\\s*[^\\r\\n]+"),
            // `Authorization: Basic <credentials>` and its siblings: the scheme word and the credential both go.
            Regex("(?i)\\bauthorization\"?\\s*[:=]\\s*\"?(?:basic|digest|negotiate|bearer|token|aws4-hmac-sha256)\\s+[^\\s\",;&}]+"),
            // Credentials in a URL: scheme://user:password@host.
            Regex("(?<=://)[^/\\s:@]+:[^/\\s@]+@"),
            Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+"),
            Regex("eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]*"),
            Regex(
                // No leading \\b: `access_token`, `client_secret` and `user_password` contain their word after an underscore.
                "(?i)[A-Za-z0-9_.-]*(?:api[_-]?key|secret|token|passw(?:or)?d|pwd|authorization|cookie|session[_-]?id|credential|private[_-]?key|(?<![a-z])auth(?![a-z]))" +
                    "[A-Za-z0-9_.-]*\"?\\s*(?:=|:(?!:))\\s*\"?[^\\s\",;&}]+"
            ),
            Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
        )
        private val blob = Regex("[A-Za-z0-9+/_-]{40,}={0,2}")

        /** Compile operator patterns; invalid, empty or over-long ones are skipped rather than failing a recording. */
        fun fromPatterns(patterns: List<String>): TextRedactor = TextRedactor(
            patterns.mapNotNull { raw ->
                val p = raw.trim()
                if (p.isEmpty() || p.length > MAX_PATTERN_LENGTH) null
                else try {
                    Regex(p)
                } catch (_: PatternSyntaxException) {
                    null
                }
            }
        )
    }
}

private class PatternTimeout : RuntimeException()

/** A view of [text] that stops a regex match that runs past [millis], by throwing from `charAt`. */
private class DeadlineText(private val text: CharSequence, millis: Long) : CharSequence {
    private val deadline = System.nanoTime() + millis * 1_000_000
    private var reads = 0
    override val length: Int get() = text.length
    override fun get(index: Int): Char {
        if (++reads and 0x3FF == 0 && System.nanoTime() > deadline) throw PatternTimeout()
        return text[index]
    }
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = DeadlineText(text.subSequence(startIndex, endIndex), 250)
    override fun toString(): String = text.toString()
}
