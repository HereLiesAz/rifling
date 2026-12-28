package com.azzahid.jezail.core.services

import com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession

/**
 * What a recording loop needs from its surroundings, as plain operations so the loop can be driven by a fake in a JVM
 * test. The recorder supplies the real implementation (package manager, notification state, clock, session flow).
 */
internal interface SamplingEnvironment {
    /** True while this loop's generation is current and its session has not been stopped. */
    fun active(): Boolean
    fun notificationAvailable(): Boolean
    /** True when UI observation was requested and the accessibility connection is gone. */
    fun uiObservationLost(): Boolean
    /** True when the target's installed identity no longer matches the one the session started with. */
    fun targetChanged(): Boolean
    /** Process snapshot for the target, or null when the query failed or the target changed. Blocking work belongs here. */
    suspend fun queryProcesses(): DiagnosticProcessSnapshot?
    /** Monotonic milliseconds. */
    fun now(): Long
    fun record(sample: DiagnosticSample)
    /** Optional per-sample work (log collection) after a sample was recorded. */
    suspend fun afterSample(processes: DiagnosticProcessSnapshot?)
    fun say(message: String)
    suspend fun pause(millis: Long)
}

/** Why a [SamplingLoop] returned, for tests and for the recorder's own bookkeeping. */
internal enum class SamplingEnd { SESSION_ENDED, NOTIFICATION_LOST, UI_OBSERVATION_LOST, TARGET_CHANGED }

/**
 * The process-accounting recording loop: one sample about a second, stopping the moment a prerequisite is lost.
 * It never decides the session's fate itself: the recorder marks the session stopped when this returns or is cancelled.
 */
internal class SamplingLoop(
    private val packageName: String,
    private val startedAt: Long,
    private val env: SamplingEnvironment,
    private val intervalMillis: Long = 1000,
) {
    suspend fun run(): SamplingEnd {
        while (env.active()) {
            if (!env.notificationAvailable()) {
                env.say("Recording stopped: notifications unavailable.")
                return SamplingEnd.NOTIFICATION_LOST
            }
            if (env.uiObservationLost()) {
                env.say("Recording stopped: UI observation unavailable.")
                return SamplingEnd.UI_OBSERVATION_LOST
            }
            val queryStarted = env.now()
            val processes = env.queryProcesses()
            if (!env.active()) return SamplingEnd.SESSION_ENDED
            if (env.targetChanged()) {
                env.say("Recording stopped: installed target changed or became unavailable.")
                return SamplingEnd.TARGET_CHANGED
            }
            env.record(
                DiagnosticSample(
                    env.now() - startedAt,
                    DiagnosticSession.classify(packageName, processes?.processes?.map { it.name }?.toSet()),
                    env.now() - queryStarted,
                    processSnapshot = processes
                )
            )
            // Stop can race with record(); do not launch optional capture work after the generation was invalidated.
            if (!env.active()) return SamplingEnd.SESSION_ENDED
            env.afterSample(processes)
            if (env.active()) env.pause(intervalMillis)
        }
        return SamplingEnd.SESSION_ENDED
    }
}
