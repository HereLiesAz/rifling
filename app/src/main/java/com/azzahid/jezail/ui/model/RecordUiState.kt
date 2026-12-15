package com.azzahid.jezail.ui.model

/**
 * What a build allows the recorder to capture, in plain language. [explains] is shown wherever the kind is shown, so the jargon is
 * never left unexplained.
 */
enum class BuildKindUi(val short: String, val explains: String) {
    Debuggable("Debuggable", "Process accounting. UI events and logcat can be recorded."),
    Profileable("Profileable release", "Process accounting. Logcat only on rooted devices; no UI events."),
    Ordinary("Release", "Process accounting only."),
    Unknown("Unknown build", "The build could not be read. Refresh the list or pick another app."),
}

data class AppRowUi(val packageName: String, val label: String, val buildKind: BuildKindUi, val running: Boolean)

enum class AppFilter(val label: String) { All("All"), Debuggable("Debuggable"), Running("Running") }

/** The recorder's life cycle as the user sees it. */
enum class RecordPhase {
    /** Reading the checkpoint left by an earlier run. */
    Restoring,
    RestoreFailed,

    /** Nothing recorded: choose an app and record. */
    Idle,
    Starting,
    Recording,

    /** Stopped, not exported: evidence can still be imported and reviewed. */
    Stopped,
    Exporting,
    Exported,
}

/** The two opt-in captures. [uiAvailable] is false unless the chosen app is debuggable and accessibility is connected. */
data class RecordOptionsUi(
    val logcat: Boolean,
    val uiEvents: Boolean,
    val accessibilityConnected: Boolean,
    val rootGranted: Boolean,
    val selectedIsDebuggable: Boolean,
)

data class RecordingUi(
    val label: String,
    val packageName: String,
    val samples: Int,
    /** The recorder stops itself at this many samples (one per second). */
    val maxSamples: Int,
    val processes: List<String>,
    val bookmarks: List<String>,
    val bookmarkLimit: Int,
)

sealed interface ImportStatus {
    data object Empty : ImportStatus
    data object Working : ImportStatus
    data class Loaded(val summary: String) : ImportStatus
    data class Failed(val reason: String) : ImportStatus
}

/** One thing that can be added to a recording (an APK, a mapping, a trace). [blockedReason] is printed and the row stays pressable. */
data class ImportSourceUi(
    val id: String,
    val group: String,
    val title: String,
    val hint: String,
    val status: ImportStatus,
    val blockedReason: String? = null,
)

/** A block of analysed evidence. The adapter builds these from the session; the screen only lays them out. */
data class EvidenceSectionUi(val id: String, val title: String, val summary: String, val lines: List<String>)

data class HistoryEntryUi(val id: String, val label: String, val whenText: String, val sizeText: String, val shortHash: String)

data class RecordUiState(
    val phase: RecordPhase,
    val apps: List<AppRowUi>,
    val appsLoading: Boolean,
    val selectedPackage: String?,
    val options: RecordOptionsUi,
    val recording: RecordingUi?,
    val sources: List<ImportSourceUi>,
    val evidence: List<EvidenceSectionUi>,
    /** The name the recording will export under, shown after export. */
    val exportedName: String?,
    val history: List<HistoryEntryUi>,
)
