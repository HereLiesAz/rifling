package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DiagnosticCorrelationGroup
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticSymbolAnalysis
import com.azzahid.jezail.core.data.models.DiagnosticTraceReader
import com.azzahid.jezail.core.data.models.TraceCategory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** D6 / P2.3 / P2.4: trace schema version 5 adds opt-in value digests and app-assigned correlation identifiers. */
class DiagnosticTraceV5Test {

    private fun read(json: String) = DiagnosticTraceReader.read(json.byteInputStream(), "example.app")

    private fun doc(schema: Int = 5, valuesObserved: Boolean? = null, vararg events: String): String {
        val marker = valuesObserved?.let { ",\"valuesObserved\":$it" } ?: ""
        return """{"schemaVersion":$schema,"packageName":"example.app","startedAtEpochMillis":10100,"startedAtElapsedRealtimeMillis":1100$marker,"events":[${events.joinToString(",")}]}"""
    }

    private fun event(extra: String = "", category: String = "JAVA_KOTLIN", nanos: Long = 0, duration: Long = 10) =
        """{"category":"$category","siteId":1,"elapsedNanos":$nanos,"durationNanos":$duration$extra}"""

    private val d1 = "0123456789abcdef"
    private val d2 = "fedcba9876543210"

    @Test
    fun `a version 5 report with digests and correlation ids is read`() {
        val r = read(
            doc(
                valuesObserved = true,
                events = arrayOf(event(""","argumentCount":2,"argumentDigests":["$d1","$d2"],"returnDigest":"$d1","resultKind":"TEXT","correlationId":7"""))
            )
        )
        assertEquals(5, r.schemaVersion)
        assertTrue(r.valuesObserved)
        val e = r.events.single()
        assertEquals(7, e.correlationId)
        assertEquals(listOf(d1, d2), e.argumentDigests)
        assertEquals(d1, e.returnDigest)
    }

    @Test
    fun `a version 5 report with only correlation ids needs no opt-in marker`() {
        val r = read(doc(events = arrayOf(event(""","correlationId":3"""))))
        assertEquals(false, r.valuesObserved)
        assertEquals(3, r.events.single().correlationId)
        assertNull(r.events.single().argumentDigests)
    }

    @Test
    fun `digests are refused without the opt-in marker`() {
        assertThrows(IllegalArgumentException::class.java) {
            read(doc(events = arrayOf(event(""","argumentCount":1,"argumentDigests":["$d1"]"""))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            read(doc(valuesObserved = false, events = arrayOf(event(""","resultKind":"TEXT","returnDigest":"$d1""""))))
        }
    }

    @Test
    fun `version 5 fields are refused in older versions`() {
        assertThrows(IllegalArgumentException::class.java) { read(doc(schema = 4, events = arrayOf(event(""","correlationId":1""")))) }
        assertThrows(IllegalArgumentException::class.java) { read(doc(schema = 3, valuesObserved = true, events = arrayOf(event()))) }
        assertThrows(IllegalArgumentException::class.java) { read(doc(schema = 6, events = arrayOf(event()))) }
    }

    @Test
    fun `malformed digests are refused`() {
        listOf(
            ""","argumentCount":1,"argumentDigests":["XYZ"]""",
            ""","argumentCount":1,"argumentDigests":["0123456789ABCDEF"]""",
            ""","argumentCount":1,"argumentDigests":["0123456789abcde"]""",
            ""","argumentCount":2,"argumentDigests":["$d1"]""",
            ""","argumentDigests":${List(17) { "\"$d1\"" }.joinToString(prefix = "[", postfix = "]")}""",
            ""","argumentCount":1,"argumentDigests":[1]""",
            ""","resultKind":"VOID","returnDigest":"$d1"""",
            ""","returnDigest":"$d1"""",
            ""","resultKind":"TEXT","returnDigest":"short"""",
            ""","correlationId":-1""",
        ).forEach { extra ->
            assertThrows("should refuse $extra", IllegalArgumentException::class.java) {
                read(doc(valuesObserved = true, events = arrayOf(event(extra))))
            }
        }
    }

    @Test
    fun `earlier versions still read unchanged`() {
        listOf(1, 2, 3, 4).forEach { v ->
            val json = """{"schemaVersion":$v,"packageName":"example.app","startedAtEpochMillis":10100,"events":[{"category":"NETWORK","siteId":1,"elapsedNanos":0,"httpStatus":200}]}"""
            assertEquals(v, read(json).schemaVersion)
        }
    }

    private val grouped = read(
        doc(
            events = arrayOf(
                event(""","correlationId":9""", nanos = 100, duration = 50),
                event("", nanos = 120, duration = 5),
                event(""","correlationId":9""", category = "NETWORK", nanos = 300, duration = 100),
                event(""","correlationId":4""", nanos = 500, duration = 10),
            )
        )
    )

    @Test
    fun `events sharing an identifier are grouped, in identifier order, with category and span`() {
        val session = DiagnosticSession("example.app", 10000L, stopped = true, traceReport = grouped, startedAtElapsedRealtimeMillis = 1000L)
        val groups = DiagnosticSymbolAnalysis.analyze(session)!!.correlationGroups
        assertEquals(
            listOf(
                DiagnosticCorrelationGroup(4, listOf(3), listOf(TraceCategory.JAVA_KOTLIN), 10),
                DiagnosticCorrelationGroup(9, listOf(0, 2), listOf(TraceCategory.JAVA_KOTLIN, TraceCategory.NETWORK), 300),
            ),
            groups
        )
    }

    @Test
    fun `a report without identifiers has no groups`() {
        val plain = read(doc(events = arrayOf(event())))
        val session = DiagnosticSession("example.app", 10000L, stopped = true, traceReport = plain, startedAtElapsedRealtimeMillis = 1000L)
        assertTrue(DiagnosticSymbolAnalysis.analyze(session)!!.correlationGroups.isEmpty())
    }

    @Test
    fun `mcp exposes the correlation groups`() = runBlocking {
        val session = DiagnosticSession("example.app", 10000L, stopped = true, traceReport = grouped, startedAtElapsedRealtimeMillis = 1000L)
        val page = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:10000:1000","section":"correlation_groups"}}}"""
        ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals(2, page["total"]!!.jsonPrimitive.int)
    }
}
