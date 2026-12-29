package com.azzahid.jezail.ui.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.app.record.ExportPlan
import com.azzahid.jezail.ui.app.record.ImportPlan
import com.azzahid.jezail.ui.app.record.NoticeAction
import com.azzahid.jezail.ui.app.record.RecordImports
import com.azzahid.jezail.ui.app.record.RecordNotice
import com.azzahid.jezail.ui.model.UiMessage
import com.azzahid.jezail.ui.screens.record.RecordActions
import com.azzahid.jezail.ui.screens.record.RecordScreen
import com.azzahid.jezail.ui.viewmodels.DiagnosticSessionViewModel

/**
 * The Android side of the Record screen: it collects the recorder's state, draws [RecordScreen] from the pure mapping of it, carries out
 * every action the screen asks for (document pickers, the system settings pages) and reports refusals and failures through
 * [onMessage], which belongs in the shell's notice slot. The message is cleared when the screen leaves composition.
 *
 * What the user chose (the app, logcat, UI events) lives in the view model and the saved state, so it survives rotation and a
 * restarted process; choosing an app does not reset the options.
 */
@Composable
fun RecordRoute(onMessage: (UiMessage?) -> Unit, modifier: Modifier = Modifier) {
    val model: DiagnosticSessionViewModel = viewModel()
    val state by model.uiState.collectAsState()
    val notice by model.notice.collectAsState()
    val context = LocalContext.current
    val currentOnMessage by rememberUpdatedState(onMessage)

    // The import that is waiting for the picker, by kind name. Saved, so a process restart while the picker is open still lands.
    var pendingImport by rememberSaveable { mutableStateOf<String?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val kind = pendingImport?.let { RecordImports.kindOf(it) }
        pendingImport = null
        if (uri != null && kind != null) model.importDocument(kind, uri)
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) model.export(uri, displayName(context, uri))
    }

    LaunchedEffect(Unit) { model.ensureApps() }

    LaunchedEffect(notice, context) {
        currentOnMessage(notice?.let { n -> n.toMessage { runNoticeAction(n.action, context, model) { name -> exporter.launch(name) } } })
    }
    DisposableEffect(Unit) { onDispose { currentOnMessage(null) } }

    val actions = RecordActions(
        onRefreshApps = model::refresh,
        onSelectApp = model::select,
        onToggleLogcat = model::setLogcat,
        onToggleUiEvents = model::setUiEvents,
        onToggleCalls = model::setCalls,
        onToggleSimpleperf = model::setSimpleperf,
        onSetCallTargets = model::setCallTargets,
        onToggleCallNetwork = model::setCallNetwork,
        onInstallInjector = model::installInjector,
        onOpenAccessibilitySettings = { openAccessibilitySettings(context, model) },
        onRecord = model::record,
        onStop = model::stop,
        onRunLaunchSmokeScenario = model::runLaunchSmokeScenario,
        onRunLiveScenario = model::runLiveScenario,
        onAddBookmark = model::addBookmark,
        onImport = { id ->
            RecordImports.kindOf(id)?.let { kind ->
                when (val plan = model.planImport(kind)) {
                    is ImportPlan.Pick -> {
                        pendingImport = kind.name
                        importer.launch(plan.mimeTypes.toTypedArray())
                    }
                    is ImportPlan.Read -> model.importInstalledApkSet()
                    is ImportPlan.Refuse -> Unit
                }
            }
        },
        onExport = {
            when (val plan = model.planExport()) {
                is ExportPlan.Pick -> exporter.launch(plan.fileName)
                is ExportPlan.Refuse -> Unit
            }
        },
        onDiscard = model::discard,
        onRetryRestore = model::restoreCheckpoint,
        onDeleteArchived = model::deleteArchived,
        onOpenArchived = model::openArchived,
        onSetComparisonBaseline = model::setComparisonBaseline,
        onClaimProfileBuild = model::claimBuild,
        onClearComparison = model::clearComparisonChecked,
    )
    RecordScreen(state = state, actions = actions, modifier = modifier)
}

/** The shell's message for [this]: the same text and severity, with its action bound to [run] when it has one. */
private fun RecordNotice.toMessage(run: () -> Unit): UiMessage =
    UiMessage(kind, text, action?.let { UiMessage.Action(it.label, run) })

/** Carry out what a notice's button promises. A failure to open a settings page becomes a notice of its own. */
private fun runNoticeAction(
    action: NoticeAction?,
    context: Context,
    model: DiagnosticSessionViewModel,
    launchExport: (String) -> Unit,
) {
    when (action) {
        null -> Unit
        NoticeAction.OpenNotificationSettings -> openSettings(context, model, notificationSettings(context), "notification")
        NoticeAction.OpenAccessibilitySettings -> openAccessibilitySettings(context, model)
        NoticeAction.RefreshApps -> model.refresh()
        NoticeAction.RetryCheckpoint -> model.retryCheckpoint()
        NoticeAction.ExportAgain -> (model.planExport() as? ExportPlan.Pick)?.let { launchExport(it.fileName) }
    }
}

private fun openAccessibilitySettings(context: Context, model: DiagnosticSessionViewModel) =
    openSettings(context, model, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), "accessibility")

/** Open a system settings page. The recorder's message is cleared once the user is on their way; a page that cannot open is reported. */
private fun openSettings(context: Context, model: DiagnosticSessionViewModel, intent: Intent, name: String) {
    try {
        context.startActivity(intent)
        model.dismissMessage()
    } catch (_: Exception) {
        model.show(RecordNotice(UiMessage.Kind.Problem, "This device could not open its $name settings. Open them from the system Settings app."))
    }
}

/** The page where this app's notifications are switched on. Before Android 8 only the app's details page exists. */
private fun notificationSettings(context: Context): Intent =
    if (Build.VERSION.SDK_INT >= 26) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }

/** The file name the user typed in the "save as" picker, or null when the provider does not say. */
private fun displayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()
