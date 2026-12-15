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
import com.azzahid.jezail.features.managers.SplitApkMerger
import com.azzahid.jezail.ui.app.DocumentTooLargeException
import com.azzahid.jezail.ui.app.PatchMessages
import com.azzahid.jezail.ui.app.PatchNotice
import com.azzahid.jezail.ui.app.PatchResultStore
import com.azzahid.jezail.ui.app.PatchWorkspaceState
import com.azzahid.jezail.ui.model.PatchSetUi
import com.azzahid.jezail.ui.model.UiMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Patch workspace for developer-owned or explicitly authorized APKs: the operator chooses the APK, a patch-set
 * document and optionally a PKCS#12 keystore, builds, then saves the patched APK and its provenance. The chosen files are copied to
 * private scratch storage (cache) and deleted afterwards; the passphrase is held in memory only for the build.
 *
 * The built APK and its provenance are kept under the no-backup files directory until they are discarded or the user leaves, so a
 * process death between building and saving does not lose them; [state] shows them again when the workspace is next opened.
 */
class PatchWorkspaceViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(PatchWorkspaceState())
    val state: StateFlow<PatchWorkspaceState> = _state.asStateFlow()

    private val scratch = File(application.cacheDir, "patch-workspace")
    /** The built APK and its provenance; survives process death, unlike [scratch]. */
    private val resultDir = File(application.noBackupFilesDir, "patch-result")
    // Written by the step that is running (on IO), read by the next one: volatile, since steps never overlap.
    @Volatile private var apk: File? = null
    @Volatile private var bundleBytes: ByteArray? = null
    @Volatile private var keystore: File? = null
    @Volatile private var build: PatchBuild? = null
    private val running = AtomicBoolean(false)
    private var noticeSeq = 0L

    init {
        // Inputs from an earlier process cannot be used again, and a keystore copy must not outlive its build: clear them, then bring
        // back the unsaved result, if the earlier process left one.
        run(visible = false) {
            scratch.deleteRecursively()
            PatchResultStore.restore(resultDir)?.let { restored ->
                build = restored
                _state.update {
                    it.copy(provenance = restored.provenance, comparison = restored.comparison, notice = notice(UiMessage.Kind.Attention, PatchMessages.RESTORED))
                }
            }
        }
    }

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
                if (total > max) throw DocumentTooLargeException(max)
                out.write(buffer, 0, n)
            }
        }
    }

    /** Read a whole document into memory, refusing one over [max] bytes before it is all read. */
    private fun readBounded(input: InputStream, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > max) throw DocumentTooLargeException(max)
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun notice(kind: UiMessage.Kind, text: String) = PatchNotice(++noticeSeq, kind, text)

    /** The route reports that it has shown the notice with this [seq]; a newer notice is kept. */
    fun noticeShown(seq: Long) {
        _state.update { if (it.notice?.seq == seq) it.copy(notice = null) else it }
    }

    private fun problem(text: String) {
        _state.update { it.copy(error = text, notice = notice(UiMessage.Kind.Problem, text)) }
    }

    /**
     * Starts [block] unless another operation is running; returns whether it was started. A failure is shown as [subject] plus the cause,
     * both on the workspace and as a notice. With [visible] false the operation runs without marking the workspace busy.
     */
    private fun run(
        subject: String = "The step failed",
        visible: Boolean = true,
        building: Boolean = false,
        block: suspend () -> Unit,
    ): Boolean {
        if (!running.compareAndSet(false, true)) return false
        if (visible) _state.update { it.copy(busy = true, building = building, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem(if (building) PatchMessages.build(e) else PatchMessages.failure(subject, e))
            } finally {
                if (visible) _state.update { it.copy(busy = false, building = false) }
                running.set(false)
            }
        }
        return true
    }

    fun chooseApk(uri: Uri): Boolean = chooseApks(listOf(uri))

    /**
     * Use one APK, a base APK with its split APKs, or a bundle (`.apks`, `.xapk`, `.apkm`). Several APKs are merged into one
     * ([SplitApkMerger]); a single plain APK is only copied. The merged APK is what the patch set binds to, so its manifest hash,
     * not the originals', is what an authored patch set records.
     */
    fun chooseApks(uris: List<Uri>): Boolean = run("Could not use that APK") {
        require(uris.isNotEmpty()) { "Choose an APK, a base APK with its splits, or a bundle (.apks, .xapk, .apkm)." }
        require(uris.size <= SplitApkMerger.MAX_FILES) { "Choose at most ${SplitApkMerger.MAX_FILES} files." }
        scratch.mkdirs()
        val inputs = File(scratch, "inputs").apply { deleteRecursively(); mkdirs() }
        val names = ArrayList<String>()
        var total = 0L
        uris.forEachIndexed { i, uri ->
            val name = displayName(uri)
            names += name
            val copy = File(inputs, "$i-${name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)}")
            checkNotNull(resolver().openInputStream(uri)).use { copyBounded(it, copy, SplitApkMerger.MAX_FILE_BYTES) }
            total += copy.length()
            if (total > SplitApkMerger.MAX_TOTAL_BYTES) throw DocumentTooLargeException(SplitApkMerger.MAX_TOTAL_BYTES)
        }
        val target = File(scratch, "input.apk")
        val merged = try {
            SplitApkMerger.merge(inputs.listFiles()!!.sortedBy { it.name.substringBefore('-').toInt() }, target, File(scratch, "merge"))
        } catch (_: OutOfMemoryError) {
            throw IllegalStateException("The device ran out of memory merging these APKs. Merge them on a computer with tools/apk-tool and choose the result.")
        } finally {
            inputs.deleteRecursively()
        }
        if (target.length() > StaticArtifactReader.MAX_ARCHIVE_BYTES) {
            target.delete()
            throw DocumentTooLargeException(StaticArtifactReader.MAX_ARCHIVE_BYTES)
        }
        apk = target
        discardBuild()
        val label = if (merged.merged) "${names.first()} (${merged.summary()})" else names.first()
        _state.update { it.copy(apkName = label) }
    }

    fun chooseBundle(uri: Uri): Boolean = run("Could not read the patch set") {
        val bytes = checkNotNull(resolver().openInputStream(uri)).use { readBounded(it, PatchBundleReader.MAX_BYTES.toLong()) }
        discardBuild()
        try {
            val bundle = PatchBundleReader.read(bytes)
            bundleBytes = bytes
            _state.update {
                it.copy(bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description), bundleError = null)
            }
        } catch (e: IllegalArgumentException) {
            bundleBytes = null
            val reason = PatchMessages.patchSetRejection(e)
            _state.update {
                it.copy(bundle = null, bundleError = reason, notice = notice(UiMessage.Kind.Problem, "Patch set rejected: $reason"))
            }
        }
    }

    fun chooseKeystore(uri: Uri): Boolean = run("Could not use that keystore") {
        scratch.mkdirs()
        val target = File(scratch, "signing.p12")
        checkNotNull(resolver().openInputStream(uri)).use { copyBounded(it, target, KeystoreSigner.MAX_KEYSTORE_BYTES) }
        keystore = target
        discardBuild()
        _state.update { it.copy(keystoreName = displayName(uri)) }
    }

    fun clearKeystore() {
        keystore?.delete()
        keystore = null
        _state.update { it.copy(keystoreName = null) }
    }

    /**
     * The caller hands over the passphrase array; it is cleared here whatever happens. Neither it nor the alias is stored, logged or
     * audited, and no message built from a failure contains them.
     */
    fun build(passphrase: CharArray, alias: String) {
        val input = apk
        val bundle = bundleBytes
        val key = keystore
        if (input == null || bundle == null) {
            passphrase.fill('\u0000')
            problem(PatchMessages.CHOOSE_FIRST)
            return
        }
        val started = run(building = true) {
            try {
                discardBuild()
                // The APK is written straight into the directory that survives process death; the provenance follows once it exists.
                val result = PatchWorkspace.build(input, bundle, key, if (key != null) passphrase else null, alias, resultDir)
                build = result
                // Keeping the result across a restart is a convenience: if it cannot be written, the build itself still stands.
                try {
                    PatchResultStore.commit(resultDir, result)
                } catch (_: Exception) {
                    // Not kept across a restart; the build is still in memory and can be saved now.
                }
                val p = result.provenance
                Audit.record(
                    "patch.build", "success",
                    mapOf("patchSet" to p.patchSetId, "input" to p.inputSha256, "output" to p.outputSha256, "signed" to p.signed.toString())
                )
                _state.update {
                    it.copy(
                        provenance = p,
                        comparison = result.comparison,
                        notice = notice(UiMessage.Kind.Done, "Built the patched APK with ${p.applied.size} change${if (p.applied.size == 1) "" else "s"}. Save it before you leave."),
                    )
                }
            } catch (e: Exception) {
                Audit.record("patch.build", "failure")
                // A failed build leaves nothing half-written behind.
                PatchResultStore.clear(resultDir)
                throw e
            } finally {
                passphrase.fill('\u0000')
                // The keystore copy has served its purpose; remove it from scratch storage.
                key?.delete()
                if (key != null && keystore == key) {
                    keystore = null
                    _state.update { it.copy(keystoreName = null) }
                }
            }
        }
        // If another operation was running the block never started: the passphrase must still not linger.
        if (!started) passphrase.fill('\u0000')
    }

    fun saveApk(uri: Uri): Boolean = run("Could not save the patched APK") {
        val out = checkNotNull(build) { "Nothing to save" }.output
        checkNotNull(resolver().openOutputStream(uri, "wt")).use { stream -> out.inputStream().use { it.copyTo(stream) } }
        _state.update { it.copy(notice = notice(UiMessage.Kind.Done, "Saved the patched APK as ${displayName(uri)}.")) }
    }

    fun saveProvenance(uri: Uri): Boolean = run("Could not save the provenance record") {
        val json = checkNotNull(build) { "Nothing to save" }.provenanceJson
        checkNotNull(resolver().openOutputStream(uri, "wt")).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        _state.update { it.copy(notice = notice(UiMessage.Kind.Done, "Saved the provenance record as ${displayName(uri)}.")) }
    }

    private fun discardBuild() {
        build = null
        PatchResultStore.clear(resultDir)
        _state.update { it.copy(provenance = null, comparison = null) }
    }

    /** Forget everything and delete all scratch files and any unsaved result. Returns false, and changes nothing, while a step is running. */
    fun clear(): Boolean {
        if (running.get()) return false
        scratch.deleteRecursively()
        PatchResultStore.clear(resultDir)
        apk = null; bundleBytes = null; keystore = null; build = null
        _state.value = PatchWorkspaceState()
        return true
    }

    override fun onCleared() {
        scratch.deleteRecursively()
        PatchResultStore.clear(resultDir)
        super.onCleared()
    }
}
