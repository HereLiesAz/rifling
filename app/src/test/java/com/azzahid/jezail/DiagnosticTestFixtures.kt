package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent

/**
 * Shared, explicit session fixture factory for diagnostics tests.
 *
 * Keep defaults deterministic and small. Tests should override only the evidence they need, rather than
 * re-creating subtly different session origins and identity fields in each test class.
 */
internal object DiagnosticTestFixtures {
    fun session(
        packageName: String = "example.app",
        startedAtEpochMillis: Long = 10_000L,
        startedAtElapsedRealtimeMillis: Long? = 1_000L,
        stopped: Boolean = true,
        sessionId: String? = "11111111-2222-3333-4444-555555555555",
        samples: List<DiagnosticSample> = emptyList(),
        traceReport: DiagnosticTraceReport? = null,
        uiEvents: List<DiagnosticUiEvent>? = null
    ): DiagnosticSession = DiagnosticSession(
        packageName = packageName,
        startedAtEpochMillis = startedAtEpochMillis,
        startedAtElapsedRealtimeMillis = startedAtElapsedRealtimeMillis,
        stopped = stopped,
        sessionId = sessionId,
        samples = samples,
        traceReport = traceReport,
        uiEvents = uiEvents
    )
}
