package dev.nargarnd.xrbuddy.session

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.graphics.toArgb
import dev.nargarnd.xrbuddy.glasses.GlassesBridge
import dev.nargarnd.xrbuddy.glasses.UvcCapture
import dev.nargarnd.xrbuddy.glasses.UvcInfo
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.shell.ShellClient
import dev.nargarnd.xrbuddy.text.us
import dev.nargarnd.xrbuddy.ui.theme.Xr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pass-through camera peek (prototype): the Beast's front camera, a separate UVC device
 * (0C45:6368, 1080p30 MJPEG), captured by [UvcCapture] (or by libglasses' xr_camera_provider when
 * a build that has the SDK is told to, see [source]) and shown in overlay windows on the glasses
 * display, over whatever is there. It opens as a small window in the bottom right corner, so the
 * desktop stays visible; [advance] (the camera tile on the phone, or a tap on the picture where the
 * pointer can reach it) steps small window, full view, off. In the 3D SBS canvas each eye gets the
 * same picture.
 *
 * Android only grants USB access to a video-class device to apps holding CAMERA; the shell service
 * grants that, then the usual USB permission dialog asks once on the phone.
 */
class CameraPeek(
    private val context: Context,
    private val shell: ShellClient,
    private val log: (String) -> Unit,
) {
    private val usb = context.getSystemService(UsbManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    // One 1080p JPEG takes longer than a frame interval to decode, so two decoders take turns; a
    // frame that finds both busy is dropped. Frames can land out of order by one, which is harmless.
    private val decoders = List(2) { i -> Handler(HandlerThread("camera-decode-$i").apply { start() }.looper) }
    private val busy = List(2) { AtomicBoolean(false) }
    private val shownSequence = java.util.concurrent.atomic.AtomicLong(0)

    private val _on = MutableStateFlow(false)
    /** True from [start] until [stop], including while waiting for permission. */
    val on: StateFlow<Boolean> = _on

    private val _size = MutableStateFlow(PeekLayout.Size.Small)
    /** How the picture is shown while [on]. */
    val size: StateFlow<PeekLayout.Size> = _size

    private val _waiting = MutableStateFlow(false)
    /** [on], but nothing on the glasses yet: the USB permission dialog is waiting on the phone. */
    val waiting: StateFlow<Boolean> = _waiting

    /**
     * Main thread, after the camera's windows were added or replaced. Overlay windows stack in
     * creation order, so the session puts the cursor back on top: it has to be seen over the small
     * window to tap it.
     */
    var onWindows: (() -> Unit)? = null

    private var displayId = -1
    /** The display is two eyes side by side (the 3D SBS canvas): every eye gets the picture. */
    private var stereo = false
    /** Width in pixels one eye's picture is drawn at; the decoders pick their size from it. */
    @Volatile private var drawnWidth = 0
    private var connection: UsbDeviceConnection? = null
    private var overlay: PeekOverlay? = null
    private var permissionReceiver: BroadcastReceiver? = null
    private var device: UsbDevice? = null
    private var retries = 0
    private val watchdog = Runnable { onSilent() }

    private val framesShown = java.util.concurrent.atomic.AtomicInteger(0)
    private val framesIn = java.util.concurrent.atomic.AtomicInteger(0)
    private val framesBad = java.util.concurrent.atomic.AtomicInteger(0)
    /** Frames that lost data on USB (flagged by the capture), and how JpegCheck judged those it saw. */
    private val framesLost = java.util.concurrent.atomic.AtomicInteger(0)
    private val lostCheckedBad = java.util.concurrent.atomic.AtomicInteger(0)
    private val lostCheckedOk = java.util.concurrent.atomic.AtomicInteger(0)
    /** Damaged frames shown all the same, their lower part from the frame before ([patched]). */
    private val framesPatched = java.util.concurrent.atomic.AtomicInteger(0)
    /**
     * Times between frames from the camera since the last stats line (ms). A steady gap longer than
     * the agreed frame interval is the camera's exposure; single long gaps are frames that never
     * arrived. Written by the capture thread, read for the stats line.
     */
    private val gaps = IntArray(256)
    @Volatile private var gapCount = 0
    private var lastFrameNs = 0L
    /** The capture's dropped frames ([UvcCapture.dropped]) at the last stats line. */
    private var droppedAtStats = 0
    private val checkMs = java.util.concurrent.atomic.AtomicLong(0)
    private val decodeMs = java.util.concurrent.atomic.AtomicLong(0)
    /** Debug (diag camera:dump): raw frames still to write to files/camdump. */
    @Volatile var dumpLeft = 0
    @Volatile private var decodedSince = SystemClock.uptimeMillis()

    /**
     * Main thread. The one camera control: off, small window, full view, off again. [stereo] says
     * the display is two eyes side by side (the 3D SBS canvas).
     */
    fun advance(displayId: Int, stereo: Boolean) {
        when {
            !_on.value -> start(displayId, stereo)
            // Nothing on the glasses yet (the USB permission dialog is up): a second tap cancels.
            overlay == null -> stop()
            _size.value == PeekLayout.Size.Small -> { setStereo(stereo); show(PeekLayout.Size.Full) }
            else -> stop()
        }
    }

    /** Main thread. Switches between the small window and the full view while the camera is on. */
    fun show(size: PeekLayout.Size) {
        if (!_on.value || _size.value == size) return
        _size.value = size
        // Still waiting for permission: the size is remembered and the windows come with the stream.
        if (overlay != null && layOut()) log("Camera: ${if (size == PeekLayout.Size.Full) "full view" else "small window"}")
    }

    /**
     * Main thread. The glasses changed between one view and two eyes while the camera is on: a
     * switch between the UltraWide and 3D SBS canvases keeps the display, so nothing restarts it.
     */
    fun setStereo(stereo: Boolean) {
        if (this.stereo == stereo) return
        this.stereo = stereo
        if (_on.value && overlay != null) layOut()
    }

    /** Puts up the windows for the current size and canvas. False, with the camera off, if Android refuses them. */
    private fun layOut(): Boolean {
        val o = overlay ?: return false
        drawnWidth = runCatching { o.show(_size.value, stereo) }.getOrElse {
            log("Camera: cannot show its window on display $displayId ($it)")
            stop()
            return false
        }
        onWindows?.invoke()
        return true
    }

    /**
     * Main thread. Shows the camera on [displayId] (the physical glasses display) in [size]; a
     * camera that is already on only changes its size.
     */
    fun start(displayId: Int, stereo: Boolean, size: PeekLayout.Size = PeekLayout.Size.Small) {
        if (_on.value) { setStereo(stereo); show(size); return }
        if (!android.provider.Settings.canDrawOverlays(context)) { log("Camera: no 'display over other apps' permission"); return }
        val device = usb.deviceList.values.firstOrNull { isCamera(it) }
        if (device == null) { log("Camera: no VITURE camera on USB"); return }
        this.displayId = displayId
        this.stereo = stereo
        _size.value = size
        _on.value = true
        _waiting.value = true
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (shell.call("Camera: CAMERA not granted") { it.exec("pm grant ${context.packageName} ${Manifest.permission.CAMERA}") } == null) {
                log("Camera: CAMERA permission missing and no shell service to grant it"); stop(); return
            }
            if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                log("Camera: could not grant CAMERA"); stop(); return
            }
        }
        if (!usb.hasPermission(device)) shell.service?.let { s ->
            // The shell grants the camera like the glasses, so no system dialog shows (in the glasses).
            val r = runCatching { s.grantUsbPermission(device.deviceName, context.packageName) }.getOrElse { "failed: $it" }
            log("Camera: USB permission through the shell: $r")
        }
        if (usb.hasPermission(device)) open(device) else requestPermission(device)
    }

    /** Main thread. */
    fun stop() {
        if (!_on.value) return
        _on.value = false
        _waiting.value = false
        main.removeCallbacks(watchdog)
        permissionReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        permissionReceiver = null
        closeStream()
        overlay?.hide()
        overlay = null
        device = null
        // The kept bitmaps go too: up to four of 8 MB each.
        synchronized(frames) {
            lastShown = null
            while (true) (bitmaps.poll() ?: break).recycle()
        }
        log("Camera: off")
    }

    /** XR Buddy's own UVC capture: what every build uses unless the SDK's camera is chosen (diag camera:sdk). */
    private var uvc: UvcCapture? = null

    /**
     * "auto" and "uvc" (XR Buddy's own capture) or "sdk" (libglasses' camera, in builds that have
     * it); the next start uses it. The SDK's camera is opt-in: it crashed once inside
     * `xr_camera_provider_start` and took the app down, and delivers no more frames than ours.
     */
    @Volatile var source: String = "auto"

    private fun useSdk() = GlassesBridge.available && source == "sdk"

    private fun isCamera(d: UsbDevice) =
        if (GlassesBridge.available) GlassesBridge.isCamera(d.vendorId, d.productId)
        else d.vendorId == Viture.CAMERA_VID && d.productId == Viture.BEAST_CAMERA_PID

    private fun requestPermission(device: UsbDevice) {
        log("Camera: asking for USB permission (accept the dialog on the phone)")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                runCatching { context.unregisterReceiver(this) }
                permissionReceiver = null
                if (!_on.value) return
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) open(device)
                else { log("Camera: USB permission denied"); stop() }
            }
        }
        permissionReceiver = receiver
        context.registerReceiver(receiver, IntentFilter(ACTION_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
        val pi = PendingIntent.getBroadcast(
            context, 1, Intent(ACTION_PERMISSION).setPackage(context.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        usb.requestPermission(device, pi)
    }

    private fun open(device: UsbDevice) {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        if (display == null) { log("Camera: display $displayId is gone"); stop(); return }
        this.device = device
        retries = 0
        overlay = runCatching { PeekOverlay(context, display, ::release) { advance(displayId, stereo) } }.getOrElse {
            log("Camera: cannot open a window on display $displayId ($it)")
            stop()
            return
        }
        if (!layOut()) return
        _waiting.value = false
        if (openStream(device)) {
            log("Camera: streaming on display $displayId (${if (useSdk()) "SDK" else "UVC"} capture, " +
                "${if (_size.value == PeekLayout.Size.Full) "full view" else "small window"}${if (stereo) " in each eye" else ""})")
        }
    }

    private fun openStream(device: UsbDevice): Boolean {
        val conn = usb.openDevice(device)
        if (conn == null) { log("Camera: openDevice failed"); stop(); return false }
        connection = conn
        framesShown.set(0)
        framesIn.set(0)
        framesBad.set(0)
        framesLost.set(0); lostCheckedBad.set(0); lostCheckedOk.set(0); framesPatched.set(0)
        gapCount = 0; lastFrameNs = 0L; droppedAtStats = 0
        shownSequence.set(0)
        decodedSince = SystemClock.uptimeMillis()
        val rc = if (useSdk()) {
            GlassesBridge.cameraListener = ::onFrame
            GlassesBridge.cameraStart(device.vendorId, device.productId, conn.fileDescriptor)
        } else {
            UvcCapture(log).also { uvc = it; it.onFrame = { jpeg, w, h, t, lost, lossAt -> onFrame(jpeg, w, h, t, lost, lossAt) } }.start(device, conn)
        }
        if (rc != 0) { log("Camera: start failed ($rc, ${if (useSdk()) "sdk" else "uvc"})"); stop(); return false }
        applySmooth()
        main.postDelayed(watchdog, SILENCE_MS)
        return true
    }

    private fun closeStream() {
        uvc?.let { it.onFrame = null; it.stop() }
        uvc = null
        if (GlassesBridge.available) {
            GlassesBridge.cameraListener = null
            GlassesBridge.cameraStop()
        }
        connection?.close()
        connection = null
    }

    /**
     * Main thread, [SILENCE_MS] after starting with no frame yet. Right after a previous close the
     * camera re-enumerates on USB and a stream started then can stay silent; restarting fixes it.
     */
    private fun onSilent() {
        if (!_on.value || framesIn.get() > 0) return
        val d = device ?: return
        if (retries >= MAX_RETRIES) { log("Camera: no frames from the camera"); return }
        retries++
        log("Camera: no frames yet; restarting the stream")
        closeStream()
        // The device object may be stale after a re-enumeration.
        val fresh = usb.deviceList.values.firstOrNull { it.vendorId == d.vendorId && it.productId == d.productId } ?: d
        device = fresh
        openStream(fresh)
    }

    /**
     * Capture thread: hand the JPEG to an idle decoder, or drop it. [lost]: the capture saw data
     * lost on USB while the frame was put together; it goes through the same checks, and how they
     * judge it is counted. [lossAt]: the byte of the frame where the first packet was lost, or -1.
     */
    private fun onFrame(jpeg: ByteArray, width: Int, height: Int, timestamp: Long, lost: Boolean = false, lossAt: Int = -1) {
        framesIn.incrementAndGet()
        if (lost) framesLost.incrementAndGet()
        val n = gapCount
        if (lastFrameNs != 0L && n < gaps.size) { gaps[n] = ((timestamp - lastFrameNs) / 1_000_000).toInt(); gapCount = n + 1 }
        lastFrameNs = timestamp
        if (dumpLeft > 0) {
            val n = dumpLeft--
            runCatching { java.io.File(context.filesDir, "camdump").apply { mkdirs() }.resolve("f%03d_%s.jpg".us(40 - n, if (JpegCheck.isIntact(jpeg)) "ok" else "bad")).writeBytes(jpeg) }
        }
        if (!isWholeJpeg(jpeg)) { framesBad.incrementAndGet(); if (lost) lostCheckedBad.incrementAndGet(); return }
        val i = busy.indexOfFirst { it.compareAndSet(false, true) }
        if (i < 0) return
        decoders[i].post {
            try {
                decode(jpeg, width, timestamp, lost, lossAt)
            } finally {
                busy[i].set(false)
            }
        }
    }

    private fun decode(jpeg: ByteArray, jpegWidth: Int, timestamp: Long, lost: Boolean, lossAt: Int) {
        // Lost USB packets leave frames a few hundred bytes short that every decoder still accepts,
        // drawing the rest of the picture shifted and tinted: those flash on screen. JpegCheck walks
        // the Huffman data to catch them (about 1 ms a frame outside a debuggable build).
        val t0 = SystemClock.uptimeMillis()
        val intact = JpegCheck.isIntact(jpeg)
        checkMs.addAndGet(SystemClock.uptimeMillis() - t0)
        if (lost) (if (intact) lostCheckedOk else lostCheckedBad).incrementAndGet()
        // Only as large as it is drawn: half size (960x540) for the small window, all of the
        // 1080p for the full view, where one eye is 1920 pixels wide.
        val sample = PeekLayout.sampleSize(jpegWidth, drawnWidth)
        val t1 = SystemClock.uptimeMillis()
        val bmp = when {
            !intact -> patched(jpeg, lossAt, sample)?.also { framesPatched.incrementAndGet() }
            decoder == "image" -> decodeNew(jpeg, sample)
            else -> decodeReusing(jpeg, jpeg.size, sample)
        } ?: run { framesBad.incrementAndGet(); return }
        decodeMs.addAndGet(SystemClock.uptimeMillis() - t1)
        followBrightness(bmp)
        // Never step back to an older frame than the one shown.
        if (shownSequence.getAndUpdate { maxOf(it, timestamp) } > timestamp) { release(bmp); return }
        synchronized(frames) { lastShown = bmp }
        // Read before the hand-over: the overlay lets a bitmap go once a newer one replaced it.
        val w = bmp.width
        val h = bmp.height
        main.post { overlay?.setBitmap(bmp) ?: release(bmp) }
        val n = framesShown.incrementAndGet()
        val now = SystemClock.uptimeMillis()
        if (now - decodedSince >= 5_000) {
            val secs = (now - decodedSince) / 1000f
            val sorted = gaps.copyOf(gapCount).also { it.sort(); gapCount = 0 }
            val dropped = uvc?.dropped ?: 0
            log("Camera: %.0f fps from the camera, %d bad, %d patched, %d lost data on USB (%d of them bad, %d whole), %.0f shown (%dx%d), check %d ms, decode %d ms; frame gaps %d/%d/%d ms (min/median/max), %d dropped in the capture; picture luma %.0f, gain %s".us(
                framesIn.getAndSet(0) / secs, framesBad.getAndSet(0), framesPatched.getAndSet(0), framesLost.getAndSet(0),
                lostCheckedBad.getAndSet(0), lostCheckedOk.getAndSet(0), n / secs, w, h,
                checkMs.getAndSet(0) / maxOf(1, n), decodeMs.getAndSet(0) / maxOf(1, n),
                sorted.firstOrNull() ?: 0, sorted.getOrNull(sorted.size / 2) ?: 0, sorted.lastOrNull() ?: 0, dropped - droppedAtStats,
                pictureLuma, gain?.let { "${it.value(gainShare)} of ${it.min}-${it.max}" } ?: "left to the camera",
            ))
            droppedAtStats = dropped
            framesShown.set(0)
            decodedSince = now
        }
    }

    /**
     * Settings › Camera › Smoother camera: the camera keeps 30 fps and its gain makes up for the shorter
     * exposure, instead of lowering the frame rate in room light ([UvcInfo.applySmooth]). Applied
     * when the stream starts and when the setting changes; the gain then follows the picture's
     * brightness ([followBrightness]).
     */
    @Volatile var smooth = true
        private set

    /** Main thread. */
    fun setSmooth(on: Boolean) {
        if (smooth == on) return
        smooth = on
        applySmooth()
    }

    /** Main thread: writes [smooth] to the camera that streams; the requests go out on a decoder thread. */
    private fun applySmooth() {
        // XR Buddy's own capture only: the SDK's camera (diag camera:sdk) was not tried with these requests.
        if (uvc == null) return
        val d = device ?: return
        val c = connection ?: return
        val on = smooth
        decoders[1].post {
            gain = null
            val done = runCatching { UvcInfo.applySmooth(d, c, on) }.getOrElse { log("Camera: exposure controls not set ($it)"); return@post }
            log(done.log)
            gainShare = UvcInfo.SMOOTH_GAIN
            gain = done.gain
        }
    }

    /** The camera's gain control while [smooth] is on and the camera has one, and the share of its range in use. */
    @Volatile private var gain: UvcInfo.Gain? = null
    @Volatile private var gainShare = 0f
    private val gainCheckedAt = java.util.concurrent.atomic.AtomicLong(0)
    /** The picture's mean luma at the last look (0..255), for the stats line; -1 before the first. */
    @Volatile private var pictureLuma = -1f

    /**
     * Decoder thread, at most once in [GAIN_CHECK_MS]: moves the camera's gain so that the picture
     * has the brightness the camera gives by itself, while it keeps its frame rate
     * ([UvcInfo.nextGainShare]). [bmp] is the frame just decoded.
     */
    private fun followBrightness(bmp: Bitmap) {
        // A hardware bitmap (diag camera:decoder:image) has no pixels to read: the gain stays where it started.
        if (bmp.config == Bitmap.Config.HARDWARE) return
        val now = SystemClock.uptimeMillis()
        val last = gainCheckedAt.get()
        if (now - last < GAIN_CHECK_MS || !gainCheckedAt.compareAndSet(last, now)) return
        val luma = meanLuma(bmp)
        pictureLuma = luma
        val g = gain ?: return
        val c = connection ?: return
        val share = gainShare
        val next = UvcInfo.nextGainShare(luma, share)
        if (g.value(next) == g.value(share)) return
        if (!runCatching { UvcInfo.setGain(c, g, next) }.getOrDefault(false)) return
        gainShare = next
        if (dev.nargarnd.xrbuddy.BuildConfig.DEBUG) {
            log("Camera: gain %d -> %d of %d-%d (picture luma %.0f, target %.0f)".us(g.value(share), g.value(next), g.min, g.max, luma, UvcInfo.TARGET_LUMA))
        }
    }

    /** Mean luma (0..255) of nine rows of [bmp], every fourth pixel: enough to tell a dim picture from a bright one. */
    private fun meanLuma(bmp: Bitmap): Float {
        val w = bmp.width
        val row = IntArray(w)
        var sum = 0L
        var n = 0
        for (k in 1..9) {
            bmp.getPixels(row, 0, w, 0, bmp.height * k / 10, w, 1)
            for (x in 0 until w step 4) {
                val p = row[x]
                sum += (77 * ((p shr 16) and 0xff) + 150 * ((p shr 8) and 0xff) + 29 * (p and 0xff)) shr 8
                n++
            }
        }
        return if (n == 0) 0f else sum.toFloat() / n
    }

    /** Debug (diag camera:info): what the camera offers and its exposure controls, to the log. The camera must be on. */
    fun info() {
        val d = device; val c = connection
        if (d == null || c == null) { log("Camera: turn it on first (camera:on)"); return }
        decoders[1].post { runCatching { dev.nargarnd.xrbuddy.glasses.UvcInfo.report(d, c) }.getOrElse { listOf("uvc info failed: $it") }.forEach(log) }
    }

    /** Debug (diag camera:set:<control>:<value>): sets one of the camera's controls. The camera must be on. */
    fun setControl(key: String, value: Int) {
        val d = device; val c = connection
        val control = dev.nargarnd.xrbuddy.glasses.UvcInfo.Control.entries.firstOrNull { it.key == key }
        if (d == null || c == null || control == null) {
            log("Camera: camera:set needs the camera on and one of ${dev.nargarnd.xrbuddy.glasses.UvcInfo.Control.entries.joinToString { it.key }}")
            return
        }
        decoders[1].post { log(runCatching { dev.nargarnd.xrbuddy.glasses.UvcInfo.set(d, c, control, value) }.getOrElse { "uvc set failed: $it" }) }
    }

    /**
     * How frames become bitmaps: "bitmap" (BitmapFactory into software bitmaps that are kept and
     * decoded into again, [bitmaps]) or "image" (ImageDecoder, a new hardware bitmap per frame, as
     * before). On the POCO F8 Ultra "bitmap" decodes in about half the time (6 against 11 ms in the
     * small window, 11 against 20 ms in the full view) and the app takes 9-11 % less CPU; drawing
     * then uploads each frame (RenderThread), where ImageDecoder had its own upload thread.
     * BitmapFactory has no partial-image report: JpegCheck alone judges the frame (in a minute of
     * frames, the report rejected none that JpegCheck had passed). Debug: diag
     * `camera:decoder:<bitmap|image>`.
     */
    @Volatile var decoder = "bitmap"

    /** Software bitmaps no longer shown, for [decodeReusing] to decode into. */
    private val bitmaps = java.util.concurrent.ArrayBlockingQueue<Bitmap>(BITMAPS)

    private fun decodeNew(jpeg: ByteArray, sample: Int): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg))) { d, _, _ ->
            d.setTargetSampleSize(sample)
            d.setOnPartialImageListener { false }
        }
    }.getOrNull()

    /** The first [length] bytes of [jpeg] into a kept software bitmap when there is one; null when they can't be decoded. */
    private fun decodeReusing(jpeg: ByteArray, length: Int, sample: Int): Bitmap? {
        val reuse = bitmaps.poll()
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inMutable = true; inBitmap = reuse }
        val out = try {
            BitmapFactory.decodeByteArray(jpeg, 0, length, opts)
        } catch (_: IllegalArgumentException) {
            // A kept bitmap of another size (the view changed): let it go, decode into a new one.
            reuse?.recycle()
            opts.inBitmap = null
            return BitmapFactory.decodeByteArray(jpeg, 0, length, opts)
        }
        // Not decodable after all: the kept bitmap stays kept.
        if (out == null) reuse?.let(::release)
        return out
    }

    /**
     * A bitmap no longer shown: kept for [decodeReusing] if it is a software one and the camera is
     * on, else freed. Under [frames], as [patched] reads [lastShown] under it.
     */
    private fun release(b: Bitmap) = synchronized(frames) {
        if (b === lastShown) lastShown = null
        if (!_on.value || b.config == Bitmap.Config.HARDWARE || !bitmaps.offer(b)) b.recycle()
    }

    /** Guards [lastShown] against [release] while [patched] copies from it. */
    private val frames = Any()
    /** The newest frame handed to the overlay. Never one of the kept [bitmaps], so no decoder writes into it. */
    private var lastShown: Bitmap? = null

    /**
     * Show the rows of a damaged frame above its lost packet (1, the default) or drop the frame as
     * before (0). Debug: diag `camera:patch:<0|1>`.
     */
    @Volatile var patchLost = true

    /**
     * A frame that lost a packet at byte [lossAt] (#54: in a bright scene more than half of the
     * frames do). The camera's JPEGs have no restart markers, so nothing after the gap can be read;
     * but the rows above it are whole. Those are decoded, and the rows from there down are taken
     * from the last frame shown: the frame still brings the newest picture for its upper part,
     * where dropping it showed nothing new at all. Null when there is nothing to show from it: no
     * loss position, no whole row, or no frame of this size shown yet.
     */
    private fun patched(jpeg: ByteArray, lossAt: Int, sample: Int): Bitmap? {
        if (!patchLost || decoder == "image" || lossAt <= 0 || lossAt + 2 > jpeg.size) return null
        // One row of MCUs fewer than are whole: the decoder smooths colour across rows, so the last
        // whole one has some of what follows the gap in it.
        val keep = (JpegCheck.rowsBefore(jpeg, lossAt) - MCU_ROW_PX) / sample
        if (keep <= 0) return null
        // End the picture at the gap: the decoder stops there, where it would draw what follows out of place.
        jpeg[lossAt] = 0xFF.toByte()
        jpeg[lossAt + 1] = 0xD9.toByte()
        val bmp = decodeReusing(jpeg, lossAt + 2, sample) ?: return null
        if (keep >= bmp.height) return bmp
        synchronized(frames) {
            val last = lastShown?.takeIf {
                !it.isRecycled && it.config != Bitmap.Config.HARDWARE && it.width == bmp.width && it.height == bmp.height
            }
            if (last == null) { release(bmp); return null }
            val below = Rect(0, keep, bmp.width, bmp.height)
            Canvas(bmp).drawBitmap(last, below, below, null)
        }
        return bmp
    }

    /**
     * The camera's overlay windows on the glasses display: for the small view one window per eye
     * ([PeekLayout.small]), for the full view one window over the whole display that draws every
     * eye. Touchable on purpose: Android caps non-touchable overlays at 80 % opacity (untrusted-touch
     * rules), and a tap is the next step of small window, full view, off.
     */
    private class PeekOverlay(context: Context, display: android.view.Display, private val release: (Bitmap) -> Unit, private val onTap: () -> Unit) {
        private val windowContext = context.createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        private val wm = windowContext.getSystemService(WindowManager::class.java)
        private val views = ArrayList<PeekView>()
        private var bitmap: Bitmap? = null
        /**
         * The bitmap shown before [bitmap]: let go one frame later, as the frame drawn from it may
         * still be on its way to the display when a newer bitmap comes, and a kept bitmap is
         * decoded into again.
         */
        private var previous: Bitmap? = null

        /**
         * Replaces the windows with those of [size], for one view or two eyes ([stereo]). Returns the
         * width one eye's picture is drawn at. Throws what WindowManager throws (the display just
         * went, the overlay permission was taken away); windows already added stay for [hide].
         */
        fun show(size: PeekLayout.Size, stereo: Boolean): Int {
            removeWindows()
            val bounds = wm.maximumWindowMetrics.bounds
            when (size) {
                PeekLayout.Size.Full -> add(PeekView(windowContext, PeekLayout.eyes(stereo), framed = false), null)
                PeekLayout.Size.Small -> PeekLayout.small(bounds.width(), bounds.height(), stereo).forEach { add(PeekView(windowContext, 1, framed = true), it) }
            }
            return PeekLayout.drawnWidth(size, bounds.width(), bounds.height(), stereo)
        }

        /** [box] in display pixels, or null for the whole display. */
        private fun add(view: PeekView, box: PeekLayout.Box?) {
            view.bitmap = bitmap
            view.setOnClickListener { onTap() }
            val params = WindowManager.LayoutParams(
                box?.width ?: WindowManager.LayoutParams.MATCH_PARENT,
                box?.height ?: WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE,
            ).apply {
                title = "XR Buddy camera"
                fitInsetsTypes = 0
                // LEFT, not START: the boxes are absolute display pixels, whatever the layout direction.
                if (box != null) { gravity = Gravity.TOP or Gravity.LEFT; x = box.left; y = box.top }
            }
            wm.addView(view, params)
            views += view
        }

        /** Main thread. The newest frame, for every window; the one before the one it replaces is let go. */
        fun setBitmap(b: Bitmap) {
            val old = bitmap
            if (old === b) return
            bitmap = b
            views.forEach { it.bitmap = b }
            // Up to 30 frames a second of up to 8 MB each: too much to leave to the garbage collector.
            previous?.let(release)
            previous = old
        }

        private fun removeWindows() {
            views.forEach { v -> runCatching { wm.removeViewImmediate(v) } }
            views.clear()
        }

        fun hide() {
            removeWindows()
            bitmap?.let(release)
            previous?.let(release)
            bitmap = null
            previous = null
        }
    }

    /** Draws the newest frame letterboxed, once per eye; [framed] adds a thin border (the small window). */
    private class PeekView(context: Context, private val eyes: Int, private val framed: Boolean) : View(context) {
        var bitmap: Bitmap? = null
            set(value) { field = value; invalidate() }
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val border = Paint().apply { style = Paint.Style.STROKE; strokeWidth = BORDER_PX; color = Xr.Border.toArgb() }
        private val dst = Rect()

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.BLACK)
            val b = bitmap?.takeUnless { it.isRecycled }
            if (b != null) {
                val eyeW = width / eyes
                val scale = minOf(eyeW.toFloat() / b.width, height.toFloat() / b.height)
                val w = (b.width * scale).toInt()
                val h = (b.height * scale).toInt()
                for (e in 0 until eyes) {
                    val left = e * eyeW + (eyeW - w) / 2
                    dst.set(left, (height - h) / 2, left + w, (height + h) / 2)
                    canvas.drawBitmap(b, null, dst, paint)
                }
            }
            if (framed) canvas.drawRect(BORDER_PX / 2, BORDER_PX / 2, width - BORDER_PX / 2, height - BORDER_PX / 2, border)
        }
    }

    private companion object {
        /** Starts with SOI (FF D8) and ends with EOI (FF D9), allowing a few bytes of padding after it. */
        fun isWholeJpeg(b: ByteArray): Boolean {
            if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return false
            for (i in b.size - 2 downTo maxOf(2, b.size - 64)) {
                if (b[i] == 0xFF.toByte() && b[i + 1] == 0xD9.toByte()) return true
            }
            return false
        }

        const val ACTION_PERMISSION = "dev.nargarnd.xrbuddy.CAMERA_USB_PERMISSION"
        const val SILENCE_MS = 3_000L
        const val MAX_RETRIES = 3
        /** Height of one row of MCUs in the camera's JPEGs at most (4:2:0 or 4:2:2: 16 pixels), see [patched]. */
        const val MCU_ROW_PX = 16
        /** How often the picture's brightness is looked at to move the camera's gain ([followBrightness]). */
        const val GAIN_CHECK_MS = 1_000L
        /** Software bitmaps kept ([decodeReusing]): two decoding, one shown, one let go a frame later. */
        const val BITMAPS = 4
        /** Border of the small window, in pixels: enough to tell it from the desktop behind it. */
        const val BORDER_PX = 2f
    }
}
