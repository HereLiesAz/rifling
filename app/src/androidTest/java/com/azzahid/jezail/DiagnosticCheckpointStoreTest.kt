package com.azzahid.jezail

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azzahid.jezail.core.data.DiagnosticCheckpoint
import com.azzahid.jezail.core.data.DiagnosticCheckpointStore
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Real AtomicFile round trips, independent of any target application's data. */
@RunWith(AndroidJUnit4::class)
class DiagnosticCheckpointStoreTest {
    private fun withStore(block: (File, DiagnosticCheckpointStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.noBackupFilesDir, "test-checkpoint-${UUID.randomUUID()}.json")
        try {
            block(file, DiagnosticCheckpointStore(file))
        } finally {
            file.delete()
            File(file.path + ".bak").delete()
            File(file.path + ".new").delete()
        }
    }

    @Test fun checkpointSurvivesASeparateStoreInstanceAndPreservesExportState() = withStore { file, store ->
        assertNull(store.read())
        val session = DiagnosticSession("example.app", 123L)
            .append(DiagnosticSample(5L, ProcessObservation.RUNNING))
            .copy(stopped = true)
        store.write(DiagnosticCheckpoint(session = session, exported = true))
        val recovered = DiagnosticCheckpointStore(file).read()!!
        assertEquals("example.app", recovered.session.packageName)
        assertEquals(5L, recovered.session.samples.single().elapsedMillis)
        assertTrue(recovered.exported)
        assertFalse(recovered.session.interrupted)
    }

    @Test fun activeCheckpointRecoversAsInterruptedAndStopped() = withStore { _, store ->
        store.write(DiagnosticCheckpoint(session = DiagnosticSession("example.app", 123L), exported = false))
        val recovered = store.read()!!.recovered()
        assertTrue(recovered.session.stopped)
        assertTrue(recovered.session.interrupted)
        assertFalse(recovered.exported)
    }

    @Test fun invalidReplacementDoesNotEraseLastCheckpoint() = withStore { _, store ->
        val valid = DiagnosticCheckpoint(session = DiagnosticSession("example.app", 123L), exported = false)
        store.write(valid)
        assertThrows(IllegalArgumentException::class.java) { store.write(valid.copy(exported = true)) }
        assertEquals(valid, store.read())
    }

    @Test fun corruptCheckpointIsPreservedForRecovery() = withStore { file, store ->
        file.writeText("{broken")
        assertThrows(RuntimeException::class.java) { store.read() }
        assertEquals("{broken", file.readText())
    }
}
