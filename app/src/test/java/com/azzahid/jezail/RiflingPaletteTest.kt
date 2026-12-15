package com.azzahid.jezail

import androidx.compose.ui.graphics.Color
import com.azzahid.jezail.ui.design.RiflingPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** The palette is the one source of colour for both Convey and Material; every text-on-surface pair the screens use must read. */
class RiflingPaletteTest {
    private fun channel(c: Float): Double = if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    private fun luminance(c: Color) = 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    /** WCAG 2.x contrast ratio of two opaque colours. */
    private fun contrast(a: Color, b: Color): Double {
        val l1 = luminance(a)
        val l2 = luminance(b)
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    private fun assertReadable(name: String, text: Color, background: Color, minimum: Double = 4.5) {
        val ratio = contrast(text, background)
        assertTrue("$name is $ratio:1, needs $minimum:1", ratio >= minimum)
    }

    @Test fun `body and secondary text read on every surface step`() {
        listOf(
            "surface" to RiflingPalette.Surface, "card" to RiflingPalette.CardFill, "container" to RiflingPalette.Container,
            "container high" to RiflingPalette.ContainerHigh, "container highest" to RiflingPalette.ContainerHighest,
        ).forEach { (name, bg) ->
            assertReadable("on-surface on $name", RiflingPalette.OnSurface, bg)
            assertReadable("on-surface-variant on $name", RiflingPalette.OnSurfaceVariant, bg)
        }
    }

    @Test fun `the inversion tone that fills offers and selected rows reads both ways`() {
        assertReadable("tone content on tone fill", RiflingPalette.Tone.onAccent, RiflingPalette.Tone.accent)
    }

    @Test fun `danger and the semantic colours read where they are used`() {
        assertReadable("danger text on surface", RiflingPalette.Danger, RiflingPalette.Surface)
        assertReadable("danger text on card", RiflingPalette.Danger, RiflingPalette.CardFill)
        assertReadable("on-danger-container on danger container", RiflingPalette.OnDangerContainer, RiflingPalette.DangerContainer)
        assertReadable("success text on card", RiflingPalette.Success, RiflingPalette.CardFill)
        assertReadable("on-warning-container on warning container", RiflingPalette.OnWarningContainer, RiflingPalette.WarningContainer)
    }

    @Test fun `convey and material are built from the same colours`() {
        assertEquals(RiflingPalette.convey.surface, RiflingPalette.material.surface)
        assertEquals(RiflingPalette.convey.onSurface, RiflingPalette.material.onSurface)
        assertEquals(RiflingPalette.convey.surfaceContainer, RiflingPalette.material.surfaceContainer)
        assertEquals(RiflingPalette.convey.error, RiflingPalette.material.error)
    }

    @Test fun `a card fill differs from the container colour Convey would treat as its default`() {
        // Convey paints a card with the tone accent whenever its colour equals the palette's surfaceContainer (see RiflingCard).
        assertTrue(RiflingPalette.CardFill != RiflingPalette.convey.surfaceContainer)
    }
}
