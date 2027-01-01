// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.nebula.ResolvedLink
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Standard B676: the same rows for both engines. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS")
class MpvInfoPanelTest {
    @Before fun init() { com.nubusoft.replayer.data.Playback.device = DeviceAnswers(ApplicationProvider.getApplicationContext()) }

    private val audio = MpvTrack(1, "audio", 1, "es", null, "truehd", null, true, false, true, 8, 48_000, null, null, null)

    private fun rows(vararg said: Pair<String, String>, meter: SoundMeter = SoundMeter(), dropouts: Int = 0, boost: Float = 1f, stereo: Stereo? = null, oneEye: Boolean = false): Map<String, Map<String, String>> = mpvSections(
        ApplicationProvider.getApplicationContext(), mapOf(*said)::get, Traffic(), PictureRate(), MpvPlayer.mediaTracks(listOf(audio)).groups, emptyList(), null, 3, meter, dropouts,
        InfoAbout("Film", "nebula://1", ResolvedLink("https://host.test/film.mkv?key=secret", null, "TorBox", keptAs = "nebula://1"), EngineReason.CHOSEN, VideoFit.FIT, boost, stereo, oneEye),
    ).also { last = it }.associate { ApplicationProvider.getApplicationContext<Application>().getString(it.title) to it.rows.toMap() }
    private var last = emptyList<InfoSection>()

    /** B328 */
    @Test fun aFilmIn3dSaysHowItIsAndWhatIsShown() {
        val film = arrayOf("video-params/w" to "1920", "video-params/h" to "1080", "hwdec-current" to "mediacodec")
        val sideBySide = Stereo(StereoLayout.SIDE_BY_SIDE, rightFirst = true)
        val one = rows(*film, stereo = sideBySide, oneEye = true)
        assertEquals("Side by side · one eye is shown in 2D (960 × 1080)", one["Video"]!!["3D"])
        assertEquals("1920 × 1080 · 3D", one["Summary"]!!["Video"])
        assertEquals("Film in 3D: only one eye is shown, in 2D", one["Summary"]!!["On the way"])
        assertEquals("Over-under · one eye is shown in 2D (1920 × 540)", rows(*film, stereo = Stereo(StereoLayout.OVER_UNDER), oneEye = true)["Video"]!!["3D"])
        val both = rows(*film, stereo = sideBySide)
        assertEquals("Side by side · shown as it is, with both eyes", both["Video"]!!["3D"])
        assertEquals("1920 × 1080 · 3D" to null, both["Summary"]!!.let { it["Video"] to it["On the way"] })
        val flat = rows(*film)
        assertEquals(listOf(null, "1920 × 1080", null), listOf(flat["Video"]!!["3D"], flat["Summary"]!!["Video"], flat["Summary"]!!["On the way"]))
    }

    /** Each number brings its own unit: the texts have none. */
    @Test fun aSlowConnectionIsToldInKbps() {
        assertEquals(listOf("—", "300 kbps", "16.0 Mbps"), listOf(null, 0.3, 16.0).map(::mbpsLabel))
        val context = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("640 kbps on average", context.getString(com.nubusoft.replayer.R.string.info_needs_value, mbpsLabel(0.64)))
        assertEquals("— · average — / — / — (5/30/60 s) · max. —", trafficRows(context, Traffic(), 0).single().second)
    }

    @Test fun theRowsAreTheTablesOwn() {
        val all = rows(
            "mpv-version" to "mpv 0.42", "video-codec" to "H.264", "video-params/w" to "1920", "video-params/h" to "800", "container-fps" to "24.000", "video-bitrate" to "8450000",
            "video-params/gamma" to "bt.1886", "video-params/pixelformat" to "yuv420p", "frame-drop-count" to "20", "audio-bitrate" to "4000000",
            "audio-params/channel-count" to "8", "audio-out-params/format" to "s16", "audio-out-params/channel-count" to "6",
            "video-params/par" to "1", "video-dec-params/colormatrix" to "bt.709", "video-dec-params/colorlevels" to "limited", "current-tracks/video/codec-profile" to "High", "current-tracks/video/codec" to "h264",
            "audio-out-params/samplerate" to "48000", "duration" to "7200.5", "hwdec-current" to "no", "current-tracks/video/decoder" to "h264",
            "current-tracks/audio/decoder" to "truehd", "demuxer-cache-duration" to "12.7", "file-format" to "mkv",
        )
        val video = all.getValue("Video")
        assertEquals(listOf("Engine", "Codec", "Profile", "Resolution", "Shape", "Frame rate", "Screen mode", "HDR", "Colour", "Decoder", "Frames"), video.keys.toList())
        assertEquals(listOf("SDR", "8 bit · 4:2:0 · BT.709 · Limited range", "2.40:1", "Software · h264"), listOf("HDR", "Colour", "Shape", "Decoder").map(video::get))
        assertEquals("24 fps", video["Frame rate"])
        assertEquals("23.976 fps", frameRate(24 / 1.001))
        assertEquals(listOf("85.0 Mbps", "1.5 Mbps", "1.0 Mbps", "640 kbps", "1.0 Mbps"), listOf(85e6, 1.509e6, 1e6, 640e3, 999.7e3).map(::bitRate))
        assertEquals("those of the start left out", "3 dropped by the player", video["Frames"])
        val sound = all.getValue("Audio")
        assertEquals(listOf("Track", "Format", "Sampling", "Speakers", "Decoded", "Why", "Sound level", "Sent to the device", "Volume", "Decoder"), sound.keys.toList())
        assertEquals(listOf("TrueHD · 8 ch · 4.0 Mbps", "48.0 kHz", "L R C LFE Ls Rs Lb Rb → L R C LFE Ls Rs"), listOf("Format", "Sampling", "Speakers").map(sound::get))
        assertEquals("Decoded by MPV to PCM · 8 ch", sound["Decoded"])
        assertEquals("PCM · 6 ch", sound["Sent to the device"])
        val file = all.getValue("File and network")
        assertEquals(listOf("File", "Container", "Length", "Source", "Reached by", "Speed", "Buffer"), file.keys.toList())
        assertEquals(listOf("2:00:00", "TorBox · host.test", "Nebula · TorBox · new link"), listOf("Length", "Source", "Reached by").map(file::get))
        val summary = all.getValue("Summary")
        assertEquals(listOf("Video", "Audio", "On the way", "Now"), summary.keys.toList())
        assertEquals("1920 × 800 · SDR · H.264 · 24 fps", summary["Video"])
        assertEquals("Spanish (Spain) · TrueHD · 8 ch · PCM · 6 ch", summary["Audio"])
        assertEquals("Decoder: Software", summary["On the way"])
        assertEquals("3 dropped · 12 s ahead · Speed: —", summary["Now"])
        assertEquals("Film" to "Nebula", last.first().run { heading to foot })
    }

    /** B676 */
    @Test fun theProfileIsReadFromTheFilesOwnText() {
        val said = mapOf(
            "hvc1.2.4.L153.B0" to "Main 10 · 5.1", "hev1.1.6.H120.90" to "Main · 4.0", "avc1.640029" to "High · 4.1", "av01.0.13M.10.0.110.09.16.09.0" to "Main · 5.1",
            "vp09.02.51.10" to "Profile 2 · 5.1", "dvhe.08.06" to "8.6", "mp4v" to null, null to null, "avc1.6" to null, "hvc1" to null,
        )
        assertEquals(said, said.mapValues { videoProfile(it.key) })
        assertEquals(listOf("4:2:0", null, "4:2:0", "4:2:0", null, null), listOf("hvc1.2.4.L153.B0", "hvc1.4.10.L153.B0", "avc1.640029", "dvhe.05.06", "avc1.7A0029", null).map(::chromaOf))
    }

    @Test fun whatIsSentIsOnlySaidWhereItDiffers() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        fun sampling(rate: Int, bits: Int?, sent: Int?, sentBits: Int?) = samplingRow(ctx, rate, bits, sent, sentBits)?.second
        assertEquals(listOf("48.0 kHz", "96.0 kHz · 24 bit → 48.0 kHz · 16 bit", "48.0 kHz · 16 bit", "44.1 kHz → 48.0 kHz", null),
            listOf(sampling(48_000, null, 48_000, 16), sampling(96_000, 24, 48_000, 16), sampling(48_000, 16, 48_000, 16), sampling(44_100, null, 48_000, null), sampling(-1, null, null, null)))
        assertEquals(listOf("L R C LFE Ls Rs", "L R C LFE Ls Rs → L R", null), listOf(layoutRow(ctx, 6, 6), layoutRow(ctx, 6, 2), layoutRow(ctx, 12, 2)).map { it?.second })
    }

    /** B676: over the last 10 s, and the most there has been. */
    @Test fun thePicturesRateIsThatOfWhatIsShown() {
        val rate = PictureRate()
        rate.showing(0)
        assertEquals(null to null, rate.now to rate.peak)
        // 10 pictures a second of 100 000 bytes, and from 10 s on of 50 000: 8 and 4 Mbps.
        for (i in 0 until 400) rate.read(i * 100_000L, if (i < 100) 100_000 else 50_000)
        rate.showing(1_000)
        assertEquals("too soon", null, rate.now)
        rate.showing(10_000)
        assertEquals(8e6, rate.now!!, 1e4)
        rate.showing(30_000)
        assertEquals(4e6 to 8e6, Math.round(rate.now!! / 1e5) * 1e5 to rate.peak)
        // After a jump back, only what was read there.
        for (i in 0 until 100) rate.read(i * 100_000L, 25_000)
        rate.showing(10_000)
        assertEquals(2e6, rate.now!!, 1e4)
        val told = PictureRate()
        repeat(2) { told.second(5e6) }
        assertEquals(null, told.now)
        repeat(18) { told.second(if (it < 8) 5e6 else 1e6) }
        assertEquals(1e6 to 5e6, told.now to told.peak)
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("— · 1.0 Mbps now · 5.0 Mbps at most", bitrateRow(ctx, null, told)!!.second)
        assertEquals(listOf("3.0 Mbps", null), listOf(bitrateRow(ctx, 3e6, PictureRate()), bitrateRow(ctx, null, PictureRate())).map { it?.second })
    }

    /** B678: what goes out, after the boost and what holds it at full scale. */
    @Test fun theLevelMovesWithTheBoost() {
        val meter = SoundMeter()
        repeat(4) { meter.add(astatsPeak("-20")!!, 250_000) }
        fun level(boost: Float) = rows(meter = meter, boost = boost).getValue("Audio")["Sound level"]
        assertEquals(listOf("-20 dB (peak)", "-14 dB (peak)", "0 dB (peak)"), listOf(1f, boostGain(150), 100f).map(::level))
    }

    @Test fun dolbyVisionIsSaidNotToBeApplied() {
        assertEquals(null, rows("video-params/gamma" to "pq").getValue("Video")["Conversion"])
        val video = rows("video-codec" to "HEVC", "video-params/w" to "3840", "video-params/gamma" to "pq", "current-tracks/video/dolby-vision-profile" to "8", "current-tracks/video/dolby-vision-level" to "6").getValue("Video")
        assertEquals(listOf("Engine", "Codec", "Conversion", "Screen mode"), video.keys.take(4))
        assertEquals("HDR10 base, without Dolby Vision (this player doesn't apply it)", video["Conversion"])
        fun said(profile: String, gamma: String?) = rows("video-params/gamma" to gamma.orEmpty(), "current-tracks/video/dolby-vision-profile" to profile).getValue("Video")["Conversion"]
        assertEquals("SDR base, without Dolby Vision (this player doesn't apply it)", said("8", "bt.1886"))
        assertEquals("HLG base, without Dolby Vision (this player doesn't apply it)", said("8", "hlg"))
        for (gamma in listOf("pq", "bt.1886", null)) assertEquals("Not applied: the colours may be wrong (this player doesn't apply it)", said("5", gamma))
        assertEquals("the base isn't known yet", null, said("8", null))
    }

    /** B678: as mpv's `astats` says it. */
    @Test fun theLevelAndTheDropoutsAreSaid() {
        val meter = SoundMeter()
        fun sound(vararg said: Pair<String, String>, dropouts: Int = 0) = rows(*said, meter = meter, dropouts = dropouts).getValue("Audio")
        assertEquals("—", sound()["Sound level"])
        assertEquals(listOf(null, null, null), listOf(null, "", "nan").map(::astatsPeak))
        repeat(4) { meter.add(astatsPeak("-30.060426")!!, 250_000) }
        assertEquals("-30 dB (peak)", sound()["Sound level"])
        repeat(12) { meter.add(astatsPeak("-inf")!!, 250_000) }
        assertEquals("Silence for 3 s", sound()["Sound level"])
        val pcm = arrayOf("audio-out-params/format" to "s16", "audio-out-params/channel-count" to "6")
        assertEquals("PCM · 6 ch" to "PCM · 6 ch · 2 dropouts", sound(*pcm)["Sent to the device"] to sound(*pcm, dropouts = 2)["Sent to the device"])
    }

    @Test fun whatIsHdrAndWhatIsNotKnown() {
        fun hdr(vararg said: Pair<String, String>) = rows(*said).getValue("Video")["HDR"]
        assertEquals("HDR10 (PQ)", hdr("video-params/gamma" to "pq", "video-params/pixelformat" to "p010"))
        assertEquals("the device's surface doesn't tell", "HLG", hdr("video-params/gamma" to "hlg", "video-params/pixelformat" to "mediacodec"))
        assertEquals("before the first frame", null, hdr())
        assertEquals("—", rows().values.elementAt(3)["Buffer"])
    }
}
