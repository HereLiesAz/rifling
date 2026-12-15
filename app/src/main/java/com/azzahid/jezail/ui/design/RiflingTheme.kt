package com.azzahid.jezail.ui.design

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import compose.conveyance.ConveyDensity
import compose.conveyance.ConveyMotionPolicy
import compose.conveyance.ConveyShapeSet
import compose.conveyance.ConveyStyle
import compose.conveyance.ConveySystem

/** The Convey style for the whole app: Pill corners (Convey's default), the inversion tone that gives offers and chips a fill, the shared palette. */
val RiflingStyle: ConveyStyle = ConveyStyle(
    tone = RiflingPalette.Tone,
    shape = ConveyShapeSet.Pill,
    density = ConveyDensity.Comfortable,
    palette = RiflingPalette.convey,
)

/**
 * Material theme, background and `ConveySystem`, in the order they must nest. Dark only.
 *
 * [strict] makes a Convey design-rule violation (a second Heroic, an element with no job) throw. Tests turn it on; the app must not,
 * because the throw happens inside composition. [onViolation] receives each report either way.
 * [motionPolicy] null follows the system animator scale; tests pass `Full` so a headless render animates.
 */
@Composable
fun RiflingTheme(
    strict: Boolean = false,
    onViolation: ((String) -> Unit)? = null,
    motionPolicy: ConveyMotionPolicy? = null,
    content: @Composable () -> Unit,
) {
    MaterialTheme(colorScheme = RiflingPalette.material, typography = RiflingType.material) {
        Surface(modifier = Modifier.fillMaxSize(), color = RiflingPalette.Surface, contentColor = RiflingPalette.OnSurface) {
            ConveySystem(strict = strict, onViolation = onViolation, motionPolicy = motionPolicy, style = RiflingStyle, content = content)
        }
    }
}
