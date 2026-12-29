// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.trvl

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.replayer.app.MainActivity
import com.replayer.app.ui.HeldKeys
import com.replayer.app.ui.ImportScreen
import com.replayer.app.ui.ReplayerTheme
import com.replayer.app.ui.appTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where moving from trvl is. */
sealed interface ImportStep {
    data object Working : ImportStep
    class Asking(val trvl: Holding, val own: Holding) : ImportStep
    class Failed(val why: Why) : ImportStep
    class Done(val missing: Set<Part>, val trvlInstalled: Boolean) : ImportStep
}

/** What trvl opens to move a person's data here (standard F144 to F149). It takes nothing from the intent. */
class ImportActivity : ComponentActivity() {
    private val handover by lazy { Handover(this) }
    private var step by mutableStateOf<ImportStep>(ImportStep.Working)
    private var handed: Handed? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent {
            val light = appTheme.value.light
            SideEffect { WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } }
            ReplayerTheme { ImportScreen(step, onTake = { handed?.let(::take) }, onRetry = ::read, onUninstall = ::uninstall, onClose = ::close) }
        }
        if (handover.result() == null) read()
    }

    /** Also on coming back from Android's own question, answered or not. */
    override fun onResume() {
        super.onResume()
        handover.result()?.let { step = ImportStep.Done(it, handover.installed()) }
    }

    private fun read() {
        step = ImportStep.Working
        lifecycleScope.launch {
            try {
                val (theirs, own) = withContext(Dispatchers.IO) { handover.read() to handover.own() }
                handed = theirs
                if (own.any) step = ImportStep.Asking(theirs.holds, own) else take(theirs)
            } catch (e: HandoverRefused) {
                failed(e)
            }
        }
    }

    private fun take(theirs: Handed) {
        step = ImportStep.Working
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { handover.stage(theirs) }
                restart(this@ImportActivity)
            } catch (e: HandoverRefused) {
                failed(e)
            }
        }
    }

    private fun failed(e: HandoverRefused) {
        Log.w("replayer.handover", "not taken: ${e.message}")
        step = ImportStep.Failed(e.why)
    }

    private fun uninstall() {
        try {
            startActivity(Intent(Intent.ACTION_DELETE, "package:${handover.trvl}".toUri()))
        } catch (_: ActivityNotFoundException) {
            Log.w("replayer.handover", "this system has no page to uninstall an app")
        }
    }

    private fun close() {
        handover.told()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    // As in MainActivity.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = HeldKeys.dispatch(event, window.decorView) { super.dispatchKeyEvent(it) }

    internal companion object {
        /** All the app has in memory is of the data before: a new process, back on this page, reads what was taken. */
        var restart: (Activity) -> Unit = {
            it.startActivity(Intent.makeRestartActivityTask(ComponentName(it, ImportActivity::class.java)))
            Runtime.getRuntime().exit(0)
        }
    }
}
