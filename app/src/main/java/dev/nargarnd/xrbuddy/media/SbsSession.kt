package dev.nargarnd.xrbuddy.media

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Surface
import androidx.annotation.StringRes
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.media.depth.DepthEngine
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.text.UiText
import dev.nargarnd.xrbuddy.text.us
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Side-by-side video on the glasses. One ExoPlayer lives here, in the app process: the phone UI
 * is the remote (pick a file, play/pause, seek, stop) and [SbsPlayerActivity] on the glasses is
 * only the screen. The flow is: read the file and check that the phone has a decoder for its video
 * (if not, the SBS screen says why and nothing switches, [failure]); switch the canvas to 3D SBS
 * (display re-plug, the session restarts), launch the player activity on the glasses once the
 * session is back, and switch the canvas back when playback ends or is stopped.
 *
 * Geometry: in the 3D SBS canvas the left half of the 3840-wide display goes to the left eye.
 * [StereoView] draws each eye's part of the source into its own half, letterboxed to that eye's
 * true aspect ratio, which [stereoFrame] works out: a full-SBS/TB file uses its halves as they are,
 * a half-SBS/TB file (both views squeezed into a normal frame) is unsqueezed back to the frame's
 * own aspect, and a 2D file is shown whole in both eyes. HDR10/HLG files are tone mapped there too.
 *
 * Immersive 3D ("AI 3D") turns a 2D file into stereo: while that format is chosen a [DepthEngine]
 * runs a monocular depth model on the frames and [StereoView] synthesizes the two eye views from
 * it. The model ships in the APK ([DepthEngine.BUNDLED]).
 */
class SbsSession(private val app: XrBuddyApp) {

    private companion object {
        const val FILM_PREFS = "sbs"
        const val FILM_STRENGTH = "strength"
        const val MAX_RECENT = 12
        /** How often the position of a film that plays is stored. */
        const val SAVE_EVERY_MS = 30_000L
        /** How long [start] waits for the film to be read before the glasses switch. */
        const val GATE_MS = 8_000L
        /**
         * How long [startWithSession] waits for its session: a start takes 1-3 s, more when Android
         * first asks for the glasses' USB permission and the user answers.
         */
        const val SESSION_FOR_FILM_MS = 45_000L
        /** How long [startWithSession] lets a film kept from before an unplug finish coming back. */
        const val SBS_IDLE_MS = 25_000L
        /** How long the glasses may take to go back after a film ([awaitCanvas]): some switches in a row, each 3 s. */
        const val RESTORE_MS = 20_000L
        /** With no switch on its way, off USB or without a session for this long, the glasses don't go back any more. */
        const val GONE_MS = 5_000L
        /** [FilmHold] of the film that runs, while it runs. */
        const val KEY_HOLD = "filmHold"
        /** Glasses back with no session: how long a session that starts by itself is given first. */
        const val NO_SESSION_SETTLE_MS = 3_000L
        const val RESUME_MIN_MS = 5_000L
        const val END_MARGIN_MS = 10_000L
    }

    /** [label]: the plain name on the video page (#146); [short]: the usual name, as its hint and on the film remote. */
    enum class Format(@param:StringRes val label: Int, @param:StringRes val short: Int) {
        Auto(R.string.film_format_auto, R.string.film_format_auto_short),
        Full(R.string.film_format_full, R.string.film_format_full_short),
        Half(R.string.film_format_half, R.string.film_format_half_short),
        TopBottom(R.string.film_format_tb, R.string.film_format_tb_short),
        Mono(R.string.film_format_mono, R.string.film_format_mono_short),
        Immersive(R.string.film_format_immersive, R.string.film_format_immersive_short),
    }

    /**
     * Immersive 3D depth strength: how far (fraction of the picture width) the nearest and farthest
     * points move in each eye. Kept moderate: from about 0.01 a near object's jump opens gaps beside it
     * wide enough to warp whatever stands next to it, and no fill can show what it hides.
     */
    enum class Strength(@param:StringRes val label: Int, val shift: Float) {
        Weak(R.string.film_strength_weak, 0.0035f), Medium(R.string.film_strength_medium, 0.0055f), Strong(R.string.film_strength_strong, 0.008f);

        companion object {
            /** Until the user picks one, for films and the 3D desktop alike. */
            val Default = Medium

            fun of(name: String?): Strength = entries.firstOrNull { it.name == name } ?: Default

            /**
             * The 3D desktop's strength from what is stored: [desktop], or [Default] while the user never
             * picked one. A pick stores the film's value ([film]) too, but the desktop's was also stored
             * with any other setting, as the Weak it started at before (#217).
             */
            fun ofDesktop(desktop: String?, film: String?): Strength = if (film == null) Default else of(desktop)

            /** The film's stored strength, null while the user never picked one. */
            fun storedForFilms(context: Context): String? =
                context.getSharedPreferences(FILM_PREFS, Context.MODE_PRIVATE).getString(FILM_STRENGTH, null)
        }
    }

    sealed interface State {
        data object Idle : State
        /** [step]: a full text of its own ("Reading the video…"). */
        data class Preparing(val step: UiText) : State
        data class Playing(
            val title: String,
            val positionMs: Long,
            val durationMs: Long,
            val paused: Boolean,
            val videoWidth: Int,
            val videoHeight: Int,
            /** Null until the video size is known. */
            val frame: StereoFrame?,
        ) : State
        data object Restoring : State
    }

    /** A video opened from XR Buddy, newest first in [recent]; [positionMs] is where it was left (= duration when watched). */
    data class Recent(val uri: Uri, val title: String, val durationMs: Long = 0, val positionMs: Long = 0, val subtitleUri: Uri? = null) {
        val watched get() = durationMs > 0 && positionMs >= durationMs - minOf(END_MARGIN_MS, durationMs / 20)
        /** Where playback starts: where it was left, unless that is the very start or the end. */
        val resumeAtMs get() = if (positionMs >= RESUME_MIN_MS && !watched) positionMs else 0L
    }

    private val prefs = app.getSharedPreferences(FILM_PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val log: (String) -> Unit = app.log::log

    private val _state = MutableStateFlow<State>(State.Idle)
    private val _failure = MutableStateFlow<UiText?>(null)
    /** Why the last film did not play, for the SBS screen (#90); null once another film is chosen or started. */
    val failure: StateFlow<UiText?> = _failure
    /**
     * Open from [start] until the phone is known to play the film: completed with null (it plays)
     * or with what to tell the user. Nothing switches on the glasses before it (#90).
     */
    private var gate: CompletableDeferred<UiText?>? = null
    /** The film is known to play (or is a debug preview): the depth engine may start ([updateDepth]). */
    private var depthAllowed = false
    /** The film's track list was checked for a decoder: once a film, also one chosen while another plays. */
    private var tracksChecked = false
    val state: StateFlow<State> = _state

    private val _lastUri = MutableStateFlow(prefs.getString("uri", null)?.let(Uri::parse))
    val lastUri: StateFlow<Uri?> = _lastUri
    private val _lastTitle = MutableStateFlow(prefs.getString("title", "") ?: "")
    val lastTitle: StateFlow<String> = _lastTitle
    private val _format = MutableStateFlow(prefs.getString("format", null)?.let { n -> Format.entries.firstOrNull { it.name == n } } ?: Format.Auto)
    val format: StateFlow<Format> = _format
    private val _autoRevert = MutableStateFlow(prefs.getBoolean("autoRevert", true))
    val autoRevert: StateFlow<Boolean> = _autoRevert
    private val _zoom = MutableStateFlow(prefs.getFloat("zoom", 1f))
    val zoom: StateFlow<Float> = _zoom
    private val _recent = MutableStateFlow(loadRecent())
    val recent: StateFlow<List<Recent>> = _recent
    private val thumbs = HashMap<Uri, Bitmap>()
    private val _strength = MutableStateFlow(Strength.of(prefs.getString(FILM_STRENGTH, null)))
    val strength: StateFlow<Strength> = _strength

    /** The playing film's audio and subtitle tracks, for the film remote. */
    private val _tracks = MutableStateFlow(FilmTracks())
    val tracks: StateFlow<FilmTracks> = _tracks

    /** The subtitles to show now, drawn once per eye by the player on the glasses. */
    private val _cues = MutableStateFlow<List<Cue>>(emptyList())
    val cues: StateFlow<List<Cue>> = _cues

    /** The name of the subtitle file loaded for the playing film, its track's label; null for none. */
    private var subtitleFile: String? = null
    /** A subtitle file was just loaded: select its track once the player lists it. */
    private var selectSubtitleFile = false
    /** The audio track picked before a subtitle file re-prepared the film, picked again once listed. */
    private var keepAudio: androidx.media3.common.Format? = null
    /** The film remote was opened for the playing film (once per film). */
    private var remoteOpened = false

    /** The running depth engine while Immersive 3D is playing, for [StereoView]. */
    private val _depth = MutableStateFlow<DepthEngine?>(null)
    val depth: StateFlow<DepthEngine?> = _depth

    /** Main thread only. */
    var player: ExoPlayer? = null
        private set

    /** The decoders that play [player]'s video and audio: a phone decoder (`c2.…`) or FFmpeg's (`ffmpeg…`). Main thread. */
    private var videoDecoder: String? = null
    private var audioDecoder: String? = null

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private val decoderListener = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        override fun onVideoDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            videoDecoder = decoderName
            log("SBS: decoder for the video: $decoderName")
        }
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        override fun onAudioDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            audioDecoder = decoderName
            log("SBS: decoder for the audio: $decoderName")
        }
    }

    /** For diag `sbs:decoders`: the decoders in use, the tracks they play and the video frames shown and dropped. Main thread. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun decoderReport(): String {
        val p = player ?: return "SBS decoders: no player"
        val v = p.videoFormat
        val a = p.audioFormat
        val frames = p.videoDecoderCounters?.let { c ->
            c.ensureUpdated()
            "; frames shown ${c.renderedOutputBufferCount}, dropped ${c.droppedBufferCount}"
        }.orEmpty()
        return "SBS decoders: video ${videoDecoder ?: "none"} (${v?.sampleMimeType} ${v?.codecs}), " +
            "audio ${audioDecoder ?: "none"} (${a?.sampleMimeType})$frames; FFmpeg ${FfmpegLibrary.getVersion() ?: "not loaded"}"
    }
    private var title = ""
    /** The file in [player], for saving where it was left. */
    private var playingUri: Uri? = null
    private var videoSize: VideoSize = VideoSize.UNKNOWN
    private var hdr = HdrTransfer.None
    private var peakNits = 1000f
    private var revertTo: Canvas? = null

    /**
     * Android 17+: the display mode (3D desktop, 3D Game, HUD) left for the film, restored after it.
     * There the player can't open on the glasses display above the desktop's renderer; it opens on
     * the plain work display instead, so the session goes to Standard for the film.
     */
    private var restoreMode: SessionManager.DisplayMode? = null

    /**
     * Android 17+: the 3D desktop setting was held off for the film. It means "a 3D desktop whenever
     * the glasses are in 3D SBS", so with the glasses on another canvas (switched with their own
     * buttons) the film's switch to 3D SBS would have started a 3D desktop under the player.
     */
    private var restoreDesktopSetting = false

    private var launchJob: Job? = null
    /** A film asked for while the glasses go back from the last one ([State.Restoring]). */
    private var afterRestore: Uri? = null
    private var tickerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * What a film set aside and is still to be put back ([FilmHold], kept in the preferences): left
     * by a process that died during the film, or by a film that ended with the glasses unplugged.
     * Put back through [stop] once a session runs ([recoverWhenActive]). Null when there is none.
     */
    private var pendingHold: FilmHold? = null
    private var recoverJob: Job? = null

    init {
        // After the fields [stop] uses: the recovery may call it.
        FilmHold.decode(prefs.getString(KEY_HOLD, null))?.let { held ->
            log("SBS: the app stopped during a film; putting back what it set aside once a session runs (${describe(held)})")
            recoverWhenActive(held)
        }
        // Glasses unplugged during a film. Android 17 moves the player's task to the phone and leaves
        // it stopped behind the app, neither resumed nor destroyed, so [onPlayerActivityGone] never
        // comes: stop here. The display alone goes away for a canvas re-plug, with the glasses on USB.
        scope.launch {
            combine(app.displays.display, app.glasses.usbPresent) { d, usb -> d == null && !usb }
                .distinctUntilChanged()
                .collect { gone ->
                    if (gone && (_state.value is State.Playing || _state.value is State.Preparing)) {
                        log("SBS: the glasses were unplugged during the film; stopping")
                        stop(revert = false)
                    }
                }
        }
    }

    private fun describe(h: FilmHold) = listOfNotNull(
        h.mode?.let { "mode ${it.label}" }, "the 3D desktop setting".takeIf { h.desktopSetting }, h.revertTo?.let { "canvas ${it.label}" },
    ).joinToString(", ")

    /** Diag `sbs:hold`: what is kept to be put back, if anything. */
    fun holdReport(): String = FilmHold.decode(prefs.getString(KEY_HOLD, null))?.let { "SBS hold: ${describe(it)}" + if (pendingHold != null) " (waiting for a session)" else "" }
        ?: "SBS hold: none"

    /**
     * Puts [held] back through [stop] once a session runs with the glasses on USB and no film is on
     * its way (a film started first takes the hold over in [begin]).
     */
    private fun recoverWhenActive(held: FilmHold) {
        pendingHold = held
        recoverJob?.cancel()
        recoverJob = scope.launch {
            val canvasJob = launch { canvasWithoutSession(held) }
            combine(app.session.state, _state, app.glasses.usbPresent) { s, sbs, usb -> s is SessionManager.State.Active && sbs is State.Idle && usb }
                .first { it }
            canvasJob.cancel()
            pendingHold = null
            restoreMode = held.mode
            restoreDesktopSetting = held.desktopSetting
            // The canvas unless the glasses report another one than the film left them in: since then
            // their buttons or the other XR Buddy build may have moved them. Not reported yet (the link
            // opens after the session starts) counts as still there.
            revertTo = held.revertTo?.takeIf { app.glasses.currentCanvas.let { c -> c == null || c == Canvas.Sbs3D } }
            stop(revert = true)
        }
    }

    /**
     * The glasses are back on USB with no session (re-plugged after a film that ended with them
     * unplugged, or the app restarted after it died during one): they are still in the film's 3D SBS
     * canvas, where the phone's mirrored screen shows split in two. Put them back on the canvas they
     * had before the film, or Standard when the film left a mode (that mode needs a session, and comes
     * back with it). Checked again on every change until it is done: a session that fails to start, or
     * glasses unplugged again before their canvas was read, leave the job waiting, not finished.
     */
    private suspend fun canvasWithoutSession(held: FilmHold) {
        // The 3D desktop setting alone: the film left the canvas as it was.
        if (held.mode == null && held.revertTo == null) return
        val target = held.revertTo ?: Canvas.Standard
        fun free() = app.session.state.value.let { it is SessionManager.State.Idle || it is SessionManager.State.Error } &&
            _state.value is State.Idle && app.glasses.usbPresent.value && app.displays.display.value != null
        while (true) {
            combine(app.session.state, _state, app.glasses.usbPresent, app.displays.display, app.glasses.state) { _, _, _, _, g -> free() to Canvas.of(g.displayMode) }
                .distinctUntilChanged()
                // Known once the link has read it. With no session the link opens only on demand, and
                // asks for the USB permission if this build has none: needed to switch the canvas.
                .onEach { (free, canvas) -> if (free && canvas == null) app.glasses.connect() }
                .first { (free, canvas) -> free && canvas != null }
            // A session that starts by itself on the re-plug puts everything back: no switch before it.
            delay(NO_SESSION_SETTLE_MS)
            if (!free()) continue
            if (app.glasses.currentCanvas != Canvas.Sbs3D) return
            log("SBS: the glasses are back without a session; canvas back to ${target.label} until the session puts the rest back")
            app.glasses.setCanvas(target)
            return
        }
    }

    private fun saveHold(h: FilmHold?) {
        prefs.edit().apply { if (h == null || h.isEmpty) remove(KEY_HOLD) else putString(KEY_HOLD, h.encode()) }.apply()
    }

    /** Keeps what [begin] set aside, so that a process that dies during the film puts it back on its next start. */
    private fun keepHold() = saveHold(FilmHold(restoreMode, restoreDesktopSetting, revertTo))

    fun setFormat(f: Format) { _format.value = f; prefs.edit().putString("format", f.name).apply(); updateDepth(); publishPlaying() }
    fun setStrength(s: Strength) { _strength.value = s; prefs.edit().putString(FILM_STRENGTH, s.name).apply(); publishPlaying() }

    /** Debug (DiagReceiver): show the depth map instead of the picture in Immersive 3D. */
    var showDepth = false
        set(value) { field = value; publishPlaying() }

    /** Starts the depth engine when Immersive 3D is wanted during playback, stops it otherwise. */
    private fun updateDepth() {
        // Not before the film is known to play: a compile can't be given up, and each try of a
        // film that can't play started one (#90).
        val want = player != null && depthAllowed && _format.value == Format.Immersive
        if (want && _depth.value == null) {
            _depth.value = DepthEngine.open(app, log)
        } else if (!want) {
            _depth.value?.close()
            _depth.value = null
        }
    }
    fun setAutoRevert(on: Boolean) { _autoRevert.value = on; prefs.edit().putBoolean("autoRevert", on).apply() }

    /** 1.0 (whole picture) to 2.0; crops into the picture inside each eye. */
    fun setZoom(z: Float) {
        val v = (Math.round(z.coerceIn(1f, 2f) * 10f) / 10f)
        _zoom.value = v
        prefs.edit().putFloat("zoom", v).apply()
        publishPlaying()
    }

    /** From the document picker: keeps read access across restarts and remembers the file. */
    fun remember(uri: Uri) {
        runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val name = displayName(uri)
        _failure.value = null
        _lastUri.value = uri
        _lastTitle.value = name
        prefs.edit().putString("uri", uri.toString()).putString("title", name).apply()
        val old = _recent.value.firstOrNull { it.uri == uri }
        val list = listOf(old?.copy(title = name) ?: Recent(uri, name)) + _recent.value.filter { it.uri != uri }
        list.drop(MAX_RECENT).forEach(::release)
        saveRecent(list.take(MAX_RECENT))
        log("SBS: chose $name")
    }

    /**
     * From the change-video sheet: remembers [uri] and, while a film plays, plays [uri] in its place
     * (same player, the glasses stay in 3D SBS). Idle, it only becomes the video to play.
     */
    fun choose(uri: Uri) {
        remember(uri)
        val p = player ?: return
        if (uri == playingUri) return
        savePosition()
        log("SBS: switching to ${_lastTitle.value}")
        title = _lastTitle.value
        playingUri = uri
        tracksChecked = false
        videoSize = VideoSize.UNKNOWN
        hdr = HdrTransfer.None
        peakNits = 1000f
        // Another film: its own subtitle file, and the player's default tracks (not the last film's picks or "off").
        val subtitle = savedSubtitle(uri)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().clearOverrides().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        p.setMediaItem(mediaItem(uri, subtitle), _recent.value.firstOrNull { it.uri == uri }?.resumeAtMs ?: 0L)
        p.prepare()
        _depth.value?.reset()
        publishPlaying()
    }

    /** Drops [uri] from the recent list and gives back its read permission. */
    fun forget(uri: Uri) {
        _recent.value.firstOrNull { it.uri == uri }?.let(::release)
        saveRecent(_recent.value.filter { it.uri != uri })
        if (_lastUri.value == uri) {
            _failure.value = null // it was this film's
            val next = _recent.value.firstOrNull()
            _lastUri.value = next?.uri
            _lastTitle.value = next?.title ?: ""
            prefs.edit().putString("uri", next?.uri?.toString()).putString("title", next?.title ?: "").apply()
        }
    }

    /**
     * For the change-video sheet: drops files that can no longer be read (moved, deleted, permission
     * gone) and fills in missing durations. Slow (opens each file); call off the main thread's hot path.
     */
    suspend fun refreshRecent() {
        val before = _recent.value
        val checked = withContext(Dispatchers.IO) {
            before.mapNotNull { r ->
                val ok = runCatching { app.contentResolver.openFileDescriptor(r.uri, "r")?.use { true } ?: false }.getOrDefault(false)
                when {
                    !ok -> null
                    r.durationMs > 0 -> r
                    else -> r.copy(durationMs = metaDuration(r.uri))
                }
            }
        }
        // Of the films looked at: one opened meanwhile was not.
        val gone = before.filter { r -> checked.none { it.uri == r.uri } }
        if (gone.isNotEmpty()) log("SBS: ${gone.size} recent video(s) no longer readable; dropped")
        gone.forEach { forget(it.uri) }
        // Only a duration that is missing: a position and a duration saved meanwhile stay.
        saveRecent(_recent.value.map { r -> if (r.durationMs > 0) r else r.copy(durationMs = checked.firstOrNull { it.uri == r.uri }?.durationMs ?: 0L) })
    }

    /** A small frame of [uri] for the player card and the sheet (memory, then disk cache, then the file). */
    suspend fun thumbnail(uri: Uri): Bitmap? {
        thumbs[uri]?.let { return it }
        val bmp = withContext(Dispatchers.IO) {
            val file = File(app.cacheDir, "sbs-thumbs/${uri.toString().hashCode().toUInt().toString(16)}.jpg")
            file.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) } ?: runCatching {
                MediaMetadataRetriever().use { r ->
                    r.setDataSource(app, uri)
                    val durUs = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000
                    r.getScaledFrameAtTime(durUs / 10, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
                }
            }.getOrNull()?.also { b ->
                runCatching { file.parentFile?.mkdirs(); file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
            }
        } ?: return null
        thumbs[uri] = bmp
        return bmp
    }

    private fun metaDuration(uri: Uri): Long = runCatching {
        MediaMetadataRetriever().use { r ->
            r.setDataSource(app, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }
    }.getOrDefault(0L)

    private fun release(r: Recent) {
        if (r.uri.scheme == "content") runCatching { app.contentResolver.releasePersistableUriPermission(r.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        r.subtitleUri?.let { releaseSubtitle(it, keptBy = _recent.value.filter { o -> o.uri != r.uri }) }
        thumbs.remove(r.uri)
        File(app.cacheDir, "sbs-thumbs/${r.uri.toString().hashCode().toUInt().toString(16)}.jpg").delete()
    }

    /** Gives back the read access kept for a subtitle file no recent film uses any more (Android limits how many an app holds). */
    private fun releaseSubtitle(sub: Uri, keptBy: List<Recent> = _recent.value) {
        if (sub.scheme != "content" || keptBy.any { it.subtitleUri == sub }) return
        runCatching { app.contentResolver.releasePersistableUriPermission(sub, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Stores where the playing file was left, for resuming it and for the sheet's progress bars. */
    private fun savePosition() {
        val p = player ?: return
        val uri = playingUri ?: return
        val dur = p.duration.takeIf { it > 0 } ?: return
        val pos = if (p.playbackState == Player.STATE_ENDED) dur else p.currentPosition.coerceIn(0L, dur)
        saveRecent(_recent.value.map { if (it.uri == uri) it.copy(durationMs = dur, positionMs = pos) else it })
    }

    private fun loadRecent(): List<Recent> {
        val json = prefs.getString("recent", null)
        if (json == null) {
            // Before the list: only the last file was kept.
            val uri = prefs.getString("uri", null)?.let(Uri::parse) ?: return emptyList()
            return listOf(Recent(uri, prefs.getString("title", "") ?: ""))
        }
        return runCatching {
            val a = JSONArray(json)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Recent(Uri.parse(o.getString("uri")), o.optString("title"), o.optLong("duration"), o.optLong("position"),
                    o.optString("subtitle").takeIf { it.isNotEmpty() }?.let(Uri::parse))
            }
        }.getOrDefault(emptyList())
    }

    private fun saveRecent(list: List<Recent>) {
        _recent.value = list
        val a = JSONArray()
        list.forEach { r ->
            val o = JSONObject().put("uri", r.uri.toString()).put("title", r.title).put("duration", r.durationMs).put("position", r.positionMs)
            r.subtitleUri?.let { o.put("subtitle", it.toString()) }
            a.put(o)
        }
        prefs.edit().putString("recent", a.toString()).apply()
    }

    private fun displayName(uri: Uri): String {
        if (uri.scheme == "file") return uri.lastPathSegment ?: uri.toString()
        return runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: uri.toString()
    }

    private val _startingSession = MutableStateFlow(false)
    /** [startWithSession] waits for the session it asked for; the video page shows it on its button. */
    val startingSession: StateFlow<Boolean> = _startingSession

    /**
     * One tap from the video page with no session (#146): starts a session, then the film. The film
     * starts only once the session is Active: a film started against a session that fails would
     * switch the glasses to 3D SBS and back for nothing. A session that fails says why where a
     * film's failure shows.
     */
    fun startWithSession(uri: Uri? = null) {
        val session = app.session
        // The switch back from a film takes the session away for a moment: it is not one to start.
        if (_state.value is State.Restoring || session.state.value is SessionManager.State.Active) { start(uri ?: _lastUri.value); return }
        if ((uri ?: _lastUri.value) == null) { log("SBS: no video chosen"); return }
        if (_startingSession.value || _state.value !is State.Idle) return
        _failure.value = null
        _startingSession.value = true
        log("SBS: starting a session for the film")
        // An Error left from an earlier try must not end the wait at once: only a new state counts.
        val before = session.state.value
        // A start that is refused before it begins (the other build keeps the glasses) leaves no state to wait for.
        val refused = CompletableDeferred<UiText>()
        if (before !is SessionManager.State.Starting) session.requestStart { refused.complete(it) }
        scope.launch {
            val s: Any? = withTimeoutOrNull(SESSION_FOR_FILM_MS) {
                coroutineScope {
                    // requestStart can settle with the other build first: Idle until the session starts.
                    val up = async { session.state.first { it !== before && (it is SessionManager.State.Active || it is SessionManager.State.Error) } }
                    val no = async { refused.await() }
                    select<Any> { up.onAwait { it }; no.onAwait { it } }.also { up.cancel(); no.cancel() }
                }
            }
            if (s is SessionManager.State.Active) {
                // A film kept from before an unplug comes back when the session does: this film
                // takes over from it, as start() does for a hold (#146).
                recoverJob?.cancel()
                if (_state.value !is State.Idle) withTimeoutOrNull(SBS_IDLE_MS) { _state.first { it is State.Idle } }
            }
            _startingSession.value = false
            when {
                s is SessionManager.State.Active && _state.value is State.Idle -> start(uri ?: _lastUri.value)
                s is SessionManager.State.Active -> { log("SBS: the player is busy (${_state.value::class.simpleName}); not starting"); _failure.value = UiText(R.string.film_busy) }
                s is SessionManager.State.Error -> fail(UiText(R.string.film_no_session, s.message))
                s is UiText -> fail(UiText(R.string.film_no_session, s))
                else -> fail(UiText(R.string.film_no_session_in, SESSION_FOR_FILM_MS / 1000))
            }
        }
    }

    private fun fail(why: UiText) { log("SBS: $why"); _failure.value = why }

    /** Starts the whole flow for [uri] (default: the remembered file). */
    fun start(uri: Uri? = _lastUri.value) {
        if (uri == null) { log("SBS: no video chosen"); return }
        if (_state.value is State.Restoring) {
            // The last film's display is about to go away: this one starts when the glasses are back (#256).
            log("SBS: the glasses are still going back from the last film; starting after that")
            afterRestore = uri
            return
        }
        if (_state.value !is State.Idle) { log("SBS: already ${_state.value::class.simpleName}"); return }
        if (uri != _lastUri.value) remember(uri)
        _failure.value = null
        depthAllowed = false
        val checked = CompletableDeferred<UiText?>()
        gate = checked
        createPlayer(uri)
        launchJob?.cancel()
        _state.value = State.Preparing(UiText(R.string.film_step_reading))
        val asked = SystemClock.uptimeMillis()
        launchJob = scope.launch {
            // The glasses switch only for a film this phone plays (#90): a film that can't play
            // used to switch them to 3D SBS and back on every try. The film's track list decides,
            // which comes as soon as the file's header is read, before any frame is decoded. A file
            // that takes long to read (a cloud provider) goes on as before, and an error after the
            // switch says why too.
            val read = withTimeoutOrNull(GATE_MS) { checked.await(); true } == true
            gate = null
            val refused = if (read) checked.getCompleted() else null
            if (refused != null) { refuse(refused); return@launch }
            log(if (read) "SBS: the video plays on this phone (read in ${SystemClock.uptimeMillis() - asked} ms)" else "SBS: the video was not read in $GATE_MS ms; going on")
            depthAllowed = true
            updateDepth()
            if (app.session.state.value is SessionManager.State.Starting) {
                // Whether the session comes up as a 3D desktop or HUD is decided as it starts: wait for it.
                _state.value = State.Preparing(UiText(R.string.film_step_session))
                withTimeoutOrNull(20_000) { app.session.state.first { it !is SessionManager.State.Starting } }
            }
            begin()
        }
    }

    /** The film can't play, found before anything switched: the SBS screen says [why], the glasses stay as they are. */
    private fun refuse(why: UiText) {
        log("SBS: not started: $why")
        _failure.value = why
        launchJob = null
        gate = null
        player?.release(); player = null; playingUri = null
        _tracks.value = FilmTracks(); _cues.value = emptyList(); subtitleFile = null; selectSubtitleFile = false; keepAudio = null
        depthAllowed = false
        updateDepth()
        _state.value = State.Idle
    }

    /**
     * What to tell the user when no decoder plays the film's video, or null when one does (or the
     * film has no video). FFmpeg's decoder ([SbsRenderers]) reports H.264 10-bit, 4:2:2 and 4:4:4 as
     * handled, so these come here only when FFmpeg can't load. Only what is sure is refused: a codec
     * with no decoder at all, and an H.264 profile that no decoder lists. Any other track that
     * exceeds a decoder's stated limits (a level, a size, an HDR variant of a profile) is tried, as
     * the player does: many such films play.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun undecodableVideo(tracks: Tracks): UiText? {
        var first: androidx.media3.common.Format? = null
        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                if (first == null) first = f
                when (g.getTrackSupport(i)) {
                    C.FORMAT_HANDLED -> return null
                    C.FORMAT_EXCEEDS_CAPABILITIES -> if (f.sampleMimeType != androidx.media3.common.MimeTypes.VIDEO_H264 || SbsRenderers.phoneLists(f)) return null
                }
            }
        }
        val f = first ?: return null
        log("SBS: no decoder for ${f.sampleMimeType} ${f.codecs} ${f.width}x${f.height}")
        return PlaybackFailure.undecodable(f.sampleMimeType, f.codecs)
    }

    /** The rest of [start], once the session is not starting: leave a desktop, switch the canvas, open the player. */
    private fun begin() {
        val active = app.session.state.value as? SessionManager.State.Active
        val settings = app.session.settings.value
        val now = app.glasses.currentCanvas ?: settings.canvas
        val overlayOnly = !app.session.glassesHostApps()
        val leaveDesktop = overlayOnly && active?.desktop3d == true
        restoreMode = if (leaveDesktop) app.session.displayMode() else null
        // A plain session with the 3D desktop setting on: the switch to 3D SBS would start a 3D desktop.
        restoreDesktopSetting = overlayOnly && !leaveDesktop && settings.desktop3d && now != Canvas.Sbs3D
        if (restoreDesktopSetting) {
            log("SBS: 3D desktop setting held off for the film")
            app.session.updateSettings { it.copy(desktop3d = false) }
        }
        revertTo = if (now != Canvas.Sbs3D && !leaveDesktop) now else null
        // A film started before an earlier one's hold came back (the app had died during it): the
        // earlier hold is what the user had before either film, so it is what this film puts back.
        pendingHold?.let { held ->
            recoverJob?.cancel()
            pendingHold = null
            held.mode?.let { restoreMode = it }
            restoreDesktopSetting = restoreDesktopSetting || held.desktopSetting
            held.revertTo?.let { revertTo = it }
        }
        keepHold()
        if (leaveDesktop) {
            _state.value = State.Preparing(UiText(R.string.film_step_leaving, restoreMode?.label.orEmpty()))
        } else if (now != Canvas.Sbs3D) {
            switchToSbs()
        } else {
            _state.value = State.Preparing(UiText(R.string.film_step_opening))
        }
        launchJob = scope.launch {
            if (leaveDesktop) {
                log("SBS: ${restoreMode?.label} can't stay under the player on this Android; Standard for the film")
                app.session.setDisplayMode(SessionManager.DisplayMode.Standard)
                val plain = withTimeoutOrNull(45_000) {
                    app.session.state.first { it is SessionManager.State.Active && it.plainWork }
                }
                if (plain == null) { log("SBS: the session did not come back in Standard; giving up"); stop(); return@launch }
                switchToSbs()
            }
            // Long enough for a phone that shows no 3840x1200 and gets 3840x1080 next (#199).
            val display = withTimeoutOrNull(60_000) {
                combine(app.session.state, app.displays.display) { s, d ->
                    // Android 17+: only a plain session will do (a 3D desktop on UltraWide is 3840 wide too).
                    val ready = s is SessionManager.State.Active && d != null && d.width >= 3840 && (!overlayOnly || s.plainWork)
                    // The phone showed neither, and the session is back in Standard: no use waiting.
                    val givenUp = s is SessionManager.State.Active && !ready && app.session.wideNotShown(Canvas.Sbs3D) != null
                    (if (ready) d else null) to givenUp
                }.first { (d, givenUp) -> d != null || givenUp }.first
            }
            if (display == null) {
                log("SBS: the glasses did not come back in 3D SBS; giving up" + (app.session.canvasUnavailable(Canvas.Sbs3D)?.let { " ($it)" } ?: ""))
                stop()
                return@launch
            }
            delay(800) // let Glasses Home settle on the new display before we cover it
            _state.value = State.Preparing(UiText(R.string.film_step_opening))
            // Android 17+: on the virtual work display that the glasses show, not on the glasses display.
            val active = app.session.state.value as? SessionManager.State.Active
            launchPlayer(active?.let { app.session.appsDisplayId(it) } ?: display.displayId)
        }
    }

    /**
     * Asks the glasses for 3D SBS. When the app can't switch them (no USB link, or glasses it doesn't
     * control) the wait goes on, as their own buttons can still do it, but the step says why.
     */
    private fun switchToSbs() {
        val why = app.session.canvasUnavailable(Canvas.Sbs3D)
        if (why != null) log("SBS: can't switch the glasses to 3D SBS: $why; waiting for them")
        _state.value = State.Preparing(if (why != null) UiText(R.string.film_step_waiting, why) else UiText(R.string.film_step_switching))
        app.glasses.setCanvas(Canvas.Sbs3D)
    }

    /**
     * Debug only (DiagReceiver): plays [uri] on [displayId] without touching the glasses or the
     * canvas, e.g. on a simulated `overlay_display_devices` display while the glasses are unplugged.
     */
    fun preview(uri: Uri, displayId: Int) {
        if (_state.value !is State.Idle) { log("SBS: already ${_state.value::class.simpleName}"); return }
        depthAllowed = true
        createPlayer(uri)
        revertTo = null
        _state.value = State.Preparing(UiText.plain("Opening the player on display $displayId…"))
        launchPlayer(displayId)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun createPlayer(uri: Uri) {
        title = if (uri == _lastUri.value) _lastTitle.value.ifEmpty { displayName(uri) } else displayName(uri)
        videoSize = VideoSize.UNKNOWN
        hdr = HdrTransfer.None
        peakNits = 1000f
        player?.release()
        playingUri = uri
        tracksChecked = false
        remoteOpened = false
        val recent = _recent.value.firstOrNull { it.uri == uri }
        val resumeAt = recent?.resumeAtMs ?: 0L
        if (resumeAt > 0) log("SBS: resuming at ${resumeAt / 1000} s")
        val subtitle = savedSubtitle(uri)
        videoDecoder = null
        audioDecoder = null
        player = ExoPlayer.Builder(app, SbsRenderers(app)).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            addListener(listener)
            addAnalyticsListener(decoderListener)
            setMediaItem(mediaItem(uri, subtitle), resumeAt)
            playWhenReady = false // starts when the glasses surface is attached
            prepare()
        }
        updateDepth()
    }

    /**
     * The subtitle file loaded for [film] last time, if it can still be read, and the state that
     * selects it once the player lists it. Opened on the main thread at a film's start: a local
     * file or a provider's cached copy; a cloud provider that has to download it delays the start.
     */
    private fun savedSubtitle(film: Uri): Uri? {
        val sub = _recent.value.firstOrNull { it.uri == film }?.subtitleUri?.takeIf { sub ->
            runCatching { app.contentResolver.openInputStream(sub)?.close() }
                .onFailure { log("SBS: the subtitle file loaded for this film can't be read any more ($it)") }.isSuccess
        }
        subtitleFile = sub?.let(::displayName)
        selectSubtitleFile = sub != null
        keepAudio = null
        return sub
    }

    /** [film], with [subtitle] (a file the user loaded) as an extra subtitle track. */
    private fun mediaItem(film: Uri, subtitle: Uri?): MediaItem {
        val b = MediaItem.Builder().setUri(film)
        val name = subtitle?.let(::displayName)
        val mime = name?.let(FilmTracks::subtitleMime)
        if (subtitle != null && mime != null) {
            b.setSubtitleConfigurations(listOf(
                MediaItem.SubtitleConfiguration.Builder(subtitle).setMimeType(mime).setLabel(name).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build(),
            ))
        }
        return b.build()
    }

    /**
     * Film remote: plays [key]'s track (`<group>:<track>`, see [FilmTracks]) of [type]
     * (C.TRACK_TYPE_AUDIO or C.TRACK_TYPE_TEXT); a null [key] turns subtitles off.
     */
    fun selectTrack(type: Int, key: String?) {
        val p = player ?: return
        val b = p.trackSelectionParameters.buildUpon()
        if (key == null) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            log("SBS: subtitles off")
        } else {
            val parts = key.split(':').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return
            val (g, t) = parts
            val group = p.currentTracks.groups.getOrNull(g)?.takeIf { it.type == type && t in 0 until it.length } ?: return
            b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, t))
            log("SBS: ${if (type == C.TRACK_TYPE_AUDIO) "audio" else "subtitles"} track $key")
        }
        p.trackSelectionParameters = b.build()
    }

    /**
     * Film remote: adds the subtitle file [uri] (picked on the phone) to the playing film and shows
     * it; it is kept with the film's resume position. Null when done, else why not, for the user.
     */
    fun loadSubtitles(uri: Uri): UiText? {
        val p = player ?: return UiText(R.string.film_none)
        val film = playingUri ?: return UiText(R.string.film_none)
        val name = displayName(uri)
        if (FilmTracks.subtitleMime(name) == null) return UiText(R.string.film_subtitles_unread, name)
        runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val replaced = _recent.value.firstOrNull { it.uri == film }?.subtitleUri
        saveRecent(_recent.value.map { if (it.uri == film) it.copy(subtitleUri = uri) else it })
        if (replaced != null && replaced != uri) releaseSubtitle(replaced)
        subtitleFile = name
        selectSubtitleFile = true
        // Re-preparing lists the tracks anew: the audio track picked on the remote would be lost.
        keepAudio = p.currentTracks.groups.firstNotNullOfOrNull { g ->
            if (g.type != C.TRACK_TYPE_AUDIO) null else (0 until g.length).firstOrNull(g::isTrackSelected)?.let(g::getTrackFormat)
        }
        val position = p.currentPosition
        val playing = p.playWhenReady
        p.setMediaItem(mediaItem(film, uri), position)
        p.prepare()
        p.playWhenReady = playing
        log("SBS: subtitles from $name")
        return null
    }

    /** The session restarted under a playing video and put Glasses Home on top; bring the player back. */
    fun bringToFront(displayId: Int) {
        if (player == null || SbsPlayerActivity.current == null) return
        log("SBS: session restarted under the player; bringing it back to the front")
        launchPlayer(displayId)
    }

    private fun launchPlayer(displayId: Int) {
        val intent = Intent(app, SbsPlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        // No start through the shell: the player is not exported, and Android refuses `am start` of it.
        try {
            app.startActivity(intent, options.toBundle())
        } catch (t: RuntimeException) {
            log("SBS: player not started on display $displayId: Android refused it ($t)")
        }
    }

    /** The glasses activity hands us its surface; playback starts here. */
    fun attachSurface(surface: Surface) {
        val p = player ?: return
        p.setVideoSurface(surface)
        p.playWhenReady = true
        acquireWakeLock()
        publishPlaying()
        tickerJob?.cancel()
        tickerJob = scope.launch {
            var savedAt = SystemClock.elapsedRealtime()
            while (isActive) {
                publishPlaying()
                // Now and then, for a process that ends with no stop (a crash, an update of the app, #250).
                if (player?.isPlaying == true && SystemClock.elapsedRealtime() - savedAt >= SAVE_EVERY_MS) {
                    savedAt = SystemClock.elapsedRealtime()
                    savePosition()
                }
                delay(500)
            }
        }
        // The phone becomes the film remote (the trackpad shows it while a film plays), also when no
        // session restart opened the trackpad for the switch to 3D SBS.
        if (!remoteOpened && app.session.state.value is SessionManager.State.Active) {
            remoteOpened = true
            runCatching { app.session.openTrackpad() }.onFailure { log("SBS: could not open the film remote: $it") }
        }
    }

    fun detachSurface(surface: Surface) { player?.clearVideoSurface(surface) }

    /** How [StereoView] should draw the current file with the chosen format, or null before the size is known. */
    private fun stereoFrame(size: VideoSize): StereoFrame? {
        if (size.width <= 0 || size.height <= 0) return null
        // Display aspect of the whole frame. Squeezed (half) files either store square pixels or
        // flag the squeeze as a 2:1 / 1:2 pixel aspect; either way the unsqueezed eye picture has
        // the frame's storage aspect, so the half cases use [stored] and ignore the pixel aspect.
        val aspect = size.width * size.pixelWidthHeightRatio / size.height
        val stored = size.width.toFloat() / size.height
        val (layout, eyeAspect) = when (_format.value) {
            // Full SBS packs two whole pictures, so it is very wide; anything else is taken as half SBS.
            Format.Auto -> if (aspect >= 3f) EyeLayout.SideBySide to aspect / 2f else EyeLayout.SideBySide to stored
            Format.Full -> EyeLayout.SideBySide to aspect / 2f
            Format.Half -> EyeLayout.SideBySide to stored
            // A half of a full TB file is a normal picture; a half that comes out very wide is a squeezed one.
            Format.TopBottom -> EyeLayout.TopBottom to (if (aspect * 2f > 2.5f) stored else aspect * 2f)
            Format.Mono, Format.Immersive -> EyeLayout.Mono to aspect
        }
        val shift = if (_format.value == Format.Immersive && _depth.value != null) _strength.value.shift else 0f
        return StereoFrame(layout, eyeAspect, _zoom.value, hdr, peakNits, shift, showDepth)
    }

    /** Pauses the film; nothing if it is paused already (the film remote's tour, #122). */
    fun pause() { player?.let { if (it.playWhenReady) { it.pause(); publishPlaying() } } }

    /** Plays the film; nothing if it plays already (the film remote's tour ended, #122). */
    fun play() { player?.let { if (!it.playWhenReady) { it.play(); publishPlaying() } } }

    fun togglePause() { player?.let { if (it.isPlaying) it.pause() else it.play(); publishPlaying() } }
    fun seekTo(ms: Long) = jump { ms }
    fun seekBy(ms: Long) = jump { it.currentPosition + ms }

    private fun jump(to: (Player) -> Long) {
        player?.let {
            it.seekTo(to(it).coerceIn(0L, it.duration.coerceAtLeast(0L)))
            publishPlaying()
            if (!it.playWhenReady) savePosition() // the pause saved the place before the jump
        }
        _depth.value?.reset() // a jump is a scene cut as far as depth smoothing goes
    }

    private fun publishPlaying() {
        val p = player ?: return
        if (_state.value is State.Restoring || _state.value is State.Idle) return
        if (_state.value is State.Preparing && SbsPlayerActivity.current == null) return
        _state.value = State.Playing(
            title = title,
            positionMs = p.currentPosition.coerceAtLeast(0L),
            durationMs = p.duration.coerceAtLeast(0L),
            paused = !p.playWhenReady,
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
            frame = stereoFrame(videoSize),
        )
    }

    /** Ends playback. [revert] false when the display is already gone (unplug) and a canvas change would be pointless. */
    fun stop(revert: Boolean = true) {
        afterRestore = null
        if (_state.value is State.Restoring) return // ended already, and on its way back
        launchJob?.cancel(); launchJob = null
        gate = null
        depthAllowed = false
        tickerJob?.cancel(); tickerJob = null
        releaseWakeLock()
        savePosition()
        player?.release(); player = null; playingUri = null
        _tracks.value = FilmTracks(); _cues.value = emptyList(); subtitleFile = null; selectSubtitleFile = false; keepAudio = null
        updateDepth()
        SbsPlayerActivity.current?.let { runCatching { it.finishAndRemoveTask() } }
        val target = revertTo
        revertTo = null
        val mode = restoreMode
        restoreMode = null
        val desktopSetting = restoreDesktopSetting
        restoreDesktopSetting = false
        when {
            // An earlier hold is still waiting for a session (no film took it over): it stays stored.
            pendingHold != null -> {}
            // Glasses unplugged (or the display gone with them): the mode and the canvas can't come
            // back now. Everything stays stored and comes back with the next session.
            _autoRevert.value && (mode != null || target != null) && !(revert && app.glasses.usbPresent.value) -> {
                val held = FilmHold(mode, desktopSetting, target)
                saveHold(held)
                log("SBS: the glasses are gone; ${describe(held)} come back with the next session")
                recoverWhenActive(held)
                _state.value = State.Idle
                return
            }
            // The mode and the canvas are put back now. The 3D desktop setting may only come back
            // after a re-plug: it stays stored until it is back (cleared in [settingBack]).
            desktopSetting -> saveHold(FilmHold(null, desktopSetting = true, revertTo = null))
            else -> saveHold(null)
        }
        if (revert && mode != null && _autoRevert.value && app.glasses.usbPresent.value) {
            _state.value = State.Restoring
            log("SBS: done; back to ${mode.label}")
            app.session.holdTrackpadAfterFilm() // the switch back restarts the session: the phone stays on the SBS screen
            app.session.setDisplayMode(mode)
            scope.launch {
                restored(withTimeoutOrNull(45_000) { app.session.state.first { it is SessionManager.State.Active && it.desktop3d } } != null)
            }
            return
        }
        // usbPresent, not the display: during a canvas re-plug the display is briefly gone while the glasses are there.
        if (revert && target != null && _autoRevert.value && app.glasses.usbPresent.value) {
            _state.value = State.Restoring
            log("SBS: done; canvas back to ${target.label}")
            app.session.holdTrackpadAfterFilm()
            app.glasses.setCanvas(target)
            scope.launch {
                val t = SystemClock.elapsedRealtime()
                val back = if (desktopSetting) restoreDesktopSettingAfterRevert(target) else awaitCanvas(target).also { back ->
                    log("SBS: " + (if (back) "the glasses are back in ${target.label}" else "not waiting for ${target.label} any more") + " after ${SystemClock.elapsedRealtime() - t} ms")
                }
                restored(back)
            }
        } else if (desktopSetting && restoreDesktopSettingNow()) {
            app.session.holdTrackpadAfterFilm()
            // A 3D desktop is coming up in 3D SBS: no new film until it is there.
            _state.value = State.Restoring
            scope.launch {
                restored(withTimeoutOrNull(45_000) { app.session.state.first { it is SessionManager.State.Active && it.desktop3d } } != null)
            }
        } else {
            _state.value = State.Idle
        }
    }

    /**
     * The canvas is on its way back to [target]: turn the 3D desktop setting on again once the glasses
     * report that canvas (and, for Standard, the display is narrower than 3D SBS again), so a session
     * restart on the 3D SBS canvas in between can't start a 3D desktop. Should the glasses stay in
     * 3D SBS, the setting comes back with its 3D desktop, as for any session there.
     */
    private suspend fun restoreDesktopSettingAfterRevert(target: Canvas): Boolean {
        val back = withTimeoutOrNull(45_000) { while (!isBackIn(target)) delay(100); true } == true
        if (back) {
            log("SBS: 3D desktop setting back on")
            restoreDesktopFlag()
            settingBack()
        } else {
            restoreDesktopSettingNow()
        }
        return back
    }

    /** Whether a session runs with the glasses in [target] again, by their own word and by the display; not before a switch has settled. */
    private fun isBackIn(target: Canvas): Boolean {
        if (app.glasses.canvasPending || app.session.state.value !is SessionManager.State.Active) return false
        val width = app.displays.display.value?.width ?: return false
        val reported = Canvas.of(app.glasses.state.value.displayMode)
        return (reported == target || reported == null) && (target != Canvas.Standard || width < 3840)
    }

    /**
     * Waits until the glasses are back in [target] (#256). False when they will not be: the app can't
     * switch them, another canvas was asked for since, or for [GONE_MS] nothing is on its way, they
     * are off USB or no session runs (the switch itself takes the last two away for a moment).
     */
    private suspend fun awaitCanvas(target: Canvas): Boolean {
        val glasses = app.glasses
        if (target !in glasses.capabilities.value.canvases || (glasses.controlUnavailable != null && !glasses.permissionPending)) return isBackIn(target)
        val start = SystemClock.elapsedRealtime()
        var hopeful = start
        while (true) {
            if (isBackIn(target)) return true
            val now = SystemClock.elapsedRealtime()
            val pending = glasses.canvasPending
            if (pending && glasses.currentCanvas != target) return false
            val s = app.session.state.value
            val session = s !is SessionManager.State.Idle && s !is SessionManager.State.Error
            val coming = s is SessionManager.State.Starting || (pending && session && glasses.controlUnavailable == null)
            if (coming && glasses.usbPresent.value) hopeful = now
            if (now - hopeful > GONE_MS || now - start > RESTORE_MS) return false
            delay(100)
        }
    }

    /** The glasses are [back] from a film, or will not be: a film that waited for that starts now, or not at all. */
    private fun restored(back: Boolean) {
        _state.value = State.Idle
        val next = afterRestore ?: return
        afterRestore = null
        if (back && app.session.state.value is SessionManager.State.Active) start(next)
        else log("SBS: the film that waited does not start: the glasses did not come back from the last one")
    }

    /** The 3D desktop setting is back (or another mode stands): the stored hold has done its work. */
    private fun settingBack() {
        if (pendingHold == null) saveHold(null)
    }

    /**
     * No canvas revert: the setting comes back as it is, with its 3D desktop if the glasses are in
     * 3D SBS. True when that 3D desktop is starting.
     */
    private fun restoreDesktopSettingNow(): Boolean {
        val s = app.session.settings.value
        settingBack()
        if (s.hud || s.desktop3d) return false // another mode was picked during the film: it stands
        val inSbs = (app.glasses.currentCanvas ?: s.canvas) == Canvas.Sbs3D
        log("SBS: 3D desktop setting back on")
        if (inSbs && app.session.state.value is SessionManager.State.Active) {
            app.session.setDesktop3D(true)
            return true
        }
        restoreDesktopFlag()
        return false
    }

    /** The setting itself, unless HUD or the 3D desktop was turned on during the film (the two never run together). */
    private fun restoreDesktopFlag() = app.session.updateSettings { if (it.hud || it.desktop3d) it else it.copy(desktop3d = true) }

    /** The first track of [type] in [tracks] that [match]es: its key for [selectTrack], and whether it plays. */
    private fun find(tracks: Tracks, type: Int, match: (androidx.media3.common.Format) -> Boolean): Pair<String, Boolean>? {
        tracks.groups.forEachIndexed { g, group ->
            if (group.type != type) return@forEachIndexed
            for (t in 0 until group.length) if (match(group.getTrackFormat(t))) return "$g:$t" to group.isTrackSelected(t)
        }
        return null
    }

    /** The glasses activity went away on its own (display vanished, task closed). */
    fun onPlayerActivityGone() {
        if (_state.value is State.Playing || _state.value is State.Preparing) {
            log("SBS: player left the glasses; stopping")
            stop(revert = app.glasses.usbPresent.value)
        }
    }

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(size: VideoSize) {
            videoSize = size
            readHdr()
            val f = stereoFrame(size)
            log("SBS: video ${size.width}x${size.height} -> ${f?.layout}, eye aspect ${f?.eyeAspect?.let { "%.2f".us(it) }}, ${hdr.label}" + if (hdr != HdrTransfer.None) " (peak ${peakNits.toInt()} nits)" else "")
            publishPlaying()
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) = publishPlaying()
        override fun onTracksChanged(tracks: Tracks) {
            // The list always follows the player; a selection below changes the tracks again, and an
            // already active one changes nothing, so neither may skip this.
            _tracks.value = FilmTracks.of(tracks, subtitleFile)
            // The first real list of a film: is there a decoder for its video (#90)?
            if (!tracksChecked && !tracks.isEmpty) {
                tracksChecked = true
                val why = undecodableVideo(tracks)
                val g = gate
                if (g != null) g.complete(why) // [start] goes on, or ends it there
                else if (why != null) {
                    // A film chosen while another played: no picture would come, only its sound.
                    log("SBS: stopped: $why")
                    _failure.value = why
                    stop()
                    return
                }
            }
            // Only once the new list has its audio: re-preparing first reports an empty one.
            keepAudio?.takeIf { tracks.containsType(C.TRACK_TYPE_AUDIO) }?.let { want ->
                keepAudio = null
                find(tracks, C.TRACK_TYPE_AUDIO) { it.language == want.language && it.channelCount == want.channelCount && it.label == want.label }
                    ?.let { (key, selected) -> if (!selected) selectTrack(C.TRACK_TYPE_AUDIO, key) }
            }
            if (selectSubtitleFile) {
                // A loaded file: show it, over any subtitle track the film marks as default.
                find(tracks, C.TRACK_TYPE_TEXT) { it.label == subtitleFile }?.let { (key, selected) ->
                    selectSubtitleFile = false
                    if (!selected) selectTrack(C.TRACK_TYPE_TEXT, key)
                }
            }
        }
        override fun onCues(cueGroup: CueGroup) { _cues.value = cueGroup.cues }
        /**
         * Every pause, whoever asked for it (the remote, a tour, another app that took the audio). Not
         * a phone call's: the player still wants to play, and the last save is 30 s old at most.
         */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { if (!playWhenReady) savePosition() }
        override fun onPlaybackStateChanged(playbackState: Int) {
            // Ready with no word from the track list (it always comes first): the glasses may switch.
            if (playbackState == Player.STATE_READY) gate?.complete(null)
            if (playbackState == Player.STATE_ENDED) {
                // Back to the SBS screen (the remote goes with the film); the canvas follows autoRevert.
                log("SBS: playback ended")
                savePosition()
                stop()
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            log("SBS: playback error ${error.errorCodeName}: ${error.message}")
            val track = failedTrack(error)
            val why = PlaybackFailure.describe(error.errorCode, error.errorCodeName, track?.sampleMimeType, track?.codecs)
            // Before anything switched: [start] ends it there. Later, the film stops and the SBS screen says why.
            if (gate?.complete(why) == true) return
            _failure.value = why
            stop()
        }
    }

    /** The track whose renderer (a decoder) failed, when the error is one of a renderer. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun failedTrack(error: PlaybackException): androidx.media3.common.Format? =
        (error as? androidx.media3.exoplayer.ExoPlaybackException)
            ?.takeIf { it.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER }?.rendererFormat

    /** Transfer and peak luminance of the current video track, for the tone mapper. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun readHdr() {
        val info = player?.videoFormat?.colorInfo
        hdr = when (info?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> HdrTransfer.Pq
            C.COLOR_TRANSFER_HLG -> HdrTransfer.Hlg
            else -> HdrTransfer.None
        }
        peakNits = info?.hdrStaticInfo?.let(::staticInfoPeak) ?: 1000f
    }

    /**
     * Peak from CTA-861.3 static metadata as Media3 stores it (little-endian): a type byte, eight
     * uint16 primaries/white point, then max mastering luminance (offset 17), min mastering,
     * MaxCLL (offset 21), MaxFALL. MaxCLL is the content's real peak; fall back to the mastering
     * display's. Values outside a sane range mean the metadata is absent or junk.
     */
    private fun staticInfoPeak(b: ByteArray): Float? {
        if (b.size < 25) return null
        fun u16(at: Int) = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)
        return listOf(u16(21), u16(17)).firstOrNull { it in 300..10_000 }?.toFloat()
    }

    @Suppress("DEPRECATION")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = app.getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "xrbuddy:sbs").also {
            it.acquire(4 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }
}
