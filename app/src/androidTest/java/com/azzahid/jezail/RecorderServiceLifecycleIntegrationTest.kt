package com.azzahid.jezail

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azzahid.jezail.core.data.DiagnosticCheckpointStore
import com.azzahid.jezail.core.services.DiagnosticRecorder
import com.hereliesaz.rifling.trace.PassiveTrace
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Callable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the real foreground service, production sampler, AtomicFile checkpoint and trace document import.
 * The target is this debuggable instrumentation host; no root-only capture options are enabled.
 */
@RunWith(AndroidJUnit4::class)
class RecorderServiceLifecycleIntegrationTest {
    @Test
    fun foregroundRecordingStopsPersistsAndImportsProducerGeneratedV5Trace() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val application = context.applicationContext as android.app.Application
        val recorder = DiagnosticRecorder.get(application)
        val packageName = context.packageName
        val checkpointFile = File(context.noBackupFilesDir, "diagnostic-session.json")
        val traceFile = File.createTempFile("rifling-trace-v5-", ".json", context.cacheDir)
        var sessionWasInitiallyEmpty = false
        var startedSessionId: String? = null
        var activityScenario: ActivityScenario<MainActivity>? = null

        try {
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.uiAutomation.grantRuntimePermission(
                    packageName,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            }

            activityScenario = ActivityScenario.launch(MainActivity::class.java)
            withTimeout(30_000) { recorder.restoring.first { !it } }
            assertNull("CI fixture must start without a prior diagnostic session", recorder.session.value)
            sessionWasInitiallyEmpty = true
            instrumentation.runOnMainSync { recorder.refresh() }
            withTimeout(30_000) { recorder.apps.first { apps -> apps.any { it.app.packageName == packageName } } }

            instrumentation.runOnMainSync {
                recorder.start(packageName, captureUi = false)
            }
            val active = withTimeout(30_000) {
                recorder.session.first { session -> session != null && session.samples.isNotEmpty() }
            }
            startedSessionId = active!!.sessionId
            assertEquals(packageName, active.packageName)
            assertFalse(active.stopped)
            assertTrue(recorder.serviceActive.value)

            instrumentation.runOnMainSync { recorder.stop() }
            withTimeout(30_000) {
                while (recorder.session.value?.stopped != true ||
                    recorder.saving.value || recorder.serviceActive.value
                ) delay(50)
            }

            val stopped = requireNotNull(recorder.session.value)
            assertTrue(stopped.stopped)
            assertTrue(stopped.samples.isNotEmpty())
            val checkpoint = requireNotNull(DiagnosticCheckpointStore(checkpointFile).read())
            assertTrue(checkpoint.session.stopped)
            assertEquals(stopped.sessionId, checkpoint.session.sessionId)
            assertEquals(stopped.samples.size, checkpoint.session.samples.size)

            // Generate an authentic v5 document through the shipped producer, not a hand-written JSON approximation.
            val producer = PassiveTrace.start(context, false, true)
            val site = PassiveTrace.Site(PassiveTrace.Category.JAVA_KOTLIN, 91, "fixture.ImportV5.run")
            val privateArgument = "rifling-v5-private-argument"
            val privateReturn = "rifling-v5-private-return"
            val returned = producer.correlated(73) {
                producer.observeValues(site, arrayOf<Any?>(privateArgument), Callable { privateReturn })
            }
            assertEquals(privateReturn, returned)
            producer.stop()
            val bytes = ByteArrayOutputStream().also { producer.writeReport(it) }.toByteArray()
            val document = bytes.toString(Charsets.UTF_8.name())
            assertFalse(document.contains(privateArgument))
            assertFalse(document.contains(privateReturn))
            traceFile.writeBytes(bytes)

            instrumentation.runOnMainSync { recorder.importTrace(Uri.fromFile(traceFile)) }
            withTimeout(30_000) {
                while (recorder.importing.value || recorder.session.value?.traceReport == null) delay(50)
            }
            assertFalse("the producer-generated v5 document must import without failure", recorder.importFailed.value)
            val imported = requireNotNull(recorder.session.value?.traceReport)
            assertEquals(5, imported.schemaVersion)
            assertTrue(imported.valuesObserved)
            val event = imported.events.single()
            assertEquals(73, event.correlationId)
            assertEquals(1, event.argumentDigests!!.size)
            assertNotNull(event.returnDigest)
            assertTrue(event.argumentDigests.single().matches(Regex("[a-f0-9]{16}")))
            assertTrue(event.returnDigest!!.matches(Regex("[a-f0-9]{16}")))

            withTimeout(30_000) {
                while (recorder.saving.value) delay(50)
            }
            val persisted = requireNotNull(DiagnosticCheckpointStore(checkpointFile).read())
            assertEquals(5, persisted.session.traceReport?.schemaVersion)
            assertEquals(73, persisted.session.traceReport?.events?.single()?.correlationId)
        } finally {
            if (sessionWasInitiallyEmpty) {
                instrumentation.runOnMainSync {
                    val current = recorder.session.value
                    if ((current == null && recorder.serviceActive.value) ||
                        (current != null && (startedSessionId == null || current.sessionId == startedSessionId) && !current.stopped)
                    ) {
                        recorder.stop()
                    }
                }
                runCatching {
                    withTimeout(15_000) {
                        while (recorder.importing.value || recorder.saving.value ||
                            recorder.session.value?.stopped == false || recorder.serviceActive.value
                        ) delay(50)
                    }
                    val current = recorder.session.value
                    if (current != null && (startedSessionId == null || current.sessionId == startedSessionId)) {
                        instrumentation.runOnMainSync { recorder.discard() }
                        withTimeout(15_000) {
                            while (recorder.session.value?.sessionId == current.sessionId || recorder.saving.value) delay(50)
                        }
                    }
                }
            }
            activityScenario?.close()
            traceFile.delete()
        }
    }
}
