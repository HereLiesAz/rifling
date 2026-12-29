package com.azzahid.jezail.ui.app.record

import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.BuildEntryChangeKind
import com.azzahid.jezail.core.data.models.DiagnosticProfileSource
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.services.ImportFailure
import com.azzahid.jezail.core.services.ImportKind
import com.azzahid.jezail.ui.model.ImportSourceUi
import com.azzahid.jezail.ui.model.ImportStatus

/** The facts an import row needs besides the session itself. */
data class ImportContext(
    val session: DiagnosticSession,
    val exporting: Boolean,
    val importing: Boolean,
    /** The import running now, when [importing]. */
    val importKind: ImportKind?,
    /** The last failed import, until the next one starts. */
    val failure: ImportFailure?,
    val rootGranted: Boolean,
)

/**
 * The seven things that can be added to a stopped recording: what each is called, what it is for, which documents the picker offers,
 * and when it cannot be added yet. The row's [ImportSourceUi.id] is the [ImportKind] name. No Android types.
 */
object RecordImports {
    const val GROUP_BUILD = "Build"
    const val GROUP_RUNTIME = "Runtime"

    private val apkTypes = listOf("application/vnd.android.package-archive", "application/octet-stream", "application/zip")

    /** One source. [mimeTypes] is what the document picker offers; null means no document is needed (the installed APKs are read directly). */
    class Spec(
        val kind: ImportKind,
        val group: String,
        val title: String,
        val hint: String,
        val mimeTypes: List<String>?,
    )

    /** In display order: the build side first, then what happened at run time. */
    val specs: List<Spec> = listOf(
        Spec(
            ImportKind.BUILD_APK, GROUP_BUILD, "Build APK",
            "An authorized APK of this app. Adds its names, manifest settings and signature checks. Replacing it clears the mapping and comparison.",
            apkTypes,
        ),
        Spec(
            ImportKind.MAPPING, GROUP_BUILD, "Mapping file",
            "The R8 or ProGuard mapping.txt of that build. Adds original names as candidates.",
            listOf("text/plain", "application/octet-stream"),
        ),
        Spec(
            ImportKind.COMPARISON_APK, GROUP_BUILD, "Comparison APK",
            "A second build to compare with the first: changed files, manifest settings and signers.",
            apkTypes,
        ),
        Spec(
            ImportKind.INSTALLED_APK_SET, GROUP_BUILD, "Installed APK set",
            "Reads the app's installed base and split APKs through root. Nothing is installed or changed.",
            null,
        ),
        Spec(
            ImportKind.CPU_PROFILE, GROUP_RUNTIME, "CPU profile",
            "A Simpleperf folded export or a Perfetto CSV export. Its numbers are weights, not time.",
            listOf("text/plain", "text/csv", "application/octet-stream"),
        ),
        Spec(
            ImportKind.TRACE, GROUP_RUNTIME, "App trace",
            "A metadata-only trace exported by a cooperating debug build of the app.",
            listOf("application/json", "text/plain"),
        ),
        Spec(
            ImportKind.SCENARIO, GROUP_RUNTIME, "Scenario",
            "A JSON file of expectations the recording is checked against. The results appear under What was captured.",
            listOf("application/json", "text/plain", "application/octet-stream"),
        ),
        Spec(
            ImportKind.ALLOCATION_EVIDENCE, GROUP_RUNTIME, "Allocation evidence",
            "A normalized rifling-allocation-1 JSON report with class allocation counts and bytes. Raw addresses and heap contents are not accepted.",
            listOf("application/json", "text/plain"),
        ),
        Spec(
            ImportKind.CONTENTION_EVIDENCE, GROUP_RUNTIME, "Lock contention evidence",
            "A normalized rifling-contention-1 JSON report with lock class, thread labels and wait duration.",
            listOf("application/json", "text/plain"),
        ),
        Spec(
            ImportKind.ANR_EVIDENCE, GROUP_RUNTIME, "ANR evidence",
            "A normalized rifling-anr-1 JSON report with reason, main thread and a bounded stack.",
            listOf("application/json", "text/plain"),
        ),
    )

    fun spec(kind: ImportKind): Spec = specs.first { it.kind == kind }

    /** The kind a row id names (its [ImportKind] name), or null for an unknown id. */
    fun kindOf(id: String): ImportKind? = ImportKind.entries.firstOrNull { it.name == id }

    /**
     * Why [kind] cannot be added right now, or null when it can. The same answer draws the row as blocked and refuses the press, so
     * the screen never offers what the recorder would silently ignore.
     */
    fun blockedReason(kind: ImportKind, ctx: ImportContext): String? {
        val session = ctx.session
        return when {
            ctx.exporting -> "Wait for the export to finish."
            kind == ImportKind.MAPPING && session.staticArtifact == null ->
                "Add the build APK first. The mapping is read against it."
            kind == ImportKind.COMPARISON_APK && session.staticArtifact == null ->
                "Add the build APK first. The comparison APK is compared with it."
            kind == ImportKind.COMPARISON_APK && session.staticArtifact?.buildFingerprint == null ->
                "Add the build APK again. The one in this recording has no build fingerprint to compare with."
            kind == ImportKind.INSTALLED_APK_SET && !ctx.rootGranted ->
                "Needs root to copy the installed APKs. Grant root, then try again."
            kind == ImportKind.TRACE && session.traceReport != null ->
                "A trace cannot be replaced. Discard the recording to start over."
            kind == ImportKind.ALLOCATION_EVIDENCE && session.allocationEvidence != null ->
                "Allocation evidence cannot be replaced. Discard the recording to start over."
            kind == ImportKind.CONTENTION_EVIDENCE && session.contentionEvidence != null ->
                "Contention evidence cannot be replaced. Discard the recording to start over."
            kind == ImportKind.ANR_EVIDENCE && session.anrEvidence != null ->
                "ANR evidence cannot be replaced. Discard the recording to start over."
            ctx.importing && ctx.importKind != kind -> "Wait for the current import to finish."
            else -> null
        }
    }

    /** What is attached for [kind], in a line, or null when nothing is. */
    fun loadedSummary(kind: ImportKind, session: DiagnosticSession): String? = when (kind) {
        ImportKind.BUILD_APK -> session.staticArtifact?.let {
            "${RecordFormat.count(it.dexFiles.size, "DEX file")} · ${RecordFormat.count(it.nativeLibraries.size, "native library", "native libraries")}" +
                " · ${RecordFormat.count(it.symbols.size, "name")} · SHA-256 ${RecordFormat.shortHash(it.sha256)}"
        }
        ImportKind.MAPPING -> session.staticMapping?.let {
            RecordFormat.count(it.candidates.size, "name candidate") + if (it.truncated) " (cut off at the limit)" else ""
        }
        ImportKind.COMPARISON_APK -> session.comparisonCandidate?.let { candidate ->
            val baseline = session.staticArtifact?.buildFingerprint
            val changed = if (baseline == null) null else runCatching {
                BuildComparison.compare(baseline, candidate).entries.count { it.kind != BuildEntryChangeKind.UNCHANGED }
            }.getOrNull()
            "SHA-256 ${RecordFormat.shortHash(candidate.sha256)}" + when {
                changed == null -> ""
                baseline?.sha256 == candidate.sha256 -> " · same archive"
                changed == 1 -> " · 1 entry differs"
                else -> " · $changed entries differ"
            }
        }
        ImportKind.INSTALLED_APK_SET -> session.staticArtifactSet?.let {
            "${RecordFormat.count(it.entries.size, "APK")} · set SHA-256 ${RecordFormat.shortHash(it.combinedSha256)}"
        }
        ImportKind.CPU_PROFILE -> session.foldedProfile?.let {
            val unit = if (it.source == DiagnosticProfileSource.PERFETTO_SAMPLE_COUNTS) "samples" else "weight"
            "${RecordFormat.count(it.stacks.size, "stack")} · ${it.totalWeight} $unit"
        }
        ImportKind.TRACE -> session.traceReport?.let { "${RecordFormat.count(it.events.size, "event")} · cannot be replaced" }
        ImportKind.SCENARIO -> session.scenario?.let { "Scenario ${it.id} · ${RecordFormat.count(it.assertions.size, "expectation")}" }
        ImportKind.ALLOCATION_EVIDENCE -> session.allocationEvidence?.let {
            "${RecordFormat.count(it.entries.size, "class record")} · ${it.source}"
        }
        ImportKind.CONTENTION_EVIDENCE -> session.contentionEvidence?.let {
            "${RecordFormat.count(it.entries.size, "contention event")} · ${it.source}"
        }
        ImportKind.ANR_EVIDENCE -> session.anrEvidence?.let {
            "${RecordFormat.count(it.stack.size, "stack frame")} · ${it.source}"
        }
    }

    /** The row for [kind]: its status from what is attached, what is running and what failed last. */
    fun row(kind: ImportKind, ctx: ImportContext): ImportSourceUi {
        val spec = spec(kind)
        val loaded = loadedSummary(kind, ctx.session)
        val failure = ctx.failure?.takeIf { it.kind == kind && !ctx.importing }
        val status = when {
            ctx.importing && ctx.importKind == kind -> ImportStatus.Working
            failure != null -> ImportStatus.Failed(
                RecordImportErrors.describe(kind, failure.detail) + if (loaded != null) " The earlier one is kept: $loaded." else ""
            )
            loaded != null -> ImportStatus.Loaded(loaded)
            else -> ImportStatus.Empty
        }
        return ImportSourceUi(
            id = kind.name,
            group = spec.group,
            title = spec.title,
            hint = spec.hint,
            status = status,
            blockedReason = if (status == ImportStatus.Working) null else blockedReason(kind, ctx),
        )
    }

    fun rows(ctx: ImportContext): List<ImportSourceUi> = specs.map { row(it.kind, ctx) }
}

/** Turns what a reader threw into one sentence that says what was wrong with which kind of document. */
object RecordImportErrors {
    private const val MAX_DETAIL = 160

    /** Messages that say nothing: the language's own, thrown by a bare `require` or `checkNotNull`. */
    private val empty = setOf("failed requirement.", "required value was null.")

    private val friendly = mapOf(
        "apk package does not match" to "That APK is for a different app than the one recorded.",
        "trace target differs from selected app" to "That trace is for a different app than the one recorded.",
    )

    /** What the reader accepts, for when it gave no reason of its own. */
    private fun expected(kind: ImportKind): String = when (kind) {
        ImportKind.BUILD_APK, ImportKind.COMPARISON_APK ->
            "That is not a readable APK of the recorded app (an APK of up to 128 MiB with the same package name)."
        ImportKind.MAPPING ->
            "That is not an R8 or ProGuard mapping file (text of up to 8 MiB with at least one class line)."
        ImportKind.CPU_PROFILE ->
            "That is not a Simpleperf folded or Perfetto CSV profile (plain text, up to 512 KiB and 2048 rows, with plain labels)."
        ImportKind.TRACE ->
            "That is not a trace from a cooperating app (JSON of up to 512 KiB and 4096 events, for the recorded package)."
        ImportKind.SCENARIO ->
            "That is not a rifling-scenario-1 JSON document (up to 64 KiB)."
        ImportKind.INSTALLED_APK_SET ->
            "The installed APKs could not be copied and read. Root is needed to copy them."
        ImportKind.ALLOCATION_EVIDENCE, ImportKind.CONTENTION_EVIDENCE, ImportKind.ANR_EVIDENCE ->
            "That is not a bounded rifling-* evidence JSON document for the recorded package (up to 1 MiB)."
    }

    /** [detail] on one line, cut to a readable length and ended with a full stop; null when there is none worth showing. */
    fun tidy(detail: String?): String? {
        val text = detail?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (text.isEmpty() || text.lowercase() in empty) return null
        val cut = if (text.length > MAX_DETAIL) text.take(MAX_DETAIL - 1) + "…" else text
        return if (cut.endsWith(".") || cut.endsWith("…")) cut else "$cut."
    }

    /** One sentence about [kind] and [detail], the reader's own message when it had one. */
    fun describe(kind: ImportKind, detail: String?): String {
        val text = tidy(detail) ?: return expected(kind)
        return friendly[text.lowercase().trimEnd('.')] ?: text
    }

    /** The notice text: which source, and why. */
    fun notice(kind: ImportKind, detail: String?): String =
        "${RecordImports.spec(kind).title} was not added. ${describe(kind, detail)}"
}
