// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** B485: a device in Mexican Spanish or in French changes nothing of what is asked. */
class AskedLanguageTest {
    @Test fun othersAreAskedInTheAppsLanguage() {
        assertEquals("es-ES", askedLanguage("es"))
        assertEquals("en-US", askedLanguage("en"))
    }
}
