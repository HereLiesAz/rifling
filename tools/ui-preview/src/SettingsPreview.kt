import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.RiflingShell
import com.azzahid.jezail.ui.model.*
import com.azzahid.jezail.ui.screens.settings.SettingsActions
import com.azzahid.jezail.ui.screens.settings.SettingsScreen

@Composable fun SettingsCase(state: SettingsUiState) {
    RiflingShell(Destination.Settings, {}, emptyList(), null) {
        SettingsScreen(state, SettingsActions({}, {}, {}, {}, {}, { _, _ -> }))
    }
}

fun settingsPreviews() {
    val perms = listOf(
        PermissionUi("notifications", "Notifications", "Recording and the bridge run as foreground services and must show a notification. Recording will not start without it.", PermissionGrant.NotGranted),
        PermissionUi("phone", "Read phone state", "Not used by the native screens today; the REST API reads cellular network status with it.", PermissionGrant.PermanentlyDenied),
    )
    renderPng("update-dialog", height = 700) {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().padding(24.dp)) {
            com.azzahid.jezail.ui.components.UpdateCard(
                UpdateOfferUi("2.2.0.18", "2.2.0.17", "# Rifling 2.2.0\n\nAll immutable 2.2.0.x builds are grouped in this release.\n\n- Call capture with Frida\n- Debuggable device mode", 64_632_004),
                {}, {}, {},
            )
        }
    }
    renderPng("settings", height = 2000) { SettingsCase(SettingsUiState(perms, true, RetentionUi(20, 0, 7), "http://192.168.1.20:8080", "2.0.10")) }
}
