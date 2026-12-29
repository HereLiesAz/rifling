package com.azzahid.jezail.ui.screens.patch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.features.managers.FridaLifecycleHook
import com.azzahid.jezail.core.data.models.ManifestPatchDraft
import com.azzahid.jezail.core.data.models.ManifestComponentEnabledDraft
import com.azzahid.jezail.core.data.models.ResourceValueCandidate
import com.azzahid.jezail.core.data.models.ManifestIntentFilterDraft
import com.azzahid.jezail.core.data.models.ManifestActivityAliasDraft
import com.azzahid.jezail.ui.model.ManifestComponentUi
import com.azzahid.jezail.ui.model.ResourceValueUi
import com.azzahid.jezail.ui.model.ResourceDensityFamilyUi
import com.azzahid.jezail.ui.model.AdaptiveIconLayerUi
import com.azzahid.jezail.ui.model.ManifestIntentFilterComponentUi
import com.azzahid.jezail.ui.model.ManifestActivityAliasTargetsUi
import com.azzahid.jezail.core.data.models.PatchCatalog
import com.azzahid.jezail.core.data.models.PatchAvailability
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.HoldAction
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.model.PatchTaskKind
import com.azzahid.jezail.ui.model.PatchTaskUi
import com.azzahid.jezail.ui.components.percentLabel
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.RiflingTextArea
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.components.TitleText
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.PatchResultUi
import com.azzahid.jezail.ui.model.PatchUiState
import com.azzahid.jezail.ui.model.GadgetSettingsUi
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyOfferPhase

/**
 * What the user types to unlock the signing key for one build. It lives in the screen's local state only, is handed to
 * [PatchActions.onBuild] and is never part of [PatchUiState], so it cannot be saved, logged or restored.
 */
data class SigningSecrets(val keystorePassphrase: String, val alias: String)

data class PatchActions(
    val onChooseApk: () -> Unit,
    val onChoosePatchSet: () -> Unit,
    val onChooseKeystore: () -> Unit,
    val onBuild: (SigningSecrets, String?, Set<String>, Set<FridaLifecycleHook>, GadgetSettingsUi) -> Unit,
    val onSaveApk: () -> Unit,
    val onSaveProvenance: () -> Unit,
    val onDiscard: () -> Unit,
    val onFridaEnabled: (Boolean) -> Unit = {},
    val onFridaSave: (String) -> Unit = {},
    val onFridaExport: () -> Unit = {},
    val onApplyPatchSet: (String) -> Unit = {},
    val onChooseRecording: () -> Unit = {},
    val onUseSuggestedPatchSet: () -> Unit = {},
    val onGenerateManifestPatch: (ManifestPatchDraft) -> Unit = {},
    val onChooseResourceImage: (String) -> Unit = {},
    val onChooseResourceFamily: (List<String>) -> Unit = {},
    val onChooseAdaptiveIconLayer: (AdaptiveIconLayerUi) -> Unit = {},
    val onGenerateComponentPatch: (List<ManifestComponentEnabledDraft>) -> Unit = {},
    val onGenerateResourceValue: (ResourceValueCandidate, String) -> Unit = { _, _ -> },
    val onGenerateIntentFilter: (ManifestIntentFilterDraft) -> Unit = {},
    val onGenerateActivityAlias: (ManifestActivityAliasDraft) -> Unit = {},
    /** Save the current, applied patch-set text (and provenance, if built) as a named developer project. */
    val onSaveAsProject: (name: String) -> Unit = {},
    /** Restore a saved project's patch-set text onto this workspace; the chosen APK, if any, is unaffected. */
    val onOpenProject: (id: String) -> Unit = {},
    val onDeleteProject: (id: String) -> Unit = {},
    val onRefreshInstalledApps: () -> Unit = {},
    val onChooseInstalledApp: (String) -> Unit = {},
)

/**
 * Patch: build a modified, re-signed copy of an APK you own. Four steps, each with its own status; Build is the single Heroic action and
 * is blocked, with the reason printed, until the APK and a valid patch set are chosen. Nothing is installed and the input is never
 * modified.
 */
@Composable
fun PatchScreen(state: PatchUiState, actions: PatchActions, modifier: Modifier = Modifier) {
    var typed by remember { mutableStateOf("") }
    var installedAppsExpanded by remember { mutableStateOf(false) }
    // The passphrase is cleared only once a build has actually started; a refused tap keeps what was typed.
    LaunchedEffect(state.working) { if (state.working) typed = "" }
    var alias by remember { mutableStateOf("") }
    var gadgetEnabled by remember { mutableStateOf(false) }
    var gadgetSelectedHooks by remember { mutableStateOf<Set<FridaLifecycleHook>>(emptySet()) }
    var gadgetAbis by remember { mutableStateOf(emptySet<String>()) }
    var gadgetAddress by remember { mutableStateOf("127.0.0.1") }
    var gadgetPort by remember { mutableStateOf("27042") }
    var gadgetPortConflict by remember { mutableStateOf("fail") }
    var gadgetOnLoad by remember { mutableStateOf("wait") }
    var gadgetTeardown by remember { mutableStateOf("minimal") }
    var gadgetRuntime by remember { mutableStateOf("default") }
    LaunchedEffect(state.apk?.name, state.gadgetCandidates) {
        gadgetSelectedHooks = state.gadgetCandidates.firstOrNull {
            it.kind == FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT
        }?.let(::setOf).orEmpty()
    }
    val gadgetReady = !gadgetEnabled || (
        state.gadgetApplicationClass != null && gadgetSelectedHooks.isNotEmpty() && gadgetAbis.isNotEmpty()
    )
    val ready = state.apk != null && state.patchSet != null && gadgetReady
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Hint("For apps you own or are authorised to test. The original APK is never modified and nothing is installed.")
        }
        item {
            StepCard(1, "APK", state.apk?.name ?: "No APK chosen") {
                val task = state.task.of(PatchTaskKind.Apk)
                RiflingOffer(
                    "Choose the APK to patch",
                    OfferLabels(if (state.apk == null) "Choose APK" else "Choose another APK", progress = task.words()),
                    actions.onChooseApk,
                    phase = task.phase(),
                    progress = task?.fraction,
                )
                if (state.rootGranted) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { installedAppsExpanded = true }, enabled = state.installedApps.isNotEmpty()) {
                            Text("Choose installed app")
                        }
                        TextButton(onClick = actions.onRefreshInstalledApps) { Text("Refresh") }
                    }
                    DropdownMenu(
                        expanded = installedAppsExpanded,
                        onDismissRequest = { installedAppsExpanded = false },
                        modifier = Modifier.heightIn(max = 360.dp),
                    ) {
                        state.installedApps.forEach { app ->
                            DropdownMenuItem(
                                text = { Text(app.label + " · " + app.packageName, style = RiflingType.Body) },
                                onClick = {
                                    installedAppsExpanded = false
                                    actions.onChooseInstalledApp(app.packageName)
                                },
                            )
                        }
                    }
                    if (state.installedApps.isEmpty()) Hint("No installed apps were found. Refresh the list.")
                } else {
                    TextButton(onClick = actions.onRefreshInstalledApps) { Text("Check root access") }
                    Hint("Installed-app extraction is available only after Rifling has been granted root access.")
                }
            }
        }
        item { ManifestQuickEditorCard(state.apk?.selectionId, state.manifestDefaults, actions.onGenerateManifestPatch) }
        item { ManifestComponentQuickEditorCard(state.apk?.name, state.apk?.selectionId, state.manifestComponents, actions.onGenerateComponentPatch) }
        item { ManifestActivityAliasQuickEditorCard(state.apk?.selectionId, state.manifestActivityAliasTargets, actions.onGenerateActivityAlias) }
        item { ManifestIntentFilterQuickEditorCard(state.apk?.selectionId, state.manifestIntentFilterComponents, actions.onGenerateIntentFilter) }
        item { ResourceQuickEditorCard(state.apk?.name, state.resourceCandidates, actions.onChooseResourceImage) }
        item { ResourceDensityFamilyCard(state.apk?.selectionId, state.resourceFamilies, actions.onChooseResourceFamily) }
        item { AdaptiveIconLayerCard(state.apk?.selectionId, state.adaptiveIconLayers, actions.onChooseAdaptiveIconLayer) }
        item { ResourceValueQuickEditorCard(state.apk?.selectionId, state.resourceValues, actions.onGenerateResourceValue) }
        item { PatchCatalogCard() }
        item { SuggestionsCard(state, actions) }
        item {
            StepCard(2, "Patch set", state.patchSet?.let { "${it.id}: ${it.operations} operations" } ?: "No patch set chosen") {
                state.patchSet?.let { Hint(it.description) }
                state.patchSetError?.let { Text(it, style = RiflingType.Body, color = RiflingPalette.Danger) }
                val task = state.task.of(PatchTaskKind.PatchSet)
                RiflingOffer(
                    "Choose the patch set document",
                    OfferLabels(if (state.patchSet == null) "Choose patch set" else "Choose another", progress = task.words()),
                    actions.onChoosePatchSet,
                    phase = task.phase(),
                    progress = task?.fraction,
                )
                Hint("A JSON document that names the exact bytes or entries it changes.")
                state.patchSetText?.let { current ->
                    var edited by remember(current) { mutableStateOf(current) }
                    RiflingTextArea(edited, { edited = it }, label = "Edit the patch set", minHeight = 160.dp, maxLength = 64 * 1024)
                    if (edited != current) {
                        RiflingOffer("Apply the edited patch set", OfferLabels("Apply changes"), { actions.onApplyPatchSet(edited) })
                        Hint("Checked the same way as a chosen file. Applying clears the built APK; build again after.")
                    }
                }
                DeveloperProjectsSection(state, actions)
            }
        }
        item {
            StepCard(3, "Signing", state.keystore?.name ?: "No keystore: the build will be unsigned") {
                val task = state.task.of(PatchTaskKind.Keystore)
                RiflingOffer(
                    "Choose a PKCS#12 keystore",
                    OfferLabels(if (state.keystore == null) "Choose keystore" else "Choose another", progress = task.words()),
                    actions.onChooseKeystore,
                    phase = task.phase(),
                    progress = task?.fraction,
                )
                if (state.keystore != null) {
                    ConveyField(value = typed, onValueChange = { typed = it }, label = "Keystore passphrase", masked = true)
                    ConveyField(value = alias, onValueChange = { alias = it }, label = "Key alias (only if the keystore holds several)")
                    Hint("The passphrase is used for one build, then cleared; type it again to rebuild. The keystore stays in private storage until you discard the workspace.")
                } else {
                    Hint("An unsigned APK cannot be installed until it is signed.")
                }
            }
        }
        item {
            RiflingCard {
                SectionHeader("Optional  Frida Gadget")
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Checkbox(checked = gadgetEnabled, onCheckedChange = { gadgetEnabled = it })
                    Text("Inject Frida Gadget 17.32.3", style = RiflingType.Body)
                }
                if (gadgetEnabled) {
                    Hint("Manifest Application: ${state.gadgetApplicationClass ?: "not resolved"}")
                    state.gadgetDiscoveryError?.let { Text("Lifecycle discovery unavailable: $it", style = RiflingType.Body, color = RiflingPalette.Danger) }
                    if (state.gadgetCandidates.isEmpty()) {
                        Hint("No eligible manifest-declared lifecycle classes were discovered. Choose a supported APK with a custom Application class and compiled DEX metadata.")
                    } else {
                        SectionHeader("Discovered lifecycle hooks")
                        state.gadgetCandidates.forEach { candidate ->
                            val className = candidate.classDescriptor.removePrefix("L").removeSuffix(";").replace('/', '.')
                            val label = when (candidate.kind) {
                                FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT -> "Application.attachBaseContext(Context)"
                                FridaLifecycleHook.Kind.APPLICATION_ON_CREATE -> "Application.onCreate()"
                                FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE -> "Activity.onCreate(Bundle)"
                                FridaLifecycleHook.Kind.ACTIVITY_ON_START -> "Activity.onStart()"
                                FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME -> "Activity.onResume()"
                                FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE -> "ContentProvider.onCreate()"
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Checkbox(
                                    checked = candidate in gadgetSelectedHooks,
                                    onCheckedChange = { checked ->
                                        gadgetSelectedHooks = if (checked) gadgetSelectedHooks + candidate else gadgetSelectedHooks - candidate
                                    },
                                )
                                Text("$label · $className", style = RiflingType.Body)
                            }
                        }
                    }
                    Hint("Candidates are limited to classes declared by the compiled manifest and verified against the complete DEX superclass hierarchy. Select only the hooks you need.")
                    Hint("The target must already declare android.permission.INTERNET or the patch set must add it. Gadget listen mode uses a local socket.")
                    Hint("Select only ABIs actually supported by the target APK. Gadget is downloaded at build time and its archive checksum and ELF architecture are verified.")
                    listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64").forEach { abi ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(checked = abi in gadgetAbis, onCheckedChange = { checked ->
                                gadgetAbis = if (checked) gadgetAbis + abi else gadgetAbis - abi
                            })
                            Text(abi, style = RiflingType.Body)
                        }
                    }
                    SectionHeader("Gadget configuration")
                    GadgetChoice("Loopback address", gadgetAddress, listOf("127.0.0.1", "::1")) { gadgetAddress = it }
                    ConveyField(value = gadgetPort, onValueChange = { gadgetPort = it.filter(Char::isDigit).take(5) }, label = "Listen port")
                    GadgetChoice("Port conflict", gadgetPortConflict, listOf("fail", "pick-next")) { gadgetPortConflict = it }
                    GadgetChoice("On load", gadgetOnLoad, listOf("wait", "resume")) { gadgetOnLoad = it }
                    GadgetChoice("Teardown", gadgetTeardown, listOf("minimal", "full")) { gadgetTeardown = it }
                    GadgetChoice("Runtime", gadgetRuntime, listOf("default", "qjs", "v8")) { gadgetRuntime = it }
                    Hint("Only loopback addresses are selectable. These non-secret settings are written into each selected ABI's generated libgadget.config.so and recorded in build provenance.")
                }
            }
        }
        state.fridaScript?.let { script -> item { FridaScriptCard(script, actions) } }
        item {
            RiflingCard {
                SectionHeader("4  Build")
                RiflingOffer(
                    purpose = "Build the patched APK",
                    labels = OfferLabels(if (state.result != null) "Rebuild patched APK" else "Build patched APK", progress = state.task.of(PatchTaskKind.Build).words("Building")),
                    onInvoke = { actions.onBuild(
                        SigningSecrets(typed, alias),
                        state.gadgetApplicationClass.takeIf { gadgetEnabled },
                        if (gadgetEnabled) gadgetAbis else emptySet(),
                        if (gadgetEnabled) gadgetSelectedHooks else emptySet(),
                        GadgetSettingsUi(gadgetAddress, gadgetPort, gadgetPortConflict, gadgetOnLoad, gadgetTeardown, gadgetRuntime),
                    ) },
                    weight = ConveyWeight.Heroic,
                    phase = if (state.working) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                    progress = state.task.of(PatchTaskKind.Build)?.fraction,
                    blocked = !ready,
                    fullWidth = true,
                )
                if (!ready) Hint(if (gadgetEnabled && !gadgetReady) "Select at least one discovered lifecycle hook and one ABI, or turn Gadget off." else "Choose an APK and a valid patch set first.")
                state.error?.let { Text(it, style = RiflingType.Body, color = RiflingPalette.Danger) }
            }
        }
        state.result?.let { result ->
            item { ResultCard(result, state.canSave, state.task.of(PatchTaskKind.Save), actions) }
        }
        if (state.apk != null || state.patchSet != null || state.keystore != null || state.result != null) {
            item { DiscardCard(unsavedResult = state.result != null && state.canSave, onDiscard = actions.onDiscard) }
        }
    }
}

@Composable
private fun GadgetChoice(label: String, selected: String, options: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember(label) { mutableStateOf(false) }
    Column {
        TextButton(onClick = { expanded = true }) { Text("$label: $selected") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = {
                    expanded = false
                    onSelect(option)
                })
            }
        }
    }
}

/** The running step if it is [kind], else null: only the control that started a step shows it. */
private fun PatchTaskUi?.of(kind: PatchTaskKind): PatchTaskUi? = this?.takeIf { it.kind == kind }

private fun PatchTaskUi?.phase(): ConveyOfferPhase = if (this != null) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite

private fun PatchTaskUi?.words(fallback: String = "Working"): String = if (this == null) fallback else percentLabel(label, fraction)


@Composable
private fun ManifestQuickEditorCard(
    selectionId: String?,
    defaults: com.azzahid.jezail.ui.model.ManifestDefaults?,
    onGenerate: (ManifestPatchDraft) -> Unit,
) {
    val enabled = selectionId != null
    var label by remember(selectionId) { mutableStateOf(defaults?.applicationLabel.orEmpty()) }
    var versionName by remember(selectionId) { mutableStateOf(defaults?.versionName.orEmpty()) }
    var versionCode by remember(selectionId) { mutableStateOf(defaults?.versionCode.orEmpty()) }
    var addPermissions by remember { mutableStateOf("") }
    var removePermissions by remember { mutableStateOf("") }
    var minSdk by remember(selectionId) { mutableStateOf(defaults?.minSdkVersion.orEmpty()) }
    var targetSdk by remember(selectionId) { mutableStateOf(defaults?.targetSdkVersion.orEmpty()) }
    var maxSdk by remember(selectionId) { mutableStateOf(defaults?.maxSdkVersion.orEmpty()) }
    var metadataName by remember(selectionId) { mutableStateOf(defaults?.metadata?.entries?.singleOrNull()?.key.orEmpty()) }
    var metadataValue by remember(selectionId) { mutableStateOf(defaults?.metadata?.entries?.singleOrNull()?.value.orEmpty()) }
    var removeMetadataName by remember { mutableStateOf("") }
    var overrides by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    var values by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    LaunchedEffect(selectionId) {
        label = defaults?.applicationLabel.orEmpty()
        versionName = defaults?.versionName.orEmpty()
        versionCode = defaults?.versionCode.orEmpty()
        addPermissions = ""
        removePermissions = ""
        minSdk = ""
        targetSdk = ""
        maxSdk = ""
        metadataName = ""
        metadataValue = ""
        removeMetadataName = ""
        minSdk = defaults?.minSdkVersion.orEmpty()
        targetSdk = defaults?.targetSdkVersion.orEmpty()
        maxSdk = defaults?.maxSdkVersion.orEmpty()
        metadataName = defaults?.metadata?.entries?.singleOrNull()?.key.orEmpty()
        metadataValue = defaults?.metadata?.entries?.singleOrNull()?.value.orEmpty()
        overrides = emptyMap()
        values = emptyMap()
    }
    val flags = listOf(
        "debuggable" to "Debuggable",
        "allowBackup" to "Allow backup",
        "extractNativeLibs" to "Extract native libraries",
        "testOnly" to "Test-only install",
    )
    val metadataDraftValid = (metadataName.isBlank() && metadataValue.isBlank()) || (metadataName.isNotBlank() && metadataValue.isNotBlank())
    val changedFlags = overrides.mapNotNull { (key, _) ->
        val value = values[key] ?: defaults?.applicationFlags?.get(key) ?: true
        if (defaults?.applicationFlags?.get(key) != value) key to value else null
    }.toMap()
    val hasChanges = (label.isNotBlank() && label != defaults?.applicationLabel) ||
        (versionName.isNotBlank() && versionName != defaults?.versionName) ||
        (versionCode.isNotBlank() && versionCode != defaults?.versionCode) ||
        addPermissions.isNotBlank() || removePermissions.isNotBlank() ||
        (minSdk.isNotBlank() && minSdk != defaults?.minSdkVersion) ||
        (targetSdk.isNotBlank() && targetSdk != defaults?.targetSdkVersion) ||
        (maxSdk.isNotBlank() && maxSdk != defaults?.maxSdkVersion) ||
        (metadataName.isNotBlank() && metadataValue.isNotBlank() && defaults?.metadata?.get(metadataName.trim()) != metadataValue) ||
        removeMetadataName.isNotBlank() || changedFlags.isNotEmpty()
    RiflingCard {
        SectionHeader("Point-and-click manifest patches")
        Hint("Generate a patch set from supported manifest edits. The selected APK's exact manifest hash is attached automatically; the original APK is never changed. Text values must be printable ASCII.")
        ConveyField(value = label, onValueChange = { label = it }, label = "Application label")
        ConveyField(value = versionName, onValueChange = { versionName = it }, label = "Version name")
        ConveyField(value = versionCode, onValueChange = { versionCode = it.filter(Char::isDigit) }, label = "Version code")
        SectionHeader("Application flags")
        flags.forEach { (key, title) ->
            val active = key in overrides
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Checkbox(checked = active, onCheckedChange = { checked ->
                    overrides = if (checked) overrides + (key to true) else overrides - key
                })
                Text("Override $title", style = RiflingType.Body)
            }
            if (active) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RadioButton(selected = values[key] ?: defaults?.applicationFlags?.get(key) ?: true, onClick = { values = values + (key to true) })
                    Text("On", style = RiflingType.Body)
                    RadioButton(selected = (values[key] ?: defaults?.applicationFlags?.get(key)) == false, onClick = { values = values + (key to false) })
                    Text("Off", style = RiflingType.Body)
                }
            }
        }
        SectionHeader("SDK compatibility")
        ConveyField(value = minSdk, onValueChange = { minSdk = it.filter(Char::isDigit) }, label = "Minimum SDK version")
        ConveyField(value = targetSdk, onValueChange = { targetSdk = it.filter(Char::isDigit) }, label = "Target SDK version")
        ConveyField(value = maxSdk, onValueChange = { maxSdk = it.filter(Char::isDigit) }, label = "Maximum SDK version")
        Hint("SDK changes can make an APK incompatible with its APIs or installation environment. Set only values you have checked.")
        SectionHeader("Application metadata")
        ConveyField(value = metadataName, onValueChange = { metadataName = it }, label = "Metadata name to add or update")
        ConveyField(value = metadataValue, onValueChange = { metadataValue = it }, label = "Metadata string value")
        ConveyField(value = removeMetadataName, onValueChange = { removeMetadataName = it }, label = "Metadata name to remove")
        SectionHeader("Permissions")
        if (!defaults?.permissions.isNullOrEmpty()) {
            Hint("Currently declared: " + defaults!!.permissions.joinToString(", "))
        }
        ConveyField(value = addPermissions, onValueChange = { addPermissions = it }, label = "Add permissions (comma or newline separated)")
        ConveyField(value = removePermissions, onValueChange = { removePermissions = it }, label = "Remove permissions (comma or newline separated)")
        RiflingOffer(
            purpose = "Generate manifest patch set",
            labels = OfferLabels("Generate patch set"),
            onInvoke = {
                onGenerate(
                    ManifestPatchDraft(
                        applicationLabel = label.takeIf { it.isNotBlank() && it != defaults?.applicationLabel },
                        versionName = versionName.takeIf { it.isNotBlank() && it != defaults?.versionName },
                        versionCode = versionCode.takeIf { it.isNotBlank() && it != defaults?.versionCode },
                        applicationFlags = changedFlags,
                        permissionsToAdd = addPermissions.split(',', '\n').map(String::trim).filter(String::isNotEmpty),
                        permissionsToRemove = removePermissions.split(',', '\n').map(String::trim).filter(String::isNotEmpty),
                        minSdkVersion = minSdk.takeIf { it.isNotBlank() && it != defaults?.minSdkVersion },
                        targetSdkVersion = targetSdk.takeIf { it.isNotBlank() && it != defaults?.targetSdkVersion },
                        maxSdkVersion = maxSdk.takeIf { it.isNotBlank() && it != defaults?.maxSdkVersion },
                        metadataToSet = if (metadataName.isNotBlank() && metadataValue.isNotBlank() &&
                            defaults?.metadata?.get(metadataName.trim()) != metadataValue) {
                            mapOf(metadataName.trim() to metadataValue)
                        } else emptyMap(),
                        metadataToRemove = removeMetadataName.split(',', '\n').map(String::trim).filter(String::isNotEmpty),
                    )
                )
            },
            blocked = !enabled || !hasChanges || !metadataDraftValid,
            fullWidth = true,
        )
        if (!enabled) Hint("Choose an APK first.")
        else if (!metadataDraftValid) Hint("Enter both a metadata name and value, or leave both blank.")
        else if (!hasChanges) Hint("Choose at least one field or flag to change.")
        else Hint("The generated patch set replaces the currently selected patch set. Review it before building.")
    }
}


@Composable
private fun ManifestActivityAliasQuickEditorCard(
    selectionId: String?, targets: ManifestActivityAliasTargetsUi?, onGenerate: (ManifestActivityAliasDraft) -> Unit,
) {
    var mode by remember(selectionId) { mutableStateOf("add") }
    var aliasName by remember(selectionId, mode) { mutableStateOf("") }
    var selectedAlias by remember(selectionId) { mutableStateOf("") }
    var targetActivity by remember(selectionId) { mutableStateOf("") }
    var enabled by remember(selectionId) { mutableStateOf(true) }
    var exported by remember(selectionId) { mutableStateOf(false) }
    var label by remember(selectionId) { mutableStateOf("") }
    var permission by remember(selectionId) { mutableStateOf("") }
    var error by remember(selectionId) { mutableStateOf<String?>(null) }
    val activities = targets?.activities.orEmpty()
    val aliases = targets?.aliases.orEmpty()
    val activeAlias = aliases.firstOrNull { it == selectedAlias } ?: aliases.firstOrNull()
    val effectiveName = if (mode == "add") aliasName else activeAlias.orEmpty()
    val effectiveTargetActivity = targetActivity.ifBlank { activities.firstOrNull().orEmpty() }
    RiflingCard {
        SectionHeader("Activity aliases")
        Hint("Create an alias for an existing activity, update its target/visibility/label/permission, or remove the alias and its nested filters. Use the intent-filter editor below to add filters after creating an alias.")
        if (selectionId == null) {
            Hint("Choose an APK first.")
        } else if (targets == null) {
            Hint("Manifest component discovery failed for this APK.")
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("add", "update", "remove").forEach { option ->
                    TextButton(onClick = { mode = option; error = null }) {
                        Text((if (mode == option) "● " else "") + option.uppercase())
                    }
                }
            }
            if (mode != "add") {
                KeyValueRow("Existing aliases", aliases.size.toString())
                aliases.take(30).forEach { alias ->
                    TextButton(onClick = { selectedAlias = alias; aliasName = alias }) {
                        Text((if (activeAlias == alias) "● " else "") + alias)
                    }
                }
            }
            if (mode == "add") {
                ConveyField(value = aliasName, onValueChange = { aliasName = it }, label = "New alias class name")
            } else {
                KeyValueRow("Alias", effectiveName.ifBlank { "Select an alias" })
            }
            if (mode != "remove") {
                KeyValueRow("Target activity", effectiveTargetActivity.ifBlank { "Select an activity" })
                activities.take(30).forEach { activity ->
                    TextButton(onClick = { targetActivity = activity }) {
                        Text((if (effectiveTargetActivity == activity) "● " else "") + activity)
                    }
                }
                com.azzahid.jezail.ui.components.SwitchRow(
                    title = "Alias enabled", hint = "Controls whether Android can launch this alias.",
                    checked = enabled, onCheckedChange = { enabled = it },
                )
                com.azzahid.jezail.ui.components.SwitchRow(
                    title = "Exported", hint = "Controls whether other apps can launch the alias.",
                    checked = exported, onCheckedChange = { exported = it },
                )
                ConveyField(value = label, onValueChange = { label = it }, label = "Optional label")
                ConveyField(value = permission, onValueChange = { permission = it }, label = "Optional permission")
            }
            error?.let { Text(it, color = RiflingPalette.Danger, style = RiflingType.Caption) }
            RiflingOffer(
                purpose = "Generate activity-alias patch",
                labels = OfferLabels("Prepare ${mode.uppercase()} alias"),
                onInvoke = {
                    val draft = if (mode == "remove") {
                        ManifestActivityAliasDraft("remove", effectiveName)
                    } else {
                        ManifestActivityAliasDraft(
                            mode, effectiveName, effectiveTargetActivity, enabled, exported,
                            label.trim().ifEmpty { null }, permission.trim().ifEmpty { null },
                        )
                    }
                    runCatching { onGenerate(draft) }.onFailure { error = it.message ?: "Could not prepare activity-alias patch" }
                },
                blocked = effectiveName.isBlank() || (mode != "remove" && (activities.isEmpty() || effectiveTargetActivity.isBlank())) ||
                    (mode != "add" && aliases.isEmpty()),
                fullWidth = true,
            )
            if (targets.activities.size > 30 || aliases.size > 30) Hint("Showing the first 30 targets in each list.")
        }
    }
}

@Composable
private fun ManifestIntentFilterQuickEditorCard(
    selectionId: String?, components: List<ManifestIntentFilterComponentUi>,
    onGenerate: (ManifestIntentFilterDraft) -> Unit,
) {
    var query by remember(selectionId) { mutableStateOf("") }
    var selectedKey by remember(selectionId) { mutableStateOf("") }
    val matches = components.filter { it.key.contains(query, ignoreCase = true) }.take(30)
    val selected = components.firstOrNull { it.key == selectedKey } ?: matches.firstOrNull()
    var mode by remember(selectionId, selected?.key) { mutableStateOf("add") }
    var filterIndex by remember(selectionId, selected?.key) { mutableStateOf(0) }
    var actionsText by remember(selectionId, selected?.key) { mutableStateOf("android.intent.action.VIEW") }
    var categoriesText by remember(selectionId, selected?.key) { mutableStateOf("android.intent.category.DEFAULT") }
    var dataText by remember(selectionId, selected?.key) { mutableStateOf("scheme=https;host=example.com") }
    var error by remember(selectionId, selected?.key) { mutableStateOf<String?>(null) }
    RiflingCard {
        SectionHeader("Intent filters")
        Hint("Add, replace or remove an exact intent-filter on an existing activity, alias, service, receiver or provider. Actions and categories are comma-separated; each data rule is one line of semicolon-separated key=value pairs.")
        if (selectionId == null) {
            Hint("Choose an APK first.")
        } else if (components.isEmpty()) {
            Hint("No unambiguous literal manifest components were found.")
        } else {
            KeyValueRow("Components", components.size.toString())
            ConveyField(value = query, onValueChange = { query = it }, label = "Find a manifest component")
            matches.forEach { component ->
                TextButton(onClick = { selectedKey = component.key }) {
                    Text((if (selected?.key == component.key) "● " else "") + component.key + " · ${component.filterCount} filter(s)", style = RiflingType.Caption)
                }
            }
            selected?.let { component ->
                KeyValueRow("Selected component", component.key)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("add", "replace", "remove").forEach { option ->
                        TextButton(
                            onClick = { mode = option; error = null },
                            enabled = option == "add" || component.filterCount > 0,
                        ) { Text((if (mode == option) "● " else "") + option.uppercase()) }
                    }
                }
                if (mode == "add") {
                    KeyValueRow("New filter index", component.filterCount.toString())
                } else {
                    KeyValueRow("Existing filters", component.filterCount.toString())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (0 until component.filterCount).forEach { index ->
                            TextButton(onClick = { filterIndex = index }) {
                                Text((if (filterIndex == index) "● " else "") + "Filter $index")
                            }
                        }
                    }
                }
                if (mode != "remove") {
                    ConveyField(value = actionsText, onValueChange = { actionsText = it }, label = "Actions (comma-separated)")
                    ConveyField(value = categoriesText, onValueChange = { categoriesText = it }, label = "Categories (comma-separated)")
                    com.azzahid.jezail.ui.components.RiflingTextArea(
                        dataText, { dataText = it }, label = "Data rules (one per line)", minHeight = 100.dp, maxLength = 2_000,
                    )
                }
                error?.let { Text(it, color = RiflingPalette.Danger, style = RiflingType.Caption) }
                RiflingOffer(
                    purpose = "Generate manifest intent-filter patch",
                    labels = OfferLabels("Prepare ${mode.uppercase()} filter"),
                    onInvoke = {
                        runCatching {
                            fun splitValues(value: String) = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                            val dataRules = if (mode == "remove") emptyList() else dataText.lineSequence().map { it.trim() }
                                .filter { it.isNotEmpty() }.map { line ->
                                    line.split(';').associate { pair ->
                                        val equals = pair.indexOf('=')
                                        require(equals in 1 until pair.lastIndex) { "Use key=value pairs separated by semicolons." }
                                        pair.substring(0, equals).trim() to pair.substring(equals + 1).trim()
                                    }
                                }.toList()
                            ManifestIntentFilterDraft(
                                component.type, component.name, if (mode == "add") component.filterCount else filterIndex, mode,
                                if (mode == "remove") emptyList() else splitValues(actionsText),
                                if (mode == "remove") emptyList() else splitValues(categoriesText),
                                dataRules,
                            )
                        }.onSuccess { onGenerate(it); error = null }
                            .onFailure { error = it.message ?: "Invalid intent-filter values" }
                    },
                    blocked = mode != "add" && (component.filterCount == 0 || filterIndex !in 0 until component.filterCount),
                    fullWidth = true,
                )
            }
            if (matches.isEmpty()) Hint("No components match that search.")
            if (components.size > matches.size) Hint("Showing up to 30 components. Narrow the search to find a specific target.")
        }
    }
}

@Composable
private fun ManifestComponentQuickEditorCard(
    apkName: String?, selectionId: String?, components: List<ManifestComponentUi>,
    onGenerate: (List<ManifestComponentEnabledDraft>) -> Unit,
) {
    var query by remember(selectionId) { mutableStateOf("") }
    var desired by remember(selectionId, components) { mutableStateOf(components.associate { (it.type to it.name) to it.enabled }) }
    val visible = components.filter { "${it.type} ${it.name}".contains(query, ignoreCase = true) }.take(200)
    RiflingCard {
        SectionHeader("Manifest components")
        Hint("Enable or disable an existing activity, activity alias, service, broadcast receiver or content provider. Only unique, literal declarations are editable. Exported access and intent filters are left unchanged.")
        if (apkName == null) {
            Hint("Choose an APK first.")
        } else if (components.isEmpty()) {
            Hint("No supported literal component declarations were found, or the compiled manifest could not be parsed.")
        } else {
            KeyValueRow("Discovered components", components.size.toString())
            ConveyField(value = query, onValueChange = { query = it }, label = "Filter component names")
            visible.forEach { component ->
                val key = component.type to component.name
                com.azzahid.jezail.ui.components.SwitchRow(
                    title = component.name,
                    hint = "${component.type} · ${if (component.enabled) "enabled" else "disabled"} in source APK",
                    checked = desired[key] ?: component.enabled,
                    onCheckedChange = { checked -> desired = desired + (key to checked) },
                )
            }
            if (components.size > visible.size) Hint("Showing ${visible.size} matching entries. Filter to find others.")
            val changes = components.mapNotNull { component ->
                val target = desired[component.type to component.name] ?: component.enabled
                if (target == component.enabled) null else ManifestComponentEnabledDraft(component.type, component.name, target)
            }
            RiflingOffer(
                purpose = "Generate component enabled-state changes",
                labels = OfferLabels("Generate ${changes.size} component change(s)"),
                onInvoke = { onGenerate(changes) },
                blocked = changes.isEmpty(),
                fullWidth = true,
            )
        }
    }
}

@Composable
private fun AdaptiveIconLayerCard(
    selectionId: String?, layers: List<AdaptiveIconLayerUi>, onChoose: (AdaptiveIconLayerUi) -> Unit,
) {
    var query by remember(selectionId) { mutableStateOf("") }
    val matches = layers.filter { it.label.contains(query, ignoreCase = true) }.take(20)
    RiflingCard {
        SectionHeader("Adaptive icon layers")
        Hint("Finds existing adaptive-icon XML and resolves foreground/background/monochrome references. Raster layers can be replaced in place; vector layers can be replaced by adding a new five-density raster resource and redirecting the XML reference.")
        if (selectionId == null) {
            Hint("Choose an APK first.")
        } else if (layers.isEmpty()) {
            Hint("No supported raster or vector adaptive-icon layers were found. Color-only backgrounds remain editable in the compiled color editor.")
        } else {
            KeyValueRow("Editable layers", layers.size.toString())
            ConveyField(value = query, onValueChange = { query = it }, label = "Find an adaptive icon layer")
            matches.forEach { layer ->
                TextButton(onClick = { onChoose(layer) }) {
                    Text(layer.label + if (layer.isVector) " · vector, create raster replacement" else " · " + layer.paths.size + " image file(s)", style = RiflingType.Caption)
                }
            }
            if (matches.isEmpty()) Hint("No adaptive icon layers match that search.")
        }
    }
}

@Composable
private fun ResourceDensityFamilyCard(
    selectionId: String?, families: List<ResourceDensityFamilyUi>, onChoose: (List<String>) -> Unit,
) {
    var query by remember(selectionId) { mutableStateOf("") }
    val matches = families.filter { it.label.contains(query, ignoreCase = true) }.take(20)
    RiflingCard {
        SectionHeader("Density variant families")
        Hint("Choose one matching drawable/mipmap family. The selected image is resized to each existing density's exact pixel dimensions, encoded in the original format, and patched as one operation set.")
        if (selectionId == null) {
            Hint("Choose an APK first.")
        } else if (families.isEmpty()) {
            Hint("No multi-density raster families were found.")
        } else {
            KeyValueRow("Families found", families.size.toString())
            ConveyField(value = query, onValueChange = { query = it }, label = "Find a density family")
            matches.forEach { family ->
                TextButton(onClick = { onChoose(family.paths) }) {
                    Text(family.label + " · " + family.paths.joinToString { it.substringAfter("res/").substringBefore('/') }, style = RiflingType.Caption)
                }
            }
            if (matches.isEmpty()) Hint("No density families match that search.")
            if (families.size > matches.size) Hint("Showing up to 20 families. Narrow the search to find a specific resource.")
        }
    }
}

@Composable
private fun ResourceValueQuickEditorCard(
    selectionId: String?, candidates: List<ResourceValueUi>,
    onGenerate: (ResourceValueCandidate, String) -> Unit,
) {
    var query by remember(selectionId) { mutableStateOf("") }
    var selectedKey by remember(selectionId) { mutableStateOf("") }
    val matches = candidates.filter { it.key.contains(query, ignoreCase = true) }.take(30)
    val selected = candidates.firstOrNull { it.key == selectedKey } ?: matches.firstOrNull() ?: candidates.firstOrNull()
    var replacement by remember(selectionId, selected?.key) { mutableStateOf(selected?.value.orEmpty()) }
    RiflingCard {
        SectionHeader("Compiled strings and colors")
        Hint("Edit a plain string or literal ARGB8 color in resources.arsc. The selected configuration keeps its resource ID and qualifiers; styled strings, references and other color encodings are excluded.")
        if (selectionId == null) {
            Hint("Choose an APK first.")
        } else if (candidates.isEmpty()) {
            Hint("No editable literal string or color resource values were found.")
        } else {
            KeyValueRow("Discovered values", candidates.size.toString())
            ConveyField(value = query, onValueChange = { query = it }, label = "Find a string or color resource")
            matches.forEach { candidate ->
                TextButton(onClick = { selectedKey = candidate.key }) {
                    Text(
                        (if (selected?.key == candidate.key) "● " else "") + candidate.key + " · " + candidate.value.take(64),
                        style = RiflingType.Caption,
                    )
                }
            }
            if (matches.isEmpty()) Hint("No resource values match that search.")
            selected?.let { candidate ->
                KeyValueRow("Selected", candidate.key)
                ConveyField(value = replacement, onValueChange = { replacement = it }, label = if (candidate.type == "color") "New color (#RGB / #ARGB / #RRGGBB / #AARRGGBB)" else "New string value")
                RiflingOffer(
                    purpose = "Generate compiled resource-table edit",
                    labels = OfferLabels("Prepare ${candidate.type} edit"),
                    onInvoke = { onGenerate(ResourceValueCandidate(candidate.packageName, candidate.type, candidate.name, candidate.qualifiers, candidate.value), replacement) },
                    blocked = replacement.isBlank() || replacement == candidate.value || matches.isEmpty(),
                    fullWidth = true,
                )
            }
            if (candidates.size > matches.size) Hint("Showing up to 30 matching values. Narrow the search to find a specific resource.")
        }
    }
}

@Composable
private fun ResourceQuickEditorCard(apkName: String?, candidates: List<String>, onChooseImage: (String) -> Unit) {
    var selected by remember(apkName, candidates) { mutableStateOf(candidates.firstOrNull().orEmpty()) }
    var query by remember(apkName) { mutableStateOf("") }
    var expanded by remember(apkName) { mutableStateOf(false) }
    val matches = candidates.filter { it.contains(query, ignoreCase = true) }.take(100)
    RiflingCard {
        SectionHeader("Icon and image resources")
        Hint("Replace an existing PNG or WebP drawable/mipmap entry. The replacement must match the original format and pixel dimensions. Adaptive-icon layer selection and compiled string/color edits have separate native editors below.")
        if (apkName == null) {
            Hint("Choose an APK first.")
        } else if (candidates.isEmpty()) {
            Hint("No unambiguous PNG/WebP drawable or mipmap resources were found in this APK.")
        } else {
            KeyValueRow("Eligible resources", candidates.size.toString())
            ConveyField(value = query, onValueChange = { query = it }, label = "Filter resource paths")
            TextButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selected.ifBlank { "Select an image resource" }, style = RiflingType.Body)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                matches.forEach { path ->
                    DropdownMenuItem(
                        text = { Text(path, style = RiflingType.Body) },
                        onClick = { selected = path; expanded = false },
                    )
                }
            }
            if (matches.isEmpty()) Hint("No resource paths match that filter.")
            RiflingOffer(
                purpose = "Choose a replacement image",
                labels = OfferLabels("Choose replacement image"),
                onInvoke = { onChooseImage(selected) },
                blocked = selected !in candidates,
                fullWidth = true,
            )
        }
    }
}

@Composable
private fun PatchCatalogCard() {
    var query by remember { mutableStateOf("") }
    val entries = PatchCatalog.search(query)
    RiflingCard {
        SectionHeader("Patch catalog")
        ConveyField(value = query, onValueChange = { query = it }, label = "Search patch capabilities")
        entries.groupBy { it.category }.forEach { (category, capabilities) ->
            SectionHeader(category.label)
            capabilities.forEach { capability ->
                val availability = when (capability.availability) {
                    PatchAvailability.NATIVE_EDITOR -> "Native editor"
                    PatchAvailability.PATCH_SET_ONLY -> "Patch-set only"
                    PatchAvailability.PLANNED -> "Planned"
                    PatchAvailability.RESTRICTED -> "Not supported"
                }
                KeyValueRow(capability.title, availability)
                Hint(capability.summary)
            }
        }
        if (entries.isEmpty()) Hint("No matching patch capabilities.")
    }
}

/** Save, resume or delete a named project (P3.4-P3.6): the patch-set text persists across sessions; the APK itself does not. */
@Composable
private fun DeveloperProjectsSection(state: PatchUiState, actions: PatchActions) {
    var name by remember { mutableStateOf("") }
    SectionHeader("Developer projects")
    if (state.openProjectId != null) {
        Hint("This patch set is from a saved project. Saving again updates it; a different name saves a new one.")
    }
    ConveyField(
        value = name, onValueChange = { name = it.take(100) }, label = "Project name", modifier = Modifier.fillMaxWidth(),
    )
    RiflingOffer(
        "Save this patch set as a named project, to resume later",
        OfferLabels("Save as project"),
        { if (name.isNotBlank()) { actions.onSaveAsProject(name); name = "" } },
    )
    if (state.projects.isNotEmpty()) {
        Hint("${state.projects.size} saved. Opening one restores its patch-set text; choose the same APK again before building.")
        state.projects.forEach { entry ->
            KeyValueRow(entry.name, entry.originalArtifactName)
            RiflingOffer(
                "Open \"${entry.name}\" and restore its patch-set text",
                OfferLabels(if (state.openProjectId == entry.id) "Open (current)" else "Open"),
                { actions.onOpenProject(entry.id) },
            )
            HoldAction(label = "Hold to delete", confirmLabel = "Delete this project", onConfirm = { actions.onDeleteProject(entry.id) })
        }
    }
}


@Composable
private fun StepCard(number: Int, title: String, status: String, content: @Composable () -> Unit) {
    RiflingCard {
        SectionHeader("$number  $title")
        TitleText(status)
        content()
    }
}

@Composable
private fun ResultCard(result: PatchResultUi, canSave: Boolean, saving: PatchTaskUi?, actions: PatchActions) {
    RiflingCard {
        SectionHeader("Result")
        TitleText(if (result.signed) "Built and signed" else "Built, unsigned", style = RiflingType.Title)
        KeyValueRow("Changes", result.changes.toString())
        result.verification?.let { KeyValueRow("Signature", it) }
        KeyValueRow("Size", "${result.outputBytes} bytes", mono = true)
        Hint("SHA-256 of the output")
        MonoText(result.outputSha256)
        if (result.comparison.isNotEmpty()) {
            Hint("Compared with the input")
            result.comparison.forEach { Text(it, style = RiflingType.Body) }
        }
        if (canSave) {
            RiflingOffer(
                "Save the patched APK", OfferLabels("Save patched APK", progress = saving.words("Saving")), actions.onSaveApk,
                weight = ConveyWeight.Primary, fullWidth = true, phase = saving.phase(), progress = saving?.fraction,
            )
            RiflingOffer("Save the provenance record", OfferLabels("Save provenance", progress = "Saving"), actions.onSaveProvenance, phase = saving.phase())
            Hint("The provenance records the input and output hashes, every change and the signer. The patched APK exists only until you leave or discard.")
        }
    }
}

@Composable
private fun DiscardCard(unsavedResult: Boolean, onDiscard: () -> Unit) {
    RiflingCard {
        SectionHeader("Workspace")
        if (unsavedResult) {
            Hint("The built APK has not been saved. Discarding deletes it and the working copies.")
            HoldAction(label = "Hold to discard", confirmLabel = "Discard the workspace", onConfirm = onDiscard)
        } else {
            Hint("Deletes the working copies of the files you chose.")
            RiflingOffer("Discard the workspace", OfferLabels("Discard workspace"), onDiscard)
        }
    }
}

/**
 * The operator's own Frida hook script for call capture. Nothing is compiled on the phone: the capture bundle exposes `rifling`
 * (Java bridge, emit, clip, show, warn, config) and this text runs after it as plain JavaScript inside the recorded app.
 */
@Composable
private fun FridaScriptCard(script: com.azzahid.jezail.ui.model.FridaScriptUi, actions: PatchActions) {
    var edited by remember(script.text) { mutableStateOf(script.text) }
    RiflingCard {
        SectionHeader("Frida script")
        Hint("Your own hooks for call capture. They run after Rifling's capture script, inside the recorded app, when Record has call capture on. Events they emit with k \"java\" appear in the call timeline.")
        com.azzahid.jezail.ui.components.SwitchRow(
            title = "Add this script to call capture",
            hint = if (script.enabled) "On: appended at the next recording." else "Off: call capture runs without it.",
            checked = script.enabled,
            onCheckedChange = actions.onFridaEnabled,
        )
        com.azzahid.jezail.ui.components.RiflingTextArea(edited, { edited = it }, label = "Hook script (JavaScript)", minHeight = 200.dp, maxLength = com.azzahid.jezail.core.data.models.FridaExtension.MAX_CHARS)
        script.error?.let { Text(it, style = RiflingType.Body, color = RiflingPalette.Danger) }
        RiflingOffer("Insert the example", OfferLabels("Insert example"), { edited = com.azzahid.jezail.core.data.models.FridaExtension.EXAMPLE })
        if (edited != script.text) RiflingOffer("Save the script", OfferLabels("Save script"), { actions.onFridaSave(edited) })
        RiflingOffer("Save the assembled script to a file", OfferLabels("Save assembled"), actions.onFridaExport, blocked = script.text.isBlank())
        Hint("A mistake in the script shows up as a warning in the recording's call notes, not as a build error here.")
    }
}

/**
 * Draft patches from a capture: choose an exported recording, find where its discovered values sit verbatim in the chosen APK, and
 * review the result before loading it as the patch set. Nothing here writes to the APK; it only locates and verifies bytes already
 * in it, defaulting every replacement to the bytes found, so loading it unedited and building changes nothing.
 */
@Composable
private fun SuggestionsCard(state: PatchUiState, actions: PatchActions) {
    RiflingCard {
        SectionHeader("Suggestions from a capture")
        Hint("Finds where a value your Frida capture discovered (a host, address, URL or argument) sits verbatim in the chosen APK, as a draft patch set to review and edit, not a ready-made patch.")
        val task = state.task.of(PatchTaskKind.Suggest)
        RiflingOffer(
            "Choose an exported recording", OfferLabels("Choose recording", progress = task.words("Scanning")), actions.onChooseRecording,
            phase = task.phase(), progress = task?.fraction, blocked = state.apk == null,
        )
        if (state.apk == null) Hint("Choose the APK first (step 1).")
        state.suggestedPatchSetText?.let { draft ->
            Hint("${state.suggestionCount} location${if (state.suggestionCount == 1) "" else "s"} found. Each replacement defaults to the bytes found; edit one to the same length to change it.")
            MonoText(draft.take(4000), style = RiflingType.Caption)
            RiflingOffer("Use as the patch set", OfferLabels("Use suggestions"), actions.onUseSuggestedPatchSet)
        }
    }
}
