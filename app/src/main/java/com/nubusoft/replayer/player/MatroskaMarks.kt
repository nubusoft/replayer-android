// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.mkv.EbmlProcessor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor

/**
 * What an MKV's header marks a track as (standard B639): a commentary, a described picture, or for the hard of hearing. Media3
 * reads the forced mark (FlagForced, 0x55AA) and skips these. MPV reads them all by itself.
 * With them goes its place ([FromFile]), which counts the tracks that Media3 leaves out because it doesn't know their codec.
 */
@UnstableApi
private class MatroskaMarks {
    private var roles = 0
    private var type = 0L
    /** How many of each type there have been. */
    private val places = HashMap<Long, Int>()

    fun type(id: Int): Int? = if (id == COMMENTARY || id == VISUAL_IMPAIRED || id == HEARING_IMPAIRED) EbmlProcessor.ELEMENT_TYPE_UNSIGNED_INT else null

    fun start(id: Int) {
        if (id == TRACKS) places.clear()
        if (id == TRACK_ENTRY) { roles = 0; type = 0 }
    }

    fun read(id: Int, value: Long) {
        if (id == TRACK_TYPE) type = value
        if (value == 1L) when (id) {
            COMMENTARY -> roles = roles or C.ROLE_FLAG_COMMENTARY
            VISUAL_IMPAIRED -> roles = roles or C.ROLE_FLAG_DESCRIBES_VIDEO
            HEARING_IMPAIRED -> roles = roles or C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND
        }
    }

    /** Its entry is over: [format] with what was read of it; null, as it is, if Media3 doesn't know its codec. */
    fun end(format: Format?): Format? {
        val place = places.merge(type, 1, Int::plus)
        return format?.buildUpon()?.setRoleFlags(format.roleFlags or roles)?.setCustomData(FromFile(place))?.build()
    }

    companion object {
        // Element ids: matroska.org/technical/elements.html.
        const val TRACK_ENTRY = 0xAE
        private const val TRACKS = 0x1654AE6B
        private const val TRACK_TYPE = 0x83
        private const val HEARING_IMPAIRED = 0x55AB
        private const val VISUAL_IMPAIRED = 0x55AC
        private const val COMMENTARY = 0x55AF
    }
}

/** Media3's MKV extraction, with the marks of [MatroskaMarks]. */
@UnstableApi
internal class MarkedMatroskaExtractor(parsers: SubtitleParser.Factory) : MatroskaExtractor(parsers, 0) {
    private val marks = MatroskaMarks()

    override fun getElementType(id: Int) = marks.type(id) ?: super.getElementType(id)
    override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) { marks.start(id); super.startMasterElement(id, contentPosition, contentSize) }
    override fun integerElement(id: Int, value: Long) { marks.read(id, value); super.integerElement(id, value) }

    // The track has its format once its entry ends, and gives it out later.
    override fun endMasterElement(id: Int) {
        val track = if (id == MatroskaMarks.TRACK_ENTRY) getCurrentTrack(id) else null
        super.endMasterElement(id)
        if (track != null) marks.end(track.format)?.let { track.format = it }
    }
}

/** The same over ass-media's. */
@UnstableApi
internal class MarkedAssMatroskaExtractor(parsers: SubtitleParser.Factory, handler: AssHandler) : AssMatroskaExtractor(parsers, handler, 0) {
    private val marks = MatroskaMarks()

    override fun getElementType(id: Int) = marks.type(id) ?: super.getElementType(id)
    override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) { marks.start(id); super.startMasterElement(id, contentPosition, contentSize) }
    override fun integerElement(id: Int, value: Long) { marks.read(id, value); super.integerElement(id, value) }

    override fun endMasterElement(id: Int) {
        val track = if (id == MatroskaMarks.TRACK_ENTRY) getCurrentTrack(id) else null
        super.endMasterElement(id)
        if (track != null) marks.end(track.format)?.let { track.format = it }
    }
}
