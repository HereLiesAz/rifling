package com.azzahid.jezail

import com.azzahid.jezail.core.services.SimpleperfBackend
import com.azzahid.jezail.core.services.SimpleperfCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleperfCommandsTest {
    @Test fun `locate and record build the exact expected command strings`() {
        assertEquals("test -x '/system/bin/simpleperf' && echo yes || echo no", SimpleperfCommands.locate("/system/bin/simpleperf"))
        assertEquals("mkdir -p '/tmp' && chmod 700 '/tmp' && test -x '/bin/simpleperf' && echo yes || echo no", SimpleperfCommands.prepare("/bin/simpleperf", "/tmp"))
        assertEquals(
            "'/system/bin/simpleperf' record -p 1234 --duration 10 -o '/data/local/tmp/perf.data'",
            SimpleperfCommands.record("/system/bin/simpleperf", 1234, 10, "/data/local/tmp/perf.data"),
        )
        assertEquals("stat -c %s '/data/local/tmp/perf.data' 2>/dev/null || echo 0", SimpleperfCommands.readSize("/data/local/tmp/perf.data"))
        assertEquals("rm -f '/data/local/tmp/perf.data'", SimpleperfCommands.cleanup("/data/local/tmp/perf.data"))
    }

    @Test fun `a single quote in a path is escaped, not left to break out of quoting`() {
        assertEquals("test -x '/tmp/a'\\''b' && echo yes || echo no", SimpleperfCommands.locate("/tmp/a'b"))
    }

    @Test fun `a newline in a path is refused outright`() {
        assertThrows(IllegalArgumentException::class.java) { SimpleperfCommands.locate("/tmp/a\nrm -rf /") }
    }

    @Test fun `pid and duration are bounded`() {
        assertThrows(IllegalArgumentException::class.java) { SimpleperfCommands.record("bin", 0, 10, "out") }
        assertThrows(IllegalArgumentException::class.java) { SimpleperfCommands.record("bin", -1, 10, "out") }
        assertThrows(IllegalArgumentException::class.java) { SimpleperfCommands.record("bin", 1_000_000, 10, "out") }
        assertThrows(IllegalArgumentException::class.java) { SimpleperfCommands.record("bin", 1, 0, "out") }
        assertThrows(IllegalArgumentException::class.java) { SimpleperfCommands.record("bin", 1, 601, "out") }
    }

    @Test fun `isPresent and parseSize read exactly what the shell is expected to print`() {
        assertTrue(SimpleperfCommands.isPresent("yes"))
        assertTrue(SimpleperfCommands.isPresent(" yes "))
        assertFalse(SimpleperfCommands.isPresent("no"))
        assertFalse(SimpleperfCommands.isPresent(null))
        assertEquals(0L, SimpleperfCommands.parseSize(null))
        assertEquals(0L, SimpleperfCommands.parseSize("not a number"))
        assertEquals(4096L, SimpleperfCommands.parseSize(" 4096 "))
    }

    @Test fun `reportSample builds the exact expected command string`() {
        assertEquals(
            "'/system/bin/simpleperf' report-sample --protobuf -i '/tmp/perf.data' -o '/tmp/perf.report'",
            SimpleperfCommands.reportSample("/system/bin/simpleperf", "/tmp/perf.data", "/tmp/perf.report"),
        )
    }

    @Test fun `base64 round-trips real bytes, including when the shell wraps lines`() {
        val original = byteArrayOf(0, 1, 2, 3, 4, 5, -1, -2, 100, 101, 102)
        val encoded = java.util.Base64.getEncoder().encodeToString(original)
        // A shell's base64 output is wrapped at 76 characters per line, as multiple stdout lines.
        val wrapped = encoded.chunked(16)
        assertEquals(original.toList(), SimpleperfCommands.decodeBase64(wrapped)!!.toList())
    }

    @Test fun `decodeBase64 returns null for malformed input rather than throwing`() {
        assertEquals(null, SimpleperfCommands.decodeBase64(listOf("a")))
        assertEquals(null, SimpleperfCommands.decodeBase64(listOf("====")))
    }
}

private class FakeShell(private val responses: Map<String, List<String>>) {
    val commandsRun = mutableListOf<String>()
    fun run(command: String): List<String> {
        commandsRun += command
        return responses[command] ?: emptyList()
    }
}

class SimpleperfBackendTest {
    @Test fun `isReady is false before prepare, and true once the binary is found`() {
        val fake = FakeShell(mapOf(SimpleperfCommands.prepare("/bin/simpleperf", "/tmp") to listOf("yes")))
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        assertFalse(backend.isReady())
        backend.prepare()
        assertTrue(backend.isReady())
    }

    @Test fun `prepare leaves isReady false when the binary is not present`() {
        val fake = FakeShell(mapOf(SimpleperfCommands.prepare("/bin/simpleperf", "/tmp") to listOf("no")))
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        backend.prepare()
        assertFalse(backend.isReady())
    }

    @Test fun `record runs the capture and reports the captured size, only once ready`() {
        val fake = FakeShell(
            mapOf(
                SimpleperfCommands.prepare("/bin/simpleperf", "/tmp") to listOf("yes"),
                SimpleperfCommands.record("/bin/simpleperf", 1234, 10, "/tmp/perf.data") to emptyList(),
                SimpleperfCommands.readSize("/tmp/perf.data") to listOf("8192"),
            ),
        )
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        assertEquals(0L, backend.record())
        backend.prepare()
        assertEquals(8192L, backend.record())
    }

    @Test fun `cleanup removes the output file and turns isReady false`() {
        val fake = FakeShell(
            mapOf(
                SimpleperfCommands.prepare("/bin/simpleperf", "/tmp") to listOf("yes"),
                SimpleperfCommands.cleanup("/tmp/perf.data") to emptyList(),
            ),
        )
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        backend.prepare()
        backend.cleanup()
        assertFalse(backend.isReady())
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.cleanup("/tmp/perf.data")))
    }

    @Test fun `cancel is the same as cleanup`() {
        val fake = FakeShell(mapOf(SimpleperfCommands.cleanup("/tmp/perf.data") to emptyList()))
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        backend.cancel()
        assertFalse(backend.isReady())
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.cleanup("/tmp/perf.data")))
    }

    @Test fun `cleanup also removes the converted report file`() {
        val fake = FakeShell(emptyMap())
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data", "/tmp/perf.report")
        backend.cleanup()
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.cleanup("/tmp/perf.data")))
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.cleanup("/tmp/perf.report")))
    }

    @Test fun `captureFoldedProfile returns null when nothing was recorded`() {
        val fake = FakeShell(
            mapOf(
                SimpleperfCommands.prepare("/bin/simpleperf", "/tmp") to listOf("yes"),
                SimpleperfCommands.readSize("/tmp/perf.data") to listOf("0"),
            ),
        )
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        backend.prepare()
        assertEquals(null, backend.captureFoldedProfile())
    }

    @Test fun `captureFoldedProfile records, converts and decodes a real report-sample file end to end`() {
        // A minimal, hand-encoded, real protobuf report-sample file, pulled back as base64 through the shell --
        // the same byte-level fixture SimpleperfReportSampleTest builds and verifies in isolation.
        fun varint(v: Long): ByteArray {
            var x = v; val out = mutableListOf<Byte>()
            while (true) { val b = (x and 0x7F).toInt(); x = x ushr 7; if (x == 0L) { out += b.toByte(); return out.toByteArray() }; out += (b or 0x80).toByte() }
        }
        fun tag(f: Int, w: Int) = varint(((f.toLong()) shl 3) or w.toLong())
        fun lenDelim(f: Int, c: ByteArray) = tag(f, 2) + varint(c.size.toLong()) + c
        fun str(f: Int, s: String) = lenDelim(f, s.toByteArray(Charsets.UTF_8))
        fun varintField(f: Int, v: Long) = tag(f, 0) + varint(v)
        val fileRecord = lenDelim(3, varintField(1, 0) + str(3, "leaf_fn") + str(3, "root_fn"))
        val threadRecord = lenDelim(4, varintField(1, 100) + str(3, "main"))
        val callchainLeaf = lenDelim(3, varintField(2, 0) + varintField(3, 0))
        val callchainRoot = lenDelim(3, varintField(2, 0) + varintField(3, 1))
        val sampleBody = varintField(2, 100) + callchainLeaf + callchainRoot + varintField(4, 10) + varintField(5, 0)
        val sampleRecord = lenDelim(1, sampleBody)
        val out = java.io.ByteArrayOutputStream()
        out.write("SIMPLEPERF".toByteArray(Charsets.US_ASCII)); out.write(1); out.write(0)
        for (record in listOf(fileRecord, threadRecord, sampleRecord)) {
            val size = record.size
            out.write(size and 0xFF); out.write((size shr 8) and 0xFF); out.write((size shr 16) and 0xFF); out.write((size shr 24) and 0xFF)
            out.write(record)
        }
        out.write(0); out.write(0); out.write(0); out.write(0)
        val reportBytes = out.toByteArray()
        val reportBase64 = java.util.Base64.getEncoder().encodeToString(reportBytes)

        val fake = FakeShell(
            mapOf(
                SimpleperfCommands.prepare("/bin/simpleperf", "/tmp") to listOf("yes"),
                SimpleperfCommands.readSize("/tmp/perf.data") to listOf("4096"),
                SimpleperfCommands.readBase64("/tmp/perf.data.report") to listOf(reportBase64),
            ),
        )
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        backend.prepare()
        assertEquals("main;root_fn 10", backend.captureFoldedProfile())
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.reportSample("/bin/simpleperf", "/tmp/perf.data", "/tmp/perf.data.report")))
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.cleanup("/tmp/perf.data")))
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.cleanup("/tmp/perf.data.report")))
    }

    @Test fun `captureFoldedProfile cleans temporary files when capture fails`() {
        val fake = FakeShell(
            mapOf(
                SimpleperfCommands.prepare("/bin/simpleperf", "/tmp") to listOf("yes"),
                SimpleperfCommands.readSize("/tmp/perf.data") to listOf("4096"),
                SimpleperfCommands.readBase64("/tmp/perf.data.report") to listOf("not base64"),
            ),
        )
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        backend.prepare()

        assertEquals(null, backend.captureFoldedProfile())
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.cleanup("/tmp/perf.data")))
        assertTrue(fake.commandsRun.contains(SimpleperfCommands.cleanup("/tmp/perf.data.report")))
        assertFalse(backend.isReady())
    }

    @Test fun `captureFoldedProfile converts shell exceptions into a failed result and still cleans up`() {
        val commands = mutableListOf<String>()
        val backend = SimpleperfBackend(
            shell = { command ->
                commands += command
                if (command == SimpleperfCommands.prepare("/bin/simpleperf", "/tmp")) listOf("yes")
                else if (command == SimpleperfCommands.readSize("/tmp/perf.data")) throw IllegalStateException("shell failed")
                else emptyList()
            },
            binaryPath = "/bin/simpleperf",
            pid = 1234,
            durationSeconds = 10,
            outputPath = "/tmp/perf.data",
        )
        backend.prepare()

        assertEquals(null, backend.captureFoldedProfile())
        assertTrue(commands.contains(SimpleperfCommands.cleanup("/tmp/perf.data")))
        assertTrue(commands.contains(SimpleperfCommands.cleanup("/tmp/perf.data.report")))
        assertFalse(backend.isReady())
    }
}
