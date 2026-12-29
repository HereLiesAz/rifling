package com.azzahid.jezail

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azzahid.jezail.core.data.DiagnosticCheckpoint
import com.azzahid.jezail.core.data.DiagnosticCheckpointStore
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.services.CheckpointRestoreOutcome
import com.azzahid.jezail.core.services.RecorderCheckpointRestore
import com.azzahid.jezail.core.services.RecorderLifecycle
import com.azzahid.jezail.core.services.RecorderPhase
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the production restore orchestration against Android's real AtomicFile-backed checkpoint store. */
@RunWith(AndroidJUnit4::class)
class RecorderCheckpointRestoreIntegrationTest {
    private suspend fun withStore(block: suspend (File, DiagnosticCheckpointStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.noBackupFilesDir, "restore-integration-${UUID.randomUUID()}.json")
        try {
            block(file, DiagnosticCheckpointStore(file))
        } finally {
            file.delete()
            File(file.path + ".bak").delete()
            File(file.path + ".new").delete()
        }
    }

    @Test
    fun interruptedCheckpointIsRecoveredThroughProductionRestoreAndAtomicFile() = runBlocking {
        withStore { file, store ->
            val active = DiagnosticCheckpoint(
                session = DiagnosticSession("example.app", 123L),
                exported = false,
            )
            store.write(active)
            val lifecycle = RecorderLifecycle()
            var applied: DiagnosticCheckpoint? = null

            val outcome = RecorderCheckpointRestore.restore(
                lifecycle = lifecycle,
                read = { DiagnosticCheckpointStore(file).read() },
                apply = { applied = it },
            )

            assertEquals(CheckpointRestoreOutcome.RESTORED, outcome)
            assertEquals(RecorderPhase.STOPPED, lifecycle.phase)
            assertTrue(applied!!.session.stopped)
            assertTrue(applied!!.session.interrupted)
            assertFalse(applied!!.exported)
            // Restore is read-only: the original committed checkpoint remains intact until the recorder writes its next state.
            assertEquals(active, DiagnosticCheckpointStore(file).read())
        }
    }

    @Test
    fun corruptAtomicCheckpointLeavesLifecycleRetryableAndPreservesBytes() = runBlocking {
        withStore { file, store ->
            file.writeText("{broken")
            val lifecycle = RecorderLifecycle()
            var applied = false

            val outcome = RecorderCheckpointRestore.restore(
                lifecycle = lifecycle,
                read = { store.read() },
                apply = { applied = true },
            )

            assertEquals(CheckpointRestoreOutcome.FAILED, outcome)
            assertEquals(RecorderPhase.RESTORE_FAILED, lifecycle.phase)
            assertFalse(applied)
            assertEquals("{broken", file.readText())

            // Repair the same AtomicFile-backed store and retry through the production orchestration.
            val active = DiagnosticCheckpoint(session = DiagnosticSession("example.app", 456L), exported = false)
            store.write(active)
            var recovered: DiagnosticCheckpoint? = null
            val retry = RecorderCheckpointRestore.restore(
                lifecycle = lifecycle,
                read = { DiagnosticCheckpointStore(file).read() },
                apply = { recovered = it },
            )
            assertEquals(CheckpointRestoreOutcome.RESTORED, retry)
            assertEquals(RecorderPhase.STOPPED, lifecycle.phase)
            assertTrue(recovered!!.session.interrupted)
            assertTrue(recovered!!.session.stopped)
        }
    }

    @Test
    fun emptyAtomicStoreCompletesRestoreWithoutCreatingASession() = runBlocking {
        withStore { _, store ->
            val lifecycle = RecorderLifecycle()
            var applied = false

            val outcome = RecorderCheckpointRestore.restore(
                lifecycle = lifecycle,
                read = { store.read() },
                apply = { applied = true },
            )

            assertEquals(CheckpointRestoreOutcome.EMPTY, outcome)
            assertEquals(RecorderPhase.IDLE, lifecycle.phase)
            assertFalse("an empty store must not invoke the apply callback", applied)
        }
    }
}
