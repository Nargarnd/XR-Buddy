package dev.nargarnd.xrbuddy.media

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.nargarnd.xrbuddy.text.Texts
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * How the film remote names a film's audio and subtitle tracks, and which files it loads (#36).
 * [FilmTracks.of] needs Media3's Format, which needs Android: it is checked with diag `sbs:tracks`.
 */
class FilmTracksTest {
    @Before fun english() = EnglishTexts.install()

    @Test fun audioIsNamedByLanguageAndChannels() {
        assertEquals("Japanese · stereo", FilmTracks.label("ja", null, 2, C.TRACK_TYPE_AUDIO, 1).toString())
        assertEquals("English · 5.1", FilmTracks.label("en", null, 6, C.TRACK_TYPE_AUDIO, 2).toString())
    }

    @Test fun theFilesOwnNameWinsOverTheChannels() =
        assertEquals("English · Commentary", FilmTracks.label("en", "Commentary", 2, C.TRACK_TYPE_AUDIO, 1).toString())

    @Test fun subtitlesAreNamedByLanguageAndName() {
        assertEquals("English · Signs", FilmTracks.label("en", "Signs", Format.NO_VALUE, C.TRACK_TYPE_TEXT, 1).toString())
        assertEquals("Spanish", FilmTracks.label("es", "Spanish", Format.NO_VALUE, C.TRACK_TYPE_TEXT, 2).toString())
    }

    @Test fun aTrackWithNoNameIsNumbered() {
        assertEquals("Track 3", FilmTracks.label(null, null, Format.NO_VALUE, C.TRACK_TYPE_TEXT, 3).toString())
        assertEquals("Track 1", FilmTracks.label(C.LANGUAGE_UNDETERMINED, "", 0, C.TRACK_TYPE_AUDIO, 1).toString())
    }

    @Test fun aLanguageIsNamedInTheUsersLanguage() {
        val spanish = object : Texts by EnglishTexts { override val locale: Locale = Locale.forLanguageTag("es") }
        assertEquals("Japonés · stereo", FilmTracks.label("ja", null, 2, C.TRACK_TYPE_AUDIO, 1).text(spanish))
        // The log has it in English, and a tag that names no language stays as it is.
        assertEquals("Japanese · stereo", FilmTracks.label("ja", null, 2, C.TRACK_TYPE_AUDIO, 1).toString())
        assertEquals("qaa · mono", FilmTracks.label("qaa", null, 1, C.TRACK_TYPE_AUDIO, 1).text(spanish))
    }

    @Test fun aNameThatOnlySaysTheLanguageIsLeftOut() {
        listOf("Spanish", "Español", "español").forEach { assertEquals(it, "Spanish", FilmTracks.label("es", it, Format.NO_VALUE, C.TRACK_TYPE_TEXT, 1).toString()) }
        assertEquals("Spanish · Latino", FilmTracks.label("es", "Latino", Format.NO_VALUE, C.TRACK_TYPE_TEXT, 1).toString())
    }

    @Test fun onlySubtitleFilesAreLoaded() {
        assertEquals(MimeTypes.APPLICATION_SUBRIP, FilmTracks.subtitleMime("Episode 03.en.SRT"))
        assertEquals(MimeTypes.TEXT_VTT, FilmTracks.subtitleMime("a.vtt"))
        assertEquals(MimeTypes.TEXT_SSA, FilmTracks.subtitleMime("a.ass"))
        assertEquals(MimeTypes.TEXT_SSA, FilmTracks.subtitleMime("a.ssa"))
        assertNull(FilmTracks.subtitleMime("film.mkv"))
        assertNull(FilmTracks.subtitleMime("subtitles"))
    }
}
