// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

/**
 * SMB 2 and 3 with libsmb2 (native/smb), signed in by NTLMv2, which never sends the password itself (F132). It signs and encrypts only
 * what the server requires. The first part of the server's path is the share.
 */
internal fun openSmb(server: NetworkServer, wait: FirstAnswer = FirstAnswer()): ServerFiles {
    val end = System.nanoTime() + wait.toConnect() * 1_000_000
    fun left() = ((end - System.nanoTime()) / 1_000_000).toInt()
    if (!SmbNative.available) throw NetworkFailure(FailureReason.OTHER)
    val share = server.folders.firstOrNull() ?: throw NetworkFailure(FailureReason.PATH)
    smbPath(listOf(FileName(share)))
    val guest = server.user.isEmpty()
    val out = LongArray(1)
    connectSmb(addressesOf(server.host, left()), guest) { address, version ->
        val named = if (':' in address) "[$address]" else address
        if (left() <= 0) SmbNative.UNREACHABLE
        else SmbNative.open(
            // It is also the server's name in what is asked of it, where a port has no place.
            (if (server.realPort == Protocol.SMB.port) named else "$named:${server.realPort}").toByteArray(), share.toByteArray(),
            (if (guest) GUEST else server.user).toByteArray(), (if (guest) "" else server.password).toByteArray(), server.domain.toByteArray(),
            version, left(), out,
        )
    }
    return SmbFiles(out[0], server.folders.drop(1).map(::FileName))
}

private const val GUEST = "Guest"

/**
 * Connects to the first of [addresses] that answers. libsmb2 7.0.0 can't be a guest on SMB 3.1.1, where a request has to be signed
 * and a guest has no key for it (mended after that version). So a guest asks for 3.0.2, for 3.0 and then for what is before, each on a
 * connection of its own, as it can't be asked for them all at once without 3.1.1; a user, for all.
 */
internal fun connectSmb(addresses: List<String>, guest: Boolean, connect: (address: String, version: Int) -> Int) {
    for (address in addresses) {
        for (version in if (guest) SmbNative.GUEST_VERSIONS else listOf(SmbNative.ANY)) {
            val result = connect(address, version)
            if (result >= 0) return
            if (result == SmbNative.UNREACHABLE) break
            if (result != SmbNative.REFUSED) throw NetworkFailure(smbReason(result))
            if (version == SmbNative.ANY || version == SmbNative.GUEST_VERSIONS.last()) throw NetworkFailure(FailureReason.PROTOCOL)
        }
    }
    throw NetworkFailure(FailureReason.UNREACHABLE)
}

internal fun smbReason(result: Int) = when (result) {
    SmbNative.UNREACHABLE -> FailureReason.UNREACHABLE
    SmbNative.NOT_FOUND -> FailureReason.PATH
    SmbNative.NO_PERMISSION -> FailureReason.DENIED
    SmbNative.REFUSED -> FailureReason.PROTOCOL
    SmbNative.SIGN_IN -> FailureReason.SIGNIN
    SmbNative.TOO_LARGE -> FailureReason.TOO_LARGE
    else -> FailureReason.OTHER
}

private fun check(result: Int) = if (result < 0) throw NetworkFailure(smbReason(result)) else result

/** From the share, by its parts: `/` separates them, and `\` on the wire. One that would go elsewhere is nowhere. */
internal fun smbPath(parts: List<FileName>): ByteArray {
    if (parts.any { p -> p.text.let { it.isEmpty() || it == "." || it == ".." || it.any { c -> c in "/\\\u0000" } } }) throw NetworkFailure(FailureReason.PATH)
    return parts.joinToString("/") { it.text }.toByteArray()
}

/** [start]: the starting folder, from the share. */
private class SmbFiles(private val client: Long, private val start: List<FileName>) : ServerFiles {
    private val held = Held({ SmbNative.stop(client) }, { SmbNative.free(client) })

    override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer): List<ServerEntry> = held.use {
        val out = arrayOfNulls<ByteArray>(1)
        check(SmbNative.list(client, smbPath(start + folder), most, wait.left().toInt(), LIST_TIMEOUT_MS.toInt(), out))
        nativeEntries(out[0] ?: throw NetworkFailure(FailureReason.OTHER))
    }

    override fun read(file: List<FileName>, position: Long, length: Long?): ServerRead {
        val path = smbPath(start + file)
        val out = LongArray(2)
        held.enter() // until the file is freed
        val result = SmbNative.openFile(client, path, READ_TIMEOUT_MS.toInt(), out)
        if (result < 0) { held.leave(); check(result) }
        val open = Held({ SmbNative.stopFile(out[0]) }, { SmbNative.freeFile(out[0]); held.leave() })
        return OpenFileRead(open, out[1], position, length) { at, to, offset, n -> check(SmbNative.read(out[0], at, to, offset, n, READ_TIMEOUT_MS.toInt())) }
    }

    override val heard get() = runCatching { held.use { SmbNative.heard(client) } }.getOrDefault(0)
    override fun close() = held.close()
}

/** native/smb/jni.c. What is below 0 is a failure, one of these (client.h). */
internal object SmbNative {
    const val UNREACHABLE = -1
    const val NOT_FOUND = -2
    const val NO_PERMISSION = -3
    const val REFUSED = -4
    const val SIGN_IN = -6
    const val TOO_LARGE = -7

    /** libsmb2's own numbers (smb2_negotiate_version): 2.0.2 to 3.1.1; and 3.0.2, 3.0, and 2.0.2 with 2.1. */
    const val ANY = 0
    val GUEST_VERSIONS = listOf(0x0302, 0x0300, 2)

    /** False on an ABI the app has no native code for. */
    val available: Boolean by lazy { runCatching { System.loadLibrary("replayer_smb") }.isSuccess }

    @JvmStatic external fun open(server: ByteArray, share: ByteArray, user: ByteArray, password: ByteArray, domain: ByteArray, version: Int, timeoutMs: Int, out: LongArray): Int
    @JvmStatic external fun stop(client: Long)
    @JvmStatic external fun free(client: Long)
    @JvmStatic external fun heard(client: Long): Long
    @JvmStatic external fun list(client: Long, path: ByteArray, most: Int, firstMs: Int, timeoutMs: Int, out: Array<ByteArray?>): Int
    @JvmStatic external fun openFile(client: Long, path: ByteArray, timeoutMs: Int, out: LongArray): Int
    @JvmStatic external fun read(file: Long, position: Long, to: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int
    @JvmStatic external fun stopFile(file: Long)
    @JvmStatic external fun freeFile(file: Long)
}
