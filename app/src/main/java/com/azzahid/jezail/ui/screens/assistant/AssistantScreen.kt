package com.azzahid.jezail.ui.screens.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.HoldAction
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.percentLabel
import com.azzahid.jezail.ui.components.RiflingTextArea
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.components.TitleText
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.ActionProposalUi
import com.azzahid.jezail.ui.model.AssistantUiState
import com.azzahid.jezail.ui.model.FindingUi
import com.azzahid.jezail.ui.model.ModelSource
import com.azzahid.jezail.ui.model.ModelUi
import com.azzahid.jezail.ui.model.TokenRequirement
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyChip
import compose.conveyance.foundation.ConveyDisclosure
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveyPleat
import compose.conveyance.foundation.rememberConveyPleatState

/**
 * What the user typed for one request that must not be part of the saved screen state: the endpoint address and the access token.
 * They live in the screen's local state and travel only inside [AssistantActions.onSend].
 */
data class EndpointInput(val url: String, val accessToken: String)

data class AssistantActions(
    val onChooseModel: () -> Unit,
    val onSelectModel: (id: String, version: String) -> Unit,
    val onInstallWeights: () -> Unit,
    val onDisconnect: () -> Unit,
    val onAttachEvidence: () -> Unit,
    val onRemoveEvidence: () -> Unit,
    val onSend: (prompt: String, EndpointInput) -> Unit,
    val onRunAgent: (prompt: String) -> Unit,
    val onAskFindings: (EndpointInput) -> Unit,
    val onAskActions: (EndpointInput) -> Unit,
    val onCancel: () -> Unit,
    val onApprove: (id: String) -> Unit,
    val onDismiss: (id: String) -> Unit,
)

/**
 * Assistant: ask a model about a recording. It never runs anything by itself; a suggested action runs only when approved here, once,
 * before it expires. One Heroic action (Send). Setup folds away once a model is ready.
 */
@Composable
fun AssistantScreen(state: AssistantUiState, actions: AssistantActions, modifier: Modifier = Modifier) {
    var prompt by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    val endpoint = EndpointInput(url, token)
    val model = state.model
    val ready = model != null && (model.source == ModelSource.Endpoint || model.weightsReady)
    val destinationOk = model == null || model.source == ModelSource.OnDevice || (!model.needsUrl || url.startsWith("https://")) &&
        (model.token != TokenRequirement.Required || token.isNotBlank())

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { ModelCard(state, actions, url, { url = it }, token, { token = it }, ready) }
        if (ready) {
            item { AskCard(state, actions, prompt, { prompt = it }, endpoint, destinationOk, model) }
        }
        if (state.agentSteps.isNotEmpty()) {
            item {
                RiflingCard {
                    SectionHeader("Agent activity")
                    state.agentSteps.forEach { Hint(it) }
                    state.agentStatus?.let { Hint(it) }
                }
            }
        }
        state.error?.let { item { Text(it, style = RiflingType.Body, color = RiflingPalette.Danger) } }
        state.reply?.let { reply ->
            item {
                RiflingCard {
                    SectionHeader("Reply")
                    Text(reply, style = RiflingType.Body)
                    Hint("No device-changing action runs without your approval.")
                }
            }
        }
        if (state.findings.isNotEmpty()) {
            item { SectionHeader("Findings") }
            items(state.findings) { FindingRow(it) }
        }
        if (state.proposals.isNotEmpty()) {
            item { SectionHeader("Suggested actions") }
            item { Hint("Suggestions only. An action runs only if you hold to approve it, once, before its time runs out.") }
            items(state.proposals, key = { it.id }) { ProposalCard(it, actions) }
        }
        state.actionResult?.let { item { Hint(it) } }
    }
}

@Composable
private fun ModelCard(
    state: AssistantUiState,
    actions: AssistantActions,
    url: String,
    onUrl: (String) -> Unit,
    token: String,
    onToken: (String) -> Unit,
    ready: Boolean,
) {
    val model = state.model
    var open by rememberSaveable(ready) { mutableStateOf(!ready) }
    ConveyDisclosure(
        title = if (model == null) "Choose a model" else "Model: ${model.name}",
        expanded = open,
        onToggle = { open = !open },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (model == null) {
                Hint("Browse free, compatible LFM3 packages from Azphalt. Rifling downloads and verifies the selected package directly.")
                if (state.loadingCatalog) Hint("Loading Azphalt model catalog…")
                state.modelPackages.forEach { candidate ->
                    RiflingOffer(
                        purpose = candidate.description ?: candidate.name,
                        labels = OfferLabels(candidate.name + " · " + candidate.version),
                        onInvoke = { actions.onSelectModel(candidate.id, candidate.version) },
                        blocked = state.busy,
                        fullWidth = true,
                    )
                }
            } else {
                KeyValueRow("Version", model.version)
                KeyValueRow("Runs", if (model.source == ModelSource.OnDevice) "On this device" else "On a remote endpoint")
                KeyValueRow("Licence", model.license)
                if (model.source == ModelSource.OnDevice) {
                    model.downloadMiB?.let { KeyValueRow("Download", "$it MiB") }
                    model.minRamMiB?.let { KeyValueRow("Needs RAM", "$it MiB") }
                    Hint("Prompts and attached evidence stay on this device.")
                    if (!model.weightsReady) {
                        RiflingOffer(
                            purpose = "Download and verify the model weights",
                            labels = OfferLabels("Download weights", progress = percentLabel("Downloading", state.installProgress)),
                            onInvoke = actions.onInstallWeights,
                            weight = ConveyWeight.Primary,
                            phase = if (state.installing) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                            progress = state.installProgress.takeIf { state.installing },
                            fullWidth = true,
                        )
                        Hint("Checks free storage and RAM first, then verifies the SHA-256 before using the file.")
                    } else {
                        Hint("Verified weights are installed.")
                    }
                } else {
                    model.dataPolicy?.let { KeyValueRow("Data policy", it) }
                    Hint("The prompt and any evidence you attach leave this device when you send.")
                    if (model.needsUrl) ConveyField(value = url, onValueChange = onUrl, label = "HTTPS base address")
                    if (model.token != TokenRequirement.None) {
                        ConveyField(
                            value = token,
                            onValueChange = onToken,
                            label = if (model.token == TokenRequirement.Required) "Access token (required)" else "Access token (optional)",
                            masked = true,
                        )
                    }
                }
            }
            RiflingOffer(
                "Choose a model package",
                OfferLabels(if (model == null) "Load models" else "Change model"),
                actions.onChooseModel,
            )
            if (model != null) RiflingOffer("Disconnect the model", OfferLabels("Disconnect"), actions.onDisconnect)
        }
    }
}

@Composable
private fun AskCard(
    state: AssistantUiState,
    actions: AssistantActions,
    prompt: String,
    onPrompt: (String) -> Unit,
    endpoint: EndpointInput,
    destinationOk: Boolean,
    model: ModelUi?,
) {
    val hasEvidence = state.evidence?.attached == true
    val remote = model?.source == ModelSource.Endpoint
    RiflingCard {
        SectionHeader("Ask")
        RiflingTextArea(prompt, onPrompt, label = "Prompt", maxLength = 8192)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ConveyChip(
                label = { Text(if (hasEvidence) "Evidence attached" else "Attach recording summary", style = RiflingType.Caption) },
                selected = hasEvidence,
                onClick = if (hasEvidence) actions.onRemoveEvidence else actions.onAttachEvidence,
            )
        }
        if (!state.canAttachEvidence && !hasEvidence) Hint("Export a recording first to attach it as evidence.")
        state.evidence?.takeIf { it.attached }?.let { Hint(it.preview.take(240)) }
        if (remote && hasEvidence) Hint("This evidence will be sent to the endpoint.")
        if (model?.source == ModelSource.OnDevice) {
            val agentBlocked = when {
                prompt.isBlank() -> "Write a prompt first."
                !model.weightsReady -> "Install the verified abliterated model weights first."
                state.busy && state.agentStatus == null -> "Finish the current operation first."
                else -> null
            }
            RiflingOffer(
                purpose = "Run the on-device agent with its bounded local tools",
                labels = OfferLabels("Run local agent", progress = state.agentStatus),
                onInvoke = { actions.onRunAgent(prompt) },
                weight = ConveyWeight.Primary,
                phase = if (state.agentStatus != null) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                blocked = agentBlocked != null,
                fullWidth = true,
                onInterrupt = actions.onCancel,
            )
            agentBlocked?.let { Hint(it) }
            state.agentStatus?.let { Hint(it) }
        }
        val reason = when {
            prompt.isBlank() -> "Write a prompt first."
            !destinationOk -> "Enter the HTTPS address and any required token above."
            else -> null
        }
        RiflingOffer(
            purpose = "Send the prompt",
            labels = if (hasEvidence) OfferLabels("Send prompt and evidence", progress = "Working") else OfferLabels("Send prompt", progress = "Working"),
            onInvoke = { actions.onSend(prompt, endpoint) },
            weight = ConveyWeight.Heroic,
            phase = if (state.busy) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
            blocked = reason != null,
            fullWidth = true,
            onInterrupt = actions.onCancel,
        )
        reason?.let { Hint(it) }
        if (hasEvidence) {
            RiflingOffer("Ask for evidence-linked findings", OfferLabels("Ask for findings"), { actions.onAskFindings(endpoint) }, blocked = !destinationOk)
            RiflingOffer("Ask for suggested actions", OfferLabels("Ask for actions"), { actions.onAskActions(endpoint) }, blocked = !destinationOk)
        }
    }
}

@Composable
private fun FindingRow(finding: FindingUi) {
    val pleat = rememberConveyPleatState()
    ConveyPleat(
        id = finding.claim,
        state = pleat,
        header = { _ ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(finding.confidence.uppercase(), style = RiflingType.Section, color = RiflingPalette.OnSurfaceVariant)
                TitleText(finding.claim)
            }
        },
        peek = { Hint(finding.evidence.firstOrNull() ?: "No evidence lines.") },
        full = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                finding.evidence.forEach { Text(it, style = RiflingType.Body) }
                finding.limitation?.let { Hint("Limitation: $it") }
            }
        },
    )
}

@Composable
private fun ProposalCard(proposal: ActionProposalUi, actions: AssistantActions) {
    RiflingCard {
        TitleText(proposal.description)
        Hint("Expires in ${proposal.secondsLeft} seconds.")
        HoldAction(label = "Hold to approve and run", confirmLabel = "Approve and run", onConfirm = { actions.onApprove(proposal.id) }, destructive = false)
        RiflingOffer("Dismiss this suggestion", OfferLabels("Dismiss"), { actions.onDismiss(proposal.id) })
    }
}
