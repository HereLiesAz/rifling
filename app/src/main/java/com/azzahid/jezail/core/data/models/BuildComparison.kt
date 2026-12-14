package com.azzahid.jezail.core.data.models

/** Content digest of a selected manifest or code entry; null means not inspected. */
data class BuildEntryFingerprint(val path: String, val sha256: String?)

/** Read-only evidence of a supplied APK, not an assertion of its provenance or signature validity. */
data class BuildFingerprint(
    val sha256: String,
    val entries: List<BuildEntryFingerprint>,
    val entryListComplete: Boolean,
    val security: BuildSecurityMetadata? = null
) {
    /** Validate the bounded private checkpoint representation, including duplicate paths. */
    fun validate() {
        val digest = Regex("[a-f0-9]{64}")
        val codePath = Regex("AndroidManifest\\.xml|classes(?:[2-9]|[1-9][0-9]+)?\\.dex|lib/[A-Za-z0-9_-]+/[A-Za-z0-9_.+-]+\\.so")
        require(digest.matches(sha256) && entries.size <= 257)
        require(entries.map { it.path }.distinct().size == entries.size)
        security?.validate()
        entries.forEach {
            require(it.path.length <= 256 && codePath.matches(it.path))
            require(it.sha256 == null || digest.matches(it.sha256))
        }
    }
}

enum class BuildEntryChangeKind { ADDED, REMOVED, MODIFIED, UNCHANGED, UNKNOWN }
data class BuildEntryChange(
    val path: String,
    val kind: BuildEntryChangeKind,
    val baselineSha256: String?,
    val candidateSha256: String?
)

/** Derived comparison, reversible by removing the candidate; never a binary patch. */
data class BuildComparison(
    val baselineSha256: String,
    val candidateSha256: String,
    val identicalArchives: Boolean,
    val entries: List<BuildEntryChange>,
    val entryListsComplete: Boolean,
    val securityChanges: BuildSecurityChanges? = null
) {
    companion object {
        /** Compare content digests, not ZIP timestamps, CRCs or inferred symbol differences. */
        fun compare(baseline: BuildFingerprint, candidate: BuildFingerprint): BuildComparison {
            baseline.validate()
            candidate.validate()
            val before = baseline.entries.associateBy { it.path }
            val after = candidate.entries.associateBy { it.path }
            val rows = (before.keys + after.keys).sorted().map { path ->
                val a = before[path]
                val b = after[path]
                val kind = when {
                    a == null -> if (baseline.entryListComplete) BuildEntryChangeKind.ADDED else BuildEntryChangeKind.UNKNOWN
                    b == null -> if (candidate.entryListComplete) BuildEntryChangeKind.REMOVED else BuildEntryChangeKind.UNKNOWN
                    a.sha256 == null || b.sha256 == null -> BuildEntryChangeKind.UNKNOWN
                    a.sha256 == b.sha256 -> BuildEntryChangeKind.UNCHANGED
                    else -> BuildEntryChangeKind.MODIFIED
                }
                BuildEntryChange(path, kind, a?.sha256, b?.sha256)
            }
            return BuildComparison(baseline.sha256, candidate.sha256,
                baseline.sha256 == candidate.sha256, rows,
                baseline.entryListComplete && candidate.entryListComplete,
                BuildSecurityChanges.compare(baseline.security, candidate.security))
        }
    }
}
