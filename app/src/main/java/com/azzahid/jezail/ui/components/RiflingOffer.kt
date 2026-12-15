package com.azzahid.jezail.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import compose.conveyance.ConveyWeight
import compose.conveyance.LocalConveyStyle
import compose.conveyance.foundation.ConveyGate
import compose.conveyance.foundation.ConveyOffer
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveyState
import compose.conveyance.foundation.ConveyYield
import compose.conveyance.foundation.conveyYield

/** The words an offer shows in each phase. Only [invite] is required; a phase left null shows [invite]. */
data class OfferLabels(
    val invite: String,
    val progress: String? = null,
    val success: String? = null,
    val failure: String? = null,
    val interrupted: String? = null,
) {
    fun forPhase(phase: ConveyOfferPhase): String = when (phase) {
        ConveyOfferPhase.Invite -> invite
        ConveyOfferPhase.Progress -> progress ?: invite
        ConveyOfferPhase.Success -> success ?: invite
        ConveyOfferPhase.Failure -> failure ?: invite
        ConveyOfferPhase.Interrupted -> interrupted ?: invite
    }
}

/** The height an offer is drawn at. Convey leaves a default-density offer at its text height, well under a touch target. */
private val OfferHeight = 52.dp

/**
 * The app's button. A `ConveyOffer` with the things Convey leaves to the caller done once: a 52 dp height, content padding, the app's
 * type, the progress fill while [phase] is Progress, and the blocked look while a [gate] is unmet. Use [weight] `Heroic` for the single
 * main action of a screen, `Primary` for a main action inside a section, `Secondary` and below otherwise.
 *
 * [purpose] is what the act does, in words a screen reader can say; it is also what Convey audits.
 */
@Composable
fun RiflingOffer(
    purpose: String,
    labels: OfferLabels,
    onInvoke: () -> Unit,
    modifier: Modifier = Modifier,
    weight: ConveyWeight = ConveyWeight.Secondary,
    phase: ConveyOfferPhase = ConveyOfferPhase.Invite,
    gate: ConveyGate? = null,
    blocked: Boolean = false,
    fullWidth: Boolean = false,
    onInterrupt: (() -> Unit)? = null,
    contentDescription: String? = null,
    /**
     * How far the work has got, 0 to 1, while [phase] is Progress. Null means unknown and the offer works rhythmically in place; a value
     * fills the offer proportionally, so a download or a multi-step job is tracked by the same element that started it. Put the words
     * for it in [OfferLabels.progress] (see [percentLabel]).
     */
    progress: Float? = null,
) {
    // Convey keeps an offer at its legacy 12 dp corners under the default Pill family unless the shape is given; give the family's own.
    val shape = LocalConveyStyle.current.shape.control
    val determinate = phase == ConveyOfferPhase.Progress && progress != null
    val state = when {
        determinate -> ConveyState.Rest
        phase == ConveyOfferPhase.Progress -> ConveyState.Yielding
        blocked -> ConveyState.Blocked
        else -> ConveyState.Rest
    }
    // Hierarchy by fill: the main action of a screen or section is the inversion tone; everything below it is a quiet tonal surface.
    val main = weight == ConveyWeight.Heroic || weight == ConveyWeight.Primary
    // A blocked offer leans toward its gate; a full-width one needs room on the right or the lean clips against the card.
    val room = if (fullWidth && blocked) Modifier.padding(end = 12.dp) else Modifier
    ConveyOffer(
        purpose = purpose,
        targetColor = if (main) Color.Unspecified else RiflingPalette.ContainerHighest,
        targetContentColor = if (main) Color.Unspecified else RiflingPalette.OnSurface,
        phase = phase,
        onInvoke = onInvoke,
        weight = weight,
        gate = gate,
        onInterrupt = onInterrupt,
        targetShape = shape,
        targetHeight = OfferHeight,
        modifier = (if (fullWidth) modifier.fillMaxWidth() else modifier).then(room).let {
            if (determinate) it.conveyYield(ConveyYield.Determinate(progress ?: 0f), shape = shape) else it
        },
        contentDescription = contentDescription,
        state = state,
    ) { p ->
        Text(labels.forPhase(p), style = RiflingType.Label, modifier = Modifier.padding(horizontal = 24.dp))
    }
}
