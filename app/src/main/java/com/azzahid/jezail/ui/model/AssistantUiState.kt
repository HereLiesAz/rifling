package com.azzahid.jezail.ui.model

/** Where the model runs. On-device keeps prompts and evidence on the phone; an endpoint sends them off the device. */
enum class ModelSource { OnDevice, Endpoint }

/** Whether the chosen endpoint wants an access token. */
enum class TokenRequirement { None, Optional, Required }

/** The chosen model package and what it needs, in words the user can act on. */
data class ModelUi(
    val name: String,
    val version: String,
    val source: ModelSource,
    val license: String,
    /** On-device: download size in MiB, or null if unknown. */
    val downloadMiB: Long?,
    /** On-device: the least RAM it needs in MiB, or null if unknown. */
    val minRamMiB: Long?,
    /** On-device: the verified weights are installed and ready. */
    val weightsReady: Boolean,
    /** Endpoint: the data policy the package declares, shown before anything is sent. */
    val dataPolicy: String?,
    /** Endpoint: the package fixes no address, so the user must enter an HTTPS one. */
    val needsUrl: Boolean,
    val token: TokenRequirement,
)

data class ModelPackageUi(val id: String, val name: String, val version: String, val description: String?)

data class FindingUi(
    val confidence: String,
    val claim: String,
    /** Human-readable evidence lines: which section and what it showed. */
    val evidence: List<String>,
    val limitation: String?,
)

/** An action the model suggested. It runs only if approved, once, before [secondsLeft] reaches zero. */
data class ActionProposalUi(val id: String, val description: String, val secondsLeft: Int, val totalSeconds: Int)

data class EvidenceUi(val preview: String, val attached: Boolean)

data class AssistantUiState(
    val model: ModelUi?,
    val installing: Boolean,
    /** An exported recording exists to attach as evidence. */
    val canAttachEvidence: Boolean,
    val evidence: EvidenceUi?,
    val busy: Boolean,
    val reply: String?,
    val findings: List<FindingUi>,
    val proposals: List<ActionProposalUi>,
    val actionResult: String?,
    val error: String?,
    val modelPackages: List<ModelPackageUi> = emptyList(),
    val loadingCatalog: Boolean = false,
    /** How far the weights download has got, 0 to 1, while [installing]; null when unknown. */
    val installProgress: Float? = null,
    val agentStatus: String? = null,
    val agentSteps: List<String> = emptyList(),
)
