package com.azzahid.jezail.core.services

/** Explicit owner lifecycle shared by the foreground service and the recorder's sampling coroutine. */
internal enum class RecorderPhase {
    IDLE, RESTORING, RESTORE_FAILED, START_REQUESTED, SERVICE_PROMOTED, RECORDING, STOPPED
}

/**
 * Android-free transition authority for start, foreground promotion, sampling, stop and process recovery.
 * A generation token makes a cancelled sampler stale before its finally block can publish another checkpoint.
 */
internal class RecorderLifecycle {
    var phase: RecorderPhase = RecorderPhase.IDLE
        private set
    var generation: Long = 0L
        private set

    fun beginRestore(): Boolean {
        if (phase != RecorderPhase.IDLE && phase != RecorderPhase.RESTORE_FAILED) return false
        phase = RecorderPhase.RESTORING
        return true
    }

    fun completeRestore(hasCheckpoint: Boolean) {
        check(phase == RecorderPhase.RESTORING)
        phase = if (hasCheckpoint) RecorderPhase.STOPPED else RecorderPhase.IDLE
    }

    fun failRestore() {
        check(phase == RecorderPhase.RESTORING)
        phase = RecorderPhase.RESTORE_FAILED
    }

    fun requestStart(): Boolean {
        if (phase != RecorderPhase.IDLE && phase != RecorderPhase.STOPPED) return false
        generation++
        phase = RecorderPhase.START_REQUESTED
        return true
    }

    /** Called only after Android has successfully promoted the service to foreground. */
    fun servicePromoted(): Boolean {
        if (phase != RecorderPhase.START_REQUESTED) return false
        phase = RecorderPhase.SERVICE_PROMOTED
        return true
    }

    fun beginRecording(): Long? {
        if (phase != RecorderPhase.SERVICE_PROMOTED) return null
        phase = RecorderPhase.RECORDING
        return generation
    }

    fun cancelStart() {
        if (phase == RecorderPhase.START_REQUESTED || phase == RecorderPhase.SERVICE_PROMOTED) {
            generation++
            phase = RecorderPhase.IDLE
        }
    }

    /** Invalidate the sampler synchronously before its cancellation/finally path can run. */
    fun stop(): Boolean {
        if (phase != RecorderPhase.RECORDING) return false
        generation++
        phase = RecorderPhase.STOPPED
        return true
    }

    /** Natural sampler completion is accepted only for the current, still-recording generation. */
    fun samplingFinished(token: Long): Boolean {
        if (phase != RecorderPhase.RECORDING || generation != token) return false
        phase = RecorderPhase.STOPPED
        return true
    }

    fun isRecording(token: Long): Boolean = phase == RecorderPhase.RECORDING && generation == token

    /** Service destruction is equivalent to an explicit stop or cancellation of a pending start. */
    fun serviceDestroyed() {
        if (!stop()) cancelStart()
    }
}
