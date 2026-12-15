package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.features.managers.ApkPatcher
import com.azzahid.jezail.features.managers.ApkSignatureInspector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P3.7: a signed patched APK verifies; the same file with one stored byte changed, or with no signature, does not. */
class SignatureTamperTest {
    private lateinit var dir: File

    @Before fun setup() { dir = Files.createTempDirectory("tamper").toFile() }
    @After fun teardown() { dir.deleteRecursively() }

    private val patch = PatchSet("tamper", "changes four bytes", listOf(
        PatchOp.BytePatch("classes.dex", 120, PatchFixtures.hex(PatchFixtures.dex().copyOfRange(120, 124)), "09090909")))

    private fun signed(): File {
        val out = File(dir, "signed.apk")
        ApkPatcher.apply(PatchFixtures.apk(dir), patch, emptyMap(), out, PatchFixtures.testIdentity(), minSdk = 24)
        return out
    }

    @Test fun `the signed output is verified for the stated platform level`() {
        val result = ApkSignatureInspector.inspect(signed(), 30)
        assertEquals(ApkSignatureStatus.VERIFIED, result.status)
    }

    @Test fun `one changed byte inside a stored entry breaks verification`() {
        val file = signed()
        val bytes = file.readBytes()
        // resources.arsc is stored uncompressed as 1000 bytes of 3; flip one byte in the middle of it.
        val run = ByteArray(32) { 3 }
        val at = (0..bytes.size - run.size).first { i -> run.indices.all { bytes[i + it] == run[it] } } + 16
        bytes[at] = 4
        val tampered = File(dir, "tampered.apk").apply { writeBytes(bytes) }
        assertNotEquals(ApkSignatureStatus.VERIFIED, ApkSignatureInspector.inspect(tampered, 30).status)
        // The untouched file still verifies, so the failure is the change and not the harness.
        assertEquals(ApkSignatureStatus.VERIFIED, ApkSignatureInspector.inspect(file, 30).status)
    }

    @Test fun `an unsigned output is not reported as verified`() {
        val out = File(dir, "unsigned.apk")
        ApkPatcher.apply(PatchFixtures.apk(dir), patch, emptyMap(), out, signing = null)
        assertNotEquals(ApkSignatureStatus.VERIFIED, ApkSignatureInspector.inspect(out, 30).status)
    }
}
