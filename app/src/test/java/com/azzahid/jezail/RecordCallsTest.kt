package com.azzahid.jezail

import com.azzahid.jezail.RecordFixtures.app
import com.azzahid.jezail.core.data.models.CallEntry
import com.azzahid.jezail.core.data.models.CallKind
import com.azzahid.jezail.core.data.models.CaptureConfig
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.ui.app.RecordInputs
import com.azzahid.jezail.ui.app.RecordUiMapper
import com.azzahid.jezail.ui.app.record.RecordCommands
import com.azzahid.jezail.ui.app.record.RecordEvidence
import com.azzahid.jezail.ui.app.record.StartPlan
import com.azzahid.jezail.ui.app.record.TogglePlan
import com.azzahid.jezail.ui.model.InjectorUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Call capture on the Record screen: what is typed, what a recording is started with, and what the review says. */
class RecordCallsTest {
    private val debuggable = app("debug.app", "Debug App", DiagnosticBuildKind.DEBUGGABLE)
    private val apps = listOf(debuggable)

    private fun start(calls: Boolean, targets: String = "", network: Boolean = true, root: Boolean = true, injector: Boolean = true) =
        RecordCommands.planStart(
            apps, "debug.app", captureUi = false, captureLogcat = false, accessibilityConnected = false, rootGranted = root,
            captureCalls = calls, callTargets = targets, callNetwork = network, injectorReady = injector,
        )

    @Test fun `names are split on commas, spaces and new lines and repeated ones are dropped`() {
        val config = RecordCommands.callConfig("a.B, c.D!m\n e.F!*,a.B", network = false)
        assertEquals(listOf("a.B", "c.D!m", "e.F!*"), config.javaMethods)
        assertEquals(false, config.network)
        assertEquals(emptyList<String>(), RecordCommands.callConfig("  ", true).javaMethods)
    }

    @Test fun `a recording without call capture carries none`() {
        assertEquals(StartPlan.Start("debug.app", false, false, null), start(calls = false))
    }

    @Test fun `call capture starts with the typed configuration`() {
        val plan = start(calls = true, targets = "a.B!c", network = false) as StartPlan.Start
        assertEquals(CaptureConfig(javaMethods = listOf("a.B!c"), network = false), plan.captureCalls)
    }

    @Test fun `without root call capture is dropped, as the other opt-ins are`() {
        assertNull((start(calls = true, root = false) as StartPlan.Start).captureCalls)
    }

    @Test fun `an unusable target is refused before the recorder is asked`() {
        val plan = start(calls = true, targets = "a;b") as StartPlan.Refuse
        assertTrue(plan.notice.text, "not a class" in plan.notice.text)
    }

    @Test fun `nothing to watch is refused`() {
        val plan = start(calls = true, targets = "", network = false) as StartPlan.Refuse
        assertTrue(plan.notice.text, "Choose something" in plan.notice.text)
    }

    @Test fun `a missing injector is refused with the way forward`() {
        val plan = start(calls = true, injector = false) as StartPlan.Refuse
        assertTrue(plan.notice.text, "Install the Frida injector" in plan.notice.text)
    }

    @Test fun `switching call capture on needs root, switching it off never does`() {
        assertEquals(TogglePlan.Apply(true), RecordCommands.planCalls(true, rootGranted = true))
        assertEquals(TogglePlan.Apply(false), RecordCommands.planCalls(false, rootGranted = false))
        assertTrue(RecordCommands.planCalls(true, rootGranted = false) is TogglePlan.Refuse)
    }

    @Test fun `the screen shows call capture as on only with root and carries the typed text`() {
        val inputs = RecordInputs(
            apps = apps, restoring = false, rootGranted = true, selectedPackage = "debug.app",
            captureCalls = true, callTargets = "a.B", callNetwork = false, injector = InjectorUi.Missing,
        )
        val calls = RecordUiMapper.map(inputs, emptyList()).options.calls
        assertTrue(calls.on)
        assertEquals("a.B", calls.targets)
        assertEquals(false, calls.network)
        assertEquals(InjectorUi.Missing, calls.injector)
        assertNull(calls.problem)
        assertEquals(false, RecordUiMapper.map(inputs.copy(rootGranted = false), emptyList()).options.calls.on)
        assertTrue(RecordUiMapper.map(inputs.copy(callTargets = "a;b"), emptyList()).options.calls.problem!!.contains("not a class"))
    }

    @Test fun `the review counts calls by kind and keeps their text out`() {
        val session = DiagnosticSession(
            "debug.app", 1L, stopped = true,
            calls = listOf(
                CallEntry(1, CallKind.NET, "connect 10.0.0.1:443"), CallEntry(2, CallKind.NET, "connect 10.0.0.2:443"),
                CallEntry(3, CallKind.JAVA, "a.B.c(secret)"),
            ),
            callsDropped = 5, callNotes = listOf("capture ready, 4 hooks"),
        )
        val section = RecordEvidence.sections(session).first { it.id == "calls" }
        val text = section.toString()
        assertTrue(text, "connections · 2" in text && "Java methods · 1" in text && "5 more were dropped" in text && "capture ready, 4 hooks" in text)
        assertTrue(text, "secret" !in text && "10.0.0.1" !in text)
        assertNull(RecordEvidence.sections(DiagnosticSession("debug.app", 1L, stopped = true)).firstOrNull { it.id == "calls" })
    }
}
