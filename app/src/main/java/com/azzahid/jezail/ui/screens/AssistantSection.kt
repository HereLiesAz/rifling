package com.azzahid.jezail.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.core.assistant.AzphaltModelReader
import com.azzahid.jezail.ui.viewmodels.AssistantViewModel
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyOffer
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveyOutcome

/** Use the actual Azphalt Store activity-result contract; display remote data handling before send. */
@Composable
internal fun AssistantSection(model: AssistantViewModel = viewModel()) {
    val state by model.state.collectAsState()
    val selected = state.model
    var storeError by remember { mutableStateOf(false) }
    val browse = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            try {
                model.acquire(data?.data, data?.getStringExtra("azphalt.extra.ID"),
                    data?.getStringExtra("azphalt.extra.VERSION"), data?.getStringExtra("azphalt.extra.ENTITLEMENT"))
            } catch (_: RuntimeException) {
                model.acquire(null, null, null, null)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Assistant · LFM3-1.7B Uncensored")
        Text("Choose a verified Azphalt on-device model asset for offline inference, or an optional direct-chat endpoint.")
        if (!state.busy) {
            ConveyOffer(
                purpose = "Choose the model package from Azphalt Store",
                phase = ConveyOfferPhase.Invite,
                weight = ConveyWeight.Secondary,
                outcome = ConveyOutcome.ExternalAction("Open Azphalt Store for model selection"),
                modifier = Modifier.fillMaxWidth(),
                onInvoke = {
                    storeError = false
                    try {
                        browse.launch(Intent(AzphaltModelReader.BROWSE_ACTION)
                            .putExtra("app", AzphaltModelReader.HOST_ID)
                            .putExtra("kinds", arrayOf("asset", "llm"))
                            .putExtra("compat", "0.1")
                            .putExtra("multiple", false))
                    } catch (_: ActivityNotFoundException) { storeError = true }
                    catch (_: SecurityException) { storeError = true }
                }
            ) { Text(if (selected == null) "Choose LFM3 model from Azphalt" else "Change model package") }
        }
        if (storeError) Text("Azphalt Store is not available on this device.")
        if (selected != null) {
            // Not rememberSaveable: secrets, prompts and configured inputs are never bundled or saved.
            var url by remember(selected) { mutableStateOf("") }
            var key by remember(selected) { mutableStateOf("") }
            var prompt by remember(selected) { mutableStateOf("") }
            Text(selected.name + " · " + selected.version)
            val local = selected.local
            if (local != null) {
                Text("On-device model · CPU inference · " + local.license)
                Text("Weights: " + local.url)
                Text("Prompts and attached evidence stay on this device.")
                if (!state.busy && !state.localReady) ConveyOffer(
                    purpose = "Download and verify the selected model weights",
                    phase = ConveyOfferPhase.Invite,
                    weight = ConveyWeight.Primary,
                    onInvoke = model::installLocal
                ) { Text("Install verified weights") }
                if (state.localReady) Text("Verified weights ready")
            } else {
            Text("Requested endpoint model: " + selected.model)
            Text("Provider: " + (selected.operator ?: "Not declared") +
                " · Prompt handling: " + selected.promptHandling)
            selected.terms?.let { Text("Data policy: " + it) }
            if (selected.urlInput != null && !state.busy) ConveyField(
                value = url,
                onValueChange = { if (it.length <= 2048) url = it },
                label = "Configured HTTPS base URL",
                modifier = Modifier.fillMaxWidth()
            )
            val destination = remember(selected, url) {
                runCatching { selected.chatUri(url).toString() }.getOrNull()
            }
            Text("Destination: " + (destination ?: "Enter the configured HTTPS URL"))
            Text("The prompt and any displayed evidence preview leave this device when sent.")
            if (selected.auth != "none" && !state.busy) {
                // ConveyField does not provide password masking; use a masked native field for secrets.
                OutlinedTextField(
                    value = key,
                    onValueChange = { if (it.length <= 2048) key = it },
                    label = { Text(if (selected.auth == "required-bearer") "Model key (required)" else "Model key (optional)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            }
            val destination = if (local != null) "On-device" else remember(selected, url) {
                runCatching { selected.chatUri(url).toString() }.getOrNull()
            }
            if (!state.busy) {
                ConveyField(
                    value = prompt,
                    onValueChange = { if (it.length <= 8192) prompt = it },
                    label = "Prompt",
                    modifier = Modifier.fillMaxWidth()
                )
                if (state.preview == null) ConveyOffer(
                    purpose = "Preview the current exported diagnostic summary locally",
                    phase = ConveyOfferPhase.Invite,
                    weight = ConveyWeight.Supporting,
                    onInvoke = model::preparePreview
                ) { Text("Attach exported report summary") }
                else ConveyOffer(
                    purpose = "Remove the evidence preview before sending",
                    phase = ConveyOfferPhase.Invite,
                    weight = ConveyWeight.Supporting,
                    onInvoke = model::clearPreview
                ) { Text("Remove evidence preview") }
            }
            state.preview?.let {
                Text("Evidence preview · Will be sent with your prompt")
                Text(it)
            }
            if (!state.busy && destination != null && (local == null || state.localReady) && prompt.isNotBlank() &&
                (selected.auth != "required-bearer" || key.isNotBlank())) ConveyOffer(
                purpose = if (local != null) "Generate text on this device" else "Send text to the displayed model endpoint",
                phase = ConveyOfferPhase.Invite,
                weight = ConveyWeight.Primary,
                outcome = ConveyOutcome.ExternalAction(if (local != null) "Run local inference" else "Send prompt and displayed preview to " + destination),
                modifier = Modifier.fillMaxWidth(),
                onInvoke = { model.send(url, key, prompt) }
            ) { Text(if (state.preview == null) "Send prompt" else "Send prompt and preview") }
            if (!state.busy && state.preview != null && destination != null && (local == null || state.localReady) &&
                (selected.auth != "required-bearer" || key.isNotBlank())) ConveyOffer(
                purpose = "Ask the model to suggest diagnostic actions for you to approve",
                phase = ConveyOfferPhase.Invite,
                weight = ConveyWeight.Supporting,
                outcome = ConveyOutcome.ExternalAction(if (local != null) "Run local inference; nothing is executed" else "Send the attached evidence and an action request to " + destination),
                modifier = Modifier.fillMaxWidth(),
                onInvoke = { model.askActions(url, key) }
            ) { Text("Ask for suggested actions") }
            if (!state.busy && state.preview != null && destination != null && (local == null || state.localReady) &&
                (selected.auth != "required-bearer" || key.isNotBlank())) ConveyOffer(
                purpose = "Ask the model for findings that cite the attached evidence rows",
                phase = ConveyOfferPhase.Invite,
                weight = ConveyWeight.Secondary,
                outcome = ConveyOutcome.ExternalAction(if (local != null) "Run local inference on the attached evidence" else "Send the attached evidence and a findings request to " + destination),
                modifier = Modifier.fillMaxWidth(),
                onInvoke = { model.askFindings(url, key) }
            ) { Text("Ask for evidence-linked findings") }
            if (!state.busy) ConveyOffer(
                purpose = "Forget model connection and in-memory assistant content",
                phase = ConveyOfferPhase.Invite,
                weight = ConveyWeight.Supporting,
                onInvoke = {
                    key = ""; url = ""; prompt = ""
                    model.clear()
                }
            ) { Text("Disconnect model") }
        }
        if (state.busy) ConveyOffer(
            purpose = "Cancel the local model operation",
            phase = ConveyOfferPhase.Invite,
            weight = ConveyWeight.Secondary,
            onInvoke = model::cancel
        ) { Text("Working · Cancel") }
        state.error?.let { Text(it) }
        if (state.proposals.isNotEmpty()) {
            Text("Suggested actions · Suggestions only. Each runs only if you approve it, once, within two minutes.")
            state.proposals.forEach { pending ->
                Text(pending.action.describe())
                ConveyOffer(
                    purpose = "Approve and run: " + pending.action.describe(),
                    phase = ConveyOfferPhase.Invite,
                    weight = ConveyWeight.Secondary,
                    outcome = ConveyOutcome.StateChange(pending.action.describe()),
                    onInvoke = { model.approveAction(pending.id, pending.action.fingerprint()) }
                ) { Text("Approve and run") }
                ConveyOffer(
                    purpose = "Dismiss: " + pending.action.describe(),
                    phase = ConveyOfferPhase.Invite,
                    weight = ConveyWeight.Supporting,
                    onInvoke = { model.dismissAction(pending.id) }
                ) { Text("Dismiss") }
            }
        }
        state.actionResult?.let { Text(it) }
        state.findings?.let { checked ->
            Text("Findings · each claim cites a real report row; verify it against that row, the model's conclusion is not verified")
            checked.resolved.forEach { r ->
                Text("[${r.finding.confidence}] ${r.finding.claim}")
                Text("Evidence ${r.finding.section}[${r.finding.index}]: ${r.evidence.toString().take(300)}")
                Text("Limitation: ${r.finding.limitation}")
            }
            if (checked.rejected > 0) Text("${checked.rejected} proposed findings were dropped: unknown rows, missing limitation or malformed")
            if (checked.resolved.isEmpty() && checked.rejected == 0) Text("The reply contained no usable findings")
        }
        state.reply?.let {
            Text("Model reply · Text only; no app actions executed")
            Text(it)
        }
    }
}
