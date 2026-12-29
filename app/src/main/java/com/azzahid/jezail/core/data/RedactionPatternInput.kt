package com.azzahid.jezail.core.data

import java.util.regex.PatternSyntaxException

/** Validates the operator's bounded newline-separated redaction patterns before saving them. */
object RedactionPatternInput {
    const val MAX_TOTAL_CHARS = 4000
    const val MAX_PATTERNS = TextRedactor.MAX_CUSTOM_PATTERNS
    const val MAX_PATTERN_LENGTH = TextRedactor.MAX_PATTERN_LENGTH

    /** Null means the input is invalid; an empty list deliberately disables custom patterns. */
    fun parse(text: String): List<String>? {
        if (text.length > MAX_TOTAL_CHARS) return null
        val patterns = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (patterns.size > MAX_PATTERNS || patterns.any { it.length > MAX_PATTERN_LENGTH }) return null
        return try {
            patterns.forEach(::Regex)
            patterns
        } catch (_: PatternSyntaxException) {
            null
        }
    }
}
