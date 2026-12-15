package com.azzahid.jezail.core.data

/** Operator input for how many archived sessions to keep. Whole numbers only, bounded so a typo cannot mean "everything". */
object ArchiveRetentionInput {
    const val MAX = 200
    const val MAX_DAYS = 3650
    private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1000

    /** The age limit in whole days for [text] (0 = no limit), or null when it is not a whole number from 0 to [MAX_DAYS]. */
    fun parseDays(text: String): Int? =
        text.trim().takeIf { it.length in 1..4 && it.all { c -> c in '0'..'9' } }?.toInt()?.takeIf { it in 0..MAX_DAYS }

    /** The store's age bound in milliseconds for a day count, or null for "no limit". */
    fun ageMillis(days: Int): Long? = if (days <= 0) null else days * MILLIS_PER_DAY

    /** The count for [text], or null when it is not a whole number from 0 to [MAX]. 0 keeps no archived session. */
    fun parse(text: String): Int? =
        text.trim().takeIf { it.length in 1..3 && it.all { c -> c in '0'..'9' } }?.toInt()?.takeIf { it in 0..MAX }
}
