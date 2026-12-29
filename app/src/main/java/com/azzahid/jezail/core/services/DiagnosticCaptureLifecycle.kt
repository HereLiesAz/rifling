package com.azzahid.jezail.core.services

import com.azzahid.jezail.core.data.models.LogcatCollector
import com.azzahid.jezail.features.managers.FridaCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Owns the optional capture resources for one recorder session. The sampling backend supplies observations; this
 * boundary owns the lifetime of Frida, Simpleperf and the bounded Logcat accumulator so teardown cannot be split
 * across unrelated recorder branches.
 */
internal class DiagnosticCaptureLifecycle(private val scope: CoroutineScope) {
    private var simpleperfJob: Job? = null
    private var fridaStopJob: Job? = null
    private var fridaCapture: FridaCapture? = null
    private var logcat: LogcatCollector? = null

    fun begin(logcatCollector: LogcatCollector?, capture: FridaCapture?) {
        stopSimpleperf()
        logcat = null
        val previous = takeCapture()
        if (previous != null && previous !== capture) stopCapture(previous)
        logcat = logcatCollector
        fridaCapture = capture
    }

    fun trackSimpleperf(job: Job) {
        simpleperfJob?.cancel()
        simpleperfJob = job
    }

    fun capture(): FridaCapture? = fridaCapture

    /** Transfers ownership to the recorder's final-call snapshot, which then stops the capture asynchronously. */
    fun takeCapture(): FridaCapture? = fridaCapture.also { fridaCapture = null }

    fun logcatCollector(): LogcatCollector? = logcat

    suspend fun awaitCaptureReady() {
        fridaStopJob?.join()
    }

    fun stopCapture(capture: FridaCapture) {
        fridaStopJob = scope.launch(Dispatchers.IO) { runCatching { capture.stop() } }
    }

    fun stopSimpleperf() {
        simpleperfJob?.cancel()
        simpleperfJob = null
    }

    fun stopAll() {
        stopSimpleperf()
        takeCapture()?.let(::stopCapture)
        logcat = null
    }
}
