// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.AppRelease
import com.nubusoft.replayer.data.AppUpdates
import com.nubusoft.replayer.data.FakeReleases
import com.nubusoft.replayer.data.INSTALL_STATUS
import com.nubusoft.replayer.data.UserPrefs
import java.io.File
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    /** B816 */
    @Test fun `an install that Android refuses says why, and leaves Update to try again`() {
        val apk = ByteArray(5)
        // Downloaded already: nothing is asked of a network.
        val file = File(context.cacheDir, "replayer-9.9.9.apk").apply { writeBytes(apk) }
        val updates = AppUpdates(context, UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE)), MainScope())
        val installer = context.packageManager.packageInstaller
        ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity { it.setContent { ReplayerTheme { UpdateDialog(updates, AppRelease("9.9.9", "notes", "https://example.org/a.apk", 5, FakeReleases.sha256(apk))) } } }
            for ((status, why) in listOf(
                PackageInstaller.STATUS_FAILURE_ABORTED to R.string.update_why_declined, PackageInstaller.STATUS_FAILURE_STORAGE to R.string.import_why_space,
                PackageInstaller.STATUS_FAILURE_BLOCKED to R.string.update_why_declined,
            )) {
                rule.onNode(hasText(context.getString(R.string.update_now))).performClick()
                rule.waitUntil(10_000) { shadowOf(context).registeredReceivers.any { it.intentFilter.hasAction(INSTALL_STATUS) } }
                context.sendBroadcast(Intent(INSTALL_STATUS).setPackage(context.packageName)
                    .putExtra(PackageInstaller.EXTRA_SESSION_ID, installer.mySessions.single().sessionId).putExtra(PackageInstaller.EXTRA_STATUS, status))
                val said = context.getString(R.string.update_failed, context.getString(why))
                rule.waitUntil(10_000) { rule.onAllNodes(hasText(said)).fetchSemanticsNodes().isNotEmpty() }
                rule.onNode(hasText(context.getString(R.string.update_now))).assertExists()
                assertTrue("kept for the next try", file.exists())
            }
        }
    }
}
