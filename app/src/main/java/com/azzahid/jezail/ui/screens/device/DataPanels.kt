package com.azzahid.jezail.ui.screens.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.HoldAction
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.RiflingTextArea
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.AppDataUiState
import com.azzahid.jezail.ui.model.CertsUiState
import compose.conveyance.foundation.ConveyChip
import compose.conveyance.foundation.ConveyField

data class AppDataActions(
    val onPackage: (String) -> Unit,
    val onLoad: () -> Unit,
    val onOpenPrefs: (String) -> Unit,
    val onDeletePref: (String) -> Unit,
    val onPutPref: (key: String, value: String, type: String) -> Unit = { _, _, _ -> },
    val onOpenDb: (String) -> Unit,
    val onSchema: (String) -> Unit,
    val onSql: (String) -> Unit,
    val onQuery: () -> Unit,
    val onExecute: () -> Unit,
)

/** App data: pick a package, then its SharedPreferences files and databases. A SELECT runs read-only; any other statement needs a hold. */
fun LazyListScope.appDataPanel(state: AppDataUiState, actions: AppDataActions) {
    item { ConveyField(value = state.pkg, onValueChange = actions.onPackage, label = "Package name (for example com.example.app)") }
    item { RiflingOffer("Read this app's data", OfferLabels("Read"), actions.onLoad, blocked = state.pkg.isBlank() || state.loading) }
    if (state.prefsFiles.isNotEmpty()) {
        item { SectionHeader("Shared preferences") }
        items(state.prefsFiles, key = { "pf-$it" }) { f ->
            RiflingCard(onClick = { actions.onOpenPrefs(f) }) { KeyValueRow(f, if (f == state.prefsOpen) "open" else "", mono = true) }
        }
    }
    if (state.prefsOpen != null) {
        item { SectionHeader(state.prefsOpen) }
        if (state.prefs.isEmpty()) item { Hint("No entries.") }
        item { PrefEditor(actions) }
        items(state.prefs, key = { "pv-${it.first}" }) { (k, v) ->
            RiflingCard {
                KeyValueRow(k, v, mono = true)
                HoldAction("Hold to delete key", "Delete $k", { actions.onDeletePref(k) })
            }
        }
    }
    if (state.databases.isNotEmpty()) {
        item { SectionHeader("Databases") }
        items(state.databases, key = { "db-$it" }) { d ->
            RiflingCard(onClick = { actions.onOpenDb(d) }) { KeyValueRow(d, if (d == state.dbOpen) "open" else "", mono = true) }
        }
    }
    if (state.dbOpen != null) {
        item { SectionHeader("Tables of ${state.dbOpen}") }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.tables.forEach { t -> ConveyChip(label = { Text(t, style = RiflingType.Caption) }, onClick = { actions.onSchema(t) }) }
            }
        }
        if (state.schema.isNotBlank()) item { RiflingCard { MonoText(state.schema, style = RiflingType.Caption) } }
        item { RiflingTextArea(state.sql, actions.onSql, label = "SQL", minHeight = 96.dp) }
        item { RiflingOffer("Run SELECT (read-only)", OfferLabels("Run"), actions.onQuery, blocked = state.sql.isBlank()) }
        item {
            Hint("Any other statement changes the app's database and cannot be undone.")
            HoldAction("Hold to execute statement", "Execute the statement", actions.onExecute)
        }
        if (state.result.isNotBlank()) item { RiflingCard { MonoText(state.result, style = RiflingType.Caption) } }
    }
}

data class CertsActions(val onScope: (Boolean) -> Unit, val onInstall: () -> Unit, val onRemove: (String) -> Unit)

/** Certificates: the user store (installable, removable) or the system store (read-only unless the device allows root writes). */
fun LazyListScope.certsPanel(state: CertsUiState, actions: CertsActions) {
    item {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ConveyChip(label = { Text("User", style = RiflingType.Caption) }, selected = !state.system, onClick = { actions.onScope(false) })
            ConveyChip(label = { Text("System", style = RiflingType.Caption) }, selected = state.system, onClick = { actions.onScope(true) })
        }
    }
    if (!state.system) item { RiflingOffer("Install a certificate file", OfferLabels("Choose"), actions.onInstall) }
    if (state.rows.isEmpty() && !state.loading) item { Hint("No certificates listed.") }
    items(state.rows, key = { "c-${it.hash}" }) { c ->
        RiflingCard {
            KeyValueRow(c.subject, c.hash, mono = true)
            Hint(c.problem ?: "Issuer ${c.issuer}. Valid to ${c.validTo}.")
            HoldAction("Hold to remove", "Remove ${c.hash}", { actions.onRemove(c.hash) })
        }
    }
}

@androidx.compose.runtime.Composable
private fun PrefEditor(actions: AppDataActions) {
    var key by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    var value by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    var type by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("string") }
    RiflingCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("string", "int", "long", "float", "boolean").forEach { t ->
                ConveyChip(label = { Text(t, style = RiflingType.Caption) }, selected = t == type, onClick = { type = t })
            }
        }
        ConveyField(value = key, onValueChange = { key = it.take(128) }, label = "Key")
        ConveyField(value = value, onValueChange = { value = it.take(2000) }, label = "Value")
        Hint("Changes the app's saved settings. The app may overwrite it, or need a restart to notice.")
        HoldAction("Hold to set value", "Set $key", { actions.onPutPref(key, value, type) })
    }
}
