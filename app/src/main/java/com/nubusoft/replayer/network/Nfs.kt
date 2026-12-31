// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

/**
 * NFS with libnfs (native/nfs), version 4 first and then 3 (F132). There is no sign-in: the server is told the numbers of the
 * user and group Android runs the app as, libnfs's own default, so it has to let anybody read. Version 3's mount port
 * comes from the server's port mapper.
 */
internal fun openNfs(server: NetworkServer, wait: FirstAnswer = FirstAnswer()): ServerFiles = openNfs(server, mountPort = 0, wait)

/** [mountPort]: instead of asking the port mapper, for tests. */
internal fun openNfs(server: NetworkServer, mountPort: Int, wait: FirstAnswer = FirstAnswer()): ServerFiles {
    val end = System.nanoTime() + wait.toConnect() * 1_000_000
    fun left() = ((end - System.nanoTime()) / 1_000_000).toInt()
    if (!NfsNative.available) throw NetworkFailure(FailureReason.OTHER)
    val path = nfsPath(server.folders.map(::FileName))
    val out = LongArray(1)
    mountNfs(addressesOf(server.host, left())) { address, version ->
        if (left() <= 0) NfsNative.UNREACHABLE
        else NfsNative.open(address.toByteArray(), server.realPort, mountPort, version, path, left(), out)
    }
    return nfsFiles(out[0])
}

/** [client]: one that NfsNative.open gave. */
internal fun nfsFiles(client: Long): ServerFiles = NfsFiles(client)

/**
 * Mounts the first of [addresses] that answers, with the version it takes. A server that refuses this app's port (there is none
 * below 1024 for an app) can't be told from one without that export, nor always from one without that folder: all are NFS_PORT.
 */
internal fun mountNfs(addresses: List<String>, mount: (address: String, version: Int) -> Int) {
    for (address in addresses) {
        val four = mount(address, 4)
        if (four >= 0) return
        // Version 3 is at the same port.
        if (four == NfsNative.UNREACHABLE) continue
        val three = mount(address, 3)
        if (three >= 0) return
        throw NetworkFailure(
            when {
                listOf(four, three).any { it == NfsNative.NOT_FOUND || it == NfsNative.NO_PERMISSION } -> FailureReason.NFS_PORT
                // Only version 3 there, and it takes no call to mount or to read from this client.
                four == NfsNative.REFUSED && three == NfsNative.REFUSED -> FailureReason.NFS_PORT
                four == NfsNative.REFUSED -> nfsReason(three)
                else -> FailureReason.OTHER
            },
        )
    }
    throw NetworkFailure(FailureReason.UNREACHABLE)
}

/** What a failure is once mounted. */
internal fun nfsReason(result: Int) = when (result) {
    NfsNative.UNREACHABLE -> FailureReason.UNREACHABLE
    NfsNative.NOT_FOUND -> FailureReason.PATH
    NfsNative.NO_PERMISSION -> FailureReason.DENIED
    NfsNative.TOO_LARGE -> FailureReason.TOO_LARGE
    else -> FailureReason.OTHER
}

private fun check(result: Int) = if (result < 0) throw NetworkFailure(nfsReason(result)) else result

/** As libnfs takes it: from the root, by its parts. One that would go elsewhere is nowhere. */
internal fun nfsPath(parts: List<FileName>): ByteArray {
    if (parts.any { p -> p.text.let { it.isEmpty() || it == "." || it == ".." } || p.bytes().any { it == '/'.code.toByte() || it == 0.toByte() } }) throw NetworkFailure(FailureReason.PATH)
    if (parts.isEmpty()) return byteArrayOf('/'.code.toByte())
    return parts.fold(ByteArray(0)) { path, part -> path + '/'.code.toByte() + part.bytes() }
}

private class NfsFiles(private val client: Long) : ServerFiles {
    private val held = Held({ NfsNative.stop(client) }, { NfsNative.free(client) })

    override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer): List<ServerEntry> = held.use {
        val out = arrayOfNulls<ByteArray>(1)
        check(NfsNative.list(client, nfsPath(folder), most, wait.left().toInt(), LIST_TIMEOUT_MS.toInt(), out))
        nativeEntries(out[0] ?: throw NetworkFailure(FailureReason.OTHER))
    }

    override fun read(file: List<FileName>, position: Long, length: Long?): ServerRead {
        val path = nfsPath(file)
        val out = LongArray(2)
        held.enter() // until the file is freed
        val result = NfsNative.openFile(client, path, READ_TIMEOUT_MS.toInt(), out)
        if (result < 0) { held.leave(); check(result) }
        val open = Held({ NfsNative.stopFile(out[0]) }, { NfsNative.freeFile(out[0]); held.leave() })
        return OpenFileRead(open, out[1], position, length) { at, to, offset, n -> check(NfsNative.read(out[0], at, to, offset, n, READ_TIMEOUT_MS.toInt())) }
    }

    override val heard get() = runCatching { held.use { NfsNative.heard(client) } }.getOrDefault(0)
    override fun close() = held.close()
}

/** native/nfs/jni.c. What is below 0 is a failure, one of these (client.h). */
internal object NfsNative {
    const val UNREACHABLE = -1
    const val NOT_FOUND = -2
    const val NO_PERMISSION = -3
    const val REFUSED = -4
    const val TOO_LARGE = -7

    /** False on an ABI the app has no native code for. */
    val available: Boolean by lazy { runCatching { System.loadLibrary("replayer_nfs") }.isSuccess }

    @JvmStatic external fun open(server: ByteArray, port: Int, mountPort: Int, version: Int, path: ByteArray, timeoutMs: Int, out: LongArray): Int
    @JvmStatic external fun stop(client: Long)
    @JvmStatic external fun free(client: Long)
    @JvmStatic external fun heard(client: Long): Long
    @JvmStatic external fun list(client: Long, path: ByteArray, most: Int, firstMs: Int, timeoutMs: Int, out: Array<ByteArray?>): Int
    @JvmStatic external fun openFile(client: Long, path: ByteArray, timeoutMs: Int, out: LongArray): Int
    @JvmStatic external fun read(file: Long, position: Long, to: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int
    @JvmStatic external fun stopFile(file: Long)
    @JvmStatic external fun freeFile(file: Long)
}
