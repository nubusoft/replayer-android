// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.media.MediaFormat
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/* The preview's picture: never HDR nor Dolby Vision, so the TV doesn't change its own because of it (standard B227). */

/** Whether a preview shows a file, by the file's own header. In 3D only if one eye can be shown alone, or the screen does 3D (B328). */
@OptIn(UnstableApi::class)
internal fun normalPicture(video: Format, supported: Boolean, stereo2d: Boolean = true) = supported && (!video.threeD || !stereo2d || video.stereo != null) &&
    video.sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION && DvCodec.parse(video.codecs) == null && !isHdr(video.colorInfo?.colorTransfer)

@OptIn(UnstableApi::class)
private fun isHdr(transfer: Int?) = transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG

/** HDR that the header didn't tell is an error, before its first frame is drawn. */
@UnstableApi
internal class PreviewVideoRenderer(context: Context, handler: Handler, listener: VideoRendererEventListener) : MediaCodecVideoRenderer(
    Builder(context).setEnableDecoderFallback(true).setEventHandler(handler).setEventListener(listener),
) {
    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        if (mediaFormat.isHdr()) throw createRendererException(UntoldHdr(), format, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        super.onOutputFormatChanged(format, mediaFormat)
    }
}

internal class UntoldHdr : Exception()

/** What the decoder says that it gives. */
internal fun MediaFormat?.isHdr() = this != null && containsKey(MediaFormat.KEY_COLOR_TRANSFER) && isHdr(getInteger(MediaFormat.KEY_COLOR_TRANSFER))
