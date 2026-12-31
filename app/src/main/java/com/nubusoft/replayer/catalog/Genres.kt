// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

import com.nubusoft.replayer.network.folded

/** TMDB's genres of films and series, in English and Spanish: for those that come by name without a TMDB key (standard F167). */
private val GENRES = listOf(
    "Action" to "Acción", "Adventure" to "Aventura", "Animation" to "Animación", "Comedy" to "Comedia", "Crime" to "Crimen", "Documentary" to "Documental",
    "Drama" to "Drama", "Family" to "Familia", "Fantasy" to "Fantasía", "History" to "Historia", "Horror" to "Terror", "Music" to "Música",
    "Mystery" to "Misterio", "Romance" to "Romance", "Science Fiction" to "Ciencia ficción", "TV Movie" to "Película de TV", "Thriller" to "Suspense",
    "War" to "Bélica", "Western" to "Western",
    // A series' own, which TMDB says in English in both.
    "Action & Adventure" to "Action & Adventure", "Kids" to "Kids", "News" to "News", "Reality" to "Reality", "Sci-Fi & Fantasy" to "Sci-Fi & Fantasy",
    "Soap" to "Soap", "Talk" to "Talk", "War & Politics" to "War & Politics",
)
private val byName = GENRES.flatMap { listOf(folded(it.first) to it, folded(it.second) to it) }.toMap()

/** The genre that [name] is, ignoring case and accents, in English and in Spanish. Null: none of TMDB's. */
internal fun genreNamed(name: String): Pair<String, String>? = byName[folded(name)]

/** TMDB's ids of [GENRES], in their order: what its search says of a title. */
private val IDS = GENRES.map { it.first }.zip(listOf(28, 12, 16, 35, 80, 99, 18, 10751, 14, 36, 27, 10402, 9648, 10749, 878, 10770, 53, 10752, 37, 10759, 10762, 10763, 10764, 10765, 10766, 10767, 10768)).toMap()

/** TMDB's id of the genre that [name] is. */
internal fun genreId(name: String): Int? = genreNamed(name)?.let { IDS[it.first] }
