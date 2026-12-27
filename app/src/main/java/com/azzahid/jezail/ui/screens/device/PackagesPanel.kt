package com.azzahid.jezail.ui.screens.device

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.HoldAction
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.PackageScope
import com.azzahid.jezail.ui.model.PackagesUiState
import compose.conveyance.foundation.ConveyChip
import compose.conveyance.foundation.ConveyField

data class PackagesActions(
    val onScope: (PackageScope) -> Unit,
    val onQuery: (String) -> Unit,
    val onOpen: (String) -> Unit,
    val onClose: () -> Unit,
    val onLaunch: (String) -> Unit,
    val onStop: (String) -> Unit,
    val onClearData: (String) -> Unit,
    val onClearCache: (String) -> Unit,
    val onUninstall: (String) -> Unit,
    val onGrant: (String, String) -> Unit,
    val onRevoke: (String, String) -> Unit,
    val onInstall: () -> Unit = {},
    val onSetAppOp: (pkg: String, op: String, mode: String) -> Unit = { _, _, _ -> },
    val onResetAppOps: (String) -> Unit = {},
    val onSaveApk: (String) -> Unit = {},
    val onBackup: (String) -> Unit = {},
)

/** The Packages section: a searchable list, and for the package opened, its actions, permissions and signing certificates. */
fun LazyListScope.packagesPanel(state: PackagesUiState, actions: PackagesActions) {
    val d = state.detail
    if (d != null) {
        item { SectionHeader(d.packageName) }
        item {
            RiflingCard {
                KeyValueRow("Debuggable", if (d.debuggable) "yes" else "no")
                RiflingOffer("Launch", OfferLabels("Launch"), { actions.onLaunch(d.packageName) })
                RiflingOffer("Force stop", OfferLabels("Stop"), { actions.onStop(d.packageName) })
                RiflingOffer("Save the APK", OfferLabels("Save"), { actions.onSaveApk(d.packageName) })
                RiflingOffer("Back up (APKs, data, manifest)", OfferLabels("Back up"), { actions.onBackup(d.packageName) })
                RiflingOffer("Back to the list", OfferLabels("Back"), actions.onClose)
            }
        }
        item { SectionHeader("Permissions") }
        if (d.permissions.isEmpty()) item { Hint("This package requests none.") }
        items(d.permissions, key = { "p-${it.first}" }) { (perm, granted) ->
            RiflingCard {
                KeyValueRow(perm, if (granted) "granted" else "not granted", mono = true)
                if (granted) RiflingOffer("Revoke", OfferLabels("Revoke"), { actions.onRevoke(d.packageName, perm) })
                else RiflingOffer("Grant", OfferLabels("Grant"), { actions.onGrant(d.packageName, perm) })
            }
        }
        item { SectionHeader("App ops") }
        item { AppOpsEditor(d.packageName, d.appOps, actions) }
        item { SectionHeader("Signing certificates") }
        item { RiflingCard { if (d.signatures.isEmpty()) Hint("None readable."); d.signatures.forEach { (k, v) -> KeyValueRow(k, v, mono = true) } } }
        item { SectionHeader("Danger") }
        item {
            RiflingCard {
                Hint("Clearing data removes the app's saved state. Uninstalling removes the app. Neither can be undone.")
                HoldAction("Hold to clear data", "Clear data of ${d.packageName}", { actions.onClearData(d.packageName) })
                HoldAction("Hold to clear cache", "Clear cache of ${d.packageName}", { actions.onClearCache(d.packageName) }, destructive = false)
                HoldAction("Hold to uninstall", "Uninstall ${d.packageName}", { actions.onUninstall(d.packageName) })
            }
        }
        return
    }
    item { RiflingOffer(if (state.installing) "Installing…" else "Install an APK, XAPK or split zip", OfferLabels("Choose"), actions.onInstall, blocked = state.installing) }
    item {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PackageScope.entries.forEach { s ->
                ConveyChip(label = { Text(s.label, style = RiflingType.Caption) }, selected = s == state.scope, onClick = { actions.onScope(s) })
            }
        }
    }
    item { ConveyField(value = state.query, onValueChange = actions.onQuery, label = "Search name or package") }
    item { Hint("${state.shown.size} of ${state.all.size} packages. Running apps first.") }
    items(state.shown, key = { it.packageName }) { p ->
        RiflingCard(onClick = { actions.onOpen(p.packageName) }) {
            KeyValueRow(p.name, if (p.running) "running" else "", modifier = Modifier)
            Hint(p.packageName)
        }
    }
}

@androidx.compose.runtime.Composable
private fun AppOpsEditor(pkg: String, ops: List<String>, actions: PackagesActions) {
    var op by androidx.compose.runtime.saveable.rememberSaveable(pkg) { androidx.compose.runtime.mutableStateOf("") }
    var mode by androidx.compose.runtime.saveable.rememberSaveable(pkg) { androidx.compose.runtime.mutableStateOf("") }
    RiflingCard {
        if (ops.isEmpty()) Hint("No app ops reported.")
        ops.forEach { com.azzahid.jezail.ui.components.MonoText(it, style = RiflingType.Caption) }
        ConveyField(value = op, onValueChange = { op = it.filter { c -> c.isLetterOrDigit() || c == '_' }.take(64) }, label = "Operation (for example CAMERA)")
        ConveyField(value = mode, onValueChange = { mode = it.filter(Char::isLetter).take(12) }, label = "Mode (allow, ignore, deny, default, foreground)")
        if (op.isNotBlank() && mode.isNotBlank()) RiflingOffer("Set $op to $mode", OfferLabels("Set"), { actions.onSetAppOp(pkg, op, mode) })
        Hint("Resetting returns every operation of this package to the system default.")
        HoldAction("Hold to reset app ops", "Reset app ops of $pkg", { actions.onResetAppOps(pkg) })
    }
}
