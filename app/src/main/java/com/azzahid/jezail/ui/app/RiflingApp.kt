package com.azzahid.jezail.ui.app

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.core.update.UpdateCheck
import com.azzahid.jezail.ui.components.UpdateDialog
import com.azzahid.jezail.ui.viewmodels.UpdateViewModel
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.azzahid.jezail.ui.components.RiflingShell
import com.azzahid.jezail.ui.model.Destination
import com.azzahid.jezail.ui.model.UiMessage

/**
 * The whole app: the shell and the six destinations. The selected destination survives rotation and process death. Each destination
 * is a route that owns its view model and reports its one message at a time through [onMessage]; the shell shows that message in
 * the notice slot at the top. Only the selected destination is composed, so only its Heroic action exists on screen.
 *
 * A message belongs to the screen that raised it, so it is cleared when the user moves to another destination (each route also clears
 * its own when it leaves composition).
 */
@Composable
fun RiflingApp(initial: Destination = Destination.Bridge) {
    var destination by rememberSaveable { mutableStateOf(initial) }
    // One-shot approval handoffs are intentionally not saveable: process death must not replay APK extraction.
    var patchIntentPackage by remember { mutableStateOf<String?>(null) }
    var patchIntentCapability by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<UiMessage?>(null) }
    val chips = rememberShellChips()
    val updates: UpdateViewModel = viewModel()
    val offer by updates.offer.collectAsState()
    val context = LocalContext.current
    offer?.let { o ->
        UpdateDialog(
            offer = o,
            onDownload = {
                val page = updates.offeredPage
                if (page != null && page.startsWith(UpdateCheck.TRUSTED_PREFIX)) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                updates.later()
            },
            onLater = updates::later,
            onSkip = updates::skip,
        )
    }
    RiflingShell(
        destination = destination,
        onDestination = {
            if (it != destination) message = null
            destination = it
        },
        chips = chips,
        message = message,
    ) {
        val report: (UiMessage?) -> Unit = { message = it }
        when (destination) {
            Destination.Bridge -> BridgeRoute(onMessage = report, modifier = Modifier)
            Destination.Record -> RecordRoute(onMessage = report, modifier = Modifier)
            Destination.Patch -> PatchRoute(
                onMessage = report,
                initialPackageName = patchIntentPackage,
                requestedCapabilityId = patchIntentCapability,
                onAgentRequestConsumed = { patchIntentPackage = null; patchIntentCapability = null },
                modifier = Modifier,
            )
            Destination.Device -> DeviceRoute(onMessage = report, modifier = Modifier)
            Destination.Assistant -> AssistantRoute(
                onMessage = report,
                onOpenPatchWorkspace = { packageName, capabilityId ->
                    patchIntentPackage = packageName
                    patchIntentCapability = capabilityId
                    message = null
                    destination = Destination.Patch
                },
                modifier = Modifier,
            )
            Destination.Settings -> SettingsRoute(onMessage = report, modifier = Modifier)
        }
    }
}
