package com.azzahid.jezail

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azzahid.jezail.ui.design.RiflingTheme
import com.azzahid.jezail.ui.model.AppRowUi
import com.azzahid.jezail.ui.model.AssistantUiState
import com.azzahid.jezail.ui.model.BuildKindUi
import com.azzahid.jezail.ui.model.PatchUiState
import com.azzahid.jezail.ui.model.PickedFile
import com.azzahid.jezail.ui.model.RecordOptionsUi
import com.azzahid.jezail.ui.model.RecordPhase
import com.azzahid.jezail.ui.model.RecordUiState
import com.azzahid.jezail.ui.screens.assistant.AssistantActions
import com.azzahid.jezail.ui.screens.assistant.AssistantScreen
import com.azzahid.jezail.ui.screens.patch.PatchActions
import com.azzahid.jezail.ui.screens.patch.PatchScreen
import com.azzahid.jezail.ui.screens.record.RecordActions
import com.azzahid.jezail.ui.screens.record.RecordScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The redesigned screens on an emulator, inside the real theme with Convey's strict mode on: a design-rule violation (a second Heroic,
 * an element with no job) throws and fails the test. Layout is judged on the desktop preview (tools/ui-preview); these tests pin
 * behaviour: what is shown, what is blocked and why, and which callback each control reaches.
 */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    @get:Rule val compose = createComposeRule()

    private val violations = mutableListOf<String>()

    /** Lazy lists compose only what is on screen; bring the node into view before asserting on it. */
    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { RiflingTheme(strict = true, onViolation = { violations += it }, content = content) }
    }

    private val apps = listOf(
        AppRowUi("com.example.one", "One", BuildKindUi.Debuggable, true),
        AppRowUi("com.example.two", "Two", BuildKindUi.Ordinary, false),
    )

    private fun record(selected: String? = null, phase: RecordPhase = RecordPhase.Idle) = RecordUiState(
        phase, apps, false, selected,
        RecordOptionsUi(logcat = false, uiEvents = false, accessibilityConnected = false, rootGranted = true, selectedIsDebuggable = true),
        null, emptyList(), emptyList(), null, emptyList(),
    )

    private fun recordActions(onSelect: (String) -> Unit = {}, onRecord: () -> Unit = {}) =
        RecordActions({}, onSelect, {}, {}, {}, onRecord, {}, {}, {}, {}, {}, {}, {})

    @Test fun recordIsBlockedWithItsReasonUntilAnAppIsChosen() {
        show { RecordScreen(record(), recordActions()) }
        compose.onNodeWithText("Choose an installed app below.").assertExists()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun choosingAnAppAndRecordingReachTheirCallbacks() {
        var chosen: String? = null
        var recorded = 0
        show { RecordScreen(record(selected = "com.example.one"), recordActions(onSelect = { chosen = it }, onRecord = { recorded++ })) }
        scrollTo("Two")
        compose.onNodeWithText("Two").performClick()
        compose.onNodeWithText("Record One").performClick()
        compose.runOnIdle {
            assertEquals("com.example.two", chosen)
            assertEquals(1, recorded)
        }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun patchBuildIsBlockedUntilTheInputsAreChosen() {
        var builds = 0
        val empty = PatchUiState(null, null, null, null, false, null, null, false)
        show { PatchScreen(empty, PatchActions({}, {}, {}, { builds++ }, {}, {}, {})) }
        scrollTo("Choose an APK and a valid patch set first.")
        compose.onNodeWithText("Choose an APK and a valid patch set first.").assertExists()
        compose.onNodeWithText("No keystore: the build will be unsigned").assertDoesNotExist()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun patchShowsTheSigningFieldsOnlyOnceAKeystoreIsChosen() {
        val withKeystore = PatchUiState(PickedFile("a.apk"), null, null, PickedFile("k.p12"), false, null, null, false)
        show { PatchScreen(withKeystore, PatchActions({}, {}, {}, {}, {}, {}, {})) }
        compose.onNodeWithText("Keystore passphrase").assertExists()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun assistantAsksForAModelFirst() {
        val none = AssistantUiState(null, false, false, null, false, null, emptyList(), emptyList(), null, null)
        show { AssistantScreen(none, AssistantActions({}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {})) }
        compose.onNodeWithText("Choose a model").assertExists()
        assertEquals(emptyList<String>(), violations)
    }
}
