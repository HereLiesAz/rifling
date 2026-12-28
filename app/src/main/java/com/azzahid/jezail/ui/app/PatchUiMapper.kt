package com.azzahid.jezail.ui.app

import com.azzahid.jezail.core.data.models.ApkSignatureScheme
import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.ApkSignatureVerification
import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.BuildEntryChangeKind
import com.azzahid.jezail.core.data.models.PatchProvenance
import com.azzahid.jezail.features.managers.FridaLifecycleHook
import com.azzahid.jezail.ui.model.PatchResultUi
import com.azzahid.jezail.ui.model.ManifestComponentUi
import com.azzahid.jezail.ui.model.ResourceValueUi
import com.azzahid.jezail.ui.model.ResourceDensityFamilyUi
import com.azzahid.jezail.ui.model.AdaptiveIconLayerUi
import com.azzahid.jezail.ui.model.ManifestIntentFilterComponentUi
import com.azzahid.jezail.ui.model.ManifestActivityAliasTargetsUi
import com.azzahid.jezail.ui.model.PatchTaskUi
import com.azzahid.jezail.ui.model.PatchSetUi
import com.azzahid.jezail.ui.model.PatchUiState
import com.azzahid.jezail.ui.model.PickedFile
import com.azzahid.jezail.ui.model.UiMessage
import java.io.IOException
import java.security.UnrecoverableKeyException

// Pure (no android.* imports): the patch workspace state, how it maps to the stateless Patch screen, and the plain-words text for every
// way a step can fail. The view model owns the files; this file owns what the user is told about them.

/**
 * One message for the route to hand to the app's notice slot. [seq] makes two identical messages distinct and lets the route report
 * that it has shown one ([PatchWorkspaceViewModel.noticeShown]), so a message is shown once, not again on every return to the screen.
 */
data class PatchNotice(val seq: Long, val kind: UiMessage.Kind, val text: String)

/**
 * What the patch workspace holds. It never holds the keystore passphrase or alias: those travel only inside
 * [com.azzahid.jezail.ui.screens.patch.SigningSecrets] and the char array handed to the build.
 */
data class PatchWorkspaceState(
    val apkName: String? = null,
    val apkSelectionId: String? = null,
    val bundle: PatchSetUi? = null,
    val bundleError: String? = null,
    /** The chosen patch-set document as text, when it is small enough to edit on screen; null otherwise. */
    val bundleText: String? = null,
    val keystoreName: String? = null,
    /** Any operation (copying a file, building, saving) is running; one runs at a time. */
    val busy: Boolean = false,
    /** The running operation is the build itself. Only the Build action looks busy for it. */
    val building: Boolean = false,
    val error: String? = null,
    val provenance: PatchProvenance? = null,
    val comparison: BuildComparison? = null,
    val notice: PatchNotice? = null,
    /** The step that is running and how far it has got; null when none is. */
    val task: PatchTaskUi? = null,
    val suggestedPatchSetText: String? = null,
    val suggestionCount: Int = 0,
    val manifestDefaults: com.azzahid.jezail.ui.model.ManifestDefaults? = null,
    val rootGranted: Boolean = false,
    val installedApps: List<com.azzahid.jezail.ui.model.InstalledAppUi> = emptyList(),
    val gadgetApplicationClass: String? = null,
    val gadgetCandidates: List<FridaLifecycleHook> = emptyList(),
    val gadgetDiscoveryError: String? = null,
    val resourceCandidates: List<String> = emptyList(),
    val manifestComponents: List<ManifestComponentUi> = emptyList(),
    val resourceValues: List<ResourceValueUi> = emptyList(),
    val resourceFamilies: List<ResourceDensityFamilyUi> = emptyList(),
    val adaptiveIconLayers: List<AdaptiveIconLayerUi> = emptyList(),
    val manifestIntentFilterComponents: List<ManifestIntentFilterComponentUi> = emptyList(),
    val manifestActivityAliasTargets: ManifestActivityAliasTargetsUi? = null,
    val projects: List<com.azzahid.jezail.core.data.DeveloperProjectEntry> = emptyList(),
    /** The project this workspace's patch-set text was last saved to or opened from, if any. */
    val openProjectId: String? = null,
) {
    /** One line for the previous (plain) workspace section. */
    val bundleSummary: String? get() = bundle?.let { "${it.id}: ${it.operations} operations — ${it.description}" }

    /** One line for the previous (plain) workspace section. */
    val result: String?
        get() = provenance?.let { p ->
            "${p.applied.size} changes · ${if (p.signed) "signed, " + (p.signatureVerification?.status?.name ?: "unverified") else "unsigned"} · " +
                "output SHA-256 ${p.outputSha256}"
        }

    val canSave: Boolean get() = provenance != null
}

/** A chosen document is larger than the cap for its kind. */
class DocumentTooLargeException(val maxBytes: Long) : IllegalArgumentException("Document exceeds the size limit")

internal object PatchUiMapper {
    /** Longest patch-set description the screen is given; the document may carry more. */
    const val MAX_DESCRIPTION = 300

    /** Most lines of the build comparison shown on the result. The full comparison is in the saved provenance. */
    const val MAX_COMPARISON_LINES = 20
    private const val MAX_CHANGED_ENTRIES = 8
    private const val MAX_PERMISSIONS = 5

    fun map(state: PatchWorkspaceState): PatchUiState = PatchUiState(
        apk = state.apkName?.let { PickedFile(it, state.apkSelectionId.orEmpty()) },
        patchSet = state.bundle?.let { it.copy(description = clip(it.description, MAX_DESCRIPTION)) },
        patchSetError = state.bundleError?.let { clip(it, PatchMessages.MAX_MESSAGE) },
        patchSetText = state.bundleText,
        suggestedPatchSetText = state.suggestedPatchSetText,
        suggestionCount = state.suggestionCount,
        manifestDefaults = state.manifestDefaults,
        rootGranted = state.rootGranted,
        installedApps = state.installedApps,
        gadgetApplicationClass = state.gadgetApplicationClass,
        gadgetCandidates = state.gadgetCandidates,
        gadgetDiscoveryError = state.gadgetDiscoveryError?.let { clip(it, PatchMessages.MAX_MESSAGE) },
        resourceCandidates = state.resourceCandidates,
        manifestComponents = state.manifestComponents,
        resourceValues = state.resourceValues,
        resourceFamilies = state.resourceFamilies,
        adaptiveIconLayers = state.adaptiveIconLayers,
        manifestIntentFilterComponents = state.manifestIntentFilterComponents,
        manifestActivityAliasTargets = state.manifestActivityAliasTargets,
        keystore = state.keystoreName?.let(::PickedFile),
        working = state.building,
        error = state.error,
        result = state.provenance?.let { result(it, state.comparison) },
        canSave = state.provenance != null,
        task = state.task,
        projects = state.projects,
        openProjectId = state.openProjectId,
    )

    fun result(provenance: PatchProvenance, comparison: BuildComparison?): PatchResultUi = PatchResultUi(
        changes = provenance.applied.size,
        signed = provenance.signed,
        verification = verification(provenance),
        outputSha256 = provenance.outputSha256,
        outputBytes = provenance.outputBytes,
        comparison = comparisonLines(comparison),
    )

    /** The signature check on the output in words, or null when the build is unsigned. */
    fun verification(provenance: PatchProvenance): String? {
        if (!provenance.signed) return null
        val v = provenance.signatureVerification ?: return "Signed, but the signature was not checked"
        val signer = provenance.signerCertificateSha256.firstOrNull()?.take(16)?.let { " · signer $it" }.orEmpty()
        return when (v.status) {
            ApkSignatureStatus.VERIFIED -> "Verified (${schemes(v)}) on Android API ${v.checkedApi}$signer"
            ApkSignatureStatus.NOT_VERIFIED ->
                "Not verified" + (v.errorCount?.takeIf { it > 0 }?.let { ": the check found $it error${if (it == 1) "" else "s"}" } ?: "") + signer
            ApkSignatureStatus.UNAVAILABLE -> "Could not be checked on this device$signer"
        }
    }

    private fun schemes(v: ApkSignatureVerification): String =
        v.verifiedSchemes.joinToString(", ") {
            when (it) {
                ApkSignatureScheme.V1 -> "v1"
                ApkSignatureScheme.V2 -> "v2"
                ApkSignatureScheme.V3 -> "v3"
                ApkSignatureScheme.V3_1 -> "v3.1"
            }
        }

    /**
     * What differs between the input and the output, in sentences. The comparison only covers the manifest, code and native-library
     * entries, and says so; unknowns are reported as unknown, never as unchanged.
     */
    fun comparisonLines(c: BuildComparison?): List<String> {
        if (c == null) return emptyList()
        if (c.identicalArchives) return listOf("The output is identical to the input.")
        val lines = mutableListOf<String>()
        val changed = c.entries.filter {
            it.kind == BuildEntryChangeKind.MODIFIED || it.kind == BuildEntryChangeKind.ADDED || it.kind == BuildEntryChangeKind.REMOVED
        }
        if (changed.isEmpty()) {
            lines += "No manifest, code or native-library entry differs (other files are not compared)."
        } else {
            val counts = listOf(
                BuildEntryChangeKind.MODIFIED to "modified", BuildEntryChangeKind.ADDED to "added", BuildEntryChangeKind.REMOVED to "removed",
            ).mapNotNull { (kind, word) -> changed.count { it.kind == kind }.takeIf { it > 0 }?.let { "$it $word" } }
            lines += "Entries changed: ${counts.joinToString(", ")}."
            changed.take(MAX_CHANGED_ENTRIES).forEach {
                lines += when (it.kind) {
                    BuildEntryChangeKind.ADDED -> "Added ${it.path}"
                    BuildEntryChangeKind.REMOVED -> "Removed ${it.path}"
                    else -> "Modified ${it.path}"
                }
            }
            if (changed.size > MAX_CHANGED_ENTRIES) lines += "and ${changed.size - MAX_CHANGED_ENTRIES} more changed entries"
        }
        val unknown = c.entries.count { it.kind == BuildEntryChangeKind.UNKNOWN }
        if (unknown > 0) lines += "$unknown entr${if (unknown == 1) "y" else "ies"} could not be compared."
        if (!c.entryListsComplete) lines += "The entry list was incomplete, so added or removed files may be missing."
        c.securityChanges?.let { s ->
            s.properties.forEach { lines += "${it.property}: ${it.baseline} became ${it.candidate}" }
            permissionLines("added", s.permissionsAdded, lines)
            permissionLines("removed", s.permissionsRemoved, lines)
            when (s.signerFingerprintsMatch) {
                true -> lines += "Signing certificate: same as the input."
                false -> lines += "Signing certificate: differs from the input."
                null -> Unit
            }
        }
        return if (lines.size <= MAX_COMPARISON_LINES) lines
        else lines.take(MAX_COMPARISON_LINES - 1) + "and ${lines.size - (MAX_COMPARISON_LINES - 1)} more lines in the provenance record"
    }

    private fun permissionLines(change: String, names: List<String>?, out: MutableList<String>) {
        if (names.isNullOrEmpty()) return
        names.take(MAX_PERMISSIONS).forEach { out += "Permission $change: $it" }
        if (names.size > MAX_PERMISSIONS) out += "and ${names.size - MAX_PERMISSIONS} more permissions $change"
    }

    internal fun clip(text: String, max: Int): String = if (text.length <= max) text else text.take(max - 1) + "…"
}

/** What the user is told when a step of the patch workspace is refused or fails. Never contains a passphrase, alias or key material. */
internal object PatchMessages {
    /** The longest message the screen shows next to a step. */
    const val MAX_MESSAGE = 200

    const val BUSY = "Another step is still running. Wait for it to finish, then try again."
    const val CHOOSE_FIRST = "Choose an APK and a valid patch set first."
    const val DISCARD_BUSY = "A step is still running. Wait for it to finish before discarding the workspace."
    const val RESTORED = "Restored the patched APK that was built before the app was closed. Save it or discard it."

    private val unhelpful = setOf("Failed requirement.", "Required value was null.", "Check failed.")

    /** Why the patch-set document was rejected: the validator's own message, or a pointer to the format when it has none. */
    fun patchSetRejection(e: IllegalArgumentException): String {
        val message = e.message?.trim().orEmpty()
        val text = if (message.isEmpty() || message in unhelpful) {
            "The document does not follow the rifling-patch-set-1 format" + (message.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "") + "."
        } else message
        return PatchUiMapper.clip(text, MAX_MESSAGE)
    }

    /** A failure while copying, reading or saving a file. [subject] says what was being done, for example "Could not read the APK". */
    fun failure(subject: String, e: Exception): String {
        val reason = when {
            e is DocumentTooLargeException -> "it is larger than the ${e.maxBytes / (1024 * 1024)} MiB limit"
            e is SecurityException -> "access to the document was refused"
            e is IOException -> "the document could not be read or written" + (e.message?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
            else -> e.message?.takeIf { it.isNotBlank() && it !in unhelpful } ?: "an unexpected error"
        }
        val sentence = "$subject: $reason"
        return PatchUiMapper.clip(if (sentence.endsWith(".")) sentence else "$sentence.", MAX_MESSAGE)
    }

    /** A build failure. A wrong passphrase gets its own sentence; everything else keeps the builder's own explanation. */
    fun build(e: Exception): String {
        val message = e.message.orEmpty()
        val wrongPassphrase = (e is IOException || e is UnrecoverableKeyException) &&
            Regex("password|passphrase|mac (check|invalid)", RegexOption.IGNORE_CASE).containsMatchIn(message)
        return when {
            wrongPassphrase -> "The keystore passphrase is wrong, or the file is not a PKCS#12 keystore."
            message.startsWith("Choose one of:") -> "The keystore holds several keys. Enter the key alias. $message"
            message.isBlank() || message in unhelpful -> "The build failed."
            else -> PatchUiMapper.clip("The build failed: $message", MAX_MESSAGE)
        }
    }
}
