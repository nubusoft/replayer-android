// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.EOFException

/** On an MKV of 1000 s, a cluster each 5 s, whose index is at its end. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MissingIndexTest {
    /** Of 100 KB a cluster in the first half and 400 KB in the second: no second takes what the estimate says. */
    private val film = TestFilms.mkv(200, 5000) { if (it < 100) 100_000 else 400_000 }

    private inner class Player(val file: ByteArray) : ExtractorOutput {
        val opens = mutableListOf<Long>()
        var cut = 0
        val extractor = defaultExtractors { cut++ }.createExtractors().first { it.sniff(open(0)) }.also { it.init(this) }
        val times = mutableListOf<Long>()
        var map: SeekMap? = null
        private var input = run { opens.clear(); open(0) }

        fun open(at: Long): ExtractorInput {
            assertTrue("$at of ${file.size}", at <= file.size) // 416
            opens += at
            var pos = at.toInt()
            return DefaultExtractorInput(DataReader { b, o, n ->
                val count = minOf(n, file.size - pos)
                if (count <= 0) C.RESULT_END_OF_INPUT else { file.copyInto(b, o, pos, pos + count); pos += count; count }
            }, at, file.size.toLong())
        }

        /** Until [count] samples more. */
        fun read(count: Int) {
            val until = times.size + count.toLong()
            val seek = PositionHolder()
            while (times.size < until) when (extractor.read(input, seek)) {
                Extractor.RESULT_SEEK -> input = open(seek.position)
                Extractor.RESULT_END_OF_INPUT -> return
            }
        }

        /** As Media3: the first sample's second. */
        fun seek(sec: Long): Long {
            val at = map!!.getSeekPoints(sec * 1_000_000).first
            opens.clear(); times.clear()
            input = open(at.position)
            extractor.seek(at.position, sec * 1_000_000)
            read(1)
            return times.first() / 1_000_000
        }

        override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput by DiscardingTrackOutput() {
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { times += timeUs }
        }
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) { map = seekMap }
    }

    /** B607: MPV plays it, so its engine need not change. */
    @Test fun `an MKV cut short before its index plays and seeks without it`() {
        val p = Player(film.copyOf(film.size / 100 * 85))
        p.read(3)
        assertEquals(listOf(0L, 5_000_000L, 10_000_000L), p.times)
        assertEquals("nothing opened again", listOf(0L), p.opens)
        assertTrue(p.map!!.isSeekable)
        assertEquals(1_000_000_000L, p.map!!.durationUs)
        for (sec in listOf(0L, 3L, 32L, 250L, 499L, 505L, 700L, 60L)) {
            val from = p.seek(sec)
            assertTrue("$sec: from $from", from in sec - 10..sec)
            assertTrue("$sec: ${p.opens.size} opens", p.opens.size <= 12)
            p.read(2)
            assertEquals("it goes on from there", listOf(from, from + 5, from + 10), p.times.map { it / 1_000_000 })
        }
        // What was cut off: its last seconds there are, though not those asked for.
        val last = p.seek(990)
        assertTrue("$last", last in 700..990)
    }

    @Test fun `one with its index is left alone`() {
        val p = Player(film)
        p.read(1)
        assertEquals("the index, and back", 3, p.opens.size)
        assertEquals(700L, p.seek(702))
        assertEquals(1, p.opens.size)
        assertFalse(p.map!!.getSeekPoints(702_000_000).first.position == 0L)
    }

    /** F125: by its index, by its size, and an MP4 by its last sound; playing one ends where it stops, and not as a film that ended. */
    @Test fun `a file whose header puts its index or its end past its length is cut short`() {
        val noIndex = TestFilms.mkv(20, 5000, index = false) { 10_000 }
        for ((name, whole) in listOf("index at the end" to film, "no index" to noIndex, "MP4" to TestFilms.mp4(60))) {
            val p = Player(whole)
            p.read(Int.MAX_VALUE)
            assertEquals("$name, whole", 0, p.cut)
            val c = Player(whole.copyOf(whole.size / 10 * 8))
            assertThrows(name, EOFException::class.java) { c.read(Int.MAX_VALUE) }
            assertEquals("$name, cut", 1, c.cut)
            assertTrue("$name: plays what there is", c.times.size in p.times.size / 2 until p.times.size)
        }
        // By its last bytes alone, which are of its index.
        assertEquals(1, Player(film.copyOf(film.size - 1)).cut)
        // An MP4 without what tells of it: nothing of it plays.
        val nothing = Player(TestFilms.mp4(60, indexFirst = false).let { it.copyOf(it.size / 2) })
        runCatching { nothing.read(1) }.exceptionOrNull().let { assertTrue("$it", it is AssertionError) }
        assertEquals(1 to 0, nothing.cut to nothing.times.size)
    }

    @Test fun `a cluster is told by its time at once`() {
        fun time(s: String) = MissingIndexExtractor.clusterTimeUs(TestFilms.hex(s) + ByteArray(30), 0)
        assertEquals(1_000_000L, time("1F43B675" + "01FFFFFFFFFFFFFF" + "E78203E8"))
        assertEquals("after its checksum", 1_000_000L, time("1F43B675" + "84" + "BF8400000000" + "E78203E8"))
        assertEquals("its size in more bytes than it needs", 1_000_000L, time("1F43B675" + "84" + "E7400203E8"))
        assertEquals("in the middle of a picture", null, time("1F43B675" + "84" + "A3E78203"))
        assertEquals(null, time("1F43B675" + "00" + "E78203E8"))
    }
}
