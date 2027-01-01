// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.foundation.layout.size
import kotlin.math.pow
import kotlin.math.roundToInt
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.Row
import com.nubusoft.replayer.R
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.gestures.animateScrollBy
import kotlinx.coroutines.launch
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.layout.onSizeChanged
import coil3.request.allowHardware
import coil3.request.crossfade
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.TitleCard
import coil3.toBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas

/** What the remote's long OK does while this is composed: for what has the focus. */
@Composable
fun LongOk(onLongClick: () -> Unit) {
    val window = androidx.compose.ui.platform.LocalView.current.rootView
    val act by androidx.compose.runtime.rememberUpdatedState(onLongClick)
    androidx.compose.runtime.DisposableEffect(window) {
        val mine = window to { act() }
        HeldKeys.longOk = mine
        onDispose { if (HeldKeys.longOk === mine) HeldKeys.longOk = null }
    }
}

/**
 * Card focus for D-pad: white ring, slight zoom and mint glow, readable from
 * the sofa on any artwork. Touch just clicks.
 */
@Composable
fun Modifier.focusCard(onClick: () -> Unit, focusRequester: FocusRequester? = null, zoom: Boolean = true, onLongClick: (() -> Unit)? = null): Modifier {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val scale = animateFloatAsState(if (focused && zoom) Tokens.focusZoom else 1f, label = "focus")
    val shape = Tokens.shapePanel
    if (focused && onLongClick != null) LongOk(onLongClick)
    return this
        .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
        // In the draw phase: the zoom animates without recomposing the card.
        .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .then(if (focused) Modifier.shadow(Specs.Focus.glow, shape, ambientColor = Tokens.focusGlow, spotColor = Tokens.focusGlow) else Modifier)
        .clip(shape)
        .then(if (focused) Modifier.border(Tokens.focusRingWidth, Tokens.focus, shape) else if (Tokens.cardLine > 0.dp) Modifier.border(Tokens.cardLine, Tokens.outline, shape) else Modifier)
        // Long press on touch; the remote's long OK comes from HeldKeys.
        .combinedClickable(interactionSource = source, indication = null, onLongClick = onLongClick, onClick = onClick)
}

/** How many titles TMDB is asked at a time for the pictures of the cards in view (standard F167). */
private val picturesAtOnce = kotlinx.coroutines.sync.Semaphore(4)

/** [card] with its pictures: an addon's title may have none until TMDB says them, which is asked while its card is there. */
@Composable
internal fun pictured(card: TitleCard, repo: CatalogRepository?): TitleCard {
    var shown by remember(card, repo) { mutableStateOf(repo?.withKnownPictures(card) ?: card) }
    if (repo != null && shown.posterPath == null) LaunchedEffect(card, repo) {
        shown = picturesAtOnce.withPermit { kotlinx.coroutines.runInterruptible(Dispatchers.IO) { repo.pictured(card) } }
    }
    LaunchedEffect(shown) { if (shown != card && HomeFocus.value == card) HomeFocus.value = shown }
    return shown
}

@Composable
/**
 * [progress] (0–1) draws a thin bar along the bottom of the artwork: how far in a started title is.
 * [rowZoom]: in a Home row the whole card, caption included, zooms by [Tokens.rowZoom] from its
 * left edge (the row pins the focused card there), pushing the next cards aside.
 * [icon]: in place of the poster, for what has no title to have one.
 */
fun PosterCard(title: String, subtitle: String?, poster: String?, onClick: () -> Unit, modifier: Modifier = Modifier, focusRequester: FocusRequester? = null, onFocused: () -> Unit = {}, progress: Float? = null, progressLabel: String? = null, rowZoom: Boolean = false, caption: Boolean = true, captionHidden: Boolean = false, onLongClick: (() -> Unit)? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    var focused by remember { mutableStateOf(false) }
    val scale = animateFloatAsState(if (rowZoom && focused) Tokens.rowZoom else 1f, label = "rowZoom")
    val slot = remember { SlotBounds() }
    val rowActive = LocalRowActive.current
    Column(
        Modifier
            .onFocusChanged { focused = it.hasFocus; if (it.hasFocus) onFocused() }
            .then(
                // As tall as the zoomed card while its row has focus (LocalRowActive), so the title above
                // doesn't move between cards; inactive rows stay compact. As wide as it only while focused,
                // so the next cards move aside instead of being covered. The width changes once per focus
                // move (no relayout per animation frame); the zoom itself animates in the draw phase.
                // Scrolling targets the card's slot, not its zooming layer: the layer moves the card's bounds
                // while it animates, and the scroll followed them, bumping Home up and back on every move.
                if (rowZoom) Modifier.zIndex(if (focused) 1f else 0f).onSizeChanged { slot.size = it }.bringIntoViewResponder(slot).layout { measurable, constraints ->
                    val p = measurable.measure(constraints)
                    // Read here, in layout: a row gaining or losing focus re-lays its cards, never recomposes them.
                    val height = (p.height * if (rowActive.value) Tokens.rowZoom else 1f).roundToInt()
                    layout(if (focused) (p.width * Tokens.rowZoom).roundToInt() else p.width, height) {
                        p.placeWithLayer(0, (height - p.height) / 2) { scaleX = scale.value; scaleY = scale.value; transformOrigin = TransformOrigin(0f, 0.5f) }
                    }
                } else Modifier,
            )
            // Inside the zoom layout: an outer width (the row's card width) would clamp the wider size it
            // reports, so the next cards stayed put and the zoomed card covered them.
            .then(modifier),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(Specs.Poster.RATIO)
                .focusCard(onClick, focusRequester, zoom = !rowZoom, onLongClick = onLongClick),
        ) {
            // Placeholder until the poster has loaded, and for titles with none: a soft gradient with the
            // title, like a plain cover. Dropped once the poster shows: drawn under it, it doubled the GPU
            // work of every card on Home for pixels nobody sees.
            var loaded by remember(poster) { mutableStateOf(false) }
            if (icon != null) Box(Modifier.fillMaxSize().background(Tokens.surfaceHigh), Alignment.Center) {
                androidx.compose.material3.Icon(icon, null, Modifier.size(Specs.Network.cardIcon), Tokens.textMuted)
            }
            else if (!loaded) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Tokens.surfaceHigh, Tokens.surface)))) {
                // Not written under a poster at hand, which covers it in the same frame: fitting its size was most of making a row.
                if (!posterAtHand(poster)) Text(
                    title, Modifier.align(Alignment.Center).padding(Tokens.s1), textAlign = TextAlign.Center,
                    color = Tokens.textMuted, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                    autoSize = WholeWords(MaterialTheme.typography.titleSmall.fontSize),
                )
            }
            if (poster != null) {
                AsyncImage(
                    // Short fade instead of a hard pop-in (docs/ui.md).
                    model = androidx.compose.ui.platform.LocalContext.current.let { c -> remember(poster) { coil3.request.ImageRequest.Builder(c).data(poster).crossfade(true).build() } },
                    contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    // Success comes as the fade starts: the poster fades in over the card background.
                    onSuccess = { loaded = true })
            }
            if (progressLabel != null) {
                // Where playback stopped, on the poster above the bar: the line under the card is too
                // narrow for "S14E590 · 04:29".
                Text(
                    progressLabel, style = MaterialTheme.typography.labelSmall, color = Tokens.onVideo,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = Specs.Poster.labelEnd, bottom = if (progress != null) Specs.Poster.labelAboveBar else Specs.Poster.labelBottom)
                        .background(Tokens.scrim, Tokens.shapeLabel).padding(horizontal = Specs.Poster.labelPadH, vertical = Specs.Poster.labelPadV),
                )
            }
            if (progress != null) {
                // Inset from the poster's rounded corners, light track on a dark shadow so it reads on any artwork.
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Tokens.scrim))).padding(start = Specs.Poster.barSide, end = Specs.Poster.barSide, bottom = Specs.Poster.barBottom, top = Specs.Poster.barTop)) {
                    ProgressLine(progress)
                }
            }
        }
        // Each line has a fixed height: titles in other scripts (Japanese, emoji…) fall back to taller fonts,
        // and a row is as tall as its tallest built card, so scrolling one in would bump everything below.
        // [caption] off where the screen already shows the focused title's details (the TV browse grid).
        if (!caption || !Tokens.captions) return@Column
        // [captionHidden]: not drawn, but the row keeps its height ([PosterDetails]).
        val seen = if (captionHidden) Modifier.alpha(0f) else Modifier
        // On the artwork in Home and the grids (B10).
        val titleStyle = MaterialTheme.typography.bodyMedium.copy(shadow = Tokens.textShadow)
        val subtitleStyle = MaterialTheme.typography.bodySmall.copy(shadow = Tokens.textShadow)
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = titleStyle,
            modifier = seen.padding(top = Tokens.s1).height(titleStyle.line()))
        // Always takes its line, even empty: a row is as tall as its tallest built card, so a card without a
        // year scrolling in or out would resize the row and bump everything below it.
        Text(subtitle ?: "", maxLines = 1, color = Tokens.textMuted, style = subtitleStyle,
            modifier = seen.height(subtitleStyle.line()))
    }
}

/** Whether [poster] is in memory, as [PrefetchPosters] leaves the next ones. */
@Composable
internal fun posterAtHand(poster: String?): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember(poster) { poster != null && coil3.SingletonImageLoader.get(context).memoryCache?.get(coil3.memory.MemoryCache.Key(poster)) != null }
}

/** The size of the text, or as much less as its longest word needs to stay in one line: down to half. */
private data class WholeWords(private val size: androidx.compose.ui.unit.TextUnit) : androidx.compose.foundation.text.TextAutoSize {
    override fun androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope.getFontSize(
        constraints: androidx.compose.ui.unit.Constraints, text: androidx.compose.ui.text.AnnotatedString,
    ) = (10 downTo 5).map { size * (it / 10f) }.let { sizes ->
        sizes.firstOrNull { s ->
            val layout = performLayout(constraints, text, s)
            (0 until layout.lineCount - 1).none { line ->
                val end = layout.getLineEnd(line)
                end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
            }
        } ?: sizes.last()
    }
}

/** How far in a started title or file is. */
@Composable
fun ProgressLine(progress: Float) {
    Box(Modifier.fillMaxWidth().height(Specs.Poster.barHeight).clip(androidx.compose.foundation.shape.CircleShape).background(Tokens.trackOnArt)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0.04f, 1f)).background(Tokens.accentFill))
    }
}

@Composable
fun LoadingView(message: String? = null) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(color = Tokens.accentFill)
        if (message != null) {
            Spacer(Modifier.height(Tokens.s2))
            Text(message, color = Tokens.textSecondary, textAlign = TextAlign.Center, style = androidx.compose.material3.LocalTextStyle.current.copy(shadow = Tokens.textShadow), modifier = Modifier.padding(horizontal = Tokens.s4))
        }
    }
}

/** [onFiles]: a second button, to pick another file of the title. [autofocus] off inside a top-bar tab: grabbing focus there pulls it out of the bar as the user moves along it. */
@Composable
fun ErrorView(title: String, error: String, actionLabel: String = stringResource(R.string.retry), autofocus: Boolean = true, boxed: Boolean = false, onFiles: (() -> Unit)? = null, onRetry: (() -> Unit)?) {
    val retry = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().padding(Tokens.s4), contentAlignment = Alignment.Center) {
        Column(if (boxed) Modifier.artBox() else Modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Tokens.s1))
            Text(error, color = Tokens.textSecondary, textAlign = TextAlign.Center, maxLines = Specs.Dialog.ERROR_LINES, overflow = TextOverflow.Ellipsis)
            if (onRetry != null) {
                Spacer(Modifier.height(Tokens.s3))
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.s1)) {
                    TvButton(onClick = onRetry, modifier = Modifier.focusRequester(retry)) { Text(actionLabel) }
                    if (onFiles != null) TvOutlinedButton(onClick = onFiles) { Text(stringResource(R.string.all_files)) }
                }
                if (autofocus) LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
            }
        }
    }
}

/** What a message sits in over artwork (standard B27). */
@Composable
fun Modifier.artBox() = widthIn(max = Specs.TitlePage.columnMax).background(Tokens.surface, Tokens.shapePanel).padding(Tokens.s3)

/**
 * The panel of a page that is a list [overArt] (standard B35): on what holds the list and its heading, before the list's own scrolling,
 * so that it stays while the rows move inside it. Nothing where there is no artwork behind.
 */
fun Modifier.listPanel(overArt: Boolean) = if (overArt) background(Tokens.listPanel, Tokens.shapePanel).padding(Tokens.s1) else this

@Composable
fun EmptyView(message: String, boxed: Boolean = false) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Same side margin and centring as LoadingView/ErrorView, so a long message never runs to the screen edge.
        Text(message, color = Tokens.textMuted, textAlign = TextAlign.Center, style = androidx.compose.material3.LocalTextStyle.current.copy(shadow = Tokens.textShadow.takeIf { !boxed }), modifier = Modifier.padding(horizontal = Tokens.s4).then(if (boxed) Modifier.artBox() else Modifier))
    }
}

/** How a screen leads to the field of the TMDB key. Null: it has no way there. */
val LocalAddTmdb = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

/** In the place of an empty list whose titles need a TMDB key (standard B990). */
@Composable
internal fun NeedsTmdb(add: () -> Unit, focus: FocusRequester = remember { FocusRequester() }, autofocus: Boolean = false) {
    if (autofocus) FocusOnce(focus, true)
    Column(
        Modifier.fillMaxSize().padding(horizontal = Tokens.s4).focusProperties { onEnter = { focus.requestFocus() } }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(Tokens.s2, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.needs_tmdb), color = Tokens.textMuted, textAlign = TextAlign.Center)
        TvButton(add, Modifier.focusRequester(focus)) { Text(stringResource(R.string.needs_tmdb_add)) }
    }
}

const val APP_NAME = "Replayer"

/** The app's name, its letters [height] high: in the logo's own colours, or all in [tint] where it stands on a theme's background. */
@Composable
fun Wordmark(height: Dp, modifier: Modifier = Modifier, tint: Color? = null) {
    val name = painterResource(R.drawable.wordmark)
    Image(
        name, APP_NAME,
        modifier.height(height).aspectRatio(name.intrinsicSize.width / name.intrinsicSize.height),
        colorFilter = tint?.let(ColorFilter::tint),
    )
}

/** Section title, as on LG: large title, muted subtitle, optional action on the right. */
@Composable
fun SectionHeader(title: String, subtitle: String? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = Tokens.s2), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            if (subtitle != null) Text(subtitle, color = Tokens.textSecondary, style = MaterialTheme.typography.bodyMedium)
        }
        trailing?.invoke()
    }
}

/**
 * Focus ring for controls (rail items, chips, buttons): the Material focus
 * tint is too faint from the sofa. No zoom, so layouts don't shift.
 */
@Composable
fun Modifier.focusRing(shape: androidx.compose.ui.graphics.Shape = Tokens.shapePill): Modifier {
    var focused by remember { androidx.compose.runtime.mutableStateOf(false) }
    return onFocusChanged { focused = it.hasFocus }
        .then(if (focused) Modifier.border(Tokens.focusRingWidth, Tokens.focus, shape) else Modifier)
}

/**
 * The app's one choice chip (lists, seasons, marks, settings options). One state at a time, like the
 * top-bar tabs: focused = white with black text; selected = accent fill; otherwise an outline.
 * [overArt]: it sits on a backdrop, so its label gets [Tokens.textShadow] while the chip has no fill.
 */
@Composable
fun SelectChip(
    label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null, overArt: Boolean = false, open: Boolean = false,
) = SmallControl(label, selected, onClick, modifier.choice(selected), icon, overArt, Tokens.shapeChip, open)

/** The choices of a [Choices] row, first to last, and whether each is chosen. */
private val LocalChoices = androidx.compose.runtime.staticCompositionLocalOf<MutableMap<FocusRequester, Boolean>?> { null }

/**
 * A row of [SelectChip]s, whose layout takes the modifier given to [content]: the arrows enter it from above or below on the
 * chosen one, or on the first if none is (standard B416). Without choices, buttons only, they go to the nearest.
 * [filters]: any number may be on, so always on the first.
 */
@Composable
internal fun Choices(filters: Boolean = false, content: @Composable (Modifier) -> Unit) {
    val choices = remember { linkedMapOf<FocusRequester, Boolean>() }
    val landing = Modifier.focusProperties {
        onEnter = {
            if (requestedFocusDirection in UP_DOWN) (choices.entries.firstOrNull { it.value && !filters } ?: choices.entries.firstOrNull())?.key?.requestFocus()
        }
    }.focusGroup()
    androidx.compose.runtime.CompositionLocalProvider(LocalChoices provides choices) { content(landing) }
}

/** Goes to [first], the first filter of a lazy [row], also when the row has scrolled past it (standard B416). */
@Composable
internal fun rememberToFilters(first: FocusRequester, row: androidx.compose.foundation.lazy.LazyListState): () -> Unit {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    return {
        if (!runCatching { first.requestFocus() }.getOrDefault(false)) scope.launch {
            row.scrollToItem(0)
            androidx.compose.runtime.withFrameNanos { }
            runCatching { first.requestFocus() }
        }
    }
}

/** Makes this one of the choices of the [Choices] it is in, if any. */
@Composable
internal fun Modifier.choice(chosen: Boolean): Modifier {
    val choices = LocalChoices.current ?: return this
    val me = remember { FocusRequester() }
    androidx.compose.runtime.SideEffect { choices[me] = chosen }
    androidx.compose.runtime.DisposableEffect(me) { onDispose { choices -= me } }
    return focusRequester(me)
}

/** A small button beside other controls (settings rows): it does something, where a [SelectChip] is a choice that stays on. */
@Composable
fun ActionChip(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) = SmallControl(label, false, onClick, modifier, null, false, Tokens.shapePill)

@Composable
private fun SmallControl(
    label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector?, overArt: Boolean, shape: androidx.compose.ui.graphics.Shape, open: Boolean = false,
) {
    val filled = selected || open
    val control = rememberControl(
        if (filled) Tokens.onAccent else Tokens.textSecondary,
        if (filled) Tokens.accentFill else Color.Transparent, if (filled) Color.Transparent else Tokens.outline,
        // The focus is in its menu while that is open (standard B253b).
        showsFocus = !open,
    )
    Row(
        modifier
            // Never narrower than tall: a lone arrow would be a sliver in a theme with tight spacing.
            .heightIn(min = Specs.Chip.height).widthIn(min = Specs.Chip.height)
            .then(control.pressable(shape, onClick = onClick))
            .padding(horizontal = Tokens.sMid),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.sHalf, Alignment.CenterHorizontally),
    ) {
        // Focus paints every chip the same: the tick is what still says it is on.
        if (selected) androidx.compose.material3.Icon(Icons.Rounded.Check, null, tint = control.content(), modifier = Modifier.size(Specs.Chip.icon))
        if (icon != null) androidx.compose.material3.Icon(icon, null, tint = control.content(), modifier = Modifier.size(Specs.Chip.icon))
        Label(label, control.content(), MaterialTheme.typography.labelLarge.copy(shadow = Tokens.textShadow.takeIf { overArt && !control.focused && !filled }))
    }
}

/**
 * True while the last input was a key, false after a touch (Android's touch mode). In touch mode no button or card can
 * hold focus and every request for it fails, so what needs focus asks again once this turns true.
 */
@Composable
fun keyInput(): Boolean =
    androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Keyboard

/** Asks for focus once [ready] becomes true (content loaded), and again when keys take over from touch ([keyInput]). */
@Composable
fun FocusOnce(requester: FocusRequester, ready: Boolean) {
    val keys = keyInput()
    LaunchedEffect(ready, keys) { if (ready && keys) runCatching { requester.requestFocus() } }
}

/** Focusable focus target for a list row: button-like inversion is for buttons; rows use the card ring. */
@Composable
// Full-width rows don't zoom: they would overflow the screen edges.
fun Modifier.focusRow(onClick: () -> Unit, focusRequester: FocusRequester? = null): Modifier =
    focusCard(onClick, focusRequester, zoom = false).background(Tokens.surface).padding(Tokens.s2)


/** A release's languages, as a [Tag]: flag emoji, the app's own flags (ca, eu, gl), else the code. */
@Composable
fun LanguageTag(badges: List<LanguageBadge>) {
    Row(
        Modifier.background(Tokens.surfaceHigh, Tokens.shapeTag).padding(horizontal = Specs.Tag.padH, vertical = Specs.Tag.padV),
        horizontalArrangement = Arrangement.spacedBy(Tokens.sHalf),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        badges.forEach { b ->
            val own = when (b.own) {
                "ca" -> com.nubusoft.replayer.R.drawable.flag_ca
                "eu" -> com.nubusoft.replayer.R.drawable.flag_eu
                "gl" -> com.nubusoft.replayer.R.drawable.flag_gl
                else -> null
            }
            when {
                own != null -> androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(own), b.code,
                    Modifier.height(with(androidx.compose.ui.platform.LocalDensity.current) { MaterialTheme.typography.labelMedium.fontSize.toDp() }),
                )
                b.emoji != null -> Text(b.emoji, style = MaterialTheme.typography.labelMedium)
                else -> Text(b.code, color = Tokens.textSecondary, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/**
 * A word or two on a control or a tag: one line that never breaks. Where a label may not fit, its row scrolls
 * ([scrollIfCut]) or wraps whole items; no screen shortens one by hand.
 */
@Composable
fun Label(text: String, color: Color, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier) =
    Text(text, modifier, color, style = style, maxLines = 1, softWrap = false)

/** For a row that may be wider than its place: still when it fits, scrolling when it doesn't. */
fun Modifier.scrollIfCut(): Modifier = basicMarquee(iterations = Int.MAX_VALUE)

/** The same, but only while [moving]: still, it shows its beginning. */
fun Modifier.scrollIfCut(moving: Boolean): Modifier = if (moving) scrollIfCut() else clipToBounds().wrapContentWidth(Alignment.Start, unbounded = true)

/** Small rounded label: year, counts, latest episode. */
@Composable
fun Tag(text: String, color: androidx.compose.ui.graphics.Color = Tokens.surfaceHigh, textColor: androidx.compose.ui.graphics.Color = Tokens.textSecondary) {
    Label(text, textColor, MaterialTheme.typography.labelMedium, Modifier.background(color, Tokens.shapeTag).padding(horizontal = Specs.Tag.padH, vertical = Specs.Tag.padV))
}

/**
 * Text field that opens the on-screen keyboard only when chosen. With a
 * D-pad, focus stops on the field without opening the keyboard; OK opens it.
 * Touch is unchanged: a tap focuses the field and opens the keyboard.
 */
@Composable
fun TextInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    /** Open the keyboard as soon as the field appears (Search), instead of waiting for OK. */
    autoOpen: Boolean = false,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    /** Each increase opens the keyboard on this field, wherever focus is (Search's top-bar button). */
    openRequests: Int = 0,
) {
    val dpad = keyInput()
    val field = remember { FocusRequester() }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(openRequests) {
        if (!autoOpen && openRequests == 0) return@LaunchedEffect
        editing = true
        kotlinx.coroutines.android.awaitFrame() // canFocus follows editing on the next frame
        runCatching { field.requestFocus() }
        keyboard?.show()
    }
    Box(
        modifier
            .focusRing(Tokens.shapePanel)
            .clickable(enabled = dpad && !editing, indication = null, interactionSource = null) {
                editing = true
                field.requestFocus()
            },
    ) {
        // Filled, no indicator line: the focus ring is the field's only border (an outlined field inside the
        // ring read as two boxes, with the label cutting into the inner one).
        androidx.compose.material3.TextField(
            value, { onValueChange(com.nubusoft.replayer.data.cleanText(it, keyboardOptions.keyboardType == androidx.compose.ui.text.input.KeyboardType.Number)) },
            label = { Text(label) }, singleLine = true,
            leadingIcon = leadingIcon?.let { { androidx.compose.material3.Icon(it, null, tint = Tokens.textSecondary) } },
            shape = Tokens.shapePanel,
            colors = androidx.compose.material3.TextFieldDefaults.colors(
                focusedContainerColor = Tokens.surfaceHigh, unfocusedContainerColor = Tokens.surface,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                focusedLabelColor = Tokens.textSecondary, unfocusedLabelColor = Tokens.textSecondary,
                cursorColor = Tokens.accentText,
            ),
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, visualTransformation = visualTransformation,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(field)
                .focusProperties { canFocus = !dpad || editing }
                // Entered by touch counts too: a keyboard's first key ends touch mode, and would throw the focus out.
                .onFocusChanged { editing = it.isFocused }
                // A single-line field keeps Up/Down for its cursor, which left a remote stuck in it.
                .onPreviewKeyEvent { e ->
                    val direction = when (e.key) {
                        androidx.compose.ui.input.key.Key.DirectionDown -> androidx.compose.ui.focus.FocusDirection.Down
                        androidx.compose.ui.input.key.Key.DirectionUp -> androidx.compose.ui.focus.FocusDirection.Up
                        else -> null
                    }
                    if (!dpad || direction == null) false
                    else (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown).also { if (it) focusManager.moveFocus(direction) }
                },
        )
    }
}


/**
 * How list and grid items change when a refresh reorders, adds or removes them: they slide to their new
 * place and fade in or out, instead of jumping. Items need stable keys.
 */
fun androidx.compose.foundation.lazy.LazyItemScope.refreshMotion(): Modifier = Modifier.animateItem(
    // New items appear at once: a fade-in from 0 leaves rows blank while frames are slow (cold start).
    fadeInSpec = null,
    placementSpec = androidx.compose.animation.core.tween(Tokens.MOVE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing),
    fadeOutSpec = androidx.compose.animation.core.tween(Tokens.FADE_MS),
)

fun androidx.compose.foundation.lazy.grid.LazyGridItemScope.refreshMotion(): Modifier = Modifier.animateItem(
    // New items appear at once: a fade-in from 0 leaves rows blank while frames are slow (cold start).
    fadeInSpec = null,
    placementSpec = androidx.compose.animation.core.tween(Tokens.MOVE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing),
    fadeOutSpec = androidx.compose.animation.core.tween(Tokens.FADE_MS),
)

/**
 * App buttons: the chip focus style (docs/ui.md), white fill and black content when focused, instead of
 * Material's ring. [TvButton] is the filled (primary) one, [TvOutlinedButton] the secondary one, [TvTextButton] the tertiary one.
 */
/**
 * A bar that content scrolls under: the page colour, semi-translucent at the top edge and fading to clear at the bottom,
 * so posters pass beneath it gradually instead of being cut by a hard edge. Put it on the bar, make the bar overlay
 * the scrolling area, and give that area a top inset of the bar's own height (docs/ui.md, "Fade bars").
 */
fun Modifier.fadeBar(): Modifier = drawWithCache {
    // The fade has its own height, whatever the bar's: a tall bar (Search with its filters) stays solid behind all it holds.
    val solid = (1f - Tokens.fadeBarFade.toPx() / size.height).coerceAtLeast(0.55f)
    val brush = androidx.compose.ui.graphics.Brush.verticalGradient(
        0f to Tokens.background.copy(alpha = Tokens.FADE_BAR_ALPHA),
        solid to Tokens.background.copy(alpha = Tokens.FADE_BAR_ALPHA),
        solid + (1f - solid) * 0.55f to Tokens.background.copy(alpha = Tokens.FADE_BAR_ALPHA * 0.45f),
        1f to androidx.compose.ui.graphics.Color.Transparent,
    )
    onDrawBehind { drawRect(brush) }
}

/**
 * Scrolls to this when it appears (or [key] changes): what a tap opens or answers further down would go unnoticed. On
 * a phone, clear of the pill the page scrolls under. [below]: what follows it that should also show.
 */
@Composable
fun Modifier.showItself(key: Any? = Unit, below: androidx.compose.ui.unit.Dp = 0.dp): Modifier {
    val view = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val extra = with(androidx.compose.ui.platform.LocalDensity.current) { (below + if (isPhone()) Specs.NavBar.bottomHeight + Tokens.s4 + LocalNavInset.current else 0.dp).toPx() }
    LaunchedEffect(key) {
        androidx.compose.runtime.withFrameNanos { }
        view.bringIntoView(androidx.compose.ui.geometry.Rect(0f, 0f, size.width.toFloat(), size.height + extra))
    }
    return this.onSizeChanged { size = it }.bringIntoViewRequester(view)
}

/**
 * How much of a list's top fades out: up to [max] of the row cut there, never into the next one nor more than is cut,
 * so a row that rests a few pixels off keeps its name.
 */
internal fun cutRowFade(rowTops: List<Int>, max: Float): Float {
    val cut = -(rowTops.firstOrNull() ?: 0)
    if (cut <= 0) return 0f
    return minOf(max, cut.toFloat(), rowTops.firstOrNull { it >= 0 }?.toFloat() ?: max)
}

/**
 * What is cut at the top of a scrolling area under something that stays fades out there (standard B34, B223). It goes right
 * before the area's own scrolling, after any padding or background that doesn't move.
 */
internal fun Modifier.fadeCut(state: androidx.compose.foundation.lazy.LazyListState): Modifier = fadeTop {
    cutRowFade(state.layoutInfo.run { visibleItemsInfo.map { it.offset - viewportStartOffset } }, Tokens.fadeBarFade.toPx())
}

internal fun Modifier.fadeCut(state: androidx.compose.foundation.lazy.grid.LazyGridState): Modifier = fadeTop {
    cutRowFade(state.layoutInfo.run { visibleItemsInfo.map { it.offset.y - viewportStartOffset } }, Tokens.fadeBarFade.toPx())
}

internal fun Modifier.fadeCut(state: androidx.compose.foundation.ScrollState): Modifier = fadeTop { minOf(Tokens.fadeBarFade.toPx(), state.value.toFloat()) }

/**
 * Clips top and bottom only: Home's rows still reach into the side margins (the peek of the card before the focused one).
 * Only the band that fades is drawn through a layer, and only while something is cut.
 */
private fun Modifier.fadeTop(height: androidx.compose.ui.unit.Density.() -> Float): Modifier = drawWithContent {
    val fade = height()
    val left = -size.width
    val right = size.width * 2
    clipRect(left, fade, right, size.height) { this@drawWithContent.drawContent() }
    if (fade <= 0f) return@drawWithContent
    val band = Rect(left, 0f, right, fade)
    drawContext.canvas.saveLayer(band, Paint())
    clipRect(left, 0f, right, fade) { this@drawWithContent.drawContent() }
    // A mask: only its opacity counts.
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Tokens.videoBlack), 0f, fade), band.topLeft, band.size, blendMode = BlendMode.DstIn)
    drawContext.canvas.restore()
}

/** The lower edge of a text fades out while there is more of it below. Right before its scrolling. */
internal fun Modifier.fadeMore(state: androidx.compose.foundation.ScrollState): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val left = if (state.maxValue == Int.MAX_VALUE) 0 else state.maxValue - state.value
    val fade = minOf(Tokens.fadeBarFade.toPx(), left.toFloat())
    if (fade > 0f) drawRect(Brush.verticalGradient(listOf(Tokens.videoBlack, Color.Transparent), size.height - fade, size.height), Offset(0f, size.height - fade), Size(size.width, fade), blendMode = BlendMode.DstIn)
}

/** [fadeBar] turned over, for a bar at the bottom edge. */
fun Modifier.fadeBarBottom(): Modifier = background(
    androidx.compose.ui.graphics.Brush.verticalGradient(
        0f to androidx.compose.ui.graphics.Color.Transparent,
        0.35f to Tokens.background.copy(alpha = Tokens.FADE_BAR_ALPHA * 0.85f),
        1f to Tokens.background.copy(alpha = Tokens.FADE_BAR_ALPHA),
    ),
)

@Composable
fun TvButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    PillButton(onClick, modifier, enabled, rememberControl(Tokens.onAccent, Tokens.accentFill), content = content)

@Composable
fun TvOutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    PillButton(onClick, modifier, enabled, rememberControl(Tokens.textPrimary, line = Tokens.outline), content = content)

/**
 * The tertiary one: bare text and icon until focused, then the same filled pill as the others.
 * [overArt]: it sits on a backdrop, so its bare text gets [Tokens.textShadow].
 */
@Composable
fun TvTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, overArt: Boolean = false, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val control = rememberControl()
    PillButton(onClick, modifier, enabled, control, Specs.Button.textPadding, Tokens.textShadow.takeIf { overArt && !control.focused }, content)
}

/** What the three buttons share; only what they look like at rest differs. */
@Composable
private fun PillButton(
    onClick: () -> Unit, modifier: Modifier, enabled: Boolean, control: Control, padding: androidx.compose.foundation.layout.PaddingValues = Specs.Button.padding,
    shadow: androidx.compose.ui.graphics.Shadow? = null, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val color = control.content()
    Row(
        modifier.heightIn(min = Specs.Button.height).then(if (enabled) Modifier else Modifier.alpha(Tokens.DISABLED))
            .then(control.pressable(Tokens.shapePill, enabled, onClick)).semantics { role = androidx.compose.ui.semantics.Role.Button }.padding(padding),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides color) {
            androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(shadow = shadow)) { content() }
        }
    }
}

/**
 * A shadow that follows the drawn shape of a transparent image, on every API level (blur needs 31): the content
 * itself, tinted dark, drawn a few times underneath. Put it last, after any padding.
 */
private fun Modifier.logoShadow(): Modifier = drawWithCache {
    val paint = androidx.compose.ui.graphics.Paint().apply { colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Tokens.logoShadowColor) }
    val bounds = androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset.Zero, size)
    val step = Specs.TitlePage.logoShadowStep.toPx()
    onDrawWithContent {
        for (i in Specs.TitlePage.LOGO_SHADOW_COPIES downTo 1) translate(step * i, step * i) {
            drawContext.canvas.saveLayer(bounds, paint)
            this@onDrawWithContent.drawContent()
            drawContext.canvas.restore()
        }
        drawContent()
    }
}

/** What a title's logo is like, and so how it is drawn (standard B304): over a dark picture as each says; a light theme draws all as they are but [Light], which it doesn't show. */
internal sealed interface LogoLook {
    data object AsItIs : LogoLook
    /** So light that it is lost in a light theme. */
    data object Light : LogoLook
    /** Dark, and black or grey all over: nothing but its shape would be lost. */
    data object White : LogoLook
    /** Dark, with a colour of its own or several, and the pixels whose shape glows. */
    class Glowing(val pixels: android.graphics.Bitmap) : LogoLook
}

/** The addresses of the logos found to be [LogoLook.Light]. */
private val lightLogos = androidx.compose.runtime.mutableStateMapOf<String, Unit>()

/** [url], or null where the theme is light and its logo is known not to read there: the title is written instead (standard B203, B304). */
fun readableLogo(url: String?): String? = url?.takeUnless { Tokens.lightTheme && it in lightLogos }

/** A title's logo over artwork, with its [logoShadow]; a dark one in white, or with a light glow of its shape if it has any colour (standard B304). */
@Composable
fun TitleLogo(url: String, name: String, modifier: Modifier, alignment: Alignment = Alignment.Center, shadow: Boolean = true, onLoaded: () -> Unit = {}, onError: () -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var image by remember(url) { mutableStateOf<coil3.Image?>(null) }
    // Null until its pixels are read.
    var look by remember(url) { mutableStateOf<LogoLook?>(null) }
    val light = Tokens.lightTheme
    // One kept in memory may come before the effect starts: read there, it would be told of twice.
    val picture = image
    LaunchedEffect(picture, light) {
        val shown = picture ?: return@LaunchedEffect
        look = logoLooks.of(url, shown.width, shown.height) { runCatching { shown.toBitmap() }.getOrNull() }
        // Not before: a light theme may not show it.
        if (light) if (look == LogoLook.Light) lightLogos[url] = Unit else onLoaded()
    }
    val now = look
    val behind = when {
        light -> if (now == null || now == LogoLook.Light) Modifier.alpha(0f) else Modifier.logoShadow()
        now is LogoLook.Glowing -> Modifier.logoGlow(now.pixels, alignment)
        shadow && now != null -> Modifier.logoShadow()
        else -> Modifier
    }
    AsyncImage(
        // In memory, not on the graphics card: its pixels are read, and bringing them back held up the drawing.
        remember(url) { coil3.request.ImageRequest.Builder(context).data(url).allowHardware(false).build() }, name, contentScale = ContentScale.Fit, alignment = alignment,
        colorFilter = if (now == LogoLook.White && !light) androidx.compose.ui.graphics.ColorFilter.tint(Tokens.logoWhite) else null,
        onSuccess = { image = it.result.image; if (!light) onLoaded() }, onError = { onError() }, modifier = modifier.then(behind),
    )
}

/** The looks of the last logos drawn, by address and size: the pixels of each are read once. */
internal class LogoLooks {
    private val known = android.util.LruCache<Triple<String, Int, Int>, LogoLook>(32)

    suspend fun of(url: String, width: Int, height: Int, pixels: () -> android.graphics.Bitmap?): LogoLook = Triple(url, width, height).let { key ->
        known[key] ?: withContext(Dispatchers.Default) { pixels()?.let(::logoLook)?.also { known.put(key, it) } ?: LogoLook.AsItIs }
    }
}

private val logoLooks = LogoLooks()

internal fun logoLook(logo: android.graphics.Bitmap): LogoLook = when {
    (meanLightness(logo) ?: 1f) >= Specs.TitlePage.LOGO_LIGHT -> LogoLook.Light
    (meanLightness(logo) ?: 1f) >= Specs.TitlePage.LOGO_DARK -> LogoLook.AsItIs
    ofOneColour(logo) && chroma(logo) < Specs.TitlePage.LOGO_CHROMA -> LogoLook.White
    else -> LogoLook.Glowing(logo)
}

/** [each] pixel of [logo] that is seen: at least half opaque. */
private inline fun seenPixels(logo: android.graphics.Bitmap, each: (Int) -> Unit) {
    val row = IntArray(logo.width)
    for (y in 0 until logo.height) {
        logo.getPixels(row, 0, logo.width, 0, y, logo.width, 1)
        for (p in row) if (p ushr 24 >= 128) each(p)
    }
}

private fun red(p: Int) = p shr 16 and 0xFF
private fun green(p: Int) = p shr 8 and 0xFF
private fun blue(p: Int) = p and 0xFF

/** Of the pixels of [logo] that are seen, 0 to 1, as the eye weighs the colours (Rec. 709); null if there are none. */
internal fun meanLightness(logo: android.graphics.Bitmap): Float? {
    var sum = 0.0
    var seen = 0L
    seenPixels(logo) { p ->
        sum += 0.2126 * red(p) + 0.7152 * green(p) + 0.0722 * blue(p)
        seen++
    }
    return if (seen == 0L) null else (sum / seen / 255).toFloat()
}

/** How far apart the largest and the smallest channel of the mean colour of what is seen of [logo] are, 0 to 255: next to nothing in a grey. */
internal fun chroma(logo: android.graphics.Bitmap): Double {
    var r = 0.0
    var g = 0.0
    var b = 0.0
    var seen = 0L
    seenPixels(logo) { p -> r += red(p); g += green(p); b += blue(p); seen++ }
    return if (seen == 0L) 0.0 else (maxOf(r, g, b) - minOf(r, g, b)) / seen
}

/** Whether nearly all the pixels of [logo] that are seen lie near their mean colour. Bitmap gives them with the opacity divided out. */
internal fun ofOneColour(logo: android.graphics.Bitmap): Boolean {
    var r = 0.0
    var g = 0.0
    var b = 0.0
    var seen = 0L
    seenPixels(logo) { p -> r += red(p); g += green(p); b += blue(p); seen++ }
    if (seen == 0L) return false
    r /= seen; g /= seen; b /= seen
    val reach = Specs.TitlePage.LOGO_COLOUR_REACH * Specs.TitlePage.LOGO_COLOUR_REACH
    var near = 0L
    seenPixels(logo) { p -> if ((red(p) - r).pow(2) + (green(p) - g).pow(2) + (blue(p) - b).pow(2) <= reach) near++ }
    return near >= seen * Specs.TitlePage.LOGO_ONE_COLOUR
}

/** [logo]'s shape, blurred and light, under where [ContentScale.Fit] and [alignment] put it. A mask's blur works on every API level. */
internal fun Modifier.logoGlow(logo: android.graphics.Bitmap, alignment: Alignment): Modifier = drawWithCache {
    if (size.isEmpty()) return@drawWithCache onDrawWithContent { drawContent() }
    val scale = minOf(size.width / logo.width, size.height / logo.height)
    val drawn = androidx.compose.ui.unit.IntSize((logo.width * scale).toInt(), (logo.height * scale).toInt())
    val place = alignment.align(drawn, androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()), layoutDirection)
    val offset = IntArray(2)
    val blur = android.graphics.Paint().apply { maskFilter = android.graphics.BlurMaskFilter(Specs.TitlePage.logoGlowBlur.toPx() / scale, android.graphics.BlurMaskFilter.Blur.NORMAL) }
    val shape = logo.extractAlpha(blur, offset)
    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { color = Tokens.logoGlow.toArgb() }
    onDrawWithContent {
        drawContext.canvas.nativeCanvas.run {
            save()
            translate(place.x.toFloat(), place.y.toFloat())
            scale(scale, scale)
            drawBitmap(shape, offset[0].toFloat(), offset[1].toFloat(), paint)
            restore()
        }
        drawContent()
    }
}

/** Whether the Home row around a card has focus: only that row reserves room for the focus zoom. */
val LocalRowActive = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<Boolean>> { androidx.compose.runtime.mutableStateOf(true) }

/** Answers a child's bring-into-view request with this node's whole, unscaled bounds. */
private class SlotBounds : androidx.compose.foundation.relocation.BringIntoViewResponder {
    var size = androidx.compose.ui.unit.IntSize.Zero
    override fun calculateRectForParent(localRect: androidx.compose.ui.geometry.Rect) =
        androidx.compose.ui.geometry.Rect(0f, 0f, size.width.toFloat(), size.height.toFloat())
    override suspend fun bringChildIntoView(localRect: () -> androidx.compose.ui.geometry.Rect?) = Unit
}

/** The page margins of a poster grid: under [topInset] (a bar that fades over it) and clear of what floats at the bottom. */
@Composable
fun posterGridPadding(topInset: androidx.compose.ui.unit.Dp): androidx.compose.foundation.layout.PaddingValues {
    val edge = Specs.Poster.edge()
    return androidx.compose.foundation.layout.PaddingValues(
        start = edge + LocalContentStart.current, end = edge + LocalContentEnd.current,
        top = Specs.Poster.gap() + topInset, bottom = if (isTv()) Tokens.overscanV else edge + LocalBottomInset.current,
    )
}

/** Android's own dialog, drawn at the page's scale (standard B501): being a window of its own, it would start from the system's density, without the TV's. */
@Composable
fun AppDialog(
    onDismiss: () -> Unit, properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(), content: @Composable () -> Unit,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.ui.window.Dialog(onDismiss, properties) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density, content = content)
    }
}

/** A question or a short menu, as Material 3's `AlertDialog`, which can't be given a scale: it opens its own window and measures itself in it. */
@Composable
fun AskDialog(
    onDismiss: () -> Unit, title: String, titleLines: Int = Int.MAX_VALUE, confirm: @Composable () -> Unit, dismiss: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) = AppDialog(onDismiss) {
    androidx.compose.material3.Surface(
        Modifier.heldKeys().widthIn(Specs.Question.minWidth, Specs.Question.maxWidth).semantics { paneTitle = title },
        Tokens.shapeDialog, Tokens.surface, Tokens.textPrimary,
    ) {
        Column(Modifier.padding(Specs.Question.padding)) {
            Text(title, Modifier.padding(bottom = if (text == null) Specs.Question.underText else Specs.Question.underTitle), style = MaterialTheme.typography.headlineSmall, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
            if (text != null) Box(Modifier.weight(1f, fill = false).padding(bottom = Specs.Question.underText)) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Tokens.textSecondary) {
                    androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
                }
            }
            // Laid out from the end, as Material does: the positive one is last and, where they don't fit in a row, on top.
            val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
            val ltr = androidx.compose.ui.unit.LayoutDirection.Ltr
            val back = if (direction == ltr) androidx.compose.ui.unit.LayoutDirection.Rtl else ltr
            Box(Modifier.align(Alignment.End)) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides back) {
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Specs.Question.betweenButtons)) {
                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides direction) { confirm(); dismiss?.invoke() }
                    }
                }
            }
        }
    }
}

/** A window over the dimmed page, as big as what it holds up to [size]. Back closes it; a tap outside does nothing (standard B500). */
@Composable
fun WindowDialog(
    onDismiss: () -> Unit, size: Modifier = Modifier.widthIn(max = Specs.Dialog.maxWidth),
    /** Around the window, on top of the TV's safe margins. */
    margin: androidx.compose.ui.unit.Dp = Tokens.s2,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) = AppDialog(onDismiss, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
    Box(Modifier.heldKeys().fillMaxSize().safeDrawingPadding().tvOverscan().padding(margin), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Surface(size, Tokens.shapeDialog, Tokens.surface, Tokens.textPrimary) {
            Column(Modifier.padding(Tokens.s3), verticalArrangement = Arrangement.spacedBy(Tokens.s2), content = content)
        }
    }
}

/** A remote's up and down move [text], in a window whose buttons are a single row. */
@Composable
fun Modifier.keysScroll(text: androidx.compose.foundation.ScrollState): Modifier = keysScroll(text) { text.viewportSize }

@Composable
fun Modifier.keysScroll(text: androidx.compose.foundation.gestures.ScrollableState, height: () -> Int): Modifier {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    return onPreviewKeyEvent { e ->
        val step = when (e.key) { androidx.compose.ui.input.key.Key.DirectionDown -> 1; androidx.compose.ui.input.key.Key.DirectionUp -> -1; else -> return@onPreviewKeyEvent false }
        if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) scope.launch { text.animateScrollBy(step * height() / 2f) }
        true
    }
}
