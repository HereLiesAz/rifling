package com.azzahid.jezail

import com.azzahid.jezail.core.services.BridgePorts
import com.azzahid.jezail.core.services.adbStartBlock
import com.azzahid.jezail.core.services.serverStartBlock
import com.azzahid.jezail.ui.app.BridgeMessageActions
import com.azzahid.jezail.ui.app.bridgeMessage
import com.azzahid.jezail.ui.app.shellChips
import com.azzahid.jezail.ui.model.AdbUi
import com.azzahid.jezail.ui.model.BridgeUiState
import com.azzahid.jezail.ui.model.FridaUi
import com.azzahid.jezail.ui.model.RootState
import com.azzahid.jezail.ui.model.ServerPhase
import com.azzahid.jezail.ui.model.StatusChip
import com.azzahid.jezail.ui.model.UiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BridgeMessagesTest {

    private var rechecks = 0
    private var restarts = 0
    private val actions = BridgeMessageActions({ rechecks++ }, { restarts++ })

    private fun state(
        root: RootState = RootState.Granted,
        server: ServerPhase = ServerPhase.Stopped,
        adb: AdbUi = AdbUi(false, 5555),
    ) = BridgeUiState(root, server, null, 8080, false, false, "123456", adb, FridaUi(false, null, "17.31.1"))

    @Test fun nothingIsWrongSoNothingIsShown() {
        assertNull(bridgeMessage(state(), restartPending = false, actions = actions))
    }

    @Test fun missingRootIsAnAttentionWithACheckAgainActionThatRechecks() {
        val message = bridgeMessage(state(root = RootState.Missing), false, actions)!!
        assertEquals(UiMessage.Kind.Attention, message.kind)
        assertEquals("Root is needed to start the bridge and ADB.", message.text)
        assertEquals("Check again", message.action?.label)
        message.action!!.onInvoke()
        assertEquals(1, rechecks)
    }

    @Test fun rootStillBeingCheckedIsNotAMessage() {
        assertNull(bridgeMessage(state(root = RootState.Checking), false, actions))
    }

    @Test fun aStartFailureIsAProblemWithItsReason() {
        val message = bridgeMessage(state(server = ServerPhase.Failed("Port 8080 is already in use.")), false, actions)!!
        assertEquals(UiMessage.Kind.Problem, message.kind)
        assertEquals("Port 8080 is already in use.", message.text)
        assertNull(message.action)
    }

    @Test fun anAdbFailureIsAProblem() {
        val message = bridgeMessage(state(adb = AdbUi(false, 5555, error = "Could not start ADB over TCP: nope.")), false, actions)!!
        assertEquals(UiMessage.Kind.Problem, message.kind)
        assertEquals("Could not start ADB over TCP: nope.", message.text)
    }

    @Test fun aPendingRestartOffersToRestartNow() {
        val message = bridgeMessage(state(server = ServerPhase.Running), restartPending = true, actions = actions)!!
        assertEquals(UiMessage.Kind.Attention, message.kind)
        assertEquals("Restart bridge now", message.action?.label)
        message.action!!.onInvoke()
        assertEquals(1, restarts)
    }

    @Test fun rootOutranksAFailureWhichOutranksAnAdbErrorWhichOutranksARestart() {
        val everything = state(RootState.Missing, ServerPhase.Failed("f"), AdbUi(false, 5555, error = "a"))
        assertEquals("Root is needed to start the bridge and ADB.", bridgeMessage(everything, true, actions)!!.text)
        val noRoot = everything.copy(root = RootState.Granted)
        assertEquals("f", bridgeMessage(noRoot, true, actions)!!.text)
        val noFailure = noRoot.copy(server = ServerPhase.Running)
        assertEquals("a", bridgeMessage(noFailure, true, actions)!!.text)
        val noAdb = noFailure.copy(adb = AdbUi(false, 5555))
        assertEquals(UiMessage.Kind.Attention, bridgeMessage(noAdb, true, actions)!!.kind)
    }

    @Test fun aTransientMessageOutranksEverythingWhileItLasts() {
        val copied = UiMessage(UiMessage.Kind.Done, "Copied: Bridge address.")
        assertEquals(copied, bridgeMessage(state(root = RootState.Missing), true, actions, copied))
    }

    @Test fun theChipsSayRootAndBridge() {
        assertEquals(
            listOf(StatusChip("Root", true), StatusChip("Bridge on", true)),
            shellChips(RootState.Granted, ServerPhase.Running),
        )
        assertEquals(
            listOf(StatusChip("No root", false), StatusChip("Bridge off", false)),
            shellChips(RootState.Missing, ServerPhase.Stopped),
        )
        assertEquals(
            listOf(StatusChip("Checking root", false), StatusChip("Bridge starting", false)),
            shellChips(RootState.Checking, ServerPhase.Starting),
        )
        assertEquals(StatusChip("Bridge failed", false), shellChips(RootState.Granted, ServerPhase.Failed("x"))[1])
        assertEquals(StatusChip("Bridge stopping", false), shellChips(RootState.Granted, ServerPhase.Stopping)[1])
    }

    @Test fun onlyAWholeNumberFrom1024To65535IsAPort() {
        assertNotNull(BridgePorts.problem(1023))
        assertNull(BridgePorts.problem(1024))
        assertNull(BridgePorts.problem(65535))
        assertNotNull(BridgePorts.problem(65536))
        assertNotNull(BridgePorts.problem(-1))
    }

    @Test fun adbNeedsRootAndExposureAndTheRootReasonComesFirst() {
        assertNull(adbStartBlock(RootState.Granted, exposed = true))
        assertEquals("Root is needed to start ADB over TCP.", adbStartBlock(RootState.Missing, exposed = false))
        assertEquals("Root is needed to start ADB over TCP.", adbStartBlock(RootState.Checking, exposed = true))
        assertNotNull(adbStartBlock(RootState.Granted, exposed = false))
    }

    @Test fun theServerNeedsRootAndSaysWhyOtherwise() {
        assertNull(serverStartBlock(RootState.Granted))
        assertNotNull(serverStartBlock(RootState.Missing))
        assertNotNull(serverStartBlock(RootState.Checking))
    }
}
