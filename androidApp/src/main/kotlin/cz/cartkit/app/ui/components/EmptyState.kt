package cz.cartkit.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.LocalCartColors

@Composable
fun EmptyState(onAdd: () -> Unit, onRestore: () -> Unit, modifier: Modifier = Modifier) {
    EmptyStateContent(stringResource(R.string.cards_empty), stringResource(R.string.empty_wallet_hint),
        stringResource(R.string.card_add), onAdd, illustration = { WalletIllustration() }, modifier = modifier) {
        TextButton(onClick = onRestore, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Text(stringResource(R.string.restore_backup))
        }
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Text(stringResource(R.string.empty_wallet_import), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun FlyerEmptyState(openSettings: (() -> Unit)?) {
    EmptyStateContent(stringResource(R.string.fl_none_selected_title), stringResource(R.string.fl_none_selected),
        stringResource(R.string.fl_settings), openSettings, illustration = {
            Icon(painterResource(R.drawable.ic_flyers), null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        })
}

@Composable
private fun EmptyStateContent(title: String, hint: String, actionLabel: String, onAction: (() -> Unit)?,
                              illustration: @Composable () -> Unit, modifier: Modifier = Modifier,
                              footer: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        illustration()
        Text(title, Modifier.semantics { heading() }, textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall)
        Text(hint, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        if (onAction != null) Button(onClick = onAction, modifier = Modifier.widthIn(min = 240.dp).heightIn(min = 48.dp)) {
            Text(actionLabel)
        }
        footer()
    }
}

@Composable
private fun WalletIllustration() {
    val dim = LocalCartColors.current.dim
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.width(232.dp).aspectRatio(232f / 176)) {
        scale(size.width / 232f, size.height / 176f, pivot = Offset.Zero) {
            val stroke = Stroke(width = 2.4f)
            drawRoundRect(dim, Offset(14f, 66f), Size(204f, 98f), CornerRadius(12f), style = stroke)
            drawLine(dim, Offset(14f, 92f), Offset(218f, 92f), stroke.width)
            drawRoundRect(dim, Offset(170f, 104f), Size(48f, 30f), CornerRadius(8f), style = stroke)
            drawCircle(dim, 3.5f, Offset(186f, 119f), style = stroke)
            drawLine(dim, Offset(34f, 66f), Offset(44f, 46f), stroke.width)
            drawLine(dim, Offset(198f, 66f), Offset(190f, 50f), stroke.width)
            rotate(-9f, Offset(116f, 52f)) {
                drawRoundRect(accent, Offset(66f, 22f), Size(100f, 63f), CornerRadius(7f),
                    style = Stroke(2.4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 6f))))
                drawLine(accent, Offset(80f, 40f), Offset(110f, 40f), stroke.width)
                drawLine(accent, Offset(80f, 50f), Offset(98f, 50f), stroke.width)
            }
            drawLine(accent, Offset(116f, 112f), Offset(116f, 138f), stroke.width)
            drawLine(accent, Offset(104f, 126f), Offset(116f, 138f), stroke.width)
            drawLine(accent, Offset(116f, 138f), Offset(128f, 126f), stroke.width)
            drawLine(muted, Offset(44f, 30f), Offset(32f, 24f), 2.2f)
            drawLine(muted, Offset(48f, 18f), Offset(44f, 8f), 2.2f)
            drawLine(muted, Offset(180f, 26f), Offset(192f, 21f), 2.2f)
        }
    }
}
