package com.azzahid.jezail.ui.model

/** What the device knows about root. Root is detected off the main thread and can be asked again. */
enum class RootState { Checking, Granted, Missing }

/** The HTTP bridge's life cycle as the user sees it. */
sealed interface ServerPhase {
    data object Stopped : ServerPhase
    data object Starting : ServerPhase
    data object Running : ServerPhase
    data object Stopping : ServerPhase

    /** It could not start; [reason] is what to tell the user (port in use, no root, ...). */
    data class Failed(val reason: String) : ServerPhase
}

/** ADB over TCP: a separate service from the bridge, and reachable on every network interface while it runs. */
data class AdbUi(val running: Boolean, val port: Int, val busy: Boolean = false, val error: String? = null)

/** Frida's server, read-only here: it starts and stops through the API and stops with the bridge. */
data class FridaUi(val running: Boolean, val port: Int?, val version: String)

/** Where debuggable device mode stands; the two pending phases mean the change is made and a restart is owed. */
enum class DebugPhase { Off, EnablePending, Active, DisablePending }

/** Debuggable device mode (ro.debuggable=1 through a root-manager module). [busy] while a change or a restart request is running. */
data class DebugModeUi(val phase: DebugPhase = DebugPhase.Off, val busy: Boolean = false)

/** Everything the Bridge screen draws. Immutable; every change is a new value from the view model. */
data class BridgeUiState(
    val root: RootState,
    val server: ServerPhase,
    /** `http://host:port` while running (host is the device address when exposed, otherwise loopback), else null. */
    val address: String?,
    val port: Int,
    val exposed: Boolean,
    val startOnBoot: Boolean,
    val pin: String,
    val adb: AdbUi,
    val frida: FridaUi,
    val debug: DebugModeUi = DebugModeUi(),
    /** SHA-256 fingerprint of the bridge's own certificate while it is served over TLS, for the person to check; null otherwise. */
    val tlsFingerprint: String? = null,
)
