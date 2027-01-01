// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

import com.nubusoft.replayer.network.folded

internal data class ListEntry(
    val card: TitleCard,
    val genres: List<String> = emptyList(),
    val popularity: Double = 0.0,
    val date: String = "",
    val sounds: Int = 0,
)

internal fun SearchFilter.matchesCard(c: TitleCard) =
    (minYear == null || (c.year ?: 0) >= minYear) && (maxYear == null || (c.year ?: Int.MAX_VALUE) <= maxYear) &&
        (!uhdOnly || c.best == Quality.UHD) && (!hdrOnly || c.hasHdr)

internal fun List<ListEntry>.listGenres() = flatMap { it.genres.distinctBy(::folded) }
    .groupBy(::folded).values.sortedByDescending { it.size }.map { it.first() }

internal fun List<ListEntry>.filteredList(kind: MediaType?, f: SearchFilter, sort: Sort): List<TitleCard> {
    val genre = f.genre?.let(::folded)
    val matches = filter { entry ->
        (kind == null || kind == entry.card.type) && f.matchesCard(entry.card) &&
            (genre == null || entry.genres.any { folded(it) == genre }) &&
            (f.sound == null || entry.sounds and f.sound.mask != 0)
    }
    val popular = compareByDescending<ListEntry> { it.popularity }.thenByDescending { it.card.tmdbId }
    return when (sort) {
        Sort.RECENTLY_ADDED -> matches // Library.myList already orders by the time added.
        Sort.POPULAR -> matches.sortedWith(popular)
        Sort.RATING -> matches.sortedWith(compareByDescending<ListEntry> { it.card.rating ?: 0.0 }.then(popular))
        Sort.NEWEST -> matches.sortedWith(compareByDescending<ListEntry> { it.date.ifEmpty { it.card.year?.toString().orEmpty() } }.then(popular))
        Sort.TITLE -> return matches.map { it.card }.sortedWith(orderOf(Sort.TITLE))
    }.map { it.card }
}
