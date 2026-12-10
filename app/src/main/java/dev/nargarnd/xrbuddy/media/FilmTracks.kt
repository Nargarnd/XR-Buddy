package dev.nargarnd.xrbuddy.media

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import java.util.Locale

/**
 * A film's audio and subtitle tracks, as the film remote on the phone lists them (#36). [Choice.key]
 * is `<group>:<track>` in the player's current tracks, for [SbsSession.selectTrack].
 */
data class FilmTracks(val audio: List<Choice> = emptyList(), val text: List<Choice> = emptyList()) {
    data class Choice(val key: String, val label: String, val selected: Boolean)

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
                    val label = if (fileLabel != null && f.label == fileLabel) "$fileLabel · file" else label(f, group.type, list.size + 1)
                    list += Choice("$g:$t", label, group.isTrackSelected(t))
                }
            }
            return FilmTracks(audio, text)
        }

        /** "Japanese · stereo", "English · Signs", "Track 2" when the file says nothing. */
        internal fun label(language: String?, name: String?, channels: Int, type: Int, number: Int): String {
            val lang = language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
                ?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH).ifBlank { it } }
            val extra = name?.takeIf { it.isNotBlank() && !it.equals(lang, ignoreCase = true) }
                ?: if (type == C.TRACK_TYPE_AUDIO) channelsName(channels) else null
            return listOfNotNull(lang, extra).joinToString(" · ").ifEmpty { "Track $number" }
        }

        private fun label(f: Format, type: Int, number: Int) = label(f.language, f.label, f.channelCount, type, number)

        private fun channelsName(channels: Int): String? = when (channels) {
            1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null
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
