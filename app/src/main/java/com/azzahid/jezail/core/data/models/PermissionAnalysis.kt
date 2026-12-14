package com.azzahid.jezail.core.data.models

/** One declared permission that Android documents as a runtime ("dangerous") permission. */
data class RuntimePermission(val name: String, val group: String)

/**
 * Declared permissions grouped by what Rifling can say about them. [unclassified] holds every other declared
 * name: normal, signature, privileged, custom or newer than the bundled list. It is not assumed harmless.
 * Declared is not granted, and a declaration is not evidence the app uses the capability.
 */
data class PermissionAnalysis(
    val declared: Int,
    val runtime: List<RuntimePermission>,
    val unclassified: List<String>,
    val basis: String,
)

object PermissionAnalyzer {

    const val BASIS = "Runtime permissions as documented for Android API 36 and bundled with Rifling; " +
        "unlisted permissions are unclassified, not assumed normal. Declared, not granted."

    private const val P = "android.permission."

    private val groups: Map<String, List<String>> = mapOf(
        "calendar" to listOf("READ_CALENDAR", "WRITE_CALENDAR"),
        "call log" to listOf("READ_CALL_LOG", "WRITE_CALL_LOG", "PROCESS_OUTGOING_CALLS"),
        "camera" to listOf("CAMERA"),
        "contacts" to listOf("READ_CONTACTS", "WRITE_CONTACTS", "GET_ACCOUNTS"),
        "location" to listOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION"),
        "microphone" to listOf("RECORD_AUDIO"),
        "nearby devices" to listOf("BLUETOOTH_ADVERTISE", "BLUETOOTH_CONNECT", "BLUETOOTH_SCAN", "NEARBY_WIFI_DEVICES", "UWB_RANGING"),
        "notifications" to listOf("POST_NOTIFICATIONS"),
        "phone" to listOf("READ_PHONE_STATE", "READ_PHONE_NUMBERS", "CALL_PHONE", "ANSWER_PHONE_CALLS", "USE_SIP", "ACCEPT_HANDOVER"),
        "sensors" to listOf("BODY_SENSORS", "BODY_SENSORS_BACKGROUND", "ACTIVITY_RECOGNITION"),
        "sms" to listOf("SEND_SMS", "RECEIVE_SMS", "READ_SMS", "RECEIVE_WAP_PUSH", "RECEIVE_MMS"),
        "storage and media" to listOf(
            "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "ACCESS_MEDIA_LOCATION",
            "READ_MEDIA_AUDIO", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_VISUAL_USER_SELECTED"
        ),
    )

    private val runtimeByName: Map<String, String> = buildMap {
        groups.forEach { (group, names) -> names.forEach { put(P + it, group) } }
        put("com.android.voicemail.permission.ADD_VOICEMAIL", "phone")
    }

    /** Null when the artifact's permission list is unknown (not the same as an empty list). */
    fun analyze(metadata: BuildSecurityMetadata?): PermissionAnalysis? {
        val permissions = metadata?.requestedPermissions ?: return null
        val runtime = permissions.mapNotNull { name -> runtimeByName[name]?.let { RuntimePermission(name, it) } }
            .sortedWith(compareBy({ it.group }, { it.name }))
        val rest = permissions.filter { it !in runtimeByName }.sorted()
        return PermissionAnalysis(permissions.size, runtime, rest, BASIS)
    }
}
