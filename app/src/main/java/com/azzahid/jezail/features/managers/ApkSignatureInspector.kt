package com.azzahid.jezail.features.managers

import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkFormatException
import com.azzahid.jezail.core.data.models.ApkSignatureScheme
import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.ApkSignatureVerification
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Read-only verification of supplied APKs through Android's official apksig implementation. */
internal object ApkSignatureInspector {
    private const val MAX_ZIP_ENTRIES = 10_000
    private const val MAX_DECLARED_EXPANDED_BYTES = 512L * 1024 * 1024

    /**
     * Check one platform API rather than extrapolating a device result across Android releases.
     * No v4 sidecar is supplied. Unsupported host crypto, IO and resource limits remain unknown.
     */
    fun inspect(apk: File, api: Int): ApkSignatureVerification {
        require(api >= 24)
        fun unavailable() = ApkSignatureVerification(api, ApkSignatureStatus.UNAVAILABLE)
        if (apk.length() !in 1..StaticArtifactReader.MAX_ARCHIVE_BYTES) return unavailable()
        return try {
            // Reject oversized declared expansion and entry counts before potentially reading v1 data.
            // This is a preflight policy, not a sandbox for adversarial ZIP parsers.
            if (!withinZipBudget(apk)) return unavailable()
            val result = ApkVerifier.Builder(apk)
                .setMinCheckedPlatformVersion(api)
                .setMaxCheckedPlatformVersion(api)
                .build().verify()
            if (!result.isVerified) {
                ApkSignatureVerification(api, ApkSignatureStatus.NOT_VERIFIED,
                    errorCount = result.allErrors.size)
            } else {
                val schemes = buildList {
                    if (result.isVerifiedUsingV1Scheme) add(ApkSignatureScheme.V1)
                    if (result.isVerifiedUsingV2Scheme) add(ApkSignatureScheme.V2)
                    if (result.isVerifiedUsingV3Scheme) add(ApkSignatureScheme.V3)
                    if (result.isVerifiedUsingV31Scheme) add(ApkSignatureScheme.V3_1)
                }
                if (schemes.isEmpty()) return unavailable()
                val hashes = result.signerCertificates.takeIf { it.isNotEmpty() && it.size <= 32 }
                    ?.map { certificate ->
                        MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                            .joinToString("") { "%02x".format(it.toInt() and 255) }
                    }?.distinct()?.sorted()
                ApkSignatureVerification(api, ApkSignatureStatus.VERIFIED, schemes,
                    errorCount = result.allErrors.size, verifiedSignerSha256 = hashes)
            }.also { it.validate() }
        } catch (_: ApkFormatException) {
            ApkSignatureVerification(api, ApkSignatureStatus.NOT_VERIFIED)
        } catch (_: Exception) {
            unavailable()
        } catch (_: LinkageError) {
            // The verifier is a JVM library; an older Android host may lack a required API.
            unavailable()
        }
    }

    /** Bound the declared archive expansion without extracting anything. */
    private fun withinZipBudget(apk: File): Boolean = ZipFile(apk).use { zip ->
        val entries = zip.entries()
        var total = 0L
        var count = 0
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (++count > MAX_ZIP_ENTRIES || entry.size < 0 ||
                entry.size > MAX_DECLARED_EXPANDED_BYTES - total) return@use false
            total += entry.size
        }
        true
    }
}
