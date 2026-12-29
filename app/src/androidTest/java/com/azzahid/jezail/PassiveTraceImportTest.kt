package com.azzahid.jezail

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azzahid.jezail.core.data.models.DiagnosticTraceReader
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.core.data.models.TraceValueKind
import com.hereliesaz.rifling.trace.PassiveTrace
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Verify the actual Android producer's output is consumable by Rifling's existing reader. */
@RunWith(AndroidJUnit4::class)
class PassiveTraceImportTest {
    @Test fun optInStacksRoundTripThroughExistingReader() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val trace = PassiveTrace.start(context, true)
        val site = PassiveTrace.Site(PassiveTrace.Category.JAVA_KOTLIN, 1, "fixture.work")
        val failure = IllegalStateException("synthetic-private-exception")
        failure.stackTrace = arrayOf(StackTraceElement("fixture.Work", "fail", "private.kt", 7))
        try {
            trace.observe<Unit>(site, 0) { throw failure }
        } catch (seen: IllegalStateException) {
            assertEquals(failure, seen)
        }
        trace.stop()
        val output = ByteArrayOutputStream()
        trace.writeReport(output)
        val report = DiagnosticTraceReader.read(output.toByteArray().inputStream(), context.packageName)
        assertEquals(3, report.schemaVersion)
        val event = report.events.single()
        assertNotNull(event.entryStack)
        assertEquals("fixture.Work.fail", event.exceptionStack!!.frames.single().symbol)
        assertEquals(7, event.exceptionStack!!.frames.single().lineNumber)
        assertFalse(String(output.toByteArray(), Charsets.UTF_8).contains("synthetic-private-exception"))
        assertFalse(String(output.toByteArray(), Charsets.UTF_8).contains("private.kt"))
    }

    @Test fun debugProducerRoundTripsThroughExistingReader() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val trace = PassiveTrace.start(context)
        val outer = PassiveTrace.Site(PassiveTrace.Category.JAVA_KOTLIN, 7, "fixture.outer")
        val inner = PassiveTrace.Site(PassiveTrace.Category.FILE, 8, "fixture.inner")
        val returned = trace.observe(outer, 1) {
            trace.observe(inner, 0) { "synthetic-private-value" }
        }
        trace.stop()
        val output = ByteArrayOutputStream()
        trace.writeReport(output)
        val report = DiagnosticTraceReader.read(output.toByteArray().inputStream(), context.packageName)
        assertEquals("synthetic-private-value", returned)
        assertFalse(String(output.toByteArray(), Charsets.UTF_8).contains(returned))
        assertEquals(2, report.schemaVersion)
        assertNotNull(report.startedAtElapsedRealtimeMillis)
        assertEquals(2, report.events.size)
        assertEquals(TraceCategory.FILE, report.events[1].category)
        assertEquals(0, report.events[1].parentEventIndex)
        assertEquals(TraceValueKind.TEXT, report.events[1].resultKind)
    }
}
