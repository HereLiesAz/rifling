package com.azzahid.jezail.ui.model

enum class PermissionGrant { Granted, NotGranted, Requested, PermanentlyDenied }

/** One runtime permission, with the reason in the user's words. [why] says what stops working without it. */
data class PermissionUi(val id: String, val name: String, val why: String, val grant: PermissionGrant)

/** Archived-session limits. Zero age means never expire by age. */
data class RetentionUi(
    val keepCount: Int, val maxAgeDays: Int, val archivedCount: Int,
    val maxTotalMiB: Int = com.azzahid.jezail.core.data.ArchiveRetentionInput.DEFAULT_TOTAL_MIB,
)

/** The session-comparison relative tolerance, as a whole percentage (how much a metric may differ before it is flagged). */
data class ComparisonToleranceUi(val percent: Int)

data class SettingsUiState(
    val permissions: List<PermissionUi>,
    /** False below API 33, where nothing here is a runtime permission. */
    val runtimePermissions: Boolean,
    val retention: RetentionUi,
    /** Base address of the running bridge, or null when it is stopped. */
    val bridgeAddress: String?,
    val version: String,
    val updates: UpdateSettingsUi = UpdateSettingsUi(),
    val comparisonTolerance: ComparisonToleranceUi = ComparisonToleranceUi(com.azzahid.jezail.core.data.ComparisonToleranceInput.DEFAULT_PERCENT),
    /** Newest redacted JSONL audit entries, bounded by the audit store. */
    val auditEntries: List<String> = emptyList(),
    val auditRetentionCount: Int = com.azzahid.jezail.core.data.Preferences.DEFAULT_AUDIT_RETENTION,
    /** Operator-supplied newline-separated redaction patterns. */
    val redactionPatterns: String = "",
    val redactTraceSymbols: Boolean = false,
    val redactStaticMappingSymbols: Boolean = false,
)
