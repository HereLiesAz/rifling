package com.azzahid.jezail.core.data

/** Operator input for the session-comparison relative tolerance, as a whole percentage (0 to 100). */
object ComparisonToleranceInput {
    const val MAX_PERCENT = 100
    const val DEFAULT_PERCENT = 10

    /** The percentage for [text], or null when it is not a whole number from 0 to [MAX_PERCENT]. */
    fun parse(text: String): Int? =
        text.trim().takeIf { it.length in 1..3 && it.all { c -> c in '0'..'9' } }?.toInt()?.takeIf { it in 0..MAX_PERCENT }

    /** The fraction [DiagnosticSessionComparison.Tolerance.relative] takes, from a stored percentage. */
    fun fraction(percent: Int): Double = percent.coerceIn(0, MAX_PERCENT) / 100.0
}
