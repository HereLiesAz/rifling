package com.azzahid.jezail.ui.design

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import compose.conveyance.ConveyPalette
import compose.conveyance.ConveyTone

/**
 * The one source of every colour in the app. Monochrome and dark: near-black surfaces in steps, off-white content, and a single
 * restrained red reserved for recording and danger. [convey] feeds Convey and [material] feeds `MaterialTheme`, because many Convey
 * elements read `MaterialTheme.colorScheme` instead of the Convey palette (see tasks/ui-redesign.md, section 2). They must agree.
 *
 * Pure Compose (no `android.*`), so the screens that use it can be rendered on the desktop preview harness.
 */
object RiflingPalette {
    val Surface = Color(0xFF0B0B0C)
    val SurfaceDim = Color(0xFF070708)
    val SurfaceBright = Color(0xFF2B2B30)
    val ContainerLowest = Color(0xFF050506)
    val ContainerLow = Color(0xFF101012)
    val Container = Color(0xFF161619)
    val ContainerHigh = Color(0xFF1E1E22)
    val ContainerHighest = Color(0xFF27272C)

    /** Card fill: deliberately not equal to [Container], see `RiflingCard`. */
    val CardFill = Color(0xFF17171A)

    val OnSurface = Color(0xFFECECEE)
    val OnSurfaceVariant = Color(0xFFA9A9B0)
    val Outline = Color(0xFF6A6A72)
    val OutlineVariant = Color(0xFF34343A)

    /** Recording and danger. The only hue in the app. */
    val Danger = Color(0xFFE5484D)
    val OnDanger = Color(0xFF1A0003)
    val DangerContainer = Color(0xFF3A1417)
    val OnDangerContainer = Color(0xFFFFD9DA)

    val Warning = Color(0xFFD9B26A)
    val OnWarning = Color(0xFF1F1500)
    val WarningContainer = Color(0xFF332A14)
    val OnWarningContainer = Color(0xFFFFE9B8)

    val Success = Color(0xFF9CC79C)
    val OnSuccess = Color(0xFF0A1F0A)
    val SuccessContainer = Color(0xFF16261A)
    val OnSuccessContainer = Color(0xFFD3EDD3)

    /** Offers, chips and selected states are filled with this inversion (off-white with near-black content). */
    val Tone = ConveyTone.Accent(accent = OnSurface, onAccent = Surface)

    val convey: ConveyPalette = ConveyPalette.Default.copy(
        primary = OnSurface, onPrimary = Surface,
        primaryContainer = ContainerHighest, onPrimaryContainer = OnSurface,
        primaryFixed = OnSurface, primaryFixedDim = OnSurfaceVariant,
        secondary = OnSurfaceVariant, onSecondary = Surface,
        secondaryContainer = ContainerHigh, onSecondaryContainer = OnSurface,
        tertiary = OnSurfaceVariant, onTertiary = Surface,
        tertiaryContainer = ContainerHigh, onTertiaryContainer = OnSurface,
        error = Danger, onError = OnDanger, errorContainer = DangerContainer, onErrorContainer = OnDangerContainer,
        warning = Warning, onWarning = OnWarning, warningContainer = WarningContainer, onWarningContainer = OnWarningContainer,
        success = Success, onSuccess = OnSuccess, successContainer = SuccessContainer, onSuccessContainer = OnSuccessContainer,
        surface = Surface, surfaceDim = SurfaceDim, surfaceBright = SurfaceBright,
        onSurface = OnSurface, surfaceVariant = ContainerHighest, onSurfaceVariant = OnSurfaceVariant,
        surfaceContainerLowest = ContainerLowest, surfaceContainerLow = ContainerLow, surfaceContainer = Container,
        surfaceContainerHigh = ContainerHigh, surfaceContainerHighest = ContainerHighest,
        outline = Outline, outlineVariant = OutlineVariant,
        // The sheet draws on inverseSurface; keep it dark like everything else.
        inverseSurface = ContainerHigh, inverseOnSurface = OnSurface, inversePrimary = OnSurface,
        scrim = Color(0xFF000000), shadow = Color(0xFF000000),
    )

    val material: ColorScheme = darkColorScheme(
        primary = OnSurface, onPrimary = Surface,
        primaryContainer = ContainerHighest, onPrimaryContainer = OnSurface,
        secondary = OnSurfaceVariant, onSecondary = Surface,
        secondaryContainer = ContainerHigh, onSecondaryContainer = OnSurface,
        tertiary = OnSurfaceVariant, onTertiary = Surface,
        tertiaryContainer = ContainerHigh, onTertiaryContainer = OnSurface,
        error = Danger, onError = OnDanger, errorContainer = DangerContainer, onErrorContainer = OnDangerContainer,
        background = Surface, onBackground = OnSurface,
        surface = Surface, onSurface = OnSurface,
        surfaceVariant = ContainerHighest, onSurfaceVariant = OnSurfaceVariant,
        surfaceDim = SurfaceDim, surfaceBright = SurfaceBright,
        surfaceContainerLowest = ContainerLowest, surfaceContainerLow = ContainerLow, surfaceContainer = Container,
        surfaceContainerHigh = ContainerHigh, surfaceContainerHighest = ContainerHighest,
        outline = Outline, outlineVariant = OutlineVariant,
        inverseSurface = OnSurface, inverseOnSurface = Surface, inversePrimary = Surface,
        scrim = Color(0xFF000000),
    )
}
