// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import coil3.network.HttpException
import coil3.network.NetworkClient
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class KeptPicturesTest {
    @get:Rule val dir = TemporaryFolder()
    private val url = "https://example.org/poster.jpg"
    private var code = 200
    private var asked = 0
    private var online = true

    private val network = object : NetworkClient {
        override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T {
            asked++
            if (!online) throw IOException("offline")
            return block(NetworkResponse(code = code, body = NetworkResponseBody(Buffer().writeUtf8("picture"))))
        }
    }

    private fun load(store: KeptStore) = runBlocking {
        KeptPictures({ store }, network).executeRequest(NetworkRequest(url)) { r ->
            if (r.code != 200) throw HttpException(r)
            Buffer().also { r.body!!.writeTo(it) }.readUtf8()
        }
    }

    @Test fun `a picture is asked for once, and is there without a connection`() {
        val store = KeptStore(dir.root, { 1000 }, { 1_000_000 })
        assertEquals("picture", load(store))
        online = false
        assertEquals("picture", load(store))
        assertEquals(1, asked)
        assertEquals(7L, store.used(KeptStore.ARTWORK))
        store.empty(KeptStore.ARTWORK)
        assertThrows(IOException::class.java) { load(store) }
    }

    @Test fun `a refusal is not kept as if it were a picture`() {
        val store = KeptStore(dir.root, { 1000 }, { 1_000_000 })
        code = 404
        assertThrows(HttpException::class.java) { load(store) }
        assertFalse(store.has(KeptStore.ARTWORK, url))
    }

    @Test fun `one that does not fit is still shown`() {
        val store = KeptStore(dir.root, { 3 }, { 1_000_000 })
        assertEquals("picture", load(store))
        assertTrue(store.used == 0L)
    }
}
