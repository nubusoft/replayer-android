// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import com.nubusoft.replayer.network.Connections
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.player.Chime
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.ui.App
import com.nubusoft.replayer.ui.HeldKeys
import com.nubusoft.replayer.ui.ReplayerTheme
import com.nubusoft.replayer.ui.appTheme
import com.nubusoft.replayer.handover.Handover
import com.nubusoft.replayer.handover.ImportActivity
import com.nubusoft.replayer.ui.opens
import com.nubusoft.replayer.ui.setupDue
import com.nubusoft.replayer.work.HomeRows
import com.nubusoft.replayer.work.TitleRef
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private lateinit var library: Library
    private val requested = mutableStateOf<TitleRef?>(null)

    private companion object {
        /** Since the process began: Android may close the activity and keep the app, and coming back is not opening it. */
        var opened = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Light icons, as nearly every theme is dark, whatever the device's; a light one changes them below.
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // Convenience data on this device only (not secret): plain app-private preferences.
        val prefs = getSharedPreferences("library", MODE_PRIVATE)
        library = Library(prefs.getString("json", null)) { prefs.edit { putString("json", it) } }
        FileFactsStore.onReplaced = library::forgetPoint
        val app = application as ReplayerApp
        val userPrefs = app.userPrefs
        val catalog = app.catalog
        // Not on a restart or from the recent apps: the title was opened then already.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) requested.value = HomeRows.requested(intent)
        val opening = opens(again = opened || savedInstanceState != null, asked = requested.value != null)
        opened = true
        val handover = Handover(this)
        // What came from the previous Replayer, if the app closed before saying it.
        if (handover.result() != null) startActivity(Intent(this, ImportActivity::class.java))
        val setup = setupDue(userPrefs, handover)
        setContent {
            val light = appTheme.value.light
            SideEffect { WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } }
            ReplayerTheme { App(library, userPrefs, catalog, app.updates, requested, opening, setup) }
        }
    }

    override fun onStart() {
        super.onStart()
        com.nubusoft.replayer.catalog.CatalogRepository.covered = false
        (application as ReplayerApp).onAppShown()
    }

    // singleTop: a card on the TV's home screen reaches the app that is already open.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        HomeRows.requested(intent)?.let { requested.value = it }
    }

    // Leaving the app is when the TV's home screen is about to be seen (Google asks for it within 5 s).
    override fun onStop() {
        com.nubusoft.replayer.catalog.CatalogRepository.covered = true
        super.onStop()
        Chime.stop()
        if (!isChangingConfigurations) { NetworkExplorer.shared?.stop(); thread { Connections.shared.closeAll() } }
        if (!isChangingConfigurations) thread { HomeRows.update(applicationContext, (application as ReplayerApp).catalog.current) { library } }
    }

    // The opening sees every key first, then what holding one does is settled, and then the player, so the remote works even
    // when Compose focus is lost.
    // Lint's RestrictedApi here is a known false positive: ComponentActivity inherits the public
    // Activity.dispatchKeyEvent through androidx.core's restricted ComponentActivity.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        com.nubusoft.replayer.player.PlayerKeys.opening?.invoke(event) == true || HeldKeys.dispatch(event, window.decorView) {
            com.nubusoft.replayer.player.PlayerKeys.handler?.invoke(it) == true || super.dispatchKeyEvent(it)
        }
}
