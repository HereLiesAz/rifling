package com.azzahid.jezail.ui.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.model.UiMessage
import com.azzahid.jezail.ui.screens.patch.PatchActions
import com.azzahid.jezail.core.data.models.ManifestPatchDraft
import com.azzahid.jezail.core.data.models.ManifestComponentEnabledDraft
import com.azzahid.jezail.core.data.models.ResourceValueCandidate
import com.azzahid.jezail.core.data.models.ManifestIntentFilterDraft
import com.azzahid.jezail.core.data.models.ManifestActivityAliasDraft
import com.azzahid.jezail.ui.model.AdaptiveIconLayerUi
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.azzahid.jezail.ui.screens.patch.PatchScreen
import com.azzahid.jezail.ui.viewmodels.PatchWorkspaceViewModel
import com.azzahid.jezail.core.data.models.PatchCatalog

private val ApkTypes = arrayOf("application/vnd.android.package-archive", "application/octet-stream", "application/zip", "application/x-zip-compressed")
private val AnyType = arrayOf("*/*")

/**
 * The Patch destination: the workspace view model behind the stateless [PatchScreen].
 *
 * Every step that fails, and every step that finishes, is reported through [onMessage] as well as on the screen, so nothing happens
 * silently. The keystore passphrase and alias arrive only inside the Build action; they are handed to the view model as a char array,
 * which clears it, and are never kept here.
 */
@Composable
fun PatchRoute(
    onMessage: (UiMessage?) -> Unit,
    initialPackageName: String? = null,
    requestedCapabilityId: String? = null,
    onAgentRequestConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val model: PatchWorkspaceViewModel = viewModel()
    val state by model.state.collectAsState()
    val report by rememberUpdatedState(onMessage)
    val fridaVm: com.azzahid.jezail.ui.viewmodels.FridaScriptViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val fridaScript by fridaVm.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    var pendingResourcePaths by remember { mutableStateOf<List<String>?>(null) }
    var pendingAdaptiveIcon by remember { mutableStateOf<AdaptiveIconLayerUi?>(null) }
    val assembledSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/javascript")) { uri ->
        if (uri != null) {
            val saved = runCatching {
                val bundle = context.assets.open("frida/trace.js").bufferedReader().use { it.readText() }
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(fridaVm.assembled(bundle).toByteArray(Charsets.UTF_8)) }
            }.isSuccess
            report(UiMessage(if (saved) UiMessage.Kind.Done else UiMessage.Kind.Problem, if (saved) "Saved the assembled Frida script." else "Could not save the assembled script."))
        }
    }

    // A step is refused while another runs; say so instead of ignoring the tap.
    fun started(accepted: Boolean) {
        if (!accepted) report(UiMessage(UiMessage.Kind.Attention, PatchMessages.BUSY))
    }

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) started(model.chooseApks(uris)) }
    val bundlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) started(model.chooseBundle(uri)) }
    val recordingPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) started(model.generateSuggestions(uri)) }
    val keystorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) started(model.chooseKeystore(uri)) }
    val resourceImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val adaptiveLayer = pendingAdaptiveIcon
        pendingAdaptiveIcon = null
        val paths = pendingResourcePaths
        pendingResourcePaths = null
        if (uri != null && adaptiveLayer?.isVector == true) {
            started(model.generateAdaptiveIconLayerReplacement(adaptiveLayer, uri))
        } else if (uri != null && paths != null) {
            if (paths.size == 1) started(model.generateResourceReplacement(paths.single(), uri))
            else started(model.generateResourceFamilyReplacement(paths, uri))
        }
    }
    val apkSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        if (uri != null) started(model.saveApk(uri))
    }
    val provenanceSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) started(model.saveProvenance(uri))
    }

    // The view model keeps a message until it has been shown, so one raised while this screen was away appears when it returns.
    LaunchedEffect(Unit) { model.refreshInstalledApps() }

    LaunchedEffect(initialPackageName, requestedCapabilityId) {
        val packageName = initialPackageName
        val capabilityId = requestedCapabilityId
        if (packageName != null && capabilityId != null) {
            val title = PatchCatalog.capabilities.singleOrNull { it.id == capabilityId }?.title ?: capabilityId
            val accepted = model.chooseInstalledApp(packageName, requireDebuggable = true)
            report(UiMessage(
                UiMessage.Kind.Attention,
                if (accepted) "Preparing the Patch workspace for $packageName. Requested editor: $title. Select and configure that editor, then review the changes before building."
                else "The Patch workspace is busy; the approved request for $packageName was not started."
            ))
            onAgentRequestConsumed()
        }
    }

    LaunchedEffect(state.notice) {
        state.notice?.let { notice ->
            report(UiMessage(notice.kind, notice.text))
            model.noticeShown(notice.seq)
        }
    }

    val ui = remember(state, fridaScript) { PatchUiMapper.map(state).copy(fridaScript = fridaScript) }
    PatchScreen(
        state = ui,
        actions = PatchActions(
            onChooseApk = { apkPicker.launch(ApkTypes) },
            onRefreshInstalledApps = model::refreshInstalledApps,
            onChooseInstalledApp = { packageName -> started(model.chooseInstalledApp(packageName)) },
            onChoosePatchSet = { bundlePicker.launch(AnyType) },
            onChooseKeystore = { keystorePicker.launch(AnyType) },
            onApplyPatchSet = { text -> started(model.applyPatchSetText(text)) },
            onSaveAsProject = { name -> started(model.saveAsProject(name)) },
            onOpenProject = model::openProject,
            onDeleteProject = model::deleteProject,
            onChooseRecording = { recordingPicker.launch(AnyType) },
            onUseSuggestedPatchSet = { model.useSuggestedPatchSet() },
            onGenerateManifestPatch = { draft -> started(model.generateManifestPatchSet(draft)) },
            onGenerateComponentPatch = { changes -> started(model.generateManifestComponentPatchSet(changes)) },
            onGenerateResourceValue = { candidate, replacement -> started(model.generateResourceValuePatchSet(candidate, replacement)) },
            onGenerateIntentFilter = { draft -> started(model.generateManifestIntentFilterPatchSet(draft)) },
            onGenerateActivityAlias = { draft -> started(model.generateManifestActivityAliasPatchSet(draft)) },
            onChooseResourceImage = { path ->
                pendingResourcePaths = listOf(path)
                resourceImagePicker.launch(arrayOf("image/png", "image/webp"))
            },
            onChooseResourceFamily = { paths ->
                pendingResourcePaths = paths
                resourceImagePicker.launch(arrayOf("image/png", "image/webp"))
            },
            onChooseAdaptiveIconLayer = { layer ->
                pendingAdaptiveIcon = layer.takeIf { it.isVector }
                pendingResourcePaths = layer.paths.takeIf { !layer.isVector }
                resourceImagePicker.launch(arrayOf("image/png", "image/webp"))
            },
            onBuild = { secrets, appClass, abis, hooks, settings ->
                model.build(secrets.keystorePassphrase.toCharArray(), secrets.alias, appClass, abis, hooks, settings)
            },
            onSaveApk = { apkSaver.launch("patched.apk") },
            onSaveProvenance = { provenanceSaver.launch("patched.apk.provenance.json") },
            onDiscard = { if (!model.clear()) report(UiMessage(UiMessage.Kind.Attention, PatchMessages.DISCARD_BUSY)) },
            onFridaEnabled = fridaVm::setEnabled,
            onFridaSave = { text -> if (fridaVm.save(text)) report(UiMessage(UiMessage.Kind.Done, "Saved the Frida script.")) },
            onFridaExport = { assembledSaver.launch("rifling-trace.js") },
        ),
        modifier = modifier,
    )
}
