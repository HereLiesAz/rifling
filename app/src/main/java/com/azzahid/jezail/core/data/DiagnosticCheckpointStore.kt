package com.azzahid.jezail.core.data

import android.util.AtomicFile
import com.azzahid.jezail.core.data.models.DiagnosticBookmark
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ScenarioReader
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.azzahid.jezail.core.data.models.CallCollector
import com.azzahid.jezail.core.data.models.CaptureLineParser
import com.azzahid.jezail.core.data.models.LogcatCollector
import com.azzahid.jezail.core.data.models.LogcatParser
import com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot
import com.azzahid.jezail.core.data.models.DiagnosticTraceReader
import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStreamWriter

/** One local recovery checkpoint; export state belongs to the same atomic record. */
internal data class DiagnosticCheckpoint(
    val schemaVersion: Int = 1,
    val session: DiagnosticSession,
    val exported: Boolean
) {
    /** A process restart cannot continue a previous monotonic recording. */
    fun recovered(): DiagnosticCheckpoint =
        if (session.stopped) this else copy(
            session = session.copy(stopped = true, interrupted = true),
            exported = false
        )
}

/**
 * Atomic, bounded checkpoint for the current recording in private no-backup storage.
 * Call on an IO dispatcher. Writes are serialized with reads in this process.
 * An unreadable committed checkpoint is an error, not an invitation to overwrite it.
 */
internal class DiagnosticCheckpointStore(private val file: File) {
    private val atomic = AtomicFile(file)
    private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

    /** Null means no committed checkpoint exists. A corrupt checkpoint is preserved. */
    fun read(): DiagnosticCheckpoint? = synchronized(lock) {
        val stream = try {
            atomic.openRead()
        } catch (error: FileNotFoundException) {
            if (file.exists() || File(file.path + ".bak").exists()) throw error
            return@synchronized null
        }
        stream.use { input ->
            require(input.channel.size() in 1..MAX_BYTES) { "Invalid checkpoint size" }
            val checkpoint = input.bufferedReader(Charsets.UTF_8).use {
                requireNotNull(gson.fromJson(it, DiagnosticCheckpoint::class.java))
            }
            validate(checkpoint)
            checkpoint
        }
    }

    /** Commit the entire snapshot, or retain the preceding successful checkpoint. */
    fun write(checkpoint: DiagnosticCheckpoint) = synchronized(lock) {
        validate(checkpoint)
        val stream = atomic.startWrite()
        try {
            val writer = OutputStreamWriter(stream, Charsets.UTF_8)
            gson.toJson(checkpoint, writer)
            writer.flush()
            require(stream.channel.size() <= MAX_BYTES) { "Checkpoint exceeds size limit" }
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            atomic.failWrite(stream)
            throw error
        }
    }

    /** This is a private app-generated format, not a document-import interface. */
    private fun validate(checkpoint: DiagnosticCheckpoint) {
        require(checkpoint.schemaVersion == 1)
        val session = checkpoint.session
        require(session.packageName.isNotBlank() && session.startedAtEpochMillis > 0)
        require(!checkpoint.exported || session.stopped)
        require(!session.interrupted || session.stopped)
        require(session.samples.size <= DiagnosticSession.MAX_SAMPLES)
        var previous = 0L
        for (sample in session.samples) {
            require(sample.elapsedMillis >= previous && sample.queryDurationMillis >= 0)
            previous = sample.elapsedMillis
            requireNotNull(sample.observation)
            sample.processSnapshot?.let { snapshot ->
                require(snapshot.processes.size <= DiagnosticProcessSnapshot.MAX_PROCESSES)
                require(snapshot.totalCount >= snapshot.processes.size)
            }
        }
        session.uiEvents?.let { events ->
            require(events.size <= DiagnosticSession.MAX_UI_EVENTS)
            var previousEvent = 0L
            events.forEach { event ->
                require(event.elapsedMillis >= previousEvent)
                requireNotNull(event.kind)
                previousEvent = event.elapsedMillis
            }
        }
        session.staticArtifact?.let { artifact ->
            require(session.stopped && artifact.sha256.matches(Regex("[a-f0-9]{64}")))
            require(artifact.dexFiles.size + artifact.nativeLibraries.size <= 256)
            require(artifact.symbols.size <= 4096 && artifact.skippedEntries.size <= 256)
            artifact.buildFingerprint?.let { fingerprint ->
                fingerprint.validate()
                require(fingerprint.sha256 == artifact.sha256)
            }
            artifact.nativeNeeds?.let { needs ->
                require(needs.size <= 256 && needs.all { it.container.length <= 256 && it.needed.size <= 64 && it.needed.all { n -> n.length in 1..160 } &&
                    (it.imports == null || (it.imports.size <= StaticArtifactReader.MAX_ELF_IMPORTS && it.imports.all { n -> n.length in 1..160 })) &&
                    (it.exports == null || (it.exports.size <= StaticArtifactReader.MAX_ELF_IMPORTS && it.exports.all { n -> n.length in 1..160 })) })
            }
            artifact.dexCalls?.let { calls ->
                require(calls.size <= StaticArtifactReader.MAX_DEX_CALLS && calls.all {
                    it.caller.length in 1..160 && it.callee.length in 1..160 && it.dexFile.length <= 256 && it.count in 1..10_000_000
                })
            }
            artifact.dexMethods?.let { methods ->
                require(methods.size <= StaticArtifactReader.MAX_DEX_METHODS && methods.all {
                    it.name.length in 1..120 && it.owner.length in 1..160 && it.returnType.length in 1..170 &&
                        it.dexFile.length <= 256 && it.parameters.size <= 16 && it.parameters.all { p -> p.length in 1..170 }
                })
            }
            artifact.dexClasses?.let { classes ->
                require(classes.size <= 4096 && classes.all { it.name.length in 1..160 && it.dexFile.length <= 256 })
            }
            artifact.dependencies?.let { deps ->
                require(deps.size <= 512 && deps.all { it.name.length in 1..128 && it.source.length <= 40 })
            }
            artifact.symbols.forEach {
                require(it.name.length <= 160 && it.container.length <= 256)
                require((it.virtualAddress == null) == (it.byteSize == null))
                if (it.virtualAddress != null && it.byteSize != null) {
                    require(it.kind == "ELF_DEFINED_FUNCTION" && it.container in artifact.nativeLibraries)
                    require(it.virtualAddress >= 0 && it.byteSize >= 0)
                }
            }
        }
        session.scenario?.let { spec ->
            require(spec.assertions.size in 1..ScenarioReader.MAX_ASSERTIONS && spec.id.length in 1..64)
        }
        session.bookmarks?.let { marks ->
            require(marks.size <= DiagnosticBookmark.MAX_BOOKMARKS)
            var last = 0L
            marks.forEach { require(it.elapsedMillis >= last && it.label.length in 1..DiagnosticBookmark.MAX_LABEL); last = it.elapsedMillis }
        }
        session.logcat?.let { lines ->
            require(lines.size <= LogcatCollector.MAX_ENTRIES)
            var previousLine = 0L
            lines.forEach { line ->
                require(line.elapsedMillis >= previousLine && line.priority.length == 1 && line.priority[0] in "VDIWEFA")
                require(line.tag.length <= LogcatParser.MAX_TAG && line.message.length <= LogcatParser.MAX_MESSAGE)
                previousLine = line.elapsedMillis
            }
        }
        session.calls?.let { calls ->
            require(calls.size <= CallCollector.MAX_ENTRIES)
            var previous = 0L
            calls.forEach { call ->
                require(call.elapsedMillis >= previous && call.summary.length <= CALL_TEXT_LIMIT)
                require(call.detail.size <= CALL_DETAIL_FIELDS && call.detail.all { (k, v) -> k.length <= 24 && v.length <= CaptureLineParser.MAX_FIELD })
                previous = call.elapsedMillis
            }
            require((session.callNotes?.size ?: 0) <= CallCollector.MAX_NOTES + 1 && session.callsDropped >= 0)
        }
        session.staticArtifactSet?.let { set ->
            require(session.stopped)
            set.validate()
        }
        session.comparisonCandidate?.let { candidate ->
            require(session.stopped && session.staticArtifact?.buildFingerprint != null)
            candidate.validate()
        }
        session.staticMapping?.let { mapping ->
            require(session.staticArtifact != null && mapping.sha256.matches(Regex("[a-f0-9]{64}")))
            require(mapping.candidates.size <= 8192)
            mapping.candidates.forEach { require(it.original.length <= 160 && it.obfuscated.length <= 160) }
        }
        session.foldedProfile?.let { profile ->
            require(session.stopped)
            profile.validate()
        }
        session.previousComparison?.let { c ->
            require(session.stopped && c.metrics.size <= 32 && c.coverageDifferences.size <= 16 && c.siteDeltas.size <= 4096 &&
                c.hotspotShareDeltas.size <= 8192 && c.notes.size <= 16 && c.notes.all { it.length <= 400 })
            require(c.metrics.all { it.name.length in 1..80 } && c.hotspotShareDeltas.all { it.label.length in 1..160 })
        }
        session.traceReport?.let { report ->
            require(session.stopped && report.schemaVersion in 1..5)
            require(report.packageName == session.packageName)
            DiagnosticTraceReader.validateRelationships(report)
        }
    }

    companion object {
        private val lock = Any()
        private const val MAX_BYTES = 32L * 1024 * 1024
        private const val CALL_TEXT_LIMIT = 2000
        private const val CALL_DETAIL_FIELDS = 12
    }
}
