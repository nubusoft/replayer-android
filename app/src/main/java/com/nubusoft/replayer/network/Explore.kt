// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import com.nubusoft.replayer.net.checkInterrupted
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

/** A folder whose films and series are part of the catalog (F139). [auto]: explored whenever the catalog updates; [headers]: reading each new file. */
data class LibraryFolder(val at: NetworkAddress, val auto: Boolean = false, val headers: Boolean = false, val id: String = UUID.randomUUID().toString()) {
    /** A file of it by its place inside, for people. */
    fun inside(uri: String) = NetworkAddress.parse(uri)?.path?.drop(at.path.size)?.joinToString(" / ") { it.text }
}

/** A folder as F139 writes it, in the settings and for the phone page. */
fun NetworkAddress.toJson(): JSONObject = JSONObject().put("server", server).put("path", parts)
fun LibraryFolder.toJson(): JSONObject = JSONObject().put("id", id).put("server", at.server).put("path", at.parts).put("mode", if (auto) "catalog" else "manual").put("headers", headers)
/** An empty path, which no file has, is the server's starting folder. */
fun folderOf(o: JSONObject): NetworkAddress? {
    val server = o.opt("server") as? String ?: return null
    val path = o.opt("path") as? String ?: return null
    return if (path.isEmpty()) NetworkAddress(server, emptyList()).takeIf { server.isNotEmpty() && '/' !in server } else NetworkAddress.parse(NetworkAddress.prefix(server) + path)
}

/** A file found while exploring, by its place below the server's starting folder. */
class Explored(val path: List<FileName>, val size: Long?, val changed: Long? = null)

/** A folder on the way to another. [seal]: what it holds, once it is known. */
private class Place(val path: List<FileName>, val above: Place?) { var seal = "" }

/** So often may a folder be inside one that looks the same when nothing it holds has a size or a date to tell by. */
private const val ALIKE = 3

/**
 * Gives [onFiles] the files of [start] and of each folder inside it, a folder at a time, by their names alone (B915): only the folder
 * being read and those still to read are in memory. A folder inside that can't be read is told to [onUnread], with why, and the rest goes on
 * (B934); unless it is the server that has gone, and then it ends, so that nothing is taken out (B918): when the folder itself
 * may not be what failed, [start] is asked for again, and has to answer. A link back to a folder above isn't gone into again: servers follow
 * their links without saying so, and it is known by holding just the same as one above it. Blocking, and interrupted it stops.
 */
fun explore(start: List<FileName>, list: (List<FileName>) -> List<ServerEntry>, onUnread: (List<FileName>, FailureReason) -> Unit = { _, _ -> }, onFiles: (List<Explored>) -> Unit) {
    val left = arrayListOf(Place(start, null))
    while (left.isNotEmpty()) {
        checkInterrupted()
        val at = left.removeAt(left.lastIndex)
        val entries = try {
            list(at.path)
        } catch (e: NetworkFailure) {
            if (at.above == null) throw e
            if (e.reason !in setOf(FailureReason.PATH, FailureReason.DENIED, FailureReason.TOO_LARGE)) list(start)
            onUnread(at.path, e.reason)
            continue
        }
        at.seal = sealOf(entries)
        val alike = generateSequence(at.above) { it.above }.count { it.seal == at.seal }
        if (alike >= if (entries.any { it.size != null || it.changed != null }) 1 else ALIKE) continue
        val inside = entries.mapNotNull(::listed)
        onFiles(inside.filter { it.kind != FileKind.FOLDER }.map { Explored(at.path + it.name, it.size, it.changed) })
        inside.filter { it.kind == FileKind.FOLDER }.asReversed().mapTo(left) { Place(at.path + it.name, at) }
    }
}

private fun sealOf(entries: List<ServerEntry>): String {
    val sha = MessageDigest.getInstance("SHA-256")
    for (line in entries.map { "${it.folder}|${it.size}|${it.changed}|${it.name.text}\u0000" }.sorted()) sha.update(line.toByteArray())
    return Base64.getEncoder().encodeToString(sha.digest())
}
