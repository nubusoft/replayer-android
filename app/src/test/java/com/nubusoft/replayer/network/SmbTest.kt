// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** What is above native/smb. The rest needs a server: SmbServerTest. */
class SmbTest {
    private val asked = ArrayList<String>()

    private fun connecting(guest: Boolean, vararg answers: Pair<String, Int>): FailureReason? {
        asked.clear()
        val given = answers.toMap()
        return try {
            connectSmb(given.keys.map { it.substringBefore('/') }.distinct(), guest) { address, version -> asked += "$address/${"%x".format(version)}"; given.getValue("$address/${"%x".format(version)}") }
            null
        } catch (e: NetworkFailure) { e.reason }
    }

    /** F132: a user asks for all from 2.0.2 to 3.1.1 at once. */
    @Test fun `a user connects once`() {
        assertEquals(null, connecting(false, "a/0" to 0))
        assertEquals(FailureReason.SIGNIN, connecting(false, "a/0" to SmbNative.SIGN_IN, "b/0" to 0))
        assertEquals(FailureReason.PROTOCOL, connecting(false, "a/0" to SmbNative.REFUSED))
        assertEquals(null, connecting(false, "a/0" to SmbNative.UNREACHABLE, "b/0" to 0))
        assertEquals(FailureReason.UNREACHABLE, connecting(false, "a/0" to SmbNative.UNREACHABLE))
    }

    @Test fun `a guest goes down from 3_0_2`() {
        assertEquals(null, connecting(true, "a/302" to 0))
        assertEquals(null, connecting(true, "a/302" to SmbNative.REFUSED, "a/300" to SmbNative.REFUSED, "a/2" to 0))
        assertEquals(listOf("a/302", "a/300", "a/2"), asked)
        assertEquals(FailureReason.PROTOCOL, connecting(true, "a/302" to SmbNative.REFUSED, "a/300" to SmbNative.REFUSED, "a/2" to SmbNative.REFUSED))
        assertEquals(FailureReason.PATH, connecting(true, "a/302" to SmbNative.NOT_FOUND))
        assertEquals(null, connecting(true, "a/302" to SmbNative.UNREACHABLE, "b/302" to 0))
        assertEquals(listOf("a/302", "b/302"), asked)
    }

    @Test fun `each failure is one of the closed set`() = assertEquals(
        listOf(FailureReason.UNREACHABLE, FailureReason.PATH, FailureReason.DENIED, FailureReason.PROTOCOL, FailureReason.OTHER, FailureReason.SIGNIN, FailureReason.TOO_LARGE, FailureReason.OTHER),
        (-1 downTo -8).map(::smbReason),
    )

    /** F135 */
    @Test fun `a path goes nowhere else`() {
        assertEquals("", String(smbPath(emptyList())))
        assertEquals("ñ/a.mkv", String(smbPath(listOf(FileName("ñ"), FileName("a.mkv")))))
        for (bad in listOf("", ".", "..", "a/b", "a\\b", "a\u0000b"))
            assertEquals(FailureReason.PATH, assertThrows(NetworkFailure::class.java) { smbPath(listOf(FileName(bad))) }.reason)
    }
}
