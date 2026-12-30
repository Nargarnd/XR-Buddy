package dev.nargarnd.xrbuddy.media

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import java.util.Locale

/**
 * A film's audio and subtitle tracks, as the film remote on the phone lists them (#36). [Choice.key]
 * is `<group>:<track>` in the player's current tracks, for [SbsSession.selectTrack].
 */
data class FilmTracks(val audio: List<Choice> = emptyList(), val text: List<Choice> = emptyList()) {
    data class Choice(val key: String, val label: UiText, val selected: Boolean)

    /** No subtitle track selected: "Off" is the selected row. */
    val textOff: Boolean get() = text.none { it.selected }

    companion object {
        /** The tracks of [tracks] the player can play; a subtitle track labelled [fileLabel] came from a loaded file. */
        fun of(tracks: Tracks, fileLabel: String?): FilmTracks {
            val audio = mutableListOf<Choice>()
            val text = mutableListOf<Choice>()
            tracks.groups.forEachIndexed { g, group ->
                val list = when (group.type) { C.TRACK_TYPE_AUDIO -> audio; C.TRACK_TYPE_TEXT -> text; else -> return@forEachIndexed }
                for (t in 0 until group.length) {
                    if (!group.isTrackSupported(t)) continue
                    val f = group.getTrackFormat(t)
                    val label = if (fileLabel != null && f.label == fileLabel) UiText(R.string.film_track_file, fileLabel) else label(f, group.type, list.size + 1)
                    list += Choice("$g:$t", label, group.isTrackSelected(t))
                }
            }
            return FilmTracks(audio, text)
        }

        /** "Japanese · stereo", "English · Signs", "Track 2" when the file says nothing. */
        internal fun label(language: String?, name: String?, channels: Int, type: Int, number: Int): UiText {
            val lang = language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }?.let { UiText.language(it) }
            // The file's own name for the track, but not one that only says the language again, in English or in that language.
            val own = language?.let { Locale.forLanguageTag(it) }?.let { it.getDisplayLanguage(it) }
            val extra = name?.takeIf { it.isNotBlank() && !it.equals(lang?.toString(), ignoreCase = true) && !it.equals(own, ignoreCase = true) }?.let { UiText.plain(it) }
                ?: if (type == C.TRACK_TYPE_AUDIO) channelsName(channels) else null
            return if (lang != null && extra != null) UiText(R.string.film_track_two, lang, extra)
            else lang ?: extra ?: UiText(R.string.film_track_number, number)
        }

        private fun label(f: Format, type: Int, number: Int) = label(f.language, f.label, f.channelCount, type, number)

        private fun channelsName(channels: Int): UiText? = when (channels) {
            1 -> UiText(R.string.film_sound_mono); 2 -> UiText(R.string.film_sound_stereo); 6 -> UiText.plain("5.1"); 8 -> UiText.plain("7.1"); else -> null
        }

        /** The subtitle formats a loaded file may have, by its name; null for any other file. */
        fun subtitleMime(fileName: String): String? = when (fileName.substringAfterLast('.', "").lowercase()) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "vtt", "webvtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            else -> null
        }
    }
}
