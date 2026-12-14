package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot
import com.azzahid.jezail.core.data.models.DiagnosticProcessChanges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticProcessSnapshotTest {
    private val header = "PID UID VSZ TCNT TIME NAME"
    private fun parse(vararg rows: String) =
        DiagnosticProcessSnapshot.parse(listOf(header, *rows), "example.app", 10042)

    @Test fun selectsOnlyExactPackageAndUidAndKeepsAccountingFields() {
        val result = parse(
            "9 10042 4096 2 00:01:02 example.app:worker",
            "7 10042 8192 4 00:00:03 example.app",
            "8 10042 9999 1 00:00:00 example.app2",
            "10 110042 9999 1 00:00:00 example.app"
        )
        assertEquals(2, result.totalCount)
        assertEquals(listOf(7, 9), result.processes.map { it.pid })
        assertEquals(8192L, result.processes.first().virtualMemoryKiB)
        assertEquals(4, result.processes.first().threadCount)
        assertEquals("00:00:03", result.processes.first().cpuTime)
    }

    @Test fun unavailableNumbersAreNotZero() {
        val result = parse("7 10042 - - - example.app").processes.single()
        assertNull(result.virtualMemoryKiB)
        assertNull(result.threadCount)
        assertNull(result.cpuTime)
    }

    @Test fun observedChangesDoNotBridgeMissingOrTruncatedSamples() {
        val before = parse("7 10042 12 1 00:00:01 example.app")
        val after = parse("9 10042 12 1 00:00:01 example.app:worker")
        val changes = DiagnosticProcessChanges.between(before, after)!!
        assertEquals(listOf(9), changes.appeared)
        assertEquals(listOf(7), changes.disappeared)
        assertNull(DiagnosticProcessChanges.between(null, after))
        assertNull(DiagnosticProcessChanges.between(before, null))
        val large = parse(*Array(65) { "${it + 1} 10042 12 1 00:00:00 example.app" })
        assertEquals(65, large.totalCount)
        assertEquals(64, large.processes.size)
        assertTrue(large.truncated)
        assertNull(DiagnosticProcessChanges.between(large, after))
    }

    @Test(expected = IllegalArgumentException::class)
    fun malformedTableIsNotAnEmptyObservation() {
        DiagnosticProcessSnapshot.parse(listOf("PID NAME"), "example.app", 10042)
    }
}
