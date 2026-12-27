package com.azzahid.jezail.ui.screens.patch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.features.managers.FridaLifecycleHook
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
    val onBuild: (SigningSecrets, String?, Set<String>, Set<FridaLifecycleHook>) -> Unit,
    val onSaveApk: () -> Unit,
    val onSaveProvenance: () -> Unit,
    val onDiscard: () -> Unit,
    val onFridaEnabled: (Boolean) -> Unit = {},
    val onFridaSave: (String) -> Unit = {},
    val onFridaExport: () -> Unit = {},
    val onApplyPatchSet: (String) -> Unit = {},
    val onChooseRecording: () -> Unit = {},
    val onUseSuggestedPatchSet: () -> Unit = {},
)

/**
 * Patch: build a modified, re-signed copy of an APK you own. Four steps, each with its own status; Build is the single Heroic action and
 * is blocked, with the reason printed, until the APK and a valid patch set are chosen. Nothing is installed and the input is never
 * modified.
 */
@Composable
fun PatchScreen(state: PatchUiState, actions: PatchActions, modifier: Modifier = Modifier) {
    var typed by remember { mutableStateOf("") }
    // The passphrase is cleared only once a build has actually started; a refused tap keeps what was typed.
    LaunchedEffect(state.working) { if (state.working) typed = "" }
    var alias by remember { mutableStateOf("") }
    var gadgetEnabled by remember { mutableStateOf(false) }
    var gadgetApplication by remember { mutableStateOf("") }
    var gadgetHookKinds by remember { mutableStateOf(setOf(FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT)) }
    var gadgetActivityClass by remember { mutableStateOf("") }
    var gadgetProviderClass by remember { mutableStateOf("") }
    var gadgetAbis by remember { mutableStateOf(emptySet<String>()) }
    val needsActivity = gadgetHookKinds.any { it == FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE || it == FridaLifecycleHook.Kind.ACTIVITY_ON_START || it == FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME }
    val needsProvider = FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE in gadgetHookKinds
    val gadgetReady = !gadgetEnabled || (gadgetApplication.isNotBlank() && gadgetHookKinds.isNotEmpty() &&
        (!needsActivity || gadgetActivityClass.isNotBlank()) && (!needsProvider || gadgetProviderClass.isNotBlank()) && gadgetAbis.isNotEmpty())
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
            }
        }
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
                    ConveyField(
                        value = gadgetApplication,
                        onValueChange = { gadgetApplication = it },
                        label = "Manifest Application class (fully qualified)",
                    )
                    Hint("Must exactly match the manifest's custom Application class. Indirect custom Application base classes are supported when their complete hierarchy is present in the APK.")
                    FridaLifecycleHook.Kind.values().forEach { kind ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(checked = kind in gadgetHookKinds, onCheckedChange = { checked ->
                                gadgetHookKinds = if (checked) gadgetHookKinds + kind else gadgetHookKinds - kind
                            })
                            Text(when (kind) {
                                FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT -> "Application.attachBaseContext(Context)"
                                FridaLifecycleHook.Kind.APPLICATION_ON_CREATE -> "Application.onCreate()"
                                FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE -> "Activity.onCreate(Bundle)"
                                FridaLifecycleHook.Kind.ACTIVITY_ON_START -> "Activity.onStart()"
                                FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME -> "Activity.onResume()"
                                FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE -> "ContentProvider.onCreate()"
                            }, style = RiflingType.Body)
                        }
                    }
                    if (needsActivity) {
                        ConveyField(value = gadgetActivityClass, onValueChange = { gadgetActivityClass = it }, label = "Activity class (fully qualified)")
                        Hint("Enter an Activity class declared in the manifest. The same class is used for the selected Activity hooks.")
                    }
                    if (needsProvider) {
                        ConveyField(value = gadgetProviderClass, onValueChange = { gadgetProviderClass = it }, label = "ContentProvider class (fully qualified)")
                        Hint("Enter a ContentProvider class declared in the manifest.")
                    }
                    Hint("Every selected class and its full superclass chain are validated across all DEX files. Gadget loads from each selected lifecycle method; select only hooks you need.")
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
                    Hint("Gadget uses its documented listen mode on 127.0.0.1:27042 and waits for a controller by default.")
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
                        gadgetApplication.takeIf { gadgetEnabled },
                        if (gadgetEnabled) gadgetAbis else emptySet(),
                        if (gadgetEnabled) buildSet {
                            gadgetHookKinds.forEach { kind ->
                                val target = when (kind) {
                                    FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT,
                                    FridaLifecycleHook.Kind.APPLICATION_ON_CREATE -> gadgetApplication
                                    FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE,
                                    FridaLifecycleHook.Kind.ACTIVITY_ON_START,
                                    FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME -> gadgetActivityClass
                                    FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE -> gadgetProviderClass
                                }
                                val descriptor = "L" + target.trim().removePrefix("L").removeSuffix(";").replace('.', '/') + ";"
                                add(FridaLifecycleHook(kind, descriptor))
                            }
                        } else emptySet(),
                    ) },
                    weight = ConveyWeight.Heroic,
                    phase = if (state.working) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                    progress = state.task.of(PatchTaskKind.Build)?.fraction,
                    blocked = !ready,
                    fullWidth = true,
                )
                if (!ready) Hint(if (gadgetEnabled && !gadgetReady) "Enter the Application class, select lifecycle hooks, provide Activity/ContentProvider classes when required, and select at least one ABI, or turn Gadget off." else "Choose an APK and a valid patch set first.")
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

/** The running step if it is [kind], else null: only the control that started a step shows it. */
private fun PatchTaskUi?.of(kind: PatchTaskKind): PatchTaskUi? = this?.takeIf { it.kind == kind }

private fun PatchTaskUi?.phase(): ConveyOfferPhase = if (this != null) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite

private fun PatchTaskUi?.words(fallback: String = "Working"): String = if (this == null) fallback else percentLabel(label, fraction)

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
