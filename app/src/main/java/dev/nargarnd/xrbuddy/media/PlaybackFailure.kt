package dev.nargarnd.xrbuddy.media

/**
 * What the SBS screen says when a film can't play (#90), in words a user understands. A film that
 * failed with no message was opened again and again, and each try re-plugged the glasses.
 */
object PlaybackFailure {

    /**
     * The video codec in words, from the track's sample MIME type and its RFC 6381 codecs string
     * ("avc1.6E0032" is H.264 High 10): "H.264 10-bit", "HEVC", "AV1". Null when neither says.
     */
    fun codecName(mime: String?, codecs: String?): String? {
        val c = codecs?.trim()?.lowercase().orEmpty()
        return when {
            c.startsWith("avc1") || c.startsWith("avc3") -> "H.264" + when (c.substringAfter('.', "").take(2)) {
                "6e" -> " 10-bit"
                "7a" -> " 4:2:2"
                "f4" -> " 4:4:4"
                else -> ""
            }
            // hvc1.<profile space and idc>...: 2 is Main 10.
            c.startsWith("hvc1") || c.startsWith("hev1") -> "HEVC" + if (c.split('.').getOrNull(1)?.trimStart('a', 'b', 'c') == "2") " 10-bit" else ""
            c.startsWith("av01") -> "AV1"
            c.startsWith("vp09") -> "VP9"
            c.startsWith("vp08") || c == "vp8" -> "VP8"
            c.startsWith("dvh") || c.startsWith("dva") -> "Dolby Vision"
            else -> when (mime?.lowercase()) {
                "video/avc" -> "H.264"
                "video/hevc" -> "HEVC"
                "video/av01" -> "AV1"
                "video/x-vnd.on2.vp9" -> "VP9"
                "video/x-vnd.on2.vp8" -> "VP8"
                "video/mpeg2" -> "MPEG-2"
                "video/mp4v-es" -> "MPEG-4"
                "video/wvc1" -> "VC-1"
                "video/dolby-vision" -> "Dolby Vision"
                null -> null
                else -> mime.substringAfter('/').takeIf { it.isNotBlank() }
            }
        }
    }

    /** The phone has no decoder for this film's video: checked before the glasses switch (#90). */
    fun undecodable(mime: String?, codecs: String?): String {
        val name = codecName(mime, codecs) ?: return "This phone can't decode this video."
        // The one case seen in the field, and what to use in its place.
        val hint = if (name == "H.264 10-bit") " An 8-bit H.264 or an HEVC file plays." else ""
        return "This video is $name, which this phone can't decode.$hint"
    }

    /**
     * A player error in words. [code] is a `PlaybackException.ERROR_CODE_*`: 2xxx reading the file,
     * 3xxx its format, 4xxx the decoders; [codeName] goes with a problem report. [mime] and
     * [codecs] are those of the track whose decoder failed (video or audio), when the error has one.
     */
    fun describe(code: Int, codeName: String, mime: String?, codecs: String?): String {
        val video = mime?.startsWith("video/") == true
        val what = when {
            code in 2000..2999 -> "The file can't be read. Choose it again."
            code in 3000..3999 -> "XR Buddy can't read this kind of file."
            code == RESOURCES_RECLAIMED -> "Another app took the phone's decoder. Play the film again."
            code !in 4000..4999 -> "The video stopped with an error."
            mime?.startsWith("audio/") == true -> "This phone can't decode the sound of this video."
            // A decoder that ran and then failed: the phone has one, so it is not "can't decode".
            video && code == DECODING_FAILED -> "The phone's decoder stopped on this video" + (codecName(mime, codecs)?.let { " ($it)." } ?: ".")
            video -> undecodable(mime, codecs)
            else -> "A decoder of the phone stopped with an error."
        }
        return "$what ($codeName)"
    }

    /** `PlaybackException.ERROR_CODE_DECODING_FAILED` and `ERROR_CODE_DECODING_RESOURCES_RECLAIMED`. */
    private const val DECODING_FAILED = 4003
    private const val RESOURCES_RECLAIMED = 4006
}
