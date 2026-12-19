package com.azzahid.jezail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.azzahid.jezail.ui.model.UpdateOfferUi
import compose.conveyance.ConveyWeight

/**
 * "A new version is available." Three answers: download it (the host opens the release page), ask again later, or skip this version.
 * Dismissing the dialog is the same as Later. The release notes are plain text, scrollable and already clipped by the check.
 */
@Composable
fun UpdateDialog(offer: UpdateOfferUi, onDownload: () -> Unit, onLater: () -> Unit, onSkip: () -> Unit) {
    Dialog(onDismissRequest = onLater) { UpdateCard(offer, onDownload, onLater, onSkip) }
}

/** The dialog's content, separate from the window so it can be drawn and tested on its own. */
@Composable
fun UpdateCard(offer: UpdateOfferUi, onDownload: () -> Unit, onLater: () -> Unit, onSkip: () -> Unit) {
    run {
        RiflingCard {
            SectionHeader("Update available")
            TitleText("Rifling ${offer.version}")
            Hint(
                "You have ${offer.installed}." +
                    (offer.sizeBytes?.let { " Download size about ${it / (1024 * 1024)} MB." } ?: "")
            )
            if (offer.notes.isNotBlank()) {
                Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    Hint(offer.notes)
                }
            }
            Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RiflingOffer("Download the update", OfferLabels("Download"), onDownload, weight = ConveyWeight.Primary, fullWidth = true)
                RiflingOffer("Ask again later", OfferLabels("Later"), onLater)
                RiflingOffer("Skip this version", OfferLabels("Skip this version"), onSkip)
            }
        }
    }
}
