package com.azzahid.jezail.ui.design

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * The type scale. System fonts only: sans for reading, monospace for anything the user may copy or compare (addresses, PIN, ports,
 * hashes, package names). Sizes are `sp`, so they follow the user's font scale.
 */
object RiflingType {
    private val sans = FontFamily.Default
    val MonoFamily: FontFamily = FontFamily.Monospace

    val Display = TextStyle(fontFamily = sans, fontWeight = FontWeight.Light, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.2).sp)
    val Title = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp)
    val Section = TextStyle(fontFamily = sans, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 1.2.sp)
    val Body = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp)
    val Label = TextStyle(fontFamily = sans, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.2.sp)
    val Caption = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = 0.2.sp)
    val Mono = TextStyle(fontFamily = MonoFamily, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val MonoMedium = TextStyle(fontFamily = MonoFamily, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 24.sp)
    val MonoLarge = TextStyle(fontFamily = MonoFamily, fontWeight = FontWeight.Medium, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = 0.5.sp)

    /** Material's text styles, mapped from the scale, because Convey's Tabs, Notice and NavigationBar read `MaterialTheme.typography`. */
    val material: Typography = Typography(
        displayLarge = Display, displayMedium = Display, displaySmall = Display,
        headlineLarge = Title, headlineMedium = Title, headlineSmall = Title,
        titleLarge = Title, titleMedium = Label, titleSmall = Label,
        bodyLarge = Body, bodyMedium = Body, bodySmall = Caption,
        labelLarge = Label, labelMedium = Caption, labelSmall = Caption,
    )
}
