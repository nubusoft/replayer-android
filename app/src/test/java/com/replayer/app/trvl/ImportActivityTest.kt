// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.trvl

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.replayer.app.MainActivity
import com.replayer.app.R
import com.replayer.app.data.Playback
import com.replayer.app.data.Secrets
import com.replayer.app.data.TestKeyStore
import com.replayer.app.debrid.Debrid
import com.replayer.app.trvl.FakeTrvl.Companion.released
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** F147 to F149, as they are seen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi-notouch")
class ImportActivityTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val handover = Handover(context)
    private val trvl = FakeTrvl(context).released()
    private val restart = ImportActivity.restart
    private var restarted = 0
    private lateinit var activity: ActivityScenario<ImportActivity>

    @Before fun start() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        TestKeyStore.install()
        Playback.secrets = Secrets(context.getSharedPreferences("secrets", Context.MODE_PRIVATE))
        ImportActivity.restart = { restarted++ }
    }

    @After fun end() {
        activity.close()
        ImportActivity.restart = restart
    }

    private fun open() {
        // As trvl does.
        val asked = Intent("com.replayer.app.action.IMPORT_FROM_TRVL").setPackage(context.packageName)
        assertEquals(ImportActivity::class.java.name, context.packageManager.resolveActivity(asked, 0)?.activityInfo?.name)
        activity = ActivityScenario.launch(asked.setClass(context, ImportActivity::class.java))
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun shown(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    /** Of what isn't on screen: looking at it is what lets the main thread go on. */
    private fun until(done: () -> Boolean) = rule.waitUntil(5_000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes(); done() }
    private fun wait(text: String) = rule.waitUntil(5_000) { shown(text) }
    private fun press(id: Int) = rule.onNode(hasText(text(id)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
    private fun focused(id: Int) = rule.waitUntil(5_000) { rule.onAllNodes(hasText(text(id)) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
    private fun started(): Intent? = shadowOf(context).nextStartedActivity
    private val staged get() = File(context.filesDir, "handover.json").exists()

    @Test fun `with nothing in Replayer it is taken without a question`() {
        trvl.install()
        open()
        until { restarted == 1 }
        assertEquals(true, staged)
    }

    @Test fun `with data in Replayer it asks, saying what each holds, and Keep changes nothing`() {
        trvl.install()
        Playback.secrets.setKey(Debrid.TORBOX, "own")
        open()
        wait(text(R.string.import_question))
        assertEquals(true, shown(text(R.string.import_counts, "trvl", 5, 1, 2, 2)) && shown(text(R.string.import_counts, "Replayer", 1, 0, 0, 0)))
        focused(R.string.import_keep)
        started()
        press(R.string.import_keep)
        until { started()?.component?.className == MainActivity::class.java.name }
        assertEquals(0 to false, restarted to staged)
        assertEquals("own", Playback.secrets.key(Debrid.TORBOX))
    }

    @Test fun `trvl's data chosen is taken`() {
        trvl.install()
        Playback.secrets.setKey(Debrid.TORBOX, "own")
        open()
        wait(text(R.string.import_question))
        press(R.string.import_use_trvl)
        until { restarted == 1 }
        assertEquals(true, staged)
    }

    @Test fun `an app that isn't trvl gives nothing, and it can be tried again`() {
        trvl.install(FakeTrvl.THEIRS)
        open()
        wait(text(R.string.import_failed, text(R.string.import_why_absent)))
        assertEquals(0 to false, restarted to staged)
        trvl.install()
        press(R.string.retry)
        until { restarted == 1 }
    }

    @Test fun `once taken it names what is missing and offers to uninstall trvl, while it is there`() {
        trvl.files["secrets.json"] = JSONObject(trvl.files.getValue("secrets.json")).put("alldebrid.key", JSONObject.NULL).put("usenet", JSONObject.NULL).toString()
        trvl.install()
        handover.stage(handover.read())
        handover.apply()
        open()
        wait(text(R.string.import_done))
        assertEquals(true, shown(text(R.string.import_missing, "AllDebrid, Usenet")))
        focused(R.string.import_uninstall)
        started()
        press(R.string.import_uninstall)
        val asked = started()
        assertEquals(Intent.ACTION_DELETE to "package:${trvl.name}", asked?.action to asked?.dataString)
        activity.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        trvl.uninstall()
        activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        focused(R.string.close)
        assertEquals(false, shown(text(R.string.import_uninstall)))
        press(R.string.close)
        until { started()?.component?.className == MainActivity::class.java.name }
        assertNull("said once", handover.result())
    }
}
