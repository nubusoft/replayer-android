// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import com.nubusoft.replayer.catalog.SourceInfo
import java.text.Normalizer

/** What already said of a track makes of its file's own name a repetition (standard B628). [language]: its code, and [shown], the texts beside the name. */
internal class TrackSaid(val language: String?, val channels: Int, val format: String?, val shown: List<String>)

private const val GONE = '\u0000'
/** Signs that only join words. */
private const val JOINS = """[\s\-–—·•|/\\,;:.&+_]"""

/**
 * What [name] adds to what is [said] of its track, or null: the words that say it again go, with the signs that are left hanging, and the brackets
 * around all that is left. "Castellano TrueHD Atmos 7.1 (DCP 7.1 Remasterizado)" is "DCP Remasterizado" beside a Spanish TrueHD Atmos 7.1.
 */
internal fun whatNameAdds(name: String, said: TrackSaid): String? {
    val text = name.trim()
    // Letter by letter, so that a place in one is the same place in the other.
    val plain = StringBuilder(String(CharArray(text.length) { i -> Normalizer.normalize(text[i].toString(), Normalizer.Form.NFD)[0].lowercaseChar() }))
    fun drop(pattern: Regex, unless: (MatchResult) -> Boolean = { false }) {
        for (m in pattern.findAll(plain.toString()).toList()) if (!unless(m)) for (i in m.range) plain.setCharAt(i, GONE)
    }
    channelsSaid(said.channels)?.let { drop(Regex("""(?<![\d.,])(?:$it)(?![\p{L}\d]|[.,]\d)""")) }
    for (format in formatsSaid(said.format)) drop(Regex("""(?<![\p{L}\d])(?:$format)(?![\p{L}\d+])"""))
    val names = said.language?.let(SourceInfo::namesOf).orEmpty() + said.shown.flatMap { com.nubusoft.replayer.network.wordsOf(it) }
    drop(Regex("""[\p{L}\d]+""")) { m ->
        // A code is an everyday word too ("por", "en"): it is one in capitals, or between signs.
        fun joins(i: Int) = plain.getOrNull(i)?.let { it == GONE || it != ' ' && !it.isLetterOrDigit() } ?: true
        m.value !in names || m.value.length <= 3 && m.value.any(Char::isLetter) && text.substring(m.range).any { it.isLowerCase() } && !(joins(m.range.first - 1) && joins(m.range.last + 1))
    }
    if (GONE !in plain) return text.ifEmpty { null }
    var left = String(CharArray(text.length) { if (plain[it] == GONE) GONE else text[it] })
    // Brackets with nothing in them, and the signs at the edges of the others.
    while (true) {
        val less = left.replace(Regex("""[(\[{](?:$JOINS|$GONE)*[)\]}]"""), "$GONE")
            .replace(Regex("""([(\[{])(?:$JOINS|$GONE)*$GONE(?:$JOINS|$GONE)*"""), "$1").replace(Regex("""(?:$JOINS|$GONE)*$GONE(?:$JOINS|$GONE)*([)\]}])"""), "$1")
        if (less == left) break
        left = less
    }
    // Between two words, one sign if there was one at both sides of what went.
    left = left.replace(Regex("""(?:$JOINS|$GONE)*$GONE(?:$JOINS|$GONE)*""")) { m ->
        val sides = listOf(m.value.substringBefore(GONE), m.value.substringAfterLast(GONE)).map(String::trim)
        if (sides.all(String::isNotEmpty)) (if (sides[0] in setOf(",", ";", ":", ".")) "" else " ") + sides[0] + " " else " "
    }.trim { it.isWhitespace() || Regex(JOINS).matches(it.toString()) }
    Regex("""[(\[{]([^()\[\]{}]*)[)\]}]""").matchEntire(left)?.let { left = it.groupValues[1].trim() }
    return left.ifEmpty { null }
}

private fun channelsSaid(channels: Int): String? = when (channels) {
    1 -> """1\.0|mono"""
    2 -> """2\.0|stereo|estereo"""
    6 -> """5\.1|6 ?(?:ch|channels|canales)"""
    8 -> """7\.1|8 ?(?:ch|channels|canales)"""
    in 3..Int.MAX_VALUE -> """$channels ?(?:ch|channels|canales)"""
    else -> null
}

/** How files write the parts of [format], one of `audioCodecName`'s: the longest first. */
private fun formatsSaid(format: String?): List<String> {
    if (format == null) return emptyList()
    val carrier = format.removeSuffix(" Atmos")
    return listOfNotNull(
        """(?:dolby )?atmos|joc""".takeIf { carrier != format },
        when (carrier) {
            "TrueHD" -> """(?:dolby )?true-?hd"""
            "DD+" -> """dolby digital(?: plus| ?\+)|dd\+|ddp|e-?ac-?3"""
            "DD" -> """dolby digital(?! plus| ?\+)|dd|ac-?3"""
            "DTS-HD MA" -> """dts-?hd(?:[ .-]?(?:ma|master audio))?|dts(?![-: ]?[xe])"""
            "DTS-HD HRA" -> """dts-?hd(?:[ .-]?(?:hra?|high resolution(?: audio)?))?|dts(?![-: ]?[xe])"""
            "DTS-HD" -> """dts-?hd(?![ .-]?(?:ma|hr))|dts(?![-: ]?[xeh])"""
            "DTS:X" -> """dts[-: ]?x|dts(?![-: ]?[eh])"""
            "DTS" -> """dts(?![-: ]?(?:x|es|hd))"""
            "AAC" -> """(?:he-?)?aac(?:-?lc)?"""
            else -> Regex.escape(carrier.lowercase())
        },
        // Whose it is, once the rest went.
        "dolby".takeIf { carrier in setOf("TrueHD", "DD+", "DD") },
    )
}
