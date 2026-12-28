package com.azzahid.jezail

import com.azzahid.jezail.core.services.RecorderLifecycle
import com.azzahid.jezail.core.services.RecorderPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the same transition authority used by DiagnosticRecorder and DiagnosticRecordingService. */
class RecorderLifecycleTest {
    @Test fun `start requires foreground promotion before recording`() {
        val lifecycle = RecorderLifecycle()
        assertTrue(lifecycle.requestStart())
        assertEquals(RecorderPhase.START_REQUESTED, lifecycle.phase)
        assertNull(lifecycle.beginRecording())
        assertTrue(lifecycle.servicePromoted())
        val token = lifecycle.beginRecording()
        assertEquals(RecorderPhase.RECORDING, lifecycle.phase)
        assertEquals(lifecycle.generation, token)
    }

    @Test fun `duplicate starts and duplicate promotion are refused`() {
        val lifecycle = RecorderLifecycle()
        assertTrue(lifecycle.requestStart())
        assertFalse(lifecycle.requestStart())
        assertTrue(lifecycle.servicePromoted())
        assertFalse(lifecycle.servicePromoted())
        assertFalse(lifecycle.requestStart())
    }

    @Test fun `explicit stop invalidates the sampler before its completion callback`() {
        val lifecycle = RecorderLifecycle()
        lifecycle.requestStart()
        lifecycle.servicePromoted()
        val token = lifecycle.beginRecording()!!
        assertTrue(lifecycle.stop())
        assertEquals(RecorderPhase.STOPPED, lifecycle.phase)
        assertFalse(lifecycle.isRecording(token))
        assertFalse(lifecycle.samplingFinished(token))
        assertFalse(lifecycle.stop())
    }

    @Test fun `natural completion stops only the current generation`() {
        val lifecycle = RecorderLifecycle()
        lifecycle.requestStart()
        lifecycle.servicePromoted()
        val token = lifecycle.beginRecording()!!
        assertTrue(lifecycle.samplingFinished(token))
        assertEquals(RecorderPhase.STOPPED, lifecycle.phase)
        assertFalse(lifecycle.samplingFinished(token))
    }

    @Test fun `service destruction cancels a pending start or stops a recording`() {
        val pending = RecorderLifecycle()
        pending.requestStart()
        pending.servicePromoted()
        pending.serviceDestroyed()
        assertEquals(RecorderPhase.IDLE, pending.phase)
        assertFalse(pending.beginRecording() != null)

        val active = RecorderLifecycle()
        active.requestStart()
        active.servicePromoted()
        val token = active.beginRecording()!!
        active.serviceDestroyed()
        assertEquals(RecorderPhase.STOPPED, active.phase)
        assertFalse(active.isRecording(token))
    }

    @Test fun `restore can recover an interrupted session and a failed read can be retried`() {
        val recovered = RecorderLifecycle()
        assertTrue(recovered.beginRestore())
        assertEquals(RecorderPhase.RESTORING, recovered.phase)
        assertFalse(recovered.requestStart())
        recovered.completeRestore(hasCheckpoint = true)
        assertEquals(RecorderPhase.STOPPED, recovered.phase)

        val retry = RecorderLifecycle()
        assertTrue(retry.beginRestore())
        retry.failRestore()
        assertEquals(RecorderPhase.RESTORE_FAILED, retry.phase)
        assertTrue(retry.beginRestore())
        retry.completeRestore(hasCheckpoint = false)
        assertEquals(RecorderPhase.IDLE, retry.phase)
    }

    @Test fun `empty restore returns to idle and restore cannot overlap itself`() {
        val lifecycle = RecorderLifecycle()
        assertTrue(lifecycle.beginRestore())
        assertFalse(lifecycle.beginRestore())
        lifecycle.completeRestore(hasCheckpoint = false)
        assertEquals(RecorderPhase.IDLE, lifecycle.phase)
        assertTrue(lifecycle.requestStart())
    }
}
