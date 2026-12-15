import androidx.compose.runtime.Composable
import com.azzahid.jezail.ui.components.RiflingShell
import com.azzahid.jezail.ui.model.*
import com.azzahid.jezail.ui.screens.record.RecordActions
import com.azzahid.jezail.ui.screens.record.RecordScreen

private val noRecord = RecordActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})

@Composable fun RecordCase(state: RecordUiState, message: UiMessage? = null, tab: com.azzahid.jezail.ui.screens.record.RecordTab? = null) {
    RiflingShell(Destination.Record, {}, listOf(StatusChip("Root", true)), message) { RecordScreen(state, noRecord, initialTab = tab) }
}

private val apps = listOf(
    AppRowUi("com.hereliesaz.wifihaqueur", "Wifi Haqueur", BuildKindUi.Debuggable, true),
    AppRowUi("dev.a0.android.app", "a0.dev", BuildKindUi.Ordinary, false),
    AppRowUi("com.android.theme.font.accuratist", "Accuratist", BuildKindUi.Ordinary, false),
    AppRowUi("com.example.shop", "Example Shop", BuildKindUi.Profileable, true),
)

private val idle = RecordUiState(
    RecordPhase.Idle, apps, false, "com.hereliesaz.wifihaqueur",
    RecordOptionsUi(logcat = false, uiEvents = false, accessibilityConnected = false, rootGranted = true, selectedIsDebuggable = true),
    null, emptyList(), emptyList(), null, emptyList(),
)

fun recordPreviews() {
    renderPng("record-idle", height = 1900) { RecordCase(idle) }
    renderPng("record-idle-none", height = 1300) { RecordCase(idle.copy(selectedPackage = null)) }
    val rec = RecordingUi("Wifi Haqueur", "com.hereliesaz.wifihaqueur", 137, 600, listOf("PID 4121 · com.hereliesaz.wifihaqueur · 812 MiB virtual", "PID 4188 · :service · 96 MiB virtual"), listOf("opened scan screen", "started scan"), 32)
    renderPng("record-recording", height = 1500) { RecordCase(idle.copy(phase = RecordPhase.Recording, recording = rec)) }
    val sources = listOf(
        ImportSourceUi("apk", "Build", "Baseline APK", "Import the authorised build APK for static analysis.", ImportStatus.Loaded("SHA-256 7ae15b26… · 3 DEX files")),
        ImportSourceUi("mapping", "Build", "Build mapping", "R8 or ProGuard mapping for the baseline.", ImportStatus.Empty),
        ImportSourceUi("candidate", "Build", "Candidate APK to compare", "Compare a second build against the baseline.", ImportStatus.Empty, blockedReason = "Add the baseline APK first."),
        ImportSourceUi("profile", "Runtime", "CPU profile", "Simpleperf folded or Perfetto CSV.", ImportStatus.Failed("profile.csv: not a folded profile or Perfetto CSV")),
        ImportSourceUi("trace", "Runtime", "Cooperating app trace", "A trace written by an instrumented build.", ImportStatus.Working),
    )
    val evidence = listOf(
        EvidenceSectionUi("static", "Static inventory", "3 DEX files, 14 native libraries, 212 permissions declared", listOf("classes.dex  4,102 classes", "lib/arm64-v8a/libcrypto.so  exports 1,842")),
        EvidenceSectionUi("profile", "CPU profile", "12 hotspots", listOf("41%  libssl.so::ssl3_read_bytes")),
    )
    renderPng("record-review", height = 2700) { RecordCase(idle.copy(phase = RecordPhase.Stopped, sources = sources, evidence = evidence)) }
    renderPng("record-history", height = 1100) {
        RecordCase(idle.copy(history = listOf(HistoryEntryUi("h1", "com.hereliesaz.wifihaqueur", "2026-12-14 21:07", "212 KiB", "abcdef012345"), HistoryEntryUi("h2", "com.example.shop", "2026-12-13 09:40", "198 KiB", "0123456789ab"))), tab = com.azzahid.jezail.ui.screens.record.RecordTab.History)
    }
}
