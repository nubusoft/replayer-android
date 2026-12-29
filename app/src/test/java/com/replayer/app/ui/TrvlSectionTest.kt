// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.replayer.app.trvl.FakeTrvl
import com.replayer.app.trvl.ImportActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class TrvlSectionTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `Settings has it for as long as trvl is installed`() {
        val trvl = FakeTrvl(context).install(provides = false)
        ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity { a -> a.setContentView(ComposeView(a).apply { setContent { ReplayerTheme { TrvlSection() } } }) }
            fun buttons() = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().size
            rule.waitUntil(5_000) { buttons() == 1 }
            rule.onNode(hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
            assertEquals(ImportActivity::class.java.name, shadowOf(context).nextStartedActivity?.component?.className)
            activity.moveToState(Lifecycle.State.STARTED)
            trvl.uninstall()
            activity.moveToState(Lifecycle.State.RESUMED)
            rule.waitUntil(5_000) { rule.waitForIdle(); rule.onAllNodes(hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() }
        }
    }
}
