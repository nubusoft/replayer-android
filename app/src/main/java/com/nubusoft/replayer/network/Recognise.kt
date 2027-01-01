// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.catalog.SourceInfo
import java.text.Normalizer
import java.util.Locale

/** What a file's name and its folders' say it is (F140), to ask TMDB about. [id]: TMDB's, when they say it; the title may be empty then. */
data class Named(val type: MediaType, val title: String, val year: Int? = null, val id: Long? = null, val season: Int? = null, val episode: Int? = null)

/** What a file's name says of its picture and sound (F141), before its header is read. */
data class NamedFacts(val quality: Quality, val hdr: Boolean, val remux: Boolean, val audio: List<String>, val atmos: Boolean)

private fun word(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

private val ID = Regex("""\{tmdb-(\d{1,9})\}|\[tmdbid-(\d{1,9})\]""", RegexOption.IGNORE_CASE)
/** What media servers and releases write, an id or not: none is part of a title. */
private val TAG = Regex("""\{[^}]*\}|\[\p{L}+-[^]]*\]""")
/** Two digits at most before the `x`: `720x480` and `1920x1080` are sizes. */
private val EPISODE = Regex("""(?<![\p{L}\p{N}])(?:s(\d{1,4})e(\d{1,4})|(\d{1,2})x(\d{2,3})(?![\p{L}\p{N}]))""", RegexOption.IGNORE_CASE)
private val SEASON = Regex("""(?:season|temporada) *\d+|s\d+|specials""", RegexOption.IGNORE_CASE)
private val EXTRAS = setOf("extras", "featurettes", "behind the scenes", "trailers")
private val SAMPLE = word("sample")
private val YEAR = word("""(?:19|20)\d\d""")
private val BRACKETS = setOf("()", "[]")
/** Quality, source or codec: without a year, the title ends before the first. */
private val TECHNICAL = word("""(?:2160|1080|720|576|480|360)[pi]?|4k|uhd|full ?hd|fhd|hd|sd|bluray|web|webrip|web-dl|hdtv|dvdrip|remux|[xh]26[45]|hevc|av1""")

private fun spaced(text: String) = text.replace('.', ' ').replace('_', ' ')
private fun trimmed(text: String) = text.trim { it.isWhitespace() || it in "-–([{,." }.replace(Regex("\\s+"), " ")

/** A film or an episode may be behind this file, by where it is ([path], below the server's starting folder): not a sample, an extra or a sound (F140). */
fun mayBeTitle(path: List<String>): Boolean =
    kindOf(path.last()) == FileKind.VIDEO && !SAMPLE.containsMatchIn(spaced(path.last())) && path.dropLast(1).none { spaced(it).trim().lowercase(Locale.ROOT) in EXTRAS }

private fun idIn(text: String) = ID.find(text)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toLong()?.takeIf { it > 0 }
private fun markIn(file: String) = EPISODE.find(spaced(titleOf(file).replace(TAG, "")))

/** The folders with an id that is a series', as one of [files] is an episode under them (F140). */
fun seriesFolders(files: List<List<String>>): Set<List<String>> = buildSet {
    for (f in files) if (f.dropLast(1).any { idIn(it) != null } && markIn(f.last()) != null) for (i in 0 until f.size - 1) if (idIn(f[i]) != null) add(f.take(i + 1))
}

/** The first folder of [path] with an id, if only the files around tell whether it is a series': an episode says so by itself. */
fun doubtfulFolder(path: List<String>): Int? =
    if (markIn(path.last()) != null) null else path.dropLast(1).indexOfFirst { idIn(it) != null }.takeIf { it >= 0 }?.plus(1)

/** What the file at [path] is, from names alone (F140); [series]: the [seriesFolders] around it. Null: they don't say. */
fun named(path: List<String>, thisYear: Int, series: Set<List<String>> = emptySet()): Named? {
    val file = titleOf(path.last())
    val folders = path.dropLast(1)
    fun ofSeason(folder: String) = SEASON.matches(trimmed(spaced(folder.replace(TAG, ""))))
    val name = spaced(file.replace(TAG, ""))
    val mark = markIn(path.last())
    if (mark != null) {
        val (s, e) = mark.groupValues.drop(1).filter { it.isNotEmpty() }.map { it.toInt() }
        val id = (listOf(file) + folders.reversed()).firstNotNullOfOrNull(::idIn)
        val before = titleIn(name.take(mark.range.first), thisYear)?.first.orEmpty()
        // What begins with what isn't title ("[1080p] S01E02") says no series.
        val title = before.takeUnless(::isTechnical).orEmpty().ifEmpty { folders.lastOrNull { !ofSeason(it) }?.let { titleIn(spaced(it.replace(TAG, "")), thisYear)?.first }.orEmpty() }
        return if (id == null && title.isEmpty()) null else Named(MediaType.SERIES, title, id = id, season = s, episode = e)
    }
    // Beside the episodes of a series, it is something else of it.
    if (folders.any(::ofSeason) || folders.indices.any { folders.take(it + 1) in series }) return null
    val id = (listOf(file) + folders.reversed()).firstNotNullOfOrNull(::idIn)
    val own = titleIn(name, thisYear)
    val (title, year) = own?.takeIf { it.second != null }
        ?: folders.lastOrNull()?.let { titleIn(spaced(it.replace(TAG, "")), thisYear) }?.takeIf { it.second != null } ?: own ?: ("" to null)
    return if (id == null && title.isEmpty()) null else Named(MediaType.MOVIE, title, year, id)
}

/** The title [text] begins with, and its year: the one in brackets if there is one, else the last, as a title may hold others. It ends at the year; without one, before what isn't title. */
private fun titleIn(text: String, thisYear: Int): Pair<String, Int?>? {
    // A year that it begins with doesn't end it: "2012 (2009)".
    fun MatchResult.after() = trimmed(text.take(range.first)).isNotEmpty()
    val years = YEAR.findAll(text).filter { it.after() && it.value.toInt() in 1900..thisYear + 1 }.toList()
    val year = years.firstOrNull { "${text[it.range.first - 1]}${text.getOrNull(it.range.last + 1)}" in BRACKETS }
        ?: years.lastOrNull()
    val title = trimmed(text.take((year ?: TECHNICAL.find(text))?.range?.first ?: text.length))
    return if (title.isEmpty()) null else title to year?.value?.toInt()
}

private fun isTechnical(title: String) = TECHNICAL.find(title)?.range?.first == 0

/** A title without what doesn't tell it apart: case, accents, spaces and punctuation. */
fun folded(title: String): String = plain(title).filter(Char::isLetterOrDigit)

/** Words in lower case and without accents. */
internal fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)
/** Its words, as [plain]. */
internal fun wordsOf(text: String) = plain(text).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
private val MARKS = Regex("\\p{Mn}+")

private val HDR = word("""hdr10\+|hdr10|hdr|hlg|dv|dovi|dolby vision""")
private val REMUX = word("remux")
private val ATMOS = word("atmos")
/** F113's names, and how releases write them. The channels may come stuck behind: `DDP5.1`. */
private val AUDIO_NAMES = mapOf(
    "truehd" to "TrueHD", "dtsx" to "DTS:X", "dtshdma" to "DTS-HD MA", "dtshdhra" to "DTS-HD HRA", "dtshd" to "DTS-HD", "dts" to "DTS", "dd+" to "DD+",
    "ddp" to "DD+", "eac3" to "DD+", "dd" to "DD", "ac3" to "DD", "aac" to "AAC", "flac" to "FLAC", "mp3" to "MP3", "mp2" to "MP2", "opus" to "Opus",
    "vorbis" to "Vorbis", "pcm" to "PCM", "lpcm" to "PCM",
)
private val AUDIO = Regex(
    """(?<![\p{L}\p{N}])(truehd|dts[-: ]?x|dts[- ]?hd[- ]?(?:ma|hra)|dts[- ]?hd|dts|dd\+|ddp|e-?ac-?3|dd|ac-?3|aac|flac|mp3|mp2|opus|vorbis|l?pcm)(?=[1-9]? ?[0-2]?(?![\p{L}\p{N}]))""",
    RegexOption.IGNORE_CASE,
)

fun namedFacts(name: String): NamedFacts = factsIn(titleOf(name))

/** With what a catalog left empty taken from the file's name, as [facts] has it (F180). A catalog has no way to say that there is no HDR or Remux: those only add. */
internal fun Source.filledFrom(facts: NamedFacts): Source {
    val sound = atmos || audioCodecs.isEmpty() && facts.atmos
    return copy(
        quality = if (quality == Quality.UNKNOWN) facts.quality else quality, hdr = hdr || facts.hdr, remux = remux || facts.remux,
        audioCodecs = audioCodecs.ifEmpty { SourceInfo.withAtmos(facts.audio, sound) }, atmos = sound,
    )
}

/** [namedFacts] of a release as Nebula names it, often with no ending and at times by its id alone ("TMDB 1480720.mkv"), whose digits say no quality. */
internal fun releaseFacts(name: String): NamedFacts = factsIn(name.take(MAX_RELEASE).replace(TMDB_ID, " "))
private const val MAX_RELEASE = 1000
private val TMDB_ID = Regex("""tmdb(?:id)?[ =_.:-]*\d+""", RegexOption.IGNORE_CASE)

/** [namedFacts] of any other [words]. */
internal fun factsIn(words: String): NamedFacts {
    val text = spaced(words)
    val atmos = ATMOS.containsMatchIn(text)
    val audio = AUDIO.findAll(text).mapNotNull { m -> AUDIO_NAMES[m.groupValues[1].lowercase(Locale.ROOT).filter { it.isLetterOrDigit() || it == '+' }] }.distinct().toList()
    // The `HD` of DTS-HD is no quality.
    return NamedFacts(Quality.of(text.replace(AUDIO, " ")), HDR.containsMatchIn(text), REMUX.containsMatchIn(text), SourceInfo.withAtmos(audio, atmos), atmos)
}
