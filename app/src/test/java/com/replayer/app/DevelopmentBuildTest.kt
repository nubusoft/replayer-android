// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** F8: a development build is another app beside the released one. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DevelopmentBuildTest {
    @Test fun `it has its own id and name`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("com.replayer.app.dev", context.packageName)
        assertEquals("Replayer dev", context.applicationInfo.loadLabel(context.packageManager).toString())
    }

    @Test fun `its icon and banner are marked`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationInfo
        assertEquals(listOf("ic_launcher_dev", "banner_dev"), listOf(app.icon, app.banner).map(context.resources::getResourceEntryName))
    }
}
