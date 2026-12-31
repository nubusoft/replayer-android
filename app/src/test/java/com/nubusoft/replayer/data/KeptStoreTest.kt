// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KeptStoreTest {
    @get:Rule val dir = TemporaryFolder()
    private var limit = 1000L
    private var free = 1_000_000L
    private fun store() = KeptStore(dir.root, { limit }, { free })

    @Test fun keepsAcrossStartsAndCountsWhatItTakes() {
        assertTrue(store().put("nzb", "https://a/1", ByteArray(100) { 7 }))
        val again = store()
        assertArrayEquals(ByteArray(100) { 7 }, again.get("nzb", "https://a/1"))
        assertEquals(100L, again.used)
        assertNull(again.get("parts", "https://a/1"))
        assertFalse(dir.root.walk().any { "a" == it.name || "https" in it.name })
    }

    @Test fun theLeastRecentlyUsedGoesFirst() {
        val s = store()
        for (i in 1..3) { s.put("parts", "$i", ByteArray(300)); Thread.sleep(5) }
        s.get("parts", "1")
        s.put("parts", "4", ByteArray(300))
        assertTrue(s.has("parts", "1") && s.has("parts", "4"))
        assertFalse(s.has("parts", "2"))
        assertTrue(s.used <= limit)
    }

    @Test fun neverAboveMostOfTheFreeSpace() {
        free = 500
        val s = store()
        assertEquals(400L, s.room)
        assertFalse(s.put("parts", "big", ByteArray(401)))
        assertTrue(s.put("parts", "fits", ByteArray(399)))
    }

    @Test fun aLowerLimitAndEmptyingGiveTheRoomBack() {
        val s = store()
        for (i in 1..3) s.put("parts", "$i", ByteArray(300))
        limit = 350
        s.check()
        assertTrue(s.used <= 350)
        s.empty("parts")
        assertEquals(0L, s.used)
        assertEquals(0L, dir.root.walk().filter { it.isFile }.count().toLong())
    }

    @Test fun theOldestGoesFirstWhateverItsKind() {
        val s = store()
        for (kind in listOf(KeptStore.ARTWORK, KeptStore.PARTS, KeptStore.NZBS)) { s.put(kind, "a", ByteArray(300)); Thread.sleep(5) }
        s.get(KeptStore.ARTWORK, "a")
        s.put(KeptStore.ARTWORK, "b", ByteArray(300))
        assertEquals(listOf(600L, 300L, 0L), KeptStore.KINDS.map(s::used))
    }

    @Test fun eachKindIsCountedAndEmptiedByItself() {
        val s = store()
        s.put(KeptStore.ARTWORK, "a", ByteArray(30))
        s.put(KeptStore.ARTWORK, "b", ByteArray(30))
        s.put(KeptStore.NZBS, "a", ByteArray(5))
        assertEquals(listOf(60L, 5L, 0L), KeptStore.KINDS.map(s::used))
        s.empty(KeptStore.ARTWORK)
        assertEquals(listOf(0L, 5L, 0L), KeptStore.KINDS.map(s::used))
        assertEquals(5L, s.used)
        assertTrue(s.has(KeptStore.NZBS, "a"))
    }

    @Test fun emptyingDoesNotCutAFileBeingRead() {
        val s = store()
        s.put(KeptStore.ARTWORK, "a", ByteArray(100) { 7 })
        s.get(KeptStore.ARTWORK, "a") { it.inputStream() }!!.use { open ->
            s.empty(KeptStore.ARTWORK)
            assertArrayEquals(ByteArray(100) { 7 }, open.readBytes())
        }
    }

    @Test fun halfWrittenFilesAndThoseTheSystemDeletedAreForgotten() {
        store().put("parts", "a", ByteArray(10))
        val kept = dir.root.walk().first { it.isFile }
        File(kept.path + ".3").writeBytes(ByteArray(5))
        val s = store()
        assertEquals(10L, s.used)
        kept.delete()
        assertNull(s.get("parts", "a"))
        assertEquals(0L, s.used)
    }
}
