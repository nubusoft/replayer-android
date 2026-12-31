// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Standard B647: what the app cleans of an SRT, and what Media3 then shows of it. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SubripMarksTest {
    private val parser = CleanSubripFactory(DefaultSubtitleParserFactory()).create(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).build())

    private fun cue(text: String): Cue {
        val cues = ArrayList<Cue>()
        val data = "1\n00:00:01,000 --> 00:00:02,000\n$text\n\n".toByteArray()
        parser.parse(data, 0, data.size, SubtitleParser.OutputOptions.allCues()) { cues += it.cues }
        return cues.single()
    }

    private fun styled(text: String): List<Pair<String, Int>> = (cue(text).text as Spanned).let { t ->
        t.getSpans(0, t.length, StyleSpan::class.java).map { t.substring(t.getSpanStart(it), t.getSpanEnd(it)) to it.style }
    }

    @Test fun italicsAndBoldAreFollowed() {
        assertEquals(listOf("whole" to Typeface.ITALIC), styled("<i>whole</i>"))
        assertEquals(listOf("one" to Typeface.ITALIC, "two" to Typeface.BOLD), styled("<i>one</i> and <b>two</b>"))
    }

    @Test fun aPositionMarkPutsTheLineThere() {
        for (n in 1..9) {
            val c = cue("{\\an$n}sign")
            assertEquals("sign", c.text.toString())
            assertEquals("an$n across", listOf(0.08f, 0.5f, 0.92f)[(n - 1) % 3], c.position)
            assertEquals("an$n down", listOf(0.92f, 0.5f, 0.08f)[(n - 1) / 3], c.line)
        }
        assertEquals("without one, where the app puts it", Cue.DIMEN_UNSET, cue("plain").line)
    }

    @Test fun otherMarksAreNotShown() {
        assertEquals("a b c", cue("{\\pos(1,2)}a {\\fs20}b <foo>c</foo>").text.toString())
        assertEquals("A & B <c>\u00a0d", cue("A &amp; B &lt;c&gt;&nbsp;d").text.toString())
    }

    /** The first cases are Replayer for LG's (screens/src/playing/captions.rs): the same is seen in both. */
    @Test fun aCueIsCleaned() {
        for ((raw, clean) in listOf(
            "<i>One\ntwo</i>\n<b>3</b> < 4 & {sic}" to "<i>One</i>\n<i>two</i>\n<b>3</b> &lt; 4 &amp; {sic}",
            " He said <I>no<b> way</b></I>. " to "He said <i>no</i><i><b> way</b></i>.",
            "<i> </i> <b> x </b>" to "<b>x</b>",
            "{\\an8}<font color=\"#fff\">Up</font>" to "{\\an8}Up",
            "{\\fs20\\an7\\i1}Up{\\an2\\i0}\nleft" to "{\\an7}<i>Up</i>\nleft",
            "{\\an0}x" to "x", "{\\an10}x" to "x", "{\\an}x" to "x", "{\\a6}x" to "x", "{\\an-1}x" to "x",
            "&lt;i&gt;&nbsp;&amp;lt; ñ<i>é</i>" to "&lt;i&gt;\u00a0&amp;lt; ñ<i>é</i>",
            "open < and <i" to "open &lt; and &lt;i",
            "<i> </i>" to "",
            "{y:i}a {b}b{/b} <u>c</u> <s>d</s> <font size=9 face='x'>e</font>" to "a b c d e",
            "{\\pos(1,2)}{\\u1}a{\\c&HFFFFFF&}b" to "ab",
            "one\r\n\r\ntwo\r\n" to "one\ntwo",
            "<i>never closed\nnext" to "<i>never closed</i>\n<i>next</i>",
            "&eacute; &#39; R&D" to "&amp;eacute; &amp;#39; R&amp;D",
        )) assertEquals(raw, clean, cleanCue(raw))
    }

    @Test fun whatIsSeenOfACleanCue() {
        for ((raw, seen) in listOf(
            "<u>a</u> {y:i}b {b}c <font color=red>d</font>" to "a b c d",
            "&amp;amp; &lt;i&gt; R&D 1 < 2 > 0" to "&amp; <i> R&D 1 < 2 > 0",
            "{\\i1}a{\\i0}\nb" to "a\nb",
        )) assertEquals(raw, seen, cue(raw).text.toString())
        val spans = (cue("<u><font color=red>a</font></u>").text as Spanned)
        assertEquals("neither underline nor colour", 0, spans.getSpans(0, spans.length, Any::class.java).size)
    }

    @Test fun aWholeFileIsCleaned() {
        val srt = "1\r\n00:00:01,000 --> 00:00:02,000\r\n{\\an8}<u>a</u>\r\n\r\nb\r\n\r\n2\r\n00:00:03,000 --> 00:00:04,000\r\n1999\r\n"
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\n{\\an8}a\nb\n\n2\n00:00:03,000 --> 00:00:04,000\n1999\n\n", cleanSrt(srt))
        val seen = ArrayList<String>()
        val data = "\ufeff$srt".toByteArray()
        parser.parse(byteArrayOf(1, 2) + data, 2, data.size, SubtitleParser.OutputOptions.allCues()) { c -> seen += "${c.startTimeUs} ${c.cues.single().text}" }
        assertEquals(listOf("1000000 a\nb", "3000000 1999"), seen)
    }

    /** B655 */
    @Test fun aFilesOwnColoursGiveWayToTheUsers() {
        val vtt = DefaultSubtitleParserFactory().create(Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build())
        val data = "WEBVTT\n\nSTYLE\n::cue(.loud) { color: red; background-color: blue; font-family: serif; font-size: 200% }\n\n00:01.000 --> 00:02.000 line:10%\n<c.loud>a</c> <c.yellow.bg_red><i>b</i></c>\n".toByteArray()
        val cues = ArrayList<Cue>()
        vtt.parse(data, 0, data.size, SubtitleParser.OutputOptions.allCues()) { cues += it.cues }
        fun kinds(c: Cue) = (c.text as Spanned).let { t -> t.getSpans(0, t.length, android.text.style.CharacterStyle::class.java).map { it.javaClass.simpleName }.toSet() }
        assertEquals(true, "ForegroundColorSpan" in kinds(cues.single()))
        val shown = inTheUsersStyle(cues.single())
        assertEquals(setOf("StyleSpan"), kinds(shown))
        assertEquals("a b", shown.text.toString())
        assertEquals("its place stays", cues.single().line, shown.line)
        val picture = Cue.Builder().setBitmap(android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)).build()
        assertEquals(picture, inTheUsersStyle(picture))
    }

    private fun dialogue(text: String) = "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0000,0000,0000,,$text"
    private fun shown(vararg texts: String) = mpvCues(texts.joinToString("\n", transform = ::dialogue)).map { it.text.toString() to it.line }

    /** On mpv: what it says of an SRT is what ExoPlayer shows of it. */
    @Test fun mpvsLinesAreCleanedToo() {
        assertEquals(listOf("A & B\nC, d" to Cue.DIMEN_UNSET), shown("{\\c&H0000FF&}A &amp; B{\\c}\\N{\\u1}C, d{\\u0}"))
        val c = mpvCues(dialogue("{\\an8}{\\i1}Up{\\i0} there")).single()
        assertEquals(0.08f, c.line)
        assertEquals("Up", (c.text as Spanned).let { t -> t.getSpans(0, t.length, StyleSpan::class.java).single().let { t.substring(t.getSpanStart(it), t.getSpanEnd(it)) } })
        assertEquals("what FFmpeg escapes", listOf("a {sic} \\ c\u00a0d" to Cue.DIMEN_UNSET), shown("a \\{sic\\} \\\u2060 c\\hd"))
    }

    @Test fun linesAtTheSamePlaceDontCoverEachOther() {
        assertEquals(listOf("one\ntwo" to Cue.DIMEN_UNSET, "sign" to 0.08f), shown("one", "{\\an8}sign", "two"))
        assertEquals(emptyList<Any>(), shown("{\\i1}{\\i0}"))
        assertEquals("nothing on now", emptyList<Any>(), mpvCues(""))
    }
}
