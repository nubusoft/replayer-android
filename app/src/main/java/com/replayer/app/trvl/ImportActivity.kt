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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where moving from trvl is. */
sealed interface ImportStep {
    data object Working : ImportStep
    /** Nothing is taken until the person says so. [update]: trvl has to be updated first. */
    class Offer(val update: Boolean) : ImportStep
    /** The last trvl is on its way. [progress] of the download; 1 while Android installs it. */
    data class Updating(val progress: Float) : ImportStep
    class Asking(val trvl: Holding, val own: Holding) : ImportStep
    class Failed(val why: Why) : ImportStep
    /** Replayer's own data stays, and trvl isn't needed for it (F148). */
    data object Kept : ImportStep
    class Done(val missing: Set<Part>, val trvlInstalled: Boolean) : ImportStep
}

/** Moves a person's data here from trvl (standard F144 to F150). Of the intent only the action counts: trvl's own means that the person has already said yes there. */
class ImportActivity : ComponentActivity() {
    private val handover by lazy { Handover(this) }
    private var step by mutableStateOf<ImportStep>(ImportStep.Working)
    private var handed: Handed? = null
    private var updating: Job? = null
    /** Opened by the first setup, where the person said yes, and to which closing goes back. */
    private var fromSetup = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent {
            val light = appTheme.value.light
            SideEffect { WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } }
            ReplayerTheme { ImportScreen(step, onBring = ::bring, onCancel = ::cancel, onTake = { handed?.let(::take) }, onRetry = ::bring, onKeep = { step = ImportStep.Kept }, onUninstall = ::uninstall, onClose = ::close) }
        }
        fromSetup = agreed || savedInstanceState?.getBoolean(FROM_SETUP) == true
        val yes = agreed
        agreed = false
        if (handover.result() == null) { if (yes) bring() else if (intent.action == ASKED && handover.provides()) read() else offer() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(FROM_SETUP, fromSetup)
    }

    private fun offer() {
        step = if (handover.genuine()) ImportStep.Offer(update = !handover.provides()) else ImportStep.Failed(Why.ABSENT)
    }

    private fun bring() {
        if (handover.provides() || !handover.genuine()) return read()
        step = ImportStep.Updating(0f)
        updating = lifecycleScope.launch {
            try {
                lastTrvl(this@ImportActivity).install { p -> runOnUiThread { if (step is ImportStep.Updating) step = ImportStep.Updating(p) } }
                read()
            } catch (e: HandoverRefused) {
                failed(e)
            }
        }
    }

    private fun cancel() {
        updating?.cancel()
        offer()
    }

    /** Also on coming back from Android's own question, answered or not. */
    override fun onResume() {
        super.onResume()
        if (step == ImportStep.Kept && !handover.installed()) return close()
        val missing = handover.result() ?: return
        step = ImportStep.Done(missing, handover.installed())
        lifecycleScope.launch(Dispatchers.IO) { handover.tell() }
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

        /** All the app has in memory is of the data before: a new process, back on this page, reads what was taken. */
        var restart: (Activity) -> Unit = {
            it.startActivity(Intent.makeRestartActivityTask(ComponentName(it, ImportActivity::class.java)))
            Runtime.getRuntime().exit(0)
        }
    }
}
