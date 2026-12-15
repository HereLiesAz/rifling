package com.azzahid.jezail.ui.app

import com.azzahid.jezail.ui.model.BridgeUiState
import com.azzahid.jezail.ui.model.RootState
import com.azzahid.jezail.ui.model.ServerPhase
import com.azzahid.jezail.ui.model.StatusChip
import com.azzahid.jezail.ui.model.UiMessage

/** What the notice slot can do for the Bridge screen. */
class BridgeMessageActions(val recheckRoot: () -> Unit, val restartBridge: () -> Unit)

/**
 * The one message the Bridge screen's notice slot shows, or null. Derived from state, so it appears and clears with the thing it
 * reports. A [transient] message (a copy confirmation, a refused port) outranks the rest while it lasts; after it, the thing the user
 * can fix (root), then what failed, then what is waiting on a restart. No Android types, so it is tested on the JVM.
 */
fun bridgeMessage(
    state: BridgeUiState,
    restartPending: Boolean,
    actions: BridgeMessageActions,
    transient: UiMessage? = null,
): UiMessage? = when {
    transient != null -> transient
    state.root == RootState.Missing -> UiMessage(
        UiMessage.Kind.Attention,
        "Root is needed to start the bridge and ADB.",
        UiMessage.Action("Check again", actions.recheckRoot),
    )
    state.server is ServerPhase.Failed -> UiMessage(UiMessage.Kind.Problem, state.server.reason)
    state.adb.error != null -> UiMessage(UiMessage.Kind.Problem, state.adb.error)
    restartPending -> UiMessage(
        UiMessage.Kind.Attention,
        "The network setting changed. The running bridge keeps the old one until it restarts.",
        UiMessage.Action("Restart bridge now", actions.restartBridge),
    )
    else -> null
}

/** The shell's two status chips: root, and whether the bridge is up. */
fun shellChips(root: RootState, server: ServerPhase): List<StatusChip> = listOf(
    when (root) {
        RootState.Granted -> StatusChip("Root", true)
        RootState.Checking -> StatusChip("Checking root", false)
        RootState.Missing -> StatusChip("No root", false)
    },
    when (server) {
        ServerPhase.Running -> StatusChip("Bridge on", true)
        ServerPhase.Starting -> StatusChip("Bridge starting", false)
        ServerPhase.Stopping -> StatusChip("Bridge stopping", false)
        is ServerPhase.Failed -> StatusChip("Bridge failed", false)
        ServerPhase.Stopped -> StatusChip("Bridge off", false)
    },
)
