package com.azzahid.jezail.ui.components

/** "Downloading 42%": [base] with a whole percent when the fraction is known, [base] alone when it is not. */
fun percentLabel(base: String, fraction: Float?): String =
    if (fraction == null) base else "$base ${(fraction.coerceIn(0f, 1f) * 100).toInt()}%"
