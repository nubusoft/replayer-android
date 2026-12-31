// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.network.okhttp.asNetworkClient
import com.nubusoft.replayer.net.USER_AGENT
import okhttp3.OkHttpClient
import okio.Buffer
import okio.buffer
import okio.source

/**
 * What Coil asks for its pictures: [KeptStore] first, then [network]. Coil's own disk cache is off, as its size is fixed when
 * it is built and it can't share a limit: here artwork, NZBs and parts of films are one list, and the oldest goes first.
 */
class KeptPictures(private val store: () -> KeptStore, private val network: NetworkClient) : NetworkClient {
    override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T {
        // By its address, for good: TMDB gives a picture that changes another one.
        store().get(KeptStore.ARTWORK, request.url) { it.source().buffer() }?.let { kept -> return kept.use { block(NetworkResponse(body = NetworkResponseBody(it))) } }
        return network.executeRequest(request) { response ->
            val body = response.body
            if (response.code != 200 || body == null) return@executeRequest block(response)
            val bytes = Buffer()
            body.use { it.writeTo(bytes) }
            store().put(KeptStore.ARTWORK, request.url, bytes.size) { bytes.copyTo(it) }
            block(response.copy(body = NetworkResponseBody(bytes)))
        }
    }
}

/** OkHttp would say its own name (standard F173). */
internal fun picturesHttp() = OkHttpClient.Builder().addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", USER_AGENT).build()) }.build()

fun imageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
    .components { add(NetworkFetcher.Factory(networkClient = { KeptPictures({ Kept.store }, picturesHttp().asNetworkClient()) })) }
    .diskCache(null)
    .build()
