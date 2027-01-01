// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.nubusoft.replayer.R
import com.nubusoft.replayer.addon.Addon
import com.nubusoft.replayer.addon.AddonRefused
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.Part
import com.nubusoft.replayer.addon.Refusal
import com.nubusoft.replayer.data.CatalogStore
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Refusals
import com.nubusoft.replayer.data.ServiceCheck
import com.nubusoft.replayer.data.ServiceChecks
import com.nubusoft.replayer.data.dayText
import com.nubusoft.replayer.nebula.ConfigImporter
import com.nubusoft.replayer.nebula.importFailed
import com.nubusoft.replayer.origin.Origin
import com.nubusoft.replayer.work.CatalogWork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The kinds of addon (standard B940): how one is added, and what is on its row. */
private enum class AddonKind(val label: String?, @StringRes val text: Int = 0) { NEBULA("Nebula"), ORIGIN("Origin"), STREMIO(null, R.string.addon_kind_stremio) }

@Composable
private fun AddonKind.name() = label ?: stringResource(text)

@get:StringRes
internal val Refusal.text get() = when (this) {
    Refusal.ADDRESS -> R.string.addon_error_address
    Refusal.UNREACHABLE -> R.string.addon_error_unreachable
    Refusal.MANIFEST -> R.string.addon_error_manifest
    Refusal.CONFIGURE -> R.string.addon_error_configure
    Refusal.NOTHING -> R.string.addon_error_nothing
    Refusal.ALREADY -> R.string.addon_error_already
}

/** Everything that gives titles or files, a row each, and a button that opens the form to add another (standard B940). */
@Composable
internal fun AddonsSection(catalog: CatalogStore, addAddon: MutableState<Boolean>, addons: Addons? = Addons.shared, askOrigin: (Origin) -> ServiceCheck = ServiceChecks::origin) {
    val busy = catalog.syncing.value != null
    val secrets = Playback.secrets
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val context = LocalContext.current
    val boot = prefs.catalogBoot
    val originUrl = secrets.originUrl
    val nebula = "Nebula"
    val origin = "Origin"
    val originCheck = rememberServiceCheck(origin)
    var adding by remember { mutableStateOf(false) }
    if (addAddon.value) LaunchedEffect(Unit) { adding = true; addAddon.value = false }
    // An update asked for here: why it failed brings itself into view.
    var askedHere by remember { mutableStateOf(false) }
    // What was said of the one just added, under its row.
    var message by remember { mutableStateOf<String?>(null) }
    var about by remember { mutableStateOf<Any?>(null) }
    var failed by remember { mutableStateOf(false) }
    val said: @Composable (Any) -> Unit = { row ->
        if (about == row) message?.let { Text(it, Modifier.showItself(it), color = if (failed) MaterialTheme.colorScheme.error else Tokens.textSecondary) }
    }
    val focus = remember { FocusTo() }
    // What Remove asks about: its name, and what it does.
    var removing by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    removing?.let { (name, remove) ->
        RemoveDialog(stringResource(R.string.network_remove_title, name), stringResource(R.string.addon_remove_body), onCancel = { removing = null }) {
            removing = null
            message = null
            remove()
            focus.next = FocusTo.ADD
        }
    }
    SettingsSection(stringResource(R.string.addons), stringResource(R.string.addon_help)) {
        if (boot == null && originUrl.isEmpty() && secrets.addons.isEmpty()) Text(stringResource(R.string.addon_none), color = Tokens.textSecondary)
        if (boot != null) SettingRow(nebula, stringResource(R.string.provider_nebula_stored), { AddonLogo() }) {
            Chips {
                SelectChip(stringResource(R.string.provider_enabled), secrets.nebulaEnabled, {
                    val on = !secrets.nebulaEnabled
                    message = null
                    secrets.setNebula(on)
                    catalog.reload { prefs.catalogBoot.takeIf { on } }
                }, focus.on(nebula))
                // One that is off is asked for nothing (F7): only its switch and its removal.
                if (secrets.nebulaEnabled) ActionChip(stringResource(if (busy) R.string.catalog_updating else R.string.catalog_update), {
                    if (!busy) {
                        message = null
                        askedHere = true
                        catalog.refresh(boot, byHand = true)
                    }
                })
                ActionChip(stringResource(R.string.remove), {
                    if (!busy) removing = nebula to {
                        // An update may have begun while it was asked.
                        if (catalog.syncing.value == null) {
                            ConfigImporter.remove(prefs)
                            catalog.reload()
                        }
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
        if (boot != null) said(nebula)
        if (originUrl.isNotEmpty()) SettingRow(origin, originUrl.removePrefix("https://"), { AddonLogo() }) {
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
                }, focus.on(origin))
                if (secrets.originEnabled) ActionChip(stringResource(R.string.service_check), {
                    message = null
                    originCheck.run({ secrets.origin()?.let(askOrigin) ?: ServiceCheck.REFUSED })
                })
                ActionChip(stringResource(R.string.remove), {
                    removing = origin to {
                        secrets.setCatalogs("", "", false, secrets.nebulaEnabled)
                        catalog.reload()
                        originCheck.clear()
                    }
                })
            }
        }
        originCheck.Line(refused = secrets.origin()?.refused == true)
        if (originUrl.isNotEmpty()) said(origin)
        if (addons != null) secrets.addons.let { all ->
            all.forEachIndexed { i, addon ->
                key(addon.id) {
                    StremioRow(
                        addon, addons, first = i == 0, last = i == all.lastIndex, focus, onChanged = { message = null; catalog.reload() },
                        onMove = { by ->
                            val to = i + by
                            // The arrow goes with its row, or is gone at an end: then the focus takes the other (B426).
                            focus.next = addon.id to (if (by < 0 && to > 0 || by > 0 && to == all.lastIndex) UP else DOWN)
                            addons.save(all.toMutableList().apply { add(to, removeAt(i)) })
                            catalog.reload()
                        },
                        onRemove = { removing = addon.manifest.name to { addons.save(addons.all.filter { it.id != addon.id }); catalog.reload() } },
                    )
                    said(addon.id)
                }
            }
        }
        if (boot != null && secrets.nebulaEnabled) SettingRow(stringResource(R.string.catalog_background), stringResource(if (isTv()) R.string.catalog_background_help_tv else R.string.catalog_background_help)) {
            Chips {
                SelectChip(stringResource(R.string.catalog_background_on), prefs.backgroundSync, {
                    prefs.backgroundSync = !prefs.backgroundSync
                    CatalogWork.apply(context, prefs.backgroundSync)
                })
            }
        }
        if (prefs.networkLibrary.isNotEmpty()) SettingRow(stringResource(R.string.provider_network)) {
            Chips {
                SelectChip(stringResource(R.string.provider_enabled), prefs.networkTitles, {
                    prefs.networkTitles = !prefs.networkTitles
                    catalog.reload()
                })
            }
        }
        if (adding) {
            AddAddonForm(catalog, addons, askOrigin) { row, text, error ->
                adding = false
                // What was said of the one it may have replaced.
                if (row == origin) originCheck.clear()
                message = text
                about = row
                failed = error
                focus.next = row ?: FocusTo.ADD
            }
        } else {
            TvOutlinedButton(onClick = { adding = true; message = null }, modifier = focus.on(FocusTo.ADD)) {
                Text(stringResource(R.string.addon_add))
            }
        }
        focus.Send()
    }
}

/** Which arrow of a row the focus goes to. */
private const val UP = "up"
private const val DOWN = "down"

/** One of Stremio's kind (standard B941): of its address only the host is ever shown. */
@Composable
private fun StremioRow(addon: Addon, addons: Addons, first: Boolean, last: Boolean, focus: FocusTo, onChanged: () -> Unit, onMove: (Int) -> Unit, onRemove: () -> Unit) {
    val m = addon.manifest
    val check = rememberServiceCheck(m.name)
    fun change(new: (Addon) -> Addon) { addons.change(addon.id, new); check.clear(); onChanged() }
    SettingRow(m.name, stringResource(R.string.addon_kind_stremio) + " · " + addon.host, { AddonLogo(addon.logo) }, more = m.description.ifEmpty { null }) {
        Chips {
            SelectChip(stringResource(R.string.provider_enabled), addon.enabled, { change { it.copy(enabled = !it.enabled) } }, focus.on(addon.id))
            if (addon.enabled) {
                for ((part, label) in listOf(Part.TITLES to R.string.addon_titles, Part.FILES to R.string.addon_files, Part.ROWS to R.string.addon_rows)) if (addon.gives(part) && (part != Part.ROWS || addon.on(Part.TITLES)))
                    SelectChip(stringResource(label), part !in addon.off, { change { it.copy(off = if (part in it.off) it.off - part else it.off + part) } })
                val up = stringResource(R.string.combo_move_up)
                val down = stringResource(R.string.combo_move_down)
                if (!first) ActionChip("↑", { onMove(-1) }, focus.on(addon.id to UP).semantics { contentDescription = up })
                if (!last) ActionChip("↓", { onMove(1) }, focus.on(addon.id to DOWN).semantics { contentDescription = down })
                ActionChip(stringResource(R.string.service_check), { check.run({ ServiceChecks.addon(addon) }) { if (addons.all.any { it.id == addon.id && it.manifest != m }) onChanged() } })
            }
            ActionChip(stringResource(R.string.remove), onRemove)
        }
    }
    if (addon.on(Part.TITLES)) Text(stringResource(R.string.addon_rows_help), color = Tokens.textSecondary, style = MaterialTheme.typography.bodySmall)
    val hasKey = Playback.secrets.hasTmdbKey()
    val needsKey by produceState(false, addon, hasKey) { value = withContext(Dispatchers.IO) { addon.on(Part.TITLES) && addons.titles.needsKey(addon) } }
    if (needsKey) Text(stringResource(R.string.addon_needs_tmdb), color = Tokens.textSecondary)
    check.Line(refused = addon.enabled && Refusals.has(addon.address))
}

/** What stands before an addon's name: its own [logo], or an icon. */
@Composable
private fun AddonLogo(logo: String?) {
    val picture = remember(logo) { logo?.let { Base64.decode(it, Base64.DEFAULT) }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap() }
    if (picture == null) AddonLogo() else Image(picture, null, Modifier.size(Specs.Settings.addonLogo))
}

@Composable
private fun AddonLogo() = Icon(Icons.Rounded.Extension, null, Modifier.size(Specs.Settings.addonLogo), Tokens.textSecondary)

/**
 * One form for every kind of addon, which it asks first (standard B942). [onClose] gets the row of the one added, what to say under it and
 * whether that is a problem, or nulls if cancelled; a refused address stays here to be fixed.
 */
@Composable
private fun AddAddonForm(catalog: CatalogStore, addons: Addons?, askOrigin: (Origin) -> ServiceCheck, onClose: (Any?, String?, Boolean) -> Unit) {
    val syncing = catalog.syncing.value != null
    val secrets = Playback.secrets
    val prefs = LocalPrefs.current
    val scope = rememberCoroutineScope()
    val doneText = stringResource(R.string.provider_added)
    val syncFailedText = stringResource(R.string.provider_added_sync_failed)
    val failedTemplate = stringResource(R.string.provider_add_failed)
    val resources = LocalResources.current
    var kind by remember { mutableStateOf<AddonKind?>(null) }
    var url by remember(kind) { mutableStateOf("") }
    var key by remember(kind) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val base = url.trim().trimEnd('/')
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    /** [add] gives the row of the new one, what to say and whether it is a problem; or null, with [error] said. */
    fun adding(add: suspend () -> Triple<Any, String, Boolean>?) = scope.launch {
        busy = true
        error = null
        try {
            add()?.let { (row, text, problem) -> onClose(row, text, problem) }
        } finally {
            busy = false
        }
    }

    fun addNebula() = adding {
        try {
            val imported = withContext(Dispatchers.IO) { ConfigImporter.download(url) }
            ConfigImporter.install(imported, prefs)
            val synced = catalog.refresh(imported.boot, byHand = true).await()
            Triple("Nebula", if (synced) doneText else syncFailedText, !synced)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = String.format(failedTemplate, importFailed(e, resources::getString))
            null
        }
    }

    /** Only a refusal stops it: without a clear answer it is added, and said not to be confirmed (F16). */
    fun addOrigin(url: String, key: String) = adding {
        val answer = withContext(Dispatchers.IO) { (if (key.isEmpty()) secrets.savedOrigin() else Origin(url, key))?.let(askOrigin) ?: ServiceCheck.REFUSED }
        // Without a key typed it was the one saved, which may have been removed while it was asked.
        if (answer == ServiceCheck.REFUSED || !secrets.validCatalogs(url, key, true)) {
            error = String.format(failedTemplate, resources.getString(R.string.service_refused, "Origin"))
            null
        } else {
            secrets.setCatalogs(url, key, true, secrets.nebulaEnabled)
            catalog.reload()
            val confirmed = answer == ServiceCheck.OK
            Triple("Origin", if (confirmed) doneText else resources.getString(R.string.service_unknown_saved, "Origin"), !confirmed)
        }
    }

    /** Without an answer nothing would be known of it: only one that gives its manifest is added (F16). */
    fun addStremio(addons: Addons) = adding {
        try {
            val new = withContext(Dispatchers.IO) { addons.add(url) }
            catalog.reload()
            Triple(new.id, doneText, false)
        } catch (e: AddonRefused) {
            error = String.format(failedTemplate, resources.getString(e.why.text))
            null
        }
    }

    fun add() {
        when (kind) {
            AddonKind.STREMIO -> addons?.let(::addStremio)
            AddonKind.NEBULA -> addNebula()
            AddonKind.ORIGIN -> addOrigin(base, key.trim())
            null -> Unit
        }
    }
    var notice by remember { mutableStateOf(false) }
    if (notice) CatalogNotice(onAccept = { notice = false; prefs.catalogNotice = true; add() }, onDismiss = { notice = false })

    SettingRow(stringResource(R.string.addon_add)) {
        Chips {
            AddonKind.entries.forEachIndexed { i, k ->
                SelectChip(k.name(), kind == k, { if (!busy) { kind = k; error = null } }, if (i == 0) Modifier.focusRequester(first) else Modifier)
            }
        }
    }
    val fieldSize = Modifier.fillMaxWidth()
    val inSight = Modifier.fillMaxWidth().showItself(kind, below = Specs.Settings.formInSight)
    if (kind == AddonKind.NEBULA || kind == AddonKind.ORIGIN) {
        if (if (kind == AddonKind.NEBULA) prefs.catalogBoot != null else secrets.originUrl.isNotEmpty())
            Text(stringResource(R.string.provider_add_help), color = Tokens.textSecondary)
        TextInput(url, { url = it; error = null }, stringResource(R.string.provider_url), inSight,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
    }
    if (kind == AddonKind.ORIGIN) TextInput(
        key, { key = it }, stringResource(R.string.provider_key), fieldSize,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = PasswordVisualTransformation(),
    )
    if (kind == AddonKind.STREMIO) {
        // To be read while it is typed, and never after.
        TextInput(url, { url = it; error = null }, stringResource(R.string.addon_address), inSight, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
        Text(stringResource(R.string.addon_warning), color = Tokens.textSecondary)
        if (!secrets.hasTmdbKey()) Text(stringResource(R.string.addon_tmdb_hint), color = Tokens.textSecondary)
    }
    val canAdd = !busy && when (kind) {
        AddonKind.STREMIO -> url.isNotBlank()
        AddonKind.NEBULA -> !syncing && url.isNotBlank()
        AddonKind.ORIGIN -> secrets.validCatalogs(base, key.trim(), true)
        null -> false
    }
    val confirm = remember { FocusRequester() }
    // Down from a field as wide as the card would land on Cancel, the button nearest to its middle.
    Box(Modifier.focusProperties { onEnter = { if (canAdd) confirm.requestFocus() } }.focusGroup()) { Chips {
        if (kind != null) TvButton(
            onClick = { if (prefs.catalogNotice) add() else notice = true },
            modifier = Modifier.focusRequester(confirm),
            enabled = canAdd,
        ) { Text(stringResource(if (busy) R.string.provider_adding else R.string.provider_add_confirm)) }
        TvOutlinedButton(onClick = { onClose(null, null, false) }, enabled = !busy) { Text(stringResource(R.string.cancel)) }
    } }
    error?.let { Text(it, Modifier.showItself(it), color = MaterialTheme.colorScheme.error) }
}

/** Before the first addon is added, once: whose they are and what may be watched. The phone page asks the same. */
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
