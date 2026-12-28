package com.azzahid.jezail

import com.azzahid.jezail.RecordFixtures.app
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.services.ImportKind
import com.azzahid.jezail.ui.app.RecordInputs
import com.azzahid.jezail.ui.app.RecordUiMapper
import com.azzahid.jezail.ui.app.record.ExportPlan
import com.azzahid.jezail.ui.app.record.ImportPlan
import com.azzahid.jezail.ui.app.record.NoticeAction
import com.azzahid.jezail.ui.app.record.RecordCommands
import com.azzahid.jezail.ui.app.record.RecordImports
import com.azzahid.jezail.ui.app.record.StartPlan
import com.azzahid.jezail.ui.app.record.TogglePlan
import com.azzahid.jezail.ui.model.UiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each button does, decided without Android: the app first, then the build, then the opt-ins; every refusal says why. */
class RecordCommandsTest {
    private val debuggable = app("debug.app", "Debug App", DiagnosticBuildKind.DEBUGGABLE)
    private val release = app("release.app", "Release App", DiagnosticBuildKind.ORDINARY_RELEASE)
    private val broken = app("broken.app", "Broken", null)
    private val apps = listOf(debuggable, release, broken)

    // ---- Record ---------------------------------------------------------------------------------------------------------------

    private fun start(pkg: String?, captureUi: Boolean, captureLogcat: Boolean, accessibility: Boolean = true, root: Boolean = true) =
        RecordCommands.planStart(apps, pkg, captureUi, captureLogcat, accessibility, root)

    @Test fun `recording with no app chosen asks for one`() {
        val plan = start(null, false, false) as StartPlan.Refuse
        assertEquals(UiMessage.Kind.Attention, plan.notice.kind)
        assertEquals("Choose an app to record first.", plan.notice.text)
    }

    @Test fun `an app that left the list is refused with a way to refresh`() {
        val plan = start("gone.app", false, false) as StartPlan.Refuse
        assertEquals(NoticeAction.RefreshApps, plan.notice.action)
    }

    @Test fun `an app whose build could not be read is refused before the recorder is asked`() {
        val plan = start("broken.app", true, true) as StartPlan.Refuse
        assertEquals(UiMessage.Kind.Problem, plan.notice.kind)
        assertTrue(plan.notice.text.startsWith("The build of Broken could not be read"))
        assertEquals(NoticeAction.RefreshApps, plan.notice.action)
    }

    @Test fun `UI events are asked of the recorder only for a debuggable build, logcat for any`() {
        assertEquals(
            StartPlan.Start("debug.app", captureUi = true, captureLogcat = true),
            start("debug.app", captureUi = true, captureLogcat = true),
        )
        // The opt-in is remembered, but a release build is never asked for UI events: no refusal for a choice the user made elsewhere.
        assertEquals(
            StartPlan.Start("release.app", captureUi = false, captureLogcat = true),
            start("release.app", captureUi = true, captureLogcat = true),
        )
    }

    @Test fun `live Simpleperf is root gated and explicitly passed into the start plan`() {
        val refused = RecordCommands.planStart(apps, "debug.app", false, false, true, false, captureSimpleperf = true) as StartPlan.Refuse
        assertTrue(refused.notice.text.contains("needs root"))
        assertEquals(StartPlan.Start("debug.app", false, false, captureSimpleperf = true),
            RecordCommands.planStart(apps, "debug.app", false, false, true, true, captureSimpleperf = true))
        assertEquals(StartPlan.Start("debug.app", false, false),
            RecordCommands.planStart(apps, "debug.app", false, false, true, true))
    }

    @Test fun `an opt-in that cannot work is not passed on, so what is recorded is what the switches showed`() {
        assertEquals(StartPlan.Start("debug.app", captureUi = false, captureLogcat = true), start("debug.app", true, true, accessibility = false))
        assertEquals(StartPlan.Start("debug.app", captureUi = true, captureLogcat = false), start("debug.app", true, true, root = false))
        assertEquals(StartPlan.Start("debug.app", captureUi = false, captureLogcat = false), start("debug.app", false, false))
    }

    // ---- Opt-ins --------------------------------------------------------------------------------------------------------------

    @Test fun `Simpleperf opt-in has its own root refusal and off always works`() {
        assertEquals(TogglePlan.Apply(false), RecordCommands.planSimpleperf(false, rootGranted = false))
        assertTrue((RecordCommands.planSimpleperf(true, rootGranted = false) as TogglePlan.Refuse).notice.text.contains("Simpleperf"))
        assertEquals(TogglePlan.Apply(true), RecordCommands.planSimpleperf(true, rootGranted = true))
    }

    @Test fun `turning an option off always works`() {
        assertEquals(TogglePlan.Apply(false), RecordCommands.planLogcat(false, rootGranted = false))
        assertEquals(TogglePlan.Apply(false), RecordCommands.planUiEvents(false, null, accessibilityConnected = false))
    }

    @Test fun `logcat needs root and says so`() {
        val refused = RecordCommands.planLogcat(true, rootGranted = false) as TogglePlan.Refuse
        assertEquals(UiMessage.Kind.Attention, refused.notice.kind)
        assertTrue(refused.notice.text.startsWith("Logcat needs root"))
        assertEquals(TogglePlan.Apply(true), RecordCommands.planLogcat(true, rootGranted = true))
    }

    @Test fun `UI events need a debuggable app and then the accessibility service`() {
        val none = RecordCommands.planUiEvents(true, null, true) as TogglePlan.Refuse
        assertTrue(none.notice.text.startsWith("Choose a debuggable app first"))
        val notDebuggable = RecordCommands.planUiEvents(true, release, true) as TogglePlan.Refuse
        assertEquals("UI events are only recorded for debuggable builds, and Release App is not one.", notDebuggable.notice.text)
        assertNull(notDebuggable.notice.action)
        val noService = RecordCommands.planUiEvents(true, debuggable, false) as TogglePlan.Refuse
        assertEquals(NoticeAction.OpenAccessibilitySettings, noService.notice.action)
        assertEquals(TogglePlan.Apply(true), RecordCommands.planUiEvents(true, debuggable, true))
    }

    // ---- Imports --------------------------------------------------------------------------------------------------------------

    private val stopped = RecordInputs(restoring = false, session = RecordFixtures.stopped(), rootGranted = true)

    private fun plan(kind: ImportKind, i: RecordInputs) = RecordCommands.planImport(kind, RecordUiMapper.importContext(i), i.exported)

    @Test fun `a source that needs a document opens the picker with its own types`() {
        val apk = plan(ImportKind.BUILD_APK, stopped) as ImportPlan.Pick
        assertEquals(ImportKind.BUILD_APK, apk.kind)
        assertTrue(apk.mimeTypes.contains("application/vnd.android.package-archive"))
        val trace = plan(ImportKind.TRACE, stopped) as ImportPlan.Pick
        assertEquals(listOf("application/json", "text/plain"), trace.mimeTypes)
        for (kind in ImportKind.entries.filter { it != ImportKind.INSTALLED_APK_SET && it != ImportKind.MAPPING && it != ImportKind.COMPARISON_APK }) {
            assertTrue(kind.name, plan(kind, stopped) is ImportPlan.Pick)
        }
    }

    @Test fun `the installed APK set is read directly, with root`() {
        assertEquals(ImportPlan.Read(ImportKind.INSTALLED_APK_SET), plan(ImportKind.INSTALLED_APK_SET, stopped))
        val refused = plan(ImportKind.INSTALLED_APK_SET, stopped.copy(rootGranted = false)) as ImportPlan.Refuse
        assertTrue(refused.notice.text.startsWith("Needs root"))
    }

    @Test fun `a refused press carries the same reason the row shows`() {
        val row = RecordUiMapper.sources(stopped).first { it.id == "MAPPING" }
        val refused = plan(ImportKind.MAPPING, stopped) as ImportPlan.Refuse
        assertEquals(row.blockedReason, refused.notice.text)
        assertNull(refused.notice.action)
    }

    @Test fun `nothing can be added to a running, missing or exported recording`() {
        val running = plan(ImportKind.TRACE, stopped.copy(session = RecordFixtures.active())) as ImportPlan.Refuse
        assertEquals("Stop the recording before adding evidence to it.", running.notice.text)
        val missing = plan(ImportKind.TRACE, stopped.copy(session = null)) as ImportPlan.Refuse
        assertEquals("Stop the recording before adding evidence to it.", missing.notice.text)
        val exported = plan(ImportKind.TRACE, stopped.copy(exported = true)) as ImportPlan.Refuse
        assertTrue(exported.notice.text.startsWith("This recording was exported"))
    }

    @Test fun `a trace already attached is refused and says it cannot be replaced`() {
        val withTrace = stopped.copy(session = RecordFixtures.stopped().copy(traceReport = RecordFixtures.traceReport()))
        val refused = plan(ImportKind.TRACE, withTrace) as ImportPlan.Refuse
        assertEquals("A trace cannot be replaced. Discard the recording to start over.", refused.notice.text)
        assertTrue(plan(ImportKind.CPU_PROFILE, withTrace) is ImportPlan.Pick)
    }

    @Test fun `every id a row can carry maps back to its kind`() {
        for (spec in RecordImports.specs) assertEquals(spec.kind, RecordImports.kindOf(spec.kind.name))
        assertNull(RecordImports.kindOf("NOPE"))
        assertEquals(ImportKind.entries.toSet(), RecordImports.specs.map { it.kind }.toSet())
    }

    // ---- Export ---------------------------------------------------------------------------------------------------------------

    @Test fun `export opens the save picker under the default file name`() {
        val plan = RecordCommands.planExport(RecordFixtures.stopped().copy(startedAtEpochMillis = 1700000000123), exported = false, exporting = false, importing = false)
        assertEquals(ExportPlan.Pick("diagnostic-1700000000123.json"), plan)
    }

    @Test fun `export is refused while recording, while busy and after it was done`() {
        val s = RecordFixtures.stopped()
        fun refusal(session: com.azzahid.jezail.core.data.models.DiagnosticSession?, exported: Boolean = false, exporting: Boolean = false, importing: Boolean = false) =
            (RecordCommands.planExport(session, exported, exporting, importing) as ExportPlan.Refuse).notice.text
        assertEquals("Stop the recording before exporting it.", refusal(null))
        assertEquals("Stop the recording before exporting it.", refusal(RecordFixtures.active()))
        assertEquals("This recording was already exported.", refusal(s, exported = true))
        assertEquals("An export is already running.", refusal(s, exporting = true))
        assertEquals("Wait for the current import to finish, then export.", refusal(s, importing = true))
    }
}
