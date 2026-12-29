// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.replayer.app.R
import com.replayer.app.data.AppRelease
import com.replayer.app.data.AppUpdates
import com.replayer.app.data.UserPrefs
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch")
class UpdateDialogTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun hinted(allowed: Boolean): Boolean {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(allowed)
        val updates = AppUpdates(context, UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE)), MainScope())
        return ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity { it.setContent { ReplayerTheme { UpdateDialog(updates, AppRelease("9.9.9", "notes", "https://example.org/a.apk", 1, "0".repeat(64))) } } }
            rule.onNode(hasText(context.getString(R.string.update_now))).assertExists()
            rule.onAllNodes(hasText(context.getString(R.string.install_permission_hint))).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun `it says how to come back from Android's page, only where that page will open`() = assertEquals(true to false, hinted(allowed = false) to hinted(allowed = true))
}
