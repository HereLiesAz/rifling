import androidx.compose.runtime.Composable
import com.azzahid.jezail.ui.components.RiflingShell
import com.azzahid.jezail.ui.model.*
import com.azzahid.jezail.ui.screens.record.RecordActions
import com.azzahid.jezail.ui.screens.record.RecordScreen

private val noRecord = RecordActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})

@Composable fun RecordCase(state: RecordUiState, message: UiMessage? = null, tab: com.azzahid.jezail.ui.screens.record.RecordTab? = null, expand: Boolean = false) {
    RiflingShell(Destination.Record, {}, listOf(StatusChip("Root", true)), message) { RecordScreen(state, noRecord, initialTab = tab, expandEvidence = expand) }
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
    val callsOn = idle.copy(options = idle.options.copy(calls = CallOptionsUi(on = true, injector = InjectorUi.Missing, targets = "com.example.shop.Api!login")))
    renderPng("record-calls-missing", height = 2600) { RecordCase(callsOn) }
    renderPng("record-calls-ready", height = 2600) { RecordCase(callsOn.copy(options = callsOn.options.copy(calls = callsOn.options.calls.copy(injector = InjectorUi.Ready, problem = null)))) }
    val installing = callsOn.copy(options = callsOn.options.copy(calls = callsOn.options.calls.copy(injector = InjectorUi.Installing, installStage = "Downloading", installProgress = 0.42f)))
    renderPng("record-calls-installing", height = 2600) { RecordCase(installing) }
    renderPng("record-idle-none", height = 1300) { RecordCase(idle.copy(selectedPackage = null)) }
    val rec = RecordingUi("Wifi Haqueur", "com.hereliesaz.wifihaqueur", 137, 600, listOf("PID 4121 · com.hereliesaz.wifihaqueur · 812 MiB virtual", "PID 4188 · :service · 96 MiB virtual"), listOf("opened scan screen", "started scan"), 32,
        uiEvents = listOf("3 UI events", "41.2 s · click", "30.0 s · scroll", "4.1 s · window transition"),
        recent = listOf("2 min 17 s · process seen · query 8 ms", "2 min 16 s · process seen · query 7 ms · new PIDs 4188", "2 min 15 s · process seen · query 9 ms · PIDs gone 4170"),
    )
    renderPng("record-recording", height = 2100) { RecordCase(idle.copy(phase = RecordPhase.Recording, recording = rec)) }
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
    val rows = (1..30).map { FilterRowUi("Java method · com.example.a.b$it · classes.dex", haystack = "com.example.a.b$it") }
    val stackRows = listOf(
        FilterRowUi(
            "#4 · call stack · site 3 · 400 ms · failure", haystack = "#4 libssl",
            detail = listOf(
                "Profiler sample · 3 retained frames · innermost first",
                "#0 native · lib/arm64-v8a/libssl.so + ELF VA 0x1004",
                "  single retained candidate · 1 retained candidate",
                "  ssl3_read_bytes + 0x4",
                "#1 com.example.net.Client.read:112",
                "#2 com.example.Main.onClick:40",
                "Stack truncated · remaining frames unknown",
            ),
        ),
        FilterRowUi("#9 · java kotlin · site 1 · 900 ms · success", haystack = "#9", detail = listOf("Method entry · 1 retained frame · innermost first", "#0 a.b.c:12")),
    )
    val libssl = "lib/arm64-v8a/libssl.so"
    val tools = listOf(
        EvidenceSectionUi(
            "comparison", "Build comparison", "The archives differ: 2 of 3 tracked entries changed.",
            listOf("Comparison APK SHA-256 b3f1…", "Target SDK: 34 → 35", "Entries: 1 added · 0 removed · 1 changed · 0 unknown"),
            clearLabel = "Clear comparison",
        ),
        EvidenceSectionUi("symbols", "Names in the build", "212 names found. A name in the build is not proof that it is called.", emptyList(), list = FilterListUi("Filter static symbols", rows, shown = 12)),
        EvidenceSectionUi(
            "native", "Native lookup", "1 native library kept in the inventory",
            listOf("Addresses are ELF virtual addresses in the build, not live process addresses.", "$libssl · 3 functions with an address"),
            lookup = NativeLookupUi(listOf(libssl, "lib/x86_64/libssl.so"), listOf(NativeRangeUi(libssl, "ssl3_read_bytes", 0x1000, 16), NativeRangeUi(libssl, "alias", 0x1000, 16)), false),
        ),
        EvidenceSectionUi(
            "profile", "CPU profile", "2 distinct stacks · total event weight 100",
            listOf("Simpleperf folded profile. Which app and build it came from is not verified.", "SHA-256 7ae15b26…"),
            claim = BuildClaimUi(""),
        ),
        EvidenceSectionUi(
            "profile-flame", "Flame outline", "The heaviest frames as an outline.",
            listOf("all · 100 (100.0%)", "  main · 100 (100.0%)", "    work · 70 (70.0%)"),
            reveal = RevealUi("Show flame-graph outline", "Hide flame-graph outline"),
        ),
        EvidenceSectionUi(
            "trace-stacks", "Trace stack traces", "2 events carry stack traces. Choose one to see its frames.",
            listOf("Native and Flutter AOT locations are supplied ELF addresses, not live program counters."),
            list = FilterListUi("Find stack by event, site or frame", stackRows, shown = 12),
        ),
    )
    renderPng("record-review-tools", height = 4200) {
        RecordCase(idle.copy(phase = RecordPhase.Stopped, sources = emptyList(), evidence = tools, checkpoint = CheckpointUi.Saved), tab = com.azzahid.jezail.ui.screens.record.RecordTab.Review, expand = true)
    }
    renderPng("record-review", height = 2700) { RecordCase(idle.copy(phase = RecordPhase.Stopped, sources = sources, evidence = evidence)) }
    renderPng("record-history", height = 1100) {
        RecordCase(idle.copy(history = listOf(HistoryEntryUi("h1", "com.hereliesaz.wifihaqueur", "2026-12-14 21:07", "212 KiB", "abcdef012345"), HistoryEntryUi("h2", "com.example.shop", "2026-12-13 09:40", "198 KiB", "0123456789ab"))), tab = com.azzahid.jezail.ui.screens.record.RecordTab.History)
    }
}
