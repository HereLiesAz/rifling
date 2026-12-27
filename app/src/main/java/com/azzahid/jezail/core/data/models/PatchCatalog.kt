package com.azzahid.jezail.core.data.models

/** Native editor availability is separate from low-level patch-engine support. */
enum class PatchAvailability { NATIVE_EDITOR, PATCH_SET_ONLY, PLANNED, RESTRICTED }

enum class PatchCatalogCategory(val label: String) {
    IDENTITY("Identity & branding"), MANIFEST("Manifest & components"), RESOURCES("Resources & display"),
    DEX("DEX & managed code"), NATIVE("Native libraries & instrumentation"), RUNTIME("Runtime diagnostics"),
    PRIVACY("Privacy & app behavior"), NETWORK("Networking & WebView"), WORKFLOWS("Profiles & automation"),
}

data class PatchCapability(
    val id: String, val title: String, val category: PatchCatalogCategory, val summary: String,
    val availability: PatchAvailability, val engineSupported: Boolean,
)

object PatchCatalog {
    val capabilities: List<PatchCapability> = listOf(
        PatchCapability("manifest.identity", "Application label and version", PatchCatalogCategory.IDENTITY, "Edit application label, version name and version code.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("manifest.flags", "Application flags", PatchCatalogCategory.MANIFEST, "Edit supported debuggable, backup, cleartext, native-library and test-only flags.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("manifest.permissions", "Manifest permissions", PatchCatalogCategory.MANIFEST, "Add or remove supported uses-permission declarations; this does not grant runtime permissions.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("manifest.components", "Component enabled state", PatchCatalogCategory.MANIFEST, "Enable or disable existing uniquely named activities, activity aliases, services, receivers and providers without changing exported access or intent filters.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("manifest.intent-filters", "Intent filter editor", PatchCatalogCategory.MANIFEST, "Add, replace or remove actions, categories and supported data attributes on an exact existing component intent filter.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("manifest.activity-alias", "Activity alias editor", PatchCatalogCategory.MANIFEST, "Create, update or remove activity aliases targeting existing activities, including enabled/exported state, label and permission.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("manifest.metadata", "Application metadata", PatchCatalogCategory.MANIFEST, "Add, edit or remove supported application metadata entries.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("manifest.sdk", "SDK and version metadata", PatchCatalogCategory.MANIFEST, "Edit supported min/target/max SDK metadata.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("dex.smali", "DEX class injection", PatchCatalogCategory.DEX, "Add or replace a class through validated Smali and exact DEX preconditions.", PatchAvailability.PATCH_SET_ONLY, true),
        PatchCapability("dex.method", "DEX method edits", PatchCatalogCategory.DEX, "Replace bounded whole instruction ranges in uniquely identified methods.", PatchAvailability.PATCH_SET_ONLY, true),
        PatchCapability("native.frida-gadget", "Frida Gadget injection", PatchCatalogCategory.NATIVE, "Inject pinned, digest-verified Gadget libraries with selected lifecycle hooks and ABI checks.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("native.library", "Custom native library injection", PatchCatalogCategory.NATIVE, "Package operator-supplied ELF libraries after architecture and dependency validation.", PatchAvailability.PLANNED, false),
        PatchCapability("resources.icons", "Launcher and drawable image replacement", PatchCatalogCategory.RESOURCES, "Replace an existing PNG/WebP drawable or mipmap image with matching format and dimensions.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("resources.values", "Compiled strings and colors", PatchCatalogCategory.RESOURCES, "Edit plain strings and literal ARGB8 colors in resources.arsc while retaining resource IDs and configuration qualifiers; styled strings, references and other color encodings are excluded.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("resources.adaptive", "Adaptive icon layers", PatchCatalogCategory.RESOURCES, "Resolve existing adaptive-icon XML and replace referenced raster-backed foreground, background or monochrome layers; vector layers remain excluded.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("resources.density", "Density variant families", PatchCatalogCategory.RESOURCES, "Replace matching existing PNG/WebP drawable and mipmap density variants as one coordinated edit, scaling to each original pixel size.", PatchAvailability.NATIVE_EDITOR, true),
        PatchCapability("resources.replace", "Other resource replacement", PatchCatalogCategory.RESOURCES, "Replace fonts, layouts, vector drawables and splash resources.", PatchAvailability.PLANNED, false),
        PatchCapability("runtime.trace", "Runtime instrumentation profiles", PatchCatalogCategory.RUNTIME, "Configure explicit method, lifecycle, exception and performance diagnostics.", PatchAvailability.PLANNED, false),
        PatchCapability("network.rules", "Network and WebView rules", PatchCatalogCategory.NETWORK, "Configure transparent domain, proxy, WebView and network diagnostics for authorized testing.", PatchAvailability.PLANNED, false),
        PatchCapability("privacy.permissions", "Privacy and permission controls", PatchCatalogCategory.PRIVACY, "Configure supported permission, storage, screenshot and app-behavior changes.", PatchAvailability.PLANNED, false),
        PatchCapability("workflow.profiles", "Patch profiles and chains", PatchCatalogCategory.WORKFLOWS, "Save versioned patch profiles and apply ordered, validated patch chains.", PatchAvailability.PLANNED, false),
        PatchCapability("restricted.evasion", "Protection bypass and stealth", PatchCatalogCategory.PRIVACY, "Evasion, stealth, protected identifier forgery and security-control bypass are outside project scope.", PatchAvailability.RESTRICTED, false),
    )

    fun search(query: String): List<PatchCapability> {
        val term = query.trim().lowercase()
        if (term.isEmpty()) return capabilities
        return capabilities.filter {
            it.id.lowercase().contains(term) || it.title.lowercase().contains(term) ||
                it.category.label.lowercase().contains(term) || it.summary.lowercase().contains(term)
        }
    }
}

/** Values entered in the native manifest editor. Null/empty values mean leave that field unchanged. */
data class ManifestPatchDraft(
    val applicationLabel: String? = null, val versionName: String? = null, val versionCode: String? = null,
    val applicationFlags: Map<String, Boolean> = emptyMap(),
    val permissionsToAdd: List<String> = emptyList(), val permissionsToRemove: List<String> = emptyList(),
    val minSdkVersion: String? = null, val targetSdkVersion: String? = null, val maxSdkVersion: String? = null,
    val metadataToSet: Map<String, String> = emptyMap(), val metadataToRemove: List<String> = emptyList(),
)
