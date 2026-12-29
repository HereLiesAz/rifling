package com.azzahid.jezail.ui.model

import com.azzahid.jezail.features.managers.FridaLifecycleHook

/** A chosen input file. */
data class PickedFile(val name: String, val selectionId: String = java.util.UUID.randomUUID().toString())

/** A patch set that was read and passed strict validation. */
data class PatchSetUi(val id: String, val operations: Int, val description: String)

/** Read-only values discovered from the selected APK; editor fields start from these values. */
data class ManifestDefaults(
    val applicationLabel: String? = null,
    val versionName: String? = null,
    val versionCode: String? = null,
    val minSdkVersion: String? = null,
    val targetSdkVersion: String? = null,
    val maxSdkVersion: String? = null,
    val applicationFlags: Map<String, Boolean> = emptyMap(),
    val permissions: List<String> = emptyList(),
    val metadata: Map<String, String> = emptyMap(),
)

/** Installed package visible to the root-gated APK extractor. */
data class InstalledAppUi(val packageName: String, val label: String)

data class ManifestComponentUi(val type: String, val name: String, val enabled: Boolean)

data class ManifestActivityAliasTargetsUi(val activities: List<String>, val aliases: List<String>)

data class ManifestIntentFilterComponentUi(val type: String, val name: String, val filterCount: Int) {
    val key: String get() = "$type $name"
}

data class AdaptiveIconLayerUi(val iconPath: String, val iconName: String, val layer: String, val resourceType: String, val resourceName: String, val resourceId: Int, val paths: List<String>, val isVector: Boolean) {
    val label: String get() = "$iconName · $layer · $resourceType/$resourceName"
}

data class ResourceDensityFamilyUi(val type: String, val name: String, val extension: String, val paths: List<String>) {
    val label: String get() = "$type/$name.$extension (${paths.size} variants)"
}

data class ResourceValueUi(val packageName: String, val type: String, val name: String, val qualifiers: String, val value: String) {
    val key: String get() = "$packageName:$type/$name [$qualifiers]"
}

/** Non-secret, operator-selected Frida Gadget settings. Secrets are deliberately not persisted in UI state. */
data class GadgetSettingsUi(
    val address: String = "127.0.0.1",
    val port: String = "27042",
    val onPortConflict: String = "fail",
    val onLoad: String = "wait",
    val teardown: String = "minimal",
    val runtime: String = "default",
)

/** What a successful build produced. Hashes are for reproducing and auditing, so they are shown in full, in monospace. */
data class PatchResultUi(
    val changes: Int,
    val signed: Boolean,
    /** The signature check on the output, in words ("Verified"), or null when unsigned. */
    val verification: String?,
    val outputSha256: String,
    val outputBytes: Long,
    /** Lines from the build comparison in the provenance (what changed against the input), possibly empty. */
    val comparison: List<String>,
)

/** Which step of the patch workspace is running, so the control that started it can show the work. */
enum class PatchTaskKind { Apk, PatchSet, Keystore, Build, Save, Suggest }

/** The running step, in words ("Copying 2 of 3"), and how far it has got, 0 to 1, or null when that is not known. */
data class PatchTaskUi(val kind: PatchTaskKind, val label: String, val fraction: Float? = null)

data class PatchUiState(
    val apk: PickedFile?,
    val patchSet: PatchSetUi?,
    /** Why the chosen patch-set document was rejected, or null. */
    val patchSetError: String?,
    val keystore: PickedFile?,
    val working: Boolean,
    val error: String?,
    val result: PatchResultUi?,
    val canSave: Boolean,
    val task: PatchTaskUi? = null,
    /** The operator's own Frida hook script for call capture; null where the screen has none to show (previews, tests). */
    val fridaScript: FridaScriptUi? = null,
    /** The patch-set document as text for the on-screen editor; null when none is chosen or it is too large to edit here. */
    val patchSetText: String? = null,
    /** Draft patch-set text generated from a capture's discoveries, offered separately from the chosen patch set; null when none. */
    val suggestedPatchSetText: String? = null,
    val suggestionCount: Int = 0,
    val manifestDefaults: ManifestDefaults? = null,
    val rootGranted: Boolean = false,
    val installedApps: List<InstalledAppUi> = emptyList(),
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
    val openProjectId: String? = null,
)

/** The saved hook script and whether call capture appends it. [error] is why the last save was refused. */
data class FridaScriptUi(val enabled: Boolean, val text: String, val error: String? = null)
