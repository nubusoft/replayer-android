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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

private class StubTrvl(context: Context, private val body: suspend ((Float) -> Unit) -> Unit) : LastTrvl(context) {
    override suspend fun install(progress: (Float) -> Unit) = body(progress)
}

/** F147 to F150, as they are seen. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi-notouch")
class ImportActivityTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val handover = Handover(context)
    private val trvl = FakeTrvl(context).released()
    private val restart = ImportActivity.restart
    private val lastTrvl = ImportActivity.lastTrvl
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
        ImportActivity.lastTrvl = lastTrvl
        ImportActivity.limit = limit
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
    private fun until(done: () -> Boolean) = rule.waitUntil(5_000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes(atLeastOneRootRequired = false); done() }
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
        assertEquals("not in place yet", emptyList<String>(), trvl.calls)
    }

    /** trvl answers after all, and everything it gives is read; then a while for anybody who would still take it. */
    private fun late(silent: CountDownLatch) {
        silent.countDown()
        until { Thread.getAllStackTraces().keys.none { it.name == "handover" } }
        rule.waitForIdle()
        assertEquals("nothing taken", 0 to false, restarted to staged)
    }

    /** F147 */
    @Test fun `a trvl that never answers is given up, and what it says later is not taken`() {
        val silent = CountDownLatch(1)
        trvl.silent = silent
        trvl.install()
        ImportActivity.limit = 300
        open()
        wait(text(R.string.import_failed, text(R.string.import_why_silent)))
        focused(R.string.retry)
        late(silent)
        trvl.silent = null
        ImportActivity.limit = limit
        press(R.string.retry)
        until { restarted == 1 }
        assertEquals(true, staged)
    }

    /** F147 */
    @Test fun `waiting for trvl can be cancelled, and what it says later is not taken`() {
        val silent = CountDownLatch(1)
        trvl.silent = silent
        trvl.install()
        open()
        until { trvl.asked == 1 }
        focused(R.string.cancel)
        press(R.string.cancel)
        leads()
        late(silent)
    }

    private fun closed(): Boolean { var closing = true; runCatching { activity.onActivity { closing = it.isFinishing } }; return closing }
    private fun leads() = until { started()?.component?.className == MainActivity::class.java.name }

    /** F148 */
    @Test fun `with data in Replayer nothing is asked or taken, and it goes on to the app`() {
        trvl.install()
        Playback.secrets.setKey(Debrid.TORBOX, "own")
        open()
        leads()
        assertEquals(Triple(0, false, 0), Triple(restarted, staged, trvl.asked))
        assertEquals("own", Playback.secrets.key(Debrid.TORBOX))
        assertEquals("nothing was taken", emptyList<String>(), trvl.calls)
    }

    @Test fun `with data in Replayer trvl isn't updated either`() {
        trvl.install(provides = false)
        Playback.secrets.setKey(Debrid.TORBOX, "own")
        var updated = 0
        ImportActivity.lastTrvl = { StubTrvl(it) { updated++ } }
        openFromSetup()
        until { closed() }
        assertEquals(0 to false, updated to staged)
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

    @Test fun `trvl is told once its data is in place, and again when the result is next shown`() {
        trvl.install()
        handover.stage(handover.read())
        handover.apply()
        open()
        until { trvl.calls == listOf("taken") }
        activity.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        until { trvl.calls == listOf("taken", "taken") }
    }

    @Test fun `a trvl that can't be told changes nothing, and another app isn't told`() {
        trvl.deaf = true
        trvl.install()
        handover.stage(handover.read())
        handover.apply()
        open()
        until { trvl.calls.size == 1 }
        focused(R.string.import_uninstall)
        assertEquals(true, shown(text(R.string.import_done)) && handover.result() != null)
        trvl.install(FakeTrvl.THEIRS)
        handover.tell()
        assertEquals(1, trvl.calls.size)
    }

    /** Neither from the setup nor from trvl. */
    private fun openHere() { activity = ActivityScenario.launch(ImportActivity::class.java) }

    @Test fun `a trvl that hands nothing over is updated first, and then taken`() {
        trvl.install(provides = false)
        val asked = CompletableDeferred<(Float) -> Unit>()
        val done = CompletableDeferred<Unit>()
        ImportActivity.lastTrvl = { StubTrvl(it) { p -> asked.complete(p); done.await() } }
        openFromSetup()
        wait(text(R.string.update_downloading))
        focused(R.string.cancel)
        until { asked.isCompleted }
        asked.getCompleted()(1f)
        wait(text(R.string.update_installing))
        trvl.install()
        done.complete(Unit)
        until { restarted == 1 }
        assertEquals(true, staged)
    }

    @Test fun `an update refused says why, and cancelling it goes back to the setup`() {
        trvl.install(provides = false)
        var why = Why.DECLINED
        ImportActivity.lastTrvl = { StubTrvl(it) { throw HandoverRefused(why, "test") } }
        openFromSetup()
        wait(text(R.string.import_failed, text(R.string.import_why_declined)))
        why = Why.DOWNLOAD
        press(R.string.retry)
        wait(text(R.string.import_failed, text(R.string.import_why_download)))
        why = Why.DAMAGED
        press(R.string.retry)
        wait(text(R.string.import_failed, text(R.string.import_why_damaged)))
        ImportActivity.lastTrvl = { StubTrvl(it) { CompletableDeferred<Unit>().await() } }
        press(R.string.retry)
        wait(text(R.string.update_downloading))
        press(R.string.cancel)
        activity.onActivity { assertEquals(true, it.isFinishing) }
        assertEquals(0 to false, restarted to staged)
    }

    /** B982: nothing but the setup offers it. */
    @Test fun `opened by anything else it takes nothing and leads to the app`() {
        trvl.install()
        openHere()
        leads()
        assertEquals(0 to 0, restarted to trvl.asked)
    }

    /** B982: the question was asked in the setup, and closing goes back to it. */
    private fun openFromSetup() {
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { a -> a.onActivity(ImportActivity::bring) }
        assertEquals(ImportActivity::class.java.name, started()?.component?.className)
        openHere()
    }

    @Test fun `opened from the first setup it goes straight on, once`() {
        trvl.install()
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
        trvl.install(provides = false)
        ImportActivity.lastTrvl = { StubTrvl(it) { throw HandoverRefused(Why.DOWNLOAD, "test") } }
        openFromSetup()
        wait(text(R.string.import_failed, text(R.string.import_why_download)))
        press(R.string.close)
        activity.onActivity { assertEquals(true, it.isFinishing) }
        assertNull("no second Replayer over it", started())
    }
}
