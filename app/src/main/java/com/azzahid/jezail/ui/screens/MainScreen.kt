package com.azzahid.jezail.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.data.models.PermissionStatus
import com.azzahid.jezail.ui.permissions.PermissionsViewModel
import com.azzahid.jezail.ui.theme.Monospace
import compose.conveyance.ConveySystem
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyGate
import compose.conveyance.foundation.ConveyOffer
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveyOutcome
import compose.conveyance.foundation.ConveyState
import compose.conveyance.foundation.conveyGateLocation

@Composable
fun MainScreen(
    isServerRunning: Boolean,
    deviceIpAddress: String,
    serverPort: Int,
    isRooted: Boolean,
    isAdbRunning: Boolean,
    isAuthEnabled: Boolean,
    authPin: String,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onStartAdb: () -> Unit,
    onStopAdb: () -> Unit,
    onToggleAuth: (Boolean) -> Unit,
    onRegeneratePin: () -> Unit,
    isLanExposed: Boolean = false,
    startOnBoot: Boolean = false,
    onToggleLan: (Boolean) -> Unit = {},
    onToggleStartOnBoot: (Boolean) -> Unit = {},
    onPortChange: (Int) -> Unit = {},
    onAdbPortChange: (Int) -> Unit = {},
    adbPort: String = Preferences.adbPort.toString(),
    permissionsViewModel: PermissionsViewModel = viewModel()
) {
    val context = LocalContext.current

    var pendingPermission by rememberSaveable { mutableStateOf<String?>(null) }
    var refusedPermission by rememberSaveable { mutableStateOf<String?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        refusedPermission = if (granted) null else pendingPermission
        pendingPermission = null
        permissionsViewModel.refreshPermissions(context)
    }

    LaunchedEffect(Unit) {
        permissionsViewModel.loadPermissions(context)
    }

    ConveySystem {
        Scaffold { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 24.dp)
            ) {
                item {
                    Spacer(Modifier.height(48.dp))
                    Text(
                        text = "RIFLING",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 4.sp,
                        color = Color(0xFFE53935)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (isServerRunning) "http://$deviceIpAddress:$serverPort"
                        else "Server stopped",
                        fontFamily = Monospace,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(32.dp))
                }

                if (isRooted) {
                    item { DiagnosticSessionSection() }
                    item { Spacer(Modifier.height(24.dp)) }
                }

                item { AssistantSection() }
                item { Spacer(Modifier.height(24.dp)) }

                item { SectionLabel("Services") }

                item {
                    ServiceRow(
                        label = "HTTP Server",
                        isRunning = isServerRunning,
                        canControl = isRooted,
                        onStart = onStartServer,
                        onStop = onStopServer,
                        port = serverPort,
                        portEditable = !isServerRunning && isRooted,
                        onPortChange = onPortChange
                    )
                }

                item {
                    ServiceRow(
                        label = "ADB",
                        isRunning = isAdbRunning,
                        canControl = isRooted,
                        onStart = onStartAdb,
                        onStop = onStopAdb,
                        port = adbPort.toIntOrNull() ?: 5555,
                        portEditable = !isAdbRunning && isRooted,
                        onPortChange = onAdbPortChange
                    )
                }

                item { Spacer(Modifier.height(24.dp)) }

                item { SectionLabel("Security") }

                item {
                    SecurityOffers(
                        isAuthEnabled = isAuthEnabled,
                        authPin = authPin,
                        onToggleAuth = onToggleAuth,
                        onRegeneratePin = onRegeneratePin,
                        isLanExposed = isLanExposed,
                        startOnBoot = startOnBoot,
                        onToggleLan = onToggleLan,
                        onToggleStartOnBoot = onToggleStartOnBoot
                    )
                }

                if (!isRooted) {
                    item {
                        Spacer(Modifier.height(24.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Text(
                                text = "Root access required to control services",
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                item { Spacer(Modifier.height(24.dp)) }

                item { SectionLabel("Permissions") }

                val permissions = permissionsViewModel.permissionsState
                val grantedCount = permissions.count { it.isGranted }

                item {
                    ConveyOffer(
                        purpose = "Refresh permission status",
                        phase = ConveyOfferPhase.Invite,
                        weight = ConveyWeight.Supporting,
                        outcome = ConveyOutcome.StateChange("Refresh observed permission status"),
                        modifier = Modifier.fillMaxWidth(),
                        onInvoke = { permissionsViewModel.refreshPermissions(context) }
                    ) {
                        Text("$grantedCount / ${permissions.size} granted · Refresh")
                    }
                }

                items(permissions, key = { it.permission }) { permission ->
                    PermissionOffer(
                        permission = permission,
                        pendingPermission = pendingPermission,
                        wasRefused = refusedPermission == permission.permission,
                        onRequest = {
                            if (pendingPermission == null && !permission.isGranted) {
                                refusedPermission = null
                                pendingPermission = permission.permission
                                permissionLauncher.launch(permission.permission)
                            }
                        }
                    )
                }

                item { Spacer(Modifier.height(32.dp)) }
            }
        }
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

/**
 * Keep the service identity, observed state, configured port and start/stop action together.
 * The port editor lives beside its consequence and only exists while the service is stopped.
 * The backend owns service status; dispatching a callback is not proof of completion.
 */
@Composable
internal fun ServiceRow(
    label: String,
    isRunning: Boolean,
    canControl: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    port: Int = 0,
    portEditable: Boolean = false,
    onPortChange: (Int) -> Unit = {}
) {
    var draft by remember(port, portEditable) { mutableStateOf(port.toString()) }
    val candidate = draft.toIntOrNull()
    val validPort = candidate != null && candidate in 1024..65535
    val gate = ConveyGate("service.$label.port") { validPort }
    val status = if (isRunning) "running" else "stopped"
    val action = if (isRunning) "Stop" else "Start"

    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (canControl) {
            ConveyOffer(
                purpose = "$action $label",
                phase = ConveyOfferPhase.Invite,
                phaseDescription = { status },
                weight = ConveyWeight.Secondary,
                modifier = Modifier.fillMaxWidth(),
                onInvoke = if (isRunning) onStop else onStart
            ) {
                Text("$action $label · $status · port $port")
            }
        } else {
            Text("$label · $status · port $port · Root required")
        }

        if (portEditable && canControl && !isRunning) {
            ConveyField(
                value = draft,
                onValueChange = { next -> if (next.all(Char::isDigit)) draft = next },
                label = "$label port (1024–65535)",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().conveyGateLocation(gate)
            )
            if (draft != port.toString()) {
                ConveyOffer(
                    purpose = "Save $label port",
                    phase = ConveyOfferPhase.Invite,
                    gate = gate,
                    weight = ConveyWeight.Supporting,
                    modifier = Modifier.fillMaxWidth(),
                    onInvoke = {
                        if (candidate != null && validPort) onPortChange(candidate)
                    }
                ) {
                    Text("Save port")
                }
            }
        }
    }
    Divider()
}

/** Keep authentication state and the consequence of each existing action on its own offer. */
@Composable
internal fun SecurityOffers(
    isAuthEnabled: Boolean,
    authPin: String,
    onToggleAuth: (Boolean) -> Unit,
    onRegeneratePin: () -> Unit,
    isLanExposed: Boolean = false,
    startOnBoot: Boolean = false,
    onToggleLan: (Boolean) -> Unit = {},
    onToggleStartOnBoot: (Boolean) -> Unit = {}
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ConveyOffer(
            purpose = if (isLanExposed) "Restrict server to this device" else "Expose server to the network",
            phase = ConveyOfferPhase.Invite,
            phaseDescription = { if (isLanExposed) "Network exposure enabled" else "Local only" },
            outcome = ConveyOutcome.StateChange("Change which interfaces the server binds on its next start"),
            weight = ConveyWeight.Secondary,
            modifier = Modifier.fillMaxWidth(),
            onInvoke = { onToggleLan(!isLanExposed) }
        ) {
            Text(
                if (isLanExposed) "Network exposure on · Restrict to this device (applies on next start)"
                else "Local only · Expose to the network (applies on next start)"
            )
        }
        ConveyOffer(
            purpose = if (startOnBoot) "Stop starting the server at boot" else "Start the server at boot",
            phase = ConveyOfferPhase.Invite,
            phaseDescription = { if (startOnBoot) "Starts at boot" else "Starts only on request" },
            outcome = ConveyOutcome.StateChange("Change whether the server starts when the device boots"),
            weight = ConveyWeight.Tertiary,
            modifier = Modifier.fillMaxWidth(),
            onInvoke = { onToggleStartOnBoot(!startOnBoot) }
        ) {
            Text(
                if (startOnBoot) "Start at boot on · Disable"
                else "Start at boot off · Enable"
            )
        }
        ConveyOffer(
            purpose = if (isAuthEnabled) "Disable authentication" else "Enable authentication",
            phase = ConveyOfferPhase.Invite,
            phaseDescription = { if (isAuthEnabled) "Authentication enabled" else "Authentication disabled" },
            outcome = ConveyOutcome.StateChange("Change server authentication requirement"),
            weight = ConveyWeight.Secondary,
            modifier = Modifier.fillMaxWidth(),
            onInvoke = { onToggleAuth(!isAuthEnabled) }
        ) {
            Text(
                if (isAuthEnabled) "Authentication on · Disable (allow unauthenticated access)"
                else "Authentication off · Enable (require pairing)"
            )
        }
        if (isAuthEnabled) {
            ConveyOffer(
                purpose = "Regenerate pairing PIN and revoke existing tokens",
                phase = ConveyOfferPhase.Invite,
                outcome = ConveyOutcome.StateChange("Replace the pairing PIN and revoke existing tokens"),
                weight = ConveyWeight.Tertiary,
                modifier = Modifier.fillMaxWidth(),
                onInvoke = onRegeneratePin
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Pairing PIN")
                    Text(authPin, fontFamily = Monospace, fontSize = 24.sp)
                    Text("Regenerate PIN · Existing tokens revoked")
                }
            }
        }
    }
}

/** Preserve each permission's identity through the OS request, denial and observed grant. */
@Composable
internal fun PermissionOffer(
    permission: PermissionStatus,
    pendingPermission: String?,
    wasRefused: Boolean,
    onRequest: () -> Unit
) {
    val requesting = pendingPermission == permission.permission
    val phase = when {
        requesting -> ConveyOfferPhase.Progress
        permission.isGranted -> ConveyOfferPhase.Success
        wasRefused -> ConveyOfferPhase.Failure
        else -> ConveyOfferPhase.Invite
    }
    val gate = pendingPermission?.takeUnless { requesting }?.let { pending ->
        ConveyGate("permission.$pending") { false }
    }
    ConveyOffer(
        purpose = "Request ${permission.displayName} permission",
        phase = phase,
        state = if (requesting) ConveyState.Yielding else ConveyState.Rest,
        gate = gate,
        outcome = ConveyOutcome.ExternalAction("Request an Android runtime permission"),
        weight = ConveyWeight.Secondary,
        modifier = Modifier.fillMaxWidth().conveyGateLocation(
            ConveyGate("permission.${permission.permission}") { pendingPermission == null }
        ),
        onInvoke = onRequest
    ) { current ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(permission.displayName)
            Text(permission.description)
            Text(when (current) {
                ConveyOfferPhase.Progress -> "Waiting for Android"
                ConveyOfferPhase.Success -> "Granted"
                ConveyOfferPhase.Failure -> "Not granted · Retry"
                else -> "Request permission"
            })
        }
    }
}
