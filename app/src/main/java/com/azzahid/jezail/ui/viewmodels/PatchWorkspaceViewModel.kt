package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.azzahid.jezail.features.managers.KeystoreSigner
import com.azzahid.jezail.features.managers.PatchBuild
import com.azzahid.jezail.features.managers.PatchWorkspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream

/**
 * Patch workspace for developer-owned or explicitly authorized APKs: the operator chooses the APK, a patch-set
 * document and optionally a PKCS#12 keystore, builds, then saves the patched APK and its provenance. Everything
 * is copied to private scratch storage and deleted afterwards; the passphrase is held in memory only for the build.
 */
class PatchWorkspaceViewModel(application: Application) : AndroidViewModel(application) {

    data class State(
        val apkName: String? = null,
        val bundleSummary: String? = null,
        val bundleError: String? = null,
        val keystoreName: String? = null,
        val busy: Boolean = false,
        val error: String? = null,
        val result: String? = null,
        val canSave: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val scratch = File(application.cacheDir, "patch-workspace")
    private var apk: File? = null
    private var bundleBytes: ByteArray? = null
    private var keystore: File? = null
    private var build: PatchBuild? = null

    private fun resolver() = getApplication<Application>().contentResolver

    private fun displayName(uri: Uri): String =
        runCatching {
            resolver().query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "selected document"

    private fun copyBounded(input: InputStream, target: File, max: Long) {
        target.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= max) { "Document exceeds the size limit" }
                out.write(buffer, 0, n)
            }
        }
    }

    /** Starts [block] unless another operation is running; returns whether it was started. */
    private fun run(block: suspend () -> Unit): Boolean {
        if (_state.value.busy) return false
        _state.value = _state.value.copy(busy = true, error = null)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message?.take(200) ?: "Operation failed")
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
        return true
    }

    fun chooseApk(uri: Uri) = run {
        scratch.mkdirs()
        val target = File(scratch, "input.apk")
        checkNotNull(resolver().openInputStream(uri)).use { copyBounded(it, target, StaticArtifactReader.MAX_ARCHIVE_BYTES) }
        apk = target
        discardBuild()
        _state.value = _state.value.copy(apkName = displayName(uri))
    }

    fun chooseBundle(uri: Uri) = run {
        val bytes = checkNotNull(resolver().openInputStream(uri)).use { it.readBytes().also { b -> require(b.size <= PatchBundleReader.MAX_BYTES) } }
        discardBuild()
        try {
            val bundle = PatchBundleReader.read(bytes)
            bundleBytes = bytes
            _state.value = _state.value.copy(
                bundleSummary = "${bundle.patchSet.id}: ${bundle.patchSet.ops.size} operations — ${bundle.patchSet.description}",
                bundleError = null
            )
        } catch (e: IllegalArgumentException) {
            bundleBytes = null
            _state.value = _state.value.copy(bundleSummary = null, bundleError = e.message?.take(200) ?: "Invalid patch set")
        }
    }

    fun chooseKeystore(uri: Uri) = run {
        scratch.mkdirs()
        val target = File(scratch, "signing.p12")
        checkNotNull(resolver().openInputStream(uri)).use { copyBounded(it, target, KeystoreSigner.MAX_KEYSTORE_BYTES) }
        keystore = target
        discardBuild()
        _state.value = _state.value.copy(keystoreName = displayName(uri))
    }

    fun clearKeystore() {
        keystore?.delete()
        keystore = null
        _state.value = _state.value.copy(keystoreName = null)
    }

    /** The caller hands over the passphrase array; it is cleared here whatever happens. */
    fun build(passphrase: CharArray, alias: String) {
        val input = apk
        val bundle = bundleBytes
        val key = keystore
        if (input == null || bundle == null) {
            passphrase.fill('\u0000')
            _state.value = _state.value.copy(error = "Choose an APK and a valid patch set first.")
            return
        }
        val started = run {
            try {
                discardBuild()
                val result = PatchWorkspace.build(
                    input, bundle, key, if (key != null) passphrase else null, alias, File(scratch, "out")
                )
                build = result
                val p = result.provenance
                Audit.record(
                    "patch.build", "success",
                    mapOf("patchSet" to p.patchSetId, "input" to p.inputSha256, "output" to p.outputSha256, "signed" to p.signed.toString())
                )
                _state.value = _state.value.copy(
                    result = "${p.applied.size} changes · ${if (p.signed) "signed, " + (p.signatureVerification?.status?.name ?: "unverified")
                    else "unsigned"} · output SHA-256 ${p.outputSha256}",
                    canSave = true
                )
            } catch (e: Exception) {
                Audit.record("patch.build", "failure")
                throw e
            } finally {
                passphrase.fill('\u0000')
                // The keystore copy has served its purpose; remove it from scratch storage.
                key?.delete()
                if (key != null && keystore == key) {
                    keystore = null
                    _state.value = _state.value.copy(keystoreName = null)
                }
            }
        }
        // If another operation was running the block never started: the passphrase must still not linger.
        if (!started) passphrase.fill('\u0000')
    }

    fun saveApk(uri: Uri) = run {
        val out = checkNotNull(build) { "Nothing to save" }.output
        checkNotNull(resolver().openOutputStream(uri, "wt")).use { stream -> out.inputStream().use { it.copyTo(stream) } }
    }

    fun saveProvenance(uri: Uri) = run {
        val json = checkNotNull(build) { "Nothing to save" }.provenanceJson
        checkNotNull(resolver().openOutputStream(uri, "wt")).use { it.write(json.toByteArray(Charsets.UTF_8)) }
    }

    private fun discardBuild() {
        build?.output?.delete()
        build = null
        _state.value = _state.value.copy(result = null, canSave = false)
    }

    /** Forget everything and delete all scratch files. */
    fun clear() {
        scratch.deleteRecursively()
        apk = null; bundleBytes = null; keystore = null; build = null
        _state.value = State()
    }

    override fun onCleared() {
        scratch.deleteRecursively()
        super.onCleared()
    }
}
