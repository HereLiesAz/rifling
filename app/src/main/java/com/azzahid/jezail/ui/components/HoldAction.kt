package com.azzahid.jezail.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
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
    // ConveyHold clears/replaces semantics inside its own subtree. Keep the confirmation action on an app-owned parent node so it
    // remains available to accessibility services regardless of Convey's internal semantics implementation.
    Box(
        modifier = modifier.semantics {
            customActions = listOf(
                CustomAccessibilityAction(label = confirmLabel) {
                    onConfirm()
                    true
                },
            )
        },
    ) {
        ConveyHold(
            onConfirm = onConfirm,
            modifier = Modifier,
            labels = ConveyLabels(rest = label),
            destructive = destructive,
            width = 260.dp,
            confirmActionLabel = confirmLabel,
        )
    }
}
