// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.catalog.TmdbImages
import com.nubusoft.replayer.player.PreviewFilm
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Artwork behind a page, the only way it is drawn: the picture, a light wash that is always there, and as much more of the page's
 * colour as this picture needs for the text on it to be read ([washNeeded]). A dark picture is left alone; a snowy one, or any
 * dark one under a light theme, is covered more.
 *
 * All of it is painted once, off the main thread, into one opaque bitmap ([bake]): a TV box's graphics chip can't lay a picture and
 * four washes over the whole screen sixty times a second.
 */

/** How much of [background] must cover [pixels], already under [base] of it, for secondary text to reach 4.5:1 on nineteen in twenty of them. */
internal fun washNeeded(pixels: List<Color>, base: Float, background: Color, text: Color): Float {
    if (pixels.isEmpty()) return 0f
    fun contrast(pixel: Color, wash: Float): Float {
        val under = background.copy(alpha = 1 - (1 - base) * (1 - wash)).compositeOver(pixel)
        val (hi, lo) = listOf(text.compositeOver(under).luminance(), under.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }
    // The pixels nearest the text's own brightness are the hard ones.
    val ink = text.copy(alpha = 1f).luminance()
    val hard = pixels.sortedBy { kotlin.math.abs(it.luminance() - ink) }[pixels.size / 20]
    return (0..19).map { it / 20f }.firstOrNull { contrast(hard, it) >= 4.5f } ?: 0.95f
}

/** What a [bake]d picture depends on besides itself. */
internal data class BackdropLook(val size: IntSize, val phone: Boolean, val dim: Float, val alignment: Alignment, val background: Color, val text: Color)

/** A picture with its washes, opaque. [side] and [bottom]: what it needed of each. */
internal class BakedBackdrop(val image: ImageBitmap, val side: Float, val bottom: Float)

/** The last ones, some 4 MB each: going back to a title, or on to its page, finds it done. */
private val bakedBackdrops = LruCache<Pair<String, BackdropLook>, BakedBackdrop>(4)

/** A few pixels of [picture], each the mean of those it stands for: enough to know how bright it is. */
private fun sample(picture: Bitmap): Bitmap {
    val scale = Specs.Backdrop.SAMPLE.toFloat() / maxOf(picture.width, picture.height)
    if (scale >= 1) return picture
    val width = (picture.width * scale).roundToInt().coerceAtLeast(1)
    val height = (picture.height * scale).roundToInt().coerceAtLeast(1)
    var small = picture
    // By halves: the filter only looks at the four nearest.
    while (small.width >= width * 2 && small.height >= height * 2) small = Bitmap.createScaledBitmap(small, small.width / 2, small.height / 2, true)
    return Bitmap.createScaledBitmap(small, width, height, true)
}

private fun Bitmap.pixels(x: ClosedFloatingPointRange<Float>, y: ClosedFloatingPointRange<Float>): List<Color> = buildList {
    for (i in 0 until width) for (j in 0 until height) if ((i + 0.5f) / width in x && (j + 0.5f) / height in y) add(Color(getPixel(i, j)))
}

/** The page's colour over the picture. On a phone the text runs across all of it; elsewhere it is on the left, with the rows or the files at the bottom. */
private fun DrawScope.washes(look: BackdropLook, side: Float, bottom: Float) {
    fun wash(alpha: Float) = look.background.copy(alpha = alpha)
    drawRect(Brush.horizontalGradient(0f to wash(0.6f), 0.45f to wash(Specs.Backdrop.SIDE_FAR), 0.7f to Color.Transparent))
    if (look.dim > 0f) drawRect(wash(look.dim))
    if (side > 0f) {
        if (look.phone) drawRect(wash(side))
        else drawRect(Brush.horizontalGradient(0f to wash(side), Specs.Backdrop.TEXT_TO to wash(side), 1f to Color.Transparent))
    }
    drawRect(Brush.verticalGradient(0.47f to Color.Transparent, 0.65f to wash(Specs.Backdrop.BOTTOM_NEAR), 0.83f to wash(0.65f), 1f to wash(0.88f)))
    if (bottom > 0f && !look.phone) drawRect(Brush.verticalGradient(0.47f to Color.Transparent, 0.62f to wash(bottom), 1f to wash(bottom)))
}

/** [image] over the whole area, losing what doesn't fit. */
private fun DrawScope.cover(image: ImageBitmap, alignment: Alignment, alpha: Float = 1f) {
    val scale = maxOf(size.width / image.width, size.height / image.height)
    val drawn = IntSize(ceil(image.width * scale).toInt(), ceil(image.height * scale).toInt())
    val place = alignment.align(drawn, IntSize(size.width.roundToInt(), size.height.roundToInt()), LayoutDirection.Ltr)
    clipRect { drawImage(image, dstOffset = place, dstSize = drawn, alpha = alpha) }
}

/** [picture] as the page shows it. No larger than the picture itself comes: the screen's own size would add nothing but work. */
internal fun bake(picture: Bitmap, look: BackdropLook): BakedBackdrop {
    val small = sample(picture)
    // A picture wider than the screen loses its sides.
    val visible = (look.size.width.toFloat() / look.size.height * picture.height / picture.width).coerceAtMost(1f)
    fun need(x: ClosedFloatingPointRange<Float>, y: ClosedFloatingPointRange<Float>, wash: Float) =
        washNeeded(small.pixels(x, y), 1 - (1 - wash) * (1 - look.dim), look.background, look.text)
    val side = need(if (look.phone) 0.5f - visible / 2..0.5f + visible / 2 else 0f..Specs.Backdrop.TEXT_TO, 0f..1f, Specs.Backdrop.SIDE_FAR)
    val bottom = if (look.phone) 0f else need(0f..1f, 0.6f..1f, Specs.Backdrop.BOTTOM_NEAR)
    val scale = (Specs.Backdrop.BAKED.toFloat() / maxOf(look.size.width, look.size.height)).coerceAtMost(1f)
    val size = IntSize((look.size.width * scale).roundToInt().coerceAtLeast(1), (look.size.height * scale).roundToInt().coerceAtLeast(1))
    val made = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(made.asImageBitmap()), size.toSize()) {
        drawRect(look.background)
        cover(picture.asImageBitmap(), look.alignment)
        washes(look, side, bottom)
    }
    // Drawn without mixing it with what is under it.
    made.setHasAlpha(false)
    // Sent to the graphics chip here, or the first frame that shows it would wait for it.
    val sent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) made.copy(Bitmap.Config.HARDWARE, false)?.also { made.recycle() } else null
    return BakedBackdrop((sent ?: made).asImageBitmap(), side, bottom)
}

private suspend fun baked(context: Context, url: String, look: BackdropLook): BakedBackdrop? = bakedBackdrops[url to look] ?: withContext(Dispatchers.Default) {
    val request = ImageRequest.Builder(context).data(url).size(look.size.width, look.size.height).scale(Scale.FILL).allowHardware(false).build()
    val picture = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap() ?: return@withContext null
    bake(picture, look).also { bakedBackdrops.put(url to look, it) }
}

/** One of the pictures of a [Backdrop], null until it is there. */
private class BackdropLayer(val url: String) { var picture by mutableStateOf<BakedBackdrop?>(null) }

/**
 * [url] full screen. Changing it crossfades by paint alpha (cheap on a TV box). [dim]: more of the page's colour all over.
 * [film] plays in the picture's place, under the same washes, once it has something to show.
 */
@Composable
fun Backdrop(url: String?, dim: Float = 0f, alignment: Alignment = Alignment.Center, film: PreviewFilm? = null) {
    val context = LocalContext.current
    val phone = isPhone()
    val background = Tokens.background
    val text = Tokens.textSecondary
    var shown by remember { mutableStateOf(url?.let(::BackdropLayer)) }
    var leaving by remember { mutableStateOf<BackdropLayer?>(null) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(url) {
        if (url == shown?.url) return@LaunchedEffect
        leaving = shown
        shown = url?.let(::BackdropLayer)
        fade.snapTo(0f)
        fade.animateTo(1f, tween(Tokens.BACKDROP_FADE_MS))
        leaving = null
    }
    fun still() = 1 - (film?.seen ?: 0f)
    Box(Modifier.fillMaxSize().drawBehind { if (shown?.picture == null || fade.value < 1f || still() < 1f) drawRect(background) }) {
        film?.Picture()
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val look = BackdropLook(IntSize(constraints.maxWidth, constraints.maxHeight), phone, dim, alignment, background, text)
            for (layer in listOfNotNull(leaving, shown)) key(layer) {
                // Done already, it is there from the first frame.
                remember(look) { bakedBackdrops[layer.url to look]?.also { layer.picture = it } }
                LaunchedEffect(look) { baked(context, layer.url, look)?.let { layer.picture = it } }
            }
            Canvas(Modifier.fillMaxSize()) {
                val now = shown?.picture
                val still = still()
                // The film's; a picture brings its own.
                if (still < 1f) washes(look, now?.side ?: 0f, now?.bottom ?: 0f)
                leaving?.picture?.let { cover(it.image, Alignment.Center, (1 - fade.value) * still) }
                now?.let { cover(it.image, Alignment.Center, fade.value * still) }
            }
        }
    }
}

/** TV and tablet Home's background: the focused title's. */
@Composable
fun HomeBackdrop(dim: Float = 0f, film: PreviewFilm? = null) =
    Backdrop(HomeFocus.value?.let { TmdbImages.backdrop(it.backdropPath) ?: TmdbImages.posterLarge(it.posterPath) }, dim, Specs.Hero.posterCrop, film)

/** A title's page, and whatever stands before its video. Drawn outside the overscan padding so it reaches the edges. */
@Composable
fun TitleBackdrop(card: TitleCard) {
    Backdrop(TmdbImages.backdrop(card.backdropPath) ?: return, if (isPhone()) Specs.TitlePage.BACKDROP_DIM_PHONE else 0f)
}
