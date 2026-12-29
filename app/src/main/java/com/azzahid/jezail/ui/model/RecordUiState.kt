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

/** Whether the Frida injector, which call capture runs on the device, is installed and verified. */
enum class InjectorUi { Unknown, Missing, Installing, Ready }

/** Call capture for the next recording. [problem] is why the chosen targets cannot be used, or null. */
data class CallOptionsUi(
    val on: Boolean = false,
    val injector: InjectorUi = InjectorUi.Unknown,
    /** Java classes or class!method names, comma separated, as the user typed them. */
    val targets: String = "",
    val network: Boolean = true,
    val problem: String? = null,
    /** While the injector installs: the step ("Downloading") and how far the whole install has got, 0 to 1. */
    val installStage: String? = null,
    val installProgress: Float? = null,
)

/** The three opt-in captures. [uiAvailable] is false unless the chosen app is debuggable and accessibility is connected. */
data class RecordOptionsUi(
    val logcat: Boolean,
    val uiEvents: Boolean,
    val accessibilityConnected: Boolean,
    val rootGranted: Boolean,
    val selectedIsDebuggable: Boolean,
    val calls: CallOptionsUi = CallOptionsUi(),
    val simpleperf: Boolean = false,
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
    /** The UI events so far: a count line, then the latest first. Empty when UI events are not being recorded. */
    val uiEvents: List<String> = emptyList(),
    /** The latest samples, newest first, with the process IDs that appeared or went. */
    val recent: List<String> = emptyList(),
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

/** One row of a list the screen filters. [haystack] is what the query is matched against; [detail] is shown under the row when it is chosen. */
data class FilterRowUi(val text: String, val haystack: String = text, val detail: List<String> = emptyList())

/**
 * A list with a filter field. The adapter ships up to a few thousand rows (the readers' own limits); the screen filters them and shows
 * [shown] at a time, saying how many matched. [moreInExport] counts rows that were not shipped at all.
 */
data class FilterListUi(val label: String, val rows: List<FilterRowUi>, val shown: Int, val moreInExport: Int = 0)

/** One native function range retained from a build: [start] and [size] are ELF virtual addresses. Size 0 matches its start only. */
data class NativeRangeUi(val library: String, val name: String, val start: Long, val size: Long)

/** What the offline native lookup needs: the library entries and the retained function ranges in them. */
data class NativeLookupUi(val libraries: List<String>, val ranges: List<NativeRangeUi>, val inventoryIncomplete: Boolean)

/** The form that records which build a CPU profile came from. [current] is the claim now held (empty when none). */
data class BuildClaimUi(val current: String)

/** Labels for a block of lines the user opens and closes (the flame-graph outline); the lines are hidden until shown. */
data class RevealUi(val showLabel: String, val hideLabel: String)

/**
 * A block of analysed evidence. The adapter builds these from the session; the screen only lays them out. The optional parts add what
 * a block can do: filter a [list], look up a native [lookup], record a build [claim], hide its lines behind a [reveal] toggle, or
 * offer to clear what it shows ([clearLabel], the comparison). A block with none of them is just its [lines].
 */
data class EvidenceSectionUi(
    val id: String,
    val title: String,
    val summary: String,
    val lines: List<String>,
    val list: FilterListUi? = null,
    val lookup: NativeLookupUi? = null,
    val claim: BuildClaimUi? = null,
    val reveal: RevealUi? = null,
    val clearLabel: String? = null,
    /** A bounded flame-graph tree to draw alongside [lines], behind the same [reveal]; null where there is none. */
    val flameGraph: com.azzahid.jezail.core.data.models.FlameNode? = null,
)

/** Whether the recording is safely on disk. */
enum class CheckpointUi { None, Saving, Saved, Failed }

data class HistoryEntryUi(
    val id: String, val label: String, val whenText: String, val sizeText: String, val shortHash: String,
    val packageName: String = "", val isBaseline: Boolean = false, val exported: Boolean = true,
)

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
    val checkpoint: CheckpointUi = CheckpointUi.None,
)
