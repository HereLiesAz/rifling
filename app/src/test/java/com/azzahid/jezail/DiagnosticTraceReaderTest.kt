package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticTraceReader
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.core.data.models.TraceValueKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DiagnosticTraceReaderTest {
    private fun read(events: String, pkg: String = "example.app", schema: Int = 1) = DiagnosticTraceReader.read(
        """{"schemaVersion":$schema,"packageName":"$pkg","startedAtEpochMillis":123,"events":[$events]}"""
            .byteInputStream(), "example.app"
    )

    @Test fun acceptsTypedMetadata() {
        val report = read("""
            {"category":"JAVA_KOTLIN","siteId":4,"elapsedNanos":20,"argumentCount":2,"resultKind":"NUMBER"},
            {"category":"NETWORK","siteId":7,"elapsedNanos":30,"durationNanos":10,"httpStatus":204}
        """.trimIndent())
        assertEquals(2, report.events.size)
        assertEquals(TraceCategory.JAVA_KOTLIN, report.events[0].category)
        assertEquals(TraceValueKind.NUMBER, report.events[0].resultKind)
        assertNull(report.events[0].httpStatus)
        assertEquals(204, report.events[1].httpStatus)
        assertEquals(10L, report.events[1].durationNanos)
    }

    @Test fun acceptsExplicitVersionTwoRelationships() {
        val report = read("""
            {"category":"JAVA_KOTLIN","siteId":4,"elapsedNanos":20,"symbolName":"a.b"},
            {"category":"NETWORK","siteId":7,"elapsedNanos":30,"parentEventIndex":0}
        """.trimIndent(), schema = 2)
        assertEquals("a.b", report.events[0].symbolName)
        assertEquals(0, report.events[1].parentEventIndex)
    }

    @Test fun rejectsForwardLinksVersionOneExtensionsAndConflictingNames() {
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"parentEventIndex":0}""", schema = 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"symbolName":"a"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"symbolName":"a"},{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":1,"symbolName":"b"}""", schema = 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"symbolName":"a b"}""", schema = 2)
        }
    }

    @Test fun rejectsWrongApp() {
        assertThrows(IllegalArgumentException::class.java) { read("", "other.app") }
    }

    @Test fun rejectsRawValuesAndUnknownFields() {
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"arguments":["secret"]}""")
        }
    }

    @Test fun rejectsDuplicateFields() {
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"FILE","siteId":1,"siteId":2,"elapsedNanos":0}""")
        }
    }

    @Test fun rejectsInvalidTimingAndQuotedNumbers() {
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"NATIVE","siteId":1,"elapsedNanos":-1}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"FLUTTER","siteId":"1","elapsedNanos":0}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"LOG","siteId":1,"elapsedNanos":10},{"category":"LOG","siteId":2,"elapsedNanos":9}""")
        }
    }

    @Test fun rejectsOversizedDocumentsAndEventCounts() {
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticTraceReader.read(ByteArray(524289).inputStream(), "example.app")
        }
        val event = """{"category":"LOG","siteId":0,"elapsedNanos":0}"""
        assertThrows(IllegalArgumentException::class.java) {
            read(List(4097) { event }.joinToString(","))
        }
    }
}
