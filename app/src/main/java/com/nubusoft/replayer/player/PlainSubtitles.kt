// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.text.SpannableString
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.subrip.SubripParser

private const val TIME = """(?:\d+:)?\d+:\d+(?:[,.]\d+)?"""
/** A cue's first two lines: its number and its times. */
private val HEAD = Regex("""^[ \t]*\d+[ \t]*\r?\n[ \t]*$TIME[ \t]*-->[ \t]*$TIME.*$""", RegexOption.MULTILINE)

/** `<i>`, `</font>`; `{\an8\i1}`; and MicroDVD's `{y:i}`, `{b}`. "a < b" and "{sic}" are text. */
private val MARK = Regex("""<(/?[A-Za-z][^>]*)>|\{(\\[^}]*)\}|\{/?(?:[A-Za-z]:[^}]*|[biusBIUS])\}""")

/**
 * An SRT whose only marks are `<i>`, `<b>` and a `{\an1}` to `{\an9}` at the start of a cue (standard B647), closed in each line. Any
 * other mark is gone. `&amp;`, `&lt;`, `&gt;` and `&nbsp;` are their signs, of which `&`, `<` and `>` are written escaped, as
 * Media3 reads the text of a cue as HTML. The same on every device, whatever the player would do with the original.
 */
internal fun cleanSrt(srt: String): String {
    val heads = HEAD.findAll(srt).toList()
    return heads.withIndex().joinToString("") { (i, head) ->
        val text = srt.substring(head.range.last + 1, heads.getOrNull(i + 1)?.range?.first ?: srt.length)
        head.value.lines().joinToString("\n") { it.trim() } + "\n" + cleanCue(text) + "\n\n"
    }
}

/** The same of a file's bytes, in UTF-8 unless it begins by saying another one. */
@UnstableApi
internal fun cleanSrt(data: ByteArray, offset: Int = 0, length: Int = data.size): ByteArray {
    val bytes = ParsableByteArray(data, offset + length).apply { position = offset }
    val charset = bytes.readUtfCharsetFromBom() ?: Charsets.UTF_8
    return cleanSrt(String(data, bytes.position, bytes.bytesLeft(), charset)).toByteArray()
}

/** The words of one cue, without its empty lines. */
internal fun cleanCue(raw: String): String {
    var italic = false
    var bold = false
    var place: Char? = null
    val lines = raw.lines().mapNotNull { line ->
        // Its words, and how each stretch of them is written.
        val parts = ArrayList<Triple<String, Boolean, Boolean>>()
        fun add(words: String) { if (words.isNotEmpty()) parts += Triple(signs(words), italic, bold) }
        var at = 0
        for (mark in MARK.findAll(line)) {
            add(line.substring(at, mark.range.first))
            at = mark.range.last + 1
            when (mark.groupValues[1].lowercase()) {
                "i" -> italic = true
                "/i" -> italic = false
                "b" -> bold = true
                "/b" -> bold = false
            }
            // Several in one, as ASS writes them. The first place holds.
            for (m in mark.groupValues[2].split('\\')) when (val name = m.trim()) {
                "i1" -> italic = true
                "i0", "i" -> italic = false
                "b1" -> bold = true
                "b0", "b" -> bold = false
                else -> if (place == null && name.length == 3 && name.startsWith("an") && name[2] in '1'..'9') place = name[2]
            }
        }
        add(line.substring(at))
        // The space around a line is not part of it, marked or not.
        while (parts.isNotEmpty() && parts.first().first.isBlank()) parts.removeAt(0)
        while (parts.isNotEmpty() && parts.last().first.isBlank()) parts.removeAt(parts.lastIndex)
        if (parts.isEmpty()) return@mapNotNull null
        parts[0] = parts[0].copy(first = parts[0].first.trimStart())
        parts[parts.lastIndex] = parts.last().copy(first = parts.last().first.trimEnd())
        parts.joinToString("") { (words, i, b) ->
            val text = words.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            (if (i) "<i>" else "") + (if (b) "<b>" else "") + text + (if (b) "</b>" else "") + (if (i) "</i>" else "")
        }
    }
    return (if (place != null && lines.isNotEmpty()) "{\\an$place}" else "") + lines.joinToString("\n")
}

/** `&amp;` last, so that what it makes is not read again. */
private fun signs(words: String) = words.replace("&nbsp;", "\u00a0").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

/** Media3's own, with SubRip's text cleaned and an MKV's marks read. */
@UnstableApi
internal fun plainExtractors(): ExtractorsFactory {
    val parsers = CleanSubripFactory(DefaultSubtitleParserFactory())
    val plain = DefaultExtractorsFactory().setSubtitleParserFactory(parsers)
    return ExtractorsFactory { plain.createExtractors().map { if (it is MatroskaExtractor) MarkedMatroskaExtractor(parsers) else it }.toTypedArray() }
}

/** [inner], with SubRip's text given to its parser already clean. */
@UnstableApi
internal class CleanSubripFactory(private val inner: SubtitleParser.Factory) : SubtitleParser.Factory by inner {
    override fun create(format: Format): SubtitleParser {
        val parser = inner.create(format)
        return if (format.sampleMimeType == MimeTypes.APPLICATION_SUBRIP) CleanSubripParser(parser) else parser
    }
}

@UnstableApi
private class CleanSubripParser(private val inner: SubtitleParser) : SubtitleParser by inner {
    override fun parse(data: ByteArray, offset: Int, length: Int, outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
        val clean = cleanSrt(data, offset, length)
        inner.parse(clean, 0, clean.size, outputOptions, output)
    }
}

/** The user's colours, font and size over the file's own (standard B655), which Media3 would draw over them. Pictures stay. */
@UnstableApi
internal fun inTheUsersStyle(cue: Cue): Cue {
    val text = SpannableString(cue.text ?: return cue)
    for (span in text.getSpans(0, text.length, Any::class.java)) {
        if (span is ForegroundColorSpan || span is BackgroundColorSpan || span is TypefaceSpan || span is AbsoluteSizeSpan || span is RelativeSizeSpan) text.removeSpan(span)
    }
    return cue.buildUpon().setText(text).setTextSize(Cue.DIMEN_UNSET, Cue.TYPE_UNSET).clearWindowColor().build()
}

@UnstableApi
internal class UsersStyleOutput(private val inner: TextOutput) : TextOutput {
    override fun onCues(cueGroup: CueGroup) = inner.onCues(CueGroup(cueGroup.cues.map(::inTheUsersStyle), cueGroup.presentationTimeUs))
    @Suppress("DEPRECATION") // The player still calls both.
    @Deprecated("Deprecated in Java")
    override fun onCues(cues: List<Cue>) = inner.onCues(cues.map(::inTheUsersStyle))
}

/** The text tracks a film can carry without a style of their own, by mpv's names. */
internal val MPV_PLAIN_SUBTITLES = setOf("subrip", "webvtt", "webvtt-webm", "mov_text", "text")

/**
 * The cues of mpv's `sub-text/ass-full`, one `Dialogue:` for each that is on now, cleaned and built as ExoPlayer's are. Those of
 * the same place go in one, as each is drawn without knowing of the others.
 */
@UnstableApi
internal fun mpvCues(dialogues: String): List<Cue> = dialogues.lines()
    // Layer, start, end, style, name, three margins and effect come before the text.
    .mapNotNull { line -> line.takeIf { it.startsWith("Dialogue:") }?.split(',', limit = 10)?.getOrNull(9) }
    .map { cleanCue(plainFromAss(it)) }.filter { it.isNotEmpty() }
    .groupBy({ PLACE.find(it)?.value.orEmpty() }, { it.replace(PLACE, "") })
    .flatMap { (place, texts) ->
        val srt = "1\n00:00:00,000 --> 00:00:01,000\n$place${texts.joinToString("\n")}\n\n".toByteArray()
        ArrayList<Cue>().apply { SubripParser().parse(srt, 0, srt.size, SubtitleParser.OutputOptions.allCues()) { addAll(it.cues) } }
    }

private val PLACE = Regex("""^\{\\an[1-9]\}""")

/** FFmpeg's way of writing what isn't a mark in ASS. */
private fun plainFromAss(text: String) = text.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", "\u00a0")
    .replace("\\{{}", "{").replace("\\{", "{").replace("\\}", "}").replace("\\\u2060", "\\")
