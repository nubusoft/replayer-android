// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B227: a preview never makes the TV change its picture. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PreviewPictureTest {
    private fun colours(transfer: Int) =
        ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT2020).setColorRange(C.COLOR_RANGE_LIMITED).setColorTransfer(transfer).build()

    private fun shown(colours: ColorInfo?, codecs: String? = null, stereo: Int = Format.NO_VALUE, supported: Boolean = true, mime: String = MimeTypes.VIDEO_H265) =
        normalPicture(Format.Builder().setSampleMimeType(mime).setCodecs(codecs).setColorInfo(colours).setStereoMode(stereo).build(), supported)

    @Test fun `only normal picture is shown`() {
        assertTrue(shown(ColorInfo.SDR_BT709_LIMITED, "hvc1.1.6.L120.B0"))
        assertTrue("nothing marked", shown(null))
        assertFalse("HDR10", shown(colours(C.COLOR_TRANSFER_ST2084)))
        assertFalse("HLG", shown(colours(C.COLOR_TRANSFER_HLG)))
        assertFalse("Dolby Vision, whatever its base", shown(ColorInfo.SDR_BT709_LIMITED, "dvhe.08.06"))
        assertFalse("Dolby Vision that doesn't say its profile", shown(null, mime = MimeTypes.VIDEO_DOLBY_VISION))
    }

    @Test fun `neither 3D that can't be cut nor what can't be decoded`() {
        assertTrue("one eye alone", shown(null, stereo = C.STEREO_MODE_TOP_BOTTOM))
        assertFalse("nobody knows how", shown(null, stereo = C.STEREO_MODE_STEREO_MESH))
        assertTrue("the setting is off: the screen shows it", normalPicture(Format.Builder().setStereoMode(C.STEREO_MODE_STEREO_MESH).build(), true, stereo2d = false))
        assertFalse(shown(null, supported = false))
    }

    /** B809 */
    @Test fun `a link that died is asked for again, and what was of another file started again, not a file that is wrong`() {
        fun broke(code: Int) = PlaybackException(null, DataSourceException(code), code)
        assertTrue(broke(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED).isDeadLink())
        assertFalse(broke(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED).isOtherFile())
        val shorter = broke(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        assertTrue("it answers with something shorter", shorter.isOtherFile())
        assertFalse(shorter.isDeadLink())
        for (code in listOf(PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)) {
            assertFalse(broke(code).isDeadLink() || broke(code).isOtherFile())
        }
    }

    @Test fun `HDR that only the decoder tells is noticed`() {
        fun out(transfer: Int?) = MediaFormat().apply { transfer?.let { setInteger(MediaFormat.KEY_COLOR_TRANSFER, it) } }
        assertTrue(out(MediaFormat.COLOR_TRANSFER_ST2084).isHdr())
        assertTrue(out(MediaFormat.COLOR_TRANSFER_HLG).isHdr())
        assertFalse(out(MediaFormat.COLOR_TRANSFER_SDR_VIDEO).isHdr())
        assertFalse(out(null).isHdr())
        assertFalse((null as MediaFormat?).isHdr())
    }
}
