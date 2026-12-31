// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.media3.common.Format
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi

/**
 * What Media3 logs, in a released app: its messages and, of an error, only what kind it is. The errors' own messages name the
 * server, or the track with its label.
 */
@UnstableApi
internal class PlainLog(private val to: Log.Logger = Log.Logger.DEFAULT) : Log.Logger {
    override fun d(tag: String, message: String, throwable: Throwable?) = to.d(tag, message + kinds(throwable), null)
    override fun i(tag: String, message: String, throwable: Throwable?) = to.i(tag, message + kinds(throwable), null)
    override fun w(tag: String, message: String, throwable: Throwable?) = to.w(tag, message + kinds(throwable), null)
    override fun e(tag: String, message: String, throwable: Throwable?) = to.e(tag, message + kinds(throwable), null)

    private fun kinds(e: Throwable?) = generateSequence(e) { it.cause }.take(5).joinToString("") { " < ${it.javaClass.simpleName}" }
}

/** A track's technical facts for the log: never its label or id, which come from the file. */
@UnstableApi
internal fun Format.facts() = "$sampleMimeType codecs=$codecs ${width}x$height ${channelCount}ch ${sampleRate}Hz ${averageBitrate}bps lang=$language"
