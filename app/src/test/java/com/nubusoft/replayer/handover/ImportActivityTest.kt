// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.handover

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
import com.nubusoft.replayer.MainActivity
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.TestKeyStore
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.handover.FakePrevious.Companion.full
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
import java.util.concurrent.CountDownLatch

/** F147 to F150, as they are seen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi-notouch")
class ImportActivityTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val handover = Handover(context)
    private val previous = FakePrevious(context).full()
    private val restart = ImportActivity.restart
    private val limit = ImportActivity.limit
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
        ImportActivity.limit = limit
    }

    private fun open() {
        // As the previous app does.
        val asked = Intent("com.nubusoft.replayer.action.IMPORT").setPackage(context.packageName)
        assertEquals(ImportActivity::class.java.name, context.packageManager.resolveActivity(asked, 0)?.activityInfo?.name)
        activity = ActivityScenario.launch(asked.setClass(context, ImportActivity::class.java))
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun shown(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    /** Of what isn't on screen: looking at it is what lets the main thread go on. */
    private fun until(done: () -> Boolean) = rule.waitUntil(5_000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes(atLeastOneRootRequired = false); done() }
    private fun wait(text: String) = rule.waitUntil(5_000) { shown(text) }
    private fun press(id: Int) = rule.onNode(hasText(text(id)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
    private fun focused(id: Int) = rule.waitUntil(5_000) { rule.onAllNodes(hasText(text(id)) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
    private fun started(): Intent? = shadowOf(context).nextStartedActivity
    private val staged get() = File(context.filesDir, "handover.json").exists()

    @Test fun `with nothing in Replayer it is taken without a question`() {
        previous.install()
        open()
        until { restarted == 1 }
        assertEquals(true, staged)
        assertEquals("not in place yet", emptyList<String>(), previous.calls)
    }

    /** The previous app answers after all, and everything it gives is read; then a while for anybody who would still take it. */
    private fun late(silent: CountDownLatch) {
        silent.countDown()
        until { Thread.getAllStackTraces().keys.none { it.name == "handover" } }
        rule.waitForIdle()
        assertEquals("nothing taken", 0 to false, restarted to staged)
    }

    /** F147 */
    @Test fun `one that never answers is given up, and what it says later is not taken`() {
        val silent = CountDownLatch(1)
        previous.silent = silent
        previous.install()
        ImportActivity.limit = 300
        open()
        wait(text(R.string.import_failed, text(R.string.import_why_silent)))
        focused(R.string.retry)
        late(silent)
        previous.silent = null
        ImportActivity.limit = limit
        press(R.string.retry)
        until { restarted == 1 }
        assertEquals(true, staged)
    }

    /** F147 */
    @Test fun `waiting for it can be cancelled, and what it says later is not taken`() {
        val silent = CountDownLatch(1)
        previous.silent = silent
        previous.install()
        open()
        until { previous.asked == 1 }
        focused(R.string.cancel)
        press(R.string.cancel)
        leads()
        late(silent)
    }

    private fun closed(): Boolean { var closing = true; runCatching { activity.onActivity { closing = it.isFinishing } }; return closing }
    private fun leads() = until { started()?.component?.className == MainActivity::class.java.name }

    /** F148 */
    @Test fun `with data in Replayer nothing is asked or taken, and it goes on to the app`() {
        previous.install()
        Playback.secrets.setKey(Debrid.TORBOX, "own")
        open()
        leads()
        assertEquals(Triple(0, false, 0), Triple(restarted, staged, previous.asked))
        assertEquals("own", Playback.secrets.key(Debrid.TORBOX))
        assertEquals("nothing was taken", emptyList<String>(), previous.calls)
    }

    @Test fun `an app that isn't the previous Replayer gives nothing, and it can be tried again`() {
        previous.install(FakePrevious.THEIRS)
        open()
        wait(text(R.string.import_failed, text(R.string.import_why_absent)))
        assertEquals(0 to false, restarted to staged)
        previous.install()
        press(R.string.retry)
        until { restarted == 1 }
    }

    @Test fun `once taken it names what is missing and offers to uninstall the previous app, while it is there`() {
        previous.files["secrets.json"] = JSONObject(previous.files.getValue("secrets.json")).put("alldebrid.key", JSONObject.NULL).put("usenet", JSONObject.NULL).toString()
        previous.install()
        handover.stage(handover.read())
        handover.apply()
        open()
        wait(text(R.string.import_done))
        assertEquals(true, shown(text(R.string.import_missing, "AllDebrid, Usenet")))
        focused(R.string.import_uninstall)
        started()
        press(R.string.import_uninstall)
        val asked = started()
        assertEquals(Intent.ACTION_DELETE to "package:${previous.name}", asked?.action to asked?.dataString)
        activity.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        previous.uninstall()
        activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        focused(R.string.close)
        assertEquals(false, shown(text(R.string.import_uninstall)))
        press(R.string.close)
        until { started()?.component?.className == MainActivity::class.java.name }
        assertNull("said once", handover.result())
    }

    @Test fun `the previous app is told once its data is in place, and again when the result is next shown`() {
        previous.install()
        handover.stage(handover.read())
        handover.apply()
        open()
        until { previous.calls == listOf("taken") }
        activity.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        until { previous.calls == listOf("taken", "taken") }
    }

    @Test fun `one that can't be told changes nothing, and another app isn't told`() {
        previous.deaf = true
        previous.install()
        handover.stage(handover.read())
        handover.apply()
        open()
        until { previous.calls.size == 1 }
        focused(R.string.import_uninstall)
        assertEquals(true, shown(text(R.string.import_done)) && handover.result() != null)
        previous.install(FakePrevious.THEIRS)
        handover.tell()
        assertEquals(1, previous.calls.size)
    }

    /** Neither from the setup nor from the previous app. */
    private fun openHere() { activity = ActivityScenario.launch(ImportActivity::class.java) }

    /** B982: nothing but the setup offers it. */
    @Test fun `opened by anything else it takes nothing and leads to the app`() {
        previous.install()
        openHere()
        leads()
        assertEquals(0 to 0, restarted to previous.asked)
    }

    /** B982: the question was asked in the setup, and closing goes back to it. */
    private fun openFromSetup() {
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { a -> a.onActivity(ImportActivity::bring) }
        assertEquals(ImportActivity::class.java.name, started()?.component?.className)
        openHere()
    }

    @Test fun `opened from the first setup it goes straight on, once`() {
        previous.install()
        openFromSetup()
        until { restarted == 1 }
        activity.close()
        handover.apply()
        handover.told()
        openHere()
        leads()
        assertEquals("another opening isn't a yes", 1, restarted)
    }

    @Test fun `from the first setup, what fails or is left goes back to it`() {
        previous.files["library.json"] = "no JSON"
        previous.install()
        openFromSetup()
        wait(text(R.string.import_failed, text(R.string.import_why_unreadable)))
        press(R.string.close)
        activity.onActivity { assertEquals(true, it.isFinishing) }
        assertNull("no second Replayer over it", started())
    }

    /** F150: the app's own page then says how to update it. */
    @Test fun `asked for with one before 1_0_1 it takes nothing and leads to the app`() {
        previous.install(provides = false)
        open()
        leads()
        assertEquals(Triple(0, false, 0), Triple(restarted, staged, previous.asked))
    }
}
