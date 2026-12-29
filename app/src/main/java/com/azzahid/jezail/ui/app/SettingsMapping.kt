package com.azzahid.jezail.ui.app

import com.azzahid.jezail.core.data.ArchiveRetentionInput
import com.azzahid.jezail.ui.model.PermissionGrant
import com.azzahid.jezail.ui.model.PermissionUi
import com.azzahid.jezail.ui.model.UiMessage

/** One runtime permission as Android reports it now. [id] is the manifest permission name. */
data class PermissionFact(val id: String, val name: String, val granted: Boolean)

/**
 * What this session has asked of Android, which Android does not remember for us: a request in flight, and the permissions it will no
 * longer show a dialog for. Android reveals a permanent denial only indirectly: after a refused request, "show rationale" is false.
 * (Before any request it is false too, so it is only read right after a refusal.)
 */
data class PermissionProgress(
    /** The request now on screen, if any. */
    val requesting: String? = null,
    val permanentlyDenied: Set<String> = emptySet(),
) {
    fun requested(id: String): PermissionProgress = copy(requesting = id, permanentlyDenied = permanentlyDenied - id)

    /** The answer to [requesting]. [canAskAgain] is Android's "show rationale" read right after a refusal. */
    fun answered(granted: Boolean, canAskAgain: Boolean): PermissionProgress {
        val id = requesting ?: return this
        return copy(
            requesting = null,
            permanentlyDenied = if (!granted && !canAskAgain) permanentlyDenied + id else permanentlyDenied - id,
        )
    }

    /** Facts re-read from Android: anything now granted, whoever granted it, is no longer pending or denied. */
    fun reconciled(facts: List<PermissionFact>): PermissionProgress {
        val granted = facts.filter { it.granted }.map { it.id }.toSet()
        return copy(
            requesting = requesting?.takeUnless { it in granted },
            permanentlyDenied = permanentlyDenied - granted,
        )
    }
}

/** The permissions the user sees, with the reason for each in plain words. Runtime permissions exist only on API 33 and later. */
fun permissionRows(facts: List<PermissionFact>, progress: PermissionProgress): List<PermissionUi> = facts.map { fact ->
    PermissionUi(
        id = fact.id,
        name = fact.name,
        why = permissionWhy(fact.id),
        grant = when {
            fact.granted -> PermissionGrant.Granted
            progress.requesting == fact.id -> PermissionGrant.Requested
            fact.id in progress.permanentlyDenied -> PermissionGrant.PermanentlyDenied
            else -> PermissionGrant.NotGranted
        },
    )
}

internal const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
internal const val PHONE_STATE = "android.permission.READ_PHONE_STATE"

/** What stops working without it, honestly: the phone-state permission serves the REST API only. */
fun permissionWhy(id: String): String = when (id) {
    NOTIFICATIONS ->
        "Shows the bridge and recording notifications. Without it a recording is refused, and Android may hide the bridge's notification."
    PHONE_STATE ->
        "Lets the device API report cellular details such as carrier and network type. Nothing on these screens uses it; leave it off if you do not need that."
    else -> "Requested by this app."
}

/** Why a retention limit was refused, or the confirmation. Mirrors [ArchiveRetentionInput]: the recorder re-validates and audits. */
object RetentionText {
    fun keepSaved(count: Int): String =
        if (count == 0) "Saved. No exported recordings are kept." else "Saved. The newest $count exported recordings are kept."

    fun daysSaved(days: Int): String =
        if (days == 0) "Saved. Recordings no longer expire by age." else "Saved. Recordings older than $days days are deleted."

    val keepRefused = "Enter a whole number from 0 to ${ArchiveRetentionInput.MAX}."
    val daysRefused = "Enter a whole number from 0 to ${ArchiveRetentionInput.MAX_DAYS}."
    fun totalMiBSaved(mib: Int): String = "Saved. The archive is capped at $mib MiB; oldest sessions are removed first."
    val totalMiBRefused = "Enter a whole number from ${ArchiveRetentionInput.MIN_TOTAL_MIB} to ${ArchiveRetentionInput.MAX_TOTAL_MIB} MiB."

    fun toleranceSaved(percent: Int): String = "Saved. Future comparisons flag a metric once it differs by more than $percent%."
    val toleranceRefused = "Enter a whole number from 0 to ${com.azzahid.jezail.core.data.ComparisonToleranceInput.MAX_PERCENT}."
}

/** The version line for About. Blank or missing becomes "unknown" rather than an empty row. */
fun versionLabel(versionName: String?): String = versionName?.trim().orEmpty().ifEmpty { "unknown" }

/** What the Settings screen's notice slot can do. */
class SettingsMessageActions(val request: (id: String) -> Unit, val openAppSettings: () -> Unit)

/**
 * The one message Settings shows, or null. A [transient] one (a copy, a saved limit, a refused value) wins while it lasts. Otherwise, when
 * notifications are off, say what that costs and offer the one step that fixes it: the dialog, or the app's settings once Android has
 * stopped asking. A request already on screen needs no message.
 */
fun settingsMessage(
    permissions: List<PermissionUi>,
    runtimePermissions: Boolean,
    actions: SettingsMessageActions,
    transient: UiMessage? = null,
): UiMessage? {
    if (transient != null) return transient
    if (!runtimePermissions) return null
    val notifications = permissions.firstOrNull { it.id == NOTIFICATIONS } ?: return null
    return when (notifications.grant) {
        PermissionGrant.NotGranted -> UiMessage(
            UiMessage.Kind.Attention,
            "Notifications are off. A recording cannot start without them.",
            UiMessage.Action("Allow") { actions.request(notifications.id) },
        )
        PermissionGrant.PermanentlyDenied -> UiMessage(
            UiMessage.Kind.Attention,
            "Notifications are off, and Android will not ask again. A recording cannot start without them.",
            UiMessage.Action("Open app settings", actions.openAppSettings),
        )
        PermissionGrant.Granted, PermissionGrant.Requested -> null
    }
}
