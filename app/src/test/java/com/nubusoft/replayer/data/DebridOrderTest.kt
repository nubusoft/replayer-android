// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.debrid.DebridException
import com.nubusoft.replayer.debrid.Unlocker
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B698: a link goes through the user's debrid services until one gives a link to play. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class DebridOrderTest {
    private val asked = mutableListOf<Debrid>()
    private val before = Playback.unlocker
    private var answers = emptyMap<Debrid, () -> String>()

    @Before fun setUp() {
        TestKeyStore.install()
        Playback.secrets = Secrets(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("debrid-test", Context.MODE_PRIVATE))
        Debrid.entries.forEach { Playback.secrets.setKey(it, "key") }
        Playback.unlocker = { d, _ ->
            object : Unlocker {
                override fun unlock(link: String): String { asked += d; return answers.getValue(d)() }
                override fun account() = true
            }
        }
    }

    @After fun tearDown() { Playback.unlocker = before }

    private fun fails(code: String, unsupported: Boolean = false): () -> String = { throw DebridException(code, null, unsupported) }
    private fun answers(first: () -> String, second: () -> String) { asked.clear(); answers = mapOf(Debrid.ALLDEBRID to first, Debrid.TORBOX to second) }
    private val gives = { "https://cdn.test/film.mkv" }
    private val refuses = fails("LINK_HOST_NOT_SUPPORTED", unsupported = true)
    private fun code(uri: String) = assertThrows(DebridException::class.java) { Playback.resolve(uri) }.code

    @Test fun `any failure goes on to the next service`() {
        for (failure in listOf(refuses, fails("AUTH_BAD_APIKEY"), fails("NETWORK"), fails("LINK_DOWN"))) {
            answers(failure, gives)
            val link = Playback.resolve(HOSTER)
            assertEquals("https://cdn.test/film.mkv" to "TorBox", link.url to link.via)
            assertEquals(Debrid.entries, asked)
        }
        answers(gives, gives)
        assertEquals("AllDebrid", Playback.resolve(HOSTER).via)
        assertEquals("the second isn't asked", listOf(Debrid.ALLDEBRID), asked)
    }

    @Test fun `if all fail, the error is the first one's`() {
        answers(fails("AUTH_BAD_APIKEY"), fails("NETWORK"))
        assertEquals("AUTH_BAD_APIKEY", code(HOSTER))
        assertEquals("AUTH_BAD_APIKEY", code(PLAIN))
        // One that only doesn't take the link has nothing to say that helps.
        answers(refuses, fails("NETWORK"))
        assertEquals("NETWORK", code(HOSTER))
    }

    @Test fun `what none takes plays as it is, but not a hoster's`() {
        answers(refuses, refuses)
        assertEquals(PLAIN, Playback.resolve(PLAIN).url)
        assertNull(Playback.resolve(PLAIN).via)
        assertEquals("LINK_HOST_NOT_SUPPORTED", code(HOSTER))
        Debrid.entries.forEach { Playback.secrets.setKey(it, null) }
        assertEquals(Playback.NO_DEBRID, code(HOSTER))
        assertEquals(PLAIN, Playback.resolve(PLAIN).url)
    }

    private companion object {
        const val HOSTER = "https://1fichier.com/?abc"
        const val PLAIN = "https://host.test/film.mkv"
    }
}
