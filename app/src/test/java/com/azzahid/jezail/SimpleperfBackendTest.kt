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
        val fake = FakeShell(mapOf(SimpleperfCommands.locate("/bin/simpleperf") to listOf("yes")))
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        assertFalse(backend.isReady())
        backend.prepare()
        assertTrue(backend.isReady())
    }

    @Test fun `prepare leaves isReady false when the binary is not present`() {
        val fake = FakeShell(mapOf(SimpleperfCommands.locate("/bin/simpleperf") to listOf("no")))
        val backend = SimpleperfBackend(fake::run, "/bin/simpleperf", 1234, 10, "/tmp/perf.data")
        backend.prepare()
        assertFalse(backend.isReady())
    }

    @Test fun `record runs the capture and reports the captured size, only once ready`() {
        val fake = FakeShell(
            mapOf(
                SimpleperfCommands.locate("/bin/simpleperf") to listOf("yes"),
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
                SimpleperfCommands.locate("/bin/simpleperf") to listOf("yes"),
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
}
