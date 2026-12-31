// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.decimal
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** What the file says of its brightness (SMPTE ST 2086 and CTA-861.3), in nits; null where it says nothing. */
internal data class Light(val peak: Double?, val average: Double?, val masteredFrom: Double?, val masteredTo: Double?)

/**
 * From Media3's `hdrStaticInfo` (CTA-861.3, type 1). The screen's minimum is left out: Media3 rounds it to whole nits, and it is always
 * a fraction of one. Where an MKV doesn't say its content's brightness, Media3 puts 1000 and 200: that pair is taken as unknown.
 */
internal fun staticLight(info: ByteArray?): Light? {
    if (info == null || info.size < 25) return null
    val b = ByteBuffer.wrap(info).order(ByteOrder.LITTLE_ENDIAN)
    fun nits(at: Int) = (b.getShort(at).toInt() and 0xFFFF).toDouble()
    val peak = nits(21)
    val average = nits(23)
    val invented = peak == 1000.0 && average == 200.0
    return Light(if (invented) null else peak, if (invented) null else average, null, nits(17))
}

/** The Brightness and Mastered at rows, each only if the file says it. */
internal fun lightRows(ctx: Context, light: Light?): List<Pair<String, String>> {
    fun nits(n: Double?) = n?.takeIf { it > 0 }?.let(::nitsLabel)
    fun whole(n: Double?) = n?.roundToInt()?.takeIf { it > 0 }
    val content = listOfNotNull(
        whole(light?.peak)?.let { ctx.getString(R.string.info_light_peak, it) },
        whole(light?.average)?.let { ctx.getString(R.string.info_light_average, it) },
    )
    val mastered = nits(light?.masteredTo)?.let { listOfNotNull(nits(light?.masteredFrom), it).joinToString(" – ") + " nits" }
    return listOfNotNull(
        if (content.isEmpty()) null else ctx.getString(R.string.info_light) to content.joinToString(" · "),
        mastered?.let { ctx.getString(R.string.info_mastered) to it },
    )
}

/** Up to four decimals, as a screen's black needs: "0.005", "1000". */
internal fun nitsLabel(n: Double): String = decimal(n, 4).trimEnd('0').trimEnd('.', ',')
