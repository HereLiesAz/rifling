package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.CallCollector
import com.azzahid.jezail.core.data.models.CallEntry
import com.azzahid.jezail.core.data.models.CallKind
import com.azzahid.jezail.core.data.models.CaptureConfig
import com.azzahid.jezail.core.data.models.CaptureLine
import com.azzahid.jezail.core.data.models.CaptureLineParser
import com.azzahid.jezail.features.managers.CaptureLauncher
import com.azzahid.jezail.features.managers.CaptureProcess
import com.azzahid.jezail.features.managers.CaptureState
import com.azzahid.jezail.features.managers.FridaCapture
import com.azzahid.jezail.features.managers.FridaPin
import com.azzahid.jezail.features.managers.ShellResult
import com.azzahid.jezail.features.managers.ShellRunner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Call capture: the script's output lines, the configuration, the collector and the controller, without a device. */
class FridaCaptureTest {

    // ---- the output lines (the first four are real output of the trace script, run by frida-inject against a Linux process) ----

    @Test
    fun aNativeConnectLineBecomesACall() {
        val line = CaptureLineParser.parse("""RIFLING:{"k":"net","via":"connect","addr":"127.0.0.1:9","t":1797365044751}""")
        line as CaptureLine.Call
        assertEquals(CallKind.NET, line.kind)
        assertEquals(1797365044751L, line.epochMillis)
        assertEquals("connect 127.0.0.1:9 (connect)", CaptureLineParser.summary(line.kind, line.fields))
    }

    @Test
    fun aLookupLineBecomesACall() {
        val line = CaptureLineParser.parse("""RIFLING:{"k":"dns","via":"getaddrinfo","host":"example.invalid","t":1797365044752}""") as CaptureLine.Call
        assertEquals("lookup example.invalid (getaddrinfo)", CaptureLineParser.summary(line.kind, line.fields))
    }

    @Test
    fun theStatusLineCarriesTheHookCount() {
        val line = CaptureLineParser.parse("""RIFLING:{"k":"status","msg":"ready","hooks":2,"java":false,"t":1797365023443}""") as CaptureLine.Call
        assertEquals(CallKind.STATUS, line.kind)
        assertEquals("2", line.fields["hooks"])
    }

    @Test
    fun aJavaCallReadsAsAMethodCall() {
        val line = CaptureLineParser.parse(
            """RIFLING:{"k":"java","cls":"java.net.URL","m":"openConnection","args":["https://x.test/a"],"ret":"conn","t":5}"""
        ) as CaptureLine.Call
        assertEquals("java.net.URL.openConnection(https://x.test/a) -> conn", CaptureLineParser.summary(line.kind, line.fields))
    }

    @Test
    fun anHttpCallReadsAsARequest() {
        val line = CaptureLineParser.parse("""RIFLING:{"k":"http","via":"okhttp","method":"GET","url":"https://x.test/","t":5}""") as CaptureLine.Call
        assertEquals("GET https://x.test/ (okhttp)", CaptureLineParser.summary(line.kind, line.fields))
    }

    @Test
    fun otherOutputIsNeverACall() {
        assertNull(CaptureLineParser.parse(""))
        assertNull(CaptureLineParser.parse("   "))
        assertTrue(CaptureLineParser.parse("Spawned process 123") is CaptureLine.Other)
        assertTrue(CaptureLineParser.parse("""RIFLING:{"k":"unknown","t":1}""") is CaptureLine.Other)
        assertTrue("an event without a time is not half-filled", CaptureLineParser.parse("""RIFLING:{"k":"net","addr":"1.2.3.4:5"}""") is CaptureLine.Other)
        assertTrue(CaptureLineParser.parse("RIFLING:{not json") is CaptureLine.Other)
        assertTrue(CaptureLineParser.parse("x".repeat(CaptureLineParser.MAX_LINE + 1)) is CaptureLine.Other)
    }

    @Test
    fun aScriptErrorIsAFailure() {
        val line = CaptureLineParser.parse("""{"type":"error","description":"ReferenceError: 'x' is not defined","stack":"..."}""")
        assertEquals(CaptureLine.Failure("ReferenceError: 'x' is not defined"), line)
    }

    @Test
    fun aSendMessageThatIsNotAnErrorIsOther() {
        assertTrue(CaptureLineParser.parse("""{"type":"send","payload":{"a":1}}""") is CaptureLine.Other)
    }

    @Test
    fun longFieldsAreClipped() {
        val line = CaptureLineParser.parse("""RIFLING:{"k":"http","url":"${"u".repeat(1000)}","t":5}""") as CaptureLine.Call
        assertEquals(CaptureLineParser.MAX_FIELD, line.fields.getValue("url").length)
    }

    // ---- the configuration ------------------------------------------------------------------------------------------------

    @Test
    fun theDefaultConfigurationWatchesTheNetwork() {
        assertNull(CaptureConfig().problem())
    }

    @Test
    fun aConfigurationNeedsSomethingToWatch() {
        assertNotNull(CaptureConfig(network = false).problem())
        assertNull(CaptureConfig(javaMethods = listOf("a.B"), network = false).problem())
    }

    @Test
    fun javaTargetsAreClassesOrClassBangMethod() {
        for (good in listOf("java.net.URL", "okhttp3.RealCall!execute", "a.B\$C!*", "com.x.Y!m1")) {
            assertNull(good, CaptureConfig(javaMethods = listOf(good)).problem())
        }
        for (bad in listOf("", "a b", "a.B!", "a;b", "a.B!c!d", "a.B\"; evil()", "a.B\nc", "../x", "a.B!c()")) {
            assertNotNull("\"$bad\" should be refused", CaptureConfig(javaMethods = listOf(bad)).problem())
        }
    }

    @Test
    fun tooManyTargetsAreRefused() {
        assertNotNull(CaptureConfig(javaMethods = List(CaptureConfig.MAX_SPECS + 1) { "a.B$it" }).problem())
    }

    @Test
    fun theScriptStartsWithTheConfigurationAsJson() {
        val text = CaptureConfig(javaMethods = listOf("a.B!c"), network = false, returns = true).scriptText("/*trace*/")
        assertTrue(text.startsWith("globalThis.RIFLING_CONFIG = "))
        assertTrue(text.endsWith(";\n/*trace*/"))
        val json = Json.parseToJsonElement(text.removePrefix("globalThis.RIFLING_CONFIG = ").substringBefore(";\n/*trace*/")).jsonObject
        assertEquals("true", json.getValue("returns").jsonPrimitive.content)
        assertEquals("false", json.getValue("network").jsonPrimitive.content)
    }

    @Test
    fun anInvalidConfigurationNeverMakesAScript() {
        assertThrows(IllegalArgumentException::class.java) { CaptureConfig(javaMethods = listOf("a;b")).scriptText("x") }
    }

    // ---- the collector ----------------------------------------------------------------------------------------------------

    private fun call(kind: CallKind, t: Long, vararg f: Pair<String, String>) = CaptureLine.Call(t, kind, mapOf(*f))

    @Test
    fun theCollectorKeepsCallsRelativeToTheSessionStart() {
        val collector = CallCollector(1000)
        val kept = collector.accept(call(CallKind.NET, 1250, "addr" to "1.2.3.4:443"))!!
        assertEquals(250L, kept.elapsedMillis)
        assertEquals("connect 1.2.3.4:443", kept.summary)
        assertNull("before the session", collector.accept(call(CallKind.NET, 999, "addr" to "x")))
        assertEquals(1, collector.entries().size)
    }

    @Test
    fun statusWarningsAndDropsAreNotCalls() {
        val collector = CallCollector(0)
        assertNull(collector.accept(call(CallKind.STATUS, 1, "msg" to "ready", "hooks" to "2")))
        assertNull(collector.accept(call(CallKind.WARNING, 2, "msg" to "no class a.B")))
        assertNull(collector.accept(call(CallKind.DROPPED, 3, "n" to "7")))
        assertNull(collector.accept(call(CallKind.DROPPED, 4, "n" to "5")))
        assertTrue(collector.entries().isEmpty())
        assertEquals(12L, collector.scriptDropped)
        assertEquals(listOf("capture ready, 2 hooks", "no class a.B"), collector.notes())
    }

    @Test
    fun theCollectorIsBounded() {
        val collector = CallCollector(0, maxEntries = 3)
        repeat(5) { collector.accept(call(CallKind.NET, it.toLong(), "addr" to "a$it")) }
        assertEquals(3, collector.entries().size)
        assertTrue(collector.truncated)
        assertEquals(listOf("connect a0", "connect a1", "connect a2"), collector.entries().map { it.summary })
    }

    @Test
    fun noteCountIsBounded() {
        val collector = CallCollector(0)
        repeat(100) { collector.accept(call(CallKind.WARNING, it.toLong(), "msg" to "w$it")) }
        assertEquals(CallCollector.MAX_NOTES, collector.notes().size)
    }

    // ---- the pin -----------------------------------------------------------------------------------------------------------

    @Test
    fun everyInjectBuildIsPinnedForTheSameAbisAsTheServer() {
        assertEquals(FridaPin.builds.keys, FridaPin.injectBuilds.keys)
        FridaPin.injectBuilds.values.forEach {
            assertTrue(Regex("^[0-9a-f]{64}$").matches(it.archiveSha256))
            assertTrue(Regex("^[0-9a-f]{64}$").matches(it.binarySha256))
        }
        assertEquals(
            "https://github.com/frida/frida/releases/download/${FridaPin.VERSION}/frida-inject-${FridaPin.VERSION}-android-arm64.xz",
            FridaPin.injectDownloadUrl("arm64"),
        )
    }

    // ---- the controller -----------------------------------------------------------------------------------------------------

    private class FakeShell(var root: Boolean = true, var processAlive: Boolean = true) : ShellRunner {
        val commands = ArrayList<String>()
        override fun run(vararg commands: String): ShellResult {
            val command = commands.joinToString(" ; ")
            this.commands += command
            return when {
                command == "id -u" -> ShellResult(true, listOf(if (root) "0" else "2000"), emptyList(), 0)
                command.startsWith("test -d /proc/") -> ShellResult(processAlive, emptyList(), emptyList(), if (processAlive) 0 else 1)
                else -> ShellResult(true, emptyList(), emptyList(), 0)
            }
        }
    }

    private class FakeLauncher : CaptureLauncher {
        var command: String? = null
        var onLine: (String) -> Unit = {}
        var onExit: () -> Unit = {}
        var closed = false
        override fun launch(command: String, onLine: (String) -> Unit, onExit: () -> Unit): CaptureProcess {
            this.command = command; this.onLine = onLine; this.onExit = onExit
            return object : CaptureProcess { override fun close() { closed = true } }
        }
    }

    private lateinit var shell: FakeShell
    private lateinit var launcher: FakeLauncher
    private var verified = true
    private var written: Pair<String, String>? = null
    private val audited = ArrayList<Triple<String, String, Map<String, String?>>>()
    private val calls = ArrayList<CallEntry>()

    private fun capture() = FridaCapture(
        shell = shell, launcher = launcher, binaryPath = "/data/local/tmp/.jezail/frida/frida-inject",
        traceScript = { "/*trace*/" }, writeScript = { path, text -> written = path to text },
        injectVerified = { verified }, audit = { e, o, d -> audited += Triple(e, o, d) },
    )

    @Before
    fun setUp() {
        shell = FakeShell(); launcher = FakeLauncher(); verified = true; written = null; audited.clear(); calls.clear();
    }

    @Test
    fun startingWritesTheScriptAndRunsTheInjectorAgainstThePid() {
        val capture = capture()
        assertNull(capture.start(4321, CaptureConfig(javaMethods = listOf("a.B")), 1_000L, calls::add))
        assertEquals("/data/local/tmp/.jezail/capture/trace.js", written!!.first)
        assertTrue(written!!.second.startsWith("globalThis.RIFLING_CONFIG = "))
        assertTrue(written!!.second.endsWith("/*trace*/"))
        val command = launcher.command!!
        assertTrue(command, command.startsWith("echo \$\$; exec "))
        assertTrue(command, "-p 4321 " in command)
        assertTrue(command, "frida-inject" in command && "trace.js" in command)
        assertEquals(CaptureState.Running(4321, null), capture.state)
        assertEquals("start", audited.first().first.substringAfterLast('.'))
    }

    @Test
    fun theFirstLineIsTheInjectorPidAndEventsFlowToTheCallback() {
        val capture = capture()
        capture.start(4321, CaptureConfig(), 1_000L, calls::add)
        launcher.onLine("9876")
        launcher.onLine("""RIFLING:{"k":"status","msg":"ready","hooks":3,"java":true,"t":1001}""")
        launcher.onLine("""RIFLING:{"k":"net","via":"connect","addr":"10.0.0.2:443","t":1300}""")
        assertEquals(CaptureState.Running(4321, 3), capture.state)
        assertEquals(listOf("connect 10.0.0.2:443 (connect)"), calls.map { it.summary })
        assertEquals(300L, calls.single().elapsedMillis)
        assertEquals(listOf("capture ready, 3 hooks"), capture.notes())
    }

    @Test
    fun aScriptErrorFailsTheCaptureWithItsReason() {
        val capture = capture()
        capture.start(1, CaptureConfig(), 1_000L, calls::add)
        launcher.onLine("55")
        launcher.onLine("""{"type":"error","description":"TypeError: boom"}""")
        assertEquals(CaptureState.Failed("TypeError: boom"), capture.state)
    }

    @Test
    fun theInjectorExitingEndsTheCapture() {
        val capture = capture()
        capture.start(1, CaptureConfig(), 1_000L, calls::add)
        launcher.onExit()
        assertTrue(capture.state is CaptureState.Ended)
        assertFalse(capture.active())
    }

    @Test
    fun stoppingKillsOnlyTheInjectorRemovesTheScriptAndClosesTheShell() {
        val capture = capture()
        capture.start(1, CaptureConfig(), 1_000L, calls::add)
        launcher.onLine("9876")
        capture.stop()
        assertTrue(launcher.closed)
        assertEquals(CaptureState.Idle, capture.state)
        assertTrue(shell.commands.any { it == "grep -qa frida-inject /proc/9876/cmdline && kill 9876" })
        assertTrue(shell.commands.any { it == "rm -f /data/local/tmp/.jezail/capture/trace.js" })
    }

    @Test
    fun stoppingWhenNothingRunsIsHarmless() {
        capture().stop()
        assertTrue(shell.commands.none { it.startsWith("grep") })
    }

    @Test
    fun everyPreconditionIsRefusedBeforeAnythingRuns() {
        val refusals = listOf(
            { shell.root = false; "Root" },
            { verified = false; "injector" },
            { shell.processAlive = false; "not running" },
        )
        for (arrange in refusals) {
            setUp()
            val word = arrange()
            val reason = capture().start(1, CaptureConfig(), 1_000L, calls::add)
            assertTrue("$word: $reason", reason != null && word in reason)
            assertNull(launcher.command)
            assertNull(written)
        }
    }

    @Test
    fun aBadConfigurationOrPidIsRefused() {
        assertNotNull(capture().start(1, CaptureConfig(javaMethods = listOf("a;b")), 1_000L, calls::add))
        assertNull(launcher.command)
        assertNotNull(capture().start(0, CaptureConfig(), 1_000L, calls::add))
        assertNull(launcher.command)
    }

    @Test
    fun onlyOneCaptureRunsAtATime() {
        val capture = capture()
        assertNull(capture.start(1, CaptureConfig(), 1_000L, calls::add))
        assertEquals("A capture is already running.", capture.start(2, CaptureConfig(), 1_000L, calls::add))
    }

    @Test
    fun aRefusalIsAuditedAndLeavesAFailedState() {
        verified = false
        val capture = capture()
        capture.start(1, CaptureConfig(), 1_000L, calls::add)
        assertTrue(capture.state is CaptureState.Failed)
        assertEquals("refused", audited.last().second)
    }

    @Test
    fun aSecondCaptureNeverShowsTheFirstOnesCalls() {
        val capture = capture()
        capture.start(1, CaptureConfig(), 1_000L, calls::add)
        launcher.onLine("55")
        launcher.onLine("""RIFLING:{"k":"net","via":"connect","addr":"1.1.1.1:1","t":1100}""")
        capture.stop()
        shell.processAlive = false
        capture.start(2, CaptureConfig(), 5_000L, calls::add) // refused: no such process
        assertTrue("a refused start leaves no earlier calls behind", capture.collected().first.isEmpty())
    }

    @Test
    fun aLateExitFromAnEarlierInjectorDoesNotEndTheNewCapture() {
        val capture = capture()
        capture.start(1, CaptureConfig(), 1_000L, calls::add)
        val oldExit = launcher.onExit
        capture.stop()
        capture.start(2, CaptureConfig(), 2_000L, calls::add)
        oldExit()
        assertEquals(CaptureState.Running(2, null), capture.state)
    }

    @Test
    fun aFailedCaptureEndsItsInjectorAndShell() {
        val capture = capture()
        capture.start(1, CaptureConfig(), 1_000L, calls::add)
        launcher.onLine("77")
        launcher.onLine("""{"type":"error","description":"boom"}""")
        assertTrue(launcher.closed)
        assertTrue(shell.commands.any { it == "grep -qa frida-inject /proc/77/cmdline && kill 77" })
    }

    @Test
    fun aStartReapsInjectorsLeftByAnEarlierRun() {
        capture().start(1, CaptureConfig(), 1_000L, calls::add)
        assertTrue(shell.commands.any { it.startsWith("pkill -f ") })
    }
}
