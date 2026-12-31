// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Opening again after the app's own update. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28, 29])
class ReopenerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = UserPrefs(app.getSharedPreferences("settings", Context.MODE_PRIVATE))

    private fun replaced(asked: String?): String? {
        prefs.updateReopen = asked
        Reopener().reopen(app, prefs, "0.8.0")
        assertNull("asked for once only", prefs.updateReopen)
        return shadowOf(app).nextStartedActivity?.component?.className
    }

    @Test @Config(sdk = [28]) fun opensAgainAfterItsOwnUpdate() {
        assertTrue(AppUpdates.reopens)
        assertEquals(MainActivity::class.java.name, replaced("0.8.0"))
    }

    @Test @Config(sdk = [29, 36]) fun staysClosedWhereAndroidForbidsIt() {
        assertFalse(AppUpdates.reopens)
        assertNull(replaced("0.8.0"))
    }

    @Test @Config(sdk = [28]) fun staysClosedAfterAnyOtherInstall() {
        assertNull(replaced(null))
        assertNull(replaced("0.7.9"))
    }

    @Test fun androidFindsTheReceiver() {
        val intent = Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(app.packageName)
        assertEquals(listOf(Reopener::class.java.name), app.packageManager.queryBroadcastReceivers(intent, 0).map { it.activityInfo.name })
    }
}
