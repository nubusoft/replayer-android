// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import java.util.Locale

/** At most this many entries of a folder are read (B902). */
const val MAX_ENTRIES = 10_000

enum class FileKind { FOLDER, VIDEO, AUDIO }

/** What the tab shows of an entry. */
data class ListedFile(val name: FileName, val kind: FileKind, val size: Long?, val changed: Long? = null)

/** [more]: the folder has more than [MAX_ENTRIES]. */
data class Listing(val files: List<ListedFile>, val more: Boolean)

private val VIDEO = setOf("mkv", "mp4", "m4v", "mov", "avi", "ts", "m2ts", "webm", "wmv", "mpg", "mpeg", "flv")
private val AUDIO = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "aiff", "aif", "wma")
private val SUBTITLES = setOf("srt", "ass", "ssa", "vtt")

private val String.ending get() = substringAfterLast('.', "").lowercase(Locale.ROOT)

/** By the name's ending, whether or not this device plays it (B902); null when it is neither. */
fun kindOf(name: String): FileKind? = when (name.ending) { in VIDEO -> FileKind.VIDEO; in AUDIO -> FileKind.AUDIO; else -> null }

/** A name without its ending, as it is shown while it plays (B906). */
fun titleOf(name: String): String = name.substringBeforeLast('.').ifBlank { name }

private const val MAX_NAME = 1024

/** Safe to show and to ask for (F135). */
internal val FileName.usable get() = size in 1..MAX_NAME && text != "." && text != ".." && text.none { it == '/' || it.isISOControl() }

/** Its name isn't one that is left out. Any such file or folder keeps a listing going, whether that kind is shown or not (F136). */
internal val ServerEntry.real get() = name.usable && !name.text.startsWith('.')

/** Null: it isn't shown. */
internal fun listed(e: ServerEntry): ListedFile? {
    if (!e.real) return null
    val kind = if (e.folder) FileKind.FOLDER else kindOf(e.name.text) ?: return null
    return ListedFile(e.name, kind, e.size?.takeIf { it >= 0 && !e.folder }, e.changed)
}

/** Entries as the tab lists them (B902, F135). Ask the server for one more than [MAX_ENTRIES], to know whether there are more. */
fun listing(entries: List<ServerEntry>): Listing {
    val shown = entries.take(MAX_ENTRIES).mapNotNull(::listed)
    return Listing(shown.sortedWith(compareBy<ListedFile> { it.kind != FileKind.FOLDER }.thenComparing({ it.name.text }, NATURAL)), entries.size > MAX_ENTRIES)
}

/** Letters without regard to case and runs of digits by their value; what is still equal, by its own characters. */
internal val NATURAL: Comparator<String> = Comparator { a, b ->
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i] in '0'..'9' && b[j] in '0'..'9') {
            val m = a.digitsFrom(i)
            val n = b.digitsFrom(j)
            // Without the zeros in front, the longer number is the bigger one, whatever its size.
            val x = a.substring(i, m).trimStart('0')
            val y = b.substring(j, n).trimStart('0')
            val order = compareValuesBy(x, y, { it.length }, { it })
            if (order != 0) return@Comparator order
            i = m; j = n
        } else {
            val order = a[i].uppercaseChar().lowercaseChar().compareTo(b[j].uppercaseChar().lowercaseChar())
            if (order != 0) return@Comparator order
            i++; j++
        }
    }
    val left = (a.length - i).compareTo(b.length - j)
    if (left != 0) left else a.compareTo(b)
}

private fun String.digitsFrom(start: Int): Int { var i = start; while (i < length && this[i] in '0'..'9') i++; return i }

/** A subtitle file beside a video (B907). [language]: as the name says it, null if it doesn't. */
data class SubtitleFile(val name: FileName, val language: String?, val forced: Boolean, val hearing: Boolean) {
    val ending get() = name.text.ending
}

const val MAX_SUBTITLES = 20
const val MAX_SUBTITLE_BYTES = 10 * 1024 * 1024

/** Those of the folder's [entries] that go with [video]. */
fun subtitlesOf(video: FileName, entries: List<ServerEntry>): List<SubtitleFile> {
    val base = titleOf(video.text)
    return entries.filter { e ->
        val name = titleOf(e.name.text)
        !e.folder && e.name.usable && e.name.text.ending in SUBTITLES && (e.size ?: 0) <= MAX_SUBTITLE_BYTES &&
            name.startsWith(base) && (name.length == base.length || name[base.length] == '.')
    }.sortedWith(compareBy(NATURAL) { it.name.text }).take(MAX_SUBTITLES).map { e ->
        val parts = titleOf(e.name.text).drop(base.length).split('.').map { it.lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        val language = parts.lastOrNull { it != "forced" && it != "sdh" }?.takeIf { it.substringBefore('-') in LANGUAGES }
        SubtitleFile(e.name, language, "forced" in parts, "sdh" in parts)
    }
}

/** ISO 639's codes, of two letters and of three. */
private val LANGUAGES: Set<String> by lazy {
    Locale.getISOLanguages().toHashSet().apply {
        addAll(map { Locale.forLanguageTag(it) }.mapNotNull { l -> runCatching { l.isO3Language }.getOrNull()?.ifEmpty { null } })
        // The other three-letter codes of a few (ISO 639-2/B), which files use as much.
        addAll(listOf("alb", "arm", "baq", "bur", "chi", "cze", "dut", "fre", "geo", "ger", "gre", "ice", "mac", "mao", "may", "per", "rum", "slo", "tib", "wel"))
    }
}
