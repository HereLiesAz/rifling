package com.azzahid.jezail.core.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.security.MessageDigest
import java.util.UUID

/**
 * The only operations an assistant may ever propose. Each is narrow, local and bound to one package; there is no
 * shell, no arbitrary filesystem access, network or setting changes. The approved patch-workspace handoff may copy the selected APK into private scratch storage, but never modifies or installs the original.
 */
internal sealed class ApprovedAction {
    abstract val packageName: String

    /** Exactly what the operator is shown and approves; the fingerprint is computed from the fields, not this text. */
    abstract fun describe(): String

    /** Stable, canonical form used for the fingerprint. */
    abstract fun canonical(): String

    data class StartRecording(
        override val packageName: String,
        val captureUi: Boolean = false,
        val captureLogcat: Boolean = false,
    ) : ApprovedAction() {
        override fun describe() = "Start a recording of $packageName" +
            (if (captureUi) " with UI events" else "") + (if (captureLogcat) " and its log lines" else "")

        override fun canonical() = "start_recording|$packageName|$captureUi|$captureLogcat"
    }

    data class AnalyzeInstalledApks(override val packageName: String) : ApprovedAction() {
        override fun describe() = "Analyze the installed APKs of $packageName"
        override fun canonical() = "analyze_installed_apks|$packageName"
    }

    data class OpenPatchWorkspace(
        override val packageName: String,
        val capabilityId: String,
        val capabilityTitle: String,
    ) : ApprovedAction() {
        override fun describe() = "Copy and inspect the installed APK set for $packageName in Rifling private Patch workspace to configure $capabilityTitle (requires root); no patch is applied."
        override fun canonical() = "open_patch_workspace|$packageName|$capabilityId"
    }

    fun fingerprint(): String =
        MessageDigest.getInstance("SHA-256").digest(canonical().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** Outcome of reading model-proposed actions: the proposals that passed every check and a count of the rest. */
internal data class ProposalResult(val actions: List<ApprovedAction>, val rejected: Int)

/**
 * Reads model output as a *suggestion only*. Nothing returned here can run: execution needs an explicit operator
 * approval minted by [ActionApprovals]. A proposal must use an allowlisted type with exact fields and name an
 * owned test target (the caller supplies those packages, normally installed debuggable apps).
 */
internal object ActionProposals {
    const val MAX_ACTIONS = 3
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    fun parse(text: String, ownedTargets: Set<String>): ProposalResult {
        val root = try { Json.parseToJsonElement(text.trim()) } catch (_: Exception) { return ProposalResult(emptyList(), 0) }
        if (root !is JsonObject || root.keys != setOf("actions")) return ProposalResult(emptyList(), 0)
        val array = root["actions"] as? JsonArray ?: return ProposalResult(emptyList(), 0)
        val accepted = mutableListOf<ApprovedAction>()
        var rejected = (array.size - MAX_ACTIONS).coerceAtLeast(0)
        array.take(MAX_ACTIONS).forEach { element ->
            val action = action(element, ownedTargets)
            if (action == null || action in accepted) rejected++ else accepted += action
        }
        return ProposalResult(accepted, rejected)
    }

    private fun action(element: JsonElement, owned: Set<String>): ApprovedAction? {
        val o = element as? JsonObject ?: return null
        fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun flag(key: String): Boolean? = (o[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
        val pkg = text("package")?.takeIf { it.length <= 255 && packagePattern.matches(it) && it in owned } ?: return null
        return when (text("type")) {
            "start_recording" -> {
                if (o.keys != setOf("type", "package", "ui", "logcat")) return null
                ApprovedAction.StartRecording(pkg, flag("ui") ?: return null, flag("logcat") ?: return null)
            }
            "analyze_installed_apks" -> {
                if (o.keys != setOf("type", "package")) return null
                ApprovedAction.AnalyzeInstalledApks(pkg)
            }
            else -> null
        }
    }
}

/**
 * Holds proposals until the operator approves exactly what was displayed. Approval is one-shot, expires, and is
 * bound to the action's fingerprint: a different action, a replayed id, an expired id or an unknown id yields nothing.
 * Model output never reaches this class except as a proposal the operator then sees and confirms.
 */
internal class ActionApprovals(
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = 120_000L,
) {
    data class Pending(val id: String, val action: ApprovedAction, val expiresAtMillis: Long)

    private val pending = LinkedHashMap<String, Pending>()

    @Synchronized
    fun propose(action: ApprovedAction): Pending {
        dropExpired()
        while (pending.size >= MAX_PENDING) pending.remove(pending.keys.first())
        return Pending(UUID.randomUUID().toString(), action, clock() + ttlMillis).also { pending[it.id] = it }
    }

    /** The approved action, or null. Any non-null result consumes the proposal; a mismatch also discards it. */
    @Synchronized
    fun approve(id: String, shownFingerprint: String): ApprovedAction? {
        dropExpired()
        val p = pending.remove(id) ?: return null
        return p.action.takeIf { MessageDigest.isEqual(it.fingerprint().toByteArray(), shownFingerprint.toByteArray()) }
    }

    @Synchronized
    fun reject(id: String) {
        pending.remove(id)
    }

    @Synchronized
    fun pendingCount(): Int {
        dropExpired()
        return pending.size
    }

    private fun dropExpired() {
        val now = clock()
        pending.values.removeAll { it.expiresAtMillis <= now }
    }

    companion object {
        const val MAX_PENDING = 8
    }
}
