package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.AppliedPatch
import com.azzahid.jezail.core.data.models.ApkSignatureScheme
import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.ApkSignatureVerification
import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.BuildEntryChange
import com.azzahid.jezail.core.data.models.BuildEntryChangeKind
import com.azzahid.jezail.core.data.models.BuildSecurityChange
import com.azzahid.jezail.core.data.models.BuildSecurityChanges
import com.azzahid.jezail.core.data.models.PatchProvenance
import com.azzahid.jezail.ui.app.DocumentTooLargeException
import com.azzahid.jezail.ui.app.PatchMessages
import com.azzahid.jezail.ui.app.PatchNotice
import com.azzahid.jezail.ui.app.PatchUiMapper
import com.azzahid.jezail.ui.app.PatchWorkspaceState
import com.azzahid.jezail.ui.model.PatchResultUi
import com.azzahid.jezail.ui.model.ManifestDefaults
import com.azzahid.jezail.ui.model.InstalledAppUi
import com.azzahid.jezail.ui.model.PatchSetUi
import com.azzahid.jezail.ui.model.PatchUiState
import com.azzahid.jezail.ui.model.UiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.UnrecoverableKeyException

/** The patch workspace's state becomes the stateless Patch screen's state, and each failure is put into words. */
class PatchUiMapperTest {

    private val sha = "a".repeat(64)
    private val signer = "0123456789abcdef".repeat(4)

    private fun provenance(
        signed: Boolean = false,
        verification: ApkSignatureVerification? = null,
        changes: Int = 2,
        signers: List<String> = if (signed) listOf(signer) else emptyList(),
    ) = PatchProvenance(
        tool = "rifling", patchSetId = "debug-variant", patchSetDescription = "d", inputName = "app.apk",
        inputSha256 = "b".repeat(64), inputBytes = 1000, outputSha256 = sha, outputBytes = 1234,
        applied = List(changes) { AppliedPatch("bytes", "classes.dex", "x", "y") },
        signed = signed, signerCertificateSha256 = signers, signatureVerification = verification,
        createdAtEpochMillis = 1L, notes = emptyList(),
    )

    private fun verified(api: Int = 34, vararg schemes: ApkSignatureScheme) =
        ApkSignatureVerification(api, ApkSignatureStatus.VERIFIED, schemes.toList(), 0, listOf(signer))

    private fun comparison(
        entries: List<BuildEntryChange> = emptyList(),
        identical: Boolean = false,
        complete: Boolean = true,
        security: BuildSecurityChanges? = null,
    ) = BuildComparison("b".repeat(64), sha, identical, entries, complete, security)

    private fun change(path: String, kind: BuildEntryChangeKind) = BuildEntryChange(path, kind, "1".repeat(64), "2".repeat(64))

    // --- the state as a whole

    @Test
    fun `the patch set text reaches the editor and an empty workspace has none`() {
        assertEquals(null, PatchUiMapper.map(PatchWorkspaceState()).patchSetText)
        assertEquals("{}", PatchUiMapper.map(PatchWorkspaceState(bundleText = "{}")).patchSetText)
    }

    @Test
    fun `an empty workspace maps to an empty screen`() {
        val ui = PatchUiMapper.map(PatchWorkspaceState())
        assertEquals(PatchUiState(null, null, null, null, false, null, null, false), ui)
    }

    @Test
    fun `selected APK defaults and root-gated installed apps reach the screen state`() {
        val defaults = ManifestDefaults(
            applicationLabel = "Example",
            versionName = "2.4",
            versionCode = "204",
            minSdkVersion = "24",
            targetSdkVersion = "35",
            applicationFlags = mapOf("debuggable" to true, "allowBackup" to false),
            permissions = listOf("android.permission.INTERNET"),
            metadata = mapOf("channel" to "stable"),
        )
        val apps = listOf(InstalledAppUi("com.example.app", "Example"))
        val ui = PatchUiMapper.map(
            PatchWorkspaceState(manifestDefaults = defaults, rootGranted = true, installedApps = apps),
        )
        assertEquals(defaults, ui.manifestDefaults)
        assertTrue(ui.rootGranted)
        assertEquals(apps, ui.installedApps)
    }

    @Test
    fun `installed apps are absent when root has not been granted`() {
        val ui = PatchUiMapper.map(
            PatchWorkspaceState(rootGranted = false, installedApps = emptyList()),
        )
        assertFalse(ui.rootGranted)
        assertTrue(ui.installedApps.isEmpty())
    }

    @Test
    fun `chosen files are shown by name and the patch set by what it holds`() {
        val ui = PatchUiMapper.map(
            PatchWorkspaceState(apkName = "app.apk", keystoreName = "dev.p12", bundle = PatchSetUi("debug-variant", 3, "Make it debuggable")),
        )
        assertEquals("app.apk", ui.apk?.name)
        assertEquals("dev.p12", ui.keystore?.name)
        assertEquals(PatchSetUi("debug-variant", 3, "Make it debuggable"), ui.patchSet)
        assertNull(ui.patchSetError)
    }

    @Test
    fun `only a build makes the build action look busy, not copying or saving`() {
        assertTrue(PatchUiMapper.map(PatchWorkspaceState(busy = true, building = true)).working)
        assertFalse(PatchUiMapper.map(PatchWorkspaceState(busy = true, building = false)).working)
        assertFalse(PatchUiMapper.map(PatchWorkspaceState()).working)
    }

    @Test
    fun `a long patch set description and a long rejection are shortened`() {
        val ui = PatchUiMapper.map(
            PatchWorkspaceState(bundle = PatchSetUi("p", 1, "d".repeat(1000)), bundleError = "e".repeat(1000)),
        )
        assertEquals(PatchUiMapper.MAX_DESCRIPTION, ui.patchSet!!.description.length)
        assertEquals(PatchMessages.MAX_MESSAGE, ui.patchSetError!!.length)
    }

    @Test
    fun `an error is passed through and a result enables saving`() {
        val failed = PatchUiMapper.map(PatchWorkspaceState(error = "The build failed: x"))
        assertEquals("The build failed: x", failed.error)
        assertFalse(failed.canSave)
        val built = PatchUiMapper.map(PatchWorkspaceState(provenance = provenance()))
        assertTrue(built.canSave)
        assertNotNull(built.result)
    }

    // --- the result

    @Test
    fun `an unsigned build has no verification line`() {
        val r = PatchUiMapper.result(provenance(signed = false), null)
        assertEquals(PatchResultUi(2, false, null, sha, 1234, emptyList()), r)
    }

    @Test
    fun `a verified build names the schemes, the API and the signer`() {
        val v = verified(34, ApkSignatureScheme.V2, ApkSignatureScheme.V3)
        val text = PatchUiMapper.result(provenance(signed = true, verification = v), null).verification!!
        assertEquals("Verified (v2, v3) on Android API 34 · signer 0123456789abcdef", text)
    }

    @Test
    fun `an unverified or unchecked signature is not called verified`() {
        val bad = ApkSignatureVerification(34, ApkSignatureStatus.NOT_VERIFIED, errorCount = 2)
        assertEquals(
            "Not verified: the check found 2 errors · signer 0123456789abcdef",
            PatchUiMapper.verification(provenance(signed = true, verification = bad)),
        )
        val one = ApkSignatureVerification(34, ApkSignatureStatus.NOT_VERIFIED, errorCount = 1)
        assertTrue(PatchUiMapper.verification(provenance(signed = true, verification = one))!!.contains("1 error ·"))
        val unavailable = ApkSignatureVerification(34, ApkSignatureStatus.UNAVAILABLE)
        assertEquals(
            "Could not be checked on this device · signer 0123456789abcdef",
            PatchUiMapper.verification(provenance(signed = true, verification = unavailable)),
        )
        assertEquals("Signed, but the signature was not checked", PatchUiMapper.verification(provenance(signed = true, verification = null)))
    }

    @Test
    fun `the verification works without a recorded signer`() {
        val text = PatchUiMapper.verification(provenance(signed = true, verification = verified(30, ApkSignatureScheme.V1), signers = emptyList()))
        assertEquals("Verified (v1) on Android API 30", text)
    }

    @Test
    fun `the change count is the number of applied operations and the hash and size are carried whole`() {
        val r = PatchUiMapper.result(provenance(changes = 5), null)
        assertEquals(5, r.changes)
        assertEquals(sha, r.outputSha256)
        assertEquals(1234L, r.outputBytes)
    }

    // --- the comparison

    @Test
    fun `no comparison gives no lines`() {
        assertEquals(emptyList<String>(), PatchUiMapper.comparisonLines(null))
    }

    @Test
    fun `an identical output says so and nothing else`() {
        assertEquals(listOf("The output is identical to the input."), PatchUiMapper.comparisonLines(comparison(identical = true)))
    }

    @Test
    fun `a comparison with nothing changed names what it covers`() {
        val lines = PatchUiMapper.comparisonLines(comparison(listOf(change("classes.dex", BuildEntryChangeKind.UNCHANGED))))
        assertEquals(listOf("No manifest, code or native-library entry differs (other files are not compared)."), lines)
    }

    @Test
    fun `changed entries are counted and listed`() {
        val lines = PatchUiMapper.comparisonLines(
            comparison(
                listOf(
                    change("AndroidManifest.xml", BuildEntryChangeKind.UNCHANGED),
                    change("classes.dex", BuildEntryChangeKind.MODIFIED),
                    change("classes2.dex", BuildEntryChangeKind.ADDED),
                    change("lib/arm64-v8a/libx.so", BuildEntryChangeKind.REMOVED),
                ),
            ),
        )
        assertEquals(
            listOf("Entries changed: 1 modified, 1 added, 1 removed.", "Modified classes.dex", "Added classes2.dex", "Removed lib/arm64-v8a/libx.so"),
            lines,
        )
    }

    @Test
    fun `a long list of changes is cut, and says how many are left`() {
        val entries = (1..12).map { change("lib/arm64-v8a/lib$it.so", BuildEntryChangeKind.MODIFIED) }
        val lines = PatchUiMapper.comparisonLines(comparison(entries))
        assertEquals("Entries changed: 12 modified.", lines.first())
        assertEquals("and 4 more changed entries", lines.last())
        assertEquals(1 + 8 + 1, lines.size)
    }

    @Test
    fun `unknowns and an incomplete entry list are reported as such, never as unchanged`() {
        val lines = PatchUiMapper.comparisonLines(
            comparison(listOf(change("classes.dex", BuildEntryChangeKind.UNKNOWN), change("classes2.dex", BuildEntryChangeKind.UNKNOWN)), complete = false),
        )
        assertTrue(lines.contains("2 entries could not be compared."))
        assertTrue(lines.contains("The entry list was incomplete, so added or removed files may be missing."))
        val single = PatchUiMapper.comparisonLines(comparison(listOf(change("classes.dex", BuildEntryChangeKind.UNKNOWN))))
        assertTrue(single.contains("1 entry could not be compared."))
    }

    @Test
    fun `security changes are written out`() {
        val security = BuildSecurityChanges(
            properties = listOf(BuildSecurityChange("Debuggable", "false", "true")),
            permissionsAdded = listOf("android.permission.INTERNET"),
            permissionsRemoved = listOf("android.permission.CAMERA"),
            signerFingerprintsMatch = false,
        )
        val lines = PatchUiMapper.comparisonLines(comparison(listOf(change("AndroidManifest.xml", BuildEntryChangeKind.MODIFIED)), security = security))
        assertTrue(lines.contains("Debuggable: false became true"))
        assertTrue(lines.contains("Permission added: android.permission.INTERNET"))
        assertTrue(lines.contains("Permission removed: android.permission.CAMERA"))
        assertTrue(lines.contains("Signing certificate: differs from the input."))
    }

    @Test
    fun `a matching signing certificate is stated and an unknown one is not`() {
        fun lines(match: Boolean?) = PatchUiMapper.comparisonLines(
            comparison(security = BuildSecurityChanges(emptyList(), null, null, match)),
        )
        assertTrue(lines(true).contains("Signing certificate: same as the input."))
        assertTrue(lines(null).none { it.startsWith("Signing certificate") })
    }

    @Test
    fun `many permissions are summarised`() {
        val added = (1..8).map { "android.permission.P$it" }
        val lines = PatchUiMapper.comparisonLines(comparison(security = BuildSecurityChanges(emptyList(), added, null, null)))
        assertEquals(5, lines.count { it.startsWith("Permission added:") })
        assertTrue(lines.contains("and 3 more permissions added"))
    }

    @Test
    fun `the comparison never exceeds its line budget`() {
        val security = BuildSecurityChanges(
            properties = (1..30).map { BuildSecurityChange("P$it", "a", "b") }, permissionsAdded = null, permissionsRemoved = null,
            signerFingerprintsMatch = null,
        )
        val lines = PatchUiMapper.comparisonLines(comparison(listOf(change("classes.dex", BuildEntryChangeKind.MODIFIED)), security = security))
        assertEquals(PatchUiMapper.MAX_COMPARISON_LINES, lines.size)
        assertTrue(lines.last().startsWith("and "))
    }

    // --- messages

    @Test
    fun `a patch set is rejected with the validator's own message`() {
        assertEquals("Unsupported format", PatchMessages.patchSetRejection(IllegalArgumentException("Unsupported format")))
        assertEquals("Operation 3 has unexpected fields", PatchMessages.patchSetRejection(IllegalArgumentException("Operation 3 has unexpected fields")))
    }

    @Test
    fun `a rejection without a useful message points at the format`() {
        listOf(null, "", "Failed requirement.", "Required value was null.").forEach {
            val text = PatchMessages.patchSetRejection(IllegalArgumentException(it))
            assertTrue(text, text.startsWith("The document does not follow the rifling-patch-set-1 format"))
        }
        assertTrue(PatchMessages.patchSetRejection(IllegalArgumentException("Failed requirement.")).contains("(Failed requirement.)"))
    }

    @Test
    fun `a rejection is at most 200 characters`() {
        assertEquals(200, PatchMessages.patchSetRejection(IllegalArgumentException("x".repeat(500))).length)
    }

    @Test
    fun `file failures say what was being done and why`() {
        assertEquals(
            "Could not use that APK: it is larger than the 128 MiB limit.",
            PatchMessages.failure("Could not use that APK", DocumentTooLargeException(128L * 1024 * 1024)),
        )
        assertEquals(
            "Could not read the patch set: access to the document was refused.",
            PatchMessages.failure("Could not read the patch set", SecurityException("denied")),
        )
        assertEquals(
            "Could not save the patched APK: the document could not be read or written (disk full).",
            PatchMessages.failure("Could not save the patched APK", IOException("disk full")),
        )
        assertEquals(
            "Could not use that keystore: the document could not be read or written.",
            PatchMessages.failure("Could not use that keystore", IOException()),
        )
        assertEquals(
            "Could not save the provenance record: Nothing to save.",
            PatchMessages.failure("Could not save the provenance record", IllegalStateException("Nothing to save")),
        )
        assertEquals("Could not do it: an unexpected error.", PatchMessages.failure("Could not do it", IllegalStateException()))
    }

    @Test
    fun `a wrong keystore passphrase has its own sentence`() {
        val wrong = "The keystore passphrase is wrong, or the file is not a PKCS#12 keystore."
        assertEquals(wrong, PatchMessages.build(IOException("keystore password was incorrect")))
        assertEquals(wrong, PatchMessages.build(IOException("PKCS12 key store mac invalid - wrong password or corrupted file.")))
        assertEquals(wrong, PatchMessages.build(UnrecoverableKeyException("Cannot recover key: bad passphrase")))
    }

    @Test
    fun `other build failures keep the builder's explanation`() {
        assertEquals(
            "The build failed: expected bytes differ at offset 120",
            PatchMessages.build(IllegalArgumentException("expected bytes differ at offset 120")),
        )
        assertEquals("The build failed.", PatchMessages.build(IllegalArgumentException("Failed requirement.")))
        assertEquals("The build failed.", PatchMessages.build(IllegalStateException()))
        assertEquals(
            "The keystore holds several keys. Enter the key alias. Choose one of: a, b",
            PatchMessages.build(IllegalArgumentException("Choose one of: a, b")),
        )
        assertEquals(200, PatchMessages.build(IllegalArgumentException("y".repeat(900))).length)
    }

    @Test
    fun `a build message never carries the typed secrets`() {
        // Messages are built from the exception only; the passphrase and alias are never passed in. Pin that, so it cannot drift.
        val methods = PatchMessages::class.java.declaredMethods.filter { it.name in setOf("build", "failure", "patchSetRejection") }
        assertTrue(methods.isNotEmpty())
        methods.forEach { m -> assertTrue(m.name, m.parameterTypes.none { it == CharArray::class.java }) }
    }

    // --- state

    @Test
    fun `no state type holds a secret`() {
        val forbidden = Regex("\\b(passphrase|password|secret|credential|token|key(?!store))\\b", RegexOption.IGNORE_CASE)
        listOf(PatchWorkspaceState::class.java, PatchUiState::class.java, PatchResultUi::class.java, PatchNotice::class.java).forEach { type ->
            type.declaredFields.forEach { f ->
                assertFalse("${type.simpleName}.${f.name}", forbidden.containsMatchIn(f.name))
            }
        }
    }

    @Test
    fun `the plain section's one-line summaries are kept`() {
        val state = PatchWorkspaceState(bundle = PatchSetUi("p1", 4, "desc"), provenance = provenance(signed = true, verification = verified(34, ApkSignatureScheme.V2)))
        assertEquals("p1: 4 operations — desc", state.bundleSummary)
        assertEquals("2 changes · signed, VERIFIED · output SHA-256 $sha", state.result)
        assertTrue(state.canSave)
        assertEquals("2 changes · unsigned · output SHA-256 $sha", PatchWorkspaceState(provenance = provenance()).result)
        assertNull(PatchWorkspaceState().result)
        assertFalse(PatchWorkspaceState().canSave)
    }

    @Test
    fun `a notice carries its kind so the route can show it as the right message`() {
        val n = PatchNotice(7, UiMessage.Kind.Done, "Saved")
        assertEquals(UiMessage.Kind.Done, n.kind)
        assertEquals(7L, n.seq)
    }
}
