package com.azzahid.jezail.ui.model

/** The update popup: what is available, what the user has, and the release notes as plain text. */
data class UpdateOfferUi(
    val version: String,
    val installed: String,
    val notes: String,
    /** The size of the APK, in bytes, when the release says. */
    val sizeBytes: Long? = null,
)

/** The update settings row on the Settings screen. */
data class UpdateSettingsUi(val enabled: Boolean = true, val checking: Boolean = false)
