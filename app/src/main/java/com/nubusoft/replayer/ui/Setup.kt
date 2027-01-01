// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.AppUpdates
import com.nubusoft.replayer.data.CatalogStore
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.handover.Handover
import com.nubusoft.replayer.handover.ImportActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** The first setup's pages (standard B988 and B982 to B986), in order. */
internal enum class SetupPage(@StringRes val title: Int) {
    PREVIOUS(R.string.import_title), WELCOME(R.string.setup_welcome), LOOK(R.string.setup_look), SOURCES(R.string.setup_sources), AHEAD(R.string.setup_ahead), MORE(R.string.setup_more)
}

/** The same on every kind of device; [previous]: that app is there to bring its data. */
internal fun setupPages(previous: Boolean) = SetupPage.entries.filter { it != SetupPage.PREVIOUS || previous }

/**
 * Whether the app starts on [SetupScreen]: with the first setup, only while it was never over and nothing of the person's is here (standard B980,
 * F174), and after it with the previous Replayer's page alone, at every start for as long as it can be offered (B982, F150).
 */
internal fun setupDue(prefs: UserPrefs, handover: Handover): Boolean {
    if (!prefs.setupDone && handover.holds()) prefs.setupDone = true
    return !prefs.setupDone || handover.offers()
}

/** Ends the first setup for good as soon as something of the person's is stored, whoever stores it (F174). One that is on screen stays. */
@Composable
internal fun SetupOver(library: Library, prefs: UserPrefs) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        if (prefs.setupDone) return@LaunchedEffect
        val secrets = Playback.secrets
        // What says that something may have been stored. Whether it was is asked outside: it reads the files again.
        snapshotFlow {
            listOf(prefs.revision.intValue, library.revision.intValue, secrets.originUrl, secrets.addons, secrets.usenetAccounts, secrets.networkServers, secrets.hasTmdbKey(), Debrid.entries.map(secrets::has))
        }.first { withContext(Dispatchers.IO) { Handover(context).holds() } }
        prefs.setupDone = true
    }
}

/** What can come from the phone, or from Settings' own forms (standard B984). [block]: that block's name in Settings. */
private enum class Source(@StringRes val label: Int, @StringRes val block: Int) {
    ADDONS(R.string.setup_have_addons, R.string.addons), TMDB(R.string.setup_have_tmdb, R.string.tmdb),
    DEBRID(R.string.setup_have_debrid, R.string.content_providers), SERVERS(R.string.setup_have_servers, R.string.network_servers)
}

@Composable
private fun Source.arrived(): Boolean {
    val secrets = Playback.secrets
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    return when (this) {
        Source.ADDONS -> prefs.catalogBoot != null || secrets.originUrl.isNotEmpty() || secrets.addons.isNotEmpty()
        Source.TMDB -> secrets.hasTmdbKey()
        Source.DEBRID -> Debrid.entries.any(secrets::has) || secrets.usenetAccounts.isNotEmpty()
        Source.SERVERS -> secrets.networkServers.isNotEmpty()
    }
}

/**
 * The first setup (standard B980 to B986): a few pages before Home, each skippable, whose controls are Settings' own, in force and
 * saved at once, after a welcome. [again]: asked for in Settings, without the previous Replayer's page. Once it was over,
 * that page is all there is. [onEnd]: finished or skipped.
 */
@Composable
internal fun SetupScreen(catalog: CatalogStore, again: Boolean, onEnd: () -> Unit) {
    val context = LocalContext.current
    val prefs = LocalPrefs.current
    val handover = remember { Handover(context) }
    val alone = remember { !again && prefs.setupDone }
    var offered by remember { mutableStateOf(!again && handover.offers()) }
    var update by remember { mutableStateOf(!handover.provides()) }
    // It may have been updated or uninstalled meanwhile.
    LifecycleResumeEffect(Unit) {
        offered = !again && handover.offers()
        update = !handover.provides()
        onPauseOrDispose { }
    }
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    // Something stored meanwhile ends the setup ([SetupOver]), and the previous app is offered no more (F148).
    val previous = offered && (alone || !prefs.setupDone)
    if (alone && !previous) return LaunchedEffect(Unit) { onEnd() }
    val pages = if (alone) listOf(SetupPage.PREVIOUS) else setupPages(previous)
    var at by rememberSaveable { mutableStateOf(pages.first()) }
    val page = at.takeIf { it in pages } ?: pages.first()
    val index = pages.indexOf(page)
    // The welcome isn't one of the steps (B988).
    val steps = pages - SetupPage.WELCOME
    val tv = isTv()
    /** The opening pages have come in, which they do once. */
    var entered by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf<Source?>(null) }
    /** Back from Settings' form: the focus goes where it was opened from. */
    var added by remember(page) { mutableStateOf(false) }
    // Up here, for the phone to go on while something is added by hand.
    val phone = if (tv && page == SetupPage.SOURCES) rememberSetupPhone() else null
    val next = { if (page == pages.last()) onEnd() else at = pages[index + 1] }

    BackHandler { if (adding != null) { adding = null; added = true } else if (index > 0) at = pages[index - 1] else onEnd() }
    if (page == SetupPage.PREVIOUS || page == SetupPage.WELCOME) {
        // The previous app may be updated while its page is shown: its main button is then another.
        key(page, update) {
            val main = remember { FocusRequester() }
            val activity = LocalActivity.current
            val arriving = stringResource(page.title)
            OpeningPage(
                stringResource(if (page == SetupPage.WELCOME) R.string.setup_tagline else page.title),
                stringResource(if (page == SetupPage.WELCOME) R.string.setup_welcome_help else if (update) R.string.import_needs_update else R.string.import_offer),
                entered, { entered = true }, Modifier.semantics { paneTitle = arriving },
            ) { button ->
                if (page == SetupPage.WELCOME) TvButton(next, button.focusRequester(main)) { Text(stringResource(R.string.setup_begin)) }
                else {
                    // The previous app updates itself: until it has, it is opened for that.
                    TvButton({ if (update) handover.open() else activity?.let(ImportActivity::bring) }, button.focusRequester(main)) {
                        Text(stringResource(if (update) R.string.import_open_previous else R.string.import_title))
                    }
                    TvOutlinedButton(next, button) { Text(stringResource(R.string.setup_fresh)) }
                }
                if (!alone) TvOutlinedButton(onEnd, button) { Text(stringResource(R.string.setup_skip_all)) }
            }
            KeysFirst()
            FocusOnce(main, true)
        }
        return
    }
    Box(
        // A TV's keyboard floats over the page, which Android moves by itself, as in the tabs.
        Modifier.fillMaxSize().then(if (tv) Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)).tvOverscan() else Modifier.safeDrawingPadding().padding(Tokens.s2)),
    ) {
        val source = adding
        if (source != null) return@Box SourceForm(source, catalog) { adding = null; added = true }
        key(page) {
            val main = remember { FocusRequester() }
            val here = remember { FocusRequester() }
            val last = remember { FocusRequester() }
            val scroll = rememberScrollState()
            Column(
                // The last page has nothing to focus but its buttons, in a row: up and down are free to move a long one.
                Modifier.fillMaxSize().then(if (tv && page == SetupPage.MORE) Modifier.keysScroll(scroll) else Modifier),
                verticalArrangement = Arrangement.spacedBy(Tokens.s2),
            ) {
                Column {
                    Text(stringResource(R.string.setup_step, steps.indexOf(page) + 1, steps.size), color = Tokens.textMuted)
                    Text(stringResource(page.title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                Column(
                    // The group goes before the scroll: as tall as what it holds, it would reach below the buttons, and Up from them would find nothing.
                    Modifier.weight(1f).fillMaxWidth().focusProperties {
                        // From the buttons, the last row even if it is still below what is seen (B416).
                        onEnter = { if (requestedFocusDirection == FocusDirection.Up) last.requestFocus(FocusDirection.Up) else if (requestedFocusDirection in SIDEWAYS) cancelFocusChange() }
                        onExit = { if (requestedFocusDirection in SIDEWAYS) cancelFocusChange() }
                    }.focusGroup().fadeCut(scroll).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(Tokens.s3),
                ) {
                    when (page) {
                        SetupPage.PREVIOUS, SetupPage.WELCOME -> Unit // [OpeningPage]s
                        SetupPage.LOOK -> LookPage(last)
                        SetupPage.SOURCES -> SourcesPage(phone, here) { adding = it }
                        SetupPage.AHEAD -> {
                            if (tv) PreviewRow()
                            PrepareRow()
                            Box(Modifier.focusRequester(last).focusGroup()) { AddonAheadRow() }
                        }
                        SetupPage.MORE -> MorePage()
                    }
                }
                SetupButtons {
                    TvOutlinedButton(onEnd) { Text(stringResource(R.string.setup_skip_all)) }
                    TvButton(next, Modifier.focusRequester(main)) { Text(stringResource(if (page == pages.last()) R.string.setup_start else R.string.setup_next)) }
                }
            }
            KeysFirst()
            FocusOnce(if (added && tv) here else main, true)
        }
    }
}

/** Opened after a touch, which a TV can also get, nothing could hold the focus until a key was pressed. */
@Composable
private fun KeysFirst() {
    val input = LocalInputModeManager.current
    if (isTv()) LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
}

/**
 * The setup's opening pages in two halves (standard B989): the logo over a glow, then the name, [title], [text] and [buttons], which take
 * the modifier they are given. Side by side, or one over the other where it is taller than wide. Unless [entered], they come in and say so.
 */
@Composable
private fun OpeningPage(title: String, text: String, entered: Boolean, onEntered: () -> Unit, modifier: Modifier, buttons: @Composable (Modifier) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val come = remember { Animatable(if (entered || Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) 1f else 0f) }
    LaunchedEffect(Unit) { come.animateTo(1f, tween(Specs.Setup.ENTRANCE_MS, easing = LinearOutSlowInEasing)); onEntered() }
    val slide = with(LocalDensity.current) { Specs.Setup.slide.toPx() }
    val tv = isTv()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val screen = maxHeight
        // A small phone, or any on its side: everything has to be seen without scrolling.
        val small = !tv && maxHeight < if (wide) Specs.Setup.smallWide else Specs.Setup.smallTall
        val glow = Tokens.accentFill
        val logo = @Composable { half: Modifier ->
            BoxWithConstraints(
                half.drawBehind {
                    val radius = size.minDimension / 2
                    drawCircle(Brush.radialGradient(0f to glow.copy(alpha = 0.35f), 0.45f to glow.copy(alpha = 0.16f), 0.75f to glow.copy(alpha = 0.04f), 1f to Color.Transparent, center = center, radius = radius), radius, alpha = come.value)
                },
                Alignment.Center,
            ) {
                val share = if (wide) Specs.Setup.LOGO_WIDE else if (small) Specs.Setup.LOGO_SMALL else Specs.Setup.LOGO_TALL
                Logo(
                    Modifier.size(minOf(screen * share, minOf(maxWidth, maxHeight) * 0.8f)).graphicsLayer {
                        alpha = come.value
                        scaleX = 0.9f + 0.1f * come.value
                        scaleY = scaleX
                    },
                    // The brand's white is lost on a light background.
                    brand = !Tokens.lightTheme,
                )
            }
        }
        val words = @Composable { half: Modifier ->
            val scroll = rememberScrollState()
            BoxWithConstraints(half.then(if (tv) Modifier.keysScroll(scroll) else Modifier)) {
                // Upright they take what they need, and half the screen at least: the logo gets the rest.
                val room = if (wide) maxHeight else minOf(maxHeight, screen / 2)
                // By the room there is and not the text size, so that the name is never cut: it is five of its sizes wide at most.
                val name = with(LocalDensity.current) { minOf(Specs.Setup.name, maxWidth / 5, screen * if (!small) 0.18f else if (wide) 0.14f else 0.09f).toSp() }
                val body = if (small) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
                // Some 60 characters.
                val line = with(LocalDensity.current) { body.fontSize.toDp() * 30 }
                val align = if (wide) TextAlign.Start else TextAlign.Center
                Column(
                    Modifier.fillMaxWidth().fadeCut(scroll).verticalScroll(scroll).heightIn(min = room).graphicsLayer {
                        alpha = come.value
                        val off = slide * (1 - come.value)
                        if (wide) translationX = off else translationY = off
                    },
                    Arrangement.Center, if (wide) Alignment.Start else Alignment.CenterHorizontally,
                ) {
                    Text(APP_NAME, style = MaterialTheme.typography.displayLarge.copy(fontSize = name, lineHeight = name * 1.1f, letterSpacing = (-0.02).em), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    Text(title, Modifier.padding(top = Tokens.s1), style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, textAlign = align)
                    Text(text, Modifier.padding(top = if (small) Tokens.s1 else Tokens.s2).widthIn(max = line), style = if (small) body.copy(fontSize = body.fontSize * 0.93f, lineHeight = body.fontSize * 1.3f, letterSpacing = 0.em) else body.copy(lineHeight = body.fontSize * 1.5f), color = Tokens.textSecondary, textAlign = align)
                    if (wide) FlowRow(Modifier.padding(top = if (small) Tokens.sMid else Tokens.s4), Arrangement.spacedBy(if (small) Tokens.s1 else Tokens.s2), Arrangement.spacedBy(if (small) Tokens.s1 else Tokens.sMid)) { buttons(Modifier) }
                    else Column(Modifier.padding(top = if (small) Tokens.s2 else Tokens.s3).widthIn(max = Specs.Setup.buttons), Arrangement.spacedBy(if (small) Tokens.s1 else Tokens.sMid)) { buttons(Modifier.fillMaxWidth()) }
                }
            }
        }
        // Only the words keep the screen's margins: the glow is free to reach its edges.
        @Composable fun safe(sides: WindowInsetsSides) = if (tv) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(sides))
        if (wide) Row(Modifier.fillMaxSize()) {
            logo(Modifier.weight(if (small) 0.4f else 0.5f).fillMaxHeight().then(safe(WindowInsetsSides.Start)))
            words(Modifier.weight(if (small) 0.6f else 0.5f).fillMaxHeight().then(safe(WindowInsetsSides.End + WindowInsetsSides.Vertical)).then(if (tv) Modifier.tvOverscan().padding(end = Tokens.s2) else Modifier.padding(if (small) Tokens.s1 else Tokens.s3)))
        } else Column(Modifier.fillMaxSize()) {
            logo(Modifier.weight(1f).fillMaxWidth().then(safe(WindowInsetsSides.Top)))
            words(Modifier.heightIn(max = screen * 0.8f).fillMaxWidth().then(safe(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).padding(horizontal = if (small) Tokens.s2 else Tokens.s3).padding(bottom = Tokens.s2))
        }
    }
}

private val SIDEWAYS = listOf(FocusDirection.Left, FocusDirection.Right)

/** At the right: a row, or a column on an upright phone. */
@Composable
private fun SetupButtons(content: @Composable () -> Unit) {
    if (isPhone() && !isPhoneSideways()) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Tokens.s1), Alignment.End) { content() }
    else FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(Tokens.s1, Alignment.End), Arrangement.spacedBy(Tokens.s1)) { content() }
}

/** B983: the page itself is the sample. [last] gets the last row. The language first, as it changes the words of all that follows. */
@Composable
private fun LookPage(last: FocusRequester) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) LanguageRow()
    SettingRow(stringResource(R.string.theme), stringResource(R.string.theme_help)) { ThemeChoices() }
    if (isTv()) TextSizeRow()
    Box(Modifier.focusRequester(last).focusGroup()) { if (isTv()) OpeningRow() else TextSizeRow() }
}

/** The phone's page on a TV, and whether Android lets the phone reach it; null while it is asked. */
private class SetupPhone(val page: PhonePage?, val denied: Boolean)

@Composable
private fun rememberSetupPhone(): SetupPhone {
    val withNetwork = rememberLocalNetwork()
    var granted by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { withNetwork { granted = it } }
    return SetupPhone(if (granted == true) rememberPhonePage() else null, denied = granted == false)
}

/** B984. With [phone], a TV: its code and what has arrived. Without, a button to each form. */
@Composable
private fun SourcesPage(phone: SetupPhone?, here: FocusRequester, onOpen: (Source) -> Unit) {
    Text(stringResource(R.string.setup_sources_help), color = Tokens.textSecondary)
    if (phone == null) return SettingList {
        for (s in Source.entries) {
            val arrived = s.arrived()
            SettingsNavRow(stringResource(s.label), Modifier.semantics { selected = arrived }, mark = { Mark(arrived) }) { onOpen(s) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Tokens.s4)) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(Tokens.s1)) {
            if (phone.denied) Text(stringResource(R.string.remote_permission), color = Tokens.danger)
            phone.page?.let { PhonePageCode(it) }
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(Tokens.s2)) {
            for (s in Source.entries) {
                val arrived = s.arrived()
                Row(Modifier.semantics(mergeDescendants = true) { selected = arrived }, Arrangement.spacedBy(Tokens.s1), Alignment.CenterVertically) {
                    Mark(arrived)
                    Text(stringResource(s.label), style = MaterialTheme.typography.titleMedium)
                }
            }
            TvOutlinedButton({ onOpen(Source.ADDONS) }, Modifier.focusRequester(here)) { Text(stringResource(R.string.setup_add_here)) }
        }
    }
}

/** Its place is kept, so that nothing moves when it comes. */
@Composable
private fun Mark(arrived: Boolean) = Box(Modifier.size(Tokens.s3)) { if (arrived) Icon(Icons.Rounded.Check, null, tint = Tokens.accentText) }

/** Settings' own block for [source], with its form open, over the setup. */
@Composable
private fun SourceForm(source: Source, catalog: CatalogStore, onBack: () -> Unit) {
    val open = remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(Tokens.s2)) {
        // A remote has its own Back.
        if (!isTv()) Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            Text(stringResource(source.block), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        val scroll = rememberScrollState()
        Column(Modifier.weight(1f).fillMaxWidth().fadeCut(scroll).verticalScroll(scroll), Arrangement.spacedBy(Tokens.s3)) {
            when (source) {
                Source.ADDONS -> AddonsSection(catalog, open)
                Source.TMDB -> TmdbSection()
                Source.DEBRID -> { Debrid.entries.forEach { DebridSection(it) }; UsenetSection() }
                Source.SERVERS -> NetworkServersSection(open)
            }
        }
    }
}

/** B986: what wasn't asked, and the section of Settings that has it. */
@Composable
private fun MorePage() {
    val tv = isTv()
    // Under its name where there is no room beside it, and closer to it than to the next.
    val under = isPhone() && !isPhoneSideways()
    Text(stringResource(R.string.setup_more_help), color = Tokens.textSecondary)
    SettingList {
        for ((name, section) in listOfNotNull(
            R.string.setup_more_languages to R.string.playback, R.string.setup_more_quality to R.string.playback, R.string.setup_more_sound to R.string.playback,
            (R.string.setup_more_screen to R.string.playback).takeIf { tv }, R.string.setup_more_subtitles to R.string.subtitles,
            R.string.setup_more_storage to R.string.storage, (R.string.setup_more_update to R.string.settings_about).takeIf { AppUpdates.enabled },
            (R.string.setup_more_phone to R.string.remote_configure).takeIf { tv },
        )) if (under) Column {
            Text(stringResource(name), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(section), color = Tokens.textMuted)
        } else SettingRow(stringResource(name)) { Text(stringResource(section), color = Tokens.textMuted) }
    }
}
