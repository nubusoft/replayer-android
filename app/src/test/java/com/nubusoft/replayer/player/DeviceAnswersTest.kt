// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.view.Display
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager

/** B640: what the device takes is asked when the app opens and when the output changes, never before each film. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class DeviceAnswersTest {
    private var asked = 0
    private var screens = 0
    private var takes = soundbar()
    private var hdr = setOf(Display.HdrCapabilities.HDR_TYPE_HDR10)
    private val device = DeviceAnswers({ asked++; takes }, { screens++; hdr }, { emptySet() })

    @Suppress("DEPRECATION")
    private fun sound(vararg encodings: Int, channels: Int = 8, dtsHd: Boolean = false) =
        SoundOutput(AudioCapabilities(intArrayOf(C.ENCODING_PCM_16BIT, *encodings), channels), dtsHd)
    private fun soundbar() = sound(C.ENCODING_AC3, C.ENCODING_E_AC3)
    private fun format(mime: String, channels: Int = 6) = Format.Builder().setSampleMimeType(mime).setChannelCount(channels).setSampleRate(48_000).build()
    private fun AudioOutputProvider.takes(mime: String) =
        getFormatSupport(FormatConfig.Builder(format(mime)).build()).supportLevel == AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY

    @Test fun `every film uses what was last learned`() {
        repeat(3) {
            val film = KnownOutputProvider(device)
            assertTrue(film.takes("audio/ac3"))
            assertTrue(film.takes("audio/eac3"))
            assertFalse(film.takes("audio/true-hd"))
            film.release()
            device.dolbyVision
        }
        assertEquals(1, asked)
        assertEquals(1, screens)
    }

    @Test fun `a change of output is asked once and used by the next film`() {
        KnownOutputProvider(device).apply { assertTrue(takes("audio/ac3")) }.release()
        takes = sound()
        device.soundChanged()
        KnownOutputProvider(device).apply { assertFalse(takes("audio/ac3")) }.release()
        assertEquals(2, asked)
    }

    @Test fun `the film that plays is told of a change`() {
        val film = KnownOutputProvider(device)
        var told = 0
        film.takes("audio/ac3")
        film.addListener { told++ }
        takes = sound()
        device.soundChanged()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, told)
        assertFalse(film.takes("audio/ac3"))
        film.release()
        device.soundChanged()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, told)
    }

    @Test fun `what goes out untouched is sent as it is, the rest is refused`() {
        val film = KnownOutputProvider(device)
        val config = film.getOutputConfig(FormatConfig.Builder(format("audio/eac3")).build())
        assertEquals(C.ENCODING_E_AC3, config.encoding)
        assertEquals(android.media.AudioFormat.CHANNEL_OUT_5POINT1, config.channelMask)
        assertTrue(config.bufferSize > 0)
        assertThrows(AudioOutputProvider.ConfigurationException::class.java) { film.getOutputConfig(FormatConfig.Builder(format("audio/true-hd")).build()) }
    }

    /** B642 */
    @Test fun `decoded surround goes out with its channels`() {
        val film = KnownOutputProvider(device)
        for ((channels, mask) in listOf(6 to android.media.AudioFormat.CHANNEL_OUT_5POINT1, 8 to android.media.AudioFormat.CHANNEL_OUT_7POINT1_SURROUND)) {
            val pcm = format("audio/raw", channels).buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).build()
            val config = film.getOutputConfig(FormatConfig.Builder(pcm).build())
            assertEquals(C.ENCODING_PCM_16BIT, config.encoding)
            assertEquals(mask, config.channelMask)
        }
    }

    @Test fun `each format and number of channels has its own answer`() {
        val output = sound(C.ENCODING_AC3, C.ENCODING_DTS, C.ENCODING_DTS_HD, channels = 6, dtsHd = true)
        assertNotNull(output.untouched(format("audio/ac3")))
        assertNull(output.untouched(format("audio/ac3", channels = 8)))
        assertNull(output.untouched(format("audio/eac3")))
        assertEquals(C.ENCODING_DTS, output.untouched(format("audio/vnd.dts"))?.first)
        assertEquals(C.ENCODING_DTS_HD, output.untouched(format("audio/vnd.dts.hd"))?.first)
        assertNull("a device's word on plain DTS alone isn't enough", sound(C.ENCODING_DTS).untouched(format("audio/vnd.dts")))
        assertNull(output.untouched(format("audio/raw")))
    }

    @Test fun `the system's own news make it ask again`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        device.listen(context)
        val looper = shadowOf(Thread.getAllStackTraces().keys.filterIsInstance<android.os.HandlerThread>().last { it.name == "replayer.device" && it.isAlive }.looper)
        looper.idle()
        val (sounds, shown) = asked to screens
        assertTrue(sounds > 0 && shown > 0)

        context.sendBroadcast(Intent(AudioManager.ACTION_HDMI_AUDIO_PLUG).putExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 1)
            .putExtra(AudioManager.EXTRA_ENCODINGS, intArrayOf(C.ENCODING_PCM_16BIT, C.ENCODING_AC3)).putExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, 6))
        shadowOf(Looper.getMainLooper()).idle()
        looper.idle()
        assertEquals(sounds + 1, asked)

        hdr = emptySet()
        ShadowDisplayManager.changeDisplay(Display.DEFAULT_DISPLAY, "w1280dp-h720dp")
        shadowOf(Looper.getMainLooper()).idle()
        looper.idle()
        assertTrue(screens > shown)
        assertEquals(emptySet<Int>(), device.hdr.get())
    }
}
