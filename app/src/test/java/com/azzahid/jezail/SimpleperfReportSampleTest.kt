package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.SimpleperfReportSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * [SimpleperfReportSample] decodes a real, documented binary protobuf format. There is no `protoc` here to
 * generate genuine sample files, so these tests hand-encode the wire format themselves, field by field, against
 * the exact schema at https://android.googlesource.com/platform/system/extras/+/refs/heads/main/simpleperf/cmd_report_sample.proto
 * -- the same source [SimpleperfReportSample]'s own doc comment cites. [Proto] below is a tiny protobuf *encoder*
 * used only to build test fixtures; it is not part of production code.
 */
private object Proto {
    fun varint(value: Long): ByteArray {
        var v = value
        val out = ByteArrayOutputStream()
        while (true) {
            val b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) {
                out.write(b)
                return out.toByteArray()
            }
            out.write(b or 0x80)
        }
    }

    fun tag(field: Int, wireType: Int): ByteArray = varint(((field.toLong()) shl 3) or wireType.toLong())

    fun varintField(field: Int, value: Long): ByteArray = tag(field, 0) + varint(value)

    fun lengthDelimited(field: Int, content: ByteArray): ByteArray = tag(field, 2) + varint(content.size.toLong()) + content

    fun stringField(field: Int, value: String): ByteArray = lengthDelimited(field, value.toByteArray(Charsets.UTF_8))

    fun message(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }
}

/** Builds a callchain entry: file_id = field 2, symbol_id = field 3 (both varint). */
private fun callChainEntry(fileId: Int, symbolId: Int): ByteArray =
    Proto.message(Proto.varintField(2, fileId.toLong()), Proto.varintField(3, symbolId.toLong()))

/** Sample: thread_id = 2, callchain = repeated 3, event_count = 4, event_type_id = 5. */
private fun sample(threadId: Int, callchain: List<ByteArray>, eventCount: Long, eventTypeId: Int = 0): ByteArray =
    Proto.message(
        Proto.varintField(2, threadId.toLong()),
        *callchain.map { Proto.lengthDelimited(3, it) }.toTypedArray(),
        Proto.varintField(4, eventCount),
        Proto.varintField(5, eventTypeId.toLong()),
    )

/** File: id = 1, symbol = repeated 3. The id field is ignored by the decoder (files are indexed by append order, matching simpleperf's own writer). */
private fun fileRecord(id: Int, symbols: List<String>): ByteArray =
    Proto.message(Proto.varintField(1, id.toLong()), *symbols.map { Proto.stringField(3, it) }.toTypedArray())

/** Thread: thread_id = 1, thread_name = 3. */
private fun threadRecord(threadId: Int, name: String): ByteArray =
    Proto.message(Proto.varintField(1, threadId.toLong()), Proto.stringField(3, name))

/** Record: oneof sample=1 / file=3 / thread=4. */
private fun recordSample(body: ByteArray): ByteArray = Proto.lengthDelimited(1, body)
private fun recordFile(body: ByteArray): ByteArray = Proto.lengthDelimited(3, body)
private fun recordThread(body: ByteArray): ByteArray = Proto.lengthDelimited(4, body)

/** The whole report-sample file: magic, LE u16 version = 1, then [LE u32 size][record]* then a 0 terminator. */
private fun reportSampleFile(vararg records: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    out.write("SIMPLEPERF".toByteArray(Charsets.US_ASCII))
    out.write(1); out.write(0) // version 1, little-endian u16
    for (record in records) {
        val size = record.size
        out.write(size and 0xFF); out.write((size shr 8) and 0xFF); out.write((size shr 16) and 0xFF); out.write((size shr 24) and 0xFF)
        out.write(record)
    }
    out.write(0); out.write(0); out.write(0); out.write(0) // terminator
    return out.toByteArray()
}

class SimpleperfReportSampleTest {
    /** file 0 has symbols [leaf_fn, caller_fn, root_fn]; a sample's callchain is leaf-first, per the real format. */
    private fun chain() = listOf(callChainEntry(0, 0), callChainEntry(0, 1), callChainEntry(0, 2))

    @Test fun `a single sample folds into one line, leaf excluded, thread name first after reversal`() {
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn", "caller_fn", "root_fn"))),
            recordThread(threadRecord(100, "main")),
            recordSample(sample(threadId = 100, callchain = chain(), eventCount = 10)),
        )
        val text = SimpleperfReportSample.toFoldedText(file)
        assertEquals("main;root_fn;caller_fn 10", text)
    }

    @Test fun `identical stacks from different samples aggregate their weight`() {
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn", "caller_fn", "root_fn"))),
            recordThread(threadRecord(100, "main")),
            recordSample(sample(threadId = 100, callchain = chain(), eventCount = 10)),
            recordSample(sample(threadId = 100, callchain = chain(), eventCount = 5)),
        )
        val text = SimpleperfReportSample.toFoldedText(file)
        assertEquals("main;root_fn;caller_fn 15", text)
    }

    @Test fun `distinct stacks produce distinct sorted lines`() {
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn", "caller_a", "caller_b", "root_fn"))),
            recordThread(threadRecord(100, "main")),
            recordSample(sample(100, listOf(callChainEntry(0, 0), callChainEntry(0, 1), callChainEntry(0, 3)), 10)),
            recordSample(sample(100, listOf(callChainEntry(0, 0), callChainEntry(0, 2), callChainEntry(0, 3)), 7)),
        )
        val text = SimpleperfReportSample.toFoldedText(file)
        assertEquals("main;root_fn;caller_a 10\nmain;root_fn;caller_b 7", text)
    }

    @Test fun `an unknown symbol id is reported literally as unknown`() {
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn", "root_fn"))),
            recordThread(threadRecord(100, "main")),
            recordSample(sample(100, listOf(callChainEntry(0, 0), callChainEntry(0, -1)), 3)),
        )
        val text = SimpleperfReportSample.toFoldedText(file)
        assertEquals("main;unknown 3", text)
    }

    @Test fun `a sample whose thread was never declared is dropped rather than guessed`() {
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn", "root_fn"))),
            recordSample(sample(100, listOf(callChainEntry(0, 0), callChainEntry(0, 1)), 3)),
        )
        assertEquals("", SimpleperfReportSample.toFoldedText(file))
    }

    @Test fun `a second event type is filtered out, keeping only the first event type seen`() {
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn", "root_fn"))),
            recordThread(threadRecord(100, "main")),
            recordSample(sample(100, listOf(callChainEntry(0, 0), callChainEntry(0, 1)), 10, eventTypeId = 0)),
            recordSample(sample(100, listOf(callChainEntry(0, 0), callChainEntry(0, 1)), 99, eventTypeId = 1)),
        )
        val text = SimpleperfReportSample.toFoldedText(file)
        assertEquals("main;root_fn 10", text)
    }

    @Test fun `only a leaf with no callers folds to nothing, since the leaf itself is excluded`() {
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn"))),
            recordThread(threadRecord(100, "main")),
            recordSample(sample(100, listOf(callChainEntry(0, 0)), 10)),
        )
        assertEquals("", SimpleperfReportSample.toFoldedText(file))
    }

    @Test fun `a wrong magic is refused`() {
        val bad = "NOTSIMPLEP".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, 0, 0, 0, 0, 0)
        assertThrows(SimpleperfReportSample.FormatException::class.java) { SimpleperfReportSample.toFoldedText(bad) }
    }

    @Test fun `an unsupported version is refused`() {
        val bad = "SIMPLEPERF".toByteArray(Charsets.US_ASCII) + byteArrayOf(2, 0, 0, 0, 0, 0)
        assertThrows(SimpleperfReportSample.FormatException::class.java) { SimpleperfReportSample.toFoldedText(bad) }
    }

    @Test fun `truncated input is refused, not silently partial`() {
        val file = reportSampleFile(recordFile(fileRecord(0, listOf("leaf_fn"))))
        assertThrows(SimpleperfReportSample.FormatException::class.java) {
            SimpleperfReportSample.toFoldedText(file.copyOfRange(0, file.size - 3))
        }
    }

    @Test fun `unknown fields in a record are skipped, not fatal`() {
        // Field 7, wire type 0 (varint) does not exist in the real schema; a correct reader must skip it, not fail.
        val sampleWithUnknownField = Proto.message(sample(100, chain(), 10), Proto.varintField(7, 42))
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn", "caller_fn", "root_fn"))),
            recordThread(threadRecord(100, "main")),
            recordSample(sampleWithUnknownField),
        )
        assertEquals("main;root_fn;caller_fn 10", SimpleperfReportSample.toFoldedText(file))
    }

    @Test fun `the real DiagnosticFoldedProfileReader accepts this converter's output`() {
        val file = reportSampleFile(
            recordFile(fileRecord(0, listOf("leaf_fn", "caller_fn", "root_fn"))),
            recordThread(threadRecord(100, "main")),
            recordSample(sample(100, chain(), 10)),
        )
        val folded = SimpleperfReportSample.toFoldedText(file)
        val profile = com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader.read(folded.byteInputStream())
        assertEquals(1, profile.stacks.size)
        assertEquals(listOf("root_fn", "caller_fn"), profile.stacks.single().frames)
        assertEquals(10L, profile.stacks.single().weight)
    }
}
