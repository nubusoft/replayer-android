// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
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
import com.replayer.app.R
import com.replayer.app.catalog.Quality
import com.replayer.app.data.AppUpdates
import com.replayer.app.data.Kept
import com.replayer.app.data.KeptStore
import com.replayer.app.data.NoSums
import com.replayer.app.data.Playback
import com.replayer.app.data.Releases
import com.replayer.app.data.ServiceCheck
import com.replayer.app.data.ServiceChecks
import com.replayer.app.data.decimal
import com.replayer.app.data.mustBeAsked
import com.replayer.app.data.sameLogin
import com.replayer.app.data.dayText
import com.replayer.app.debrid.Debrid
import com.replayer.app.usenet.ServerRole
import com.replayer.app.origin.Origin
import com.replayer.app.usenet.UsenetAccount
import com.replayer.app.nebula.ConfigImporter
import com.replayer.app.nebula.importFailed
import com.replayer.app.player.Ahead
import com.replayer.app.player.AudioDecoding
import com.replayer.app.player.Chime
import com.replayer.app.player.EngineKind
import com.replayer.app.player.Opening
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
fun SettingsScreen(nav: Navigator, catalog: com.replayer.app.data.CatalogStore, addCatalog: MutableState<Boolean>, showCatalog: MutableState<Boolean>, addServer: MutableState<Boolean>, editServer: MutableState<String?>, tabs: FocusRequester) {
    val tv = isTv()
    val phone = isPhone()
    val bottom = if (phone) (if (isPhoneSideways()) 0.dp else Specs.NavBar.bottomHeight) + Tokens.s1 + LocalNavInset.current else Tokens.s1
    val pages = buildList {
        // On TV, typing the other fields with a remote is painful: offer the phone shortcut before anything else.
        if (tv) add(SettingsPage(stringResource(R.string.remote_configure)) { RemoteConfigSection() })
        add(SettingsPage(stringResource(R.string.catalog)) { TrvlSection(); CatalogSection(catalog, addCatalog) })
        add(SettingsPage(stringResource(R.string.content_providers)) {
            Debrid.entries.forEach { DebridSection(it) }
            UsenetSection()
            NetworkServersSection(addServer, editServer)
            NetworkLibrarySection(onRemoved = { addServer.value = true })
        })
        add(SettingsPage(stringResource(R.string.tmdb)) { TmdbSection() })
        add(SettingsPage(stringResource(R.string.interface_title)) {
            InterfaceSection(); ThemeSection()
        })
        add(SettingsPage(stringResource(R.string.playback)) { PlaybackSection() })
        add(SettingsPage(stringResource(R.string.subtitles)) { SubtitleSection() })
        add(SettingsPage(stringResource(R.string.storage)) { StorageSection() })
        add(SettingsPage(stringResource(R.string.settings_about)) { AboutSection() })
    }
    val shown = remember { mutableStateOf<Int?>(null) }
    if (addCatalog.value || showCatalog.value) LaunchedEffect(Unit) { shown.value = if (tv) 1 else 0; showCatalog.value = false } // the catalog's place in the list above
    if (addServer.value || editServer.value != null) LaunchedEffect(Unit) { shown.value = if (tv) 2 else 1 } // the content providers', after it
    if (phone) PagedSettings(pages, bottom, shown) else TabbedSettings(pages, bottom, shown, tabs)
}

/**
 * Phone: a button per section; tapping one opens it alone, with a back button to return to the list. It stays composed, hidden,
 * behind the list: what was typed in it goes only when another one is opened (B409).
 */
@Composable
private fun PagedSettings(pages: List<SettingsPage>, bottom: androidx.compose.ui.unit.Dp, shown: MutableState<Int?>) {
    var open by shown
    androidx.activity.compose.BackHandler(enabled = open != null) { open = null }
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

/** One row of the phone's section list: label, chevron, tappable. */
@Composable
private fun SettingsNavRow(title: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(Tokens.shapePanel).background(Tokens.surface)
            .clickable(onClick = onClick).padding(Tokens.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Tokens.textSecondary)
    }
}

/**
 * Tablet and TV: a chip per section in one scrollable row, like the filter bars elsewhere, the selected one's content below.
 * [tabs] is where the menu leads: left to itself, focus lands on whatever a scrolled page has nearest.
 */
@Composable
private fun TabbedSettings(pages: List<SettingsPage>, bottom: androidx.compose.ui.unit.Dp, shown: MutableState<Int?>, tabs: FocusRequester) {
    val selected = shown.value ?: 0
    Column(Modifier.fillMaxHeight().fillMaxWidth().padding(bottom = bottom)) {
        Choices { landing ->
            // Not lazy: the chosen section has to be there for the focus, however far the row was scrolled.
            Row(
                Modifier.fillMaxWidth().padding(bottom = Tokens.s2)
                    .then(if (Tokens.menuOnTop) Modifier else Modifier.focusRequester(tabs)).then(landing)
                    .horizontalScroll(rememberScrollState())
                    // The content's own `s1`: with `contentStartTv` it makes the rail margin, as in the poster grids.
                    .padding(horizontal = Tokens.s1),
                horizontalArrangement = Arrangement.spacedBy(Tokens.s1),
            ) {
                pages.forEachIndexed { i, p ->
                    // A bar on top enters it from above, so on the chosen one too.
                    SelectChip(p.title, selected == i, { shown.value = i }, if (Tokens.menuOnTop && selected == i) Modifier.focusRequester(tabs) else Modifier)
                }
            }
        }
        val scroll = rememberScrollState()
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
 * the control in one line would leave the label less than [Specs.Settings.NAME_SHARE] of it (standard B404, B485c).
 */
@Composable
internal fun SettingRow(label: String, help: String? = null, control: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout({
        Column {
            Text(label, style = MaterialTheme.typography.titleMedium)
            if (help != null) Text(help, style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary)
        }
        Box { control() }
    }, Modifier.fillMaxWidth()) { (text, controls), room ->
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
        SettingRow(stringResource(R.string.prepare), stringResource(R.string.prepare_help)) {
            Chips {
                SelectChip(stringResource(R.string.prepare_on), prefs.prepare, {
                    prefs.prepare = !prefs.prepare
                    if (!prefs.prepare) Ahead.stop()
                })
            }
        }
        if (isTv()) SettingRow(stringResource(R.string.preview), stringResource(R.string.preview_help)) {
            Chips { SelectChip(stringResource(R.string.preview_on), prefs.preview, { prefs.preview = !prefs.preview }) }
        }
        if (com.replayer.app.player.mpvAvailable) SettingRow(stringResource(R.string.player_engine), stringResource(R.string.player_engine_help)) {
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
                com.replayer.app.player.BOOST_LEVELS.forEach { l ->
                    SelectChip("$l %", prefs.volumeBoost == l, { prefs.volumeBoost = l })
                }
            }
        }
        SettingRow(stringResource(R.string.dv_profile7), stringResource(R.string.dv_profile7_help)) {
            Chips {
                SelectChip(stringResource(R.string.dv_convert), prefs.dolbyVisionConvert, { prefs.dolbyVisionConvert = !prefs.dolbyVisionConvert })
            }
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

/** What is kept on disk to open at once ([com.replayer.app.data.KeptStore]): its limit, what takes it up, and emptying each kind. */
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

/** For as long as trvl is installed (standard F150): asked again on coming back, as it may have been uninstalled meanwhile. */
@Composable
internal fun TrvlSection() {
    val context = LocalContext.current
    var there by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        there = com.replayer.app.trvl.Handover(context).genuine()
        onPauseOrDispose { }
    }
    if (there) TvButton({ context.startActivity(android.content.Intent(context, com.replayer.app.trvl.ImportActivity::class.java)) }) { Text(stringResource(R.string.import_title)) }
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

/** The catalogs a provider can bring; the app shows all the enabled ones as one. */
private enum class ProviderType(val label: String) { NEBULA("Nebula"), ORIGIN("Origin") }

/** The catalog providers added so far, each a row of chips, and a button that opens the form to add one. */
@Composable
internal fun CatalogSection(
    catalog: com.replayer.app.data.CatalogStore, addCatalog: MutableState<Boolean>, askOrigin: (Origin) -> ServiceCheck = ServiceChecks::origin,
) {
    val busy = catalog.syncing.value != null
    val secrets = Playback.secrets
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val context = LocalContext.current
    val boot = prefs.catalogBoot
    val originUrl = secrets.originUrl
    val originCheck = rememberServiceCheck(ProviderType.ORIGIN.label)
    var adding by remember { mutableStateOf(false) }
    if (addCatalog.value) LaunchedEffect(Unit) { adding = true; addCatalog.value = false }
    // An update asked for here: why it failed brings itself into view.
    var askedHere by remember { mutableStateOf(false) }
    // What was said of the one just added, under its row.
    var message by remember { mutableStateOf<String?>(null) }
    var about by remember { mutableStateOf(ProviderType.NEBULA) }
    var failed by remember { mutableStateOf(false) }
    val said: @Composable (ProviderType) -> Unit = { type ->
        if (about == type) message?.let { Text(it, Modifier.showItself(it), color = if (failed) MaterialTheme.colorScheme.error else Tokens.textSecondary) }
    }
    // What had the focus goes away when a row is removed or the form closes: it moves to the button, not to nowhere.
    val add = remember { FocusRequester() }
    var focusAdd by remember { mutableStateOf(false) }
    SettingsSection(stringResource(R.string.catalog), stringResource(R.string.catalog_help)) {
        if (boot == null && originUrl.isEmpty() && prefs.networkLibrary.isEmpty()) Text(stringResource(R.string.provider_none), color = Tokens.textSecondary)
        if (boot != null) SettingRow(ProviderType.NEBULA.label, stringResource(R.string.provider_nebula_stored)) {
            Chips {
                SelectChip(stringResource(R.string.provider_enabled), secrets.nebulaEnabled, {
                    val on = !secrets.nebulaEnabled
                    message = null
                    secrets.setCatalogs(originUrl, "", secrets.originEnabled, on)
                    catalog.reload { prefs.catalogBoot.takeIf { on } }
                })
                // One that is off is asked for nothing (F7): only its switch and its removal.
                if (secrets.nebulaEnabled) ActionChip(stringResource(if (busy) R.string.catalog_updating else R.string.catalog_update), {
                    if (!busy) {
                        message = null
                        askedHere = true
                        catalog.refresh(boot, byHand = true)
                    }
                })
                ActionChip(stringResource(R.string.remove), {
                    if (!busy) {
                        message = null
                        ConfigImporter.remove(prefs)
                        catalog.reload()
                        focusAdd = true
                    }
                })
            }
        }
        // Origin has none: it is asked each time, nothing of it is kept to be brought up to date.
        if (boot != null && prefs.catalogUpdated > 0) {
            val day = dayText(context, prefs.catalogUpdated)
            Text(prefs.catalogTitles?.let { stringResource(R.string.catalog_updated_titles, day, countText(R.string.collection_titles, it)) } ?: stringResource(R.string.catalog_updated_on, day), color = Tokens.textSecondary)
        }
        catalog.failure.value?.takeIf { it.boot == boot }?.let {
            Text(
                stringResource(syncErrorText(it.error, it.online)), if (askedHere && it.byHand) Modifier.showItself(it) else Modifier,
                color = if (it.byHand) MaterialTheme.colorScheme.error else Tokens.textSecondary,
            )
        }
        if (boot != null) said(ProviderType.NEBULA)
        if (originUrl.isNotEmpty()) SettingRow(ProviderType.ORIGIN.label, originUrl.removePrefix("https://")) {
            Chips {
                SelectChip(stringResource(R.string.provider_enabled), secrets.originEnabled, {
                    if (secrets.validCatalogs(originUrl, "", !secrets.originEnabled)) {
                        secrets.setCatalogs(originUrl, "", !secrets.originEnabled, secrets.nebulaEnabled)
                        catalog.reload()
                        originCheck.clear()
                        message = null
                        // Saved while off, nobody had asked about it (B408).
                        if (secrets.originEnabled) originCheck.run({ secrets.savedOrigin()?.let(askOrigin) ?: ServiceCheck.REFUSED }, saving = true, stored = true) {
                            if (it == ServiceCheck.REFUSED && secrets.originEnabled && secrets.originUrl == originUrl) {
                                secrets.setCatalogs(originUrl, "", false, secrets.nebulaEnabled)
                                catalog.reload()
                            }
                        }
                    }
                })
                if (secrets.originEnabled) ActionChip(stringResource(R.string.service_check), {
                    message = null
                    originCheck.run({ secrets.origin()?.let(askOrigin) ?: ServiceCheck.REFUSED })
                })
                ActionChip(stringResource(R.string.remove), {
                    secrets.setCatalogs("", "", false, secrets.nebulaEnabled)
                    catalog.reload()
                    originCheck.clear()
                    message = null
                    focusAdd = true
                })
            }
        }
        originCheck.Line()
        if (originUrl.isNotEmpty()) said(ProviderType.ORIGIN)
        if (prefs.networkLibrary.isNotEmpty()) SettingRow(stringResource(R.string.provider_network)) {
            Chips {
                SelectChip(stringResource(R.string.provider_enabled), prefs.networkTitles, {
                    prefs.networkTitles = !prefs.networkTitles
                    catalog.reload()
                })
            }
        }
        if (boot != null && secrets.nebulaEnabled) SettingRow(stringResource(R.string.catalog_background), stringResource(if (isTv()) R.string.catalog_background_help_tv else R.string.catalog_background_help)) {
            Chips {
                SelectChip(stringResource(R.string.catalog_background_on), prefs.backgroundSync, {
                    prefs.backgroundSync = !prefs.backgroundSync
                    com.replayer.app.work.CatalogWork.apply(context, prefs.backgroundSync)
                })
            }
        }
        if (adding) {
            AddProviderForm(catalog, askOrigin) { type, text, error ->
                adding = false
                // What was said of the one it may have replaced.
                if (text != null) originCheck.clear()
                message = text
                about = type
                failed = error
                focusAdd = true
            }
        } else {
            TvOutlinedButton(onClick = { adding = true; message = null }, modifier = Modifier.focusRequester(add)) {
                Text(stringResource(R.string.provider_add))
            }
            if (focusAdd) LaunchedEffect(Unit) {
                runCatching { add.requestFocus() }
                focusAdd = false
            }
        }
    }
}

/**
 * One form for every type of provider: its address, and a write-only key where the type has one. [onClose] gets its type and what to
 * say once it is added (and whether that is a problem), or null if cancelled; a refused address stays here to be fixed.
 */
@Composable
private fun AddProviderForm(catalog: com.replayer.app.data.CatalogStore, askOrigin: (Origin) -> ServiceCheck, onClose: (ProviderType, String?, Boolean) -> Unit) {
    val syncing = catalog.syncing.value != null
    val secrets = Playback.secrets
    val prefs = LocalPrefs.current
    val scope = rememberCoroutineScope()
    val doneText = stringResource(R.string.provider_added)
    val syncFailedText = stringResource(R.string.provider_added_sync_failed)
    val failedTemplate = stringResource(R.string.provider_add_failed)
    val resources = LocalResources.current
    var type by remember { mutableStateOf(ProviderType.NEBULA) }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val base = url.trim().trimEnd('/')
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    fun addNebula() = scope.launch {
        busy = true
        error = null
        try {
            val imported = withContext(Dispatchers.IO) { ConfigImporter.download(url) }
            ConfigImporter.install(imported, prefs)
            val synced = catalog.refresh(imported.boot, byHand = true).await()
            onClose(ProviderType.NEBULA, if (synced) doneText else syncFailedText, !synced)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = String.format(failedTemplate, importFailed(e, resources::getString))
        } finally {
            busy = false
        }
    }

    /** Only a refusal stops it: without a clear answer it is added, and said not to be confirmed (F16). */
    fun addOrigin(url: String, key: String) = scope.launch {
        busy = true
        error = null
        try {
            val answer = withContext(Dispatchers.IO) { (if (key.isEmpty()) secrets.savedOrigin() else Origin(url, key))?.let(askOrigin) ?: ServiceCheck.REFUSED }
            if (answer == ServiceCheck.REFUSED) {
                error = String.format(failedTemplate, resources.getString(R.string.service_refused, ProviderType.ORIGIN.label))
            } else {
                secrets.setCatalogs(url, key, true, secrets.nebulaEnabled)
                catalog.reload()
                val confirmed = answer == ServiceCheck.OK
                onClose(ProviderType.ORIGIN, if (confirmed) doneText else resources.getString(R.string.service_unknown_saved, ProviderType.ORIGIN.label), !confirmed)
            }
        } finally {
            busy = false
        }
    }

    fun add() {
        when (type) {
            ProviderType.NEBULA -> addNebula()
            ProviderType.ORIGIN -> addOrigin(base, key.trim())
        }
    }
    var notice by remember { mutableStateOf(false) }
    if (notice) CatalogNotice(onAccept = { notice = false; prefs.catalogNotice = true; add() }, onDismiss = { notice = false })

    SettingRow(stringResource(R.string.provider_add), stringResource(R.string.provider_add_help)) {
        Chips {
            ProviderType.entries.forEach { t ->
                SelectChip(t.label, type == t, { if (!busy) { type = t; error = null } }, if (t == ProviderType.NEBULA) Modifier.focusRequester(first) else Modifier)
            }
        }
    }
    TextInput(url, { url = it; error = null }, stringResource(R.string.provider_url), Modifier.fillMaxWidth().showItself(below = Specs.Settings.formInSight),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
    if (type == ProviderType.ORIGIN) TextInput(
        key, { key = it }, stringResource(R.string.provider_key), Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = PasswordVisualTransformation(),
    )
    val canAdd = when (type) {
        ProviderType.NEBULA -> !busy && !syncing && url.isNotBlank()
        ProviderType.ORIGIN -> !busy && secrets.validCatalogs(base, key.trim(), true)
    }
    val confirm = remember { FocusRequester() }
    // Down from a field as wide as the card would land on Cancel, the button nearest to its middle.
    Box(Modifier.focusProperties { onEnter = { if (canAdd) confirm.requestFocus() } }.focusGroup()) { Chips {
        TvButton(
            onClick = { if (prefs.catalogNotice) add() else notice = true },
            modifier = Modifier.focusRequester(confirm),
            enabled = canAdd,
        ) { Text(stringResource(if (busy) R.string.provider_adding else R.string.provider_add_confirm)) }
        TvOutlinedButton(onClick = { onClose(type, null, false) }, enabled = !busy) { Text(stringResource(R.string.cancel)) }
    } }
    error?.let { Text(it, Modifier.showItself(it), color = MaterialTheme.colorScheme.error) }
}

/** Before the first catalog is added, once: whose they are and what may be watched. The phone page asks the same. */
@Composable
private fun CatalogNotice(onAccept: () -> Unit, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    AskDialog(
        onDismiss, stringResource(R.string.catalog_notice_title),
        confirm = { TvTextButton(onAccept, Modifier.focusRequester(first)) { Text(stringResource(R.string.catalog_notice_accept)) } },
        dismiss = { TvTextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) { Text(stringResource(R.string.catalog_notice)) }
}

/**
 * How the app looks and sounds, but for its theme (standard B485c): the language, the size of the text, a TV's opening sound, and the
 * interface for the TV boxes (or tablets) that [isTv] takes for something else.
 */
@Composable
private fun InterfaceSection() {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val context = LocalContext.current
    SettingsSection(stringResource(R.string.interface_title)) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) LanguageRow()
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
        // Choosing one plays it.
        if (isTv()) SettingRow(stringResource(R.string.opening), stringResource(R.string.opening_help)) {
            Chips {
                Opening.entries.forEach { o ->
                    SelectChip(stringResource(o.label), prefs.opening == o, { prefs.opening = o; Chime.play(context, o) })
                }
            }
        }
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

/**
 * The app's language: automatic (the device's) or a fixed one, through Android's per-app language
 * (13+), the same setting the system shows under Apps. The screen changes in place (the manifest's configChanges).
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun LanguageRow() {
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

/** The user's own TMDB key, used for title logos ([com.replayer.app.data.TmdbLogos]). */
@Composable
internal fun TmdbSection() {
    val secrets = Playback.secrets
    KeySection(
        stringResource(R.string.tmdb), stringResource(R.string.tmdb_help), stringResource(R.string.tmdb_key),
        saved = secrets.hasTmdbKey(), stored = secrets::tmdbKey, save = secrets::setTmdbKey, ask = ServiceChecks::tmdb,
    )
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    SettingsSection(stringResource(R.string.logo_order), stringResource(R.string.logo_order_help)) {
        OrderRows(prefs.logoOrder, { stringResource(it.label) }, { prefs.logoOrder = it })
    }
}

/** One debrid account. */
@Composable
private fun DebridSection(d: Debrid) {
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
) {
    val check = rememberServiceCheck(name)
    val focus = remember { FocusTo() }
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
private class ServiceCheckState(private val name: String, private val scope: kotlinx.coroutines.CoroutineScope) {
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

    @Composable
    fun Line() {
        val r = result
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
private fun rememberServiceCheck(name: String): ServiceCheckState {
    val scope = rememberCoroutineScope()
    return remember(name) { ServiceCheckState(name, scope) }
}

/** The version line. */
@Composable
internal fun AboutSection() {
    Text(
        stringResource(R.string.version_line, com.replayer.app.BuildConfig.VERSION_NAME),
        style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary, modifier = Modifier.padding(horizontal = Tokens.s1),
    )
    if (AppUpdates.enabled) UpdateSection()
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
internal fun UpdateSection(updates: AppUpdates = (LocalContext.current.applicationContext as com.replayer.app.ReplayerApp).updates) {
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
