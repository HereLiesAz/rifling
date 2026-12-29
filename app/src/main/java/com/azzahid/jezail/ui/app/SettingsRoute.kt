package com.azzahid.jezail.ui.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.model.ServerPhase
import com.azzahid.jezail.ui.model.UiMessage
import com.azzahid.jezail.ui.screens.settings.SettingsActions
import com.azzahid.jezail.ui.screens.settings.SettingsScreen
import com.azzahid.jezail.ui.viewmodels.BridgeViewModel
import com.azzahid.jezail.ui.viewmodels.SettingsViewModel
import com.azzahid.jezail.ui.viewmodels.UpdateViewModel
import com.azzahid.jezail.ui.model.UpdateSettingsUi

/**
 * Settings, wired to the device: permissions (runtime ones exist only on Android 13 and later), the archive retention limits, the
 * bridge's addresses and the app version. A permission is requested with Android's own dialog; once a refusal leaves Android no longer
 * willing to ask, the row sends the user to the app's settings instead. Messages go to the shell's notice slot through [onMessage].
 */
@Composable
fun SettingsRoute(onMessage: (UiMessage?) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vm: SettingsViewModel = viewModel()
    val bridge: BridgeViewModel = viewModel()
    val updates: UpdateViewModel = viewModel()
    val updatesEnabled by updates.enabled.collectAsState()
    val updatesChecking by updates.checking.collectAsState()
    val settings by vm.state.collectAsState()
    val bridgeModel by bridge.model.collectAsState()
    val notice = rememberTransientNotice()

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val id = vm.requestingPermission
        val activity = context.findActivity()
        val canAskAgain = id != null && activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, id)
        vm.onPermissionResult(granted, canAskAgain)
    }
    val request: (String) -> Unit = { id ->
        vm.onPermissionRequested(id)
        launcher.launch(id)
    }
    val openAppSettings: () -> Unit = {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { context.startActivity(intent) }.isSuccess
        if (!opened) notice.problem("Could not open the app's settings. Open Android Settings, then Apps, then this app.")
    }

    val state = settings.copy(
        bridgeAddress = bridgeModel.address.takeIf { bridgeModel.server == ServerPhase.Running },
        updates = UpdateSettingsUi(updatesEnabled, updatesChecking),
    )
    val actions = SettingsActions(
        onRequestPermission = request,
        onOpenAppSettings = openAppSettings,
        onRefreshPermissions = vm::refreshPermissions,
        onSaveKeepCount = { count ->
            if (vm.saveKeepCount(count)) notice.done(RetentionText.keepSaved(count)) else notice.problem(RetentionText.keepRefused)
        },
        onSaveMaxAgeDays = { days ->
            if (vm.saveMaxAgeDays(days)) notice.done(RetentionText.daysSaved(days)) else notice.problem(RetentionText.daysRefused)
        },
        onSaveArchiveMaxTotalMiB = { mib ->
            if (vm.saveArchiveMaxTotalMiB(mib)) notice.done(RetentionText.totalMiBSaved(mib))
            else notice.problem(RetentionText.totalMiBRefused)
        },
        onSaveComparisonTolerance = { percent ->
            if (vm.saveComparisonTolerance(percent)) notice.done(RetentionText.toleranceSaved(percent)) else notice.problem(RetentionText.toleranceRefused)
        },
        onCopy = { label, text -> copyAndNotify(context, notice, label, text) },
        onToggleUpdateChecks = updates::setEnabled,
        onCheckUpdates = { updates.checkNow { problem, text -> if (problem) notice.problem(text) else notice.done(text) } },
        onRefreshAudit = vm::refreshAudit,
        onExportAudit = {
            val export = vm.exportAudit()
            if (export.isBlank()) notice.done("The audit log is empty.")
            else copyAndNotify(context, notice, "Redacted audit log", export)
        },
        onSaveAuditRetention = { count ->
            if (vm.saveAuditRetention(count)) notice.done("Saved. The newest $count audit events will be kept.")
            else notice.problem("Enter a whole number from 100 to 10000.")
        },
        onSaveRedactionPatterns = { patterns ->
            if (vm.saveRedactionPatterns(patterns)) notice.done("Saved. Custom redaction applies to future checkpoints and exports.")
            else notice.problem("Patterns must be valid Java regular expressions within the documented limits.")
        },
        onToggleTraceSymbolRedaction = vm::setRedactTraceSymbols,
        onToggleStaticMappingRedaction = vm::setRedactStaticMappingSymbols,
    )

    PublishMessage(
        settingsMessage(state.permissions, state.runtimePermissions, SettingsMessageActions(request, openAppSettings), notice.message),
        onMessage,
    )
    SettingsScreen(state, actions, modifier)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
