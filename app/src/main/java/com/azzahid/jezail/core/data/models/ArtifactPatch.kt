package com.azzahid.jezail.core.data.models

/**
 * One developer-supplied change to a single entry of an APK. Every operation that touches existing bytes states
 * exactly what it expects to find, so a patch written for one build cannot silently apply to another.
 * Hashes are lowercase SHA-256 hex of the entry's uncompressed bytes; byte patches use lowercase hex.
 */
sealed class PatchOp {
    abstract val path: String

    /** Replace a whole entry. [contentId] names the replacement bytes supplied alongside the patch set. */
    data class ReplaceEntry(override val path: String, val expectedOriginalSha256: String, val contentId: String) : PatchOp()

    /** Add an entry that must not already exist. */
    data class AddEntry(override val path: String, val contentId: String) : PatchOp()

    /** Remove an entry after checking it is the one expected. */
    data class RemoveEntry(override val path: String, val expectedOriginalSha256: String) : PatchOp()

    /** Overwrite bytes in place at [offset]; [expectedHex] must match exactly and the replacement has the same length. */
    data class BytePatch(override val path: String, val offset: Long, val expectedHex: String, val replacementHex: String) : PatchOp()

    /**
     * Replace whole instructions of one method in a DEX file, addressed by name instead of file offset. The method is
     * `package.Class.method` and must be unique; [unitOffset] counts 16-bit code units from the method's first
     * instruction; [expectedHex] and [replacementHex] are the code units as little-endian hex and keep their length.
     * The range must start and end on instruction boundaries. The DEX checksum and signature are recomputed. Several of
     * these may target the same DEX entry; they apply in order and cannot be mixed with other operations on it.
     */
    data class DexMethodPatch(
        override val path: String, val method: String, val unitOffset: Long, val expectedHex: String, val replacementHex: String,
    ) : PatchOp()

    /**
     * Set one boolean `android:` attribute of the compiled manifest, adding it when absent. Only the allowlisted
     * attributes on `application` ([com.azzahid.jezail.features.managers.AxmlEditor.BOOLEAN_ATTRIBUTES]) can be set, and
     * the manifest must be the exact one named by [expectedOriginalSha256].
     */
    data class SetManifestBoolean(
        val expectedOriginalSha256: String, val element: String, val attribute: String, val value: Boolean,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    companion object {
        const val MANIFEST_PATH = "AndroidManifest.xml"
    }
}

/** An ordered, self-describing set of changes. The original artifact is never modified; applying it creates a new one. */
data class PatchSet(val id: String, val description: String, val ops: List<PatchOp>) {

    /** Reject anything that could escape the archive, touch signatures or make the result ambiguous. */
    fun validate() {
        require(id.matches(ID) && description.length <= MAX_DESCRIPTION) { "Invalid patch set identity" }
        require(ops.size in 1..MAX_OPS) { "A patch set needs between 1 and $MAX_OPS operations" }
        ops.groupBy { it.path }.forEach { (path, onPath) ->
            require(onPath.size == 1 || onPath.all { it is PatchOp.DexMethodPatch }) {
                "Each entry may be changed by one operation only (several method patches may share a DEX entry): $path"
            }
        }
        ops.forEach { op ->
            require(validPath(op.path)) { "Unsupported entry path: ${op.path}" }
            when (op) {
                is PatchOp.ReplaceEntry -> {
                    require(op.expectedOriginalSha256.matches(SHA) && op.contentId.matches(CONTENT_ID)) { "Invalid replace operation" }
                }
                is PatchOp.AddEntry -> require(op.contentId.matches(CONTENT_ID)) { "Invalid add operation" }
                is PatchOp.RemoveEntry -> require(op.expectedOriginalSha256.matches(SHA)) { "Invalid remove operation" }
                is PatchOp.DexMethodPatch -> {
                    require(Regex("classes[0-9]*\\.dex").matches(op.path)) { "Method patches apply to classes*.dex" }
                    require(op.method.length <= 160 && METHOD.matches(op.method)) { "Invalid method name" }
                    require(op.unitOffset in 0..MAX_UNIT_OFFSET) { "Invalid code unit offset" }
                    require(op.expectedHex.matches(HEX) && op.replacementHex.matches(HEX)) { "Method patches must be even-length hex" }
                    require(op.expectedHex.length % 4 == 0) { "Method patches are whole 16-bit code units" }
                    require(op.expectedHex.length == op.replacementHex.length) { "Method patches must keep the length" }
                    require(op.expectedHex.length / 2 <= MAX_PATCH_BYTES) { "Method patch too large" }
                    require(op.expectedHex != op.replacementHex) { "Method patch changes nothing" }
                }
                is PatchOp.SetManifestBoolean -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(op.element in com.azzahid.jezail.features.managers.AxmlEditor.ELEMENTS &&
                        op.attribute in com.azzahid.jezail.features.managers.AxmlEditor.BOOLEAN_ATTRIBUTES) { "Unsupported manifest attribute" }
                }
                is PatchOp.BytePatch -> {
                    require(op.offset >= 0) { "Negative offset" }
                    require(op.expectedHex.matches(HEX) && op.replacementHex.matches(HEX)) { "Byte patches must be even-length hex" }
                    require(op.expectedHex.length == op.replacementHex.length) { "Byte patches must keep the length" }
                    require(op.expectedHex.length / 2 <= MAX_PATCH_BYTES) { "Byte patch too large" }
                    require(op.expectedHex != op.replacementHex) { "Byte patch changes nothing" }
                }
            }
        }
    }

    companion object {
        const val MAX_OPS = 256
        const val MAX_DESCRIPTION = 500
        const val MAX_PATCH_BYTES = 4096
        const val MAX_UNIT_OFFSET = 200_000L
        private val METHOD = Regex("[A-Za-z0-9_.$<>]+")
        private val ID = Regex("[A-Za-z0-9_.-]{1,64}")
        private val CONTENT_ID = Regex("[A-Za-z0-9_.-]{1,64}")
        private val SHA = Regex("[a-f0-9]{64}")
        private val HEX = Regex("([0-9a-f]{2})+")

        /** Plain relative paths only; signature files are regenerated by signing and cannot be patched. */
        fun validPath(path: String): Boolean =
            path.length in 1..256 && !path.startsWith("/") && !path.endsWith("/") && !path.contains("\\") &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
                path.none { it.isISOControl() } && !path.startsWith("META-INF/")
    }
}

/** What one operation did, with the hashes needed to audit or reproduce it. */
data class AppliedPatch(
    val type: String,
    val path: String,
    val beforeSha256: String?,
    val afterSha256: String?,
    val detail: String? = null,
)

/** A record of how an artifact was produced from another; written next to the output. */
data class PatchProvenance(
    val tool: String,
    val patchSetId: String,
    val patchSetDescription: String,
    val inputName: String,
    val inputSha256: String,
    val inputBytes: Long,
    val outputSha256: String,
    val outputBytes: Long,
    val applied: List<AppliedPatch>,
    val signed: Boolean,
    val signerCertificateSha256: List<String>,
    val signatureVerification: ApkSignatureVerification?,
    val createdAtEpochMillis: Long,
    val notes: List<String>,
)
