package com.azzahid.jezail.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingTextArea
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.components.SwitchRow
import com.azzahid.jezail.ui.components.TitleText
import com.azzahid.jezail.ui.model.PermissionGrant
import com.azzahid.jezail.ui.model.PermissionUi
import com.azzahid.jezail.ui.model.RetentionUi
import com.azzahid.jezail.ui.model.SettingsUiState
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyOfferPhase

data class SettingsActions(
    val onRequestPermission: (id: String) -> Unit,
    val onOpenAppSettings: () -> Unit,
    val onRefreshPermissions: () -> Unit,
    val onSaveKeepCount: (Int) -> Unit,
    val onSaveMaxAgeDays: (Int) -> Unit,
    val onSaveArchiveMaxTotalMiB: (Int) -> Unit = {},
    val onSaveComparisonTolerance: (Int) -> Unit = {},
    val onCopy: (label: String, text: String) -> Unit,
    val onToggleUpdateChecks: (Boolean) -> Unit = {},
    val onCheckUpdates: () -> Unit = {},
    val onRefreshAudit: () -> Unit = {},
    val onExportAudit: () -> Unit = {},
    val onSaveAuditRetention: (Int) -> Unit = {},
    val onSaveRedactionPatterns: (String) -> Unit = {},
    val onToggleTraceSymbolRedaction: (Boolean) -> Unit = {},
    val onToggleStaticMappingRedaction: (Boolean) -> Unit = {},
)

/** Settings: what the app needs, how long it keeps recordings, where its endpoints are, and what it is. No Heroic action here. */
@Composable
fun SettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item { PermissionsSection(state, actions) }
        item { RetentionSection(state.retention, actions) }
        item { ComparisonToleranceSection(state.comparisonTolerance, actions) }
        item { AuditSection(state.auditEntries, state.auditRetentionCount, actions) }
        item { RedactionSection(state, actions) }
        item { EndpointsSection(state, actions) }
        item { UpdatesSection(state, actions) }
        item { AboutSection(state) }
    }
}

@Composable
private fun PermissionsSection(state: SettingsUiState, actions: SettingsActions) {
    RiflingCard {
        SectionHeader("Permissions")
        if (!state.runtimePermissions) {
            Hint("This version of Android grants everything this app needs at install time. Nothing to allow here.")
        } else {
            state.permissions.forEach { PermissionRow(it, actions) }
            RiflingOffer("Check the permissions again", OfferLabels("Check again"), actions.onRefreshPermissions)
        }
    }
}

@Composable
private fun PermissionRow(permission: PermissionUi, actions: SettingsActions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TitleText(permission.name)
        Hint(permission.why)
        when (permission.grant) {
            PermissionGrant.Granted -> Hint("Allowed")
            PermissionGrant.Requested -> Hint("Waiting for Android")
            PermissionGrant.NotGranted ->
                RiflingOffer("Allow ${permission.name}", OfferLabels("Allow"), { actions.onRequestPermission(permission.id) })
            PermissionGrant.PermanentlyDenied -> {
                Hint("Android will not ask again. Allow it in the app's settings.")
                RiflingOffer("Open the app settings", OfferLabels("Open app settings"), actions.onOpenAppSettings)
            }
        }
    }
}

@Composable
private fun RetentionSection(retention: RetentionUi, actions: SettingsActions) {
    RiflingCard {
        SectionHeader("Saved recordings")
        Hint("${retention.archivedCount} kept. Older ones are deleted automatically past either limit.")
        LimitEditor("Recordings to keep", "0 to 200.", retention.keepCount, 0..200, actions.onSaveKeepCount)
        LimitEditor("Delete after (days)", "0 means never; up to 3650.", retention.maxAgeDays, 0..3650, actions.onSaveMaxAgeDays)
        LimitEditor("Total archive size (MiB)", "64 to 4096 MiB. Oldest sessions are removed first.", retention.maxTotalMiB,
            com.azzahid.jezail.core.data.ArchiveRetentionInput.MIN_TOTAL_MIB..com.azzahid.jezail.core.data.ArchiveRetentionInput.MAX_TOTAL_MIB,
            actions.onSaveArchiveMaxTotalMiB)
    }
}

@Composable
private fun ComparisonToleranceSection(tolerance: com.azzahid.jezail.ui.model.ComparisonToleranceUi, actions: SettingsActions) {
    RiflingCard {
        SectionHeader("Build comparison")
        Hint("How much a metric may differ from the previous recording of the same app before it is flagged as changed. Applies to future exports only.")
        LimitEditor("Tolerance (percent)", "0 to 100.", tolerance.percent, 0..100, actions.onSaveComparisonTolerance)
    }
}

/** A whole-number setting with its own Save, blocked with the reason printed until the value is valid and changed. */
@Composable
private fun LimitEditor(label: String, hint: String, current: Int, range: IntRange, onSave: (Int) -> Unit) {
    var draft by rememberSaveable(current) { mutableStateOf(current.toString()) }
    val parsed = draft.toIntOrNull()
    val valid = parsed != null && parsed in range
    ConveyField(
        value = draft,
        onValueChange = { draft = it.filter(Char::isDigit).take(5) },
        label = label,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    Hint(if (valid) hint else "Enter a whole number from ${range.first} to ${range.last}.")
    if (parsed != current) {
        RiflingOffer("Save: $label", OfferLabels("Save"), { parsed?.let(onSave) }, blocked = !valid)
    }
}

@Composable
private fun AuditSection(entries: List<String>, retentionCount: Int, actions: SettingsActions) {
    RiflingCard {
        SectionHeader("Audit log")
        Hint("Loaded ${entries.size} newest redacted events; the 20 newest are displayed. Export copies up to 500 JSONL entries. Prompts, report contents and credentials are not recorded.")
        LimitEditor("Audit events to keep", "100 to 10000 newest events.", retentionCount,
            100..10000, actions.onSaveAuditRetention)
        RiflingOffer("Refresh audit log", OfferLabels("Refresh"), actions.onRefreshAudit)
        RiflingOffer("Copy redacted audit log", OfferLabels("Copy"), actions.onExportAudit, blocked = entries.isEmpty())
        entries.asReversed().take(20).forEach { MonoText(it) }
    }
}

@Composable
private fun RedactionSection(state: SettingsUiState, actions: SettingsActions) {
    val patterns = state.redactionPatterns
    var draft by rememberSaveable(patterns) { mutableStateOf(patterns) }
    val count = draft.lineSequence().count { it.isNotBlank() }
    val valid = com.azzahid.jezail.core.data.RedactionPatternInput.parse(draft) != null
    RiflingCard {
        SectionHeader("Redaction")
        Hint("One Java regular expression per line. Up to 20 patterns, 200 characters each, 4000 characters total. Patterns run with a per-field time budget; timed-out fields are withheld. Changes apply to future checkpoints and exports, not existing archives.")
        RiflingTextArea(
            value = draft,
            onValueChange = { draft = it },
            label = "Custom redaction patterns",
            maxLength = com.azzahid.jezail.core.data.RedactionPatternInput.MAX_TOTAL_CHARS,
        )
        Hint(if (valid) "$count custom patterns ready." else "Invalid regular expression or pattern limit exceeded. Nothing has been saved.")
        SwitchRow(
            title = "Redact trace symbols and stack frames",
            hint = "Removes supplied symbol names from future persisted/exported traces. Site ids, timing, correlation and value digests remain. Symbol-based trace analysis becomes less useful.",
            checked = state.redactTraceSymbols,
            onCheckedChange = actions.onToggleTraceSymbolRedaction,
        )
        SwitchRow(
            title = "Redact static mapping names",
            hint = "Removes original and obfuscated names from future persisted/exported mappings. Mapping association and retracing are disabled for those reports.",
            checked = state.redactStaticMappingSymbols,
            onCheckedChange = actions.onToggleStaticMappingRedaction,
        )
        if (draft != patterns) {
            RiflingOffer("Save redaction patterns", OfferLabels("Save"), { actions.onSaveRedactionPatterns(draft) }, blocked = !valid)
        }
    }
}

@Composable
private fun EndpointsSection(state: SettingsUiState, actions: SettingsActions) {
    RiflingCard {
        SectionHeader("Endpoints")
        val base = state.bridgeAddress
        if (base == null) {
            Hint("Start the bridge to see its addresses.")
        } else {
            Endpoint("Web interface", base, actions)
            Endpoint("API documentation", "$base/api/swagger", actions)
            // The MCP endpoint answers only on this device's loopback address, whatever the bridge's own address is.
            val port = base.substringAfterLast(':').takeWhile { it.isDigit() }
            Endpoint("MCP (read-only, on this device only)", "${base.substringBefore("://")}://127.0.0.1:${port}/api/mcp", actions)
            Hint("The API and MCP need the token from the pairing page. MCP is refused from the network: reach it from a computer with adb forward.")
        }
    }
}

@Composable
private fun Endpoint(name: String, address: String, actions: SettingsActions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TitleText(name)
        MonoText(address)
        RiflingOffer("Copy the $name address", OfferLabels("Copy"), { actions.onCopy(name, address) })
    }
}

@Composable
private fun UpdatesSection(state: SettingsUiState, actions: SettingsActions) {
    RiflingCard {
        SectionHeader("Updates")
        SwitchRow(
            title = "Check for updates",
            hint = "Asks GitHub for the newest release when the app opens, at most every 12 hours, and offers it in a popup. " +
                "Sends nothing about you or your device. Nothing is downloaded until you choose Download.",
            checked = state.updates.enabled,
            onCheckedChange = actions.onToggleUpdateChecks,
        )
        RiflingOffer(
            "Check for updates now",
            OfferLabels("Check now", progress = "Checking"),
            actions.onCheckUpdates,
            phase = if (state.updates.checking) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
        )
    }
}

@Composable
private fun AboutSection(state: SettingsUiState) {
    RiflingCard {
        SectionHeader("About")
        KeyValueRow("Version", state.version, mono = true)
        Hint("Built on Jezail. Uses Convey, apksig, smali, Ktor and libsu. Every change to a device or an app is audit-logged on the device.")
    }
}
