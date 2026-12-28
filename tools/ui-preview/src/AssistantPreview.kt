import androidx.compose.runtime.Composable
import com.azzahid.jezail.ui.components.RiflingShell
import com.azzahid.jezail.ui.model.*
import com.azzahid.jezail.ui.screens.assistant.AssistantActions
import com.azzahid.jezail.ui.screens.assistant.AssistantScreen

private val noAssistant = AssistantActions({}, { _, _ -> }, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {})

@Composable fun AssistantCase(state: AssistantUiState) {
    RiflingShell(Destination.Assistant, {}, emptyList(), null) { AssistantScreen(state, noAssistant) }
}

fun assistantPreviews() {
    val none = AssistantUiState(null, false, false, null, false, null, emptyList(), emptyList(), null, null)
    renderPng("assistant-empty", height = 900) { AssistantCase(none) }
    val local = ModelUi("LFM3-1.7B", "1.0", ModelSource.OnDevice, "LFM Open License", 1210, 3072, false, null, false, TokenRequirement.None)
    renderPng("assistant-install", height = 1300) { AssistantCase(none.copy(model = local)) }
    val ready = local.copy(weightsReady = true)
    val full = none.copy(
        model = ready, canAttachEvidence = true, evidence = EvidenceUi("Recording of com.example.shop: 412 samples, 3 findings candidates, native libraries libcrypto.so...", true),
        reply = "The recording shows steady CPU use in a native library after login; the symbols point at the TLS stack.",
        findings = listOf(
            FindingUi("medium", "A TLS library is busy for most of the session", listOf("trace_events[14]: libssl.so handshake x 38", "samples[120..300]: CPU time rising"), "Symbols are from a stripped build."),
            FindingUi("low", "One background thread never exits", listOf("samples[400]: thread count 31"), null),
        ),
        proposals = listOf(ActionProposalUi("a1", "Start recording com.example.shop", 94, 120)),
    )
    renderPng("assistant-full", height = 2700) { AssistantCase(full) }
}
