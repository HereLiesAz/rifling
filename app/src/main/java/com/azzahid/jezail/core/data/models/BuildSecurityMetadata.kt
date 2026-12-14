package com.azzahid.jezail.core.data.models

/** Manifest declarations and current signer fingerprints reported by Android's archive parser. */
data class BuildSecurityMetadata(
    val targetSdk: Int,
    val debuggable: Boolean,
    val profileableByShell: Boolean?,
    val allowBackup: Boolean,
    val usesCleartextTraffic: Boolean,
    val requestedPermissions: List<String>?,
    val exportedActivities: Int,
    val exportedServices: Int,
    val exportedReceivers: Int,
    val exportedProviders: Int,
    val currentSignerSha256: List<String>?,
    val signatureVerification: ApkSignatureVerification? = null
) {
    /** Missing lists are unknown, not empty. No certificate trust assertion is made. */
    fun validate() {
        require(targetSdk >= 0)
        signatureVerification?.validate()
        require(listOf(exportedActivities, exportedServices, exportedReceivers, exportedProviders).all { it >= 0 })
        requestedPermissions?.let {
            require(it.size <= 512 && it.distinct().size == it.size)
            require(it.all { name -> name.length in 1..256 && name.matches(Regex("[A-Za-z0-9_.$]+")) })
        }
        currentSignerSha256?.let {
            require(it.isNotEmpty() && it.size <= 32 && it.distinct().size == it.size)
            require(it.all { hash -> hash.matches(Regex("[a-f0-9]{64}")) })
        }
    }
}

/** A change in declared metadata, not proof of an exploitable vulnerability. */
data class BuildSecurityChange(val property: String, val baseline: String, val candidate: String)

/** Unknown metadata is preserved independently of observed differences. */
data class BuildSecurityChanges(
    val properties: List<BuildSecurityChange>,
    val permissionsAdded: List<String>?,
    val permissionsRemoved: List<String>?,
    val signerFingerprintsMatch: Boolean?,
    val baselineSignatureVerification: ApkSignatureVerification? = null,
    val candidateSignatureVerification: ApkSignatureVerification? = null
) {
    companion object {
        /** Compare parsed declarations; absence of evidence cannot establish equality. */
        fun compare(before: BuildSecurityMetadata?, after: BuildSecurityMetadata?): BuildSecurityChanges? {
            if (before == null || after == null) return null
            before.validate()
            after.validate()
            val changes = mutableListOf<BuildSecurityChange>()
            fun changed(property: String, a: Any?, b: Any?) {
                if (a != null && b != null && a != b) changes.add(BuildSecurityChange(property, a.toString(), b.toString()))
            }
            changed("Target SDK", before.targetSdk, after.targetSdk)
            changed("Debuggable", before.debuggable, after.debuggable)
            changed("Shell profileable", before.profileableByShell, after.profileableByShell)
            changed("Allow backup", before.allowBackup, after.allowBackup)
            changed("Cleartext traffic flag", before.usesCleartextTraffic, after.usesCleartextTraffic)
            changed("Exported activities", before.exportedActivities, after.exportedActivities)
            changed("Exported services", before.exportedServices, after.exportedServices)
            changed("Exported receivers", before.exportedReceivers, after.exportedReceivers)
            changed("Exported providers", before.exportedProviders, after.exportedProviders)
            val a = before.requestedPermissions?.toSet()
            val b = after.requestedPermissions?.toSet()
            val signers = if (before.currentSignerSha256 != null && after.currentSignerSha256 != null)
                before.currentSignerSha256.toSet() == after.currentSignerSha256.toSet() else null
            return BuildSecurityChanges(changes,
                if (a != null && b != null) (b - a).sorted() else null,
                if (a != null && b != null) (a - b).sorted() else null, signers,
                before.signatureVerification, after.signatureVerification)
        }
    }
}
