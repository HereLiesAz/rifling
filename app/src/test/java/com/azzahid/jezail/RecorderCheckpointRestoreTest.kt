package com.azzahid.jezail

import com.azzahid.jezail.core.data.DiagnosticCheckpoint
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.services.CheckpointRestoreOutcome
import com.azzahid.jezail.core.services.RecorderCheckpointRestore
import com.azzahid.jezail.core.services.RecorderLifecycle
import com.azzahid.jezail.core.services.RecorderPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderCheckpointRestoreTest {
    @Test fun `unfinished checkpoint is recovered stopped interrupted and unexported`() = runBlocking {
        val lifecycle = RecorderLifecycle()
        val original = DiagnosticCheckpoint(
            session = DiagnosticSession("example.app", 1L,
                samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING)), stopped = false),
            exported = true
        )
        var applied: DiagnosticCheckpoint? = null
        val outcome = RecorderCheckpointRestore.restore(lifecycle, { original }, { applied = it })
        assertEquals(CheckpointRestoreOutcome.RESTORED, outcome)
        assertTrue(applied!!.session.stopped)
        assertTrue(applied!!.session.interrupted)
        assertFalse(applied!!.exported)
        assertEquals(RecorderPhase.STOPPED, lifecycle.phase)
    }

    @Test fun `empty store returns to idle without applying a checkpoint`() = runBlocking {
        val lifecycle = RecorderLifecycle()
        var reads = 0
        var applied = false
        val outcome = RecorderCheckpointRestore.restore(lifecycle, { reads++; null }) { applied = true }
        assertEquals(CheckpointRestoreOutcome.EMPTY, outcome)
        assertEquals(1, reads)
        assertFalse(applied)
        assertEquals(RecorderPhase.IDLE, lifecycle.phase)
    }

    @Test fun `failed read preserves recovery state and allows retry`() = runBlocking {
        val lifecycle = RecorderLifecycle()
        var applied = false
        val failed = RecorderCheckpointRestore.restore(
            lifecycle, { throw IllegalStateException("corrupt checkpoint") }, { applied = true }
        )
        assertEquals(CheckpointRestoreOutcome.FAILED, failed)
        assertFalse(applied)
        assertEquals(RecorderPhase.RESTORE_FAILED, lifecycle.phase)
        assertEquals(CheckpointRestoreOutcome.EMPTY,
            RecorderCheckpointRestore.restore(lifecycle, { null }, { applied = true }))
        assertFalse(applied)
        assertEquals(RecorderPhase.IDLE, lifecycle.phase)
    }

    @Test fun `overlapping restore is refused before storage is read`() = runBlocking {
        val lifecycle = RecorderLifecycle()
        assertTrue(lifecycle.beginRestore())
        var reads = 0
        assertEquals(CheckpointRestoreOutcome.REFUSED,
            RecorderCheckpointRestore.restore(lifecycle, { reads++; null }, {}))
        assertEquals(0, reads)
        assertEquals(RecorderPhase.RESTORING, lifecycle.phase)
    }

    @Test fun `cancellation propagates and leaves a retryable lifecycle`() = runBlocking {
        val lifecycle = RecorderLifecycle()
        try {
            RecorderCheckpointRestore.restore(lifecycle, { throw CancellationException("cancelled") }, {})
            throw AssertionError("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertEquals(RecorderPhase.RESTORE_FAILED, lifecycle.phase)
        }
    }
}
