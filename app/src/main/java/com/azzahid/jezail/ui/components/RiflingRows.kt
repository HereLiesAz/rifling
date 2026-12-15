package com.azzahid.jezail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import compose.conveyance.foundation.ConveySwitch

/**
 * A setting: a title, what it does in a line or two, and a switch. The switch has no text of its own, so the whole row is described to
 * a screen reader by the title and the state. [consequence] is what happens in the state the user would be switching to.
 */
@Composable
fun SwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = RiflingType.Label)
            Text(hint, style = RiflingType.Caption, color = RiflingPalette.OnSurfaceVariant)
        }
        ConveySwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = title,
            minTouchTarget = 48.dp,
        )
    }
}
