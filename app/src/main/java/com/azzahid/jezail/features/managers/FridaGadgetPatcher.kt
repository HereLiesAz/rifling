package com.azzahid.jezail.features.managers

import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.azzahid.jezail.core.data.models.PatchBundle
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/** Explicit, fail-closed request to add Gadget to a manifest-declared Application and selected lifecycle classes/ABIs. */
internal data class FridaGadgetRequest(
    val applicationClass: String,
    val abis: Set<String>,
    val cacheRoot: File,
    val settings: FridaGadgetSettings = FridaGadgetSettings(),
    val hooks: Set<FridaLifecycleHook> = emptySet(),
    val onProgress: (String, Float?) -> Unit = { _, _ -> },
)

/** Lifecycle hook candidates proven against the APK manifest and DEX hierarchy. */
internal data class FridaGadgetCandidates(
    val applicationClass: String,
    val hooks: List<FridaLifecycleHook>,
)

/**
 * Converts a normal patch bundle into one that also injects Gadget. The caller explicitly names the manifest Application,
 * selected lifecycle hooks and ABIs. The complete hierarchy is resolved across DEX files before any class is changed.
 */
internal object FridaGadgetPatcher {
    private val dexPath = Regex("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")
    private val abiPath = Regex("lib/([A-Za-z0-9_-]+)/[^/]+\\.so")

    /**
     * Finds selectable hooks from the exact APK being patched. Candidate classes must be declared manifest components and
     * have a complete, unambiguous DEX superclass chain to the relevant Android framework class.
     */
    fun discoverCandidates(apk: File): FridaGadgetCandidates {
        require(apk.isFile && apk.length() in 1..ApkPatcher.MAX_INPUT_BYTES) { "Unsupported target APK size" }
        val dexEntries = ArrayList<Pair<String, ByteArray>>()
        var manifest: ByteArray? = null
        var dexTotal = 0L
        val seenEntries = hashSetOf<String>()
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            var count = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                require(++count <= ApkPatcher.MAX_ENTRIES) { "APK contains too many entries" }
                require(seenEntries.add(entry.name)) { "APK contains duplicate entry names" }
                if (entry.name == PatchOp.MANIFEST_PATH) {
                    require(entry.size in 1..(8L * 1024 * 1024)) { "APK manifest exceeds the size limit" }
                    manifest = zip.getInputStream(entry).use { readBounded(it, 8L * 1024 * 1024) }
                } else if (dexPath.matches(entry.name)) {
                    require(entry.size in 112..DexSmali.MAX_DEX_BYTES.toLong()) { "Target DEX is outside the supported size limit: ${entry.name}" }
                    dexTotal += entry.size
                    require(dexTotal <= 64L * 1024 * 1024) { "Target DEX set exceeds the total size limit" }
                    val bytes = zip.getInputStream(entry).use { readBounded(it, DexSmali.MAX_DEX_BYTES.toLong()) }
                    require(bytes.size.toLong() == entry.size) { "Target DEX was truncated: ${entry.name}" }
                    dexEntries += entry.name to bytes
                }
            }
        }
        val xml = requireNotNull(manifest) { "APK has no readable AndroidManifest.xml" }
        val declaration = AxmlEditor.applicationDeclaration(xml)
        val declared = requireNotNull(declaration.className) {
            "The manifest does not declare a literal Application class; Gadget injection cannot replace Android's default Application"
        }
        val packageName = requireNotNull(declaration.packageName) { "The manifest package name is missing" }
        val applicationName = when {
            declared.startsWith(".") -> packageName + declared
            '.' !in declared -> "$packageName.$declared"
            else -> declared
        }
        val applicationDescriptor = "L" + applicationName.replace('.', '/') + ";"
        val components = AxmlEditor.componentDeclarations(xml)
        val definitions = dexEntries.flatMap { (name, bytes) ->
            DexBackedDexFile(Opcodes.forApi(DexSmali.apiLevelFor(bytes)), bytes).classes.map { it.type to name }
        }.groupBy({ it.first }, { it.second })
        require(definitions[applicationDescriptor]?.size == 1) {
            "The manifest Application class is missing or duplicated across the target DEX files"
        }
        val hooks = FridaLifecycleInjector.discover(dexEntries).filter { hook ->
            when (hook.kind) {
                FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT,
                FridaLifecycleHook.Kind.APPLICATION_ON_CREATE -> hook.classDescriptor == applicationDescriptor
                FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE,
                FridaLifecycleHook.Kind.ACTIVITY_ON_START,
                FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME -> hook.classDescriptor in components.activities
                FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE -> hook.classDescriptor in components.providers
            }
        }
        return FridaGadgetCandidates(applicationName, hooks)
    }

    fun prepare(apk: File, bundle: PatchBundle, request: FridaGadgetRequest): PatchBundle =
        prepareInternal(apk, bundle, request) { abi, report ->
            FridaGadgetAssets.acquire(abi, request.cacheRoot, report)
        }

    /** Test seam for exercising packaging without a network download. */
    fun prepare(
        apk: File,
        bundle: PatchBundle,
        request: FridaGadgetRequest,
        acquire: (String) -> File,
    ): PatchBundle = prepareInternal(apk, bundle, request) { abi, _ -> acquire(abi) }

    private fun prepareInternal(
        apk: File,
        bundle: PatchBundle,
        request: FridaGadgetRequest,
        acquire: (String, (String, Float?) -> Unit) -> File,
    ): PatchBundle {
        require(request.applicationClass.isNotBlank()) { "Select the manifest-declared Application class as the Gadget hook" }
        require(request.abis.isNotEmpty()) { "Select at least one target ABI for Gadget" }
        val selectedAbis = request.abis.toSortedSet()
        require(selectedAbis.all { it in FridaGadgetAssets.supportedAbis() }) { "The Gadget ABI selection is unsupported" }
        request.settings.validate()

        require(apk.isFile && apk.length() in 1..ApkPatcher.MAX_INPUT_BYTES) { "Unsupported target APK size" }
        val archiveEntries = linkedSetOf<String>()
        val dexEntries = ArrayList<Pair<String, ByteArray>>()
        val nativeAbis = linkedSetOf<String>()
        var manifestBytes: ByteArray? = null
        var dexBytesTotal = 0L
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            var entryCount = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                require(++entryCount <= ApkPatcher.MAX_ENTRIES) { "APK contains too many entries" }
                require(archiveEntries.add(entry.name)) { "APK contains duplicate entry names" }
                if (entry.name == PatchOp.MANIFEST_PATH) {
                    require(entry.size in 1..(8L * 1024 * 1024)) { "APK manifest exceeds the size limit" }
                    manifestBytes = zip.getInputStream(entry).use { readBounded(it, 8L * 1024 * 1024) }
                }
                if (dexPath.matches(entry.name)) {
                    require(entry.size in 112..DexSmali.MAX_DEX_BYTES.toLong()) { "Target DEX is outside the supported size limit: ${entry.name}" }
                    dexBytesTotal += entry.size
                    require(dexBytesTotal <= 64L * 1024 * 1024) { "Target DEX set exceeds the total size limit" }
                    val bytes = zip.getInputStream(entry).use { readBounded(it, DexSmali.MAX_DEX_BYTES.toLong()) }
                    require(bytes.size.toLong() == entry.size) { "Target DEX was truncated: ${entry.name}" }
                    dexEntries += entry.name to bytes
                }
                abiPath.matchEntire(entry.name)?.groupValues?.get(1)?.let { nativeAbis += it }
            }
        }
        require(bundle.patchSet.ops.none { op ->
            op.path == PatchOp.MANIFEST_PATH && op !is PatchOp.SetManifestBoolean &&
                op !is PatchOp.SetManifestInt && op !is PatchOp.SetManifestString &&
                op !is PatchOp.SetManifestMetaData && op !is PatchOp.SetManifestPermission
        }) {
            "The patch set changes raw manifest bytes; Gadget injection cannot prove the selected Application declaration remains intact"
        }
        val originalManifest = requireNotNull(manifestBytes) { "APK has no readable AndroidManifest.xml" }
        val alreadyHasInternet = AxmlEditor.hasPermission(originalManifest, "android.permission.INTERNET")
        val internetOps = bundle.patchSet.ops.filterIsInstance<PatchOp.SetManifestPermission>()
            .filter { it.name == "android.permission.INTERNET" }
        require(internetOps.size <= 1 && internetOps.none { alreadyHasInternet && it.present }) {
            "The patch set conflicts with the target's INTERNET permission declaration"
        }
        val grantsInternet = if (alreadyHasInternet) internetOps.none { !it.present } else internetOps.singleOrNull()?.present == true
        require(grantsInternet) {
            "Frida Gadget listen mode requires android.permission.INTERNET. Add it as a manifestPermission operation in the patch set."
        }
        val declaration = AxmlEditor.applicationDeclaration(originalManifest)
        val declared = requireNotNull(declaration.className) {
            "The manifest does not declare a literal Application class; refusing to replace Android's default Application"
        }
        require(declaration.classNamePresent) { "The manifest Application class could not be resolved" }
        val packageName = requireNotNull(declaration.packageName) { "The manifest package name is missing" }
        val resolved = when {
            declared.startsWith(".") -> packageName + declared
            '.' !in declared -> "$packageName.$declared"
            else -> declared
        }
        val descriptor = "L" + resolved.replace('.', '/') + ";"
        require(request.applicationClass == resolved || request.applicationClass == descriptor) {
            "Selected hook class does not match the manifest Application declaration"
        }

        val definitions = dexEntries.flatMap { (name, bytes) ->
            val dex = DexBackedDexFile(Opcodes.forApi(DexSmali.apiLevelFor(bytes)), bytes)
            dex.classes.map { it.type to name }
        }.groupBy({ it.first }, { it.second })
        require(definitions[descriptor]?.size == 1) {
            "The manifest Application class is missing or duplicated across the target DEX files"
        }
        if (nativeAbis.isNotEmpty()) {
            require(selectedAbis.all { it in nativeAbis }) {
                "Selected Gadget ABI is not present in the APK's native-library inventory"
            }
        }

        val selectedHooks = request.hooks.ifEmpty {
            setOf(FridaLifecycleHook(FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT, descriptor))
        }
        val declaredComponents = AxmlEditor.componentDeclarations(originalManifest)
        selectedHooks.forEach { hook ->
            when (hook.kind) {
                FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE,
                FridaLifecycleHook.Kind.ACTIVITY_ON_START,
                FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME -> require(hook.classDescriptor in declaredComponents.activities) {
                    "Selected Activity hook class is not declared by the target manifest: ${hook.classDescriptor}"
                }
                FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE -> require(hook.classDescriptor in declaredComponents.providers) {
                    "Selected ContentProvider hook class is not declared by the target manifest: ${hook.classDescriptor}"
                }
                else -> require(hook.classDescriptor == descriptor) {
                    "Application lifecycle hooks must target the manifest-declared Application class"
                }
            }
        }
        val injectedDexes = FridaLifecycleInjector.validateAndInject(dexEntries, selectedHooks)
        val ops = bundle.patchSet.ops.toMutableList()
        val contents = bundle.contents.toMutableMap()
        injectedDexes.forEach { (dexName, injectedDex) ->
            val originalDex = dexEntries.single { it.first == dexName }.second
            require(ops.none { it.path == dexName }) {
                "The patch set already changes $dexName; combine the DEX edits before enabling Gadget"
            }
            val dexContentId = "frida_gadget_dex_${dexName.replace('.', '_')}"
            contents[dexContentId] = injectedDex
            ops += PatchOp.ReplaceEntry(dexName, ApkPatcher.sha256(originalDex), dexContentId)
        }

        val config = FridaGadgetConfig.generate(request.settings)
        selectedAbis.forEachIndexed { index, abi ->
            val report: (String, Float?) -> Unit = { label, fraction ->
                request.onProgress(label, fraction?.let { (index + it.coerceIn(0f, 1f)) / selectedAbis.size })
            }
            val library = acquire(abi, report)
            require(library.isFile && library.length() in 20..(128L * 1024 * 1024)) {
                "Verified Gadget library is unavailable for $abi"
            }
            val libraryPath = "lib/$abi/libgadget.so"
            val configPath = "lib/$abi/${FridaGadgetConfig.FILE_NAME}"
            require(libraryPath !in archiveEntries && configPath !in archiveEntries) {
                "APK already contains a Gadget library or configuration for $abi"
            }
            require(ops.none { it.path == libraryPath || it.path == configPath }) {
                "The patch set already changes a Gadget destination for $abi"
            }
            val libraryId = "frida_gadget_${abi.replace('-', '_')}"
            val configId = "${libraryId}_config"
            contents[libraryId] = library.inputStream().use { readBounded(it, 128L * 1024 * 1024) }
            contents[configId] = config
            ops += PatchOp.AddEntry(libraryPath, libraryId)
            ops += PatchOp.AddEntry(configPath, configId)
        }
        val combined = PatchSet(
            bundle.patchSet.id,
            bundle.patchSet.description,
            ops,
            bundle.patchSet.formatVersion,
            bundle.patchSet.preconditions,
        )
        combined.validate()
        request.onProgress("Frida Gadget injection prepared", 1f)
        return PatchBundle(combined, contents)
    }

    private fun readBounded(input: InputStream, maximum: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maximum) { "APK entry exceeds the read limit" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
