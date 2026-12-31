// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.network.Connections
import com.nubusoft.replayer.network.FailureReason
import com.nubusoft.replayer.network.MAX_ENTRIES
import com.nubusoft.replayer.network.MAX_SUBTITLE_BYTES
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkFile
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.SubtitleFile
import com.nubusoft.replayer.network.subtitlesOf
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException

/** What stands for the URL of a file of the user's servers, whose real place no player nor its log is told. */
const val NETWORK_URL = "net:video"

/** The file at [uri] (F133) and the subtitles beside it (B907). Its folder is read first, so what is wrong is known at once. Blocking. */
fun networkLink(uri: String, servers: List<NetworkServer>, connections: Connections = Connections.shared): ResolvedLink {
    val address = NetworkAddress.parse(uri)
    val server = servers.firstOrNull { it.id == address?.server }
    if (address == null || server == null) throw NetworkFailure(FailureReason.PATH)
    val entries = connections.list(server, address.folder)
    val entry = entries.firstOrNull { it.name == address.name }
    // One past the most that is read of a folder may still be there: playing it will tell.
    if (entry == null && entries.size <= MAX_ENTRIES) throw NetworkFailure(FailureReason.PATH)
    if (entry != null) FileFactsStore.listed(uri, entry.size, entry.changed, opened = true)
    return ResolvedLink(
        NETWORK_URL, address.name.text, server.name, network = NetworkFile(server, address.path, connections, entry?.changed),
        beside = subtitlesOf(address.name, entries).mapIndexed { i, s -> BesideSubtitle(com.nubusoft.replayer.data.BESIDE + i, s, NetworkFile(server, address.folder + s.name, connections)) },
    )
}

/** A subtitle file beside the video. [id]: its track's in both engines, never one of the video's own, which are numbers. */
class BesideSubtitle(val id: String, val file: SubtitleFile, private val source: NetworkFile) {
    val uri: Uri = Uri.parse("net:$id")

    /** Of one whose name doesn't tell its language. */
    val label = file.name.text.takeIf { file.language == null }

    val mime = when (file.ending) { "ass", "ssa" -> MimeTypes.TEXT_SSA; "vtt" -> MimeTypes.TEXT_VTT; else -> MimeTypes.APPLICATION_SUBRIP }

    /** The whole file, small as it is. One that can't be read is an empty one: the film goes on without it. Blocking. */
    @OptIn(UnstableApi::class)
    fun bytes(): ByteArray {
        val read = try {
            val out = ByteArrayOutputStream()
            source.open(0, null).use { stretch ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = stretch.read(buffer, 0, buffer.size)
                    if (n <= 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_SUBTITLE_BYTES) return EMPTY.getValue(mime)
                }
            }
            out.toByteArray()
        } catch (_: IOException) {
            ByteArray(0)
        }
        // Without its header Media3 stops the film.
        val broken = read.isEmpty() || mime == MimeTypes.TEXT_VTT && !String(read, 0, minOf(read.size, 16)).removePrefix("\uFEFF").startsWith("WEBVTT")
        return if (broken) EMPTY.getValue(mime) else read
    }

    @UnstableApi
    fun source(): DataSource.Factory = DataSource.Factory { ByteArrayDataSource { bytes() } }

    /** The same for MPV, whose FFmpeg follows fewer of an SRT's marks than the app does (standard B647): already clean, as ExoPlayer's parser is given it. */
    @UnstableApi
    fun cleanSource(): DataSource.Factory = DataSource.Factory { ByteArrayDataSource { bytes().let { if (mime == MimeTypes.APPLICATION_SUBRIP) cleanSrt(it).plus('\n'.code.toByte()) else it } } }

    private companion object {
        val EMPTY = mapOf(
            MimeTypes.APPLICATION_SUBRIP to "\n".toByteArray(), MimeTypes.TEXT_VTT to "WEBVTT\n\n".toByteArray(), MimeTypes.TEXT_SSA to "[Script Info]\n".toByteArray(),
        )
    }
}

/** [item] with its subtitles beside, for Media3 to offer them as its tracks. Each is read only once it is picked. */
@UnstableApi
internal fun MediaItem.with(beside: List<BesideSubtitle>): MediaItem = buildUpon().setSubtitleConfigurations(beside.map { s ->
    MediaItem.SubtitleConfiguration.Builder(s.uri).setId(s.id).setMimeType(s.mime).setLanguage(s.file.language).setLabel(s.label)
        .setSelectionFlags(if (s.file.forced) C.SELECTION_FLAG_FORCED else 0)
        .setRoleFlags(if (s.file.hearing) C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND else 0).build()
}).build()

/** Reads [video], or the subtitle of [beside] that is asked for. */
@UnstableApi
internal class BesideDataSource(private val video: DataSource.Factory, private val beside: List<BesideSubtitle>) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var open: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) { listeners += transferListener }

    override fun open(dataSpec: DataSpec): Long {
        val source = (beside.firstOrNull { it.uri == dataSpec.uri }?.source() ?: video).createDataSource()
        listeners.forEach(source::addTransferListener)
        open = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = open!!.read(buffer, offset, length)
    override fun getUri(): Uri? = open?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = open?.responseHeaders.orEmpty()
    override fun close() { open?.close(); open = null }
}

/** Media3 names a track of several sources with the source's place before its own id; what is saved is its own. */
internal fun ownTrackId(id: String): String = id.replaceFirst(PLACE, "")
private val PLACE = Regex("^\\d+:")

/** The picture an audio file carries (B906), whichever engine plays it. */
@OptIn(UnstableApi::class)
internal suspend fun coverOf(context: Context, link: ResolvedLink): ByteArray? = try {
    val file = link.network ?: return null
    // On its own: a failure of this is none of the player's.
    val found = tracks(context.applicationContext, link.copy(network = NetworkFile(file.server, file.path))).groups
        .flatMap { g -> (0 until g.length).mapNotNull { g.getTrackFormat(it).metadata } }
    MediaMetadata.Builder().populateFromMetadata(found).build().artworkData
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
