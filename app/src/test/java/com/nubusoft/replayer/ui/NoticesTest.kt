// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** B490: what is in the APK, each part with its authors and its licence whole. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class NoticesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `each part opens its licence, and none is there for nothing`() {
        for (n in NOTICES) assertTrue(n.name, n.texts.isNotEmpty() && n.texts.all { t -> licenceParagraphs(context, n.copy(texts = listOf(t))).isNotEmpty() })
        assertEquals(NOTICES.flatMap { it.texts }.toSet(), context.assets.list("licences")!!.map { it.removeSuffix(".txt") }.toSet())
        assertEquals("its own", File("../LICENSE").readText(), context.assets.open("licences/GPL-3.0.txt").bufferedReader().readText())
    }

    @Test fun `each part names its authors`() {
        assertEquals("the year it was built in", "© ${BuildConfig.BUILD_YEAR} the Replayer authors", NOTICES.first().copyright)
        assertTrue("${BuildConfig.BUILD_YEAR}", BuildConfig.BUILD_YEAR >= 2026)
        assertEquals(listOf("In libsqliteJni.so: SQLite", "In OkHttp: the Public Suffix List"), NOTICES.filter { it.copyright.isEmpty() }.map { it.name })
    }

    /** A new version may bring other authors, parts or terms: looked at when it changes. */
    @Test fun `the versions are the ones built in`() {
        val versions = Regex("""(?m)^([\w-]+) = "([^"]+)"$""").findAll(File("../gradle/libs.versions.toml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        for ((key, name) in mapOf(
            "libmpv" to "libmpv-android", "libass" to "libass-android", "media3" to "AndroidX Media3", "media3-ffmpeg" to "Jellyfin", "kotlin" to "Kotlin standard", "coroutines" to "kotlinx.coroutines",
            "bouncycastle" to "Bouncy Castle", "sshj" to "sshj", "nanohttpd" to "NanoHTTPD", "commonsNet" to "Apache Commons Net", "zxing" to "ZXing", "coil" to "Coil", "jacksonCore" to "Jackson core",
        )) assertTrue("$name ${versions[key]}", NOTICES.single { it.name.startsWith(name) }.name.contains(" ${versions.getValue(key)}"))
    }

    @Test fun `the versions of libmpv's FFmpeg are those of its build`() {
        val sources = Regex("""/(ffmpeg|mbedtls|dav1d|libxml2)-([\d.]+)\.tar""").findAll(File("../native/ffmpeg/Dockerfile").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        for ((source, name) in mapOf("ffmpeg" to "FFmpeg", "mbedtls" to "In FFmpeg’s libraries and libmpv.so: Mbed TLS", "dav1d" to "In FFmpeg’s libraries: dav1d", "libxml2" to "In FFmpeg’s libraries and libmpv.so: libxml2")) {
            assertTrue(name, NOTICES.any { it.name.startsWith("$name ${sources.getValue(source)}") })
        }
    }
}
