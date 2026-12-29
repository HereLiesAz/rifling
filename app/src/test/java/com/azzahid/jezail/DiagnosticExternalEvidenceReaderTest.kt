package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticExternalEvidenceReader
import com.azzahid.jezail.core.data.models.ImportedDiagnosticEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DiagnosticExternalEvidenceReaderTest {
    private val pkg = "com.example.target"

    @Test fun readsBoundedAllocationAndContentionDocuments() {
        val allocation = """{"schema":"rifling-allocation-1","packageName":"$pkg","source":"perfetto","capturedAtEpochMillis":1000,"entries":[{"elapsedMillis":10,"className":"com.example.Node","allocationCount":12,"allocatedBytes":4096}]}"""
        val parsedAllocation = DiagnosticExternalEvidenceReader.read(allocation.toByteArray(), pkg) as ImportedDiagnosticEvidence.Allocation
        assertEquals(12L, parsedAllocation.value.entries.single().allocationCount)

        val contention = """{"schema":"rifling-contention-1","packageName":"$pkg","source":"simpleperf","capturedAtEpochMillis":1000,"entries":[{"elapsedMillis":20,"lockClass":"com.example.Lock","ownerThread":"main","waiterThread":"worker","durationNanos":5000}]}"""
        val parsedContention = DiagnosticExternalEvidenceReader.read(contention.toByteArray(), pkg) as ImportedDiagnosticEvidence.Contention
        assertEquals(5000L, parsedContention.value.entries.single().durationNanos)
    }

    @Test fun readsBoundedAnrStack() {
        val anr = """{"schema":"rifling-anr-1","packageName":"$pkg","source":"anr-traces","capturedAtEpochMillis":1000,"reason":"Input dispatch timeout","mainThread":"main","stack":["at com.example.Main.onCreate(Main.kt:12)"]}"""
        val parsed = DiagnosticExternalEvidenceReader.read(anr.toByteArray(), pkg) as ImportedDiagnosticEvidence.Anr
        assertEquals("main", parsed.value.mainThread)
        assertEquals(1, parsed.value.stack.size)
    }

    @Test fun rejectsWrongPackageUnknownFieldsAndUnboundedDocuments() {
        val wrongPackage = """{"schema":"rifling-allocation-1","packageName":"com.other","source":"perfetto","capturedAtEpochMillis":1,"entries":[{"elapsedMillis":1,"className":"A","allocationCount":1,"allocatedBytes":1}]}"""
        assertThrows(IllegalArgumentException::class.java) { DiagnosticExternalEvidenceReader.read(wrongPackage.toByteArray(), pkg) }
        val unknown = """{"schema":"rifling-allocation-1","packageName":"$pkg","source":"perfetto","capturedAtEpochMillis":1,"entries":[],"path":"/data/anr"}"""
        assertThrows(IllegalArgumentException::class.java) { DiagnosticExternalEvidenceReader.read(unknown.toByteArray(), pkg) }
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticExternalEvidenceReader.read(ByteArray(DiagnosticExternalEvidenceReader.MAX_BYTES + 1), pkg)
        }
    }

    @Test fun rejectsNegativeCountersAndUnknownSourceKinds() {
        val negative = """{"schema":"rifling-contention-1","packageName":"$pkg","source":"perfetto","capturedAtEpochMillis":1,"entries":[{"elapsedMillis":1,"lockClass":"A","ownerThread":null,"waiterThread":null,"durationNanos":-1}]}"""
        assertThrows(IllegalArgumentException::class.java) { DiagnosticExternalEvidenceReader.read(negative.toByteArray(), pkg) }
        val source = """{"schema":"rifling-anr-1","packageName":"$pkg","source":"unknown","capturedAtEpochMillis":1,"reason":"timeout","mainThread":"main","stack":["frame"]}"""
        assertThrows(IllegalArgumentException::class.java) { DiagnosticExternalEvidenceReader.read(source.toByteArray(), pkg) }
    }
}
