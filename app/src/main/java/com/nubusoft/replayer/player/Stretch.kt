// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.io.InterruptedIOException

/**
 * Reads a file as the player will when it starts at [fromUs]: header, index and [lengthUs] from there. Nothing is done with it:
 * reading is what keeps it ([Keeping]). Blocking; interrupting the thread stops it. [enough]: asked at each read.
 */
@OptIn(UnstableApi::class)
internal fun readStretch(url: String, source: DataSource, fromUs: Long, lengthUs: Long, enough: () -> Boolean = { false }) =
    Stretch(url, source, fromUs, lengthUs, enough).run()

@OptIn(UnstableApi::class)
private class Stretch(url: String, private val source: DataSource, private val fromUs: Long, private val lengthUs: Long, private val enough: () -> Boolean) : ExtractorOutput {
    private val uri = url.toUri()
    private var index: SeekMap? = null
    /** Only the picture's tells the time, if there is one: subtitles and sound can be written ahead of it. */
    private var hasVideo = false
    private var sampleUs = Long.MIN_VALUE
    private var stop = false

    fun run() {
        try {
            var input = open(0)
            val extractor = defaultExtractors().createExtractors().firstOrNull { sniffs(it, input) } ?: return
            extractor.init(this)
            val seek = PositionHolder()
            var moved = fromUs <= 0
            while (!stop) {
                when (extractor.read(input, seek)) {
                    Extractor.RESULT_END_OF_INPUT -> return
                    Extractor.RESULT_SEEK -> { source.close(); input = open(seek.position) }
                    else -> {
                        val map = index
                        if (!moved && map != null) {
                            moved = true
                            if (map.isSeekable) {
                                val at = map.getSeekPoints(fromUs).first
                                source.close()
                                extractor.seek(at.position, at.timeUs)
                                sampleUs = Long.MIN_VALUE
                                input = open(at.position)
                            }
                        }
                        if (moved && sampleUs >= fromUs + lengthUs) return
                    }
                }
            }
        } catch (_: EOFException) {
            // Its end is missing, or it was reached.
        } finally {
            source.close()
        }
    }

    private fun open(position: Long): ExtractorInput {
        val length = source.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
        val reader = DataReader { buffer, offset, size ->
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            if (enough()) { stop = true; C.RESULT_END_OF_INPUT } else source.read(buffer, offset, size)
        }
        return DefaultExtractorInput(reader, position, if (length == C.LENGTH_UNSET.toLong()) length else position + length)
    }

    private fun sniffs(e: Extractor, input: ExtractorInput): Boolean = try {
        e.sniff(input)
    } catch (_: EOFException) {
        false
    } finally {
        input.resetPeekPosition()
    }

    override fun track(id: Int, type: Int): TrackOutput {
        val video = type == C.TRACK_TYPE_VIDEO
        if (video) hasVideo = true
        return object : TrackOutput by DiscardingTrackOutput() {
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                if (video || !hasVideo) sampleUs = maxOf(sampleUs, timeUs)
            }
        }
    }

    override fun endTracks() {}
    override fun seekMap(seekMap: SeekMap) { index = seekMap }
}
