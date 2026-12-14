package com.azzahid.jezail.core.data.models

/** Results of a cryptographic check, distinct from trust, installability and signer metadata. */
enum class ApkSignatureStatus { VERIFIED, NOT_VERIFIED, UNAVAILABLE }
enum class ApkSignatureScheme { V1, V2, V3, V3_1 }

/** Verification applies only to the stated Android platform API and supplied APK. */
data class ApkSignatureVerification(
    val checkedApi: Int,
    val status: ApkSignatureStatus,
    val verifiedSchemes: List<ApkSignatureScheme> = emptyList(),
    val errorCount: Int? = null,
    val verifiedSignerSha256: List<String>? = null
) {
    /** Preserve absence of verifier evidence and reject inconsistent private checkpoints. */
    fun validate() {
        require(checkedApi >= 24)
        requireNotNull(status)
        require(verifiedSchemes.size <= ApkSignatureScheme.entries.size)
        require(verifiedSchemes.distinct().size == verifiedSchemes.size)
        require(errorCount == null || errorCount >= 0)
        if (status != ApkSignatureStatus.VERIFIED) {
            require(verifiedSchemes.isEmpty() && verifiedSignerSha256 == null)
        } else {
            require(verifiedSchemes.isNotEmpty() && errorCount == 0)
        }
        if (status == ApkSignatureStatus.UNAVAILABLE) require(errorCount == null)
        verifiedSignerSha256?.let { hashes ->
            require(hashes.isNotEmpty() && hashes.size <= 32 && hashes.distinct().size == hashes.size)
            require(hashes.all { it.matches(Regex("[a-f0-9]{64}")) })
        }
    }
}
