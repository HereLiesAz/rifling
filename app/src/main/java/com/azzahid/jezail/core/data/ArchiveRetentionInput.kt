package com.azzahid.jezail.core.data

/** Operator input for how many archived sessions to keep. Whole numbers only, bounded so a typo cannot mean "everything". */
object ArchiveRetentionInput {
    const val MAX = 200

    /** The count for [text], or null when it is not a whole number from 0 to [MAX]. 0 keeps no archived session. */
    fun parse(text: String): Int? =
        text.trim().takeIf { it.length in 1..3 && it.all { c -> c in '0'..'9' } }?.toInt()?.takeIf { it in 0..MAX }
}
