import androidx.compose.runtime.Composable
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
    renderPng("settings", height = 1600) { SettingsCase(SettingsUiState(perms, true, RetentionUi(20, 0, 7), "http://192.168.1.20:8080", "2.0.10")) }
}
