// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.content.Context
import androidx.media3.common.MimeTypes
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.AudioTrack
import com.nubusoft.replayer.catalog.byLanguage
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class FileFactsTest {
    @Test fun `file details use only known labels and typed status, never addresses or free text`() {
        val unsafe = "https://a.test/private?key=secret"
        val refused = com.nubusoft.replayer.nebula.ResolveException(com.nubusoft.replayer.nebula.ResolveError.REJECTED, unsafe, status = 403)
        val header = facts.copy(containerMime = "video/x-matroska", videoMime = "video/hevc")
        assertEquals("Link · Nebula · HTTP 403", fileDetails("Link", "nebula://private", unsafe, refused, null))
        assertEquals("Read · TorBox · HTTP 403 · MKV · HEVC", fileDetails("Read", unsafe, "TorBox", refused, header))
        assertEquals("Read", fileDetails("Read", unsafe, unsafe, com.nubusoft.replayer.debrid.DebridException(unsafe, unsafe),
            facts.copy(containerMime = unsafe, videoMime = unsafe)))
    }

    private val facts = FileFacts(Quality.UHD, "DV 8", listOf("TrueHD 7.1", "DD 5.1"), listOf("es", "en"), listOf("es"), playable = false,
        tracks = listOf(AudioTrack("en", "TrueHD 7.1"), AudioTrack("es", "DD 5.1"), AudioTrack("en", "DD 5.1"), AudioTrack("en", "DD 5.1"), AudioTrack(null, "AAC 2.0")), threeD = false)
    private val listed = Source(1, "nebula://1", Quality.FHD, false, true, listOf("fr"), listOf("DTS"), true, 5)

    @Test fun survivesStorage() {
        for (f in listOf(facts, facts.copy(hdr = null, playable = true), facts.copy(tracks = null), facts.copy(threeD = true, stereo = Stereo(StereoLayout.OVER_UNDER, rightFirst = true)), facts.copy(threeD = null), facts.copy(cut = true), facts.copy(cut = false), facts.copy(named = true))) assertEquals(f, FileFacts.parse(JSONObject(f.toJson().toString())))
    }

    /** F113: what older versions stored is read with today's names. */
    @Test fun namesStoredBeforeAreBroughtUp() {
        val old = facts.copy(audio = listOf("OPUS 5.1", "MPEG-L2 2.0", "MPEG", "DD 5.1"), tracks = listOf(AudioTrack("es", "VORBIS 2.0"), AudioTrack(null, "MPEG 1.0")))
        val now = FileFacts.parse(old.toJson())
        assertEquals(listOf("Opus 5.1", "MP2 2.0", "MP3", "DD 5.1"), now.audio)
        assertEquals(listOf(AudioTrack("es", "Vorbis 2.0"), AudioTrack(null, "MP3 1.0")), now.tracks)
    }

    @Test fun theHeaderWinsOverTheCatalog() {
        val s = facts.applyTo(listed)
        assertEquals(Quality.UHD, s.quality)
        assertEquals("DV 8", s.hdrFormat)
        assertEquals("its TrueHD carries the Atmos the catalog told of", listOf("TrueHD Atmos 7.1", "DD 5.1"), s.audioCodecs)
        val both = facts.copy(audio = listOf("TrueHD 7.1", "DD+ 5.1")).applyTo(listed.copy(audioCodecs = listOf("TrueHD Atmos", "DD+ Atmos")))
        assertEquals("each kind stays", listOf("TrueHD Atmos 7.1", "DD+ Atmos 5.1"), both.audioCodecs)
        assertEquals(facts.audio, facts.applyTo(listed.copy(atmos = false)).audioCodecs)
        assertFalse(s.playable)
        assertEquals(listOf("fr"), facts.copy(languages = emptyList()).applyTo(listed).languages)
    }

    /** F168 */
    @Test fun `a notice in the place of an addon's file leaves no place, no mark and no card`() {
        val library = com.nubusoft.replayer.data.Library(null) {}
        val card = com.nubusoft.replayer.catalog.TitleCard(1, 2, com.nubusoft.replayer.catalog.MediaType.MOVIE, "Film", 2026, null, null, null, Quality.UHD, false)
        val req = PlayRequest(card, "addon:a/1")
        val given = AddonLink(size = 9_000_000_000)
        library.notePlaying(req.key, com.nubusoft.replayer.data.Playing(card, req.uri, null, null))
        given.opened(9_050_000_000)
        assertFalse(library.savePlace(req, given, 600_000, 7_200_000, false))
        assertEquals(600_000L, library.resumePoint(req.key)?.positionMs)
        given.opened(3_000_000)
        assertFalse(library.savePlace(req, given, 90_000, 90_000, true))
        assertFalse(library.isWatched(req.key))
        assertEquals("the film's own place stays", 600_000L, library.resumePoint(req.key)?.positionMs)
        library.savePosition(req.key, 80_000, 120_000)
        library.savePlace(req, given, 70_000, 120_000, false)
        assertEquals("one in the same notice goes", emptyList<Any>(), library.watching())
    }

    /** B633 */
    @Test fun whatTheFileItselfSaysOfItsSoundWinsOverAll() {
        val catalog = listed.copy(audioCodecs = listOf("TrueHD Atmos"), atmos = true)
        val plain = facts.copy(named = true).applyTo(catalog)
        assertEquals(facts.audio to false, plain.audioCodecs to plain.atmos)
        val tracks = facts.tracks!!
        val told = facts.heard(tracks.mapIndexed { i, t -> (if (i == 0) t.copy(name = "TrueHD Atmos 7.1") else t) to true })
        assertEquals(listOf("TrueHD Atmos 7.1", "DD 5.1", "AAC 2.0"), told.audio)
        assertEquals("TrueHD Atmos 7.1", told.tracks!![0].name)
        assertTrue(told.named && told.applyTo(listed.copy(atmos = false)).atmos)
        // One whose sound wasn't read yet keeps what is stored, and so does a list that isn't the same.
        val part = told.heard(tracks.map { it.copy(name = "TrueHD 7.1") to false })
        assertEquals(told, part)
        assertEquals(told, told.heard(tracks.take(1).map { it to false }))
    }

    @Test fun aHeaderIn3dMarksTheFile() {
        // Standard B328 and F124: the row says so, and nothing chooses it by itself.
        val s = facts.copy(playable = false, threeD = true).applyTo(listed)
        assertTrue(s.threeD && !s.playable)
        assertFalse(facts.applyTo(listed).threeD)
        val sbs = Stereo(StereoLayout.SIDE_BY_SIDE)
        val known = facts.copy(playable = true, threeD = true, stereo = sbs).applyTo(listed.copy(threeD = true))
        assertTrue("its header says how", known.playable && known.stereo == sbs)
        assertFalse("still not known", facts.copy(playable = true, threeD = true).applyTo(listed).plays(stereo2d = true))
        assertEquals("the header wins over the name", sbs, known.copy(stereo = Stereo(StereoLayout.OVER_UNDER)).let(facts.copy(stereo = sbs)::applyTo).stereo)
        assertNull("stored before it was asked how", FileFacts.parse(facts.copy(threeD = true).toJson()).threeD)
        assertEquals("ou-r", facts.copy(threeD = true, stereo = Stereo(StereoLayout.OVER_UNDER, rightFirst = true)).toJson().getString("layout"))
        assertTrue("the catalog's word stays", facts.applyTo(listed.copy(threeD = true)).threeD)
        assertFalse("stored before the header was asked", facts.copy(threeD = null).applyTo(listed).threeD)
    }

    /** F125 */
    @Test fun aFileCutShortIsMarked() {
        assertTrue(facts.copy(cut = true).applyTo(listed).cut)
        assertFalse("nobody has looked", facts.applyTo(listed).cut)
    }

    @Test fun audioIsGroupedByLanguage() {
        assertEquals(
            listOf("en" to listOf("TrueHD 7.1", "DD 5.1"), "es" to listOf("DD 5.1"), null to listOf("AAC 2.0")),
            facts.applyTo(listed).audioTracks.byLanguage().toList(),
        )
    }

    @Test fun names() {
        assertEquals("DD+ Atmos 5.1", audioName(MimeTypes.AUDIO_E_AC3_JOC, 6))
        assertEquals("DTS", audioName(MimeTypes.AUDIO_DTS, -1))
        // Standard F113.
        assertEquals(listOf("Opus 5.1", "Vorbis 2.0", "MP3 2.0", "MP2 2.0"),
            listOf(MimeTypes.AUDIO_OPUS to 6, MimeTypes.AUDIO_VORBIS to 2, MimeTypes.AUDIO_MPEG to 2, MimeTypes.AUDIO_MPEG_L2 to 2).map { (mime, n) -> audioName(mime, n) })
        assertEquals(Quality.UHD, qualityOf(3840, 1600))
        assertEquals(Quality.FHD, qualityOf(1920, 800))
        assertEquals(Quality.UNKNOWN, qualityOf(-1, -1))
    }
}

/** Standard F120: by a hash of the address, never the address. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class FileFactsStoreTest {
    /** F168: what was kept before lengths were looked at may be of a notice. */
    @Test fun `of an addon's file only what was read of the file itself counts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val facts = FileFacts(Quality.FHD, null, listOf("AAC 2.0"), emptyList(), emptyList(), playable = true, tracks = emptyList(), threeD = false)
        val old = facts.toJson().apply { remove("measured") }.toString()
        val uri = "addon:00000000-0000-0000-0000-000000000001/abc"
        context.getSharedPreferences("file_facts", 0).edit().putString(com.nubusoft.replayer.data.hashOf(uri), old).putString(com.nubusoft.replayer.data.hashOf("nebula://1"), old).commit()
        FileFactsStore.init(context)
        val file = Source(1, uri, Quality.UHD, false, false, emptyList(), emptyList(), false, 5)
        assertEquals(Quality.UHD, FileFactsStore.apply(file).quality)
        assertFalse(FileFactsStore.has(uri))
        assertEquals("any other's stays", Quality.FHD, FileFactsStore.apply(file.copy(uri = "nebula://1")).quality)
        FileFactsStore.put(uri, facts.copy(quality = Quality.HD))
        FileFactsStore.init(context)
        assertEquals(Quality.HD, FileFactsStore.apply(file).quality)
        val given = AddonLink(size = 9_000_000_000).apply { opened(3_000_000) }
        assertThrows("read ahead (B812), a notice changes nothing", java.io.IOException::class.java) { FileFactsStore.keep(uri, facts.copy(quality = Quality.SD), given) }
        assertEquals(Quality.HD, FileFactsStore.apply(file).quality)
        FileFactsStore.keep(uri, facts, given.apply { opened(9_000_000_000) })
        assertEquals(Quality.FHD, FileFactsStore.apply(file).quality)
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("file_facts", Context.MODE_PRIVATE)
    private val facts = FileFacts(Quality.UHD, "DV 8", listOf("DD 5.1"), listOf("es"), listOf("es"), true, listOf(AudioTrack("es", "DD 5.1")), false)
    private val link = "https://example.test/film.mkv?key=secret"
    // printf %s "$link" | shasum -a 256 | cut -c1-32
    private val hash = "3f42a62317250712af3f70facbf7b3d2"

    @Test fun whatWasKeptByItsAddressStaysUnderItsHash() {
        prefs.edit().putString(link, facts.toJson().toString()).putString("nebula://9", "not json").commit()
        FileFactsStore.init(context)
        assertEquals(facts, FileFactsStore.of(link))
        assertTrue(FileFactsStore.has(link))
        assertEquals(null, FileFactsStore.of("nebula://9"))
        assertTrue("${prefs.all.keys}", hash in prefs.all && prefs.all.keys.all { Regex("[0-9a-f]{32}").matches(it) })
        // The next start finds it there.
        FileFactsStore.init(context)
        assertEquals(facts, FileFactsStore.of(link))
        assertEquals(2, prefs.all.size)
    }

    /** F120 */
    @Test fun `a file of a server goes with its size and its date`() {
        FileFactsStore.init(context)
        val uri = "net:a/Films/Heat.mkv"
        val replaced = ArrayList<String>()
        FileFactsStore.onReplaced = { replaced += it }
        try {
            FileFactsStore.listed(uri, 5, 100, opened = true)
            FileFactsStore.put(uri, facts)
            // The same one, also to a server that has stopped saying one of them, and after starting again.
            FileFactsStore.listed(uri, 5, 100)
            FileFactsStore.listed(uri, 5, null, opened = true)
            FileFactsStore.init(context)
            FileFactsStore.listed(uri, null, 100)
            assertEquals(facts to emptyList<String>(), FileFactsStore.of(uri) to replaced)
            FileFactsStore.listed(uri, 5, 101)
            assertEquals(null to listOf(uri), FileFactsStore.of(uri) to replaced)
            // Told once, and what is read of the new one stays.
            FileFactsStore.listed(uri, 5, 101, opened = true)
            FileFactsStore.put(uri, facts)
            FileFactsStore.listed(uri, 5, 101)
            assertEquals(facts to 1, FileFactsStore.of(uri) to replaced.size)
            FileFactsStore.listed(uri, 6, 101, opened = true)
            FileFactsStore.init(context)
            assertEquals(null to 2, FileFactsStore.of(uri) to replaced.size)
            assertFalse(context.getSharedPreferences("file_stamps", Context.MODE_PRIVATE).all.keys.any { "Heat" in it })
        } finally { FileFactsStore.onReplaced = {} }
    }

    /** F125: what was read before anybody looked learns it by playing. */
    @Test fun `playing a file cut short adds it to what is known`() {
        FileFactsStore.init(context)
        FileFactsStore.putCut("nebula://unread")
        assertEquals("its header is still to be read", false, FileFactsStore.has("nebula://unread"))
        FileFactsStore.put("nebula://read", facts)
        FileFactsStore.putCut("nebula://read")
        assertEquals(facts.copy(cut = true), FileFactsStore.of("nebula://read"))
    }

    @Test fun aNewFileIsKeptByItsHash() {
        FileFactsStore.init(context)
        FileFactsStore.put(link, facts)
        assertEquals(setOf(hash), prefs.all.keys)
        assertEquals(facts, FileFactsStore.of(link))
    }
}
