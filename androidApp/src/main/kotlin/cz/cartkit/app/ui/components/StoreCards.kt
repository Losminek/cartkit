package cz.cartkit.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.*
import cz.cartkit.shared.card.contrastRatio

@Composable
fun StoreTile(name: String, color: Color, logo: ImageBitmap?, favorite: Boolean, onClick: () -> Unit,
              modifier: Modifier = Modifier, plasticModifier: Modifier = Modifier, validityWarning: String? = null) {
    val favoriteState = stringResource(R.string.card_favorite)
    Column(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).width(184.dp)
        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_card), onClick = onClick)
        .semantics { if (favorite) stateDescription = favoriteState },
        verticalArrangement = Arrangement.spacedBy(CartSpacing.unit)) {
        Box {
            StoreCardFace(name, color, logo, Modifier.fillMaxWidth().then(plasticModifier))
            if (validityWarning != null) Box(Modifier.matchParentSize().padding(4.dp), contentAlignment = Alignment.BottomStart) {
                WarningValidityChip(validityWarning)
            }
            if (favorite) FavoriteSticker(Modifier.align(Alignment.TopEnd).padding(7.dp))
        }
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold)
    }
}

@Composable
fun StoreAvatar(name: String, color: Color, logo: ImageBitmap?, modifier: Modifier = Modifier,
                onClick: (() -> Unit)? = null) {
    val click = if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)
    Box(modifier.size(56.dp).then(click).semantics { contentDescription = name }) {
        StorePlastic(name, color, logo, Plastic.Avatar, Modifier.fillMaxSize())
    }
}

@Composable
fun PlasticCardThumb(name: String, color: Color, logo: ImageBitmap?, modifier: Modifier = Modifier) {
    Box(modifier.size(64.dp, 40.dp).semantics { contentDescription = name }) {
        StorePlastic(name, color, logo, Plastic.Mini, Modifier.fillMaxSize())
    }
}

internal fun storeInitial(name: String): String {
    val trimmed = name.trim()
    return if (trimmed.isEmpty()) "" else String(Character.toChars(trimmed.codePointAt(0))).uppercase()
}

@Composable
internal fun StoreCardFace(name: String, color: Color, logo: ImageBitmap?, modifier: Modifier, lifted: Boolean = false) {
    StorePlastic(name, color, logo, if (lifted) Plastic.Lifted else Plastic.Tile, modifier.aspectRatio(CartShapes.cardRatio))
}

private enum class Plastic { Tile, Lifted, Avatar, Mini }

@Composable
private fun StorePlastic(name: String, color: Color, logo: ImageBitmap?, kind: Plastic, modifier: Modifier) {
    val tokens = LocalCartColors.current
    val base = color.copy(alpha = 1f)
    val avatar = kind == Plastic.Avatar
    val mini = kind == Plastic.Mini
    val mark = logo?.takeUnless { avatar && it.width > it.height * 2.2f }
    val ink = remember(base) { contrastingInk(base) }
    val gloss = remember(base, ink, mark == null) { if (mark == null) initialGloss(base, ink) else 1f }
    var widthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val width = with(density) { widthPx.toDp() }
    val shape = if (avatar) CircleShape else CartShapes.plastic(width)
    val elevation = when (kind) {
        Plastic.Mini -> CartElevation.mini
        Plastic.Lifted -> CartElevation.lifted
        else -> CartElevation.plastic
    }
    Box(modifier.clearAndSetSemantics {}.onSizeChanged { widthPx = it.width }
        .shadow(elevation, shape, clip = false, ambientColor = tokens.shadow, spotColor = tokens.shadow)
        .clip(shape).background(base).border(1.dp, tokens.plasticRing, shape)
        .laminate(tokens, avatar, gloss, mark != null, kind == Plastic.Lifted), contentAlignment = Alignment.Center) {
        if (mark != null) {
            val logoFraction = when (kind) { Plastic.Avatar -> .60f; Plastic.Mini -> .56f; Plastic.Tile, Plastic.Lifted -> .74f }
            Image(mark, null, Modifier.fillMaxWidth(logoFraction).fillMaxHeight(if (mini) .76f else .68f),
                contentScale = ContentScale.Fit)
        } else if (widthPx > 0) {
            val fontSize = with(density) { (width * (if (mini) .46f else .38f)).toSp() }
            val letter = remember(name) { storeInitial(name) }
            Text(letter, color = ink, style = MaterialTheme.typography.titleLarge.copy(fontSize = fontSize,
                lineHeight = fontSize, fontWeight = FontWeight.ExtraBold), maxLines = 1, softWrap = false)
        }
    }
}

// Limit only the sheen under initials whose base is already close to the WCAG boundary.
private fun initialGloss(base: Color, ink: Color): Float {
    for (step in 10 downTo 1) {
        val strength = step / 10f
        val extreme = if (ink == Color.White) Color.White.copy(alpha = .27f * strength)
            else Color.Black.copy(alpha = .14f * strength)
        if (contrastRatio(ink.toArgb().toLong(), extreme.compositeOver(base).toArgb().toLong()) >= 4.5) return strength
    }
    return 0f
}

private fun Modifier.laminate(tokens: CartColors, avatar: Boolean, gloss: Float, overLogo: Boolean, lifted: Boolean) = drawWithCache {
    val end = if (avatar) .55f else .45f
    val shine = Path().apply {
        moveTo(0f, 0f)
        lineTo(size.width * end, 0f)
        lineTo(size.width * end - size.height * .49f, size.height)
        lineTo(0f, size.height)
        close()
    }
    val diagonal = Brush.linearGradient(listOf(Color.White.copy(alpha = .20f * gloss),
        Color.White.copy(alpha = .06f * gloss)), Offset.Zero, Offset(size.width * end, size.height * .25f))
    val wash = Brush.verticalGradient(listOf(Color.White.copy(alpha = .07f * gloss), Color.Black.copy(alpha = .14f * gloss)))
    onDrawWithContent {
        if (overLogo) drawContent()
        drawPath(shine, diagonal)
        drawRect(wash)
        if (!overLogo) drawContent()
        if (avatar) {
            drawArc(tokens.upperEdge, 206f, 128f, false, style = Stroke(2.dp.toPx()))
            drawArc(tokens.lowerEdge, 26f, 128f, false, style = Stroke(3.dp.toPx()))
        } else {
            drawLine(tokens.upperEdge, Offset.Zero, Offset(size.width, 0f), 2.dp.toPx())
            drawLine(tokens.lowerEdge, Offset(0f, size.height), Offset(size.width, size.height), (if (lifted) 4.dp else 3.dp).toPx())
        }
    }
}

@Composable
private fun FavoriteSticker(modifier: Modifier) {
    Box(modifier.size(26.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
        Spacer(Modifier.size(16.dp).drawWithCache {
            val star = Path()
            for (point in 0 until 10) {
                val angle = Math.PI * point / 5 - Math.PI / 2
                val radius = size.minDimension * if (point % 2 == 0) .50f else .23f
                val x = size.width / 2 + radius * kotlin.math.cos(angle).toFloat()
                val y = size.height / 2 + radius * kotlin.math.sin(angle).toFloat()
                if (point == 0) star.moveTo(x, y) else star.lineTo(x, y)
            }
            star.close()
            onDrawBehind { drawPath(star, CartPaper.stickerInk) }
        })
    }
}
