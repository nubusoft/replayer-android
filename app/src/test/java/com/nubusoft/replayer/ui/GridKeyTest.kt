// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.Library
import org.junit.Assert.assertEquals
import org.junit.Test

class GridKeyTest {
    private fun card(titleId: Long, tmdbId: Long, type: MediaType) =
        TitleCard(titleId, tmdbId, type, "Title", null, null, null, null, Quality.UNKNOWN, false)

    @Test fun `saved titles keep different keys after a restart`() {
        var stored: String? = null
        val library = Library(null) { stored = it }
        library.setInMyList(card(10, 1, MediaType.SERIES), true)
        library.setInMyList(card(11, 2, MediaType.SERIES), true)
        library.setInMyList(card(12, 1, MediaType.MOVIE), true)
        val list = Library(stored) {}.myList()
        assertEquals(3, list.size)
        assertEquals(3, list.map(::gridKey).toSet().size)
    }

    @Test fun `titles without a TMDB id keep different keys`() {
        assertEquals(2, listOf(card(10, 0, MediaType.MOVIE), card(11, 0, MediaType.MOVIE)).map(::gridKey).toSet().size)
    }
}
