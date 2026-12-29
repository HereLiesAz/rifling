package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.topjohnwu.superuser.Shell
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.models.CallDiscovery
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.ManifestPatchDraft
import com.azzahid.jezail.core.data.models.ManifestComponentPatchSetGenerator
import com.azzahid.jezail.core.data.models.ManifestComponentEnabledDraft
import com.azzahid.jezail.core.data.models.ManifestPatchSetGenerator
import com.azzahid.jezail.core.data.models.InstalledApkPaths
import com.azzahid.jezail.core.data.models.ResourcePatchSetGenerator
import com.azzahid.jezail.core.data.models.ResourceTablePatchSetGenerator
import com.azzahid.jezail.core.data.models.ResourceValueCandidate
import com.azzahid.jezail.core.data.models.AdaptiveIconPatchSetGenerator
import com.azzahid.jezail.core.data.models.AdaptiveIconLayerCandidate
import com.azzahid.jezail.core.data.models.ManifestIntentFilterPatchSetGenerator
import com.azzahid.jezail.core.data.models.ManifestIntentFilterDraft
import com.azzahid.jezail.core.data.models.ManifestActivityAliasPatchSetGenerator
import com.azzahid.jezail.core.data.models.ManifestActivityAliasDraft
import com.azzahid.jezail.core.data.models.PatchSuggestionDocument
import com.azzahid.jezail.features.managers.ApkPatcher
import com.azzahid.jezail.features.managers.PatchSuggestionGenerator
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.azzahid.jezail.features.managers.KeystoreSigner
import com.azzahid.jezail.features.managers.PatchBuild
import com.azzahid.jezail.features.managers.FridaGadgetPatcher
import com.azzahid.jezail.features.managers.FridaGadgetRequest
import com.azzahid.jezail.features.managers.FridaGadgetSettings
import com.azzahid.jezail.features.managers.FridaLifecycleHook
import com.azzahid.jezail.features.managers.PatchWorkspace
import com.azzahid.jezail.features.managers.SplitApkMerger
import com.azzahid.jezail.ui.app.DocumentTooLargeException
import com.azzahid.jezail.ui.app.PatchMessages
import com.azzahid.jezail.ui.app.PatchNotice
import com.azzahid.jezail.ui.app.PatchResultStore
import com.azzahid.jezail.ui.app.PatchWorkspaceState
import com.azzahid.jezail.ui.model.PatchSetUi
import com.azzahid.jezail.ui.model.GadgetSettingsUi
import com.azzahid.jezail.ui.model.InstalledAppUi
import com.azzahid.jezail.ui.model.ManifestDefaults
import com.azzahid.jezail.ui.model.ManifestComponentUi
import com.azzahid.jezail.ui.model.ResourceValueUi
import com.azzahid.jezail.ui.model.ResourceDensityFamilyUi
import com.azzahid.jezail.ui.model.AdaptiveIconLayerUi
import com.azzahid.jezail.ui.model.ManifestIntentFilterComponentUi
import com.azzahid.jezail.ui.model.ManifestActivityAliasTargetsUi
import com.azzahid.jezail.ui.model.PatchTaskKind
import com.azzahid.jezail.ui.model.PatchTaskUi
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
 * private scratch storage (cache) and kept there, so the build can be repeated, until the workspace is discarded; the passphrase is held in memory only for the build.
 *
 * The built APK and its provenance are kept under the no-backup files directory until they are discarded or the user leaves, so a
 * process death between building and saving does not lose them; [state] shows them again when the workspace is next opened.
 */
class PatchWorkspaceViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(PatchWorkspaceState())
    val state: StateFlow<PatchWorkspaceState> = _state.asStateFlow()

    private val scratch = File(application.cacheDir, "patch-workspace")
    private val MAX_RESOURCE_PIXELS = 16_000_000L
    private val MAX_RESOURCE_DECODE_PIXELS = 4_000_000L
    /** The built APK and its provenance; survives process death, unlike [scratch]. */
    private val resultDir = File(application.noBackupFilesDir, "patch-result")
    // Written by the step that is running (on IO), read by the next one: volatile, since steps never overlap.
    @Volatile private var apk: File? = null
    @Volatile private var bundleBytes: ByteArray? = null
    @Volatile private var keystore: File? = null
    @Volatile private var build: PatchBuild? = null
    private val running = AtomicBoolean(false)
    private var noticeSeq = 0L

    private val projectDir = File(application.noBackupFilesDir, "patch-projects")
    private val projectStore = com.azzahid.jezail.core.data.DeveloperProjectStore(projectDir)

    init {
        refreshProjects()
        // Inputs from an earlier process cannot be used again, and a keystore copy must not outlive its session: clear them, then bring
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

    private fun copyBounded(input: InputStream, target: File, max: Long, onBytes: (Long) -> Unit = {}) {
        target.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            var reported = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > max) throw DocumentTooLargeException(max)
                out.write(buffer, 0, n)
                if (total - reported >= PROGRESS_STEP_BYTES) {
                    reported = total
                    onBytes(total)
                }
            }
            onBytes(total)
        }
    }

    /** The size a document declares, or null. Used only to show progress, never to decide anything. */
    private fun sizeOf(uri: Uri): Long? =
        runCatching {
            resolver().query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { size -> size > 0 } else null
            }
        }.getOrNull()

    /** The running step's words and fraction, shown on the control that started it. A step that has not been given a task is ignored. */
    private fun progress(label: String, fraction: Float?) {
        _state.update { s -> s.task?.let { s.copy(task = it.copy(label = label, fraction = fraction?.coerceIn(0f, 1f))) } ?: s }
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
        task: PatchTaskKind? = null,
        block: suspend () -> Unit,
    ): Boolean {
        if (!running.compareAndSet(false, true)) return false
        if (visible) {
            _state.update { it.copy(busy = true, building = building, error = null, task = task?.let { k -> PatchTaskUi(k, "Working") }) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem(if (building) PatchMessages.build(e) else PatchMessages.failure(subject, e))
            } catch (e: OutOfMemoryError) {
                problem("The device ran out of memory. Use a smaller APK, or do this step on a computer.")
            } catch (e: LinkageError) {
                problem("A library needed for this step could not be loaded (${e.javaClass.simpleName}).")
            } finally {
                if (visible) _state.update { it.copy(busy = false, building = false, task = null) }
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
    fun chooseApks(uris: List<Uri>): Boolean = run("Could not use that APK", task = PatchTaskKind.Apk) {
        require(uris.isNotEmpty()) { "Choose an APK, a base APK with its splits, or a bundle (.apks, .xapk, .apkm)." }
        require(uris.size <= SplitApkMerger.MAX_FILES) { "Choose at most ${SplitApkMerger.MAX_FILES} files." }
        scratch.mkdirs()
        val inputs = File(scratch, "inputs").apply { deleteRecursively(); mkdirs() }
        val names = ArrayList<String>()
        var total = 0L
        val sizes = uris.map { sizeOf(it) }
        val declared = if (sizes.all { it != null }) sizes.sumOf { it!! } else null
        // Copying is the first half of the bar and merging the second, so the fraction only ever goes forward.
        uris.forEachIndexed { i, uri ->
            val name = displayName(uri)
            names += name
            val label = if (uris.size > 1) "Copying ${i + 1} of ${uris.size}" else "Copying"
            progress(label, null)
            val copy = File(inputs, "$i-${name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)}")
            val before = total
            checkNotNull(resolver().openInputStream(uri)).use {
                copyBounded(it, copy, SplitApkMerger.MAX_FILE_BYTES) { bytes ->
                    val done = before + bytes
                    progress(label, 0.5f * (if (declared != null) done.toFloat() / declared else (i + 1f) / uris.size))
                }
            }
            total += copy.length()
            if (total > SplitApkMerger.MAX_TOTAL_BYTES) throw DocumentTooLargeException(SplitApkMerger.MAX_TOTAL_BYTES)
        }
        processApkFiles(inputs.listFiles()!!.sortedBy { it.name.substringBefore('-').toInt() }, names)
    }


    /** Root is checked before any package enumeration or shell command. */
    fun refreshInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            val rooted = runCatching { Shell.isAppGrantedRoot() == true }.getOrDefault(false)
            val apps = if (rooted) runCatching {
                val pm = getApplication<Application>().packageManager
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
                    .filter { it.packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) }
                    .map { info -> InstalledAppUi(info.packageName, info.loadLabel(pm).toString().ifBlank { info.packageName }) }
                    .sortedBy { it.label.lowercase() }
            }.getOrDefault(emptyList()) else emptyList()
            _state.update { it.copy(rootGranted = rooted, installedApps = apps) }
        }
    }

    /** Extracts every APK path reported by Package Manager, including split APKs, through an already granted root shell. */
    fun chooseInstalledApp(packageName: String, requireDebuggable: Boolean = false): Boolean = run("Could not extract the installed app", task = PatchTaskKind.Apk) {
        require(packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { "Invalid package name" }
        check(Shell.isAppGrantedRoot() == true) { "Grant Rifling root access before extracting an installed app." }
        if (requireDebuggable) {
            @Suppress("DEPRECATION")
            val installed = getApplication<Application>().packageManager.getApplicationInfo(packageName, 0)
            check(installed.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                "The installed app is no longer marked debuggable."
            }
        }
        val pathsResult = Shell.cmd("pm path '$packageName'").exec()
        check(pathsResult.isSuccess) { "Package Manager could not locate that installed app." }
        val sourcePaths = InstalledApkPaths.validate(
            pathsResult.out.mapNotNull { line ->
                line.trim().removePrefix("package:").takeIf { it.startsWith("/") }
            },
        )
        if (requireDebuggable) {
            @Suppress("DEPRECATION")
            val installedImmediatelyBeforeCopy = getApplication<Application>().packageManager.getApplicationInfo(packageName, 0)
            check(installedImmediatelyBeforeCopy.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                "The installed app is no longer marked debuggable."
            }
        }
        require(sourcePaths.size <= SplitApkMerger.MAX_FILES) { "The installed app has too many split APKs to extract." }
        val inputs = File(scratch, "installed-inputs").apply { deleteRecursively(); mkdirs() }
        val copied = mutableListOf<File>()
        var total = 0L
        sourcePaths.forEachIndexed { index, source ->
            progress("Extracting APK " + (index + 1) + " of " + sourcePaths.size, index.toFloat() / sourcePaths.size)
            val target = File(inputs, index.toString() + "-part.apk")
            val result = Shell.cmd("cp '$source' '${target.absolutePath}' && chmod 644 '${target.absolutePath}'").exec()
            check(result.isSuccess && target.isFile) { "Root could not copy one of the installed APK files." }
            require(target.length() in 1..SplitApkMerger.MAX_FILE_BYTES) { "An installed APK exceeds the per-file size limit." }
            total += target.length()
            require(total <= SplitApkMerger.MAX_TOTAL_BYTES) { "The installed APK set exceeds the total size limit." }
            copied += target
        }
        processApkFiles(copied, listOf(packageName) + sourcePaths.drop(1).map { it.substringAfterLast('/') })
    }

    /** Shared validation/merge/inspection path for document-picked and root-extracted APK files. */
    private fun processApkFiles(files: List<File>, names: List<String>) {
val target = File(scratch, "input.apk")
        val merged = try {
            SplitApkMerger.merge(
                files, target, File(scratch, "merge"),
                onStep = { label, fraction -> progress(label, 0.5f + 0.5f * fraction) },
            )
        } catch (_: OutOfMemoryError) {
            throw IllegalStateException("The device ran out of memory merging these APKs. Merge them on a computer with tools/apk-tool and choose the result.")
        } finally {
            files.firstOrNull()?.parentFile?.deleteRecursively()
        }
        if (target.length() > StaticArtifactReader.MAX_ARCHIVE_BYTES) {
            target.delete()
            throw DocumentTooLargeException(StaticArtifactReader.MAX_ARCHIVE_BYTES)
        }
        apk = target
        discardBuild()
        val label = if (merged.merged) "${names.first()} (${merged.summary()})" else names.first()
        val discovery = runCatching { FridaGadgetPatcher.discoverCandidates(target) }
        val manifestDefaults = runCatching {
            val packageInfo = getApplication<Application>().packageManager
                .getPackageArchiveInfo(target.absolutePath, android.content.pm.PackageManager.GET_META_DATA)
                ?: return@runCatching null
            val appInfo = packageInfo.applicationInfo ?: return@runCatching null
            appInfo.sourceDir = target.absolutePath
            appInfo.publicSourceDir = target.absolutePath
            val metadata = appInfo.metaData?.keySet().orEmpty().mapNotNull { key ->
                (appInfo.metaData?.get(key) as? String)?.let { key to it }
            }.toMap()
            val flags = buildMap {
                put("debuggable", appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
                put("allowBackup", appInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP != 0)
                put("testOnly", appInfo.flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
                put("extractNativeLibs", appInfo.flags and ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS != 0)
            }
            ManifestDefaults(
                applicationLabel = appInfo.loadLabel(getApplication<Application>().packageManager).toString(),
                versionName = packageInfo.versionName,
                versionCode = packageInfo.versionCode.toString(),
                minSdkVersion = appInfo.minSdkVersion.takeIf { it > 0 }?.toString(),
                targetSdkVersion = appInfo.targetSdkVersion.takeIf { it > 0 }?.toString(),
                applicationFlags = flags,
                permissions = packageInfo.requestedPermissions?.toList().orEmpty(),
                metadata = metadata,
            )
        }.getOrNull()
        _state.update {
            it.copy(
                apkName = label,
                apkSelectionId = java.util.UUID.randomUUID().toString(),
                manifestDefaults = manifestDefaults,
                gadgetApplicationClass = discovery.getOrNull()?.applicationClass,
                gadgetCandidates = discovery.getOrNull()?.hooks.orEmpty(),
                gadgetDiscoveryError = discovery.exceptionOrNull()?.message,
                resourceCandidates = runCatching { ResourcePatchSetGenerator.discover(target) }.getOrDefault(emptyList()),
                resourceValues = runCatching { ResourceTablePatchSetGenerator.discover(target).map { ResourceValueUi(it.packageName, it.type, it.name, it.qualifiers, it.value) } }.getOrDefault(emptyList()),
                resourceFamilies = runCatching { ResourcePatchSetGenerator.discoverDensityFamilies(target).map { ResourceDensityFamilyUi(it.type, it.name, it.extension, it.paths) } }.getOrDefault(emptyList()),
                adaptiveIconLayers = runCatching { AdaptiveIconPatchSetGenerator.discover(target).map { AdaptiveIconLayerUi(it.iconPath, it.iconName, it.layer, it.resourceType, it.resourceName, it.resourceId, it.paths, it.isVector) } }.getOrDefault(emptyList()),
                manifestIntentFilterComponents = runCatching { ManifestIntentFilterPatchSetGenerator.discover(target).map { ManifestIntentFilterComponentUi(it.type, it.name, it.filterCount) } }.getOrDefault(emptyList()),
                manifestActivityAliasTargets = runCatching { ManifestActivityAliasPatchSetGenerator.discover(target).let { ManifestActivityAliasTargetsUi(it.activities, it.aliases) } }.getOrNull(),
                manifestComponents = runCatching { ManifestComponentPatchSetGenerator.discover(target).map { ManifestComponentUi(it.type, it.name, it.enabled) } }.getOrDefault(emptyList()),
            )
        }
    }

    /** Creates a strict patch set from native manifest-editor values, bound to the selected APK's exact manifest bytes. */
    fun generateManifestPatchSet(draft: ManifestPatchDraft): Boolean = run("Could not generate the manifest patch set", task = PatchTaskKind.PatchSet) {
        val input = apk ?: throw IllegalStateException(PatchMessages.CHOOSE_FIRST)
        val manifestSha = ManifestPatchSetGenerator.manifestSha256(input)
        val text = ManifestPatchSetGenerator.render(manifestSha, draft)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val bundle = PatchBundleReader.read(bytes)
        discardBuild()
        bundleBytes = bytes
        _state.update {
            it.copy(
                bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description),
                bundleError = null,
                bundleText = text,
                notice = notice(UiMessage.Kind.Done, "Generated ${bundle.patchSet.ops.size} manifest operation(s). Review the patch set before building."),
            )
        }
    }



    /** Generates a strict add/update/remove operation for one activity alias. */
    fun generateManifestActivityAliasPatchSet(draft: ManifestActivityAliasDraft): Boolean =
        run("Could not generate the activity-alias patch set", task = PatchTaskKind.PatchSet) {
            val input = apk ?: throw IllegalStateException(PatchMessages.CHOOSE_FIRST)
            val text = ManifestActivityAliasPatchSetGenerator.render(input, draft)
            val bytes = text.toByteArray(Charsets.UTF_8)
            val bundle = PatchBundleReader.read(bytes)
            discardBuild()
            bundleBytes = bytes
            _state.update {
                it.copy(
                    bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description),
                    bundleError = null, bundleText = text,
                    notice = notice(UiMessage.Kind.Done, "Prepared the ${draft.mode} activity-alias operation for ${draft.name}. Review it before building."),
                )
            }
        }

    /** Generates one strict manifest intent-filter operation for an exact existing component and filter index. */
    fun generateManifestIntentFilterPatchSet(draft: ManifestIntentFilterDraft): Boolean =
        run("Could not generate the intent-filter patch set", task = PatchTaskKind.PatchSet) {
            val input = apk ?: throw IllegalStateException(PatchMessages.CHOOSE_FIRST)
            val text = ManifestIntentFilterPatchSetGenerator.render(input, draft)
            val bytes = text.toByteArray(Charsets.UTF_8)
            val bundle = PatchBundleReader.read(bytes)
            discardBuild()
            bundleBytes = bytes
            _state.update {
                it.copy(
                    bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description),
                    bundleError = null, bundleText = text,
                    notice = notice(UiMessage.Kind.Done, "Prepared the ${draft.mode} intent-filter operation for ${draft.componentName}. Review it before building."),
                )
            }
        }

    /** Replaces a vector-backed adaptive-icon layer with a newly registered five-density raster resource. */
    fun generateAdaptiveIconLayerReplacement(layer: AdaptiveIconLayerUi, uri: Uri): Boolean =
        run("Could not prepare the adaptive-icon replacement", task = PatchTaskKind.PatchSet) {
            val input = apk ?: throw IllegalStateException(PatchMessages.CHOOSE_FIRST)
            require(layer.isVector) { "The selected adaptive-icon layer is not vector-backed" }
            val sourceBytes = checkNotNull(resolver().openInputStream(uri)).use {
                readBounded(it, ResourcePatchSetGenerator.MAX_RESOURCE_BYTES.toLong())
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0 &&
                bounds.outWidth.toLong() * bounds.outHeight <= MAX_RESOURCE_PIXELS) {
                "The selected file is not a supported image or exceeds the 16-megapixel limit"
            }
            val mime = bounds.outMimeType
            require(mime == "image/png" || mime == "image/webp") { "Choose a PNG or WebP image" }
            var sampleSize = 1
            while ((bounds.outWidth / sampleSize).toLong() * (bounds.outHeight / sampleSize) > MAX_RESOURCE_DECODE_PIXELS) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val source = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, options)
                ?: throw IllegalArgumentException("The selected image could not be decoded")
            val extension = if (mime == "image/png") "png" else "webp"
            val replacements = LinkedHashMap<String, ByteArray>()
            try {
                val scales = mapOf("mdpi" to 1f, "hdpi" to 1.5f, "xhdpi" to 2f, "xxhdpi" to 3f, "xxxhdpi" to 4f)
                AdaptiveIconPatchSetGenerator.DENSITIES.forEach { density ->
                    val size = (108 * scales.getValue(density)).toInt()
                    val target = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                    try {
                        val scale = if (layer.layer == "background") {
                            maxOf(size.toFloat() / source.width, size.toFloat() / source.height)
                        } else {
                            minOf(size.toFloat() / source.width, size.toFloat() / source.height)
                        }
                        val width = source.width * scale
                        val height = source.height * scale
                        val destination = RectF(
                            (size - width) / 2f, (size - height) / 2f,
                            (size + width) / 2f, (size + height) / 2f,
                        )
                        Canvas(target).drawBitmap(source, null, destination, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                        val output = ByteArrayOutputStream()
                        val format = if (extension == "png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.WEBP
                        require(target.compress(format, 100, output)) { "Could not encode the $density adaptive-icon image" }
                        replacements[density] = output.toByteArray()
                    } finally {
                        target.recycle()
                    }
                }
            } finally {
                source.recycle()
            }
            val candidate = AdaptiveIconLayerCandidate(
                layer.iconPath, layer.iconName, layer.layer, layer.resourceType, layer.resourceName,
                layer.resourceId, layer.paths, layer.isVector,
            )
            val text = AdaptiveIconPatchSetGenerator.renderNewRasterLayer(input, candidate, extension, replacements)
            val bytes = text.toByteArray(Charsets.UTF_8)
            val bundle = PatchBundleReader.read(bytes)
            discardBuild()
            bundleBytes = bytes
            _state.update {
                it.copy(
                    bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description),
                    bundleError = null, bundleText = null,
                    notice = notice(UiMessage.Kind.Done, "Prepared a new adaptive-icon raster layer with five density variants. Review the patch set before building."),
                )
            }
        }

    /** Creates hash-bound enabled-state operations for exact existing manifest component declarations. */
    fun generateManifestComponentPatchSet(changes: List<ManifestComponentEnabledDraft>): Boolean = run("Could not generate the component patch set", task = PatchTaskKind.PatchSet) {
        val input = apk ?: throw IllegalStateException(PatchMessages.CHOOSE_FIRST)
        val text = ManifestComponentPatchSetGenerator.render(input, changes)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val bundle = PatchBundleReader.read(bytes)
        discardBuild()
        bundleBytes = bytes
        _state.update {
            it.copy(
                bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description),
                bundleError = null, bundleText = text,
                notice = notice(UiMessage.Kind.Done, "Generated ${bundle.patchSet.ops.size} component operation(s). Review the patch set before building."),
            )
        }
    }

    /** Replaces every existing density variant in one family, scaling a selected source image to each target size. */
    fun generateResourceFamilyReplacement(paths: List<String>, uri: Uri): Boolean =
        run("Could not prepare the density-family replacement", task = PatchTaskKind.PatchSet) {
            val input = apk ?: throw IllegalStateException(PatchMessages.CHOOSE_FIRST)
            require(paths.size >= 2 && _state.value.resourceFamilies.any { it.paths.toSet() == paths.toSet() }) {
                "Choose one complete density family discovered in the selected APK"
            }
            val sourceBytes = checkNotNull(resolver().openInputStream(uri)).use {
                readBounded(it, ResourcePatchSetGenerator.MAX_RESOURCE_BYTES.toLong())
            }
            val sourceBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, sourceBounds)
            require(sourceBounds.outWidth > 0 && sourceBounds.outHeight > 0 &&
                sourceBounds.outWidth.toLong() * sourceBounds.outHeight <= MAX_RESOURCE_PIXELS) {
                "The selected file is not a supported image or exceeds the 16-megapixel limit"
            }
            val sourceMime = sourceBounds.outMimeType
            var sampleSize = 1
            while ((sourceBounds.outWidth / sampleSize).toLong() * (sourceBounds.outHeight / sampleSize) > MAX_RESOURCE_DECODE_PIXELS) {
                sampleSize *= 2
            }
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val source = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, decodeOptions)
                ?: throw IllegalArgumentException("The selected image could not be decoded")
            val replacements = LinkedHashMap<String, ByteArray>()
            try {
                paths.sorted().forEach { path ->
                    val original = ResourcePatchSetGenerator.readOriginal(input, path)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(original, 0, original.size, bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0 &&
                        bounds.outWidth.toLong() * bounds.outHeight <= MAX_RESOURCE_PIXELS) {
                        "The original image at $path is unsupported or exceeds the 16-megapixel limit"
                    }
                    val expectedMime = if (path.endsWith(".png")) "image/png" else "image/webp"
                    require(sourceMime == expectedMime && bounds.outMimeType == expectedMime) {
                        "The replacement must match the PNG/WebP format of every density variant"
                    }
                    val target = android.graphics.Bitmap.createScaledBitmap(source, bounds.outWidth, bounds.outHeight, true)
                    val output = ByteArrayOutputStream()
                    val format = if (expectedMime == "image/png") android.graphics.Bitmap.CompressFormat.PNG
                        else android.graphics.Bitmap.CompressFormat.WEBP
                    require(target.compress(format, 100, output)) { "Could not encode the replacement for $path" }
                    if (target !== source) target.recycle()
                    replacements[path] = output.toByteArray()
                }
            } finally {
                source.recycle()
            }
            val text = ResourcePatchSetGenerator.renderDensityFamily(input, replacements)
            val bytes = text.toByteArray(Charsets.UTF_8)
            val bundle = PatchBundleReader.read(bytes)
            discardBuild()
            bundleBytes = bytes
            _state.update {
                it.copy(
                    bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description),
                    bundleError = null, bundleText = null,
                    notice = notice(UiMessage.Kind.Done, "Prepared ${bundle.patchSet.ops.size} density replacements. Review the patch set before building."),
                )
            }
        }

    /** Creates a hash-bound resources.arsc replacement for one exact string or color configuration. */
    fun generateResourceValuePatchSet(candidate: ResourceValueCandidate, replacement: String): Boolean =
        run("Could not prepare the resource value edit", task = PatchTaskKind.PatchSet) {
            val input = apk ?: throw IllegalStateException(PatchMessages.CHOOSE_FIRST)
            val known = _state.value.resourceValues.any {
                it.packageName == candidate.packageName && it.type == candidate.type && it.name == candidate.name &&
                    it.qualifiers == candidate.qualifiers && it.value == candidate.value
            }
            require(known) { "Choose a resource value discovered in the selected APK" }
            val text = ResourceTablePatchSetGenerator.render(input, candidate, replacement)
            val bytes = text.toByteArray(Charsets.UTF_8)
            val bundle = PatchBundleReader.read(bytes)
            discardBuild()
            bundleBytes = bytes
            _state.update {
                it.copy(
                    bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description),
                    bundleError = null, bundleText = null,
                    notice = notice(UiMessage.Kind.Done, "Prepared a compiled resource-table edit for ${candidate.key}. Review it before building."),
                )
            }
        }

    /** Creates a hash-bound replacement for one existing PNG/WebP drawable or mipmap resource. */
    fun generateResourceReplacement(path: String, uri: Uri): Boolean = run("Could not prepare the resource replacement", task = PatchTaskKind.PatchSet) {
        val input = apk ?: throw IllegalStateException(PatchMessages.CHOOSE_FIRST)
        require(path in _state.value.resourceCandidates) { "Choose a resource discovered in the selected APK" }
        val original = ResourcePatchSetGenerator.readOriginal(input, path)
        val replacement = checkNotNull(resolver().openInputStream(uri)).use {
            readBounded(it, ResourcePatchSetGenerator.MAX_RESOURCE_BYTES.toLong())
        }
        require(replacement.isNotEmpty()) { "The replacement image is empty" }
        fun dimensions(bytes: ByteArray): Triple<Int, Int, String?> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "The selected file is not a supported raster image" }
            require(bounds.outWidth.toLong() * bounds.outHeight <= MAX_RESOURCE_PIXELS) {
                "The selected image exceeds the 16-megapixel safety limit"
            }
            var sampleSize = 1
            while ((bounds.outWidth / sampleSize).toLong() * (bounds.outHeight / sampleSize) > MAX_RESOURCE_DECODE_PIXELS) {
                sampleSize *= 2
            }
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
                ?: throw IllegalArgumentException("The selected image is truncated or cannot be fully decoded")
            try {
                require(decoded.width > 0 && decoded.height > 0) {
                    "The selected image is truncated or cannot be fully decoded"
                }
            } finally {
                decoded.recycle()
            }
            return Triple(bounds.outWidth, bounds.outHeight, bounds.outMimeType)
        }
        val before = dimensions(original)
        val after = dimensions(replacement)
        val expectedMime = if (path.endsWith(".png")) "image/png" else "image/webp"
        require(before.third == expectedMime && after.third == expectedMime) {
            "The replacement must use the same image format as the original resource"
        }
        require(before.first == after.first && before.second == after.second) {
            "The replacement must match the original dimensions (${before.first} × ${before.second})"
        }
        val text = ResourcePatchSetGenerator.render(path, ResourcePatchSetGenerator.sha256(original), replacement)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val bundle = PatchBundleReader.read(bytes)
        discardBuild()
        bundleBytes = bytes
        _state.update {
            it.copy(
                bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description),
                bundleError = null, bundleText = null,
                notice = notice(UiMessage.Kind.Done, "Prepared a replacement for $path. Review the one-operation patch set before building."),
            )
        }
    }

    fun chooseBundle(uri: Uri): Boolean = run("Could not read the patch set", task = PatchTaskKind.PatchSet) {
        val bytes = checkNotNull(resolver().openInputStream(uri)).use { readBounded(it, PatchBundleReader.MAX_BYTES.toLong()) }
        discardBuild()
        try {
            val bundle = PatchBundleReader.read(bytes)
            bundleBytes = bytes
            _state.update {
                it.copy(
                    bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description), bundleError = null,
                    bundleText = editableText(bytes),
                )
            }
        } catch (e: IllegalArgumentException) {
            bundleBytes = null
            val reason = PatchMessages.patchSetRejection(e)
            _state.update {
                it.copy(bundle = null, bundleError = reason, bundleText = editableText(bytes), notice = notice(UiMessage.Kind.Problem, "Patch set rejected: $reason"))
            }
        }
    }

    /**
     * Replaces the patch set with the text edited on screen, checked by the same reader as a chosen file. A rejected edit leaves no
     * patch set (so a build is blocked, with the reason shown) rather than building the one from before the edit.
     */
    fun applyPatchSetText(text: String): Boolean = run("Could not use the edited patch set", task = PatchTaskKind.PatchSet) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        discardBuild()
        try {
            val bundle = PatchBundleReader.read(bytes)
            bundleBytes = bytes
            _state.update {
                it.copy(
                    bundle = PatchSetUi(bundle.patchSet.id, bundle.patchSet.ops.size, bundle.patchSet.description), bundleError = null,
                    bundleText = text, notice = notice(UiMessage.Kind.Done, "Patch set updated: ${bundle.patchSet.ops.size} operations."),
                )
            }
        } catch (e: IllegalArgumentException) {
            bundleBytes = null
            val reason = PatchMessages.patchSetRejection(e)
            _state.update {
                it.copy(bundle = null, bundleError = reason, bundleText = text, notice = notice(UiMessage.Kind.Problem, "Patch set rejected: $reason"))
            }
        }
    }

    private fun editableText(bytes: ByteArray): String? = if (bytes.size <= MAX_EDIT_BYTES) String(bytes, Charsets.UTF_8) else null

    /**
     * Reads an exported recording's calls, finds where their discovered values (hosts, addresses, URLs, Java-call arguments) sit
     * verbatim in the chosen APK's DEX entries, and offers the result as a draft patch set: a [PatchTaskKind.Suggest] step, kept
     * apart from the patch set actually chosen until the operator loads it with [useSuggestedPatchSet]. Needs an APK first.
     */
    fun generateSuggestions(uri: Uri): Boolean = run("Could not read that recording", task = PatchTaskKind.Suggest) {
        val input = apk
        if (input == null) {
            problem(PatchMessages.CHOOSE_FIRST)
            return@run
        }
        val bytes = checkNotNull(resolver().openInputStream(uri)).use { readBounded(it, PatchBundleReader.MAX_BYTES.toLong()) }
        val literals = CallDiscovery.fromExportedSession(bytes)
        if (literals.isEmpty()) {
            _state.update { it.copy(suggestedPatchSetText = null, suggestionCount = 0, notice = notice(UiMessage.Kind.Attention, "That recording has no calls, or none with a usable value (a host, address, URL or argument).")) }
            return@run
        }
        val ops = PatchSuggestionGenerator.scan(input, literals)
        if (ops.isEmpty()) {
            _state.update { it.copy(suggestedPatchSetText = null, suggestionCount = 0, notice = notice(UiMessage.Kind.Attention, "None of the ${literals.size} discovered values were found verbatim in this APK's code.")) }
            return@run
        }
        _state.update {
            it.copy(
                suggestedPatchSetText = PatchSuggestionDocument.render(ops), suggestionCount = ops.size,
                notice = notice(UiMessage.Kind.Done, "Found ${ops.size} location${if (ops.size == 1) "" else "s"} from ${literals.size} discovered values. Review it before loading it as the patch set."),
            )
        }
    }

    /** Loads the generated draft as the chosen patch set, through the same reader and checks as a chosen file. */
    fun useSuggestedPatchSet(): Boolean {
        val text = _state.value.suggestedPatchSetText ?: return false
        _state.update { it.copy(suggestedPatchSetText = null, suggestionCount = 0) }
        return applyPatchSetText(text)
    }

    fun chooseKeystore(uri: Uri): Boolean = run("Could not use that keystore", task = PatchTaskKind.Keystore) {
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
    fun build(
        passphrase: CharArray,
        alias: String,
        gadgetApplicationClass: String? = null,
        gadgetAbis: Set<String> = emptySet(),
        gadgetHooks: Set<FridaLifecycleHook> = emptySet(),
        gadgetSettings: GadgetSettingsUi = GadgetSettingsUi(),
    ) {
        val input = apk
        val bundle = bundleBytes
        val key = keystore
        if (input == null || bundle == null) {
            passphrase.fill('\u0000')
            problem(PatchMessages.CHOOSE_FIRST)
            return
        }
        val started = run(building = true, task = PatchTaskKind.Build) {
            progress("Building", null)
            try {
                discardBuild()
                // The APK is written straight into the directory that survives process death; the provenance follows once it exists.
                val gadget = if (gadgetApplicationClass != null || gadgetAbis.isNotEmpty()) {
                    val selectedApplication = gadgetApplicationClass?.takeIf { it.isNotBlank() }
                    require(selectedApplication != null && gadgetAbis.isNotEmpty()) {
                        "Gadget injection needs the manifest Application class and at least one ABI"
                    }
                    FridaGadgetRequest(
                        applicationClass = selectedApplication,
                        abis = gadgetAbis,
                        hooks = gadgetHooks,
                        settings = FridaGadgetSettings(
                            address = gadgetSettings.address,
                            port = gadgetSettings.port.toIntOrNull() ?: -1,
                            onPortConflict = gadgetSettings.onPortConflict,
                            onLoad = gadgetSettings.onLoad,
                            teardown = gadgetSettings.teardown,
                            runtime = gadgetSettings.runtime,
                        ),
                        cacheRoot = File(getApplication<Application>().cacheDir, "frida-gadget-cache"),
                        onProgress = ::progress,
                    )
                } else null
                val result = PatchWorkspace.build(
                    input, bundle, key, if (key != null) passphrase else null, alias, resultDir, gadget = gadget
                )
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
                // The keystore copy stays in private scratch storage (it is encrypted by its passphrase, which is never kept), so a
                // change can be rebuilt by typing the passphrase again. Discard, choosing another keystore and leaving delete it.
            }
        }
        // If another operation was running the block never started: the passphrase must still not linger.
        if (!started) {
            passphrase.fill('\u0000')
            _state.update { it.copy(notice = notice(UiMessage.Kind.Attention, PatchMessages.BUSY)) }
        }
    }

    fun saveApk(uri: Uri): Boolean = run("Could not save the patched APK", task = PatchTaskKind.Save) {
        val out = checkNotNull(build) { "Nothing to save" }.output
        val size = out.length().coerceAtLeast(1L)
        checkNotNull(resolver().openOutputStream(uri, "wt")).use { stream ->
            out.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                var written = 0L
                var reported = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    stream.write(buffer, 0, n)
                    written += n
                    if (written - reported >= PROGRESS_STEP_BYTES) {
                        reported = written
                        progress("Saving", written.toFloat() / size)
                    }
                }
            }
        }
        _state.update { it.copy(notice = notice(UiMessage.Kind.Done, "Saved the patched APK as ${displayName(uri)}.")) }
    }

    fun saveProvenance(uri: Uri): Boolean = run("Could not save the provenance record", task = PatchTaskKind.Save) {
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
        _state.value = PatchWorkspaceState(projects = _state.value.projects)
        return true
    }

    override fun onCleared() {
        scratch.deleteRecursively()
        PatchResultStore.clear(resultDir)
        super.onCleared()
    }

    // ---- Developer projects (P3.4-P3.6): persisting the patch-set text and provenance of a named project across
    // sessions. The original artifact's bytes are never kept here; opening a project restores its patch-set text,
    // but the developer must re-pick the same APK before building again. ---------------------------------------

    private fun refreshProjects() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = runCatching { projectStore.list() }.getOrDefault(emptyList())
            _state.update { it.copy(projects = list) }
        }
    }

    /**
     * Save the current patch-set text (and, if a build has run, its provenance) as a named project, creating one
     * or updating [PatchWorkspaceState.openProjectId] if it is already open. Needs a chosen APK and requires the
     * on-screen patch-set text to be valid (same check as [applyPatchSetText]); does nothing while a step runs.
     */
    fun saveAsProject(name: String): Boolean {
        val artifact = apk ?: return false
        val text = _state.value.bundleText ?: return false
        if (name.isBlank() || name.length > com.azzahid.jezail.core.data.DeveloperProjectStore.MAX_NAME_LENGTH) return false
        return run("Could not save this project", task = PatchTaskKind.PatchSet) {
            val now = System.currentTimeMillis()
            val id = _state.value.openProjectId?.takeIf { com.azzahid.jezail.core.data.DeveloperProjectStore.isValidId(it) }
                ?: java.util.UUID.randomUUID().toString()
            val project = com.azzahid.jezail.core.data.DeveloperProject(
                id = id, name = name, createdAtEpochMillis = now, updatedAtEpochMillis = now,
                originalArtifactName = _state.value.apkName ?: artifact.name,
                originalArtifactSha256 = ApkPatcher.sha256(artifact),
                patchSetText = text, provenance = _state.value.provenance,
            )
            projectStore.save(project)
            refreshProjects()
            _state.update { it.copy(openProjectId = id, notice = notice(UiMessage.Kind.Done, "Saved as project \"$name\".")) }
        }
    }

    /**
     * Restore a saved project's patch-set text onto the current workspace. The chosen APK, if any, is unaffected.
     * Delegates to [applyPatchSetText], which runs its own step, so this must not itself run inside [run].
     */
    fun openProject(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val project = runCatching { projectStore.load(id) }.getOrNull()
            if (project == null) {
                problem("Could not open this project")
                return@launch
            }
            _state.update { it.copy(openProjectId = id) }
            applyPatchSetText(project.patchSetText)
        }
    }

    fun deleteProject(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { projectStore.delete(id) }
            refreshProjects()
            if (_state.value.openProjectId == id) _state.update { it.copy(openProjectId = null) }
        }
    }

    private companion object {
        /** Progress is reported about every megabyte, so a large copy updates the screen smoothly without flooding it. */
        const val PROGRESS_STEP_BYTES = 1L shl 20

        /** Bigger documents are chosen as files; the on-screen editor is for hand edits. */
        const val MAX_EDIT_BYTES = 64 * 1024
    }
}
