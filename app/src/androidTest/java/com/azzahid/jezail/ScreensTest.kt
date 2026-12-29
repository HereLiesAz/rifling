package com.azzahid.jezail

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azzahid.jezail.core.data.models.DiagnosticFlameGraph
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.ui.design.RiflingTheme
import com.azzahid.jezail.ui.model.AppRowUi
import com.azzahid.jezail.ui.model.AssistantUiState
import com.azzahid.jezail.ui.model.BuildClaimUi
import com.azzahid.jezail.ui.model.BuildKindUi
import com.azzahid.jezail.ui.model.EvidenceSectionUi
import com.azzahid.jezail.ui.model.FilterListUi
import com.azzahid.jezail.ui.model.FilterRowUi
import com.azzahid.jezail.ui.model.NativeLookupUi
import com.azzahid.jezail.ui.model.RevealUi
import com.azzahid.jezail.ui.model.PatchUiState
import com.azzahid.jezail.ui.model.ManifestDefaults
import com.azzahid.jezail.ui.model.InstalledAppUi
import com.azzahid.jezail.ui.model.PickedFile
import com.azzahid.jezail.ui.model.RecordOptionsUi
import com.azzahid.jezail.ui.model.RecordPhase
import com.azzahid.jezail.ui.model.RecordUiState
import com.azzahid.jezail.ui.model.HistoryEntryUi
import com.azzahid.jezail.ui.screens.assistant.AssistantActions
import com.azzahid.jezail.ui.screens.assistant.AssistantScreen
import com.azzahid.jezail.ui.screens.patch.PatchActions
import com.azzahid.jezail.ui.screens.patch.PatchScreen
import com.azzahid.jezail.ui.screens.record.RecordActions
import com.azzahid.jezail.ui.screens.record.RecordScreen
import com.azzahid.jezail.ui.screens.record.RecordTab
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
        // Scrolling down to "Two" can decompose the RecordCard above it on a small screen: scroll back before clicking its button.
        scrollTo("Record One")
        compose.onNodeWithText("Record One").performClick()
        compose.runOnIdle {
            assertEquals("com.example.two", chosen)
            assertEquals(1, recorded)
        }
        assertEquals(emptyList<String>(), violations)
    }

    private fun reviewing(evidence: List<EvidenceSectionUi>) = record(selected = "com.example.one", phase = RecordPhase.Stopped).copy(evidence = evidence)

    @Test fun reviewKeepsTheBuildClaimAndClearComparisonControlsAndTheyReachTheirCallbacks() {
        var claimed: String? = null
        var cleared = 0
        val sections = listOf(
            EvidenceSectionUi("comparison", "Build comparison", "differ", listOf("line"), clearLabel = "Clear comparison"),
            EvidenceSectionUi("profile", "CPU profile", "2 stacks", listOf("line"), claim = BuildClaimUi("")),
        )
        val actions = RecordActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, onClaimProfileBuild = { claimed = it }, onClearComparison = { cleared++ })
        show { RecordScreen(reviewing(sections), actions, expandEvidence = true) }
        scrollTo("Clear comparison")
        compose.onNodeWithText("Clear comparison").performClick()
        scrollTo("Save build claim")
        compose.onNodeWithText("Save build claim").performClick()
        compose.runOnIdle {
            assertEquals(1, cleared)
            assertEquals("", claimed)
        }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun reviewKeepsTheFiltersTheNativeLookupAndTheFlameToggle() {
        val rows = listOf(FilterRowUi("Java method · a.b.c · classes.dex", "a.b.c"), FilterRowUi("Java method · x.y.z · classes.dex", "x.y.z"))
        val sections = listOf(
            EvidenceSectionUi("symbols", "Names in the build", "2 names", emptyList(), list = FilterListUi("Filter static symbols", rows, shown = 12)),
            EvidenceSectionUi("native", "Native lookup", "1 library", listOf("note"), lookup = NativeLookupUi(listOf("lib/a.so"), emptyList(), false)),
            EvidenceSectionUi("profile-flame", "Flame outline", "outline", listOf("all · 100 (100.0%)"), reveal = RevealUi("Show flame-graph outline", "Hide flame-graph outline")),
        )
        show { RecordScreen(reviewing(sections), recordActions(), expandEvidence = true) }
        scrollTo("Filter static symbols")
        compose.onNodeWithText("Filter static symbols").assertExists()
        scrollTo("Exact library entry")
        compose.onNodeWithText("ELF address (hex)").assertExists()
        scrollTo("Hide flame-graph outline")
        compose.onNodeWithText("Hide flame-graph outline").performClick()
        compose.onNodeWithText("Show flame-graph outline").assertExists()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun historyBaselineControlsSelectAnArchivedSessionAndRestoreNewestDefault() {
        val selected = mutableListOf<String?>()
        val state = record(phase = RecordPhase.Exported).copy(
            history = listOf(
                HistoryEntryUi("baseline-id", "One", "today", "12 KiB", "abcdef123456", "com.example.one", isBaseline = true),
                HistoryEntryUi("candidate-id", "Two", "yesterday", "9 KiB", "123456abcdef", "com.example.two"),
            )
        )
        val actions = RecordActions(
            onRefreshApps = {}, onSelectApp = {}, onToggleLogcat = {}, onToggleUiEvents = {},
            onOpenAccessibilitySettings = {}, onRecord = {}, onStop = {}, onAddBookmark = {},
            onImport = {}, onExport = {}, onDiscard = {}, onRetryRestore = {}, onDeleteArchived = {},
            onSetComparisonBaseline = { selected += it },
        )
        show { RecordScreen(state, actions, initialTab = RecordTab.History) }
        scrollTo("Use the newest instead")
        compose.onNodeWithText("Use the newest instead").performClick()
        scrollTo("Use as comparison baseline")
        compose.onNodeWithText("Use as comparison baseline").performClick()
        compose.runOnIdle { assertEquals(listOf(null, "candidate-id"), selected) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun recordingBookmarkFieldSubmitsTheLabelAndClearsAfterward() {
        val added = mutableListOf<String>()
        val recording = record(selected = "com.example.one", phase = RecordPhase.Recording).copy(
            recording = com.azzahid.jezail.ui.model.RecordingUi(
                "One", "com.example.one", 2, 600, emptyList(), emptyList(), 32
            )
        )
        val actions = RecordActions(
            onRefreshApps = {}, onSelectApp = {}, onToggleLogcat = {}, onToggleUiEvents = {},
            onOpenAccessibilitySettings = {}, onRecord = {}, onStop = {}, onAddBookmark = { added += it },
            onImport = {}, onExport = {}, onDiscard = {}, onRetryRestore = {}, onDeleteArchived = {},
        )
        show { RecordScreen(recording, actions) }
        scrollTo("Label for this moment")
        // ConveyField's label is merged into its parent. Clicking that parent requests
        // focus through the field's FocusRequester; inject a real tap because the Box
        // handles pointer input but does not expose a semantics OnClick action.
        val bookmarkField = hasSetTextAction() and hasAnySibling(hasText("Label for this moment"))
        compose.onNodeWithText("Label for this moment").performTouchInput { click() }
        compose.onNode(bookmarkField, useUnmergedTree = true).assertIsFocused()
        compose.onNode(bookmarkField, useUnmergedTree = true).performTextInput("opened checkout")
        compose.waitForIdle()
        compose.onNode(hasText("opened checkout") and hasAnySibling(hasText("Label for this moment")), useUnmergedTree = true)
            .assertExists()
        compose.onNodeWithText("Add bookmark (0 of 32)").performClick()
        compose.runOnIdle { assertEquals(listOf("opened checkout"), added) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun reviewDrawsTheBoundedFlameGraphFrames() {
        val profile = DiagnosticFoldedProfileReader.read(
            "main;root;checkout;submit 5\nmain;root;checkout;validate 3\n".byteInputStream()
        )
        val tree = DiagnosticFlameGraph.build(profile)
        val evidence = listOf(
            EvidenceSectionUi("profile-flame", "CPU profile", "8 samples", emptyList(), flameGraph = tree)
        )
        show { RecordScreen(reviewing(evidence), recordActions(), expandEvidence = true) }
        scrollTo("CPU profile")
        compose.onNodeWithText("root").assertExists()
        compose.onNodeWithText("checkout").assertExists()
        compose.onNodeWithText("submit").assertExists()
        compose.onNodeWithText("validate").assertExists()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun patchBuildIsBlockedUntilTheInputsAreChosen() {
        var builds = 0
        val empty = PatchUiState(null, null, null, null, false, null, null, false)
        show { PatchScreen(empty, PatchActions({}, {}, {}, { _, _, _, _, _ -> builds++ }, {}, {}, {})) }
        scrollTo("Choose an APK and a valid patch set first.")
        compose.onNodeWithText("Choose an APK and a valid patch set first.").assertExists()
        // "No keystore: the build will be unsigned" is the Signing step's own always-visible subtitle whenever no keystore is chosen --
        // it is not gated on an APK being chosen too, so it is expected here, not absent.
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun patchShowsTheSigningFieldsOnlyOnceAKeystoreIsChosen() {
        val withKeystore = PatchUiState(PickedFile("a.apk"), null, null, PickedFile("k.p12"), false, null, null, false)
        show { PatchScreen(withKeystore, PatchActions({}, {}, {}, { _, _, _, _, _ -> }, {}, {}, {})) }
        // The Signing step is further down the lazy list than the initial viewport now that the patch set editor and the developer
        // projects section render above it; scroll to it before asserting.
        scrollTo("Keystore passphrase")
        compose.onNodeWithText("Keystore passphrase").assertExists()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun patchManifestFieldsStartWithTheSelectedApkValues() {
        val defaults = ManifestDefaults(
            applicationLabel = "Example App",
            versionName = "1.2.3",
            versionCode = "42",
            minSdkVersion = "24",
            targetSdkVersion = "35",
            applicationFlags = mapOf("debuggable" to true, "allowBackup" to false, "extractNativeLibs" to true, "testOnly" to false),
        )
        val state = PatchUiState(
            apk = PickedFile("example.apk"),
            patchSet = null,
            patchSetError = null,
            keystore = null,
            working = false,
            error = null,
            result = null,
            canSave = false,
            manifestDefaults = defaults,
        )
        show { PatchScreen(state, PatchActions({}, {}, {}, { _, _, _, _, _ -> }, {}, {}, {})) }
        scrollTo("Application label")
        compose.onNodeWithText("Example App").assertExists()
        compose.onNodeWithText("1.2.3").assertExists()
        compose.onNodeWithText("42").assertExists()
        scrollTo("Target SDK version")
        compose.onNodeWithText("24").assertExists()
        compose.onNodeWithText("35").assertExists()
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun rootedPatchWorkspaceOffersInstalledAppsAndUsesTheSelectedPackage() {
        var selected: String? = null
        val state = PatchUiState(
            apk = null,
            patchSet = null,
            patchSetError = null,
            keystore = null,
            working = false,
            error = null,
            result = null,
            canSave = false,
            rootGranted = true,
            installedApps = listOf(InstalledAppUi("com.example.app", "Example App")),
        )
        val actions = PatchActions(
            {}, {}, {}, { _, _, _, _, _ -> }, {}, {}, {},
            onChooseInstalledApp = { selected = it },
        )
        show { PatchScreen(state, actions) }
        compose.onNodeWithText("Choose installed app").performClick()
        compose.onNodeWithText("Example App · com.example.app").performClick()
        compose.runOnIdle { assertEquals("com.example.app", selected) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun assistantAsksForAModelFirst() {
        val none = AssistantUiState(null, false, false, null, false, null, emptyList(), emptyList(), null, null)
        show { AssistantScreen(none, AssistantActions({}, { _, _ -> }, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {})) }
        compose.onNodeWithText("Choose a model").assertExists()
        assertEquals(emptyList<String>(), violations)
    }
}
