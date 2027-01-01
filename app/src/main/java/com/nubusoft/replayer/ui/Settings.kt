// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.LocaleManager
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.focus.focusProperties
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.data.AppUpdates
import com.nubusoft.replayer.data.Kept
import com.nubusoft.replayer.data.KeptStore
import com.nubusoft.replayer.data.NoSums
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Releases
import com.nubusoft.replayer.data.ServiceCheck
import com.nubusoft.replayer.data.ServiceChecks
import com.nubusoft.replayer.data.decimal
import com.nubusoft.replayer.data.mustBeAsked
import com.nubusoft.replayer.data.sameLogin
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.usenet.ServerRole
import com.nubusoft.replayer.usenet.UsenetAccount
import com.nubusoft.replayer.player.Ahead
import com.nubusoft.replayer.player.AudioDecoding
import com.nubusoft.replayer.player.Chime
import com.nubusoft.replayer.player.EngineKind
import com.nubusoft.replayer.player.Opening
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/** One Settings section: its tab/button label and its content, built once per [SettingsScreen] composition. */
private class SettingsPage(val title: String, val content: @Composable () -> Unit)

/**
 * Settings: catalog setup first (what to fill in before anything plays), then preferences, then about.
 * Phone: a list of buttons opening one section at a time (not enough width for tabs or a long scroll of
 * cards). Tablet and TV: tabs across the top, the cards from the rail to the right margin.
 */
@Composable
fun SettingsScreen(onScreen: Boolean, nav: Navigator, catalog: com.nubusoft.replayer.data.CatalogStore, addAddon: MutableState<Boolean>, showCatalog: MutableState<Boolean>, addServer: MutableState<Boolean>, editServer: MutableState<String?>, tabs: FocusRequester, addTmdb: MutableState<Boolean> = remember { mutableStateOf(false) }) {
    val tv = isTv()
    val phone = isPhone()
    val bottom = if (phone) (if (isPhoneSideways()) 0.dp else Specs.NavBar.bottomHeight) + Tokens.s1 + LocalNavInset.current else Tokens.s1
    val shown = remember { mutableStateOf<Int?>(null) }
    val pages = buildList {
        // On TV, typing the other fields with a remote is painful: offer the phone shortcut before anything else.
        if (tv) add(SettingsPage(stringResource(R.string.remote_configure)) { RemoteConfigSection() })
        add(SettingsPage(stringResource(R.string.addons)) { AddonsSection(catalog, addAddon) })
        add(SettingsPage(stringResource(R.string.content_providers)) {
            Debrid.entries.forEach { DebridSection(it) }
            UsenetSection()
            NetworkServersSection(addServer, editServer)
            NetworkLibrarySection(onRemoved = { addServer.value = true })
        })
        add(SettingsPage(stringResource(R.string.tmdb)) { TmdbSection(addTmdb) })
        (LocalContext.current.applicationContext as? com.nubusoft.replayer.ReplayerApp)?.trakt?.let { add(SettingsPage(stringResource(R.string.trakt)) { TraktSection(it) }) }
        add(SettingsPage(stringResource(R.string.interface_title)) {
            InterfaceSection(); ThemeSection()
        })
        add(SettingsPage(stringResource(R.string.playback)) { PlaybackSection() })
        add(SettingsPage(stringResource(R.string.subtitles)) { SubtitleSection() })
        add(SettingsPage(stringResource(R.string.storage)) { StorageSection() })
        // It ends on Home: a phone's section left open here would take the first Back there.
        add(SettingsPage(stringResource(R.string.settings_about)) { AboutSection { if (phone) shown.value = null; nav.open(Route.Setup(again = true)) } })
    }
    if (addAddon.value || showCatalog.value) LaunchedEffect(Unit) { shown.value = if (tv) 1 else 0; showCatalog.value = false } // the addons' place in the list above
    if (addServer.value || editServer.value != null) LaunchedEffect(Unit) { shown.value = if (tv) 2 else 1 } // the content providers', after it
    if (addTmdb.value) LaunchedEffect(Unit) { shown.value = if (tv) 3 else 2 } // and TMDB, after them
    if (phone) PagedSettings(pages, bottom, shown, onScreen) else TabbedSettings(pages, bottom, shown, tabs)
}

/**
 * Phone: a button per section; tapping one opens it alone, with a back button to return to the list. It stays composed, hidden,
 * behind the list: what was typed in it goes only when another one is opened (B409).
 */
@Composable
private fun PagedSettings(pages: List<SettingsPage>, bottom: androidx.compose.ui.unit.Dp, shown: MutableState<Int?>, onScreen: Boolean) {
    var open by shown
    // Composed under other tabs and screens too, whose Back it isn't.
    androidx.activity.compose.BackHandler(enabled = open != null && onScreen) { open = null }
    var last by remember { mutableStateOf<Int?>(null) }
    open?.let { last = it }
    last?.let { page ->
        androidx.compose.runtime.key(page) {
            Column((if (open == null) Modifier.hidden() else Modifier).fillMaxHeight().fillMaxWidth().padding(top = LocalStatusInset.current)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = Tokens.s1, vertical = Tokens.s2), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { open = null }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back))
                    }
                    Text(pages[page].title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                val scroll = rememberScrollState()
                Column(
                    // Above the keyboard, so the field being typed in and the buttons below it can be scrolled to.
                    Modifier.fillMaxWidth().weight(1f).imePadding().fadeCut(scroll).verticalScroll(scroll)
                        .padding(horizontal = Tokens.s2).padding(bottom = bottom),
                    verticalArrangement = Arrangement.spacedBy(Tokens.s3),
                ) { pages[page].content() }
            }
        }
    }
    if (open == null) {
        Column(
            Modifier.fillMaxHeight().fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(top = LocalStatusInset.current).padding(horizontal = Tokens.s2).padding(bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(Tokens.s1),
        ) {
            Text(
                stringResource(R.string.nav_settings), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = Tokens.s2),
            )
            pages.forEachIndexed { i, p -> SettingsNavRow(p.title) { open = i } }
        }
    }
}

/** One row of the phone's section list: label, chevron, tappable. [mark] goes before the chevron. */
@Composable
internal fun SettingsNavRow(title: String, modifier: Modifier = Modifier, mark: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(Tokens.shapePanel).background(Tokens.surface)
            .clickable(onClick = onClick).padding(Tokens.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        mark?.invoke()
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Tokens.textSecondary)
    }
}

/** How long the focus rests on a section before it opens (standard B402). */
internal const val SECTION_REST_MS = 150L

/**
 * Tablet and TV: a chip per section in one scrollable row, like the filter bars elsewhere, the selected one's content below.
 * [tabs], on the open section, is where the menu leads: left to itself, focus lands on whatever a scrolled page has nearest.
 * Resting the focus on a section opens it (standard B402), so the row has to be entered on the open one.
 */
@Composable
private fun TabbedSettings(pages: List<SettingsPage>, bottom: androidx.compose.ui.unit.Dp, shown: MutableState<Int?>, tabs: FocusRequester) {
    val selected = shown.value ?: 0
    var focused by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(focused) {
        val at = focused ?: return@LaunchedEffect
        kotlinx.coroutines.delay(SECTION_REST_MS)
        shown.value = at
    }
    Column(Modifier.fillMaxHeight().fillMaxWidth().padding(bottom = bottom)) {
        Choices { landing ->
            // Not lazy: the chosen section has to be there for the focus, however far the row was scrolled.
            Row(
                Modifier.fillMaxWidth().padding(bottom = Tokens.s2).then(landing)
                    .horizontalScroll(rememberScrollState())
                    // The content's own `s1`: with `contentStartTv` it makes the rail margin, as in the poster grids.
                    .padding(horizontal = Tokens.s1),
                horizontalArrangement = Arrangement.spacedBy(Tokens.s1),
            ) {
                pages.forEachIndexed { i, p ->
                    SelectChip(
                        p.title, selected == i, { shown.value = i },
                        Modifier.onFocusChanged { if (it.isFocused) focused = i else if (focused == i) focused = null }
                            .then(if (selected == i) Modifier.focusRequester(tabs) else Modifier),
                    )
                }
            }
        }
        // Each opens at its top, not where the one before was.
        val scroll = key(selected) { rememberScrollState() }
        Column(
            Modifier.fillMaxWidth().weight(1f).fadeCut(scroll).verticalScroll(scroll).padding(horizontal = Tokens.s1),
            verticalArrangement = Arrangement.spacedBy(Tokens.s3),
        ) { pages[selected].content() }
    }
}

/** Sends the focus to one of a block's controls when what had it goes away (standard B407). */
internal class FocusTo {
    private val controls = HashMap<Any, FocusRequester>()
    var next by mutableStateOf<Any?>(null)

    fun on(control: Any) = Modifier.focusRequester(controls.getOrPut(control) { FocusRequester() })

    /** After the controls. */
    @Composable
    fun Send() {
        val control = next ?: return
        LaunchedEffect(control) {
            withFrameNanos { }
            runCatching { controls.getValue(control).requestFocus() }
            next = null
        }
    }

    companion object { const val ADD = "add" }
}

/** A section: its title and help above a card holding the rows. */
@Composable
internal fun SettingsSection(title: String, help: String? = null, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
        Column(Modifier.padding(horizontal = Tokens.s1)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (help != null) Text(help, style = MaterialTheme.typography.bodyMedium, color = Tokens.textSecondary)
        }
        Column(
            Modifier.fillMaxWidth().border(Tokens.hairline, Tokens.outline, Tokens.shapePanel).padding(Tokens.s2),
            verticalArrangement = Arrangement.spacedBy(Tokens.s2),
            content = content,
        )
    }
}

/** The items of one list that is added to and removed from, closer together than the rows of a block (standard B403). */
@Composable
internal fun SettingList(content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) { content() }

/**
 * A setting: the label (and its help) on the left, the control on the right; under it, across the box, when the width is short or
 * the control in one line would leave the label less than [Specs.Settings.NAME_SHARE] of it (standard B404, B485c). [picture] goes
 * before the label, and [more] under its help, in two lines at most. As a group it is as wide as the page, so the arrows stop at
 * every row in order, wherever its control stands (standard B416).
 */
@Composable
internal fun SettingRow(label: String, help: String? = null, picture: (@Composable () -> Unit)? = null, more: String? = null, control: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout({
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.s2)) {
            picture?.invoke()
            Column {
                Text(label, style = MaterialTheme.typography.titleMedium)
                if (help != null) Text(help, style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary)
                if (more != null) Text(more, style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        Box { control() }
    }, Modifier.fillMaxWidth().focusGroup()) { (text, controls), room ->
        val width = room.maxWidth
        val free = room.copy(minWidth = 0, minHeight = 0)
        val left = width - Tokens.s2.roundToPx()
        val beside = width >= Specs.Settings.besideFrom.roundToPx() && controls.maxIntrinsicWidth(room.maxHeight) <= left * (1 - Specs.Settings.NAME_SHARE)
        val right = controls.measure(free)
        val name = text.measure(if (beside) free.copy(maxWidth = left - right.width) else free)
        if (beside) {
            val height = maxOf(name.height, right.height)
            layout(width, height) { name.placeRelative(0, (height - name.height) / 2); right.placeRelative(width - right.width, (height - right.height) / 2) }
        } else {
            val under = name.height + Tokens.s1.roundToPx()
            layout(width, under + right.height) { name.placeRelative(0, 0); right.placeRelative(0, under) }
        }
    }
}

/** The chips of a [SettingRow]. As a group they are one target for the arrows: in a form, [modifier] makes it as wide as the fields. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Chips(modifier: Modifier = Modifier, content: @Composable () -> Unit) = Choices { landing ->
    FlowRow(modifier.then(landing), horizontalArrangement = Arrangement.spacedBy(Tokens.s1), verticalArrangement = Arrangement.spacedBy(Tokens.s1)) { content() }
}

/** Which file the Play button picks: language, a quality ceiling, Atmos and remux. */
@Composable
private fun PlaybackSection() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingsSection(stringResource(R.string.playback), stringResource(R.string.playback_help)) {
        TrackCombos(prefs.trackCombos) { prefs.trackCombos = it }
        SettingRow(stringResource(R.string.forced_subtitles), stringResource(R.string.forced_subtitles_help)) {
            Chips { SelectChip(stringResource(R.string.forced_subtitles_on), prefs.forcedSubtitles, { prefs.forcedSubtitles = !prefs.forcedSubtitles }) }
        }
        SettingRow(stringResource(R.string.max_quality)) {
            Chips {
                SelectChip(stringResource(if (isTv()) R.string.quality_device else R.string.quality_device_here), prefs.maxQuality == null, { prefs.maxQuality = null })
                SelectChip("1080p", prefs.maxQuality == Quality.FHD, { prefs.maxQuality = Quality.FHD })
                SelectChip("4K", prefs.maxQuality == Quality.UHD, { prefs.maxQuality = Quality.UHD })
            }
        }
        SettingRow(stringResource(R.string.prefer)) {
            Chips {
                SelectChip("Atmos", prefs.preferAtmos, { prefs.preferAtmos = !prefs.preferAtmos })
                SelectChip("Remux", prefs.preferRemux, { prefs.preferRemux = !prefs.preferRemux })
            }
        }
        PrepareRow()
        if (isTv()) PreviewRow()
        AddonAheadRow()
        if (com.nubusoft.replayer.player.mpvAvailable) SettingRow(stringResource(R.string.player_engine), stringResource(R.string.player_engine_help)) {
            Chips {
                SelectChip("ExoPlayer", prefs.playerEngine == EngineKind.EXO, { prefs.playerEngine = EngineKind.EXO })
                SelectChip(stringResource(R.string.engine_mpv), prefs.playerEngine == EngineKind.MPV, { prefs.playerEngine = EngineKind.MPV })
            }
        }
        SettingRow(stringResource(R.string.audio_decoding), stringResource(R.string.audio_decoding_help)) {
            Chips {
                SelectChip(stringResource(R.string.audio_decoding_auto), prefs.audioDecoding == AudioDecoding.AUTO, { prefs.audioDecoding = AudioDecoding.AUTO })
                SelectChip(stringResource(R.string.audio_decoding_device), prefs.audioDecoding == AudioDecoding.DEVICE, { prefs.audioDecoding = AudioDecoding.DEVICE })
                SelectChip(stringResource(R.string.audio_decoding_software), prefs.audioDecoding == AudioDecoding.SOFTWARE, { prefs.audioDecoding = AudioDecoding.SOFTWARE })
            }
        }
        SettingRow(stringResource(R.string.volume_boost), stringResource(R.string.volume_boost_help)) {
            Chips {
                com.nubusoft.replayer.player.BOOST_LEVELS.forEach { l ->
                    SelectChip("$l %", prefs.volumeBoost == l, { prefs.volumeBoost = l })
                }
            }
        }
        SettingRow(stringResource(R.string.dv_profile7), stringResource(R.string.dv_profile7_help)) {
            Chips {
                SelectChip(stringResource(R.string.dv_convert), prefs.dolbyVisionConvert, { prefs.dolbyVisionConvert = !prefs.dolbyVisionConvert })
            }
        }
        SettingRow(stringResource(R.string.stereo_2d), stringResource(R.string.stereo_2d_help)) {
            Chips { SelectChip(stringResource(R.string.forced_subtitles_on), prefs.stereo2d, { prefs.stereo2d = !prefs.stereo2d }) }
        }
        if (isTv()) SettingRow(stringResource(R.string.match_frame_rate), stringResource(R.string.match_frame_rate_help)) {
            Chips {
                SelectChip(stringResource(R.string.match_frame_rate_on), prefs.matchFrameRate, { prefs.matchFrameRate = !prefs.matchFrameRate })
            }
        }
        if (isTv()) SettingRow(stringResource(R.string.match_resolution), stringResource(R.string.match_resolution_help)) {
            Chips {
                SelectChip(stringResource(R.string.match_frame_rate_on), prefs.matchResolution, { prefs.matchResolution = !prefs.matchResolution })
            }
        }
    }
}

/** Also in the first setup, as [PreviewRow] and [AddonAheadRow]. */
@Composable
internal fun PrepareRow() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingRow(stringResource(R.string.prepare), stringResource(R.string.prepare_help)) {
        Chips {
            SelectChip(stringResource(R.string.prepare_on), prefs.prepare, {
                prefs.prepare = !prefs.prepare
                if (!prefs.prepare) Ahead.stop()
            })
        }
    }
}

@Composable
internal fun PreviewRow() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingRow(stringResource(R.string.preview), stringResource(R.string.preview_help)) {
        Chips { SelectChip(stringResource(R.string.preview_on), prefs.preview, { prefs.preview = !prefs.preview }) }
    }
}

@Composable
internal fun AddonAheadRow() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingRow(stringResource(R.string.addon_ahead), stringResource(R.string.addon_ahead_help)) {
        Chips {
            SelectChip(stringResource(R.string.addon_ahead_on), prefs.addonAhead, {
                prefs.addonAhead = !prefs.addonAhead
                if (!prefs.addonAhead) Ahead.stop()
            })
        }
    }
}

/** What is kept on disk to open at once ([com.nubusoft.replayer.data.KeptStore]): its limit, what takes it up, and emptying each kind. */
@Composable
private fun StorageSection() {
    val prefs = LocalPrefs.current
    val scope = rememberCoroutineScope()
    var used by remember { mutableStateOf(emptyMap<String, Long>()) }
    val rev = prefs.revision.intValue
    suspend fun measure(before: (KeptStore) -> Unit) { used = withContext(Dispatchers.IO) { Kept.store.also(before).let { s -> KeptStore.KINDS.associateWith(s::used) } } }
    LaunchedEffect(rev) { measure { it.check() } }
    SettingsSection(stringResource(R.string.storage), stringResource(R.string.storage_help)) {
        for (kind in KeptStore.KINDS) SettingRow(keptName(kind), used[kind]?.let(::diskAmount)) {
            ActionChip(stringResource(R.string.storage_empty), { scope.launch { measure { Kept.empty(kind) } } })
        }
        SettingRow(stringResource(R.string.storage_limit)) {
            Chips { KeptStore.LIMITS.forEach { l -> SelectChip(diskAmount(l), prefs.diskLimit == l, { prefs.diskLimit = l }) } }
        }
    }
}

@Composable
private fun keptName(kind: String) = when (kind) {
    KeptStore.ARTWORK -> stringResource(R.string.artwork)
    KeptStore.PARTS -> stringResource(R.string.parts)
    else -> "NZB"
}

/** "512 KB", "850 MB", "1 GB", "1,5 GB" (standard B32), counted in 1024s as the limits are (B807). Under 1 KB is "1 KB", unless there is nothing. */
internal fun diskAmount(bytes: Long): String {
    val kb = if (bytes in 1..1023) 1 else (bytes / 1024.0).roundToLong()
    if (kb < 1000) return "$kb KB"
    val mb = (bytes / 1048576.0).roundToLong()
    if (mb < 1000) return "$mb MB"
    val tenths = (bytes * 10 / 1073741824.0).roundToLong()
    return if (tenths % 10 == 0L) "${tenths / 10} GB" else decimal(tenths / 10.0) + " GB"
}

/** Subtitle style (ui/SubtitleStyleEditor.kt), applied in the player; SSA/ASS keep their own unless told otherwise. */
@Composable
private fun SubtitleSection() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingsSection(stringResource(R.string.subtitles), stringResource(R.string.subtitles_help)) {
        SubtitleStyleSettings()
        SettingRow(stringResource(R.string.subtitles_ass), stringResource(R.string.subtitles_ass_help)) {
            Chips {
                SelectChip(stringResource(R.string.subtitles_ass_file_style), prefs.assFileStyle, { prefs.assFileStyle = !prefs.assFileStyle })
            }
        }
    }
}

/** Opens [RemoteConfigDialog]: TV-only, first in the list since typing keys with a remote is the main pain point here. */
@Composable
private fun RemoteConfigSection() {
    val phone = rememberPhoneConfig()
    SettingsSection(stringResource(R.string.remote_configure), stringResource(R.string.remote_configure_help)) {
        if (phone.denied) Text(stringResource(R.string.remote_permission), color = MaterialTheme.colorScheme.error)
        TvButton(phone.open) { Text(stringResource(R.string.remote_configure)) }
    }
}

/** [open] shows the QR code, asking first for what Android needs; [denied]: the user refused it. */
class PhoneConfig(val denied: Boolean, val open: () -> Unit)

/** Holds [RemoteConfigDialog]: the page works for as long as the caller stays on screen. */
@Composable
fun rememberPhoneConfig(): PhoneConfig {
    var open by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val withNetwork = rememberLocalNetwork()
    if (open) RemoteConfigDialog(onDismiss = { open = false })
    return PhoneConfig(denied) { withNetwork { granted -> open = granted; denied = !granted } }
}

/**
 * Goes on once Android has answered whether the app may use the home's network, asking only if it hasn't yet. From Android 17
 * nobody on it reaches the app without that, nor the app anybody.
 */
@Composable
fun rememberLocalNetwork(): ((granted: Boolean) -> Unit) -> Unit {
    val context = LocalContext.current
    val waiting = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> waiting[0]?.invoke(granted); waiting[0] = null }
    return { then ->
        if (Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) then(true)
        else { waiting[0] = then; ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }
    }
}

/**
 * How the app looks and sounds, but for its theme (standard B485c): the language, the size of the text, a TV's opening sound, and the
 * interface for the TV boxes (or tablets) that [isTv] takes for something else.
 */
@Composable
private fun InterfaceSection() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingsSection(stringResource(R.string.interface_title)) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) LanguageRow()
        TextSizeRow()
        if (isTv()) OpeningRow()
        SettingRow(stringResource(R.string.interface_mode), stringResource(R.string.interface_help)) {
            Chips {
                listOf(InterfaceMode.AUTO to R.string.interface_auto, InterfaceMode.TV to R.string.interface_tv, InterfaceMode.TOUCH to R.string.interface_touch).forEach { (m, label) ->
                    SelectChip(stringResource(label), prefs.interfaceMode == m, {
                        prefs.interfaceMode = m
                        interfaceMode.value = m
                    })
                }
            }
        }
    }
}

/** Also in the first setup, as [OpeningRow] and [LanguageRow]. */
@Composable
internal fun TextSizeRow() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingRow(stringResource(R.string.text_size), stringResource(R.string.text_size_help)) {
        Chips {
            TEXT_SIZES.forEach { n ->
                SelectChip("$n %", prefs.textSize == n, {
                    prefs.textSize = n
                    textSize.intValue = n
                })
            }
        }
    }
}

/** Choosing one plays it. */
@Composable
internal fun OpeningRow() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val context = LocalContext.current
    SettingRow(stringResource(R.string.opening), stringResource(R.string.opening_help)) {
        Chips {
            Opening.entries.forEach { o ->
                SelectChip(stringResource(o.label), prefs.opening == o, { prefs.opening = o; Chime.play(context, o) })
            }
        }
    }
}

/**
 * The app's language: automatic (the device's) or a fixed one, through Android's per-app language
 * (13+), the same setting the system shows under Apps. The screen changes in place (the manifest's configChanges).
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
internal fun LanguageRow() {
    val locales = LocalContext.current.getSystemService(LocaleManager::class.java)
    // Read again when it changes elsewhere: from the phone page, or in Android's settings.
    var tag by remember(LocalConfiguration.current) { mutableStateOf(locales.applicationLocales.toLanguageTags()) }
    SettingRow(stringResource(R.string.language), stringResource(R.string.language_help)) {
        Chips {
            listOf("" to R.string.language_auto, "es" to R.string.language_es, "en" to R.string.language_en).forEach { (t, label) ->
                SelectChip(stringResource(label), tag.substringBefore('-') == t, {
                    tag = t
                    locales.applicationLocales = LocaleList.forLanguageTags(t)
                })
            }
        }
    }
}

/** The user's own TMDB key, used for title logos ([com.nubusoft.replayer.data.TmdbLogos]). */
@Composable
internal fun TmdbSection(
    /** True: asked from elsewhere, so that its field has the focus. */
    add: MutableState<Boolean> = remember { mutableStateOf(false) },
) {
    val secrets = Playback.secrets
    KeySection(
        stringResource(R.string.tmdb), stringResource(R.string.tmdb_help), stringResource(R.string.tmdb_key),
        saved = secrets.hasTmdbKey(), stored = secrets::tmdbKey, save = secrets::setTmdbKey, ask = ServiceChecks::tmdb, add = add,
    )
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingsSection(stringResource(R.string.logo_order), stringResource(R.string.logo_order_help)) {
        OrderRows(prefs.logoOrder, { stringResource(it.label) }, { prefs.logoOrder = it })
    }
}

/** One debrid account. */
@Composable
internal fun DebridSection(d: Debrid) {
    val secrets = Playback.secrets
    KeySection(
        d.label, stringResource(R.string.debrid_help, d.keyPage), stringResource(R.string.debrid_key),
        saved = secrets.has(d), stored = { secrets.key(d) }, save = { secrets.setKey(d, it) }, ask = { ServiceChecks.debrid(d, it) },
    )
}

/**
 * A service with one API key. Write-only: once saved the key is never shown again, only checked or removed. Saving asks
 * the service first ([ask], off the main thread): a key it refuses is not saved and stays in the field to be fixed; without
 * a clear answer it is saved, so an outage doesn't stop anyone from setting Replayer up.
 */
@Composable
private fun KeySection(
    name: String, help: String, label: String, saved: Boolean, stored: () -> String?, save: (String?) -> Unit, ask: (String) -> ServiceCheck,
    add: MutableState<Boolean>? = null,
) {
    val check = rememberServiceCheck(name)
    val focus = remember { FocusTo() }
    if (add?.value == true) LaunchedEffect(Unit) { if (!saved) focus.next = FocusTo.ADD; add.value = false }
    SettingsSection(name, help) {
        if (saved) {
            SettingRow(stringResource(R.string.key_saved)) {
                Chips {
                    TvOutlinedButton(onClick = { check.run({ stored()?.let(ask) ?: ServiceCheck.REFUSED }) }, modifier = focus.on("again")) {
                        Text(stringResource(R.string.service_check))
                    }
                    TvOutlinedButton(onClick = { save(null); check.clear(); focus.next = FocusTo.ADD }) { Text(stringResource(R.string.remove)) }
                }
            }
        } else {
            var key by remember { mutableStateOf("") }
            // What adds a key is its field: Save takes no focus until there is one.
            TextInput(
                key, { key = it; check.clear() }, label, Modifier.fillMaxWidth().then(focus.on(FocusTo.ADD)),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
            )
            TvButton(onClick = {
                val typed = key
                check.run({ ask(typed) }, saving = true) { if (it != ServiceCheck.REFUSED) { save(typed); focus.next = "again" } }
            }, enabled = key.isNotBlank()) { Text(stringResource(R.string.save)) }
        }
        check.Line()
        focus.Send()
    }
}

/** Asks a service in the background and says what it answered; one question at a time. */
internal class ServiceCheckState(private val name: String, private val scope: kotlinx.coroutines.CoroutineScope) {
    private var job: kotlinx.coroutines.Job? by mutableStateOf(null)
    private var result by mutableStateOf<ServiceCheck?>(null)
    private var saving = false
    private var stored = false
    private var asked = name

    /** [saving]: what is asked about is kept unless refused. [stored]: it was saved already, and is only being switched on. */
    fun run(ask: () -> ServiceCheck, saving: Boolean = false, stored: Boolean = false, name: String = this.name, done: (ServiceCheck) -> Unit = {}) {
        if (job != null) return
        result = null
        this.saving = saving
        this.stored = stored
        asked = name
        job = scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { ask() }
                result = r
                done(r)
            } finally {
                // A cancelled request still ends in its own time, when another may be under way.
                if (job === coroutineContext[kotlinx.coroutines.Job]) job = null
            }
        }
    }

    /** What was asked about has changed: the answer, given or on its way, no longer holds. */
    fun clear() { job?.cancel(); job = null; result = null }

    /** [refused]: with nothing asked here, what is asked about refused the key in an ordinary request (B449). */
    @Composable
    fun Line(refused: Boolean = false) {
        val r = result
        if (refused && job == null && r != ServiceCheck.REFUSED) Text(stringResource(R.string.service_refused, name), color = MaterialTheme.colorScheme.error)
        val text = when {
            job != null -> R.string.service_checking
            r == null -> return
            r == ServiceCheck.OK -> R.string.service_ok
            r == ServiceCheck.NOT_PREMIUM -> R.string.service_not_premium
            r == ServiceCheck.REFUSED -> if (saving && !stored) R.string.service_refused_unsaved else R.string.service_refused
            else -> if (saving) R.string.service_unknown_saved else R.string.service_unknown
        }
        val bad = job == null && r != ServiceCheck.OK
        Text(stringResource(text, asked), Modifier.showItself(text), color = if (bad) MaterialTheme.colorScheme.error else Tokens.textSecondary)
    }
}

@Composable
internal fun rememberServiceCheck(name: String): ServiceCheckState {
    val scope = rememberCoroutineScope()
    return remember(name) { ServiceCheckState(name, scope) }
}

/** The version line, the updates, the first setup again ([onSetup]), what TMDB asks to be said and the licences. */
@Composable
internal fun AboutSection(onSetup: () -> Unit = {}) {
    Text(
        stringResource(R.string.version_line, com.nubusoft.replayer.BuildConfig.VERSION_NAME),
        style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary, modifier = Modifier.padding(horizontal = Tokens.s1),
    )
    if (AppUpdates.enabled) UpdateSection()
    TvOutlinedButton(onSetup) { Text(stringResource(R.string.setup_again)) }
    val context = LocalContext.current
    val handover = remember { com.nubusoft.replayer.handover.Handover(context) }
    var spent by remember { mutableStateOf(handover.spent()) }
    // Uninstalled meanwhile, here or elsewhere.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { spent = handover.spent(); onPauseOrDispose { } }
    if (spent) TvOutlinedButton(handover::uninstall) { Text(stringResource(R.string.import_uninstall)) }
    // B987: whether or not there is a key.
    Column(Modifier.padding(horizontal = Tokens.s1), Arrangement.spacedBy(Tokens.s1)) {
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.tmdb), stringResource(R.string.tmdb), Modifier.height(Specs.Settings.tmdbLogo))
        Text(stringResource(R.string.tmdb_notice), style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary)
        if (com.nubusoft.replayer.trakt.TRAKT_CLIENT_ID.isNotEmpty()) Text(stringResource(R.string.trakt_notice), style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary)
    }
    // Plain text, the licences too, so a TV remote never needs to open a link.
    var reading by remember { mutableStateOf<Notice?>(null) }
    reading?.let { LicenceDialog(it) { reading = null } }
    SettingsSection(stringResource(R.string.licences), stringResource(R.string.licences_help)) {
        NOTICES.forEach { n ->
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
                Column {
                    Text(n.name, style = MaterialTheme.typography.bodyMedium)
                    if (n.copyright.isNotEmpty()) Text(n.copyright, style = MaterialTheme.typography.bodySmall)
                    Text("${n.licence} · ${n.source}", style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary)
                }
                ActionChip(stringResource(R.string.licence_text), { reading = n })
            }
        }
    }
}

/** The licence of [notice] whole (standard B490), a paragraph to a row: some are long. */
@Composable
private fun LicenceDialog(notice: Notice, onClose: () -> Unit) {
    val context = LocalContext.current
    val paragraphs by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { licenceParagraphs(context, notice) } }
    val close = remember { FocusRequester() }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    WindowDialog(onClose) {
        Column(Modifier.keysScroll(list) { list.layoutInfo.viewportSize.height }, verticalArrangement = Arrangement.spacedBy(Tokens.s2)) {
            Text(notice.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f, fill = false).fadeCut(list), list, verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
                items(paragraphs.size) { Text(paragraphs[it], style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary) }
            }
            TvButton(onClose, Modifier.focusRequester(close)) { Text(stringResource(R.string.close)) }
            LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
        }
    }
}

internal fun licenceParagraphs(context: android.content.Context, notice: Notice): List<String> = notice.texts.flatMap { name ->
    context.assets.open("licences/$name.txt").bufferedReader().use { it.readText() }.split(Regex("\n\\s*\n")).map(String::trimEnd).filter(String::isNotEmpty)
}

@Composable
internal fun UpdateSection(updates: AppUpdates = (LocalContext.current.applicationContext as com.nubusoft.replayer.ReplayerApp).updates) {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val latestText = stringResource(R.string.update_latest)
    val failedTemplate = stringResource(R.string.update_check_failed)
    val resources = LocalResources.current
    SettingsSection(stringResource(R.string.update_section)) {
        SettingRow(stringResource(R.string.update_check), stringResource(R.string.update_check_help)) {
            Chips {
                SelectChip(stringResource(R.string.update_check_on), prefs.updateCheck, { prefs.updateCheck = !prefs.updateCheck })
                ActionChip(stringResource(if (checking) R.string.update_checking else R.string.update_check_now), {
                    if (!checking) scope.launch {
                        checking = true
                        failed = false
                        message = try {
                            updates.offered.value = updates.check()
                            latestText.takeIf { updates.offered.value == null }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed = true
                            if (e is NoSums) resources.getString(R.string.update_no_sums) else String.format(failedTemplate, resources.getString(updateErrorText(e)))
                        } finally {
                            checking = false
                        }
                    }
                })
            }
        }
        message?.let { Text(it, Modifier.showItself(it), color = if (failed) Tokens.danger else Tokens.textSecondary) }
        var source by remember(prefs.updateSource) { mutableStateOf(prefs.updateSource.orEmpty()) }
        val address = Releases.address(source)
        SettingRow(stringResource(R.string.update_source), stringResource(R.string.update_source_help)) {
            Text(stringResource(R.string.update_source_warning), color = Tokens.textSecondary)
        }
        TextInput(source, { source = it }, stringResource(R.string.provider_url), Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
        if (source.isNotBlank() && address == null) Text(stringResource(R.string.update_source_invalid), color = Tokens.danger)
        TvButton({ message = null; updates.lookIn(address) }, enabled = (source.isBlank() || address != null) && address != prefs.updateSource) {
            Text(stringResource(R.string.save))
        }
    }
}

@Composable
internal fun UsenetSection(ask: (UsenetAccount) -> ServiceCheck = ServiceChecks::usenet) {
    val secrets = Playback.secrets
    val accounts = secrets.usenetAccounts
    var editing by remember(accounts) { mutableStateOf<UsenetAccount?>(null) }
    val focus = remember { FocusTo() }
    // The block's and not the form's: what a save was told outlives the form, under the server [saved].
    val check = rememberServiceCheck("Usenet")
    var saved by remember { mutableStateOf<String?>(null) }
    SettingsSection("Usenet", stringResource(R.string.usenet_help)) {
        var limit by remember(secrets.usenetLimit) { mutableStateOf(secrets.usenetLimit.toString()) }
        val value = limit.toIntOrNull() ?: 0
        TextInput(limit, { limit = it }, stringResource(R.string.usenet_total), Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        TvButton(onClick = { secrets.setUsenetLimit(value) },
            enabled = value in 1..UsenetAccount.MAX_CONNECTIONS && value != secrets.usenetLimit) {
            Text(stringResource(R.string.save))
        }
        if (accounts.isNotEmpty()) SettingList {
            for (account in accounts) {
                val label = when {
                    !account.enabled -> R.string.usenet_disabled
                    account.role == ServerRole.BACKUP -> R.string.usenet_backup
                    else -> R.string.usenet_parallel
                }
                TvOutlinedButton(onClick = { check.clear(); editing = account }, focus.on(account.id)) { Text(account.name + " · " + stringResource(label)) }
                if (editing == null && saved == account.id) check.Line()
            }
        }
        TvButton(
            onClick = { check.clear(); editing = UsenetAccount(host = "", user = "", password = "") }, modifier = focus.on(FocusTo.ADD),
            enabled = accounts.size < UsenetAccount.MAX_CONNECTIONS,
        ) { Text(stringResource(R.string.usenet_add)) }
        focus.Send()
        val original = editing ?: return@SettingsSection
        androidx.compose.runtime.key(original.id) {
            val existing = accounts.any { it.id == original.id }
            fun close() { editing = null; focus.next = if (existing) original.id else FocusTo.ADD }
            var name by remember { mutableStateOf(original.name) }
            var host by remember { mutableStateOf(original.host) }
            var port by remember { mutableStateOf(original.port.toString()) }
            var user by remember { mutableStateOf(original.user) }
            var password by remember { mutableStateOf("") }
            var connections by remember { mutableStateOf(original.connections.toString()) }
            var role by remember { mutableStateOf(original.role) }
            var enabled by remember { mutableStateOf(original.enabled) }
            val unchanged = existing && host.trim() == original.host && port.toIntOrNull() == original.port && user.trim() == original.user
            val draft = original.copy(
                name = name.trim().ifEmpty { host.trim() }, host = host.trim(), port = port.toIntOrNull() ?: 0,
                user = user.trim(), password = if (password.isEmpty() && unchanged) original.password else password,
                connections = connections.toIntOrNull() ?: 0, role = role, enabled = enabled,
            )
            val title = draft.name.ifEmpty { "Usenet" }
            TextInput(name, { name = it }, stringResource(R.string.usenet_name), Modifier.fillMaxWidth().showItself(below = Specs.Settings.formInSight))
            TextInput(host, { host = it }, stringResource(R.string.usenet_host), Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
            val numeric = KeyboardOptions(keyboardType = KeyboardType.Number)
            TextInput(port, { port = it }, stringResource(R.string.usenet_port), Modifier.fillMaxWidth(), keyboardOptions = numeric)
            TextInput(user, { user = it }, stringResource(R.string.usenet_user), Modifier.fillMaxWidth())
            TextInput(
                password, { password = it }, stringResource(if (unchanged) R.string.usenet_keep else R.string.usenet_password),
                Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
            )
            TextInput(connections, { connections = it }, stringResource(R.string.usenet_connections), Modifier.fillMaxWidth(), keyboardOptions = numeric)
            Chips(Modifier.fillMaxWidth()) {
                SelectChip(stringResource(R.string.usenet_parallel), role == ServerRole.PARALLEL, { role = ServerRole.PARALLEL })
                SelectChip(stringResource(R.string.usenet_backup), role == ServerRole.BACKUP, { role = ServerRole.BACKUP })
                SelectChip(stringResource(R.string.usenet_enabled), enabled, { enabled = !enabled; check.clear() })
            }
            Chips {
                TvButton(onClick = {
                    fun save() {
                        saved = draft.id
                        val now = secrets.usenetAccounts
                        secrets.setUsenetAccounts(if (existing) now.map { if (it.id == draft.id) draft else it } else now + draft)
                        close()
                    }
                    // A login saved while off and refused now goes back to off; a new one isn't saved (B408, F16).
                    val stored = existing && original.sameLogin(draft)
                    check.clear()
                    if (draft.mustBeAsked(accounts)) check.run({ ask(draft) }, saving = true, stored = stored, name = title) {
                        if (it != ServiceCheck.REFUSED) save() else if (stored) enabled = false
                    } else save()
                }, enabled = draft.isComplete) { Text(stringResource(R.string.save)) }
                // What is typed, saved or not, but not of a server that is off (F7).
                if (draft.enabled) TvOutlinedButton(onClick = { check.run({ ask(draft) }, name = title) }, enabled = draft.isComplete) { Text(stringResource(R.string.service_check)) }
                TvOutlinedButton(onClick = { check.clear(); close() }) { Text(stringResource(R.string.cancel)) }
                if (existing) TvOutlinedButton(onClick = {
                    check.clear()
                    secrets.setUsenetAccounts(accounts.filterNot { it.id == original.id })
                    editing = null
                    focus.next = FocusTo.ADD
                }) { Text(stringResource(R.string.remove)) }
            }
            LaunchedEffect(draft.host, draft.port, draft.user, draft.password) { check.clear() }
            check.Line()
        }
    }
}
