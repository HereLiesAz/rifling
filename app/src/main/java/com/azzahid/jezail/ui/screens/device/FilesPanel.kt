package com.azzahid.jezail.ui.screens.device

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.HoldAction
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.RiflingTextArea
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.model.FileRow
import com.azzahid.jezail.ui.model.FilesUiState
import compose.conveyance.foundation.ConveyField

data class FilesActions(
    val onGo: (String) -> Unit,
    val onUp: () -> Unit,
    val onView: (String) -> Unit,
    val onEdit: (String) -> Unit,
    val onSave: () -> Unit,
    val onClose: () -> Unit,
    val onMkdir: (String) -> Unit,
    val onRename: (from: String, to: String) -> Unit,
    val onChmod: (path: String, octal: String) -> Unit,
    val onDelete: (String) -> Unit,
    val onUpload: () -> Unit = {},
    val onDownload: (String) -> Unit = {},
    val onDownloadFolder: (String) -> Unit = {},
)

/** The Files section: a directory listing with per-entry actions, or the open text file. Hold-to-confirm guards deletion. */
fun LazyListScope.filesPanel(state: FilesUiState, actions: FilesActions) {
    if (state.open != null) {
        item { SectionHeader(state.open.substringAfterLast('/')) }
        item { RiflingTextArea(state.content, actions.onEdit, label = state.open, minHeight = 240.dp) }
        item { RiflingOffer("Save", OfferLabels("Save"), actions.onSave, blocked = !state.dirty) }
        item { RiflingOffer("Close", OfferLabels("Close"), actions.onClose) }
        return
    }
    item(key = "path") {
        RiflingCard {
            KeyValueRow("Folder", state.path, mono = true)
            RiflingOffer("Up one folder", OfferLabels("Up"), actions.onUp, blocked = state.path == "/")
        }
    }
    item(key = "mkdir") { NewFolder(actions.onMkdir) }
    item(key = "upload") { RiflingOffer("Upload a file here", OfferLabels("Choose"), actions.onUpload) }
    if (state.entries.isEmpty() && !state.loading) item { Hint("Empty, or not readable. Press Refresh to list ${state.path}.") }
    items(state.entries, key = { it.path }) { row -> Entry(row, actions) }
}

@Composable
private fun NewFolder(onMkdir: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    ConveyField(value = name, onValueChange = { name = it.take(120) }, label = "New folder name")
    if (name.isNotBlank()) RiflingOffer("Create folder", OfferLabels("Create"), { onMkdir(name); name = "" })
}

@Composable
private fun Entry(row: FileRow, actions: FilesActions) {
    var expanded by rememberSaveable(row.path) { mutableStateOf(false) }
    var rename by rememberSaveable(row.path) { mutableStateOf(row.name) }
    var mode by rememberSaveable(row.path) { mutableStateOf("") }
    RiflingCard(onClick = { if (row.directory) actions.onGo(row.path) else expanded = !expanded }) {
        KeyValueRow(if (row.directory) "${row.name}/" else row.name, listOf(row.size, row.mode, row.owner).filter { it.isNotBlank() }.joinToString(" · "), mono = true)
        Hint(row.modified)
        if (row.directory) {
            RiflingOffer("Save as zip", OfferLabels("Save"), { actions.onDownloadFolder(row.path) })
            RiflingOffer(if (expanded) "Hide actions" else "Actions for ${row.name}", OfferLabels("Actions"), { expanded = !expanded })
        }
        if (expanded) {
            if (!row.directory) RiflingOffer("View or edit", OfferLabels("Open"), { actions.onView(row.path) })
            if (!row.directory) RiflingOffer("Save a copy", OfferLabels("Save"), { actions.onDownload(row.path) })
            ConveyField(value = rename, onValueChange = { rename = it.take(120) }, label = "Rename to")
            if (rename != row.name) RiflingOffer("Rename", OfferLabels("Rename"), { actions.onRename(row.path, rename) })
            ConveyField(value = mode, onValueChange = { mode = it.filter(Char::isDigit).take(4) }, label = "Mode (octal, for example 644)")
            if (mode.length >= 3) RiflingOffer("Change mode", OfferLabels("Apply"), { actions.onChmod(row.path, mode) })
            Hint("Deleting ${row.name} cannot be undone.")
            HoldAction("Hold to delete", "Delete ${row.name}", { actions.onDelete(row.path) })
        }
    }
}
