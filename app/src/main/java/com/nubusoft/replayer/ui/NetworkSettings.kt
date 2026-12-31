// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.dayText
import com.nubusoft.replayer.network.ExploreResult
import com.nubusoft.replayer.network.LibraryFolder
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.Protocol
import com.nubusoft.replayer.network.UntrustedServer
import com.nubusoft.replayer.network.check
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException

/** Network servers (standard B930 to B932). [adding]: asked from the Network tab, which has none; [asked]: the id of one to edit, from its menu there. */
@Composable
internal fun NetworkServersSection(adding: MutableState<Boolean>, asked: MutableState<String?> = remember { mutableStateOf(null) }) {
    val secrets = Playback.secrets
    val servers = secrets.networkServers
    var editing by remember { mutableStateOf<NetworkServer?>(null) }
    val focus = remember { FocusTo() }
    // The form's first field. It is as wide as the card, so from a button or a chip the arrows would skip it for what is
    // past it: its middle is further away.
    val first = remember { FocusRequester() }
    if (adding.value) LaunchedEffect(Unit) {
        focus.next = FocusTo.ADD
        adding.value = false
    }
    var focusForm by remember { mutableStateOf(false) }
    if (asked.value != null) LaunchedEffect(Unit) {
        editing = servers.firstOrNull { it.id == asked.value }
        focusForm = editing != null
        asked.value = null
    }
    SettingsSection(stringResource(R.string.network_servers), stringResource(R.string.network_help)) {
        if (servers.isNotEmpty()) SettingList {
            for (server in servers) TvOutlinedButton(onClick = { editing = server }, focus.on(server.id)) { Text(server.name + " · " + server.protocol.label) }
        }
        TvButton(
            onClick = { editing = NetworkServer(Protocol.SMB, "") }, modifier = focus.on(FocusTo.ADD).focusProperties { if (editing != null) down = first }.showItself(adding.value),
            enabled = servers.size < NetworkServer.MAX,
        ) { Text(stringResource(R.string.network_add)) }
        focus.Send()
        val original = editing ?: return@SettingsSection
        key(original.id) {
            val existing = servers.any { it.id == original.id }
            fun close() { editing = null; focus.next = if (existing) original.id else FocusTo.ADD }
            ServerForm(original, first, existing, save = { draft ->
                val now = secrets.networkServers
                secrets.setNetworkServers(if (now.any { it.id == draft.id }) now.map { if (it.id == draft.id) draft else it } else now + draft)
                close()
            }, forgetTrust = {
                secrets.setNetworkServers(secrets.networkServers.map { if (it.id == original.id) it.copy(trusted = null) else it })
                editing = original.copy(trusted = null)
            }, removed = { editing = null; focus.next = FocusTo.ADD }, cancel = ::close)
        }
        if (focusForm) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() }; focusForm = false }
    }
}

/** The folders whose films and series are in the catalog (standard B934). They are added in the Network tab. [onRemoved]: what had the focus is gone. */
@Composable
internal fun NetworkLibrarySection(onRemoved: () -> Unit, explorer: NetworkExplorer? = NetworkExplorer.shared) {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val servers = Playback.secrets.networkServers
    val folders = prefs.networkLibrary.mapNotNull { f -> servers.firstOrNull { it.id == f.at.server }?.let { f to it } }
    if (explorer == null || folders.isEmpty()) return
    val explored = explorer.revision
    fun change(f: LibraryFolder) { prefs.networkLibrary = prefs.networkLibrary.map { if (it.id == f.id) f else it } }
    SettingsSection(stringResource(R.string.network_library_title), stringResource(R.string.network_library_help)) {
        SettingList {
            for ((f, server) in folders) key(f.id) {
                val name = (listOf(server.name) + f.at.path.map { it.text }).joinToString(" / ")
                val exploring = exploringText(f, explorer)
                val result by produceState<ExploreResult?>(null, explored, exploring == null) { value = withContext(Dispatchers.IO) { explorer.result(f.id) } }
                var removing by remember { mutableStateOf(false) }
                var listing by remember { mutableStateOf(false) }
                val said = exploring ?: result?.failure?.let { stringResource(failureText(NetworkFailure(it))) }
                    ?: result?.takeIf { it.atMs > 0 }?.let {
                        val day = dayText(LocalContext.current, it.atMs)
                        val out = countText(R.string.network_library_left_out, it.left) + if (it.unread > 0) " · " + countText(R.string.network_library_unread, it.unread) else ""
                        stringResource(R.string.network_library_result, countText(R.string.collection_titles, it.titles), out, day)
                    }
                SettingRow(name, said) {
                    Chips {
                        SelectChip(stringResource(R.string.network_library_manual), !f.auto, { change(f.copy(auto = false)) })
                        SelectChip(stringResource(R.string.network_library_auto), f.auto, { change(f.copy(auto = true)) })
                        SelectChip(stringResource(R.string.network_library_headers), f.headers, { change(f.copy(headers = !f.headers)) })
                        // One button for both, so that it keeps the focus.
                        ActionChip(stringResource(if (exploring == null) R.string.network_library_explore else R.string.cancel), { if (exploring == null) explorer.explore(f) else explorer.cancel(f) })
                        if (result?.let { it.left + it.unread > 0 } == true) ActionChip(stringResource(R.string.network_library_unmatched), { listing = true })
                        ActionChip(stringResource(R.string.remove), { removing = true })
                    }
                }
                if (listing) LeftOutDialog(f, explorer) { listing = false }
                if (removing) RemoveDialog(stringResource(R.string.network_remove_title, f.at.title(server.name)), stringResource(R.string.network_library_remove_body), onCancel = { removing = false }) { removing = false; explorer.remove(f); onRemoved() }
            }
        }
    }
}

/** The names of the folders that couldn't be read, and of the files that weren't recognised, for the user to rename them on the server. They may be thousands. */
@Composable
private fun LeftOutDialog(folder: LibraryFolder, explorer: NetworkExplorer, onClose: () -> Unit) {
    // More of them as the end comes near.
    val names = remember { mutableStateListOf<String>() }
    val close = remember { FocusRequester() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    AskDialog(onClose, stringResource(R.string.network_library_unmatched), confirm = {
        TvButton(onClose, Modifier.focusRequester(close).onPreviewKeyEvent { e ->
            val step = when (e.key) { Key.DirectionDown -> 1; Key.DirectionUp -> -1; else -> return@onPreviewKeyEvent false }
            if (e.type == KeyEventType.KeyDown) scope.launch { list.animateScrollBy(step * list.layoutInfo.viewportSize.height / 2f) }
            true
        }) { Text(stringResource(R.string.close)) }
    }) {
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { close.requestFocus() } }
        LaunchedEffect(Unit) {
            names += withContext(Dispatchers.IO) { explorer.unread(folder.id) }.mapNotNull { folder.inside(it)?.plus("/") }
            var last = ""
            while (true) {
                val more = withContext(Dispatchers.IO) { explorer.leftOut(folder.id, last) }
                last = more.lastOrNull() ?: break
                names += more.mapNotNull(folder::inside)
                snapshotFlow { list.firstVisibleItemIndex }.first { it > names.size - NetworkTitles.PAGE / 2 }
            }
        }
        LazyColumn(Modifier.fadeCut(list), list, verticalArrangement = Arrangement.spacedBy(Tokens.s1)) { items(names.size) { Text(names[it]) } }
    }
}

/** B910's question about [server], and what follows. */
@Composable
internal fun RemoveServerDialog(server: NetworkServer, onCancel: () -> Unit, onRemoved: () -> Unit) =
    RemoveDialog(stringResource(R.string.network_remove_title, server.name), stringResource(R.string.network_remove_body), onCancel) {
        Playback.secrets.run { setNetworkServers(networkServers.filterNot { it.id == server.id }) }
        onRemoved()
    }

/** Before something of a list in Settings goes, on Cancel (standard B501). */
@Composable
internal fun RemoveDialog(title: String, body: String, onCancel: () -> Unit, onRemove: () -> Unit) {
    val no = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { no.requestFocus() } }
    AskDialog(
        onCancel, title,
        confirm = { TvButton(onRemove) { Text(stringResource(R.string.remove)) } },
        dismiss = { TvOutlinedButton(onCancel, Modifier.focusRequester(no)) { Text(stringResource(R.string.cancel)) } },
    ) { Text(body) }
}

@Composable
private fun ServerForm(original: NetworkServer, first: FocusRequester, existing: Boolean, save: (NetworkServer) -> Unit, forgetTrust: () -> Unit, removed: () -> Unit, cancel: () -> Unit) {
    var name by remember { mutableStateOf(original.name) }
    var protocol by remember { mutableStateOf(original.protocol) }
    var host by remember { mutableStateOf(original.host) }
    var port by remember { mutableStateOf(original.port?.toString().orEmpty()) }
    var path by remember { mutableStateOf(original.path) }
    var user by remember { mutableStateOf(original.user) }
    var password by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf(original.domain) }
    /** Accepted here, while checking. */
    var trusted by remember { mutableStateOf<String?>(null) }
    val typed = NetworkServer(
        id = original.id, name = name.trim().ifEmpty { host.trim() }, protocol = protocol, host = host.trim(), port = if (port.isEmpty()) null else port.toIntOrNull() ?: 0,
        path = path.trim(), user = user.trim(), password = password, domain = if (protocol == Protocol.SMB) domain.trim() else "",
    )
    val unchanged = existing && typed.sameLogin(original)
    val draft = typed.copy(
        password = if (unchanged && password.isEmpty()) original.password else password,
        trusted = trusted ?: original.trusted.takeIf { typed.sameServer(original) },
    )
    val text = KeyboardOptions(autoCorrectEnabled = false)
    TextInput(name, { name = it }, stringResource(R.string.network_name), Modifier.fillMaxWidth().focusRequester(first).showItself(below = Specs.Settings.formInSight))
    Chips(Modifier.fillMaxWidth()) { Protocol.entries.forEach { p -> SelectChip(p.label, protocol == p, { protocol = p }, Modifier.focusProperties { up = first }) } }
    if (protocol == Protocol.FTP) Text(stringResource(R.string.network_ftp_warning), color = Tokens.danger)
    TextInput(host, { host = it }, stringResource(R.string.network_host), Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
    TextInput(
        port, { port = it }, stringResource(R.string.network_port) + if (port.isEmpty()) " · ${protocol.port}" else "",
        Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    TextInput(path, { path = it }, stringResource(R.string.network_path), Modifier.fillMaxWidth(), keyboardOptions = text)
    TextInput(user, { user = it }, stringResource(R.string.network_user), Modifier.fillMaxWidth(), keyboardOptions = text)
    TextInput(
        password, { password = it }, stringResource(if (unchanged) R.string.usenet_keep else R.string.network_password),
        Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = PasswordVisualTransformation(),
    )
    if (protocol == Protocol.SMB) TextInput(domain, { domain = it }, stringResource(R.string.network_domain), Modifier.fillMaxWidth(), keyboardOptions = text)

    val scope = rememberCoroutineScope()
    val withNetwork = rememberLocalNetwork()
    var checking by remember { mutableStateOf<Job?>(null) }
    /** Null: it works. */
    var result by remember { mutableStateOf<Result<Unit>?>(null) }
    var asks by remember { mutableStateOf<UntrustedServer?>(null) }
    fun check(server: NetworkServer) = withNetwork {
        checking?.cancel()
        result = null
        checking = scope.launch {
            // On its own: nothing of it is kept for the tab.
            result = try {
                runInterruptible(Dispatchers.IO) { server.check() }
                Result.success(Unit)
            } catch (e: UntrustedServer) {
                asks = e
                null
            } catch (e: IOException) {
                Result.failure(e)
            }
            checking = null
        }
    }
    var removing by remember { mutableStateOf(false) }
    // Where the focus goes when `network_forget_trust` goes away.
    val checks = remember { FocusRequester() }
    val confirm = remember { FocusRequester() }
    // Down from a field as wide as the card would land on Cancel, the button nearest to its middle.
    Box(Modifier.focusProperties { onEnter = { if (draft.isComplete) confirm.requestFocus() } }.focusGroup()) { Chips {
        TvButton(onClick = { save(draft) }, Modifier.focusRequester(confirm), enabled = draft.isComplete) { Text(stringResource(R.string.save)) }
        TvOutlinedButton(onClick = { check(draft) }, Modifier.focusRequester(checks), enabled = draft.isComplete) { Text(stringResource(R.string.service_check)) }
        TvOutlinedButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
        if (existing && original.trusted != null) TvOutlinedButton(onClick = { result = null; trusted = null; runCatching { checks.requestFocus() }; forgetTrust() }) { Text(stringResource(R.string.network_forget_trust)) }
        if (existing) TvOutlinedButton(onClick = { removing = true }) { Text(stringResource(R.string.remove)) }
    } }
    // What was asked about has changed.
    LaunchedEffect(protocol, host, port, path, user, password, domain) { checking?.cancel(); checking = null; result = null; trusted = null }
    val line = result?.let { r -> r.exceptionOrNull()?.let { stringResource(failureText(it)) } ?: stringResource(R.string.service_ok, draft.name) }
        ?: if (checking != null) stringResource(R.string.service_checking) else null
    if (line != null) Text(line, Modifier.showItself(line), color = if (result?.isFailure == true) Tokens.danger else Tokens.textSecondary)
    asks?.let { a ->
        TrustDialog(a, onAccept = { asks = null; trusted = a.fingerprint; check(draft.copy(trusted = a.fingerprint)) }, onCancel = { asks = null })
    }
    if (removing) RemoveServerDialog(original, onCancel = { removing = false }) { removing = false; removed() }
}
