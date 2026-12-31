// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.nubusoft.replayer.data.KeptStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** On ten minutes of silent WAV: 192,000 bytes a second, and any place of it can be sought. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StretchTest {
    @get:Rule val dir = TemporaryFolder()
    private val second = 192_000
    private val wav = ByteBuffer.allocate(44 + 600 * second).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + 600 * second); put("WAVEfmt ".toByteArray()); putInt(16)
        putShort(1); putShort(2); putInt(48_000); putInt(second); putShort(4); putShort(16)
        put("data".toByteArray()); putInt(600 * second)
    }.array()
    private var read = 0L

    private inner class Server : DataSource {
        private var pos = 0
        override fun addTransferListener(transferListener: TransferListener) {}
        override fun open(dataSpec: DataSpec): Long { pos = dataSpec.position.toInt(); return wav.size - dataSpec.position }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= wav.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, wav.size - pos)
            wav.copyInto(buffer, offset, pos, pos + n)
            pos += n; read += n
            return n
        }
        override fun getUri(): Uri? = null
        override fun close() {}
    }

    private fun prepare(store: KeptStore, fromSec: Long): Keeping {
        val keeping = Keeping(store)
        readStretch("https://cdn/x.wav", KeptDataSource({ store }, "k", { Server() }, keeping), fromSec * 1_000_000, 15_000_000) { !keeping.wantsMore }
        return keeping
    }

    @Test fun keepsTheHeaderAndTheSecondsFromWhereItWasLeft() {
        val store = KeptStore(dir.root, { 1L shl 30 }, { 1L shl 40 })
        val now = prepare(store, 300).now
        val first = (300L * second) / KEPT_BLOCK
        val last = (315L * second) / KEPT_BLOCK
        assertTrue("$now", 0L in now && (first..last).all { it in now })
        assertTrue("$now", now.all { it == 0L || it in first..last + 1 })
        val before = read
        prepare(store, 300)
        assertEquals("nothing is asked for twice", before, read)
    }

    @Test fun neverReadsMoreThanItCanKeep() {
        val store = KeptStore(dir.root, { 12L * KEPT_BLOCK }, { 1L shl 40 })
        assertEquals(3, prepare(store, 100).now.size)
        assertTrue(read <= 4L * KEPT_BLOCK)
    }
}
