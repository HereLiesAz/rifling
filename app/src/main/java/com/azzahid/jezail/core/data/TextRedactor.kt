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
        for (detector in detectors + custom) {
            out = detector.replace(out) {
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
        const val POLICY_ID = "builtin-v1"

        private val builtIn = listOf(
            Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+"),
            Regex("eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]*"),
            Regex(
                "(?i)\\b(api[_-]?key|secret|token|passwd|password|authorization|cookie|session[_-]?id|auth)\"?" +
                    "\\s*(?:=|:(?!:))\\s*\"?[^\\s\",;&}]+"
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
