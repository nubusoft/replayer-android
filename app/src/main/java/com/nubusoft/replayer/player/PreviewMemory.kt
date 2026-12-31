// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Debug
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Standard B233. Measured on a TV box: it kept 630 MB or more free with a preview playing, and its free figure moves by up to
 * 100 MB by itself, hence the distance between the two.
 */
/** Under this much free memory no preview starts. */
internal const val PREVIEW_START_BYTES = 300L shl 20
/** Under this much one that is playing stops. */
internal const val PREVIEW_STOP_BYTES = 150L shl 20
private const val LOOK_AGAIN_MS = 1_000L

/** What the device has free now. [low]: Android itself says that it is short. */
internal data class FreeMemory(val bytes: Long, val low: Boolean) {
    val canStart get() = !low && bytes >= PREVIEW_START_BYTES
    val canGoOn get() = !low && bytes >= PREVIEW_STOP_BYTES
    override fun toString() = "${bytes shr 20} MB free${if (low) ", low" else ""}"
}

internal fun freeMemory(context: Context): FreeMemory {
    val now = ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
    return FreeMemory(now.availMem, now.lowMemory)
}

/** What the app itself holds, to tell it from what the system holds for it (decoders, the picture's surface). [whole]: PSS, if it was asked. */
internal data class AppMemory(val native: Long, val java: Long, val whole: Long?) {
    override fun toString() = "app ${native shr 20} MB native, ${java shr 20} MB Java${whole?.let { ", ${it shr 20} MB PSS" }.orEmpty()}"
}

/** [whole] takes Android a moment to count: off the main thread, and seldom. */
internal fun appMemory(whole: Boolean = false) = AppMemory(
    Debug.getNativeHeapAllocatedSize(), Runtime.getRuntime().run { totalMemory() - freeMemory() },
    if (whole) Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss * 1024L else null,
)

internal class ShortOfMemory(val free: FreeMemory) : CancellationException("short of memory")

/** Android asking for memory back. From Android 14 it no longer says so to an app on screen: hence looking again too. */
internal class MemoryCalls : ComponentCallbacks2 {
    val short = CompletableDeferred<Unit>()

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) { if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) short.complete(Unit) }
    @Deprecated("Deprecated in Java")
    override fun onLowMemory() { short.complete(Unit) }
    override fun onConfigurationChanged(c: Configuration) = Unit
}

/** Runs [block] while there is memory for it. Throws [ShortOfMemory] if there isn't, or, once [block] has let go of its own, when it runs short. */
internal suspend fun whileMemoryLasts(calls: MemoryCalls, read: () -> FreeMemory, block: suspend () -> Unit) = coroutineScope {
    read().let { if (!it.canStart) throw ShortOfMemory(it) }
    val running = async { block() }
    val watching = launch {
        while (read().canGoOn && withTimeoutOrNull(LOOK_AGAIN_MS) { calls.short.await() } == null) { }
        running.cancel(ShortOfMemory(read()))
    }
    try { running.await() } finally { watching.cancel() }
}

internal suspend fun whileMemoryLasts(context: Context, block: suspend () -> Unit) {
    val calls = MemoryCalls()
    context.registerComponentCallbacks(calls)
    try { whileMemoryLasts(calls, { freeMemory(context) }, block) } finally { context.unregisterComponentCallbacks(calls) }
}
