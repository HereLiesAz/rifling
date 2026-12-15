package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticRetrace
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticStack
import com.azzahid.jezail.core.data.models.DiagnosticStackFrame
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.MappingRetracer
import com.azzahid.jezail.core.data.models.RetracedFrame
import com.azzahid.jezail.core.data.models.StaticNameMapping
import com.azzahid.jezail.core.data.models.StaticNameMappingReader
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.core.data.models.TraceOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3.2: line-aware lookup in a supplied mapping, with every ambiguity kept and nothing guessed. */
class MappingRetracerTest {
    private val text = """
        # compiler: R8
        com.example.Checkout -> a.b:
            int total -> a
            1:5:void pay(int):10:14 -> c
            6:9:void validate():30 -> c
            10:12:void com.example.Util.inlined():40:42 -> c
            void helper() -> d
        com.example.Cart -> a.e:
            1:3:void add():7 -> c
    """.trimIndent()

    private val mapping: StaticNameMapping = StaticNameMappingReader.read(text.byteInputStream())

    @Test fun `method lines keep their class, names and both line ranges`() {
        val pay = mapping.methodLines!!.first { it.originalMethod == "pay" }
        assertEquals("a.b", pay.obfuscatedClass); assertEquals("c", pay.obfuscatedMethod)
        assertEquals("com.example.Checkout", pay.originalClass)
        assertEquals(listOf(1, 5, 10, 14), listOf(pay.obfStart, pay.obfEnd, pay.originalStart, pay.originalEnd))
        val inlined = mapping.methodLines!!.first { it.originalMethod == "inlined" }
        assertEquals("com.example.Util", inlined.originalClass)
        val helper = mapping.methodLines!!.first { it.originalMethod == "helper" }
        assertNull(helper.obfStart); assertNull(helper.originalStart)
        assertTrue("fields are not method lines", mapping.methodLines!!.none { it.originalMethod == "total" })
    }

    @Test fun `the name candidates are unchanged by the line parsing`() {
        assertTrue(mapping.originals("a.b").contains("com.example.Checkout"))
        assertTrue(mapping.originals("a.b.c").contains("com.example.Checkout.pay"))
    }

    @Test fun `a line inside a range maps to the same offset in the original range`() {
        assertEquals(listOf(RetracedFrame("com.example.Checkout", "pay", 10)), MappingRetracer.retrace(mapping, "a.b", "c", 1))
        assertEquals(listOf(RetracedFrame("com.example.Checkout", "pay", 12)), MappingRetracer.retrace(mapping, "a.b", "c", 3))
        assertEquals(listOf(RetracedFrame("com.example.Checkout", "pay", 14)), MappingRetracer.retrace(mapping, "a.b", "c", 5))
    }

    @Test fun `a range onto a single original line maps every line to it`() {
        assertEquals(listOf(RetracedFrame("com.example.Checkout", "validate", 30)), MappingRetracer.retrace(mapping, "a.b", "c", 8))
    }

    @Test fun `an inlined frame reports its own declaring class`() {
        assertEquals(listOf(RetracedFrame("com.example.Util", "inlined", 41)), MappingRetracer.retrace(mapping, "a.b", "c", 11))
    }

    @Test fun `a line outside every range maps to nothing instead of the nearest guess`() {
        assertTrue(MappingRetracer.retrace(mapping, "a.b", "c", 99).isEmpty())
        assertTrue(MappingRetracer.retrace(mapping, "a.b", "c", 0).isEmpty())
    }

    @Test fun `a method without ranges matches any line but invents no original line`() {
        assertEquals(listOf(RetracedFrame("com.example.Checkout", "helper", null)), MappingRetracer.retrace(mapping, "a.b", "d", 77))
    }

    @Test fun `without a line every entry for the method is a candidate and none has a line`() {
        val all = MappingRetracer.retrace(mapping, "a.b", "c", null)
        assertEquals(listOf("pay", "validate", "inlined"), all.map { it.methodName })
        assertTrue(all.all { it.line == null })
    }

    @Test fun `overlapping ranges keep every candidate in mapping order`() {
        val overlapping = StaticNameMappingReader.read("""
            com.example.A -> x.y:
                1:9:void first():5 -> m
                4:6:void second():20 -> m
        """.trimIndent().byteInputStream())
        assertEquals(listOf("first", "second"), MappingRetracer.retrace(overlapping, "x.y", "m", 5).map { it.methodName })
    }

    @Test fun `unknown classes and methods yield nothing, and a symbol needs a class part`() {
        assertTrue(MappingRetracer.retrace(mapping, "z.z", "c", 1).isEmpty())
        assertTrue(MappingRetracer.retrace(mapping, "a.b", "zzz", 1).isEmpty())
        assertTrue(MappingRetracer.retrace(mapping, "a.e", "d", 1).isEmpty())
        assertNull(MappingRetracer.retraceSymbol(mapping, "nodot", 1))
        assertNull(MappingRetracer.retraceSymbol(mapping, ".leading", 1))
        assertNull(MappingRetracer.retraceSymbol(mapping, "trailing.", 1))
        assertEquals(listOf(RetracedFrame("com.example.Cart", "add", 7)), MappingRetracer.retraceSymbol(mapping, "a.e.c", 2))
    }

    private fun report(vararg frames: DiagnosticStackFrame) = DiagnosticTraceReport(
        3, "example.app", 1000L,
        listOf(
            DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 1, 0, durationNanos = 5, outcome = TraceOutcome.FAILURE,
                entryStack = DiagnosticStack(frames.toList(), false)),
            DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 2, 10, durationNanos = 5, outcome = TraceOutcome.FAILURE,
                exceptionStack = DiagnosticStack(listOf(DiagnosticStackFrame("a.e.c", 2)), false)),
        ),
        startedAtElapsedRealtimeMillis = 100L
    )

    @Test fun `trace stack frames the mapping knows are retraced and the rest are left out`() {
        val rows = DiagnosticRetrace.of(
            report(DiagnosticStackFrame("a.b.c", 3), DiagnosticStackFrame("unknown.Thing.run", 4), DiagnosticStackFrame(null, null)),
            mapping
        )
        assertEquals(2, rows.size)
        assertEquals(Triple(0, "entry", 0), Triple(rows[0].eventIndex, rows[0].stack, rows[0].frameIndex))
        assertEquals(RetracedFrame("com.example.Checkout", "pay", 12), rows[0].originals.single())
        assertEquals(Triple(1, "exception", 0), Triple(rows[1].eventIndex, rows[1].stack, rows[1].frameIndex))
    }

    @Test fun `the export carries retraced frames only with both a mapping and a trace`() {
        val withBoth = DiagnosticSession("example.app", 1L, stopped = true, staticMapping = mapping,
            traceReport = report(DiagnosticStackFrame("a.b.c", 3)))
        assertEquals(2, DiagnosticExport.toJson(withBoth).getAsJsonArray("retracedFrames").size())
        assertNull(DiagnosticExport.toJson(withBoth.copy(staticMapping = null)).get("retracedFrames"))
        assertNull(DiagnosticExport.toJson(withBoth.copy(traceReport = null)).get("retracedFrames"))
    }
}
