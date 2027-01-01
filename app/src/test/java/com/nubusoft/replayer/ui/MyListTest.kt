// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import com.nubusoft.replayer.catalog.*
import org.junit.Assert.assertEquals
import org.junit.Test

class MyListTest {
    private val a = TitleCard(1, 21, MediaType.MOVIE, "beta", 2021, null, null, 0.0, Quality.UHD, true)
    private val b = a.copy(titleId = 2, type = MediaType.SERIES, title = "Alpha", year = 1995, rating = 9.0, best = Quality.HD)
    private val c = a.copy(titleId = 3, tmdbId = 23, title = "Charlie", rating = 9.0, hasHdr = false)
    private val entries = listOf(
        ListEntry(a, listOf("Drama"), 5.0, "2021-01-02", SoundChoice.DDP_ATMOS.mask),
        ListEntry(b, listOf("Comedy", "Drama"), 7.0),
        ListEntry(c, listOf("Drama"), 5.0, "2021-01-02"),
    )

    @Test fun orders() {
        assertEquals(listOf(Sort.RECENTLY_ADDED, Sort.POPULAR, Sort.RATING, Sort.NEWEST, Sort.TITLE), listSorts)
        fun order(sort: Sort) = entries.filteredList(null, SearchFilter(), sort)
        assertEquals(listOf(a, b, c), order(listSorts.first()))
        assertEquals(listOf(b, c, a), order(Sort.POPULAR))
        assertEquals(listOf(b, c, a), order(Sort.RATING))
        assertEquals(listOf(c, a, b), order(Sort.NEWEST))
        assertEquals(listOf(b, a, c), order(Sort.TITLE))
    }

    @Test fun menus() {
        assertEquals(listOf("Drama", "Comedy"), entries.listGenres())
        val years = yearRanges("All", "Older")
        assertEquals(listOf("All", "2021", "1990–1999"), years.forList(entries).map { it.label })
        assertEquals(listOf(years.first()), years.forList(emptyList()))
    }

    @Test fun filters() {
        fun show(f: SearchFilter, type: MediaType? = null) = entries.filteredList(type, f, Sort.RECENTLY_ADDED)
        assertEquals(listOf(b), show(SearchFilter(), MediaType.SERIES))
        assertEquals(listOf(b), show(SearchFilter(genre = "Comedy")))
        assertEquals(listOf(a, c), show(SearchFilter(minYear = 2021, maxYear = 2021)))
        assertEquals(listOf(a, c), show(SearchFilter(uhdOnly = true)))
        assertEquals(listOf(a, b), show(SearchFilter(hdrOnly = true)))
        val all = SearchFilter("Drama", 2020, 2022, true, true, SoundChoice.ANY_ATMOS)
        assertEquals(listOf(a), show(all, MediaType.MOVIE))
        assertEquals(emptyList<TitleCard>(), show(all.copy(sound = SoundChoice.TRUEHD)))
        assertEquals(emptyList<TitleCard>(), show(all, MediaType.SERIES))
    }
}
