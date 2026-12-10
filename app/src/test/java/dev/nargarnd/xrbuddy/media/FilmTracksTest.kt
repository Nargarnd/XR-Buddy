package dev.nargarnd.xrbuddy.media

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * How the film remote names a film's audio and subtitle tracks, and which files it loads (#36).
 * [FilmTracks.of] needs Media3's Format, which needs Android: it is checked with diag `sbs:tracks`.
 */
class FilmTracksTest {

    @Test fun audioIsNamedByLanguageAndChannels() {
        assertEquals("Japanese · stereo", FilmTracks.label("ja", null, 2, C.TRACK_TYPE_AUDIO, 1))
        assertEquals("English · 5.1", FilmTracks.label("en", null, 6, C.TRACK_TYPE_AUDIO, 2))
    }

    @Test fun theFilesOwnNameWinsOverTheChannels() =
        assertEquals("English · Commentary", FilmTracks.label("en", "Commentary", 2, C.TRACK_TYPE_AUDIO, 1))

    @Test fun subtitlesAreNamedByLanguageAndName() {
        assertEquals("English · Signs", FilmTracks.label("en", "Signs", Format.NO_VALUE, C.TRACK_TYPE_TEXT, 1))
        assertEquals("Spanish", FilmTracks.label("es", "Spanish", Format.NO_VALUE, C.TRACK_TYPE_TEXT, 2))
    }

    @Test fun aTrackWithNoNameIsNumbered() {
        assertEquals("Track 3", FilmTracks.label(null, null, Format.NO_VALUE, C.TRACK_TYPE_TEXT, 3))
        assertEquals("Track 1", FilmTracks.label(C.LANGUAGE_UNDETERMINED, "", 0, C.TRACK_TYPE_AUDIO, 1))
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
