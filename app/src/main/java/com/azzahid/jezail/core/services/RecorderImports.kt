package com.azzahid.jezail.core.services

/**
 * The kinds of evidence that can be added to a stopped recording. Each import names its kind, so a failure can say which source it
 * was and the screen can show it on that source's row. Plain values, so they are usable without Android.
 */
enum class ImportKind { BUILD_APK, MAPPING, COMPARISON_APK, INSTALLED_APK_SET, CPU_PROFILE, TRACE, SCENARIO, ALLOCATION_EVIDENCE, CONTENTION_EVIDENCE, ANR_EVIDENCE }

/**
 * Why the last import failed: which kind, and the reader's own message when it gave one (`null` when the exception had none). The text
 * is a reader's fixed wording such as "Trace target differs from selected app", never document content.
 */
data class ImportFailure(val kind: ImportKind, val detail: String?)

/** The recorder's own user-facing messages, named so the screen can recognise them and offer the matching action. */
internal object RecorderMessages {
    const val NOT_INSTALLED = "Target is no longer an installed app."
    const val NOTIFICATIONS = "Enable recording notifications before recording."
    const val PREREQUISITES_CHANGED = "Recording prerequisites changed before startup."
    const val FOREGROUND_FAILED = "Could not start foreground recording."
    const val APPS_FAILED = "Could not load installed apps."
    const val ACCESSIBILITY_LOST = "Recording stopped: accessibility disconnected."
}
