package com.azzahid.jezail.ui.model

enum class PermissionGrant { Granted, NotGranted, Requested, PermanentlyDenied }

/** One runtime permission, with the reason in the user's words. [why] says what stops working without it. */
data class PermissionUi(val id: String, val name: String, val why: String, val grant: PermissionGrant)

/** Archived-session limits. Zero age means never expire by age. */
data class RetentionUi(val keepCount: Int, val maxAgeDays: Int, val archivedCount: Int)

data class SettingsUiState(
    val permissions: List<PermissionUi>,
    /** False below API 33, where nothing here is a runtime permission. */
    val runtimePermissions: Boolean,
    val retention: RetentionUi,
    /** Base address of the running bridge, or null when it is stopped. */
    val bridgeAddress: String?,
    val version: String,
    val updates: UpdateSettingsUi = UpdateSettingsUi(),
)
