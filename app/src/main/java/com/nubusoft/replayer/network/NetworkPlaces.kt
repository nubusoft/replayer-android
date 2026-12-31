// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Where the Network tab is, and was in each server, while the app is open (B904). */
class NetworkPlaces {
    class Place(folder: List<FileName> = emptyList()) {
        var folder by mutableStateOf(folder)
            private set
        /** What the remote is on; null for the first. */
        var row: FileName? = null

        /** Straight to a favourite (B914). */
        fun go(to: List<FileName>) { row = null; folder = to }

        fun enter(name: FileName) { row = null; folder = folder + name }

        /** The folder above, on the one just left. False from the starting folder. */
        fun leave(): Boolean {
            row = folder.lastOrNull() ?: return false
            folder = folder.dropLast(1)
            return true
        }
    }

    /** The server whose folder is shown; null for the list of servers. */
    var open by mutableStateOf<String?>(null)
    /** What the list of servers is on: a server's id, or the address of a favourite above them. */
    var last: String? = null
    private val places = HashMap<String, Place>()

    fun of(server: String) = places.getOrPut(server) { Place() }

    /** A file has ended: its folder shows on the next one (B908). */
    fun ended(uri: String, shown: List<ListedFile>) {
        val file = NetworkAddress.parse(uri) ?: return
        val place = places[file.server] ?: return
        if (place.folder == file.folder) place.row = after(file.name, shown)
    }

    companion object {
        val shared = NetworkPlaces()

        /** The file listed after [name], or [name] when it is the last. */
        internal fun after(name: FileName, shown: List<ListedFile>): FileName =
            shown.dropWhile { it.name != name }.drop(1).firstOrNull { it.kind != FileKind.FOLDER }?.name ?: name
    }
}
