package com.azzahid.jezail.core.services

import com.azzahid.jezail.core.api.ALL_INTERFACES_HOST
import com.azzahid.jezail.ui.model.AdbUi
import com.azzahid.jezail.ui.model.BridgeUiState
import com.azzahid.jezail.ui.model.FridaUi
import com.azzahid.jezail.ui.model.RootState
import com.azzahid.jezail.ui.model.ServerPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The saved settings the Bridge screen reads and writes. The saved values are the truth; nothing the service reports is written back. */
interface BridgeSettings {
    var serverPort: Int
    var exposeLan: Boolean
    var startOnBoot: Boolean
    var adbPort: Int
    val authPin: String
}

/** What the device can be asked. Every call may block (shell, disk): the repository calls them on its IO dispatcher, never on Main. */
interface BridgeDevice {
    /** True when root was granted. [fresh] drops a cached shell that was refused so Android asks again. */
    fun detectRoot(fresh: Boolean): Boolean

    /** Guarantee a pairing PIN exists. */
    fun ensureProvisioned()

    /** New PIN, tokens revoked, Frida stopped. */
    fun regeneratePin()

    fun adbRunning(): Boolean

    /** Throws when the daemon did not come up. */
    suspend fun adbStart(port: Int)

    /** Throws when the daemon is still running. */
    fun adbStop()

    fun frida(): FridaUi

    /** The Frida build this app pins; a constant, shown even without root. */
    val pinnedFridaVersion: String
}

/** Asking the foreground service to start or stop the server. The answer comes back on the report board, not as a return value. */
interface BridgeServiceControl {
    fun start(port: Int)
    fun stop()
}

/** A start or stop that was asked for and not yet answered. A report with [sinceSeq] or lower predates the request. */
data class PendingServer(val kind: Kind, val sinceSeq: Long, val id: Int) {
    enum class Kind { Start, Stop }
}

/** Everything the Bridge screen draws, plus what the shell needs to know about it. Immutable. */
data class BridgeModel(
    val root: RootState,
    val server: ServerPhase,
    /** `http://host:port` while the server runs. */
    val address: String?,
    /** The port the running server is bound to; null while it is not running. */
    val runningPort: Int?,
    /** Whether the running server is bound to all interfaces; null while it is not running. */
    val runningExposed: Boolean?,
    /** The saved port: the one the next start uses. */
    val port: Int,
    val exposed: Boolean,
    val startOnBoot: Boolean,
    val pin: String,
    val adb: AdbUi,
    val frida: FridaUi,
    val pending: PendingServer? = null,
) {
    /** The exposure setting differs from how the running server was started, so it applies only after a restart. */
    val restartPending: Boolean
        get() = server == ServerPhase.Running && runningExposed != null && runningExposed != exposed

    fun ui(): BridgeUiState = BridgeUiState(root, server, address, runningPort ?: port, exposed, startOnBoot, pin, adb, frida)

    /** Fold in what the service said. A report from before the pending request changes nothing: the request is still in flight. */
    internal fun withReport(report: ServerReport, address: String?): BridgeModel {
        val waiting = pending
        if (waiting != null && report.seq <= waiting.sinceSeq) return this
        val state = report.state
        val stillStarting = waiting?.kind == PendingServer.Kind.Start && state is ServerState.Starting
        return copy(
            server = phaseOf(state),
            address = if (state is ServerState.Running) address else null,
            runningPort = (state as? ServerState.Running)?.port,
            runningExposed = (state as? ServerState.Running)?.let { it.bindHost == ALL_INTERFACES_HOST },
            pending = if (stillStarting) waiting else null,
        )
    }

    internal companion object {
        fun phaseOf(state: ServerState): ServerPhase = when (state) {
            ServerState.Stopped -> ServerPhase.Stopped
            ServerState.Starting -> ServerPhase.Starting
            is ServerState.Running -> ServerPhase.Running
            is ServerState.Failed -> ServerPhase.Failed(state.reason)
        }
    }
}

/** Why a bridge port cannot be saved, or null when it can. Ports below 1024 are privileged; 65535 is the top. */
object BridgePorts {
    const val MIN = 1024
    const val MAX = 65535

    fun problem(port: Int): String? =
        if (port in MIN..MAX) null else "Enter a whole number from $MIN to $MAX."
}

/** Why ADB over TCP cannot be started now, or null when it can. Enforced here, not only by blocking the button. */
internal fun adbStartBlock(root: RootState, exposed: Boolean): String? = when {
    root != RootState.Granted -> "Root is needed to start ADB over TCP."
    !exposed -> "Turn on \"Reachable from other devices\" first: ADB over TCP is reachable from the network."
    else -> null
}

internal fun serverStartBlock(root: RootState): String? = when (root) {
    RootState.Granted -> null
    RootState.Checking -> "Still checking for root. Try again in a moment."
    RootState.Missing -> "Root is needed to start the bridge. Grant it, then check again."
}

internal fun adbFailure(action: String, error: Throwable): String =
    "Could not $action ADB over TCP: ${error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "unknown error"}."

/**
 * The state behind the Bridge screen. It exists so that the saved settings are the only source of truth for what the screen shows and
 * what a start uses: the service's answer is read, never written back (the old binder reported a default port when stopped, and the
 * resume handler copied it over the saved one). Root detection and provisioning run on [io], with an observable [RootState] and an
 * explicit [recheckRoot]. ADB runs on [io] inside a try, and its failures become [AdbUi.error]. The service's start failures arrive as
 * [ServerPhase.Failed].
 *
 * Plain Kotlin: the device, the settings and the service are interfaces, so a test drives all of it with fakes.
 */
class BridgeRepository(
    private val settings: BridgeSettings,
    private val device: BridgeDevice,
    private val service: BridgeServiceControl,
    private val reports: StateFlow<ServerReport>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val deviceIp: () -> String,
    private val pendingTimeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) {
    private val state = MutableStateFlow(initial())
    val model: StateFlow<BridgeModel> = state.asStateFlow()

    private var rootJob: Job? = null
    private var nextPending = 0

    init {
        scope.launch { reports.collect { applyReport(it) } }
        checkRoot(fresh = false)
    }

    /** A small SharedPreferences read; the saved port is shown from the first frame, never a default. */
    private fun initial(): BridgeModel {
        val report = reports.value
        return BridgeModel(
            root = RootState.Checking,
            server = BridgeModel.phaseOf(report.state),
            address = null,
            runningPort = (report.state as? ServerState.Running)?.port,
            runningExposed = (report.state as? ServerState.Running)?.let { it.bindHost == ALL_INTERFACES_HOST },
            port = settings.serverPort,
            exposed = settings.exposeLan,
            startOnBoot = settings.startOnBoot,
            pin = "",
            adb = AdbUi(running = false, port = settings.adbPort),
            frida = FridaUi(running = false, port = null, version = device.pinnedFridaVersion),
        )
    }

    private suspend fun applyReport(report: ServerReport) {
        val running = report.state as? ServerState.Running
        val address = running?.let { addressOf(it) }
        state.update { it.withReport(report, address) }
    }

    private suspend fun addressOf(running: ServerState.Running): String =
        withContext(io) { "${ServerAddress.scheme(running.bindHost)}://${ServerAddress.reachable(running.bindHost, deviceIp)}:${running.port}" }

    // Root and provisioning ------------------------------------------------------------------------------------------

    /** Ask for root again. A refused shell is dropped first, so Android shows its prompt again. */
    fun recheckRoot() = checkRoot(fresh = true)

    private fun checkRoot(fresh: Boolean) {
        state.update { it.copy(root = RootState.Checking) }
        rootJob?.cancel()
        rootJob = scope.launch {
            val (root, pin) = withContext(io) {
                try {
                    device.ensureProvisioned()
                } catch (_: Exception) {
                    // A failed provisioning leaves the stored PIN as it is; root detection must still run.
                }
                val granted = runCatching { device.detectRoot(fresh) }.getOrDefault(false)
                granted to runCatching { settings.authPin }.getOrDefault("")
            }
            state.update { it.copy(root = if (root) RootState.Granted else RootState.Missing, pin = pin) }
            if (root) refreshDevice() else state.update { it.copy(adb = it.adb.copy(running = false)) }
        }
    }

    // Reading the world again -----------------------------------------------------------------------------------------

    /** On resume: re-read the saved settings and the device. Never touches the saved port with anything the service said. */
    fun refresh() {
        scope.launch {
            val saved = withContext(io) { SavedSnapshot(settings.serverPort, settings.exposeLan, settings.startOnBoot, settings.authPin, settings.adbPort) }
            state.update { m ->
                m.copy(
                    port = saved.port, exposed = saved.exposed, startOnBoot = saved.startOnBoot,
                    pin = saved.pin.ifEmpty { m.pin }, adb = m.adb.copy(port = saved.adbPort),
                )
            }
            (reports.value.state as? ServerState.Running)?.let { running ->
                val address = addressOf(running)
                state.update { it.copy(address = address) }
            }
            if (state.value.root == RootState.Granted) refreshDevice()
        }
    }

    private data class SavedSnapshot(val port: Int, val exposed: Boolean, val startOnBoot: Boolean, val pin: String, val adbPort: Int)

    private suspend fun refreshDevice() {
        val (adbRunning, frida) = withContext(io) {
            runCatching { device.adbRunning() }.getOrNull() to runCatching { device.frida() }.getOrNull()
        }
        state.update {
            it.copy(
                adb = if (adbRunning == null) it.adb else it.adb.copy(running = adbRunning),
                frida = frida ?: it.frida,
            )
        }
    }

    // The bridge ------------------------------------------------------------------------------------------------------

    /** Start the bridge on the saved port. Refused, with the reason as [ServerPhase.Failed], without root. */
    fun start() {
        val current = state.value
        if (current.pending != null) return
        if (current.server != ServerPhase.Stopped && current.server !is ServerPhase.Failed) return
        val block = serverStartBlock(current.root)
        if (block != null) {
            state.update { it.copy(server = ServerPhase.Failed(block)) }
            return
        }
        request(PendingServer.Kind.Start) { service.start(settings.serverPort) }
    }

    fun stop() {
        if (state.value.server != ServerPhase.Running || state.value.pending != null) return
        request(PendingServer.Kind.Stop) { service.stop() }
    }

    /** Stop and start again on the saved port, so a changed exposure setting takes effect. */
    fun restart() {
        if (state.value.server != ServerPhase.Running || state.value.pending != null) return
        request(PendingServer.Kind.Start) { service.start(settings.serverPort) }
    }

    private fun request(kind: PendingServer.Kind, send: () -> Unit) {
        val pending = PendingServer(kind, reports.value.seq, ++nextPending)
        state.update {
            it.copy(
                pending = pending,
                server = if (kind == PendingServer.Kind.Start) ServerPhase.Starting else ServerPhase.Stopping,
            )
        }
        send()
        scope.launch {
            delay(pendingTimeoutMillis)
            state.update { if (it.pending == pending) it.timedOut() else it }
        }
    }

    /** No answer from the service in time: say so rather than show "Starting" forever. */
    private fun BridgeModel.timedOut(): BridgeModel = when (pending?.kind) {
        PendingServer.Kind.Start -> copy(
            server = ServerPhase.Failed("The bridge did not report back. Check its notification, then try again."),
            address = null, runningPort = null, runningExposed = null, pending = null,
        )
        else -> copy(pending = null).withReport(reports.value, address)
    }

    /**
     * Save the port the next start will use. Returns why it was refused, or null when saved. Only while the bridge is stopped; a saved
     * port also clears an old "could not start" (the port in use is the likely cause).
     */
    fun savePort(port: Int): String? {
        BridgePorts.problem(port)?.let { return it }
        val server = state.value.server
        if (server != ServerPhase.Stopped && server !is ServerPhase.Failed) return "Stop the bridge before changing its port."
        settings.serverPort = port
        state.update {
            it.copy(port = port, server = if (it.server is ServerPhase.Failed) ServerPhase.Stopped else it.server)
        }
        return null
    }

    /**
     * Save the port ADB over TCP will use. Returns why it was refused, or null when saved. Only while ADB is stopped: the daemon
     * reads the port when it starts.
     */
    fun saveAdbPort(port: Int): String? {
        if (port !in 1..65535) return "Enter a whole number from 1 to 65535."
        if (state.value.adb.running) return "Stop ADB before changing its port."
        settings.adbPort = port
        state.update { it.copy(adb = it.adb.copy(port = port, error = null)) }
        return null
    }

    // Settings --------------------------------------------------------------------------------------------------------

    /** Saved at once; a running bridge applies it on its next start, which [BridgeModel.restartPending] reports. */
    fun setExposed(on: Boolean) {
        settings.exposeLan = on
        state.update { it.copy(exposed = on) }
    }

    fun setStartOnBoot(on: Boolean) {
        settings.startOnBoot = on
        state.update { it.copy(startOnBoot = on) }
    }

    /** New PIN. Frida stops with it (on its own thread), so the Frida line is read again a moment later. */
    fun regeneratePin() {
        scope.launch {
            val pin = withContext(io) {
                device.regeneratePin()
                settings.authPin
            }
            state.update { it.copy(pin = pin) }
            delay(FRIDA_SETTLE_MILLIS)
            if (state.value.root == RootState.Granted) refreshDevice()
        }
    }

    // ADB over TCP ----------------------------------------------------------------------------------------------------

    /** Start ADB over TCP. Refused, with the reason in [AdbUi.error], without root or while the network switch is off. */
    fun startAdb() {
        val current = state.value
        if (current.adb.busy) return
        val block = adbStartBlock(current.root, current.exposed)
        if (block != null) {
            state.update { it.copy(adb = it.adb.copy(error = block)) }
            return
        }
        runAdb("start") { port -> device.adbStart(port) }
    }

    /** Stop ADB over TCP. Always allowed with root. */
    fun stopAdb() {
        val current = state.value
        if (current.adb.busy) return
        if (current.root != RootState.Granted) {
            state.update { it.copy(adb = it.adb.copy(error = "Root is needed to stop ADB over TCP.")) }
            return
        }
        runAdb("stop") { device.adbStop() }
    }

    private fun runAdb(action: String, command: suspend (port: Int) -> Unit) {
        state.update { it.copy(adb = it.adb.copy(busy = true, error = null)) }
        scope.launch {
            val outcome = withContext(io) {
                val failure = try {
                    command(settings.adbPort)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    adbFailure(action, e)
                }
                failure to runCatching { device.adbRunning() }.getOrNull()
            }
            state.update {
                it.copy(adb = it.adb.copy(busy = false, error = outcome.first, running = outcome.second ?: it.adb.running))
            }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 15_000L
        private const val FRIDA_SETTLE_MILLIS = 1_500L
    }
}
