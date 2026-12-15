package com.azzahid.jezail.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.azzahid.jezail.ui.model.UiMessage
import compose.conveyance.foundation.ConveyLabels
import compose.conveyance.foundation.ConveyNotice
import compose.conveyance.foundation.ConveyState

/**
 * The notice slot at the top of a screen. With no [message] the slot is collapsed and takes no space. Convey's notice takes its text
 * from the labels of the state it is in, so the message text is set for the state its kind maps to.
 */
@Composable
fun RiflingNotice(message: UiMessage?, modifier: Modifier = Modifier) {
    if (message == null) {
        ConveyNotice(modifier = modifier, state = ConveyState.Rest)
        return
    }
    val text = message.text
    ConveyNotice(
        modifier = modifier,
        state = when (message.kind) {
            UiMessage.Kind.Attention -> ConveyState.Blocked
            UiMessage.Kind.Working -> ConveyState.Yielding
            UiMessage.Kind.Done -> ConveyState.Settled
            UiMessage.Kind.Problem -> ConveyState.Refused
        },
        labels = ConveyLabels(blocked = text, yielding = text, settled = text, refused = text),
        actionLabel = message.action?.label,
        onAction = message.action?.onInvoke,
    )
}
