package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.services.ImportFailure
import com.azzahid.jezail.core.services.ImportKind
import com.azzahid.jezail.core.services.RecorderFlags
import com.azzahid.jezail.core.services.RecorderMessages
import com.azzahid.jezail.core.services.RecorderRules
import com.azzahid.jezail.ui.app.record.NoticeAction
import com.azzahid.jezail.ui.app.record.NoticeFacts
import com.azzahid.jezail.ui.app.record.RecordImportErrors
import com.azzahid.jezail.ui.app.record.RecordNotice
import com.azzahid.jezail.ui.app.record.RecordNotices
import com.azzahid.jezail.ui.model.UiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the notice slot says: the recorder's refusals with their actions, the failures with their reasons, and which one wins. */
class RecordNoticesTest {
    private val nothing = NoticeFacts("", importing = false, importFailure = null, exportFailed = false, exportError = null, checkpointFailed = false, saving = false)

    // ---- The recorder's own words ---------------------------------------------------------------------------------------------

    @Test fun `notifications off offers the notification settings`() {
        val n = RecordNotices.fromRecorderMessage(RecorderMessages.NOTIFICATIONS)
        assertEquals(UiMessage.Kind.Attention, n.kind)
        assertEquals("Enable recording notifications before recording.", n.text)
        assertEquals(NoticeAction.OpenNotificationSettings, n.action)
    }

    @Test fun `the recorder's UI event and logcat refusals are the ones the rules produce`() {
        // Built from the rules themselves, so a reworded refusal cannot silently lose its action.
        val ui = RecorderRules.captureRefusal(true, false, DiagnosticBuildKind.DEBUGGABLE, false, true)!!
        val uiNotice = RecordNotices.fromRecorderMessage(ui.message)
        assertEquals(ui.message, uiNotice.text)
        assertEquals(NoticeAction.OpenAccessibilitySettings, uiNotice.action)
        val log = RecorderRules.captureRefusal(false, true, DiagnosticBuildKind.DEBUGGABLE, true, false)!!
        val logNotice = RecordNotices.fromRecorderMessage(log.message)
        assertEquals(log.message, logNotice.text)
        assertEquals(UiMessage.Kind.Attention, logNotice.kind)
        assertNull("root has no settings page to open", logNotice.action)
    }

    @Test fun `stops caused by lost notifications or accessibility offer the matching page`() {
        assertEquals(NoticeAction.OpenAccessibilitySettings, RecordNotices.fromRecorderMessage(RecorderMessages.ACCESSIBILITY_LOST).action)
        // The sampling loop's own wording.
        assertEquals(NoticeAction.OpenNotificationSettings, RecordNotices.fromRecorderMessage("Recording stopped: notifications unavailable.").action)
        assertEquals(NoticeAction.OpenAccessibilitySettings, RecordNotices.fromRecorderMessage("Recording stopped: UI observation unavailable.").action)
        val target = RecordNotices.fromRecorderMessage("Recording stopped: installed target changed or became unavailable.")
        assertEquals(UiMessage.Kind.Problem, target.kind)
        assertNull(target.action)
    }

    @Test fun `a missing app or a failed list load can be fixed by refreshing`() {
        for (text in listOf(RecorderMessages.NOT_INSTALLED, RecorderMessages.APPS_FAILED)) {
            val n = RecordNotices.fromRecorderMessage(text)
            assertEquals(text, UiMessage.Kind.Problem, n.kind)
            assertEquals(NoticeAction.RefreshApps, n.action)
        }
    }

    @Test fun `failures to start are problems and anything unknown is shown as it is`() {
        assertEquals(UiMessage.Kind.Problem, RecordNotices.fromRecorderMessage(RecorderMessages.FOREGROUND_FAILED).kind)
        assertEquals(UiMessage.Kind.Problem, RecordNotices.fromRecorderMessage("Could not promote recording to foreground.").kind)
        assertEquals(UiMessage.Kind.Problem, RecordNotices.fromRecorderMessage(RecorderMessages.PREREQUISITES_CHANGED).kind)
        val other = RecordNotices.fromRecorderMessage("Something the recorder says later.")
        assertEquals(RecordNotice(UiMessage.Kind.Attention, "Something the recorder says later."), other)
    }

    @Test fun `every reason the recorder gives for refusing a start or a discard is shown, never blank`() {
        // All 2^11 flag combinations: a refusal always has words, and the words never claim the opposite of the rule.
        for (bits in 0 until (1 shl 11)) {
            fun bit(n: Int) = bits shr n and 1 == 1
            val f = RecorderFlags(bit(0), bit(1), bit(2), bit(3), bit(4), bit(5), bit(6), bit(7), bit(8), bit(9), bit(10))
            val start = RecorderRules.startRefusal(f)
            assertEquals(bits.toString(), RecorderRules.mayRequestStart(f), start == null)
            if (start != null) assertTrue(RecordNotices.fromRecorderMessage(start).text.isNotBlank())
        }
    }

    // ---- Which message wins ---------------------------------------------------------------------------------------------------

    private val local = RecordNotice(UiMessage.Kind.Attention, "Choose an app to record first.")
    private val failure = ImportFailure(ImportKind.TRACE, "Trace target differs from selected app")

    @Test fun `nothing wrong means no message`() {
        assertNull(RecordNotices.pick(null, nothing))
    }

    @Test fun `the refusal of the tap just made outranks everything`() {
        val facts = nothing.copy(message = "Recording stopped: x.", importFailure = failure, exportFailed = true, checkpointFailed = true)
        assertEquals(local, RecordNotices.pick(local, facts))
    }

    @Test fun `then the recorder's message, a failed import, a failed export and a failed save, in that order`() {
        var facts = nothing.copy(message = RecorderMessages.NOTIFICATIONS, importFailure = failure, exportFailed = true, checkpointFailed = true)
        assertEquals(RecorderMessages.NOTIFICATIONS, RecordNotices.pick(null, facts)!!.text)
        facts = facts.copy(message = "")
        assertTrue(RecordNotices.pick(null, facts)!!.text.startsWith("App trace was not added."))
        facts = facts.copy(importFailure = null)
        assertTrue(RecordNotices.pick(null, facts)!!.text.startsWith("Export failed."))
        facts = facts.copy(exportFailed = false)
        assertEquals(NoticeAction.RetryCheckpoint, RecordNotices.pick(null, facts)!!.action)
        facts = facts.copy(checkpointFailed = false)
        assertNull(RecordNotices.pick(null, facts))
    }

    @Test fun `a failed import names the source and why, and is quiet while another import runs`() {
        val n = RecordNotices.pick(null, nothing.copy(importFailure = failure))!!
        assertEquals(UiMessage.Kind.Problem, n.kind)
        assertEquals("App trace was not added. That trace is for a different app than the one recorded.", n.text)
        assertNull(RecordNotices.pick(null, nothing.copy(importFailure = failure, importing = true)))
    }

    @Test fun `a failed export gives the reason and the way to try again`() {
        val n = RecordNotices.pick(null, nothing.copy(exportFailed = true, exportError = "No space left on device"))!!
        assertEquals("Export failed. No space left on device. Choose another location or try again.", n.text)
        assertEquals(NoticeAction.ExportAgain, n.action)
        val silent = RecordNotices.pick(null, nothing.copy(exportFailed = true))!!
        assertEquals("Export failed. The file could not be written. Choose another location or try again.", silent.text)
    }

    @Test fun `a failed save offers a retry, but not while the retry is running`() {
        assertNotNull(RecordNotices.pick(null, nothing.copy(checkpointFailed = true)))
        assertNull(RecordNotices.pick(null, nothing.copy(checkpointFailed = true, saving = true)))
    }

    // ---- Import error wording -------------------------------------------------------------------------------------------------

    @Test fun `every source has words for a reader that said nothing`() {
        for (kind in ImportKind.entries) {
            for (silent in listOf(null, "", "   ", "Failed requirement.", "Required value was null.")) {
                val text = RecordImportErrors.describe(kind, silent)
                assertTrue("$kind: $text", text.length > 20 && text.endsWith("."))
            }
        }
    }

    @Test fun `a reader's own message is kept, on one line, cut to a readable length and ended`() {
        assertEquals("Too many trace events.", RecordImportErrors.describe(ImportKind.TRACE, "Too many trace events"))
        assertEquals("Two lines.", RecordImportErrors.describe(ImportKind.TRACE, "Two\n  lines"))
        val long = RecordImportErrors.describe(ImportKind.TRACE, "x".repeat(500))
        assertEquals(160, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test fun `the two most common mistakes are explained in plain words`() {
        assertEquals("That APK is for a different app than the one recorded.", RecordImportErrors.describe(ImportKind.BUILD_APK, "APK package does not match"))
        assertEquals("That trace is for a different app than the one recorded.", RecordImportErrors.describe(ImportKind.TRACE, "Trace target differs from selected app"))
    }

    @Test fun `the notice names the source by its title`() {
        assertEquals(
            "Mapping file was not added. That is not an R8 or ProGuard mapping file (text of up to 8 MiB with at least one class line).",
            RecordImportErrors.notice(ImportKind.MAPPING, null),
        )
    }
}
