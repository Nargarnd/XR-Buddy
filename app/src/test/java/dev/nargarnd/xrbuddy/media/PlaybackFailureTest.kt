package dev.nargarnd.xrbuddy.media

import androidx.media3.common.PlaybackException
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PlaybackFailureTest {
    @Before fun english() = EnglishTexts.install()

    @Test fun `the field report's file is H264 10-bit, and the message says what plays in its place`() {
        assertEquals("H.264 10-bit", PlaybackFailure.codecName("video/avc", "avc1.6E0032"))
        assertEquals(
            "This video is H.264 10-bit, which this phone can't decode. An 8-bit H.264 or an HEVC file plays.",
            PlaybackFailure.undecodable("video/avc", "avc1.6E0032").toString(),
        )
    }

    @Test fun `H264 profiles a phone plays have no suffix`() {
        listOf("avc1.42E01E", "avc1.4D401F", "avc1.640028", "avc3.640028").forEach { assertEquals(it, "H.264", PlaybackFailure.codecName("video/avc", it)) }
    }

    @Test fun `the other H264 profiles phones don't decode are named`() {
        assertEquals("H.264 4:2:2", PlaybackFailure.codecName("video/avc", "avc1.7A0033"))
        assertEquals("H.264 4:4:4", PlaybackFailure.codecName("video/avc", "avc1.F40033"))
    }

    @Test fun `HEVC, AV1 and VP9 are named from the codecs string`() {
        assertEquals("HEVC", PlaybackFailure.codecName("video/hevc", "hvc1.1.6.L120.B0"))
        assertEquals("HEVC 10-bit", PlaybackFailure.codecName("video/hevc", "hvc1.2.4.L153.B0"))
        assertEquals("HEVC 10-bit", PlaybackFailure.codecName("video/hevc", "hev1.A2.4.L153.B0"))
        assertEquals("AV1", PlaybackFailure.codecName("video/av01", "av01.0.08M.10"))
        assertEquals("VP9", PlaybackFailure.codecName("video/x-vnd.on2.vp9", "vp09.00.40.08"))
    }

    @Test fun `with no codecs string the MIME type names the codec`() {
        assertEquals("H.264", PlaybackFailure.codecName("video/avc", null))
        assertEquals("MPEG-2", PlaybackFailure.codecName("video/mpeg2", null))
        assertEquals("VC-1", PlaybackFailure.codecName("video/wvc1", ""))
        assertEquals("x-other", PlaybackFailure.codecName("video/x-other", null))
        assertNull(PlaybackFailure.codecName(null, null))
    }

    @Test fun `only H264 10-bit gets the hint, and an unknown codec a plain sentence`() {
        assertEquals("This video is MPEG-2, which this phone can't decode.", PlaybackFailure.undecodable("video/mpeg2", null).toString())
        assertEquals("This phone can't decode this video.", PlaybackFailure.undecodable(null, null).toString())
    }

    @Test fun `a player error says what kind it is, with its code for a report`() {
        fun say(code: Int, mime: String? = "video/avc") = PlaybackFailure.describe(code, "CODE", mime, "avc1.640028").toString()
        assertEquals("The file can't be read. Choose it again. (CODE)", say(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertEquals("XR Buddy can't read this kind of file. (CODE)", say(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals("The video stopped with an error. (CODE)", say(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
    }

    @Test fun `a decoder error names the track that failed, not always the video`() {
        fun say(code: Int, mime: String?) = PlaybackFailure.describe(code, "CODE", mime, if (mime == "video/avc") "avc1.6E0032" else null).toString()
        assertEquals(
            "This video is H.264 10-bit, which this phone can't decode. An 8-bit H.264 or an HEVC file plays. (CODE)",
            say(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, "video/avc"),
        )
        assertEquals("This phone can't decode the sound of this video. (CODE)", say(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, "audio/true-hd"))
        assertEquals("A decoder of the phone stopped with an error. (CODE)", say(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null))
    }

    @Test fun `a decoder that ran and failed is not called missing`() {
        assertEquals(
            "The phone's decoder stopped on this video (H.264). (CODE)",
            PlaybackFailure.describe(PlaybackException.ERROR_CODE_DECODING_FAILED, "CODE", "video/avc", "avc1.640028").toString(),
        )
        assertEquals(
            "Another app took the phone's decoder. Play the film again. (CODE)",
            PlaybackFailure.describe(PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED, "CODE", "video/avc", "avc1.640028").toString(),
        )
    }

    @Test fun `a decoder that failed on an unknown format has no empty brackets`() =
        assertEquals(
            "The phone's decoder stopped on this video. (CODE)",
            PlaybackFailure.describe(PlaybackException.ERROR_CODE_DECODING_FAILED, "CODE", "video/", null).toString(),
        )

    @Test fun `the codes this file keeps as numbers are the player's`() {
        assertEquals(4003, PlaybackException.ERROR_CODE_DECODING_FAILED)
        assertEquals(4006, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED)
    }
}
