package com.azzahid.jezail.ui.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.core.assistant.AzphaltModel
import com.azzahid.jezail.core.assistant.AzphaltModelReader
import com.azzahid.jezail.ui.model.UiMessage
import com.azzahid.jezail.ui.screens.assistant.AssistantActions
import com.azzahid.jezail.ui.screens.assistant.AssistantScreen
import com.azzahid.jezail.ui.viewmodels.AssistantState
import com.azzahid.jezail.ui.viewmodels.AssistantViewModel
import kotlinx.coroutines.delay

/**
 * The Assistant destination: the assistant view model behind the stateless [AssistantScreen].
 *
 * The endpoint address, access token and prompt live in the screen and reach the view model only inside the call that uses them; none is
 * part of the state shown or kept here. Every failure is reported through [onMessage] as well as on the screen, so nothing fails silently.
 */
@Composable
fun AssistantRoute(
    onMessage: (UiMessage?) -> Unit,
    onOpenPatchWorkspace: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val model: AssistantViewModel = viewModel()
    val state by model.state.collectAsState()
    val canAttachEvidence by model.evidenceAvailable.collectAsState()
    val report by rememberUpdatedState(onMessage)
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Azphalt Store hands back a granted content URI; the view model reads it and verifies the signature itself.
    val browse = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            try {
                model.acquire(
                    data?.data, data?.getStringExtra("azphalt.extra.ID"),
                    data?.getStringExtra("azphalt.extra.VERSION"), data?.getStringExtra("azphalt.extra.ENTITLEMENT"),
                )
            } catch (_: RuntimeException) {
                model.acquire(null, null, null, null)
            }
        }
    }

    // The view model keeps a message until it has been shown, so one raised while this screen was away appears when it returns.
    LaunchedEffect(state.notice) {
        state.notice?.let { notice ->
            report(UiMessage(notice.kind, notice.text))
            model.noticeShown(notice.seq)
        }
    }

    // While suggestions wait, count their approval window down once a second, and drop the ones that ran out.
    val waiting = state.proposals.isNotEmpty()
    LaunchedEffect(waiting) {
        if (waiting) while (true) {
            val now = System.currentTimeMillis()
            tick = now
            model.expireProposals(now)
            delay(1000)
        }
    }

    fun whenIdle(step: () -> Unit) {
        if (state.busy) report(UiMessage(UiMessage.Kind.Attention, AssistantFailureText.BUSY)) else step()
    }

    val facts = remember(state, canAttachEvidence) { state.toFacts(canAttachEvidence) }
    val ui = remember(facts, tick) { AssistantUiMapper.map(facts, tick) }

    // A different model starts a fresh screen, so a prompt, address or token typed for one is never offered to the next.
    key(state.model?.id, state.model?.version) {
        AssistantScreen(
            state = ui,
            actions = AssistantActions(
                onChooseModel = {
                    whenIdle {
                        try {
                            browse.launch(
                                Intent(AzphaltModelReader.BROWSE_ACTION)
                                    .putExtra("app", AzphaltModelReader.HOST_ID)
                                    .putExtra("kinds", arrayOf("asset", "llm"))
                                    .putExtra("compat", "0.1")
                                    .putExtra("multiple", false)
                            )
                        } catch (_: ActivityNotFoundException) {
                            model.storeUnavailable()
                        } catch (_: SecurityException) {
                            model.storeUnavailable()
                        }
                    }
                },
                onInstallWeights = { model.installLocal() },
                onDisconnect = { whenIdle { model.clear() } },
                onAttachEvidence = { whenIdle { model.preparePreview() } },
                onRemoveEvidence = { whenIdle { model.clearPreview() } },
                onSend = { prompt, endpoint -> model.send(endpoint.url, endpoint.accessToken, prompt) },
                onRunAgent = { prompt -> model.runAgent(prompt) },
                onAskFindings = { endpoint -> model.askFindings(endpoint.url, endpoint.accessToken) },
                onAskActions = { endpoint -> model.askActions(endpoint.url, endpoint.accessToken) },
                onCancel = { model.cancel() },
                onApprove = { id ->
                    // Approval is bound to the action as it was shown: its fingerprint comes from the same pending suggestion.
                    val pending = state.proposals.firstOrNull { it.id == id }
                    if (pending == null) report(UiMessage(UiMessage.Kind.Attention, AssistantFailureText.GONE))
                    else model.approveAction(id, pending.action.fingerprint(), onOpenPatchWorkspace)
                },
                onDismiss = { id -> model.dismissAction(id) },
            ),
            modifier = modifier,
        )
    }
}

private fun AzphaltModel.toFacts(): ModelFacts {
    val asset = local
    return ModelFacts(
        name = if (asset != null) "$name · Abliterated" else name,
        version = version,
        onDevice = asset != null,
        license = asset?.license,
        sizeBytes = asset?.size,
        minRamMiB = asset?.minRamMB,
        operator = this.operator,
        promptHandling = promptHandling,
        terms = terms,
        needsUrl = urlInput != null,
        auth = auth,
    )
}

private fun AssistantState.toFacts(canAttachEvidence: Boolean) = AssistantFacts(
    model = model?.toFacts(),
    installing = installing,
    installProgress = installProgress,
    weightsReady = localReady,
    canAttachEvidence = canAttachEvidence,
    evidencePreview = preview,
    busy = busy,
    reply = reply,
    request = request,
    findings = findings?.let { checked ->
        FindingsFacts(
            resolved = checked.resolved.map {
                FindingFacts(it.finding.claim, it.finding.section, it.finding.index, it.finding.confidence, it.finding.limitation, it.evidence)
            },
            rejected = checked.rejected,
        )
    },
    proposals = proposals.map { ProposalFacts(it.id, it.action.describe(), it.expiresAtMillis) },
    actionsSuggested = actionsSuggested,
    actionsRejected = actionsRejected,
    actionResult = actionResult,
    error = error,
    agentStatus = agentStatus,
    agentSteps = agentSteps,
)
