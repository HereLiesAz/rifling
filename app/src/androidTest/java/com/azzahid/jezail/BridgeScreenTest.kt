package com.azzahid.jezail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azzahid.jezail.ui.design.RiflingTheme
import com.azzahid.jezail.ui.model.AdbUi
import com.azzahid.jezail.ui.model.BridgeUiState
import com.azzahid.jezail.ui.model.DebugModeUi
import com.azzahid.jezail.ui.model.DebugPhase
import com.azzahid.jezail.ui.model.FridaUi
import com.azzahid.jezail.ui.model.RootState
import com.azzahid.jezail.ui.model.ServerPhase
import com.azzahid.jezail.ui.screens.bridge.BridgeActions
import com.azzahid.jezail.ui.screens.bridge.BridgeScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Bridge screen inside the real theme with Convey's strict mode on, so a design-rule violation fails the test. Replaces
 * `ServiceRowTest` and the Security half of `SecurityPermissionOfferTest`, which pinned the labels of the old fused rows. These tests
 * pin behaviour: what is shown, what is blocked and why, and which callback each control reaches.
 */
@RunWith(AndroidJUnit4::class)
class BridgeScreenTest {
    @get:Rule val compose = createComposeRule()

    private val violations = mutableListOf<String>()

    private class Calls {
        var starts = 0
        var stops = 0
        var restarts = 0
        var adbStarts = 0
        var adbStops = 0
        var regenerations = 0
        var debugOn = 0
        var debugOff = 0
        var debugReboot = 0
        val copies = mutableListOf<Pair<String, String>>()
        val exposure = mutableListOf<Boolean>()
        val boot = mutableListOf<Boolean>()
        val ports = mutableListOf<Int>()
        val adbPorts = mutableListOf<Int>()

        fun actions() = BridgeActions(
            onStart = { starts++ },
            onStop = { stops++ },
            onRestart = { restarts++ },
            onCopy = { label, text -> copies += label to text },
            onToggleExposure = { exposure += it },
            onToggleStartOnBoot = { boot += it },
            onRegeneratePin = { regenerations++ },
            onStartAdb = { adbStarts++ },
            onStopAdb = { adbStops++ },
            onSavePort = { ports += it },
            onSaveAdbPort = { adbPorts += it },
            onEnableDebug = { debugOn++ },
            onDisableDebug = { debugOff++ },
            onRebootDebug = { debugReboot++ },
        )
    }

    private fun state(
        root: RootState = RootState.Granted,
        server: ServerPhase = ServerPhase.Stopped,
        address: String? = null,
        port: Int = 8080,
        exposed: Boolean = false,
        adb: AdbUi = AdbUi(false, 5555),
        debug: DebugModeUi = DebugModeUi(),
    ) = BridgeUiState(root, server, address, port, exposed, false, "123456", adb, FridaUi(false, null, "17.31.1"), debug)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { RiflingTheme(strict = true, onViolation = { violations += it }, content = content) }
    }

    /**
     * `HoldAction` (Convey's `ConveyHold`) clears its subtree's semantics and exposes its label only as a `contentDescription`, not as
     * matchable `Text` -- so every lookup of a hold's label, here and in [reveal], matches either. A `SectionHeader`'s label is rendered
     * upper-cased, so this also matches case-insensitively; nothing else in this screen collides on that.
     */
    private fun node(text: String) = compose.onNode(hasText(text, ignoreCase = true) or hasContentDescription(text))

    /**
     * A hold is not a tap: a plain click must do nothing (see the regenerate test), and the confirmation is the control's accessibility
     * action, which is how a screen-reader user, and this test, confirm it.
     */
    private fun confirmHold(text: String, actionLabel: String) {
        val matcher = SemanticsMatcher("has custom action '$actionLabel'") { candidate ->
            runCatching { candidate.config[SemanticsActions.CustomActions] }.getOrElse { emptyList() }.any { it.label == actionLabel }
        }
        val actionNode = compose.onAllNodes(matcher).fetchSemanticsNodes().firstOrNull()
            ?: error("No accessibility action '$actionLabel' found for hold '$text'")
        val action = runCatching { actionNode.config[SemanticsActions.CustomActions] }.getOrElse { emptyList() }
            .first { it.label == actionLabel }
        compose.runOnUiThread { action.action() }
    }

    /** The screen is a lazy list: bring a control into composition before asserting on it. */
    private fun reveal(text: String): Unit = reveal(hasText(text, ignoreCase = true) or hasContentDescription(text))

    private fun reveal(matcher: SemanticsMatcher) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
    }

    @Test fun aStoppedBridgeOffersStartAndStartReachesItsCallback() {
        val calls = Calls()
        show { BridgeScreen(state(), calls.actions()) }
        compose.onAllNodesWithText("Stopped")[0].assertExists()
        compose.onNodeWithText("Start bridge").performClick()
        compose.runOnIdle { assertEquals(1, calls.starts) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun aRunningBridgeShowsWhereItIsAndOffersStopAndCopy() {
        val calls = Calls()
        val address = "http://192.168.1.20:8080"
        show { BridgeScreen(state(server = ServerPhase.Running, address = address, exposed = true), calls.actions()) }
        compose.onNodeWithText(address).assertExists()
        compose.onNodeWithText("Copy address").performClick()
        compose.onNodeWithText("Stop bridge").performClick()
        compose.runOnIdle {
            assertEquals(listOf("Bridge address" to address), calls.copies)
            assertEquals(1, calls.stops)
        }
        compose.onNodeWithText("Start bridge").assertDoesNotExist()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun withoutRootStartIsBlockedAndTheReasonIsShown() {
        val calls = Calls()
        show { BridgeScreen(state(root = RootState.Missing), calls.actions()) }
        compose.onNodeWithText("Root is needed to start the bridge.").assertExists()
        compose.onNodeWithText("Start bridge").performClick()
        compose.runOnIdle { assertEquals(0, calls.starts) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun aStartFailureShowsItsReason() {
        show { BridgeScreen(state(server = ServerPhase.Failed("Port 8080 is already in use.")), Calls().actions()) }
        compose.onNodeWithText("Could not start").assertExists()
        compose.onNodeWithText("Port 8080 is already in use.").assertExists()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun adbStartIsBlockedWhileExposureIsOffAndExplainsWhy() {
        val calls = Calls()
        val exposed = mutableStateOf(false)
        show { BridgeScreen(state(exposed = exposed.value), calls.actions()) }
        val reason = "Turn on \"Reachable from other devices\" first: ADB over TCP is reachable from the network."
        reveal("Start ADB")
        compose.onNodeWithText(reason).assertExists()
        compose.onNodeWithText("Start ADB").performClick()
        compose.runOnIdle {
            assertEquals(0, calls.adbStarts)
            exposed.value = true
        }
        compose.onNodeWithText(reason).assertDoesNotExist()
        compose.onNodeWithText("Start ADB").performClick()
        compose.runOnIdle { assertEquals(1, calls.adbStarts) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun adbStartIsBlockedWithoutRootEvenWhenExposed() {
        val calls = Calls()
        show { BridgeScreen(state(root = RootState.Missing, exposed = true), calls.actions()) }
        reveal("Start ADB")
        // "Root is needed." is shown twice now: the ADB section and Debuggable-mode section both block on missing root for the same
        // reason. Both are correct; this test only needs the ADB one, which composes first (AdbSection precedes DebugModeSection).
        compose.onAllNodesWithText("Root is needed.").assertCountEquals(2)
        compose.onNodeWithText("Start ADB").performClick()
        compose.runOnIdle { assertEquals(0, calls.adbStarts) }
    }

    @Test fun aRunningAdbOffersOnlyAHoldToStopAndShowsAFailure() {
        show { BridgeScreen(state(exposed = true, adb = AdbUi(true, 5555, error = "Could not stop ADB over TCP: nope.")), Calls().actions()) }
        reveal("Hold to stop ADB")
        compose.onNodeWithText("Running on port 5555").assertExists()
        compose.onNodeWithText("Could not stop ADB over TCP: nope.").assertExists()
        compose.onNodeWithText("Start ADB").assertDoesNotExist()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun thePinIsMaskedUntilShownAndCopyHandsOverTheRealValue() {
        val calls = Calls()
        show { BridgeScreen(state(), calls.actions()) }
        reveal("Show PIN")
        compose.onNodeWithText("123456").assertDoesNotExist()
        compose.onNodeWithText("Copy PIN").performClick()
        compose.runOnIdle { assertEquals(listOf("Pairing PIN" to "123456"), calls.copies) }
        compose.onNodeWithText("Show PIN").performClick()
        compose.onNodeWithText("123456").assertExists()
        compose.onNodeWithText("Hide PIN").performClick()
        compose.onNodeWithText("123456").assertDoesNotExist()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun regeneratingThePinStatesItsConsequenceAndIsAHoldNotATap() {
        val calls = Calls()
        show { BridgeScreen(state(), calls.actions()) }
        reveal("Hold to regenerate")
        compose.onNodeWithText("Revokes every paired computer and stops the Frida server. Hold to confirm.").assertExists()
        node("Hold to regenerate").performClick()
        compose.runOnIdle { assertEquals(0, calls.regenerations) }
    }

    @Test fun theExposureSwitchStatesItsConsequenceAndReachesItsCallback() {
        val calls = Calls()
        show { BridgeScreen(state(exposed = false), calls.actions()) }
        reveal("Reachable from other devices")
        reveal("Hold to allow other devices")
        node("Hold to allow other devices").performClick() // a tap is not a hold
        compose.runOnIdle { assertEquals(emptyList<Boolean>(), calls.exposure) }
        confirmHold("Hold to allow other devices", "Allow other devices to reach the bridge")
        compose.runOnIdle { assertEquals(listOf(true), calls.exposure) }
    }

    @Test fun anExposedBridgeWarnsOfPlainHttpAndTurnsOffWithOneTap() {
        val calls = Calls()
        show { BridgeScreen(state(exposed = true).copy(tlsFingerprint = "AB:CD:EF"), calls.actions()) }
        reveal("Reachable from other devices")
        compose.onNodeWithText("AB:CD:EF").assertExists()
        compose.onNodeWithContentDescription("Reachable from other devices").performClick()
        compose.runOnIdle { assertEquals(listOf(false), calls.exposure) }
    }

    @Test fun whileRunningThePortIsReadOnlyAndARestartIsOffered() {
        val calls = Calls()
        show { BridgeScreen(state(server = ServerPhase.Running, address = "http://127.0.0.1:8080"), calls.actions()) }
        reveal("Restart bridge")
        // The bridge's own port editor is gone while running, but the ADB port editor (independent of the bridge's state) still has
        // one: exactly one settable field remains, not zero.
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        compose.onNodeWithText("Restart bridge").performClick()
        compose.runOnIdle { assertEquals(1, calls.restarts) }
    }

    @Test fun anInvalidPortCannotBeSavedAndAValidOneCan() {
        val calls = Calls()
        show { BridgeScreen(state(), calls.actions()) }
        // Two settable fields exist while stopped (the bridge's own port, and the independent ADB port); the bridge's own composes
        // first, inside NetworkSection, which precedes AdbSection, so index 0 is stable across both edits below.
        reveal(hasSetTextAction())
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("1023")
        compose.onNodeWithText("Enter a whole number from 1024 to 65535.").assertExists()
        compose.onNodeWithText("Save port").performClick()
        compose.runOnIdle { assertEquals(emptyList<Int>(), calls.ports) }
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("9090")
        compose.onNodeWithText("Save port").performClick()
        compose.runOnIdle { assertEquals(listOf(9090), calls.ports) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun debuggableModeIsOffByDefaultAndTurningItOnIsAHold() {
        val calls = Calls()
        show { BridgeScreen(state(), calls.actions()) }
        reveal("Hold to turn on")
        // "Off" is the debug-phase label (DebugModeSection's own Text), distinct from "Off" on any other control nearby.
        compose.onNodeWithText("Off").assertExists()
        confirmHold("Hold to turn on", "Turn on debuggable mode")
        compose.runOnIdle { assertEquals(1, calls.debugOn) }
    }

    @Test fun debuggableModeNeedsRoot() {
        val calls = Calls()
        show { BridgeScreen(state(root = RootState.Missing), calls.actions()) }
        reveal("Debuggable device mode")
        compose.onNodeWithText("Hold to turn on").assertDoesNotExist()
        assertEquals(0, calls.debugOn)
    }

    @Test fun anActiveDebuggableModeIsTurnedOffWithOneTap() {
        val calls = Calls()
        show { BridgeScreen(state(debug = DebugModeUi(DebugPhase.Active)), calls.actions()) }
        // "Turn off debuggable mode" is this offer's purpose (its accessible act name), not its visible label -- "Turn off" is what is
        // actually drawn and what reveal()/onNodeWithText match.
        reveal("Turn off")
        compose.onNodeWithText("On: every app is debuggable").assertExists()
        compose.onNodeWithText("Turn off").performClick()
        compose.runOnIdle { assertEquals(1, calls.debugOff) }
    }

    @Test fun aPendingChangeOffersARestartAndAPendingTurnOnCanBeCancelled() {
        val calls = Calls()
        show { BridgeScreen(state(debug = DebugModeUi(DebugPhase.EnablePending)), calls.actions()) }
        reveal("Hold to restart")
        confirmHold("Hold to restart", "Restart the phone")
        compose.runOnIdle { assertEquals(1, calls.debugReboot) }
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, calls.debugOff) }
    }

    @Test fun aPendingTurnOffOffersARestartButNoCancel() {
        val calls = Calls()
        show { BridgeScreen(state(debug = DebugModeUi(DebugPhase.DisablePending)), calls.actions()) }
        reveal("Hold to restart")
        compose.onNodeWithText("Cancel").assertDoesNotExist()
    }

    @Test fun whileDebuggableModeWorksNoActionIsOffered() {
        val calls = Calls()
        show { BridgeScreen(state(debug = DebugModeUi(DebugPhase.Off, busy = true)), calls.actions()) }
        reveal("Debuggable device mode")
        compose.onNodeWithText("Hold to turn on").assertDoesNotExist()
    }
}
