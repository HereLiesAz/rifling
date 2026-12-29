package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.LogcatCollector
import com.azzahid.jezail.core.services.DiagnosticCaptureLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticCaptureLifecycleTest {
    @Test fun replacesAndStopsSimpleperfJobsAtLifecycleBoundaries() {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val lifecycle = DiagnosticCaptureLifecycle(scope)
        val first = Job()
        val second = Job()
        try {
            lifecycle.trackSimpleperf(first)
            lifecycle.trackSimpleperf(second)
            assertTrue(first.isCancelled)
            assertFalse(second.isCancelled)
            lifecycle.stopSimpleperf()
            assertTrue(second.isCancelled)
        } finally {
            scope.cancel()
        }
    }

    @Test fun stopAllClearsLogcatAndCancelsAnyOutstandingSimpleperfJob() {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val lifecycle = DiagnosticCaptureLifecycle(scope)
        val collector = LogcatCollector(100)
        val simpleperf = Job()
        try {
            lifecycle.begin(collector, null)
            assertSame(collector, lifecycle.logcatCollector())
            lifecycle.trackSimpleperf(simpleperf)
            lifecycle.stopAll()
            assertTrue(simpleperf.isCancelled)
            assertNull(lifecycle.logcatCollector())
            assertNull(lifecycle.capture())
        } finally {
            scope.cancel()
        }
    }
}
