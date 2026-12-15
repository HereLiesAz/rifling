package com.azzahid.jezail.ui.model

/** A chosen input file. */
data class PickedFile(val name: String)

/** A patch set that was read and passed strict validation. */
data class PatchSetUi(val id: String, val operations: Int, val description: String)

/** What a successful build produced. Hashes are for reproducing and auditing, so they are shown in full, in monospace. */
data class PatchResultUi(
    val changes: Int,
    val signed: Boolean,
    /** The signature check on the output, in words ("Verified"), or null when unsigned. */
    val verification: String?,
    val outputSha256: String,
    val outputBytes: Long,
    /** Lines from the build comparison in the provenance (what changed against the input), possibly empty. */
    val comparison: List<String>,
)

data class PatchUiState(
    val apk: PickedFile?,
    val patchSet: PatchSetUi?,
    /** Why the chosen patch-set document was rejected, or null. */
    val patchSetError: String?,
    val keystore: PickedFile?,
    val working: Boolean,
    val error: String?,
    val result: PatchResultUi?,
    val canSave: Boolean,
)
