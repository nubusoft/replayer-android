// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

/** As the next whole pixel: how high a line of text is drawn. */
@Composable
private fun Dp.whole(): Dp = with(LocalDensity.current) { ceil(toPx()).toDp() }

/** The kinds of device whose components differ in size. */
enum class DeviceClass { TV, TABLET, PHONE, PHONE_SIDEWAYS }

@Composable
fun deviceClass(): DeviceClass = when {
    isTv() -> DeviceClass.TV
    !isPhone() -> DeviceClass.TABLET
    isPhoneSideways() -> DeviceClass.PHONE_SIDEWAYS
    else -> DeviceClass.PHONE
}

/** The same for sizes made of the theme's scales, read each time so they follow it. */
class PerDeviceSpace(private val tv: () -> Dp, private val tablet: () -> Dp, private val phone: () -> Dp) {
    @Composable
    operator fun invoke(): Dp = when (deviceClass()) {
        DeviceClass.TV -> tv()
        DeviceClass.TABLET -> tablet()
        else -> phone()
    }
}

/** A size with a value for each kind of device: `Specs.Poster.rowWidth()`. */
class PerDevice<T>(private val tv: T, private val tablet: T, private val phone: T, private val sideways: T = phone) {
    @Composable
    operator fun invoke(): T = when (deviceClass()) {
        DeviceClass.TV -> tv
        DeviceClass.TABLET -> tablet
        DeviceClass.PHONE -> phone
        DeviceClass.PHONE_SIDEWAYS -> sideways
    }
}

/**
 * Every component's own sizes (docs/ui.md, "Components"). Colours, corners and gaps come from [Tokens]; a value is here when
 * it belongs to one component. Those built from the spacing scale are getters, so they follow the theme's density.
 */
object Specs {
    /** Smallest target a finger hits reliably (Material). A limit, not a style: no theme changes it. */
    val touchTarget = 48.dp

    object Button {
        val height = 40.dp
        val padding get() = PaddingValues(horizontal = Tokens.s3, vertical = Tokens.s1)
        /** The text button's, which has no outline to stand off from. */
        val textPadding get() = PaddingValues(horizontal = Tokens.sMid, vertical = Tokens.s1)
        /** A button as wide as its column (title page, Random) grows no more than this. */
        val columnWidth = 460.dp
    }

    object Chip {
        val height = 32.dp
        val icon = 18.dp
    }

    /** The choices a filter chip opens. */
    object Menu {
        val minWidth = 112.dp
        val maxWidth = 280.dp
        val item = 40.dp
    }

    object Tag {
        // Not from the spacing scale: a roomy theme would push the last tag of a file off a phone.
        val padH = 8.dp
        val gap = 8.dp
        val padV = 2.dp
    }

    object Field {
        /** Material's own, which grows with its text. */
        @Composable
        fun searchHeight() = maxOf(56.dp, MaterialTheme.typography.bodyLarge.line() + 32.dp)
    }

    object Progress {
        /** A small spinner's line. */
        val stroke = 2.dp
    }

    object Focus {
        const val ZOOM = 1.06f
        val glow = 16.dp
    }

    object Poster {
        const val RATIO = 2f / 3f
        /** In a Home row. */
        val rowWidth = PerDeviceSpace(tv = { 100.dp * Tokens.posterScale }, tablet = { 104.dp * Tokens.posterScale }, phone = { 104.dp * Tokens.posterScale })
        /** Narrowest in a grid, which fits as many columns as it can. On TV nine to a row, two full rows on screen. */
        val gridWidth = PerDeviceSpace(tv = { 88.dp * Tokens.posterScale }, tablet = { 104.dp * Tokens.posterScale }, phone = { 104.dp * Tokens.posterScale })
        val gap = PerDeviceSpace(tv = { Tokens.sMid }, tablet = { Tokens.s2 }, phone = { Tokens.s2 })
        /** Around a grid or row. On TV just room for the focus glow: the screen's own margin does the rest. */
        val edge = PerDeviceSpace(tv = { Tokens.s1 }, tablet = { Tokens.s2 }, phone = { Tokens.s2 })
        /** The TV's focused card in a row: bigger, pinned at the row's left edge. */
        const val ROW_ZOOM = 1.3f

        /** How far in a started title is: a bar along the bottom, and where it stopped above it. */
        val barHeight = 5.dp
        val barSide = 8.dp
        val barTop = 14.dp
        val barBottom = 6.dp
        val labelPadH = 6.dp
        val labelPadV = 2.dp
        val labelEnd = 6.dp
        val labelBottom = 10.dp
        val labelAboveBar = 17.dp
    }

    object HomeRow {
        val gap = PerDeviceSpace(tv = { Tokens.s1 }, tablet = { Tokens.s3 }, phone = { Tokens.s3 })
        /** TV: how much of the card before the focused one shows at the left. */
        const val PEEK = 0.25f
        /** From the top of a row's title to the bottom of its focused card, caption included. */
        @Composable
        fun focusedHeight(): Dp {
            val type = MaterialTheme.typography
            val caption = if (Tokens.captions) Tokens.s1 + type.bodyMedium.line().whole() + type.bodySmall.line().whole() else 0.dp
            return type.titleLarge.line().whole() + Tokens.s1 + (Poster.rowWidth() / Poster.RATIO + caption) * if (isTv()) Tokens.rowZoom else 1f
        }
    }

    /** The featured title above Home's rows. */
    object Hero {
        /**
         * What its fullest title needs at the chosen text size, the same for all so that the rows below never move: the logo or the written
         * title, the line under it and [lines] of the overview, each with the room above it, and as much above and below them all.
         */
        @Composable
        fun height(lines: Int): Dp {
            val type = MaterialTheme.typography
            val written = (with(LocalDensity.current) { title.toDp() } * TITLE_LINE).whole()
            return Tokens.s2 + maxOf(logoHeight + Tokens.s2, written + Tokens.s1) + type.titleMedium.line().whole() + Tokens.s2 +
                type.bodyLarge.line().whole() * lines + Tokens.s2
        }
        /** Lines of the overview: one less where they would push part of the first row into the bottom safe margin (standard B205). [top]: of the block. */
        @Composable
        fun overviewLines(top: Dp): Int {
            val screen = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
            return if (top + height(OVERVIEW_LINES) + HomeRow.focusedHeight() <= screen - Tokens.overscanV) OVERVIEW_LINES else OVERVIEW_LINES - 1
        }
        /** Reads from the couch; a long title shrinks down to the minimum instead of wrapping. */
        val title get() = 48.sp * (textSize.intValue / 100f)
        val titleMin get() = 30.sp * (textSize.intValue / 100f)
        const val TITLE_LINE = 1.1f
        val logoHeight = 88.8.dp
        const val WIDTH = 0.85f
        const val OVERVIEW_WIDTH = 0.8f
        const val OVERVIEW_LINES = 3
        /** A poster as the background: cropped to a band in its upper part, where faces are. */
        val posterCrop = BiasAlignment(0f, -0.4f)
        /** The same background behind the other tabs, dimmed. */
        const val DIM_OTHER_TABS = 0.5f
    }

    /** The bar of tabs: a pill down the left edge, or along the bottom of a phone held upright. */
    object NavBar {
        val item = PerDevice(tv = 40.dp, tablet = 48.dp, phone = 48.dp)
        val icon = PerDevice(tv = 22.dp, tablet = 24.dp, phone = 24.dp)
        /** One margin from the screen's edge to the bar and from the bar to the content. */
        val margin get() = Tokens.s3
        val column get() = margin + 48.dp
        /** Where the content starts: after the bar and a margin, less the glow room the content adds itself. */
        val contentStart get() = column + margin - Tokens.s1
        /** The same with the bar on top, where nothing stands beside the content. */
        val contentStartUnder get() = margin - Tokens.s1
        /** The bar on top, from the screen's margin to the content. */
        val rowHeight = PerDeviceSpace(tv = { 40.dp + Tokens.s1 + Tokens.s2 }, tablet = { 48.dp + Tokens.s1 + Tokens.s2 }, phone = { 0.dp })
        /** At the bottom of a phone (Material's is 80 dp). */
        val bottomHeight = 52.dp
    }

    /** The Network tab's rows, and what stands for a file that has no picture. */
    object Network {
        val row = 48.dp
        val icon = 22.dp
        val cardIcon = 48.dp
        val note = 96.dp
        val coverMax = 320.dp
    }

    /** The row of chips above grids, a page's header. */
    object Toolbar {
        val height = 48.dp
        /** Of the letters of the app's name. */
        val nameHeight = 16.dp
        /** Of a row with the page's name in it, which grows with the text. */
        @Composable
        fun rowHeight() = maxOf(height, MaterialTheme.typography.headlineSmall.line())
    }

    object TitlePage {
        /** The text column's widest on a tablet, and any dialog's: a readable measure. */
        val columnMax = 640.dp
        /** Tablet: the details scroll past this share of the height, so the files keep the rest. */
        const val DETAILS_MAX_HEIGHT = 0.6f
        const val POSTER_WIDTH_TABLET = 0.6f
        const val POSTER_WIDTH_TV = 0.8f
        const val POSTER_HEIGHT = 0.78f
        val posterElevation = 16.dp
        val logoHeight = 64.dp
        val logoShadowStep = 1.dp
        const val LOGO_SHADOW_COPIES = 3
        /** A logo whose visible pixels are darker than this on average is drawn in white, or gets a light glow, blurred by [logoGlowBlur], if it has any colour. */
        const val LOGO_DARK = 0.25f
        /** From this on a light theme doesn't show it: it wouldn't read there. */
        const val LOGO_LIGHT = 0.6f
        /** It is of one colour if this share of them is no further than [LOGO_COLOUR_REACH] from their mean, in a straight line in 0-255 RGB. */
        const val LOGO_ONE_COLOUR = 0.99
        const val LOGO_COLOUR_REACH = 48
        /** One colour is black or grey while the largest and the smallest channel of its mean are less than this apart, 0-255. */
        const val LOGO_CHROMA = 40
        val logoGlowBlur = 6.dp
        /** Phone: the text covers the whole backdrop, not its dark side as on wide screens, so all of it is dimmed. */
        const val BACKDROP_DIM_PHONE = 0.5f
        /** Phone: this many lines until "More" opens the rest, so Play and the files stay near the top. */
        const val OVERVIEW_LINES_PHONE = 3
        const val OVERVIEW_LINES_TV = 8
        val actionIcon = 24.dp
    }

    object FileRow {
        /** A phone's: its two lines and the [touchTarget], no more; the same once read, when the button goes. */
        val heightPhone = 56.dp
        /** The columns for the quality ("1080p") and the size ("124,3 GB") on wide screens. */
        val qualityWidth = 56.dp
        val sizeWidth = 76.dp
        /** An addon says its own name, as long as it likes. */
        val providerMax = 160.dp
        /** With the service that serves its file. */
        val servedMax = 240.dp
        val status = 18.dp
        /** A file being read: a band of the accent crossing the row, this much of it. */
        const val READING_BAND = 0.5f
        const val READING_ALPHA = 0.6f
        /** The TV's list of files, over the page. */
        const val DIALOG_WIDTH = 0.9f
    }

    object Settings {
        /** From this width a setting's control goes beside its name instead of under it. */
        val besideFrom = 560.dp
        /** And only if the name keeps this much of the row. */
        const val NAME_SHARE = 1f / 3
        /** How much of a form below its first field is brought into sight when it opens. */
        val formInSight = 160.dp
        /** An addon's logo, or the icon in its place. */
        val addonLogo = 40.dp
        /** TMDB's, in About: no taller than the letters of the app's own name there (B987). */
        val tmdbLogo = 8.dp
        /** The code of Trakt's address (B994). */
        val traktQr = 160.dp
    }

    /** A theme in Settings, drawn in its own colours. */
    object ThemeSample {
        /** Two side by side on the narrowest phone, in the roomiest theme. */
        val width = 90.dp
        val ring = 5.dp
        val bar = 40.dp
        val dot = 12.dp
    }

    /** Artwork behind a page (Backdrop.kt). */
    object Backdrop {
        /** The part of the width that text may cover. */
        const val TEXT_TO = 0.7f
        /** The wash every picture gets where text ends, and where the rows begin. */
        const val SIDE_FAR = 0.3f
        const val BOTTOM_NEAR = 0.25f
        /** Pixels across, to measure a picture. */
        const val SAMPLE = 32
        /** The longer side of a finished one, in pixels: as TMDB's pictures come (`w1280`). */
        const val BAKED = 1280
    }

    /** The logo over the previous Replayer's page (B982): this much of the screen's height, and no more than [logo]. */
    object Setup {
        /** The opening pages (standard B989): the logo's share of the screen's height, on a wide screen and on a tall one. */
        const val LOGO_WIDE = 0.5f
        const val LOGO_TALL = 1 / 3f
        /** On a screen lower than these, upright and on its side, all of it is smaller, to be seen without scrolling. */
        const val LOGO_SMALL = 0.25f
        val smallTall = 720.dp
        val smallWide = 480.dp
        const val ENTRANCE_MS = 400
        /** How far to its side the text comes in from. */
        val slide = 24.dp
        /** The name's size at most, and the width of the buttons one under the other. */
        val name = 96.dp
        val buttons = 420.dp
    }

    /** The logo as the app opens (Intro.kt). */
    object Intro {
        val logo = 200.dp
        /** From the logo to the name, whose letters are this high: Replayer for LG's 18 with 16 above it. */
        val gap = 21.2.dp
        val nameHeight = 12.8.dp
        /** How far below its place the name comes up from. */
        val rise = 12.dp
    }

    object Dialog {
        val maxWidth get() = TitlePage.columnMax
        val phonePageWidth = 480.dp
        /** An error's reason, then an ellipsis (standard B33). */
        const val ERROR_LINES = 8
        val qr = 240.dp
    }

    /** A question's measures are Material 3's own (standard B501), whatever the theme's spacing. */
    object Question {
        val minWidth = 280.dp
        val maxWidth = 560.dp
        val padding = 24.dp
        val underTitle = 16.dp
        val underText = 24.dp
        val betweenButtons = 8.dp
    }

    object SubtitleEditor {
        val twoColumnsFrom = 560.dp
        val rowHeight = 28.dp
        val arrow = 28.dp
        val swatch = 16.dp
        val samplePad = 6.dp
    }

    object Player {
        val button = 44.dp
        val icon = 26.dp
        val bigButton = 64.dp
        val bigIcon = 40.dp

        val seekHeight = 20.dp
        /** A finger needs more than the bar a remote moves. */
        val seekHeightTouch = 44.dp
        val seekTrack = 4.dp
        val knob = 12.dp
        val knobFocused = 20.dp
        val knobRing = 2.dp

        /** The panel at the right for tracks and subtitle style; on a phone, only this share of the width. */
        val sheetWidth = 380.dp
        const val SHEET_SHARE_PHONE = 0.85f
        val sheetIcon = 20.dp

        /** The next episode's card, above the controls while they show. */
        val cardAboveControls = 120.dp
    }

    object InfoPanel {
        val maxWidth = 1100.dp
        /** Between the labels, as wide as the longest, and the values. */
        val labelGap = 12.dp
        /** Two columns from this width of the panel, for a section with more rows than [ONE_COLUMN_ROWS]. */
        val twoColumnsFrom = 900.dp
        const val ONE_COLUMN_ROWS = 12
        val rowGap = 2.dp
        /** Under the name of the section shown, and between them. */
        val line = 2.dp
        val lineGap = 4.dp
        /** How far a finger goes sideways to change the section. */
        val swipe = 48.dp
        /** On top of its distance from the edges. */
        val clearTop = 24.dp
    }
}
