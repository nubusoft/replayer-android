// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** What is above native/nfs. The rest needs a server: NfsServerTest. */
class NfsTest {
    private val asked = ArrayList<String>()

    /** What each version answers at each address: 0 mounted, or a failure. */
    private fun mounting(vararg answers: Pair<String, Int>): FailureReason? {
        asked.clear()
        val given = answers.toMap()
        return try {
            mountNfs(given.keys.map { it.substringBefore('/') }.distinct()) { address, version -> asked += "$address/$version"; given.getValue("$address/$version") }
            null
        } catch (e: NetworkFailure) { e.reason }
    }

    /** F132: version 4 first, then 3; an address that says nothing isn't asked for the other. */
    @Test fun `mounts with version 4 and then with 3`() {
        assertEquals(null, mounting("a/4" to 0))
        assertEquals(null, mounting("a/4" to NfsNative.REFUSED, "a/3" to 0))
        assertEquals(listOf("a/4", "a/3"), asked)
        assertEquals(null, mounting("a/4" to NfsNative.NOT_FOUND, "a/3" to 0))
        assertEquals(null, mounting("a/4" to NfsNative.UNREACHABLE, "b/4" to 0))
        assertEquals(listOf("a/4", "b/4"), asked)
        assertEquals(FailureReason.UNREACHABLE, mounting("a/4" to NfsNative.UNREACHABLE))
    }

    /** F132: a refused export and a missing one are the same failure. */
    @Test fun `an export that is refused or missing is NFS_PORT`() {
        for (four in listOf(NfsNative.NOT_FOUND, NfsNative.NO_PERMISSION)) for (three in -5..-1)
            assertEquals(FailureReason.NFS_PORT, mounting("a/4" to four, "a/3" to three))
        for (three in listOf(NfsNative.NOT_FOUND, NfsNative.NO_PERMISSION, NfsNative.REFUSED))
            assertEquals(FailureReason.NFS_PORT, mounting("a/4" to NfsNative.REFUSED, "a/3" to three))
        // Only version 3, and no way to its port mapper.
        assertEquals(FailureReason.UNREACHABLE, mounting("a/4" to NfsNative.REFUSED, "a/3" to NfsNative.UNREACHABLE))
        assertEquals(FailureReason.OTHER, mounting("a/4" to -5, "a/3" to NfsNative.UNREACHABLE))
    }

    @Test fun `each failure is one of the closed set`() {
        assertEquals(
            listOf(FailureReason.UNREACHABLE, FailureReason.PATH, FailureReason.DENIED, FailureReason.OTHER, FailureReason.OTHER, FailureReason.OTHER, FailureReason.TOO_LARGE),
            listOf(NfsNative.UNREACHABLE, NfsNative.NOT_FOUND, NfsNative.NO_PERMISSION, NfsNative.REFUSED, -5, -99, NfsNative.TOO_LARGE).map(::nfsReason),
        )
    }

    /** F135: names are bytes, and none leads out of its folder. */
    @Test fun `a path keeps its bytes and goes nowhere else`() {
        assertEquals("/", String(nfsPath(emptyList())))
        val odd = byteArrayOf(0x61, 0xff.toByte())
        assertArrayEquals("/ñ/".toByteArray() + odd, nfsPath(listOf(FileName("ñ"), FileName(odd))))
        for (bad in listOf("", ".", "..", "a/b", "a\u0000b"))
            assertEquals(FailureReason.PATH, assertThrows(NetworkFailure::class.java) { nfsPath(listOf(FileName(bad))) }.reason)
    }

    @Test fun `reads the entries`() {
        fun entry(kind: Int, size: Long, name: ByteArray, changed: Long = 0) = java.nio.ByteBuffer.allocate(19 + name.size).put(kind.toByte()).putLong(size).putLong(changed).putShort(name.size.toShort()).put(name).array()
        val read = nativeEntries(entry(1, 4096, "Año".toByteArray()) + entry(0, 5_368_709_120, "a.mkv".toByteArray(), 1_600_000_000) + entry(0, -1, byteArrayOf(0xff.toByte())))
        assertEquals(listOf("Año true null", "a.mkv false 5368709120", "\uFFFD false null"), read.map { "${it.name.text} ${it.folder} ${it.size}" })
        assertEquals(listOf(null, 1_600_000_000L, null), read.map { it.changed })
        assertEquals(emptyList<ServerEntry>(), nativeEntries(ByteArray(0)))
        // B915: it is what they take in memory that counts.
        val one = entry(0, 1, "a.mkv".toByteArray())
        fun many(n: Int) = ByteArray(n * one.size) { one[it % one.size] }
        assertEquals(200_000, nativeEntries(many(200_000)).size)
        assertEquals(FailureReason.TOO_LARGE, assertThrows(NetworkFailure::class.java) { nativeEntries(many(400_000)) }.reason)
    }
}
