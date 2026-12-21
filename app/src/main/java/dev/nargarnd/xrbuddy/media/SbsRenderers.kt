package dev.nargarnd.xrbuddy.media

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer

/**
 * The SBS player's renderers (#89): the phone's own decoders first, then FFmpeg's (NextLib), so
 * FFmpeg plays only a video that the phone's decoders refuse: H.264 10-bit ("Hi10P"), 4:2:2 and
 * 4:4:4, MPEG-2. FFmpeg writes its frames into the same Surface as a hardware decoder, so
 * `StereoView` gets them in the same way. FFmpeg's audio renderer plays what the phone's audio
 * decoders don't (DTS, TrueHD, ALAC); audio on the CPU costs little.
 *
 * Not NextLib's own `NextRenderersFactory`: that one replaces Media3's subtitle renderer with its
 * own (libass), and the SBS player draws Media3's subtitle cues itself.
 */
@UnstableApi
class SbsRenderers(context: Context) : DefaultRenderersFactory(context) {

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
            eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
        out += PhoneFirst(FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY))
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, out)
        out += FfmpegAudioRenderer(eventHandler, eventListener, audioSink)
    }

    /**
     * FFmpeg's video renderer says "handled" for every H.264, HEVC, AV1, VP8, VP9 and MPEG-2 track,
     * at any size or level, and the player gives a track to the renderer with the best answer.
     * When a phone decoder lists the track's codec and profile, this says "exceeds capabilities"
     * in its place: a phone decoder that handles the track wins, and one that also says "exceeds"
     * (a level, a size or a frame rate past what it lists) wins the tie as the first renderer, as
     * before FFmpeg was added. A 4K film then stays on the hardware and off the CPU.
     */
    private class PhoneFirst(private val ffmpeg: Renderer) : ForwardingRenderer(ffmpeg) {
        private val capabilities = object : RendererCapabilities by ffmpeg.capabilities {
            override fun supportsFormat(format: Format): Int {
                val support = ffmpeg.capabilities.supportsFormat(format)
                if (RendererCapabilities.getFormatSupport(support) != C.FORMAT_HANDLED || !phoneLists(format)) return support
                return RendererCapabilities.create(C.FORMAT_EXCEEDS_CAPABILITIES)
            }
        }

        override fun getCapabilities(): RendererCapabilities = capabilities
    }

    companion object {
        /**
         * Whether a phone decoder lists the codec and profile of [format]; true when that can't be
         * told. False for a codec with no phone decoder (MPEG-2 on many phones) and for a profile
         * that no decoder lists (H.264 10-bit, 4:2:2, 4:4:4).
         */
        fun phoneLists(format: Format): Boolean = runCatching {
            val mime = format.sampleMimeType ?: return true
            val decoders = MediaCodecUtil.getDecoderInfos(mime, false, false)
            if (decoders.isEmpty()) return false
            val profile = CodecSpecificDataUtil.getCodecProfileAndLevel(format)?.first ?: return true
            decoders.any { d -> d.profileLevels.any { it.profile == profile } }
        }.getOrDefault(true)
    }
}
