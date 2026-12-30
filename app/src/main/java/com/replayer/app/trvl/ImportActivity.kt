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
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where moving from trvl is. */
sealed interface ImportStep {
    /** Waiting for trvl, which can be left. */
    data object Reading : ImportStep
    /** Opening, or what trvl gave being taken: short, and not to be left. */
    data object Working : ImportStep
    /** The last trvl is on its way. [progress] of the download; 1 while Android installs it. */
    data class Updating(val progress: Float) : ImportStep
    class Failed(val why: Why) : ImportStep
    class Done(val missing: Set<Part>, val trvlInstalled: Boolean) : ImportStep
}

/**
 * Moves a person's data here from trvl (standard F144 to F150), once they have said yes: in the setup, the only place that offers it, or in trvl, whose
 * action is all that counts of the intent. Opened in any other way, or with something of the person's here, it only leads to the app.
 */
class ImportActivity : ComponentActivity() {
    private val handover by lazy { Handover(this) }
    private var step by mutableStateOf<ImportStep>(ImportStep.Working)
    private var going: Job? = null
    /** Opened by the first setup, where the person said yes, and to which closing goes back. */
    private var fromSetup = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent {
            val light = appTheme.value.light
            SideEffect { WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } }
            ReplayerTheme { ImportScreen(step, onCancel = ::cancel, onRetry = ::bring, onUninstall = ::uninstall, onClose = ::close) }
        }
        fromSetup = agreed || savedInstanceState?.getBoolean(FROM_SETUP) == true
        val yes = agreed
        agreed = false
        if (handover.result() != null) return
        if (yes) bring() else if (intent.action == ASKED && (handover.provides() || !handover.genuine())) read() else close()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(FROM_SETUP, fromSetup)
    }

    private fun bring() {
        if (handover.provides() || !handover.genuine()) return read()
        step = ImportStep.Updating(0f)
        go {
            withContext(Dispatchers.IO) { handover.mustBeEmpty() }
            lastTrvl(this).install { p -> runOnUiThread { if (step is ImportStep.Updating) step = ImportStep.Updating(p) } }
            take()
        }
    }

    private fun cancel() {
        // The button may still be pressed while it goes away.
        if (step == ImportStep.Working) return
        going?.cancel()
        Log.i("replayer.handover", "cancelled")
        close()
    }

    /** Also on coming back from Android's own question, answered or not. */
    override fun onResume() {
        super.onResume()
        val missing = handover.result() ?: return
        step = ImportStep.Done(missing, handover.installed())
        lifecycleScope.launch(Dispatchers.IO) { handover.tell() }
    }

    private fun read() = go { take() }

    private suspend fun take() {
        step = ImportStep.Reading
        val handed = handover.answer(limit)
        step = ImportStep.Working
        // From here on it is taken: closing the page doesn't stop it half way.
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { handover.stage(handed) }
            restart(this@ImportActivity)
        }
    }

    private fun go(work: suspend () -> Unit) {
        going = lifecycleScope.launch {
            try {
                work()
            } catch (e: HandoverRefused) {
                failed(e)
            } catch (_: HoldsData) {
                close()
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
        if (!fromSetup) startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    // As in MainActivity.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = HeldKeys.dispatch(event, window.decorView) { super.dispatchKeyEvent(it) }

    internal companion object {
        const val ASKED = "com.replayer.app.action.IMPORT_FROM_TRVL"

        private const val FROM_SETUP = "fromSetup"

        /** The person's yes in the first setup, for the next one opened. Not in the intent, which any app could send. */
        private var agreed = false

        /** From the first setup (standard B982): goes straight on, as the question was asked there. */
        fun bring(from: Activity) {
            agreed = true
            from.startActivity(Intent(from, ImportActivity::class.java))
        }

        /** Where the last trvl comes from. */
        var lastTrvl: (android.content.Context) -> LastTrvl = ::LastTrvl

        /** How long trvl has to give everything, in milliseconds (standard F147). */
        var limit = 30_000L

        /** All the app has in memory is of the data before: a new process, back on this page, reads what was taken. */
        var restart: (Activity) -> Unit = {
            Log.i("replayer.handover", "restarting")
            it.startActivity(Intent.makeRestartActivityTask(ComponentName(it, ImportActivity::class.java)))
            Runtime.getRuntime().exit(0)
        }
    }
}
