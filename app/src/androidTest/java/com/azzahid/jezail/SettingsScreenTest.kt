package com.azzahid.jezail

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azzahid.jezail.ui.design.RiflingTheme
import com.azzahid.jezail.ui.model.PermissionGrant
import com.azzahid.jezail.ui.model.PermissionUi
import com.azzahid.jezail.ui.model.RetentionUi
import com.azzahid.jezail.ui.model.SettingsUiState
import com.azzahid.jezail.ui.screens.settings.SettingsActions
import com.azzahid.jezail.ui.screens.settings.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Settings screen inside the real theme with Convey's strict mode on. Replaces the permission half of
 * `SecurityPermissionOfferTest`: the "Request permission / Waiting for Android / Not granted, Retry" fused labels are gone, and a
 * permanent denial now sends the user to the app's settings.
 */
@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val violations = mutableListOf<String>()

    private class Calls {
        val requested = mutableListOf<String>()
        var openedSettings = 0
        var refreshed = 0
        val keep = mutableListOf<Int>()
        val days = mutableListOf<Int>()
        val copies = mutableListOf<Pair<String, String>>()

        fun actions() = SettingsActions(
            onRequestPermission = { requested += it },
            onOpenAppSettings = { openedSettings++ },
            onRefreshPermissions = { refreshed++ },
            onSaveKeepCount = { keep += it },
            onSaveMaxAgeDays = { days += it },
            onCopy = { label, text -> copies += label to text },
        )
    }

    private val notifications = "android.permission.POST_NOTIFICATIONS"

    private fun state(
        grant: PermissionGrant = PermissionGrant.NotGranted,
        runtime: Boolean = true,
        address: String? = null,
        retention: RetentionUi = RetentionUi(20, 0, 3),
    ) = SettingsUiState(
        permissions = listOf(PermissionUi(notifications, "Notifications", "Shows the bridge and recording notifications.", grant)),
        runtimePermissions = runtime,
        retention = retention,
        bridgeAddress = address,
        version = "1.2.3.4",
    )

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { RiflingTheme(strict = true, onViolation = { violations += it }, content = content) }
    }

    private fun reveal(text: String): Unit = reveal(hasText(text))

    private fun reveal(matcher: SemanticsMatcher) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
    }

    @Test fun belowApi33ThereIsNothingToAllow() {
        show { SettingsScreen(state(runtime = false), Calls().actions()) }
        compose.onNodeWithText("This version of Android grants everything this app needs at install time. Nothing to allow here.").assertExists()
        compose.onNodeWithText("Allow").assertDoesNotExist()
        compose.onNodeWithText("Check again").assertDoesNotExist()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun aPermissionNotYetGrantedExplainsItselfAndAllowRequestsIt() {
        val calls = Calls()
        show { SettingsScreen(state(), calls.actions()) }
        compose.onNodeWithText("Shows the bridge and recording notifications.").assertExists()
        compose.onNodeWithText("Allow").performClick()
        compose.onNodeWithText("Check again").performClick()
        compose.runOnIdle {
            assertEquals(listOf(notifications), calls.requested)
            assertEquals(1, calls.refreshed)
        }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun aGrantedPermissionIsMarkedAndOffersNoRequest() {
        show { SettingsScreen(state(PermissionGrant.Granted), Calls().actions()) }
        compose.onNodeWithText("Allowed").assertExists()
        compose.onNodeWithText("Allow").assertDoesNotExist()
    }

    @Test fun aRequestOnScreenIsShownAsWaitingNotAsAButton() {
        show { SettingsScreen(state(PermissionGrant.Requested), Calls().actions()) }
        compose.onNodeWithText("Waiting for Android").assertExists()
        compose.onNodeWithText("Allow").assertDoesNotExist()
    }

    @Test fun aPermanentDenialSendsTheUserToTheAppSettingsInsteadOfRequestingAgain() {
        val calls = Calls()
        show { SettingsScreen(state(PermissionGrant.PermanentlyDenied), calls.actions()) }
        compose.onNodeWithText("Android will not ask again. Allow it in the app's settings.").assertExists()
        compose.onNodeWithText("Allow").assertDoesNotExist()
        compose.onNodeWithText("Open app settings").performClick()
        compose.runOnIdle {
            assertEquals(1, calls.openedSettings)
            assertEquals(emptyList<String>(), calls.requested)
        }
    }

    @Test fun aRetentionLimitSavesOnlyWhenValidAndChanged() {
        val calls = Calls()
        show { SettingsScreen(state(), calls.actions()) }
        reveal(hasSetTextAction())
        compose.onNodeWithText("Save").assertDoesNotExist()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("999")
        compose.onNodeWithText("Enter a whole number from 0 to 200.").assertExists()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(emptyList<Int>(), calls.keep) }
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("10")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(listOf(10), calls.keep) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun theArchivedCountIsStated() {
        show { SettingsScreen(state(), Calls().actions()) }
        reveal("3 kept. Older ones are deleted automatically past either limit.")
        compose.onNodeWithText("3 kept. Older ones are deleted automatically past either limit.").assertExists()
    }

    @Test fun endpointsAreOfferedOnlyWhileTheBridgeRuns() {
        val calls = Calls()
        show { SettingsScreen(state(address = null), calls.actions()) }
        reveal("Start the bridge to see its addresses.")
        compose.onNodeWithText("Start the bridge to see its addresses.").assertExists()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun aRunningBridgeShowsItsAddressesAndCopyHandsOverTheWebAddress() {
        val calls = Calls()
        show { SettingsScreen(state(address = "http://192.168.1.20:8080"), calls.actions()) }
        reveal("http://192.168.1.20:8080/api/swagger")
        compose.onNodeWithText("http://192.168.1.20:8080/api/mcp").assertExists()
        compose.onAllNodesWithText("Copy")[0].performClick()
        compose.runOnIdle { assertEquals(listOf("Web interface" to "http://192.168.1.20:8080"), calls.copies) }
    }

    @Test fun aboutStatesTheVersion() {
        show { SettingsScreen(state(), Calls().actions()) }
        reveal("1.2.3.4")
        compose.onNodeWithText("1.2.3.4").assertExists()
    }
}
