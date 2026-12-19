package com.azzahid.jezail.features.managers

import com.azzahid.jezail.core.data.models.CallCollector
import com.azzahid.jezail.core.data.models.CallEntry
import com.azzahid.jezail.core.data.models.CaptureConfig
import com.azzahid.jezail.core.data.models.CaptureLine
import com.azzahid.jezail.core.data.models.CaptureLineParser

/** A running capture process; [close] ends it and releases its shell. */
internal interface CaptureProcess {
    fun close()
}

/** Starts a long-running root command and streams its output. A seam: production uses its own libsu root shell, tests a fake. */
internal interface CaptureLauncher {
    fun launch(command: String, onLine: (String) -> Unit, onExit: () -> Unit): CaptureProcess
}

/** Where a capture stands. [Failed] and [Ended] keep their reason until the next start. */
sealed interface CaptureState {
    data object Idle : CaptureState
    data class Running(val pid: Int, val hooks: Int?) : CaptureState
    data class Ended(val reason: String) : CaptureState
    data class Failed(val reason: String) : CaptureState
}

/**
 * Call capture: runs the pinned `frida-inject` as root against one app process, with the compiled trace script and a validated
 * [CaptureConfig], and turns its stdout into [CallEntry] values. On-device only; no computer or Frida client is involved, and the Frida
 * server does not need to be running.
 *
 * Everything that can go wrong is refused before anything runs: no root, no verified inject binary, a bad configuration, or no such process.
 * One capture at a time. [stop] ends the injector, which unloads the script and reverts its hooks, and removes the script file.
 */
internal class FridaCapture(
    private val shell: ShellRunner,
    private val launcher: CaptureLauncher,
    private val binaryPath: String,
    /** The compiled trace script (an app asset). */
    private val traceScript: () -> String,
    /** Writes [text] to the root-only script [path]. */
    private val writeScript: (path: String, text: String) -> Unit,
    private val injectVerified: () -> Boolean,
    private val audit: (event: String, outcome: String, detail: Map<String, String?>) -> Unit,
) {
    @Volatile
    var state: CaptureState = CaptureState.Idle
        private set

    private var process: CaptureProcess? = null

    /** Identifies one start; a late line or exit from an earlier injector carries an older number and is ignored. */
    private var generation = 0L
    private var injectorPid: Int? = null
    private var collector: CallCollector? = null

    @Synchronized
    fun active(): Boolean = state is CaptureState.Running

    /** Calls seen so far this capture, and whether the cap or the script's rate limit dropped any. */
    @Synchronized
    fun collected(): Triple<List<CallEntry>, Boolean, Long> =
        collector?.let { Triple(it.entries(), it.truncated, it.scriptDropped) } ?: Triple(emptyList(), false, 0L)

    @Synchronized
    fun notes(): List<String> = collector?.notes().orEmpty()

    /**
     * Attach to [pid] and start capturing. Call times are relative to [sessionStartEpochMillis]. Each call is passed to [onCall] on the
     * capture's reader thread. Returns null when started, or why it was refused (state is then [CaptureState.Failed]).
     */
    @Synchronized
    fun start(pid: Int, config: CaptureConfig, sessionStartEpochMillis: Long, onCall: (CallEntry) -> Unit): String? {
        if (active()) return refuse("A capture is already running.")
        // Whatever an earlier capture left (a failed or ended one still holds its shell and its calls) goes before anything new starts.
        generation++
        runCatching { process?.close() }
        process = null
        injectorPid = null
        collector = null
        config.problem()?.let { return refuse(it) }
        if (pid <= 0) return refuse("No target process.")
        if (shell.run("id -u").out.firstOrNull()?.trim() != "0") return refuse("Root is needed.")
        if (!injectVerified()) return refuse("The Frida injector is not installed, or is not the pinned build.")
        if (!shell.run("test -d /proc/$pid").isSuccess) return refuse("The app is not running (no process $pid).")

        val script = try {
            config.scriptText(traceScript())
        } catch (e: Exception) {
            return refuse(e.message ?: "The capture script could not be prepared.")
        }
        val scriptPath = "$WORK_DIR/trace.js"
        try {
            if (!shell.run("mkdir -p $WORK_DIR && chown 0:0 /data/local/tmp/.jezail $WORK_DIR && chmod 700 /data/local/tmp/.jezail $WORK_DIR").isSuccess) return refuse("Could not create the capture directory.")
            writeScript(scriptPath, script)
        } catch (e: Exception) {
            return refuse("Could not write the capture script: ${e.message ?: e.javaClass.simpleName}")
        }

        // An injector left behind by an earlier run of the app (process death) would hook the same target twice.
        runCatching { shell.run("pkill -f ${FridaCommands.quote(FridaCommands.processPattern(binaryPath))}") }
        val calls = CallCollector(sessionStartEpochMillis)
        collector = calls
        val mine = generation
        var first = true
        state = CaptureState.Running(pid, null)
        audit("frida.capture.start", "success", mapOf("pid" to pid.toString(), "javaTargets" to config.javaMethods.size.toString(), "network" to config.network.toString()))
        process = launcher.launch(
            command = "echo \$\$; exec ${FridaCommands.quote(binaryPath)} -p $pid -s ${FridaCommands.quote(scriptPath)}",
            onLine = { raw ->
                synchronized(this) {
                    if (mine != generation) return@synchronized
                    if (first) {
                        first = false
                        injectorPid = raw.trim().toIntOrNull()
                        if (injectorPid != null) return@synchronized
                    }
                    when (val line = CaptureLineParser.parse(raw)) {
                        is CaptureLine.Call -> {
                            val hooks = line.fields["hooks"]?.toIntOrNull()
                            if (line.kind == com.azzahid.jezail.core.data.models.CallKind.STATUS && hooks != null) {
                                state = CaptureState.Running(pid, hooks)
                            }
                            calls.accept(line)?.let(onCall)
                        }
                        is CaptureLine.Failure -> if (state is CaptureState.Running) {
                            state = CaptureState.Failed(line.text)
                            // The script is broken: end the injector so nothing keeps running unobserved.
                            injectorPid?.let { shell.run("grep -qa frida-inject /proc/$it/cmdline && kill $it") }
                            runCatching { process?.close() }
                        }
                        else -> Unit
                    }
                }
            },
            onExit = {
                synchronized(this) {
                    if (mine != generation) return@synchronized
                    runCatching { process?.close() }
                    if (state is CaptureState.Running) state = CaptureState.Ended("The injector stopped (the app may have exited).")
                    audit("frida.capture.exit", "success", mapOf("pid" to pid.toString()))
                }
            },
        )
        return null
    }

    /** End the capture: stop the injector (which reverts the hooks) and remove the script. Safe to call when nothing runs. */
    @Synchronized
    fun stop() {
        generation++
        val pidToKill = injectorPid
        // Only a process that is still the injector: the id could have been reused if it already exited.
        if (pidToKill != null) shell.run("grep -qa frida-inject /proc/$pidToKill/cmdline && kill $pidToKill")
        runCatching { process?.close() }
        process = null
        injectorPid = null
        runCatching { shell.run("rm -f $WORK_DIR/trace.js") }
        if (state is CaptureState.Running) state = CaptureState.Idle
        audit("frida.capture.stop", "success", emptyMap())
    }

    private fun refuse(reason: String): String {
        state = CaptureState.Failed(reason)
        audit("frida.capture.start", "refused", mapOf("reason" to reason))
        return reason
    }

    companion object {
        const val WORK_DIR = "/data/local/tmp/.jezail/capture"
    }
}
