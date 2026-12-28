package com.azzahid.jezail.ui.app

import com.azzahid.jezail.ui.model.ActionProposalUi
import com.azzahid.jezail.ui.model.AssistantUiState
import com.azzahid.jezail.ui.model.EvidenceUi
import com.azzahid.jezail.ui.model.FindingUi
import com.azzahid.jezail.ui.model.ModelSource
import com.azzahid.jezail.ui.model.ModelUi
import com.azzahid.jezail.ui.model.ModelPackageUi
import com.azzahid.jezail.ui.model.TokenRequirement
import com.azzahid.jezail.ui.model.UiMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

// Pure (no android.* imports): how the assistant's session state becomes the stateless Assistant screen's state, how evidence rows are put
// into words, and the plain-words text for each way a step can fail. The view model owns the work; this file owns what is said about it.
// Nothing here ever sees an endpoint address or access token: those travel only in the send call.

/** One message for the route to hand to the app's notice slot; [seq] lets the route report it has been shown, so it is shown once. */
internal data class AssistantNotice(val seq: Long, val kind: UiMessage.Kind, val text: String)

/** What the last model request asked for; it decides how the reply is introduced. */
internal enum class AssistantRequestKind { Prompt, Findings, Actions, Agent }

/** The chosen model package, reduced to what the screen needs. On-device packages declare a size and RAM; endpoint packages declare a policy. */
internal data class ModelFacts(
    val name: String,
    val version: String,
    val onDevice: Boolean,
    /** On-device: the licence line the signed package declares. */
    val license: String?,
    /** On-device: the size of the weights in bytes. */
    val sizeBytes: Long?,
    /** On-device: the least RAM the package declares, in MiB. */
    val minRamMiB: Long?,
    /** Endpoint: who runs it, how prompts are handled (the package's own word) and its terms. */
    val operator: String?,
    val promptHandling: String,
    val terms: String?,
    /** Endpoint: the package takes its address from the user. */
    val needsUrl: Boolean,
    /** Endpoint: the package's auth word: "none", "optional-bearer" or "required-bearer". */
    val auth: String,
)

/** A finding the model proposed that cites a real row of the exported recording; [evidence] is that row, taken from the recording. */
internal data class FindingFacts(
    val claim: String,
    val section: String,
    val index: Int,
    val confidence: String,
    val limitation: String,
    val evidence: JsonElement,
)

internal data class FindingsFacts(val resolved: List<FindingFacts>, val rejected: Int)

internal data class ProposalFacts(val id: String, val description: String, val expiresAtMillis: Long)

/** Everything the assistant screen is built from, as plain values. */
internal data class AssistantFacts(
    val model: ModelFacts?,
    val installing: Boolean,
    val weightsReady: Boolean,
    val canAttachEvidence: Boolean,
    val evidencePreview: String?,
    val busy: Boolean,
    val reply: String?,
    val request: AssistantRequestKind,
    val findings: FindingsFacts?,
    val proposals: List<ProposalFacts>,
    /** How many actions the last request suggested and how many were dropped; the list above shrinks as they expire or are decided. */
    val actionsSuggested: Int,
    val actionsRejected: Int,
    val actionResult: String?,
    val error: String?,
    val installProgress: Float? = null,
    val agentStatus: String? = null,
    val agentSteps: List<String> = emptyList(),
    val modelPackages: List<ModelPackageUi> = emptyList(),
    val loadingCatalog: Boolean = false,
)

internal object AssistantUiMapper {
    /** How long a suggestion can be approved. The view model builds its approvals with this window, so the two cannot disagree. */
    const val PROPOSAL_WINDOW_SECONDS = 120

    fun map(f: AssistantFacts, nowMillis: Long): AssistantUiState {
        val findings = f.findings?.resolved.orEmpty().map(::finding)
        return AssistantUiState(
            model = f.model?.let { model(it, f.weightsReady) },
            installing = f.installing,
            installProgress = f.installProgress,
            canAttachEvidence = f.canAttachEvidence,
            evidence = f.evidencePreview?.let { EvidenceUi(AssistantEvidenceText.previewSummary(it), attached = true) },
            // Installing keeps the view model busy too, but only the download should look busy then, not Send.
            busy = f.busy && !f.installing,
            reply = reply(f),
            findings = findings,
            proposals = f.proposals.mapNotNull { proposal(it, nowMillis) },
            actionResult = f.actionResult,
            error = f.error,
            modelPackages = f.modelPackages,
            loadingCatalog = f.loadingCatalog,
            agentStatus = f.agentStatus,
            agentSteps = f.agentSteps,
        )
    }

    fun model(m: ModelFacts, weightsReady: Boolean): ModelUi {
        val mib = 1024L * 1024
        return ModelUi(
            name = m.name,
            version = m.version,
            source = if (m.onDevice) ModelSource.OnDevice else ModelSource.Endpoint,
            license = m.license?.takeIf { it.isNotBlank() } ?: if (m.onDevice) "Not declared by the package" else "Set by the provider",
            downloadMiB = if (m.onDevice) m.sizeBytes?.let { (it + mib - 1) / mib } else null,
            minRamMiB = if (m.onDevice) m.minRamMiB else null,
            weightsReady = m.onDevice && weightsReady,
            dataPolicy = if (m.onDevice) null else dataPolicy(m),
            needsUrl = !m.onDevice && m.needsUrl,
            token = if (m.onDevice) TokenRequirement.None else when (m.auth) {
                "required-bearer" -> TokenRequirement.Required
                "optional-bearer" -> TokenRequirement.Optional
                else -> TokenRequirement.None
            },
        )
    }

    /** The data policy the endpoint package declares, in one paragraph: who runs it, what happens to prompts, and its terms. */
    fun dataPolicy(m: ModelFacts): String {
        val who = m.operator?.takeIf { it.isNotBlank() }?.let { "Run by $it. " } ?: "The package does not name who runs it. "
        val prompts = when (m.promptHandling) {
            "not-retained" -> "Prompts are not retained."
            "logged" -> "Prompts are logged by the provider."
            "may-train" -> "Prompts may be used to train models."
            else -> "The provider does not say how prompts are handled."
        }
        val terms = m.terms?.takeIf { it.isNotBlank() }?.let { " Terms: $it" }.orEmpty()
        return who + prompts + terms
    }

    private fun finding(f: FindingFacts) = FindingUi(
        confidence = "${f.confidence} confidence",
        claim = f.claim,
        evidence = AssistantEvidenceText.lines(f.section, f.index, f.evidence),
        limitation = f.limitation,
    )

    /** Seconds left of the approval window, counted up so the last second still reads 1. Null once it has run out: it can no longer be approved. */
    fun proposal(p: ProposalFacts, nowMillis: Long): ActionProposalUi? {
        val remainingMillis = p.expiresAtMillis - nowMillis
        if (remainingMillis <= 0) return null
        val seconds = ((remainingMillis + 999) / 1000).toInt().coerceIn(1, PROPOSAL_WINDOW_SECONDS)
        return ActionProposalUi(p.id, p.description, seconds, PROPOSAL_WINDOW_SECONDS)
    }

    /**
     * The reply as the screen shows it. A plain prompt shows what the model said. For findings and actions the reply is JSON that was
     * checked and turned into the lists below, so it is introduced in words; the model's own text is kept only when nothing usable came
     * out of it, so the user can still see what it said.
     */
    fun reply(f: AssistantFacts): String? {
        val raw = f.reply ?: return null
        return when (f.request) {
            AssistantRequestKind.Prompt -> raw
            AssistantRequestKind.Findings -> {
                val usable = f.findings?.resolved?.size ?: 0
                val dropped = f.findings?.rejected ?: 0
                val head = if (usable > 0) {
                    "Findings below: $usable. Each cites a row of your exported recording; check it against that row, since the model's conclusion is not verified."
                } else "The reply contained no usable findings."
                val note = if (dropped > 0) " Dropped: $dropped (unknown rows, a missing limitation or malformed)." else ""
                if (usable > 0) head + note else "$head$note\n\nModel reply:\n$raw"
            }
            AssistantRequestKind.Agent -> "Local agent completed. Tool results came from Rifling's handlers; device-changing actions remain approval-gated.\n\n$raw"
            AssistantRequestKind.Actions -> {
                val head = if (f.actionsSuggested > 0) {
                    "Actions suggested: ${f.actionsSuggested}. Nothing runs unless you approve it."
                } else "The reply suggested no action you can approve."
                val note = if (f.actionsRejected > 0) " Dropped: ${f.actionsRejected} (not allowed, not a debuggable app on this device, or malformed)." else ""
                if (f.actionsSuggested > 0) head + note else "$head$note\n\nModel reply:\n$raw"
            }
        }
    }
}

/** Evidence rows and the evidence preview in words. Rows are the recording's own JSON, so keys are shown as they are, spaced out. */
internal object AssistantEvidenceText {
    private const val MAX_FIELDS = 8
    private const val MAX_VALUE = 160
    private const val MAX_PREVIEW = 240

    private val titles = mapOf(
        "process_samples" to "Process samples", "ui_events" to "UI events", "trace_events" to "Trace events",
        "static_symbols" to "Static symbols", "dex_files" to "DEX files", "native_libraries" to "Native libraries",
        "skipped_entries" to "Skipped entries", "mapping_candidates" to "Mapping candidates",
        "baseline_entries" to "Input APK entries", "baseline_security" to "Input APK security",
        "candidate_entries" to "Comparison APK entries", "candidate_security" to "Comparison APK security",
        "build_changes" to "Build changes", "build_security_changes" to "Build security changes",
        "profile_stacks" to "Profile stacks", "profile_hotspots" to "Profile hotspots", "site_profiles" to "Site profiles",
        "call_edges" to "Call edges", "behavior_groups" to "Behavior groups", "ui_associations" to "UI associations",
        "native_matches" to "Native matches", "timeline" to "Timeline", "timeline_unaligned" to "Unaligned trace events",
        "apk_artifacts" to "APK artifacts", "logcat" to "Log lines", "correlation_groups" to "Correlation groups",
        "bookmarks" to "Bookmarks", "dex_classes" to "DEX classes", "native_needs" to "Native dependencies",
        "dex_methods" to "DEX methods", "dex_calls" to "DEX calls", "comparison_metrics" to "Comparison metrics",
        "comparison_coverage" to "Comparison coverage", "comparison_sites" to "Comparison sites",
        "comparison_hotspots" to "Comparison hotspots",
    )

    fun title(section: String): String = titles[section] ?: section.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /**
     * The lines under one finding: first where the row is (section and index, so it can be found in the export), then each field of the
     * row with its value. Long values are shortened and at most [MAX_FIELDS] fields are listed.
     */
    fun lines(section: String, index: Int, row: JsonElement): List<String> {
        val out = mutableListOf("${title(section)} ($section[$index])")
        when {
            row is JsonNull -> out += "The row is empty."
            row is JsonObject -> {
                val fields = row.entries.filter { it.value !is JsonNull }
                if (fields.isEmpty()) out += "The row has no values."
                fields.take(MAX_FIELDS).forEach { out += "${humanKey(it.key)}: ${value(it.value)}" }
                if (fields.size > MAX_FIELDS) out += "and ${fields.size - MAX_FIELDS} more fields"
            }
            row is JsonArray -> out += "${row.size} items"
            row is JsonPrimitive -> out += clip(oneLine(row.content), MAX_VALUE)
        }
        return out
    }

    /**
     * One line about the evidence that will go with the prompt: whose recording, how many rows and of what kind, and how much text. The
     * preview itself is bounded JSON; if it is not that shape it is shortened and shown as it is.
     */
    fun previewSummary(preview: String): String {
        val root = runCatching { Json.parseToJsonElement(preview) }.getOrNull() as? JsonObject ?: return clip(oneLine(preview), MAX_PREVIEW)
        val pkg = ((root["summary"] as? JsonObject)?.get("packageName") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val sections = (root["evidence"] as? JsonArray).orEmpty()
            .mapNotNull { ((it as? JsonObject)?.get("section") as? JsonPrimitive)?.takeIf { s -> s.isString }?.content }
        val kinds = sections.groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        val shown = kinds.take(3).joinToString(", ") { "${title(it.key)} ${it.value}" } + if (kinds.size > 3) " and ${kinds.size - 3} more kinds" else ""
        val what = "Exported recording" + (pkg?.let { " of $it" } ?: "") + when (sections.size) {
            0 -> " (summary only)"
            1 -> " and 1 evidence row ($shown)"
            else -> " and ${sections.size} evidence rows ($shown)"
        }
        return clip("$what; ${preview.length} characters go with the prompt.", MAX_PREVIEW)
    }

    private fun humanKey(key: String): String =
        key.replace(Regex("([a-z0-9])([A-Z])"), "\$1 \$2").replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }

    private fun value(v: JsonElement): String = clip(
        when (v) {
            is JsonNull -> ""
            is JsonPrimitive -> oneLine(v.content)
            is JsonArray ->
                if (v.size <= 5 && v.all { it is JsonPrimitive && it !is JsonNull }) v.joinToString(", ") { oneLine((it as JsonPrimitive).content) }
                else "${v.size} items"
            is JsonObject -> {
                val scalars = v.entries.filter { it.value is JsonPrimitive && it.value !is JsonNull }
                if (scalars.isEmpty()) "${v.size} fields" else scalars.take(6).joinToString(", ") { "${it.key}=${oneLine((it.value as JsonPrimitive).content)}" }
            }
        },
        MAX_VALUE,
    )

    private fun oneLine(text: String) = text.replace(Regex("\\s+"), " ").trim()

    private fun clip(text: String, max: Int) = if (text.length <= max) text else text.take(max - 1) + "…"
}

/** What the user is told when a step of the assistant fails. The causes come from the exception where it says; never a token or an address. */
internal object AssistantFailureText {
    const val STORE_MISSING = "Azphalt Store is not installed on this device. Install it to download model packages."
    const val EXPIRED = "A suggestion expired before you approved it. Nothing was run."
    const val REFUSED = "That suggestion expired or no longer matches. Nothing was run."
    const val GONE = "That suggestion is no longer available. Nothing was run."
    const val BUSY = "Wait for the current step to finish first."
    const val NO_EVIDENCE = "No eligible exported diagnostic summary. Stop and export a recording first, then attach it here."

    private const val ACQUIRE_TAIL = "Select a signed LFM3-1.7B Uncensored model asset or direct-chat package; paid and sandbox-only packages are not supported."
    private val unhelpful = setOf("Failed requirement.", "Required value was null.", "Check failed.")

    /** The package was refused: the reader's own reason when it gave one. */
    fun acquire(e: Throwable): String {
        val message = e.message?.trim().orEmpty()
        val reason = message.takeIf { (e is IllegalArgumentException || e is IllegalStateException) && it.isNotEmpty() && it !in unhelpful && it.length <= 160 }
        return if (reason != null) "Package rejected: ${reason.trimEnd('.')}. $ACQUIRE_TAIL" else "Package rejected or unsupported. $ACQUIRE_TAIL"
    }

    /** Why the weights did not install, by the check that failed: RAM, storage, the download itself, or the signed checksum. */
    fun install(e: Throwable, sizeMiB: Long?, minRamMiB: Long?): String {
        val message = e.message.orEmpty()
        val storage = "There is not enough free storage for the download" + (sizeMiB?.let { " (about $it MiB)" } ?: "") + ". Free some space and try again."
        return when {
            message == "Insufficient device RAM" ->
                "This device does not have enough RAM for this model" + (minRamMiB?.let { " (it needs at least $it MiB)" } ?: "") + ". Nothing was downloaded."
            message == "Insufficient storage" -> storage
            e is IOException && Regex("no space left|enospc", RegexOption.IGNORE_CASE).containsMatchIn(message) -> storage
            e is IOException -> "The download failed: the model server could not be reached, the connection dropped or the secure connection failed. Check the network and try again."
            message == "Invalid GGUF" -> "The downloaded file is not a valid model file. It was deleted."
            e is IllegalArgumentException ->
                "The download was refused or did not match the signed size and checksum, so it was discarded. Try again; if it keeps failing the package may be out of date."
            else -> "Local model installation failed: check storage, network and signed checksum."
        }
    }

    /** Why a prompt, findings or actions request failed. */
    fun send(e: Throwable, local: Boolean): String {
        val message = e.message.orEmpty()
        return if (local) when {
            message == "Insufficient device RAM" -> "This device does not have enough RAM to run the model."
            message == "Local inference timed out" -> "Local inference did not finish within 5 minutes and was stopped."
            message.startsWith("The device is ") -> message
            message == "Local inference is not available on this ABI" -> "On-device inference is not available on this device's processor."
            message == "Install verified weights first" -> "Install the verified model weights first."
            else -> "Local inference failed. Check model compatibility, context size and device memory."
        } else when {
            message == "Model endpoint rejected request" -> "The endpoint rejected the request. Check the address and the access token."
            e is IOException -> "Could not reach the endpoint. Check the network and the address."
            message == "Model reply exceeds limit" || message == "No bounded text reply" ->
                "The endpoint's reply was empty, too large or not in the expected format."
            else -> "Model request failed. Check the selected endpoint and credentials."
        }
    }

    /** Why the evidence could not be attached. */
    fun preview(e: Throwable): String =
        if (e is IllegalStateException && e.message?.startsWith("Export a stopped") == true) NO_EVIDENCE
        else "The exported summary could not be prepared. It may be too large; export a smaller recording or send the prompt without it."
}
