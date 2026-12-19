package com.azzahid.jezail

import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.features.managers.FridaManager
import com.azzahid.jezail.features.managers.FridaPin
import com.azzahid.jezail.features.managers.ShellResult
import com.azzahid.jezail.features.managers.ShellRunner
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** P0.4 / P0.5: the Frida lifecycle itself, driven through a fake root shell. */
class FridaManagerTest {

    private val ok = ShellResult(true, emptyList(), emptyList(), 0)
    private val fail = ShellResult(false, emptyList(), emptyList(), 1)
    private val commands = mutableListOf<String>()
    private var sleeps = 0
    private val binary = "/data/local/tmp/.jezail/frida/frida-server"

    /** Records every command; a multi-command call succeeds only when every command does. */
    private fun fakeShell(responder: (String) -> ShellResult) = ShellRunner { cmds ->
        cmds.forEach { commands += it }
        val results = cmds.map(responder)
        results.firstOrNull { !it.isSuccess } ?: results.last()
    }

    private fun installed(binarySha: String = FridaPin.builds["arm64"]!!.binarySha256, running: () -> Boolean = { false }): ShellRunner {
        var current = false // one answer per pgrep, so the command-line check that follows agrees with it
        return fakeShell { cmd ->
            when {
                cmd.startsWith("getprop") -> ShellResult(true, listOf("arm64-v8a"), emptyList(), 0)
                cmd.startsWith("sha256sum") -> ShellResult(true, listOf("$binarySha  $binary"), emptyList(), 0)
                cmd.startsWith("pgrep") -> { current = running(); if (current) ShellResult(true, listOf("4242"), emptyList(), 0) else fail }
                cmd.startsWith("tr ") && cmd.contains("/proc/4242/") ->
                    if (current) ShellResult(true, listOf("$binary "), emptyList(), 0) else fail
                else -> ok
            }
        }
    }

    @Before
    fun setup() {
        mockkObject(Preferences)
        every { Preferences.fridaBinaryName } returns "frida-server"
        every { Preferences.fridaPort } returns 27042
        every { Preferences.exposeLan } returns false
        FridaManager.binaryExists = { true }
        FridaManager.sleeper = { sleeps++ }
        FridaManager.trackedPid = null
    }

    @After
    fun teardown() {
        unmockkObject(Preferences)
        FridaManager.shell = com.azzahid.jezail.features.managers.LibsuShellRunner
        FridaManager.sleeper = { Thread.sleep(it) }
        FridaManager.binaryExists = { it.exists() }
        FridaManager.trackedPid = null
    }

    @Test
    fun `start refuses when a server is already running and launches nothing`() {
        FridaManager.shell = installed(running = { true })
        assertThrows(IllegalStateException::class.java) { FridaManager.start() }
        assertTrue(commands.none { it.startsWith("nohup") || it.startsWith("chmod +x") })
    }

    @Test
    fun `start refuses a binary that is not the pinned build`() {
        FridaManager.shell = installed(binarySha = "f".repeat(64))
        assertThrows(SecurityException::class.java) { FridaManager.start() }
        assertTrue(commands.none { it.startsWith("nohup") || it.startsWith("chmod +x") })
    }

    @Test
    fun `start refuses when the integrity tool yields nothing parseable`() {
        FridaManager.shell = fakeShell { cmd ->
            when {
                cmd.startsWith("getprop") -> ShellResult(true, listOf("arm64-v8a"), emptyList(), 0)
                cmd.startsWith("sha256sum") -> ShellResult(false, emptyList(), listOf("sha256sum: not found"), 127)
                else -> fail
            }
        }
        assertThrows(SecurityException::class.java) { FridaManager.start() }
        assertTrue(commands.none { it.startsWith("nohup") })
    }

    @Test
    fun `a verified start verifies first, then launches on loopback`() {
        FridaManager.shell = installed()
        FridaManager.start()
        val order = commands.map { it.substringBefore(' ') }
        assertTrue(order.indexOf("pgrep") < order.indexOf("sha256sum"))
        assertTrue(order.indexOf("sha256sum") < order.indexOf("nohup"))
        val launch = commands.single { it.startsWith("nohup") }
        assertEquals("nohup '$binary' -l 127.0.0.1:27042 &", launch)
    }

    @Test
    fun `the unauthenticated server never listens off loopback, whatever the network switch says`() {
        every { Preferences.exposeLan } returns true
        FridaManager.shell = installed()
        FridaManager.start()
        val launch = commands.single { it.startsWith("nohup") }
        assertTrue(launch.contains("-l 127.0.0.1:27042"))
        assertTrue(!launch.contains("0.0.0.0"))
    }

    @Test
    fun `a bad binary name reaches no shell command`() {
        every { Preferences.fridaBinaryName } returns "x; reboot"
        FridaManager.shell = installed()
        assertThrows(IllegalArgumentException::class.java) { FridaManager.start() }
        assertThrows(IllegalArgumentException::class.java) { FridaManager.stop() }
        assertTrue(commands.toString(), commands.isEmpty())
    }

    @Test
    fun `an out-of-range port reaches no shell command`() {
        FridaManager.shell = installed()
        assertThrows(IllegalArgumentException::class.java) { FridaManager.start(80) }
        assertTrue(commands.toString(), commands.isEmpty())
    }

    @Test
    fun `start requires an installed binary`() {
        FridaManager.binaryExists = { false }
        FridaManager.shell = installed()
        assertThrows(IllegalArgumentException::class.java) { FridaManager.start() }
        assertTrue(commands.isEmpty())
    }

    @Test
    fun `stop reports success only when the process is gone`() {
        FridaManager.shell = installed(running = { false })
        assertTrue(FridaManager.stop())
        assertTrue("nothing to kill", commands.none { it.startsWith("kill") || it.startsWith("pkill") })
    }

    @Test
    fun `stop escalates and then reports failure when the process survives`() {
        FridaManager.shell = installed(running = { true })
        assertFalse(FridaManager.stop())
        assertTrue(commands.contains("kill 4242"))
        assertTrue(commands.contains("kill -9 4242"))
        assertTrue("polling must wait between checks", sleeps > 0)
    }

    @Test
    fun `stop succeeds after the process exits mid-poll`() {
        var checks = 0
        FridaManager.shell = installed(running = { ++checks < 4 })
        assertTrue(FridaManager.stop())
        assertTrue(commands.none { it.startsWith("kill -9") })
        assertEquals(2, sleeps)
    }

    @Test
    fun `the binary path never leaves the install directory`() {
        assertEquals(File("/data/local/tmp/.jezail/frida"), FridaManager.fridaBinaryPath.parentFile)
    }

    @Test fun `stopping in the background runs the stop off the calling thread and waits for nothing`() {
        val caller = Thread.currentThread()
        var ranOn: Thread? = null
        FridaManager.stopInBackground { ranOn = Thread.currentThread(); true }.join()
        assertTrue(ranOn != null && ranOn !== caller)
    }

    @Test fun `a failing background stop never reaches the caller`() {
        var attempts = 0
        FridaManager.stopInBackground { attempts++; throw IllegalStateException("shell gone") }.join()
        FridaManager.stopInBackground { attempts++; false }.join()
        assertEquals(2, attempts)
    }

    @Test fun `the default background stop runs the real stop sequence through the shell`() {
        FridaManager.shell = installed(running = { false })
        FridaManager.stopInBackground().join()
        assertTrue(commands.any { it.startsWith("pgrep") })
    }

    @Test fun `start restricts the install directory before it verifies and launches`() {
        FridaManager.shell = installed()
        FridaManager.start()
        val restrict = commands.indexOfFirst { it.startsWith("chown 0:0") && it.contains("chmod 700") }
        val verify = commands.indexOfFirst { it.startsWith("sha256sum") }
        val launch = commands.indexOfFirst { it.startsWith("nohup") }
        assertTrue(restrict in 0 until verify && verify < launch)
        assertTrue(commands[restrict].contains("'/data/local/tmp/.jezail'") && commands[restrict].contains("'/data/local/tmp/.jezail/frida'"))
    }

    @Test fun `a failing permission change does not stop a verified start`() {
        FridaManager.shell = fakeShell { cmd ->
            when {
                cmd.startsWith("chmod 700") -> fail
                cmd.startsWith("getprop") -> ShellResult(true, listOf("arm64-v8a"), emptyList(), 0)
                cmd.startsWith("sha256sum") -> ShellResult(true, listOf("${FridaPin.builds["arm64"]!!.binarySha256}  $binary"), emptyList(), 0)
                cmd.startsWith("pgrep") -> fail
                else -> ok
            }
        }
        FridaManager.start()
        assertTrue(commands.any { it.startsWith("nohup") })
    }

    /** A server that really starts and ends with the commands it is sent, so the pid flow can be followed end to end. */
    private fun stateful(cmdlineOf: (Int) -> String = { "$binary " }): ShellRunner {
        var alive = false
        return fakeShell { cmd ->
            when {
                cmd.startsWith("getprop") -> ShellResult(true, listOf("arm64-v8a"), emptyList(), 0)
                cmd.startsWith("sha256sum") -> ShellResult(true, listOf("${FridaPin.builds["arm64"]!!.binarySha256}  $binary"), emptyList(), 0)
                cmd.startsWith("nohup") -> { alive = true; ok }
                cmd.startsWith("pgrep") -> if (alive) ShellResult(true, listOf("4242"), emptyList(), 0) else fail
                cmd.startsWith("tr ") -> if (alive) ShellResult(true, listOf(cmdlineOf(4242)), emptyList(), 0) else fail
                cmd == "kill 4242" || cmd == "kill -9 4242" -> { alive = false; ok }
                else -> ok
            }
        }
    }

    @Test
    fun `start tracks the process id and stop ends exactly that process, never by name`() {
        FridaManager.shell = stateful()
        FridaManager.start()
        assertEquals(4242, FridaManager.trackedPid)
        assertTrue(FridaManager.stop())
        assertEquals(null, FridaManager.trackedPid)
        assertTrue(commands.contains("kill 4242"))
        assertTrue(commands.toString(), commands.none { it.startsWith("pkill") || it.startsWith("killall") })
        assertTrue(commands.none { it.startsWith("kill -9") })
    }

    @Test
    fun `a server found after an app restart is confirmed by its command line and then ended by id`() {
        val shell = stateful()
        FridaManager.shell = shell
        FridaManager.start()
        FridaManager.trackedPid = null // the app restarted: only the process remains
        commands.clear()
        assertTrue(FridaManager.stop())
        assertTrue(commands.any { it.startsWith("pgrep") })
        assertTrue(commands.contains("kill 4242"))
    }

    @Test
    fun `a recycled id that belongs to another program is never killed`() {
        FridaManager.shell = stateful(cmdlineOf = { "/system/bin/other-daemon --flag " })
        FridaManager.trackedPid = 4242
        // The stateful fake only shows a process once launched; launch it directly.
        FridaManager.shell.run("nohup x &")
        assertTrue(FridaManager.stop())
        assertTrue(commands.toString(), commands.none { it.startsWith("kill") })
        assertEquals(null, FridaManager.trackedPid)
    }

    @Test
    fun `a stale tracked id for a process that exited is dropped`() {
        FridaManager.shell = stateful()
        FridaManager.trackedPid = 4242 // nothing was ever launched in this fake
        assertTrue(FridaManager.stop())
        assertEquals(null, FridaManager.trackedPid)
        assertTrue(commands.none { it.startsWith("kill") })
    }

    @Test
    fun `a start whose process never appears still succeeds and leaves the id unknown`() {
        FridaManager.shell = installed(running = { false })
        FridaManager.start()
        assertEquals(null, FridaManager.trackedPid)
        assertTrue(sleeps > 0)
    }
}
