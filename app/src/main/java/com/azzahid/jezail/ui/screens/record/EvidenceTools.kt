package com.azzahid.jezail.ui.screens.record

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.BuildClaimUi
import com.azzahid.jezail.ui.model.FilterListUi
import com.azzahid.jezail.ui.model.NativeLookup
import com.azzahid.jezail.ui.model.NativeLookupUi
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyListItem
import compose.conveyance.foundation.ConveyState

/**
 * A darker panel inside an evidence block. Convey's field is filled one step above the card, which is also the block's own tone, so a
 * field placed straight on the block would have no visible edge; on this panel it does.
 */
@Composable
private fun Inset(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(RiflingPalette.Surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/**
 * A list with a filter field. The query is matched against each row's haystack, case-insensitively; [FilterListUi.shown] rows are
 * shown, and the line under them says how many matched and how many more the export holds. A row that carries detail can be chosen,
 * and its detail (the raw frames of a stack) is shown under the list; the first match is shown until another is chosen.
 */
@Composable
internal fun FilterListView(sectionId: String, list: FilterListUi) {
    var query by rememberSaveable(sectionId) { mutableStateOf("") }
    var picked by rememberSaveable(sectionId) { mutableStateOf(-1) }
    val matches = list.rows.withIndex().filter { query.isBlank() || it.value.haystack.contains(query, ignoreCase = true) }
    val shown = matches.take(list.shown)
    val chosen = shown.firstOrNull { it.index == picked } ?: matches.firstOrNull()?.takeIf { it.value.detail.isNotEmpty() }
    Inset {
        ConveyField(value = query, onValueChange = { query = it }, label = list.label, modifier = Modifier.fillMaxWidth())
        if (shown.isEmpty()) Hint("Nothing matches.")
        shown.forEach { (index, row) ->
            if (row.detail.isEmpty()) {
                MonoText(row.text)
            } else {
                val on = chosen?.index == index
                ConveyListItem(
                    title = { Text(row.text, style = RiflingType.Caption, color = if (on) RiflingPalette.Surface else RiflingPalette.OnSurface) },
                    state = if (on) ConveyState.Selected else ConveyState.Rest,
                    onClick = { picked = index },
                )
            }
        }
        val note = buildString {
            if (matches.size > shown.size) append("${matches.size} matches · ${shown.size} shown. Refine the filter to see others.")
            if (list.moreInExport > 0) {
                if (isNotEmpty()) append(' ')
                append("${list.moreInExport} more rows are in the export.")
            }
        }
        if (note.isNotEmpty()) Hint(note)
        chosen?.value?.detail?.forEach { MonoText(it) }
    }
}

/**
 * Offline lookup of an ELF virtual address in one exact library entry of the build. The libraries that match what is typed are offered
 * as rows to choose; the result is [NativeLookup.describe]'s, at most [NativeLookup.MAX] candidates.
 */
@Composable
internal fun NativeLookupView(sectionId: String, lookup: NativeLookupUi) {
    var library by rememberSaveable(sectionId) { mutableStateOf("") }
    var address by rememberSaveable(sectionId) { mutableStateOf("") }
    Inset {
        ConveyField(value = library, onValueChange = { library = it }, label = "Exact library entry", modifier = Modifier.fillMaxWidth())
        lookup.libraries.filter { it.contains(library, ignoreCase = true) }.take(6).forEach { entry ->
            val on = entry == library
            ConveyListItem(
                title = { Text(entry, style = RiflingType.Caption, color = if (on) RiflingPalette.Surface else RiflingPalette.OnSurface) },
                state = if (on) ConveyState.Selected else ConveyState.Rest,
                onClick = { library = entry },
            )
        }
        ConveyField(value = address, onValueChange = { address = it }, label = "ELF address (hex)", modifier = Modifier.fillMaxWidth())
        NativeLookup.describe(NativeLookup.resolve(lookup, library, address)).forEach { MonoText(it) }
    }
}

/** The claim of which build a CPU profile came from. Nothing verifies it; blank clears it. */
@Composable
internal fun BuildClaimView(sectionId: String, claim: BuildClaimUi, onSave: (String) -> Unit) {
    var text by rememberSaveable(sectionId, claim.current) { mutableStateOf(claim.current) }
    Inset {
        ConveyField(
            value = text,
            onValueChange = { text = it.take(64) },
            label = "Profile build SHA-256 (optional)",
            modifier = Modifier.fillMaxWidth(),
        )
        Hint("Stored as your claim and compared with the build APK's digest. Nothing verifies it. Leave it blank to clear it.")
        RiflingOffer("Record which build this profile was captured from", OfferLabels("Save build claim"), { onSave(text) })
    }
}

/** Clears evidence a section shows (the comparison APK), keeping the rest of the recording. */
@Composable
internal fun ClearEvidenceView(label: String, purpose: String, onClear: () -> Unit) {
    RiflingOffer(purpose, OfferLabels(label), onClear)
}
