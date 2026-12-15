import androidx.compose.runtime.Composable
import com.azzahid.jezail.ui.model.*
import com.azzahid.jezail.ui.components.RiflingShell
import com.azzahid.jezail.ui.screens.bridge.BridgeActions
import com.azzahid.jezail.ui.screens.bridge.BridgeScreen

val noActions = BridgeActions({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {})

fun bridgeState(
    root: RootState = RootState.Granted, server: ServerPhase = ServerPhase.Stopped, exposed: Boolean = false,
    adb: AdbUi = AdbUi(false, 5555), address: String? = null, debug: DebugModeUi = DebugModeUi(),
) = BridgeUiState(root, server, address, 8080, exposed, false, "211370", adb, FridaUi(false, null, "17.31.1"), debug)

@Composable fun BridgeCase(state: BridgeUiState, message: UiMessage? = null) {
    RiflingShell(Destination.Bridge, {}, listOf(StatusChip(if (state.root == RootState.Granted) "Root" else "No root", state.root == RootState.Granted)), message) {
        BridgeScreen(state, noActions)
    }
}

fun bridgePreviews() {
    renderPng("bridge-no-root", height = 1500) { BridgeCase(bridgeState(root = RootState.Missing), UiMessage(UiMessage.Kind.Attention, "Root is needed to start the bridge and ADB.", UiMessage.Action("Check again") {})) }
    renderPng("bridge-running", height = 1500) { BridgeCase(bridgeState(server = ServerPhase.Running, exposed = true, address = "http://192.168.1.20:8080", adb = AdbUi(true, 5555))) }
    renderPng("bridge-debug-active", height = 2200) { BridgeCase(bridgeState(debug = DebugModeUi(DebugPhase.Active))) }
    renderPng("bridge-debug-pending", height = 2200) { BridgeCase(bridgeState(debug = DebugModeUi(DebugPhase.EnablePending))) }
    renderPng("bridge-failed", height = 1500) { BridgeCase(bridgeState(server = ServerPhase.Failed("Port 8080 is already in use.")), UiMessage(UiMessage.Kind.Problem, "The bridge could not start: port 8080 is already in use.")) }
}
