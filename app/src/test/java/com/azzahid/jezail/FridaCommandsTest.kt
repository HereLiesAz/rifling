package com.azzahid.jezail

import com.azzahid.jezail.core.api.ALL_INTERFACES_HOST
import com.azzahid.jezail.features.managers.FridaCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** P0.4: the Frida server listens on loopback and nothing configurable can inject shell syntax. */
class FridaCommandsTest {

    private val path = "/data/local/tmp/.jezail/frida/frida-server"

    @Test
    fun `binary names are an allowlist`() {
        assertTrue(FridaCommands.isValidBinaryName("frida-server"))
        assertTrue(FridaCommands.isValidBinaryName("frida_server-17.31.1"))
        listOf("", " ", "a b", "x;reboot", "x&&id", "\$(id)", "`id`", "a'b", "../x", "..", ".", "a/b", "-rf", "x\ny", "a".repeat(65))
            .forEach { assertFalse("'$it' must be rejected", FridaCommands.isValidBinaryName(it)) }
    }

    @Test
    fun `requireValidBinaryName rejects injection`() {
        try {
            FridaCommands.requireValidBinaryName("frida-server; reboot")
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `ports outside the unprivileged range are rejected`() {
        assertEquals(27042, FridaCommands.requireValidPort(27042))
        listOf(-1, 0, 80, 1023, 65536, Int.MAX_VALUE).forEach {
            try {
                FridaCommands.requireValidPort(it)
                fail("port $it must be rejected")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `start command listens on loopback by default`() {
        val cmd = FridaCommands.startCommand(path, 27042)
        assertTrue(cmd, cmd.contains("-l 127.0.0.1:27042"))
        assertFalse(cmd, cmd.contains("0.0.0.0"))
    }

    @Test
    fun `all interfaces only when passed explicitly`() {
        assertTrue(FridaCommands.startCommand(path, 27042, ALL_INTERFACES_HOST).contains("-l 0.0.0.0:27042"))
    }

    @Test
    fun `arbitrary listen addresses are refused`() {
        try {
            FridaCommands.startCommand(path, 27042, "10.0.0.5; id")
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `quote neutralises single quotes`() {
        assertEquals("'abc'", FridaCommands.quote("abc"))
        assertEquals("'a'\\''b'", FridaCommands.quote("a'b"))
    }

    @Test
    fun `process pattern is anchored to the exact binary path`() {
        val p = FridaCommands.processPattern(path)
        assertEquals("^/data/local/tmp/\\.jezail/frida/frida-server( |$)", p)
        val re = Regex(p)
        assertTrue(re.containsMatchIn("$path -l 127.0.0.1:27042"))
        assertTrue(re.containsMatchIn(path))
        assertFalse(re.containsMatchIn("/system/bin/sh -c $path"))
        assertFalse(re.containsMatchIn("${path}x -l 1"))
        assertFalse(re.containsMatchIn("/data/local/tmp/xjezail/frida/frida-server"))
    }

    @Test
    fun `the status command proposes candidates with the quoted anchored pattern`() {
        assertTrue(FridaCommands.isRunningCommand(path).startsWith("pgrep -f '^"))
    }

    @Test
    fun `processes are ended by validated id and never by name pattern`() {
        assertEquals("kill 4242", FridaCommands.killCommand(4242))
        assertEquals("kill -9 4242", FridaCommands.killCommand(4242, force = true))
        for (bad in listOf(-1, 0, 1, 4_194_305, Int.MAX_VALUE)) {
            org.junit.Assert.assertThrows("$bad", IllegalArgumentException::class.java) { FridaCommands.killCommand(bad) }
            org.junit.Assert.assertThrows("$bad", IllegalArgumentException::class.java) { FridaCommands.cmdlineCommand(bad) }
        }
        assertEquals("tr '\\0' ' ' < /proc/4242/cmdline", FridaCommands.cmdlineCommand(4242))
    }

    @Test
    fun `pgrep output is parsed into distinct in-range ids`() {
        assertEquals(listOf(4242, 77), FridaCommands.parsePids(listOf("4242", " 77 ", "4242", "abc", "0", "1", "-5", "99999999999", "")))
    }

    @Test
    fun `a command line matches only the exact binary path with or without arguments`() {
        assertTrue(FridaCommands.cmdlineMatches(path, "$path "))
        assertTrue(FridaCommands.cmdlineMatches(path, "$path -l 127.0.0.1:27042 "))
        assertFalse(FridaCommands.cmdlineMatches(path, "${path}x -l 1"))
        assertFalse(FridaCommands.cmdlineMatches(path, "/system/bin/sh -c $path"))
        assertFalse(FridaCommands.cmdlineMatches(path, ""))
    }

    @Test fun `the install directory restriction touches only the two directories under the tmp root`() {
        assertEquals("chown 0:0 '/data/local/tmp/.jezail' '/data/local/tmp/.jezail/frida' && chmod 700 '/data/local/tmp/.jezail' '/data/local/tmp/.jezail/frida'",
            FridaCommands.restrictInstallDirCommand("/data/local/tmp/.jezail/frida/frida-server"))
        for (bad in listOf("/system/bin/frida-server", "/data/local/tmp/frida-server", "/data/local/tmp/../../system/x/y")) {
            org.junit.Assert.assertThrows(bad, IllegalArgumentException::class.java) { FridaCommands.restrictInstallDirCommand(bad) }
        }
    }
}
