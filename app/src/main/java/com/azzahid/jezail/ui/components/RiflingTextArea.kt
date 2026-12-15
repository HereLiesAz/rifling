package com.azzahid.jezail.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType

/**
 * Multi-line text entry. Convey's field is single-line only, so this is the one place the app draws its own: a plain `BasicTextField`
 * on the same container colour and radius as Convey's field, with the label above it and the same type scale.
 */
@Composable
fun RiflingTextArea(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    minHeight: androidx.compose.ui.unit.Dp = 112.dp,
    maxLength: Int = Int.MAX_VALUE,
) {
    Column(modifier.fillMaxWidth()) {
        Text(label, style = RiflingType.Caption, color = RiflingPalette.OnSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight)
                .background(RiflingPalette.ContainerHigh, RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = { if (it.length <= maxLength) onValueChange(it) },
                textStyle = RiflingType.Body.copy(color = RiflingPalette.OnSurface),
                cursorBrush = SolidColor(RiflingPalette.OnSurface),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
    }
}
