// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import com.nubusoft.replayer.data.SubtitleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvOptionsTest {
    private fun props(style: SubtitleStyle, controls: Boolean = false) = mpvSubtitleProperties(style, controls, "Roboto").toMap()

    /** B643, with ExoPlayer's own levels for each channel. */
    @Test fun surroundIsMixedWhereOnlyTwoComeOut() {
        assertTrue(mpvMixes(6, "audiotrack", onlyStereo = true))
        assertTrue("OpenSL has two", mpvMixes(6, "opensles", onlyStereo = false))
        assertFalse(mpvMixes(6, "audiotrack", onlyStereo = false))
        assertFalse(mpvMixes(2, "opensles", onlyStereo = true))
        assertFalse(mpvMixes(null, null, onlyStereo = true))
        val sides = Regex("\\|F([LR])=([^|,]+)").findAll(MPV_STEREO).associate { m ->
            m.groupValues[1] to m.groupValues[2].split("+").associate { it.substringAfter("*") to (it.substringBefore("*", "1").toFloat()) }
        }
        val eight = listOf("FL", "FR", "FC", "LFE", "BL", "BR", "SL", "SR")
        val seven = listOf("FL", "FR", "FC", "LFE", "BC", "SL", "SR")
        for (names in listOf(seven, eight)) for ((i, name) in names.withIndex()) for ((out, side) in listOf("L", "R").withIndex())
            assertEquals("$name to $side of ${names.size}", stereoMix(names.size).getMixingCoefficient(i, out), sides.getValue(side)[name] ?: 0f, 1e-4f)
    }

    @Test fun defaultStyleMatchesExoPlayer() {
        val p = props(SubtitleStyle())
        // 720 scaled px × Media3's 0.0533 default fraction.
        assertEquals("38", p["sub-font-size"])
        assertEquals("1.00", p["sub-scale"])
        assertEquals("#FFFFFFFF", p["sub-color"])
        // Black at 50 %: alpha 127.
        assertEquals("#7F000000", p["sub-back-color"])
        assertEquals("background-box", p["sub-border-style"])
        assertEquals("0", p["sub-outline-size"])
        assertEquals("Roboto", p["sub-font"])
    }

    @Test fun sizeAndColoursFollowTheStyle() {
        val p = props(SubtitleStyle(size = 150, text = "yellow", textOpacity = 75, background = "blue", backgroundOpacity = 0))
        assertEquals("1.50", p["sub-scale"])
        assertEquals("#BFFFEB3B", p["sub-color"])
        assertEquals("#0042A5F5", p["sub-back-color"])
    }

    @Test fun assKeepsItsStylesButTakesTheSize() {
        assertEquals("scale", props(SubtitleStyle())["sub-ass-override"])
    }

    @Test fun subtitlesRiseAboveTheControls() {
        assertEquals("58", props(SubtitleStyle())["sub-margin-y"])
        assertEquals("216", props(SubtitleStyle(), controls = true)["sub-margin-y"])
    }

    @Test fun fitModes() {
        assertEquals(mapOf("keepaspect" to "yes", "panscan" to "0.0", "video-zoom" to "0"), mpvFitProperties(VideoFit.FIT).toMap())
        assertEquals("1.0", mpvFitProperties(VideoFit.ZOOM).toMap()["panscan"])
        assertEquals("no", mpvFitProperties(VideoFit.STRETCH).toMap()["keepaspect"])
        // 2^0.4269 = 1.344: the same scale as ExoPlayer's Cinema on a 16:9 screen.
        assertEquals("0.4269", mpvFitProperties(VideoFit.CINEMA).toMap()["video-zoom"])
    }

    /** B328: mpv's aspect is of the frame before the cut, so a half's own is doubled side by side and halved one over the other. */
    @Test fun oneEyeOfA3dFile() {
        fun eye(layout: StereoLayout, rightFirst: Boolean, w: Int?, h: Int?) =
            mpvStereoProperties(Stereo(layout, rightFirst), w, h).toMap().let { it["video-crop"] to it["video-aspect-override"] }
        val sbs = StereoLayout.SIDE_BY_SIDE
        val ou = StereoLayout.OVER_UNDER
        assertEquals("squeezed", "50%x100%+0%+0%" to "3.555556", eye(sbs, false, 1920, 1080))
        assertEquals("whole halves", "50%x100%+0%+0%" to "3.555556", eye(sbs, false, 3840, 1080))
        assertEquals("the right eye first", "50%x100%+100%+0%" to "3.555556", eye(sbs, true, 1920, 1080))
        assertEquals("squeezed", "100%x50%+0%+0%" to "0.888889", eye(ou, false, 1920, 1080))
        assertEquals("whole halves", "100%x50%+0%+0%" to "0.888889", eye(ou, false, 1920, 2160))
        assertEquals("the right eye first", "100%x50%+0%+100%" to "0.888889", eye(ou, true, 1920, 1080))
        assertEquals("size not known yet", "50%x100%+0%+0%" to "no", eye(sbs, false, null, null))
        assertEquals("size not known yet", "100%x50%+0%+0%" to "no", eye(ou, false, 0, 0))
    }

    /** B328: the app's own subtitles go in the box of the picture that is seen. */
    @Test fun theShownShapeIsTheEyes() {
        assertEquals(16f / 9, mpvShownAspect(Stereo(StereoLayout.SIDE_BY_SIDE), 32f / 9), 0.001f)
        assertEquals(16f / 9, mpvShownAspect(Stereo(StereoLayout.OVER_UNDER, rightFirst = true), 8f / 9), 0.001f)
        assertEquals(16f / 9, mpvShownAspect(null, 16f / 9), 0.001f)
    }

    /** B328: the next file shows whole. */
    @Test fun theCutIsUndone() {
        assertEquals(mapOf("video-crop" to "", "video-aspect-override" to "no"), mpvStereoProperties(null, 1920, 1080).toMap())
    }

    private fun track(type: String, id: Int, selected: Boolean) = MpvTrack(
        id = id, type = type, srcId = null, lang = null, title = null, codec = null, profile = null, selected = selected, forced = false,
        default = false, channels = null, sampleRate = null, width = null, height = null, fps = null,
    )

    /** B653 */
    @Test fun `loading again keeps the tracks`() {
        val audio = listOf(track("video", 1, true), track("audio", 1, false), track("audio", 2, true))
        assertEquals(",aid=2,sid=3", mpvTrackOptions(audio + track("sub", 3, true)))
        assertEquals("subtitles off stay off", ",aid=2,sid=no", mpvTrackOptions(audio + track("sub", 3, false)))
        assertEquals("no sound to choose", ",sid=no", mpvTrackOptions(listOf(track("video", 1, true))))
    }

    /** B653 */
    @Test fun `the device's decoder is lost only when it was working`() {
        val decoder = MpvDecoder()
        assertFalse("software from the start", decoder.lost("no", showing = true))
        assertFalse(decoder.lost("mediacodec", showing = false))
        assertFalse("still choosing", decoder.lost("no", showing = false))
        assertFalse(decoder.lost("mediacodec", showing = true))
        assertFalse("the other way of using it", decoder.lost("mediacodec-copy", showing = true))
        assertTrue(decoder.lost("no", showing = true))
        assertFalse("told once", decoder.lost("no", showing = true))
        decoder.lost("mediacodec", showing = true)
        assertFalse("the file was closed", decoder.lost(null, showing = true))
        assertFalse(decoder.lost("no", showing = true))
        decoder.lost("mediacodec", showing = true)
        decoder.forget()
        assertFalse("its surface went", decoder.lost("no", showing = true))
    }

    /** B609 */
    @Test fun `a film without its picture is told from an audio file`() {
        val sound = track("audio", 1, true)
        val film = listOf(track("video", 1, true), sound)
        val dropped = listOf(track("video", 1, false), sound)
        assertFalse(mpvLostPicture(film, loaded = true))
        assertTrue("mpv let it go", mpvLostPicture(dropped, loaded = true))
        assertFalse("still choosing", mpvLostPicture(dropped, loaded = false))
        assertTrue("its decoder gave nothing", mpvLostPicture(film, loaded = true, soundOnly = true))
        assertFalse("another angle plays", mpvLostPicture(dropped + track("video", 2, true), loaded = true))
        assertFalse("music", mpvLostPicture(listOf(sound), loaded = true, soundOnly = true))
        assertFalse("closed", mpvLostPicture(emptyList(), loaded = true))
    }

    /** B609, in the order of mpv's own events: the list changes before mpv selects anything, and nothing tells of the selection but the file being loaded. */
    @Test fun `a film isn't given up for a list read before mpv chose`() {
        fun givenUp(chosen: Boolean, beside: Boolean = false): Boolean {
            var now = listOf(track("video", 1, false), track("audio", 1, false))
            var told = emptyList<MpvTrack>()
            val list = MpvTrackList({ beside }, { now }) { told = it }
            list.started()
            list.changed()
            assertEquals("told together", !beside, told.isNotEmpty())
            now = listOf(track("video", 1, chosen), track("audio", 1, true))
            list.loaded()
            return mpvLostPicture(told, loaded = true)
        }
        assertFalse(givenUp(chosen = true))
        assertFalse(givenUp(chosen = true, beside = true))
        assertTrue("its decoder didn't start", givenUp(chosen = false))
    }

    @Test fun codecsMapToMedia3Mimes() {
        assertEquals("audio/eac3", mpvCodecMime("audio", "eac3"))
        assertEquals("audio/eac3-joc", mpvCodecMime("audio", "eac3", "Dolby Digital Plus + Dolby Atmos"))
        assertEquals("audio/true-hd", mpvCodecMime("audio", "truehd"))
        assertEquals("audio/vnd.dts", mpvCodecMime("audio", "dts", "DTS"))
        assertEquals("audio/vnd.dts.hd", mpvCodecMime("audio", "dts", "DTS-HD MA"))
        assertEquals("video/hevc", mpvCodecMime("video", "hevc"))
        assertEquals("text/x-ssa", mpvCodecMime("sub", "ass"))
        assertEquals("application/pgs", mpvCodecMime("sub", "hdmv_pgs_subtitle"))
        assertNull(mpvCodecMime("audio", null))
    }

    @Test fun onlyHttpReachesMpv() {
        assertTrue(isPlayableUrl("https://cdn.example/v.mkv"))
        assertTrue(isPlayableUrl("http://cdn.example/v.mkv"))
        assertFalse(isPlayableUrl("file:///sdcard/x.mkv"))
        assertFalse(isPlayableUrl("concat:a|b"))
    }

    @Test fun fontsFallBackToRoboto() {
        val present = listOf("Roboto-Regular.ttf", "NotoSerif-Regular.ttf", "CutiveMono.ttf", "Other.ttf")
        assertEquals(setOf("Roboto-Regular.ttf", "NotoSerif-Regular.ttf", "CutiveMono.ttf"), MpvFonts.pick(present))
        val linked = MpvFonts.pick(present).toList()
        assertEquals("Noto Serif", MpvFonts.family("serif", linked))
        assertEquals("Cutive Mono", MpvFonts.family("mono", linked))
        assertEquals("Roboto", MpvFonts.family("casual", linked))
        assertEquals("Roboto", MpvFonts.family("unknown", linked))
    }

    @Test fun engineFallsBackOnceBeforeStartingOnly() {
        assertEquals(EngineKind.MPV, fallbackEngine(EngineKind.EXO, everReady = false, alreadyFellBack = false, linkFailure = false))
        assertEquals(EngineKind.EXO, fallbackEngine(EngineKind.MPV, everReady = false, alreadyFellBack = false, linkFailure = false))
        assertNull(fallbackEngine(EngineKind.EXO, everReady = true, alreadyFellBack = false, linkFailure = false))
        assertNull(fallbackEngine(EngineKind.EXO, everReady = false, alreadyFellBack = true, linkFailure = false))
        assertNull(fallbackEngine(EngineKind.EXO, everReady = false, alreadyFellBack = false, linkFailure = true))
    }

    @Test fun mpvTracksBecomeMedia3Tracks() {
        val tracks = MpvPlayer.mediaTracks(listOf(
            MpvTrack(1, "audio", 2, "spa", "Castellano", "eac3", null, true, false, true, 6, 48000, null, null, null),
            MpvTrack(3, "sub", 4, "eng", null, "ass", null, false, true, false, null, null, null, null, null),
            MpvTrack(9, "unknown", null, null, null, null, null, false, false, false, null, null, null, null, null),
        ))
        assertEquals(2, tracks.groups.size)
        val audio = tracks.groups[0]
        assertEquals("mpv:audio:1", audio.mediaTrackGroup.id)
        assertEquals("2", audio.getTrackFormat(0).id)
        assertEquals(6, audio.getTrackFormat(0).channelCount)
        assertTrue(audio.isTrackSelected(0))
        assertEquals("mpv:sub:3", tracks.groups[1].mediaTrackGroup.id)
        assertFalse(tracks.groups[1].isSelected)
    }

    /** B610 */
    @Test fun whatIsTriedAgainAndHow() {
        assertEquals("another link", androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, mpvErrorCode(-13))
        for (e in listOf(-14, -15, -16)) assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, mpvErrorCode(e))
        assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED, mpvErrorCode(-17))
    }

    @Test fun `mpv isn't ready before it has started, whatever its cache says`() {
        assertFalse("nothing shown yet", mpvReady(loaded = true, started = false, buffering = false, seeking = false))
        assertTrue(mpvReady(loaded = true, started = true, buffering = false, seeking = false))
        assertFalse(mpvReady(loaded = true, started = true, buffering = true, seeking = false))
        assertFalse(mpvReady(loaded = true, started = true, buffering = false, seeking = true))
        assertFalse(mpvReady(loaded = false, started = true, buffering = false, seeking = false))
    }
}
