package com.azzahid.jezail.core.data.models

/**
 * Decodes `simpleperf report-sample --protobuf`'s output format (AOSP `system/extras/simpleperf`,
 * `cmd_report_sample.proto`) and converts it to the same "folded stacks" text
 * [DiagnosticFoldedProfile.parse] already accepts (`frame1;frame2;...;threadName weight`, one line per distinct
 * stack, sorted).
 *
 * This is a from-scratch, hand-written protobuf wire-format reader, not a generated one: the schema has six
 * message types and this file only needs five fields of three of them (`Sample`, `File`, `Thread`), so adding a
 * full protobuf runtime dependency for this alone was not worth it. The wire format itself (varints, tags,
 * length-delimited submessages) is small and exactly specified; every field number and type below was read
 * directly from the real schema file, not guessed:
 * https://android.googlesource.com/platform/system/extras/+/refs/heads/main/simpleperf/cmd_report_sample.proto
 *
 * The folding algorithm (which frames go in, in what order, and what the weight is) is read directly from the
 * real, current source of simpleperf's own converter script, not reimplemented from a description:
 * https://android.googlesource.com/platform/system/extras/+/refs/heads/main/simpleperf/scripts/stackcollapse.py
 * https://android.googlesource.com/platform/system/extras/+/refs/heads/main/simpleperf/scripts/simpleperf_report_lib.py
 * (`ProtoFileReportLib`, the pure-Python path that reads this exact format with no native library).
 *
 * Deliberately not implemented, matching `stackcollapse.py`'s plain default invocation only (no CLI flags): the
 * `--trace-offcpu` on/off-cpu handling (`ContextSwitch`/`LostSituation` records, and `MetaInfo.trace_offcpu`),
 * the `--kernel`/`--jit` dso-name annotation suffixes, and the `--pid`/`--tid` thread-label variants. A file that
 * needs any of those still decodes, but on-cpu-only, unannotated, thread-name-only output is all this produces.
 * Most importantly: **the leaf frame (the innermost function, `callchain[0]` in the wire format) is excluded from
 * the folded stack.** This looks like it should be a bug, but it is exactly what the real `stackcollapse.py`
 * does — it fetches the leaf symbol via `GetSymbolOfCurrentSample()` and then never adds it to the stack list.
 * This class reproduces that behavior faithfully rather than silently "fixing" it, because this project's
 * declared standard is to match the real tool's actual output, not an idealized guess at what it should do.
 */
object SimpleperfReportSample {
    private val MAGIC = "SIMPLEPERF".toByteArray(Charsets.US_ASCII)
    private const val SUPPORTED_VERSION = 1

    /** Thrown for anything that does not conform to the documented format; never silently partial. */
    class FormatException(message: String) : Exception(message)

    private fun require(condition: Boolean, message: () -> String) {
        if (!condition) throw FormatException(message())
    }

    private class Reader(private val bytes: ByteArray, private val end: Int) {
        var pos: Int = 0

        fun hasMore(): Boolean = pos < end

        fun readByte(): Int {
            require(pos < end) { "Truncated protobuf data" }
            return bytes[pos++].toInt() and 0xFF
        }

        /** A protobuf varint, as the raw 64 bits (callers reinterpret as signed/unsigned as the field needs). */
        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(shift < 64) { "Varint too long" }
                val b = readByte()
                result = result or ((b.toLong() and 0x7F) shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }

        fun readLengthDelimited(): IntRange {
            val length = readVarint()
            require(length in 0..Int.MAX_VALUE.toLong()) { "Invalid length-delimited field" }
            val start = pos
            val stop = start + length.toInt()
            require(stop <= end) { "Length-delimited field runs past its container" }
            pos = stop
            return start until stop
        }

        fun readString(): String {
            val range = readLengthDelimited()
            return String(bytes, range.first, range.count(), Charsets.UTF_8)
        }

        /** Field number and wire type of the next tag, or null at end of this reader's range. */
        fun readTag(): Pair<Int, Int>? {
            if (!hasMore()) return null
            val tag = readVarint()
            return (tag ushr 3).toInt() to (tag and 0x7).toInt()
        }

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> { require(pos + 8 <= end) { "Truncated fixed64" }; pos += 8 }
                2 -> readLengthDelimited()
                5 -> { require(pos + 4 <= end) { "Truncated fixed32" }; pos += 4 }
                else -> throw FormatException("Unsupported wire type $wireType")
            }
        }

        fun subReader(range: IntRange): Reader = Reader(bytes, range.last + 1).also { it.pos = range.first }
    }

    private data class WireFile(val symbols: List<String>)
    private data class WireThread(val name: String)
    private data class WireCallChainEntry(val fileId: Int, val symbolId: Int)
    private data class WireSample(val threadId: Int, val eventCount: Long, val eventTypeId: Int, val callchain: List<WireCallChainEntry>)

    private fun readCallChainEntry(r: Reader): WireCallChainEntry {
        var fileId = 0
        var symbolId = -1
        while (true) {
            val (field, wireType) = r.readTag() ?: break
            when (field) {
                2 -> fileId = r.readVarint().toInt()
                3 -> symbolId = r.readVarint().toInt()
                else -> r.skip(wireType)
            }
        }
        return WireCallChainEntry(fileId, symbolId)
    }

    private fun readSample(r: Reader): WireSample {
        var threadId = 0
        var eventCount = 0L
        var eventTypeId = 0
        val callchain = mutableListOf<WireCallChainEntry>()
        while (true) {
            val (field, wireType) = r.readTag() ?: break
            when (field) {
                2 -> threadId = r.readVarint().toInt()
                3 -> callchain += readCallChainEntry(r.subReader(r.readLengthDelimited()))
                4 -> eventCount = r.readVarint()
                5 -> eventTypeId = r.readVarint().toInt()
                else -> r.skip(wireType)
            }
        }
        return WireSample(threadId, eventCount, eventTypeId, callchain)
    }

    private fun readFile(r: Reader): WireFile {
        val symbols = mutableListOf<String>()
        while (true) {
            val (field, wireType) = r.readTag() ?: break
            when (field) {
                3 -> symbols += r.readString()
                else -> r.skip(wireType)
            }
        }
        return WireFile(symbols)
    }

    /** Returns the thread id and the thread, since [Record.Thread.thread_id] is the map key, not position. */
    private fun readThread(r: Reader): Pair<Int, WireThread> {
        var threadId = 0
        var name = ""
        while (true) {
            val (field, wireType) = r.readTag() ?: break
            when (field) {
                1 -> threadId = r.readVarint().toInt()
                3 -> name = r.readString()
                else -> r.skip(wireType)
            }
        }
        return threadId to WireThread(name)
    }

    /**
     * Parses [bytes] as a `simpleperf report-sample --protobuf` file and returns it already folded, in the exact
     * text format [DiagnosticFoldedProfile.parse] accepts. Throws [FormatException] on anything that does not
     * match the documented format; never returns a partial or best-effort result.
     */
    fun toFoldedText(bytes: ByteArray): String {
        require(bytes.size >= 12) { "File is too short to hold the SIMPLEPERF header" }
        require(bytes.copyOfRange(0, 10).contentEquals(MAGIC)) { "Missing SIMPLEPERF magic" }
        val version = (bytes[10].toInt() and 0xFF) or ((bytes[11].toInt() and 0xFF) shl 8)
        require(version == SUPPORTED_VERSION) { "Unsupported report-sample version $version" }

        val files = mutableListOf<WireFile>()
        val threads = mutableMapOf<Int, WireThread>()
        val samples = mutableListOf<WireSample>()

        var i = 12
        while (i < bytes.size) {
            require(i + 4 <= bytes.size) { "Truncated record-size header" }
            val size = (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8) or
                ((bytes[i + 2].toInt() and 0xFF) shl 16) or ((bytes[i + 3].toInt() and 0xFF) shl 24)
            i += 4
            if (size == 0) break
            require(size > 0 && i + size <= bytes.size) { "Invalid record size" }
            val record = Reader(bytes, i + size).also { it.pos = i }
            readRecord(record, onFile = { files += it }, onThread = { id, t -> threads[id] = t }, onSample = { samples += it })
            i += size
        }

        // "Filtering for the first event type seen", the same default behavior as stackcollapse.py's CLI.
        val firstEventTypeId = samples.firstOrNull()?.eventTypeId
        val stacks = linkedMapOf<String, Long>()
        for (sample in samples) {
            if (firstEventTypeId != null && sample.eventTypeId != firstEventTypeId) continue
            if (sample.callchain.isEmpty()) continue // the leaf alone carries no caller frames and is excluded anyway
            val threadName = threads[sample.threadId]?.name ?: continue
            // callchain[0] is the leaf and is excluded (see the class doc); callchain[1..] are its callers, in
            // order from nearest to outermost. stackcollapse.py reverses after appending the thread name last.
            val frames = buildList {
                for (entry in sample.callchain.drop(1)) {
                    val file = files.getOrNull(entry.fileId) ?: continue
                    val symbol = if (entry.symbolId in file.symbols.indices) file.symbols[entry.symbolId] else "unknown"
                    add(symbol)
                }
                add(threadName)
            }.asReversed()
            if (frames.size < 2) continue // DiagnosticFoldedProfile.parse requires at least a thread label plus one frame
            val key = frames.joinToString(";")
            stacks[key] = (stacks[key] ?: 0L) + sample.eventCount
        }
        return stacks.toSortedMap().entries.joinToString("\n") { (stack, weight) -> "$stack $weight" }
    }

    private fun readRecord(r: Reader, onFile: (WireFile) -> Unit, onThread: (Int, WireThread) -> Unit, onSample: (WireSample) -> Unit) {
        while (true) {
            val (field, wireType) = r.readTag() ?: break
            when (field) {
                1 -> onSample(readSample(r.subReader(r.readLengthDelimited())))
                3 -> onFile(readFile(r.subReader(r.readLengthDelimited())))
                4 -> {
                    val (id, thread) = readThread(r.subReader(r.readLengthDelimited()))
                    onThread(id, thread)
                }
                else -> r.skip(wireType)
            }
        }
    }
}
