// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.LibraryAddCheck
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.network.Connections
import com.nubusoft.replayer.network.FailureReason
import com.nubusoft.replayer.network.FileKind
import com.nubusoft.replayer.network.FileName
import com.nubusoft.replayer.network.FileTitle
import com.nubusoft.replayer.network.LibraryFolder
import com.nubusoft.replayer.network.ListedFile
import com.nubusoft.replayer.network.Listing
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkPlaces
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.UntrustedServer
import com.nubusoft.replayer.network.listing
import com.nubusoft.replayer.network.titleOf
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.player.PlayRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException

/** What the Network tab says of a failure (standard F134): never what the server or the system said. */
@StringRes
fun failureText(e: Throwable): Int = when ((e as? NetworkFailure)?.reason) {
    FailureReason.UNREACHABLE -> R.string.network_error_unreachable
    FailureReason.SIGNIN -> R.string.network_error_signin
    FailureReason.PATH -> R.string.network_error_path
    FailureReason.DENIED -> R.string.network_error_denied
    FailureReason.CHANGED -> R.string.network_error_changed
    FailureReason.NFS_PORT -> R.string.network_error_nfs_port
    FailureReason.PROTOCOL -> R.string.network_error_protocol
    FailureReason.TOO_LARGE -> R.string.network_error_too_large
    FailureReason.OTHER, null -> R.string.network_error_other
}

/** A server nobody has accepted yet (standard B912). */
@Composable
fun TrustDialog(server: UntrustedServer, onAccept: () -> Unit, onCancel: () -> Unit) {
    val no = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { no.requestFocus() } }
    AskDialog(
        onCancel, stringResource(R.string.network_trust_title),
        confirm = { TvButton(onAccept) { Text(stringResource(R.string.network_trust_accept)) } },
        dismiss = { TvOutlinedButton(onCancel, Modifier.focusRequester(no)) { Text(stringResource(R.string.cancel)) } },
    ) { Text(server.kind + "\n" + server.shown, fontFamily = FontFamily.Monospace) }
}

fun iconOf(kind: FileKind): ImageVector = when (kind) {
    FileKind.FOLDER -> Icons.Rounded.Folder
    FileKind.VIDEO -> Icons.Rounded.Movie
    FileKind.AUDIO -> Icons.Rounded.MusicNote
}

/** A file of a server, to play it (standard B906): of no title, it goes by its address. */
fun playRequest(server: String, path: List<FileName>, title: FileTitle? = null): PlayRequest {
    val uri = NetworkAddress(server, path).toString()
    // One of the catalog's is that title's, wherever it is opened from (standard B917).
    if (title != null) return PlayRequest(title.card, uri, title.season, title.episode)
    return PlayRequest(TitleCard(0, 0, MediaType.MOVIE, titleOf(path.last().text), year = null, posterPath = null, backdropPath = null, rating = null, best = Quality.UNKNOWN, hasHdr = false), uri)
}

/** What the open folder lists, and where the remote is in it: for [App], when a file ends. */
class NetworkList {
    val focus = FocusRestore()
    var files: List<ListedFile> = emptyList()

    /** [uri] has ended: its folder shows on the next file (standard B908). */
    fun ended(uri: String, places: NetworkPlaces = NetworkPlaces.shared) {
        places.ended(uri, files)
        val row = places.open?.let { places.of(it).row }
        files.indexOfFirst { it.name == row }.takeIf { it >= 0 }?.let { focus.restoreTo = it }
    }
}

/**
 * The Network tab (standard B900 to B919): the servers, and the folders of the open one. [opened]: it is the tab on screen.
 * [onBar]: Back belongs to the bar. [overArt]: Home's picture is behind it (B200).
 */
@Composable
fun NetworkScreen(
    nav: Navigator, opened: Boolean, onBar: Boolean, list: NetworkList, onAdd: () -> Unit, onEdit: (server: String) -> Unit = {},
    places: NetworkPlaces = NetworkPlaces.shared, connections: Connections = Connections.shared,
    titles: NetworkTitles? = NetworkTitles.shared, explorer: NetworkExplorer? = NetworkExplorer.shared, overArt: Boolean = false,
) {
    val servers = Playback.secrets.networkServers
    val server = servers.firstOrNull { it.id == places.open }
    val hold = remember { FocusHold() }
    val edge = Specs.Poster.edge()
    Box(Modifier.fillMaxSize().padding(horizontal = edge)) {
        Box(Modifier.size(Tokens.hairline).focusRequester(hold.requester).onFocusChanged { hold.focused = it.isFocused }.focusProperties { canFocus = hold.on }.focusable())
        if (server != null) key(server.id) {
            val place = places.of(server.id)
            val up = { hold.take(); if (!place.leave()) places.open = null }
            BackHandler(enabled = opened && LocalScreenShown.current && !onBar) { up() }
            FolderPage(server, place, opened, hold, list, connections, titles, explorer, overArt, onUp = up) { file, title ->
                if (file.kind == FileKind.FOLDER) { hold.take(); place.enter(file.name) }
                else nav.open(Route.Play(playRequest(server.id, place.folder + file.name, title)))
            }
        }
        else if (servers.isEmpty()) NoServers(onAdd, overArt)
        else ServerList(servers, places, hold, explorer, overArt, onEdit)
    }
}

/** What can be done with a folder (standard B913) from a long OK on its row; on the one it has among the favourites, only leaving them ([explorer] null). */
@Composable
private fun FolderMenu(folder: NetworkAddress, explorer: NetworkExplorer?, onFavourite: () -> Unit = {}, onClose: () -> Unit) {
    val prefs = LocalPrefs.current
    val favourites = prefs.networkFavourites
    RowMenu(folder.title(Playback.secrets.networkServers.firstOrNull { it.id == folder.server }?.name.orEmpty()), onClose) {
        val added = folder in favourites
        Choice(if (added) R.string.network_favourite_remove else R.string.network_favourite_add, if (added) Icons.Rounded.StarBorder else Icons.Rounded.Star) {
            onFavourite()
            prefs.networkFavourites = if (added) favourites - folder else favourites + folder
            onClose()
        }
        if (explorer != null) LibraryChoice(folder, explorer, onClose)
    }
}

/** The same for a server's row: its starting folder in the catalog, and the server itself. */
@Composable
private fun ServerMenu(server: NetworkServer, explorer: NetworkExplorer?, onEdit: () -> Unit, onRemove: () -> Unit, onClose: () -> Unit) = RowMenu(server.name, onClose) {
    if (explorer != null) LibraryChoice(NetworkAddress(server.id, emptyList()), explorer, onClose)
    Choice(R.string.edit, Icons.Rounded.Edit) { onClose(); onEdit() }
    Choice(R.string.remove, Icons.Rounded.Delete) { onClose(); onRemove() }
}

@Composable
private fun RowMenu(title: String, onClose: () -> Unit, choices: @Composable () -> Unit) {
    val cancel = remember { FocusRequester() }
    AskDialog(onClose, title, titleLines = 2, confirm = { TvTextButton(onClose, Modifier.focusRequester(cancel)) { Text(stringResource(R.string.cancel)) } }) {
        // Here and not outside: the dialog's window gives the focus to its first button as it opens, and this comes after.
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { cancel.requestFocus() } }
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) { choices() }
    }
}

@Composable
private fun LibraryChoice(folder: NetworkAddress, explorer: NetworkExplorer, onClose: () -> Unit) {
    val prefs = LocalPrefs.current
    val library = prefs.networkLibrary
    val here = library.firstOrNull { it.at == folder }
    var needsKey by remember { mutableStateOf(false) }
    if (here != null) Choice(R.string.network_library_remove, Icons.Rounded.LibraryAddCheck) { explorer.remove(here); onClose() }
    else Choice(R.string.network_library_add, Icons.Rounded.LibraryAdd) {
        if (!Playback.secrets.hasTmdbKey()) needsKey = true
        else {
            val new = LibraryFolder(folder)
            prefs.networkLibrary = library + new
            explorer.explore(new)
            onClose()
        }
    }
    if (needsKey) Text(stringResource(R.string.network_library_needs_tmdb), color = Tokens.danger)
}

/** That a folder is being explored, and how far it is (standard B919). Null: it isn't. */
@Composable
internal fun exploringText(folder: LibraryFolder?, explorer: NetworkExplorer?): String? =
    explorer?.seen?.get(folder?.id ?: return null)?.let { countText(R.string.network_library_exploring, it) }

@Composable
private fun Choice(text: Int, icon: ImageVector, onClick: () -> Unit) = TvTextButton(onClick, Modifier.fillMaxWidth()) {
    Icon(icon, null, Modifier.padding(end = Tokens.s1))
    Text(stringResource(text))
    Spacer(Modifier.weight(1f))
}

@Composable
private fun NoServers(onAdd: () -> Unit, overArt: Boolean) {
    val add = remember { FocusRequester() }
    Box(
        // The rail is centred, so its Right would only find a button level with it.
        Modifier.fillMaxSize().padding(horizontal = Tokens.s4).focusProperties { onEnter = { add.requestFocus() } }.focusGroup(),
        Alignment.Center,
    ) {
        Column(if (overArt) Modifier.artBox() else Modifier, Arrangement.spacedBy(Tokens.s3), Alignment.CenterHorizontally) {
            Text(stringResource(R.string.network_empty), color = Tokens.textMuted, textAlign = TextAlign.Center)
            TvButton(onAdd, Modifier.focusRequester(add)) { Text(stringResource(R.string.network_add)) }
        }
    }
}

@Composable
private fun ServerList(servers: List<NetworkServer>, places: NetworkPlaces, hold: FocusHold, explorer: NetworkExplorer?, overArt: Boolean, onEdit: (String) -> Unit) {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val library = prefs.networkLibrary
    val favourites = prefs.networkFavourites.mapNotNull { f -> servers.firstOrNull { it.id == f.server }?.let { f to it } }
    val withNetwork = rememberLocalNetwork()
    // Asked for on the first connection and not before. A server out in the internet answers without it.
    val open = { id: String -> withNetwork { hold.take(); places.open = id } }
    var menu by remember { mutableStateOf<NetworkAddress?>(null) }
    val rows = favourites.map { it.first.toString() } + servers.map { it.id }
    menu?.let { f ->
        FolderMenu(f, null, onFavourite = {
            // Its row goes, and with it the focus: the one that takes its place gets it.
            hold.take()
            rows.indexOf(f.toString()).let { places.last = rows.getOrNull(it + 1) }
        }) { menu = null }
    }
    var held by remember { mutableStateOf<NetworkServer?>(null) }
    var removing by remember { mutableStateOf<NetworkServer?>(null) }
    held?.let { s -> ServerMenu(s, explorer, onEdit = { onEdit(s.id) }, onRemove = { removing = s }) { held = null } }
    removing?.let { s ->
        RemoveServerDialog(s, onCancel = { removing = null }) {
            // As above.
            hold.take()
            rows.indexOf(s.id).let { places.last = rows.getOrNull(it + 1) ?: rows.getOrNull(it - 1) }
            removing = null
        }
    }
    val focus = remember(rows) { FocusRestore().also { f -> f.last = rows.indexOf(places.last).coerceAtLeast(0) } }
    Rows(focus, rows.size, hold, overArt, Modifier.listFoot(overArt).listPanel(overArt)) {
        if (favourites.isNotEmpty()) item { Text(stringResource(R.string.network_favourites), Modifier.padding(horizontal = Tokens.s2, vertical = Tokens.s1), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        items(favourites.size, key = { rows[it] }) { i ->
            val (f, s) = favourites[i]
            NetworkRow(Icons.Rounded.Star, focus, i, { places.last = rows[i] }, { places.of(s.id).go(f.path); open(s.id) }, onLong = { menu = f }) { control ->
                Name(f.title(s.name), control)
                Label(exploringText(library.firstOrNull { it.at == f }, explorer) ?: s.name, control.content(Tokens.textSecondary), MaterialTheme.typography.bodyMedium)
            }
        }
        if (favourites.isNotEmpty()) item { Spacer(Modifier.height(Tokens.s3)) }
        items(servers.size, key = { servers[it].id }) { n ->
            val s = servers[n]
            NetworkRow(Icons.Rounded.Dns, focus, favourites.size + n, { places.last = s.id }, { open(s.id) }, onLong = { held = s }) { control ->
                Name(s.name, control)
                Label(exploringText(library.firstOrNull { it.at.server == s.id && it.at.path.isEmpty() }, explorer) ?: "${s.protocol.label} · ${s.host}", control.content(Tokens.textSecondary), MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun FolderPage(
    server: NetworkServer, place: NetworkPlaces.Place, opened: Boolean, hold: FocusHold, list: NetworkList, connections: Connections,
    titles: NetworkTitles?, explorer: NetworkExplorer?, overArt: Boolean, onUp: () -> Unit, onOpen: (ListedFile, FileTitle?) -> Unit,
) {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val folder = place.folder
    var attempt by remember { mutableStateOf(0) }
    var read by remember(server, folder, attempt) { mutableStateOf<Result<Listing>?>(null) }
    var asks by remember(server, folder, attempt) { mutableStateOf<UntrustedServer?>(null) }
    var waking by remember(server, folder, attempt) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(server, folder, attempt, opened) {
        if (!opened) return@LaunchedEffect
        // Leaving the folder, the tab or the app ends it, and coming back asks again (F136).
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (read != null || asks != null) return@repeatOnLifecycle
            waking = false
            val found = try {
                val entries = connections.listOnScreen(server, folder) { waking = it }
                Result.success(runInterruptible(Dispatchers.IO) { listing(entries).also { l -> for (f in l.files) FileFactsStore.listed(NetworkAddress(server.id, folder + f.name).toString(), f.size, f.changed) } })
            } catch (e: UntrustedServer) {
                ensureActive()
                asks = e
                return@repeatOnLifecycle
            } catch (e: IOException) {
                // What was left fails too, as its connection is closed.
                ensureActive()
                Result.failure(e)
            }
            found.getOrNull()?.files.orEmpty().let { files ->
                list.files = files
                list.focus.last = files.indexOfFirst { it.name == place.row }.coerceAtLeast(0)
            }
            read = found
        }
    }
    val library = prefs.networkLibrary
    // What title each file is of: exploring may end with the folder on screen.
    val explored = titles?.revision?.intValue
    val known by produceState(emptyMap<String, FileTitle>(), folder, explored) {
        value = withContext(Dispatchers.IO) { titles?.inFolder(server.id, folder).orEmpty() }
    }
    asks?.let { a ->
        // Accepted, the server is another one, which is asked again.
        TrustDialog(a, onAccept = { asks = null; Playback.secrets.trust(server, a.fingerprint) }, onCancel = { asks = null; while (place.leave()) Unit; onUp() })
    }
    var menu by remember { mutableStateOf<NetworkAddress?>(null) }
    menu?.let { FolderMenu(it, explorer) { menu = null } }
    val listing = read?.getOrNull()?.files?.isNotEmpty() == true
    Column(if (listing) Modifier.listFoot(overArt).listPanel(overArt) else Modifier.fillMaxSize()) {
        Text(
            (listOf(server.name) + folder.map { it.text }).joinToString(" / "), Modifier.fillMaxWidth().then(if (listing) Modifier else Modifier.listPanel(overArt)).padding(horizontal = Tokens.s2).padding(bottom = Tokens.s1),
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.StartEllipsis,
        )
        val now = read
        val files = now?.getOrNull()?.files
        when {
            now == null -> { SideEffect { hold.on = true }; LoadingView(stringResource(if (waking) R.string.network_waking else R.string.network_connecting)) }
            files == null -> {
                ErrorView(stringResource(R.string.network_failed), stringResource(failureText(now.exceptionOrNull()!!)), autofocus = remember { hold.focused }, boxed = overArt) { hold.take(); attempt++ }
                LaunchedEffect(Unit) { withFrameNanos { }; hold.on = false }
            }
            files.isEmpty() -> { SideEffect { hold.on = true }; EmptyView(stringResource(R.string.network_folder_empty), boxed = overArt) }
            else -> key(folder) {
                Rows(list.focus, files.size, hold, overArt) {
                    items(files.size, key = { files[it].name.bytes().joinToString("") { b -> "%02x".format(b) } }) { i ->
                        val at = NetworkAddress(server.id, folder + files[i].name)
                        val folderHere = files[i].kind == FileKind.FOLDER
                        val title = known[at.toString()]
                        FileRow(
                            files[i], playRequest(server.id, at.path, title).key, list.focus, i, { place.row = files[i].name }, if (folderHere) ({ menu = at }) else null,
                            exploringText(library.firstOrNull { folderHere && it.at == at }, explorer),
                        ) { onOpen(files[i], title) }
                    }
                    if (now.getOrThrow().more) item { Text(stringResource(R.string.network_more), Modifier.padding(Tokens.s2), color = Tokens.textMuted) }
                }
            }
        }
    }
}

/**
 * Keeps the focus while a folder is read, or in an empty one: what was pressed goes away with its page, and the bar would get it.
 * What comes next takes it only if it is still here.
 */
private class FocusHold {
    val requester = FocusRequester()
    var on by mutableStateOf(false)
    var focused = false
    fun take() { on = true; runCatching { requester.requestFocus() } }
}

/** A panel ends above what a TV may cut off, where the rows alone run on to the screen's edge. */
@Composable
private fun Modifier.listFoot(overArt: Boolean) = if (overArt) padding(bottom = LocalBottomInset.current + Tokens.overscanV) else this

@Composable
private fun Rows(focus: FocusRestore, count: Int, hold: FocusHold, overArt: Boolean, modifier: Modifier = Modifier, rows: LazyListScope.() -> Unit) {
    // A row above it in sight, so that it doesn't look like the first.
    val state = rememberLazyListState((focus.last - 1).coerceAtLeast(0))
    val back = LocalScreenShown.current
    LaunchedEffect(back) {
        val to = focus.restoreTo.coerceAtMost(count - 1)
        if (back && to >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == to }) state.scrollToItem((to - 1).coerceAtLeast(0))
    }
    // What is over the first one has no focus to bring it into sight.
    LaunchedEffect(focus.last) { if (focus.last == 0) state.animateScrollToItem(0) }
    rememberFocusRestore(focus)
    LaunchedEffect(focus) {
        withFrameNanos { }
        if (hold.focused) runCatching { focus.requester.requestFocus() }
        hold.on = false
    }
    LazyColumn(
        modifier.then(if (overArt) Modifier.fillMaxWidth() else Modifier.fillMaxSize()).focusProperties { onEnter = { runCatching { focus.requester.requestFocus() } } }.focusGroup().fadeCut(state), state,
        contentPadding = if (overArt) PaddingValues() else PaddingValues(bottom = LocalBottomInset.current + if (isPhone()) 0.dp else Tokens.overscanV), content = rows,
    )
}

@Composable
private fun NetworkRow(icon: ImageVector, focus: FocusRestore, i: Int, onFocused: () -> Unit, onClick: () -> Unit, onLong: (() -> Unit)? = null, content: @Composable RowScope.(Control) -> Unit) {
    val control = rememberControl()
    if (control.focused && onLong != null) LongOk(onLong)
    Row(
        Modifier.fillMaxWidth().heightIn(min = Specs.Network.row)
            .onFocusChanged { if (it.isFocused && focus.restoreTo < 0) { focus.focused(i); onFocused() } }
            .then(focus.requesterFor(i)?.let { Modifier.focusRequester(it) } ?: Modifier)
            .then(control.look(Tokens.shapePill)).combinedClickable(control.source, null, onLongClick = onLong) { focus.last = i; onFocused(); onClick() }.padding(horizontal = Tokens.s2),
        Arrangement.spacedBy(Tokens.sMid), Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(Specs.Network.icon), control.content(Tokens.textSecondary))
        content(control)
    }
}

@Composable
private fun RowScope.Name(name: String, control: Control) = Text(
    name, Modifier.weight(1f), control.content(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
)

@Composable
private fun FileRow(file: ListedFile, key: String, focus: FocusRestore, i: Int, onFocused: () -> Unit, onLong: (() -> Unit)?, note: String?, onClick: () -> Unit) {
    val library = LocalLibrary.current
    @Suppress("UNUSED_VARIABLE") val rev = library.revision.intValue
    NetworkRow(iconOf(file.kind), focus, i, onFocused, onClick, onLong) { control ->
        Column(Modifier.weight(1f), Arrangement.spacedBy(Tokens.sHalf)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Tokens.s1), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    file.name.text, Modifier.weight(1f, fill = false), control.content(),
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (file.kind != FileKind.FOLDER && library.isWatched(key)) Icon(Icons.Rounded.Check, stringResource(R.string.watched), Modifier.size(Specs.Chip.icon), control.content(Tokens.accentText))
            }
            if (file.kind != FileKind.FOLDER) library.resumePoint(key)?.fraction?.let { ProgressLine(it) }
        }
        if (note != null) Label(note, control.content(Tokens.textSecondary), MaterialTheme.typography.bodyMedium)
        if (file.size != null && file.size > 0) Label(diskAmount(file.size), control.content(Tokens.textSecondary), MaterialTheme.typography.bodyMedium)
    }
}
