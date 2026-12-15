package com.azzahid.jezail

import com.azzahid.jezail.core.data.DiagnosticCheckpoint
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1.7 c: a recording cut short by a process restart comes back stopped and interrupted, never resumed or exported. */
class CheckpointRecoveryTest {
    private val samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING), DiagnosticSample(1000, ProcessObservation.NOT_OBSERVED))

    @Test fun `an unfinished recording is recovered as stopped and interrupted with its evidence intact`() {
        val checkpoint = DiagnosticCheckpoint(session = DiagnosticSession("example.app", 1L, samples = samples, stopped = false), exported = true)
        val recovered = checkpoint.recovered()
        assertTrue(recovered.session.stopped)
        assertTrue(recovered.session.interrupted)
        assertEquals(samples, recovered.session.samples)
        assertFalse("an interrupted session was never exported", recovered.exported)
    }

    @Test fun `a completed session is returned unchanged including its exported flag`() {
        for (exported in listOf(false, true)) {
            val checkpoint = DiagnosticCheckpoint(session = DiagnosticSession("example.app", 1L, samples = samples, stopped = true), exported = exported)
            assertSame(checkpoint, checkpoint.recovered())
            assertFalse(checkpoint.recovered().session.interrupted)
        }
    }

    @Test fun `recovery is idempotent`() {
        val once = DiagnosticCheckpoint(session = DiagnosticSession("example.app", 1L, stopped = false), exported = false).recovered()
        assertSame(once, once.recovered())
    }
}
