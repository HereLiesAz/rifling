package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ApkSignatureScheme
import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.ApkSignatureVerification
import com.azzahid.jezail.features.managers.ApkSignatureInspector
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ApkSignatureVerificationTest {
    @Test fun verifiedEvidenceRequiresARealSchemeAndNoErrors() {
        ApkSignatureVerification(34, ApkSignatureStatus.VERIFIED,
            listOf(ApkSignatureScheme.V3), 0, listOf("a".repeat(64))).validate()
        assertThrows(IllegalArgumentException::class.java) {
            ApkSignatureVerification(34, ApkSignatureStatus.VERIFIED, errorCount = 0).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            ApkSignatureVerification(34, ApkSignatureStatus.VERIFIED,
                listOf(ApkSignatureScheme.V2), 1).validate()
        }
    }

    @Test fun unavailableAndFailedResultsCannotClaimVerifiedSigners() {
        assertThrows(IllegalArgumentException::class.java) {
            ApkSignatureVerification(34, ApkSignatureStatus.UNAVAILABLE,
                verifiedSignerSha256 = listOf("a".repeat(64))).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            ApkSignatureVerification(34, ApkSignatureStatus.NOT_VERIFIED,
                listOf(ApkSignatureScheme.V2)).validate()
        }
    }

    @Test fun malformedArchiveCannotVerifyAndInputRemainsUnchanged() {
        val file = File.createTempFile("invalid-apk", ".apk")
        try {
            val content = byteArrayOf(1, 2, 3)
            file.writeBytes(content)
            val result = ApkSignatureInspector.inspect(file, 34)
            assertNotEquals(ApkSignatureStatus.VERIFIED, result.status)
            assertEquals(34, result.checkedApi)
            assertEquals(content.toList(), file.readBytes().toList())
            result.validate()
        } finally { file.delete() }
    }

    @Test fun emptyArchiveIsUnavailable() {
        val file = File.createTempFile("empty-apk", ".apk")
        try {
            assertEquals(ApkSignatureStatus.UNAVAILABLE, ApkSignatureInspector.inspect(file, 34).status)
        } finally { file.delete() }
    }
}
