package cz.cartkit.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.CartShapes
import cz.cartkit.app.ui.theme.CartType

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, actionLabel: String? = null,
                  onAction: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = CartType.section)
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction, modifier = Modifier.widthIn(max = 160.dp).sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun TargetListChip(storeName: String, listName: String, color: Color, logo: ImageBitmap?, onClick: () -> Unit,
                   modifier: Modifier = Modifier, label: String? = null, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val action = stringResource(R.string.fs_choose_target)
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp).clip(CartShapes.target).background(colors.primaryContainer)
        .clickable(enabled = enabled, onClickLabel = action, role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.clearAndSetSemantics {}) {
            PlasticCardThumb(storeName, color, logo, Modifier.size(56.dp, 35.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.fs_add), color = colors.onPrimaryContainer, style = MaterialTheme.typography.labelMedium)
            Text(label ?: stringResource(R.string.fl_chain_store, storeName, listName),
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = colors.onPrimaryContainer,
                style = MaterialTheme.typography.labelLarge)
        }
        Canvas(Modifier.size(16.dp)) {
            drawLine(colors.onPrimaryContainer, Offset(size.width * .3f, size.height * .18f), Offset(size.width * .63f, center.y), 2.dp.toPx())
            drawLine(colors.onPrimaryContainer, Offset(size.width * .63f, center.y), Offset(size.width * .3f, size.height * .82f), 2.dp.toPx())
        }
    }
}
