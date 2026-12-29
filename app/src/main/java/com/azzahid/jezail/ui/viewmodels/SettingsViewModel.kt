package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.ComparisonToleranceInput
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.data.RedactionPatternInput
import com.azzahid.jezail.core.services.DiagnosticRecorder
import com.azzahid.jezail.features.permissions.PermissionManager
import com.azzahid.jezail.ui.app.PermissionFact
import com.azzahid.jezail.ui.app.PermissionProgress
import com.azzahid.jezail.ui.app.permissionRows
import com.azzahid.jezail.ui.app.versionLabel
import com.azzahid.jezail.ui.model.ComparisonToleranceUi
import com.azzahid.jezail.ui.model.RetentionUi
import com.azzahid.jezail.ui.model.SettingsUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * The Settings screen's state: what Android says about the permissions, what this session has asked of it, and the retention limits.
 * The limits go through [DiagnosticRecorder], which validates, applies them to the archive now and audits the change, as the old
 * recording section did. The bridge address is added by the route, which also holds the bridge's view model.
 */
class SettingsViewModel(private val app: Application) : AndroidViewModel(app) {
    private val recorder = DiagnosticRecorder.get(app)
    private val facts = MutableStateFlow(readFacts())
    private val progress = MutableStateFlow(PermissionProgress())
    private val limits = MutableStateFlow(readLimits())
    private val auditEntries = MutableStateFlow(Audit.entries(100))
    private val version = versionLabel(readVersionName())

    val state: StateFlow<SettingsUiState> = combine(facts, progress, limits, recorder.archived, auditEntries) { f, p, l, archived, audit ->
        build(f, p, l, archived.size, audit)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, build(facts.value, progress.value, limits.value, recorder.archived.value.size, auditEntries.value))

    init {
        recorder.refreshArchive()
    }

    private data class Limits(val keepCount: Int, val maxAgeDays: Int, val maxTotalMiB: Int, val tolerancePercent: Int)

    private fun build(f: List<PermissionFact>, p: PermissionProgress, l: Limits, archivedCount: Int, audit: List<String>) = SettingsUiState(
        permissions = permissionRows(f, p),
        runtimePermissions = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        retention = RetentionUi(l.keepCount, l.maxAgeDays, archivedCount, l.maxTotalMiB),
        bridgeAddress = null,
        version = version,
        comparisonTolerance = ComparisonToleranceUi(l.tolerancePercent),
        auditEntries = audit,
        auditRetentionCount = Preferences.auditRetentionCount,
        redactionPatterns = Preferences.redactionPatterns.joinToString("\n"),
        redactTraceSymbols = Preferences.redactTraceSymbols,
        redactStaticMappingSymbols = Preferences.redactStaticMappingSymbols,
    )

    private fun readFacts(): List<PermissionFact> =
        PermissionManager.getAllPermissionStatuses(app).map { PermissionFact(it.permission, it.displayName, it.isGranted) }

    private fun readLimits() = Limits(
        Preferences.archiveRetentionCount, Preferences.archiveMaxAgeDays,
        Preferences.archiveMaxTotalMiB, Preferences.comparisonTolerancePercent,
    )

    @Suppress("DEPRECATION")
    private fun readVersionName(): String? = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()

    /** The permission whose request is on screen, so the result callback knows which one Android answered about. */
    val requestingPermission: String? get() = progress.value.requesting

    fun onPermissionRequested(id: String) = progress.update { it.requested(id) }

    /** [canAskAgain] is `shouldShowRequestPermissionRationale` read at once after the answer: false after a refusal means a permanent denial. */
    fun onPermissionResult(granted: Boolean, canAskAgain: Boolean) {
        progress.update { it.answered(granted, canAskAgain) }
        refreshPermissions()
    }

    fun refreshPermissions() {
        facts.value = readFacts()
        progress.update { it.reconciled(facts.value) }
    }

    /** Back in the foreground (from Android's settings, say): read everything again. */
    fun refresh() {
        refreshPermissions()
        limits.value = readLimits()
        recorder.refreshArchive()
        refreshAudit()
    }

    /** Refresh the newest redacted audit rows after a user-requested refresh. */
    fun refreshAudit() {
        auditEntries.value = Audit.entries(100)
    }

    /** Export a bounded set of the newest redacted audit rows as JSONL. */
    fun exportAudit(): String = Audit.export(500)

    /** Change the on-device audit retention bound and apply it to the current log immediately. */
    fun saveAuditRetention(count: Int): Boolean {
        if (count !in Preferences.MIN_AUDIT_RETENTION..Preferences.MAX_AUDIT_RETENTION) return false
        Preferences.auditRetentionCount = count
        Audit.configureRetention(count)
        Audit.record("audit.retention", "success", mapOf("keep" to count.toString()))
        refreshAudit()
        return true
    }

    /** Save only syntactically valid, bounded patterns; never put pattern contents in the audit log. */
    fun saveRedactionPatterns(text: String): Boolean {
        val parsed = RedactionPatternInput.parse(text) ?: return false
        Preferences.redactionPatterns = parsed
        recorder.reapplyRedactionPolicy()
        Audit.record("redaction.patterns", "updated", mapOf("count" to parsed.size.toString()))
        refreshAudit()
        return true
    }

    /** Apply optional symbol-field policies to the next checkpoint and future exports. */
    fun setRedactTraceSymbols(enabled: Boolean) {
        Preferences.redactTraceSymbols = enabled
        recorder.reapplyRedactionPolicy()
        Audit.record("redaction.policy", "updated", mapOf("field" to "trace_symbols", "enabled" to enabled.toString()))
        refreshAudit()
    }

    fun setRedactStaticMappingSymbols(enabled: Boolean) {
        Preferences.redactStaticMappingSymbols = enabled
        recorder.reapplyRedactionPolicy()
        Audit.record("redaction.policy", "updated", mapOf("field" to "static_mapping_symbols", "enabled" to enabled.toString()))
        refreshAudit()
    }

    /** False, changing nothing, when [count] is outside 0 to 200. */
    fun saveKeepCount(count: Int): Boolean = recorder.setArchiveRetention(count.toString()).also { limits.value = readLimits() }

    /** False, changing nothing, when [days] is outside 0 to 3650. */
    fun saveMaxAgeDays(days: Int): Boolean = recorder.setArchiveMaxAgeDays(days.toString()).also { limits.value = readLimits() }

    /** False, changing nothing, when [mib] is outside the supported aggregate archive quota. */
    fun saveArchiveMaxTotalMiB(mib: Int): Boolean =
        recorder.setArchiveMaxTotalMiB(mib.toString()).also { limits.value = readLimits() }

    /** Changes only future exports' comparisons; already-exported or archived sessions are not recomputed. */
    fun saveComparisonTolerance(percent: Int): Boolean {
        val parsed = ComparisonToleranceInput.parse(percent.toString()) ?: return false
        Preferences.comparisonTolerancePercent = parsed
        limits.value = readLimits()
        return true
    }
}
