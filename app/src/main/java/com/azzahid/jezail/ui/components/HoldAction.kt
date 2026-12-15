package com.azzahid.jezail.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import compose.conveyance.foundation.ConveyHold
import compose.conveyance.foundation.ConveyLabels

/**
 * Press and hold to confirm, which replaces an "Are you sure?" dialog. Convey fills the control while it is held and releases it if the
 * finger lifts early. [label] is what the control says; [confirmLabel] is the accessibility action. State the consequence in a hint
 * right above it: the hold is a pause, not an explanation.
 */
@Composable
fun HoldAction(
    label: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = true,
) {
    ConveyHold(
        onConfirm = onConfirm,
        modifier = modifier,
        labels = ConveyLabels(rest = label),
        destructive = destructive,
        width = 260.dp,
        confirmActionLabel = confirmLabel,
    )
}
