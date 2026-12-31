// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.nubusoft.replayer.catalog.TrackCombo
import com.nubusoft.replayer.data.TrackPick
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The audio a file starts with, from the tracks as a player tells them. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class FirstAudioTest {
    private fun audio(id: String, language: String, playable: Boolean = true, role: Int = 0) = Tracks.Group(
        TrackGroup(id, Format.Builder().setId(id).setSampleMimeType("audio/ac3").setLanguage(language).setRoleFlags(role).build()), false,
        intArrayOf(if (playable) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE), booleanArrayOf(false),
    )

    private fun first(vararg tracks: Tracks.Group, saved: String? = null): String? {
        var set = TrackSelectionParameters.DEFAULT
        val player = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getTrackSelectionParameters" -> set
                "setTrackSelectionParameters" -> { set = args[0] as TrackSelectionParameters; null }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Player
        startAudio(player, Tracks(tracks.toList()), saved?.let { TrackPick(it, null) }, null, TrackDefaults(TrackCombo.defaults("es")))
        return set.overrides.values.singleOrNull()?.mediaTrackGroup?.id
    }

    /** B634 */
    @Test fun `the one picked before plays only if it can be played here`() {
        assertEquals("2", first(audio("1", "es"), audio("2", "en"), saved = "2"))
        assertEquals("1", first(audio("1", "es"), audio("2", "en", playable = false), saved = "2"))
    }

    private fun track(group: String, id: String?, mime: String) = Tracks.Group(
        TrackGroup(group, Format.Builder().setId(id).setSampleMimeType(mime).build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false),
    )
    private fun Tracks.ids(type: Int) = groups.filter { it.type == type }.map { idOf(it, 0) }

    /** F65: whatever each engine calls it, and in whatever order its groups come. */
    @Test fun `a track's id is its place among those of its kind in the file`() {
        // An MKV on ExoPlayer, its numbers with gaps, with a subtitle beside it. The groups go by what plays each.
        val exo = Tracks(listOf(
            track("0:0", "0:1", "video/hevc"), track("0:3", "0:7", "audio/true-hd"), track("0:1", "0:3", "audio/ac3"), track("0:10", "0:12", "audio/ac3"),
            track("1:0", "1:beside0", "application/x-subrip"), track("0:4", "0:9", "application/pgs"), track("0:2", "0:4", "application/x-subrip"),
        ))
        assertEquals(listOf("2", "1", "3"), exo.ids(C.TRACK_TYPE_AUDIO))
        assertEquals(listOf("beside0", "2", "1"), exo.ids(C.TRACK_TYPE_TEXT))
        fun sub(id: Int, own: Int?, beside: String? = null) = MpvTrack(id, "sub", own, "es", null, "subrip", null, false, false, false, null, null, null, null, null, beside = beside)
        assertEquals(listOf("1", "2", "beside0"), MpvPlayer.mediaTracks(listOf(sub(1, 4), sub(2, 9), sub(3, null, "beside0"))).ids(C.TRACK_TYPE_TEXT))
        // TS: the captions in the picture are no track of the file.
        val ts = Tracks(listOf(track("0", "1/256", "video/avc"), track("1", "1/8219", "application/cea-608"), track("2", "1/258", "application/dvbsubs")))
        assertEquals(listOf("2", "1"), ts.ids(C.TRACK_TYPE_TEXT))
    }

    /** F65: as MPV counts it, which has them all. */
    @Test fun `in an MKV the place counts the tracks that ExoPlayer leaves out`() {
        fun sound(group: String, place: Int) = Tracks.Group(
            TrackGroup(group, Format.Builder().setId("0:$place").setSampleMimeType("audio/ac3").setCustomData(FromFile(place)).build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false),
        )
        assertEquals(listOf("3", "1"), Tracks(listOf(sound("0:2", 3), sound("0:1", 1))).ids(C.TRACK_TYPE_AUDIO))
    }

    @Test fun `an id of an earlier version is converted, or dropped if it isn't exactly one track's`() {
        val tracks = Tracks(listOf(track("0", "1", "video/hevc"), track("1", "3", "audio/ac3"), track("2", "5", "audio/ac3"), track("3", "8", "application/pgs"), track("4", "8", "application/pgs")))
        assertEquals(TrackPick("2", "off", 40), TrackPick("5", "off", 40, old = true).inPlaces(tracks))
        assertEquals("a place, not a number of the file", TrackPick(null, null), TrackPick("2", "8", old = true).inPlaces(tracks))
        assertEquals(TrackPick("2", null), TrackPick("2", null).inPlaces(tracks))
    }

    /** B639, with B636: what the file marks, whatever the name says. */
    @Test fun `a track the file marks as a commentary is never the first`() {
        for (role in listOf(C.ROLE_FLAG_COMMENTARY, C.ROLE_FLAG_DESCRIBES_VIDEO)) assertEquals("2", first(audio("1", "es", role = role), audio("2", "es")))
        val mpv = MpvTrack(1, "audio", 1, "es", null, "ac3", null, true, false, false, 6, 48_000, null, null, null, commentary = true)
        assertEquals("mpv:audio:2", first(*MpvPlayer.mediaTracks(listOf(mpv, mpv.copy(id = 2, srcId = 2, commentary = false))).groups.toTypedArray()))
    }

    /** B628 */
    @Test fun `every track says how it goes out`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        var takes = SoundOutput(androidx.media3.exoplayer.audio.AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES, dtsHd = false)
        val device = DeviceAnswers({ takes }, { emptySet() }, { emptySet() })
        com.nubusoft.replayer.data.Playback.device = device
        val engine = ExoEngine(context, PlayRequest(com.nubusoft.replayer.catalog.TitleCard(0, 1, com.nubusoft.replayer.catalog.MediaType.MOVIE, "Film", null, null, null, null, com.nubusoft.replayer.catalog.Quality.UHD, false), "nebula://1"), false, false, false, null, 0)
        try {
            val dts = Format.Builder().setSampleMimeType("audio/vnd.dts.hd").setChannelCount(6).setSampleRate(48_000).build()
            fun note(supported: Boolean = true) = engine.audioNote(context, dts, supported, selected = false)
            assertEquals(context.getString(com.nubusoft.replayer.R.string.audio_out_pcm), note())
            assertEquals(context.getString(com.nubusoft.replayer.R.string.track_unsupported), note(supported = false))
            @Suppress("DEPRECATION")
            takes = SoundOutput(androidx.media3.exoplayer.audio.AudioCapabilities(intArrayOf(C.ENCODING_DTS_HD), 8), dtsHd = true)
            device.soundChanged()
            assertEquals(context.getString(com.nubusoft.replayer.R.string.audio_out_bitstream), note())
        } finally { engine.release() }
    }
}
