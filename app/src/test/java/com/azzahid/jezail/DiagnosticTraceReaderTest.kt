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

    @Test fun acceptsOrderedVersionThreeStacks() {
        val report = read("""
            {"category":"JAVA_KOTLIN","siteId":7,"elapsedNanos":10,"outcome":"FAILURE",
             "entryStack":{"frames":[{"symbol":"example.Caller.run","lineNumber":42},{"symbol":"example.Main.<init>"}],"truncated":false},
             "exceptionStack":{"frames":[{"symbol":"example.Work.fail","lineNumber":17}],"truncated":true}}
        """.trimIndent(), schema = 3)
        val event = report.events.single()
        assertEquals(listOf("example.Caller.run", "example.Main.<init>"), event.entryStack!!.frames.map { it.symbol })
        assertEquals(42, event.entryStack!!.frames.first().lineNumber)
        assertNull(event.entryStack!!.frames.last().lineNumber)
        assertEquals(false, event.entryStack!!.truncated)
        assertEquals("example.Work.fail", event.exceptionStack!!.frames.single().symbol)
        assertEquals(true, event.exceptionStack!!.truncated)
    }

    @Test fun rejectsUnsupportedStackVersionsPayloadsAndFailureClaims() {
        val stack = """{"frames":[{"symbol":"example.Main.run"}],"truncated":false}"""
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"entryStack":$stack}""", schema = 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"outcome":"SUCCESS","exceptionStack":$stack}""", schema = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"entryStack":{"frames":[{"symbol":"example.Main.run","fileName":"private/path"}],"truncated":false}}""", schema = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"JAVA_KOTLIN","siteId":1,"elapsedNanos":0,"entryStack":{"frames":[{"symbol":"not a symbol"}],"truncated":false}}""", schema = 3)
        }
    }

    @Test fun rejectsExcessStackDepthAndReportFrameBudget() {
        val frame = """{"symbol":"example.Main.run"}"""
        fun row(depth: Int): String {
            val frames = List(depth) { frame }.joinToString(",")
            return """{"category":"CALL_STACK","siteId":1,"elapsedNanos":0,"entryStack":{"frames":[$frames],"truncated":false}}"""
        }
        assertThrows(IllegalArgumentException::class.java) { read(row(33), schema = 3) }
        assertThrows(IllegalArgumentException::class.java) {
            read(List(33) { row(32) }.joinToString(","), schema = 3)
        }
    }

    @Test fun acceptsMixedSampleStackWithBuildFingerprint() {
        val hash = "a".repeat(64)
        val report = DiagnosticTraceReader.read("""
            {"schemaVersion":4,"packageName":"example.app","startedAtEpochMillis":123,
             "artifactSha256":"$hash","events":[{"category":"CALL_STACK","siteId":0,"elapsedNanos":10,
             "sampleStack":{"frames":[{"symbol":"example.Main.run"},
             {"kind":"NATIVE","nativeLocation":{"library":"lib/arm64-v8a/libsample.so","elfVirtualAddress":4100}},
             {"kind":"FLUTTER_AOT","nativeLocation":{"library":"lib/arm64-v8a/libapp.so","elfVirtualAddress":8192}}],
             "truncated":false}}]}
        """.trimIndent().byteInputStream(), "example.app")
        assertEquals(hash, report.artifactSha256)
        val frames = report.events.single().sampleStack!!.frames
        assertEquals("example.Main.run", frames[0].symbol)
        assertEquals(4100L, frames[1].nativeLocation!!.elfVirtualAddress)
        assertEquals("FLUTTER_AOT", frames[2].kind!!.name)
        assertNull(frames[2].symbol)
    }

    @Test fun rejectsNativeFramesWithoutFingerprintAndSampleStackInWrongCategory() {
        val frame = """{"kind":"NATIVE","nativeLocation":{"library":"lib/arm64-v8a/libsample.so","elfVirtualAddress":1}}"""
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"CALL_STACK","siteId":0,"elapsedNanos":0,"sampleStack":{"frames":[$frame],"truncated":false}}""", schema = 4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"FILE","siteId":0,"elapsedNanos":0,"sampleStack":{"frames":[],"truncated":false}}""", schema = 4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""{"category":"CALL_STACK","siteId":0,"elapsedNanos":0,"sampleStack":{"frames":[],"truncated":false}}""", schema = 3)
        }
    }

    @Test fun rejectsNonArchiveNativePathsAndUnnormalizedLocationFields() {
        val hash = "a".repeat(64)
        fun parse(location: String) = DiagnosticTraceReader.read("""
            {"schemaVersion":4,"packageName":"example.app","startedAtEpochMillis":123,
             "artifactSha256":"$hash","events":[{"category":"CALL_STACK","siteId":0,"elapsedNanos":0,
             "sampleStack":{"frames":[{"kind":"NATIVE","nativeLocation":$location}],"truncated":false}}]}
        """.trimIndent().byteInputStream(), "example.app")
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"library":"/proc/example/maps","elfVirtualAddress":0}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"library":"lib/arm64-v8a/libsample.so","runtimePc":0}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"library":"lib/arm64-v8a/libsample.so","elfVirtualAddress":-1}""")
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
