package com.azzahid.jezail.core.services

import com.azzahid.jezail.core.data.DiagnosticCheckpoint
import kotlinx.coroutines.CancellationException

internal enum class CheckpointRestoreOutcome { RESTORED, EMPTY, REFUSED, FAILED }

internal object RecorderCheckpointRestore {
    suspend fun restore(
        lifecycle: RecorderLifecycle,
        read: suspend () -> DiagnosticCheckpoint?,
        apply: (DiagnosticCheckpoint) -> Unit,
    ): CheckpointRestoreOutcome {
        if (!lifecycle.beginRestore()) return CheckpointRestoreOutcome.REFUSED
        return try {
            val checkpoint = read()
            val recovered = checkpoint?.recovered()
            if (recovered != null) apply(recovered)
            lifecycle.completeRestore(checkpoint != null)
            if (checkpoint == null) CheckpointRestoreOutcome.EMPTY else CheckpointRestoreOutcome.RESTORED
        } catch (cancelled: CancellationException) {
            lifecycle.failRestore()
            throw cancelled
        } catch (_: Exception) {
            lifecycle.failRestore()
            CheckpointRestoreOutcome.FAILED
        }
    }
}
