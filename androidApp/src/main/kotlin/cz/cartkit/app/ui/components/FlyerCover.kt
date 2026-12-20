package cz.cartkit.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.*

sealed interface FlyerValidity {
    data class Current(val until: String, val fullDate: String = until) : FlyerValidity
    data class Upcoming(val from: String, val fullDate: String = from) : FlyerValidity
    data object EndsToday : FlyerValidity
}

@Composable
fun ValidityChip(validity: FlyerValidity, modifier: Modifier = Modifier) {
    val colors = LocalCartColors.current
    val (label, ink, soft) = when (validity) {
        is FlyerValidity.Current -> Triple(stringResource(R.string.valid_until, validity.until), colors.ok, colors.okSoft)
        is FlyerValidity.Upcoming -> Triple(stringResource(R.string.validity_starts, validity.from), colors.info, colors.infoSoft)
        FlyerValidity.EndsToday -> Triple(stringResource(R.string.validity_ends_today), colors.warn, colors.warnSoft)
    }
    val spoken = when (validity) {
        is FlyerValidity.Current -> stringResource(R.string.valid_until, validity.fullDate)
        is FlyerValidity.Upcoming -> stringResource(R.string.validity_starts, validity.fullDate)
        FlyerValidity.EndsToday -> label
    }
    ValidityChipContent(validity, label, spoken, ink, soft, modifier)
}

@Composable
internal fun WarningValidityChip(label: String, modifier: Modifier = Modifier) {
    val colors = LocalCartColors.current
    ValidityChipContent(FlyerValidity.EndsToday, label, label, colors.warn, colors.warnSoft, modifier)
}

@Composable
private fun ValidityChipContent(validity: FlyerValidity, label: String, spoken: String, ink: Color, soft: Color, modifier: Modifier) {
    Row(modifier.background(soft, CartShapes.material.extraSmall).heightIn(min = 24.dp)
        .padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Spacer(Modifier.size(9.dp).drawWithCache {
            when (validity) {
                is FlyerValidity.Current -> onDrawBehind { drawCircle(ink) }
                is FlyerValidity.Upcoming -> {
                    val stroke = Stroke(1.5.dp.toPx())
                    val radius = (size.minDimension - stroke.width) / 2
                    onDrawBehind { drawCircle(ink, radius = radius, style = stroke) }
                }
                FlyerValidity.EndsToday -> {
                    val triangle = Path().apply {
                        moveTo(size.width / 2, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    onDrawBehind { drawPath(triangle, ink) }
                }
            }
        })
        val semantics = if (spoken == label) Modifier else Modifier.clearAndSetSemantics { text = AnnotatedString(spoken) }
        Text(label, semantics, color = ink, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun FlyerCover(title: String, storeName: String, storeColor: Color, preview: ImageBitmap?,
               validity: FlyerValidity, onClick: () -> Unit, modifier: Modifier = Modifier,
               logo: ImageBitmap? = null, isNew: Boolean = false) {
    val colors = LocalCartColors.current
    val openLabel = stringResource(R.string.flyer_open_for_store, storeName)
    Column(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).width(112.dp)
        .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onClick), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f / 1.414f)
            .shadow(CartElevation.paper, CartShapes.paper, ambientColor = colors.shadow, spotColor = colors.shadow)
            .clip(CartShapes.paper).background(CartPaper.background).drawWithCache {
                val spine = Brush.horizontalGradient(listOf(Color.Black.copy(alpha = .10f), Color.Transparent),
                    endX = (size.width * .08f).coerceAtLeast(1f))
                onDrawWithContent { drawContent(); drawRect(spine) }
            }) {
            if (preview != null) {
                Image(preview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else {
                val band = storeColor.copy(alpha = 1f)
                Box(Modifier.fillMaxWidth().fillMaxHeight(.26f).background(band)
                    .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                    if (logo != null) {
                        Image(logo, null, Modifier.fillMaxSize(.75f), contentScale = ContentScale.Fit)
                    } else {
                        Text(remember(storeName) { storeInitial(storeName) }, color = contrastingInk(band),
                            style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    }
                }
            }
            if (isNew) Text(stringResource(R.string.fl_new), Modifier.align(Alignment.TopEnd)
                .background(colors.infoSoft, CartShapes.material.extraSmall).padding(horizontal = 6.dp),
                color = colors.info, style = MaterialTheme.typography.labelMedium)
        }
        Text(title, style = NakupyType.listDetail, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        ValidityChip(validity)
    }
}
