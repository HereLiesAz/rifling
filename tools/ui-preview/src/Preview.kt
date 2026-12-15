import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.components.*
import com.azzahid.jezail.ui.model.UiMessage
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyCard
import compose.conveyance.foundation.ConveyChip
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyListItem
import compose.conveyance.foundation.ConveyOffer
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveySwitch

@Composable fun DesignSheet() {
    Column(Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("RIFLING", style = RiflingType.Display)
        Text("BRIDGE", style = RiflingType.Section, color = RiflingPalette.OnSurfaceVariant)
        Text("http://192.168.1.20:8080", style = RiflingType.MonoLarge)
        Text("Reachable from other devices on this network.", style = RiflingType.Body, color = RiflingPalette.OnSurfaceVariant)
        RiflingNotice(UiMessage(UiMessage.Kind.Attention, "Root is needed to start the bridge.", UiMessage.Action("Check again") {}))
        RiflingOffer("Start the bridge", OfferLabels("Start bridge", progress = "Starting"), {}, weight = ConveyWeight.Heroic, fullWidth = true)
        RiflingOffer("Copy the address", OfferLabels("Copy address"), {})
        RiflingOffer("Start ADB over TCP", OfferLabels("Start ADB"), {}, blocked = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ConveyChip(label = { Text("Debuggable") }, selected = true, onClick = {})
            ConveyChip(label = { Text("Profileable") }, selected = false, onClick = {})
            ConveyChip(label = { Text("All") }, selected = false, onClick = {})
        }
        ConveySwitch(checked = true, onCheckedChange = {}, contentDescription = "Start at boot")
        ConveyField(value = "8080", onValueChange = {}, label = "Port")
        SectionHeader("Pairing")
        RiflingCard { Hint("Pairing PIN"); MonoText("211370", style = RiflingType.MonoLarge); KeyValueRow("Port", "8080", mono = true) }
        ConveyListItem(title = { Text("Wifi Haqueur") }, subtitle = { Text("com.hereliesaz.wifihaqueur · Debuggable", style = RiflingType.Caption) }, trailing = { Text("Not running", style = RiflingType.Caption) }, onClick = {})
    }
}

fun main() {
    renderPng("design-sheet") { DesignSheet() }
    renderPng("shell") { ShellSheet() }
    bridgePreviews()
    settingsPreviews()
    patchPreviews()
    assistantPreviews()
    recordPreviews()
    if (violations.isNotEmpty()) println("VIOLATIONS:\n" + violations.joinToString("\n"))
}

@Composable fun ShellSheet() {
    com.azzahid.jezail.ui.components.RiflingShell(
        destination = com.azzahid.jezail.ui.model.Destination.Bridge,
        onDestination = {},
        chips = listOf(com.azzahid.jezail.ui.model.StatusChip("Root", true), com.azzahid.jezail.ui.model.StatusChip("Stopped", false)),
        message = UiMessage(UiMessage.Kind.Attention, "Root is needed to start the bridge.", UiMessage.Action("Check again") {}),
    ) { Text("screen content", modifier = Modifier.padding(20.dp)) }
}
