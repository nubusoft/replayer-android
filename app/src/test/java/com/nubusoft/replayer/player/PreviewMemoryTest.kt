// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.ComponentCallbacks2
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B233 */
@OptIn(ExperimentalCoroutinesApi::class)
class PreviewMemoryTest {
    private fun free(mb: Long) = FreeMemory(mb shl 20, low = false)
    private val plenty = free(300)
    private var now = plenty
    private var calls = MemoryCalls()
    private var started = 0
    private var playing = false

    /** Plays until something stops it. True: it was for lack of memory. */
    private fun TestScope.preview() = async {
        calls = MemoryCalls()
        try {
            whileMemoryLasts(calls, { now }) {
                started++
                playing = true
                try { awaitCancellation() } finally { playing = false }
            }
            false
        } catch (_: ShortOfMemory) { true }
    }

    @Test fun `it doesn't start under 300 MB, nor when Android says that memory is low`() = runTest {
        for (short in listOf(free(299), free(150), plenty.copy(low = true), free(1200).copy(low = true))) {
            now = short
            assertTrue(preview().await())
            assertEquals("$short", 0, started)
        }
    }

    @Test fun `it starts at 300 MB, goes on at 150, stops under that and starts again only at 300`() = runTest {
        val first = preview()
        advanceTimeBy(10_000)
        assertTrue(playing)
        now = free(150)
        advanceTimeBy(10_000)
        assertTrue(playing)
        now = free(149)
        assertTrue(first.await())
        assertFalse("let go before saying so", playing)
        now = free(299)
        assertTrue(preview().await())
        assertEquals(1, started)
        now = plenty
        val again = preview()
        runCurrent()
        assertTrue(playing)
        assertEquals(2, started)
        again.cancel()
    }

    @Test fun `it stops when Android says that memory is low, however much is free`() = runTest {
        val it = preview()
        runCurrent()
        assertTrue(playing)
        now = free(1200).copy(low = true)
        assertTrue(it.await())
        assertFalse(playing)
    }

    @Test fun `it stops at once when Android asks for memory`() = runTest {
        @Suppress("DEPRECATION")
        for ((level, stops) in listOf(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE to false, ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW to true, ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL to true)) {
            val it = preview()
            runCurrent()
            calls.onTrimMemory(level)
            runCurrent()
            assertEquals("$level", !stops, playing)
            it.cancel()
            runCurrent()
        }
    }

    @Test fun `with memory it ends by itself, or as it failed`() = runTest {
        whileMemoryLasts(calls, { now }) { started++ }
        assertEquals(1, started)
        val slow = runCatching { whileMemoryLasts(calls, { now }) { withTimeout(10) { CompletableDeferred<Unit>().await() } } }
        assertTrue(slow.exceptionOrNull() is TimeoutCancellationException)
    }
}
