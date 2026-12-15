package com.azzahid.jezail.ui.app.record

import com.azzahid.jezail.core.services.ImportFailure
import com.azzahid.jezail.core.services.RecorderMessages
import com.azzahid.jezail.ui.model.UiMessage

/** The one thing a notice can offer to do. The Android adapter turns each into a real action. */
enum class NoticeAction(val label: String) {
    OpenNotificationSettings("Open notification settings"),
    OpenAccessibilitySettings("Open accessibility settings"),
    RefreshApps("Refresh apps"),
    RetryCheckpoint("Retry saving"),
    ExportAgain("Export again"),
}

/** A message for the shell's notice slot, before its action is bound to code. Plain data, so it can be compared and tested. */
data class RecordNotice(val kind: UiMessage.Kind, val text: String, val action: NoticeAction? = null)

/** The recorder's state that can produce a notice by itself. */
data class NoticeFacts(
    /** `recorder.message`: blank when there is none. */
    val message: String,
    val importing: Boolean,
    val importFailure: ImportFailure?,
    val exportFailed: Boolean,
    val exportError: String?,
    val checkpointFailed: Boolean,
    val saving: Boolean,
)

/**
 * Which message the Record screen's notice slot shows. Refusals and stop reasons from the recorder arrive as plain text; each is
 * given a severity and, where Android has a place to fix it, the action that opens it. Nothing is printed at the bottom of a list.
 */
object RecordNotices {

    /** The recorder's message as a notice. Known messages get their action; any other is shown as it is. */
    fun fromRecorderMessage(text: String): RecordNotice {
        val lower = text.lowercase()
        return when {
            text == RecorderMessages.NOTIFICATIONS || ("notification" in lower && lower.startsWith("recording stopped")) ->
                RecordNotice(UiMessage.Kind.Attention, text, NoticeAction.OpenNotificationSettings)
            "accessibility" in lower || "ui event" in lower || "ui observation" in lower ->
                RecordNotice(UiMessage.Kind.Attention, text, NoticeAction.OpenAccessibilitySettings)
            text == RecorderMessages.NOT_INSTALLED || text == RecorderMessages.APPS_FAILED ->
                RecordNotice(UiMessage.Kind.Problem, text, NoticeAction.RefreshApps)
            lower.startsWith("could not") || "changed" in lower || "no longer" in lower ->
                RecordNotice(UiMessage.Kind.Problem, text)
            else -> RecordNotice(UiMessage.Kind.Attention, text)
        }
    }

    /**
     * The message to show, or null. A [local] notice (the refusal of the tap just made) outranks the rest while it lasts. After it:
     * the recorder's own message, a failed import, a failed export, then a failed save. The last three are derived from state, so
     * they clear on their own when the thing they report is fixed.
     */
    fun pick(local: RecordNotice?, facts: NoticeFacts): RecordNotice? = when {
        local != null -> local
        facts.message.isNotBlank() -> fromRecorderMessage(facts.message)
        facts.importFailure != null && !facts.importing ->
            RecordNotice(UiMessage.Kind.Problem, RecordImportErrors.notice(facts.importFailure.kind, facts.importFailure.detail))
        facts.exportFailed ->
            RecordNotice(
                UiMessage.Kind.Problem,
                "Export failed. ${RecordImportErrors.tidy(facts.exportError) ?: "The file could not be written."} Choose another location or try again.",
                NoticeAction.ExportAgain,
            )
        facts.checkpointFailed && !facts.saving ->
            RecordNotice(
                UiMessage.Kind.Problem,
                "The recording could not be saved on this device. It is still here, but it would be lost if Rifling is closed.",
                NoticeAction.RetryCheckpoint,
            )
        else -> null
    }
}
