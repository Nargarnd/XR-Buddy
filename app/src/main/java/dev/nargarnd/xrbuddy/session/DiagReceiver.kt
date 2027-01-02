package dev.nargarnd.xrbuddy.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.nargarnd.xrbuddy.BuildConfig
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.OneSBrightness
import dev.nargarnd.xrbuddy.glasses.OneSDisplay
import dev.nargarnd.xrbuddy.glasses.OneSMode
import dev.nargarnd.xrbuddy.glasses.Viture
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.space.windows.SpaceWindows
import dev.nargarnd.xrbuddy.text.us
import dev.nargarnd.xrbuddy.ui.applyPreset

/**
 * Debug-build hook so the verification session can be driven from a PC over adb, with results in
 * `adb logcat -s XrBuddy`. Ignored in release builds.
 *
 *   adb shell am broadcast -n dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver -a dev.nargarnd.xrbuddy.DIAG --es check info
 *
 * The debug build's id has a `.debug` suffix and its classes don't, so the class name is written out.
 *
 * Checks: info | imu_pose | imu_raw[:<rate code 0..5>[:<seconds>]] | imu_bypass | imu_stream:<rate code|off> | imu_tap[:<reports>] | hostimu[:<seconds>|on|off] |
 *         axes[:set:<x>,<y>,<z> | clear] | xreal[:sim[:<host>|:1s[:<host>]|:off|:replug[:<ms>]] | bright:<n> | tint:<n> | 3d:<0|1> |
 *         bright1s[:<0..13>] | mode:<anchor|follow> | stabilizer:<0|1> | size:<percent> | distance:<metres> | recenter] | duty:<0..100> | mode:<hex code> | keep |
 *         standard | usb | sdklog:<0..3> | link:<ondemand|session|always> | connect | wear | hz120:<0|1> | lock[:<on|off>] |
 *         display | state | start | autostart:<on|off> | home[:where|simulate-refused|clear] | tasks | launch:<package/class> | stop | gc | recovery[:reset] |
 *         loop[:restart | reset | forget | unshown:<1200|both|gone|off>] |
 *         sbs:<play | file:<path> | preview:<path> | pause | seek:<ms> | stop | format:<name> | zoom:<x> |
 *              strength:<weak|medium|strong> | depthview:<0|1> | depthinvert:<0|1> | gpuprep:<0|1> |
 *              depthredraw:<0|1> | depthoverlap:<0|1> | depthsame:<0|1>> |
 *         desktop3d:<on|off|weak|medium|strong> |
 *         hud:<on|off|color:<name|#RRGGBB>|fill:<x>|glow:<x>|stroke:<x>|debug:<0|1>> |
 *         vd:<create:<flags> | shell:<flags> | shot | close> |
 *         space:<vd | pose[:<seconds>] | drift | calib[:forget] | latency | filter:<fusion|gyro> | open[:<package[/activity]>|home] |
 *               close:<id|all>[:app|phone] | layout | resume | ...> (the full list: the `space` branch below) |
 *         camera:<on | small | full | next | off | dump | uvc | sdk | auto> |
 *         oled[:worn:<0|1|auto> | :idle:<seconds|auto> | :shift:<step|auto> | :nosession:<0|1> | :pause[:<minutes>]] |
 *         depthmodels[:reset] | sibling | audio | input[:<on|off|toggle>] | crash[:test|forget] |
 *         npu[:<on | off | download | install:<path> | failtest:<0|1> | recompile | remove>] | power[:<seconds>] |
 *         depthperf[:reset] | depth[:badmap:<nan|inf|const|fail>[:<gpu|gpu32|cpu>] | :badmap:off]
 */
class DiagReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG || intent.action != ACTION) return
        val app = XrBuddyApp.from(context)
        val raw = intent.getStringExtra("check").orEmpty()
        val check = raw.lowercase()
        val (name, arg) = check.split(':', limit = 2).let { it[0] to it.getOrNull(1) }
        val rawArg = raw.split(':', limit = 2).getOrNull(1) // case kept, for file paths
        app.log.log("diag: $check")
        when (name) {
            "info" -> app.viture?.diagnostics?.logInfo()
            "imu_pose" -> app.viture?.diagnostics?.imuTest(Viture.IMU_MODE_POSE, arg?.toIntOrNull() ?: Viture.IMU_60HZ)
            // imu_raw[:<rate code 0..5>[:<seconds>]]
            "imu_raw" -> app.viture?.diagnostics?.imuTest(
                Viture.IMU_MODE_RAW,
                arg?.substringBefore(':')?.toIntOrNull() ?: Viture.IMU_60HZ,
                (arg?.substringAfter(':', "")?.toLongOrNull() ?: 5L) * 1_000,
            )
            "imu_bypass" -> app.viture?.diagnostics?.imuTestInBypass()
            // The raw stream left open beside other commands; imu_stream:off closes it and logs what arrived.
            "imu_stream" -> if (arg == "off") app.viture?.diagnostics?.imuStreamStop() else app.viture?.diagnostics?.imuStreamStart(arg?.toIntOrNull() ?: Viture.IMU_500HZ)
            // Logs the next reports of the HID link byte for byte (16 without a count): what the glasses really send.
            "imu_tap" -> app.viture?.diagnostics?.hidTap(arg?.toIntOrNull() ?: 16)
            // The app's head tracking stream (XrGlasses.openImu): for <seconds> (5), or left on until hostimu:off.
            "hostimu" -> when (arg) {
                "on" -> app.hostImuDiag.start()
                "off" -> app.hostImuDiag.stop()
                // The device report's "Head tracking" lines (#117).
                "report" -> app.viture?.hostImuReport()?.forEach { app.log.log("  $it") } ?: app.log.log("diag: hostimu:report needs VITURE glasses (XREAL: xreal)")
                else -> app.hostImuDiag.run(arg?.toLongOrNull() ?: 5)
            }
            // Diagnostics › Check head tracking (#118): the last result; start (the still part), go (the
            // move the log asks for), cancel.
            "headcheck" -> when (arg) {
                null -> (app.headCheck.stored() ?: listOf("Check head tracking: not run yet")).forEach(app.log::log)
                "start" -> app.headCheck.start()
                "go" -> { app.log.log("headcheck: ${app.headCheck.state.value}"); app.headCheck.go() }
                "cancel" -> app.headCheck.cancel()
                else -> app.log.log("diag: headcheck takes start, go or cancel")
            }
            // The IMU axes of the glasses in use (#195): logs them; set:<x>,<y>,<z> stores a pair's own
            // (each 1..3 with a sign, a rotation; the stored bias goes when they change); clear goes back to the model's.
            "axes" -> {
                val refused = when {
                    arg == null -> null
                    arg == "clear" -> app.headTracking.setAxes(null)
                    arg.startsWith("set:") -> dev.nargarnd.xrbuddy.glasses.ImuAxes.parse(arg.removePrefix("set:"))
                        .let { if (it == null) "set takes three axes 1..3 with a sign that make a rotation, e.g. set:-1,2,-3" else app.headTracking.setAxes(it) }
                    else -> "axes takes set:<x>,<y>,<z> or clear"
                }
                refused?.let { app.log.log("diag: axes: $it") }
                app.log.log("axes: ${app.glasses.hostImuAxes?.describe() ?: "not known (no glasses connected whose motion sensor XR Buddy reads)"}")
            }
            // The head-tracking stream's rate fallback (#105): rates above <hz> refused, or started and silent.
            "imu_fault" -> {
                val a = arg.orEmpty().split(':')
                val hz = a.getOrNull(1)?.toIntOrNull()
                app.viture?.imuFault = when {
                    a[0] == "off" -> null
                    hz != null && (a[0] == "refuse" || a[0] == "silent") -> GlassesController.ImuFault(hz, silent = a[0] == "silent")
                    // The stream's warnings (#117): the accelerometer as if in m/s², or the axes a quarter turn off.
                    a[0] == "scale" -> GlassesController.ImuFault(accelScale = dev.nargarnd.xrbuddy.glasses.ImuAxes.STANDARD_GRAVITY)
                    a[0] == "axes" -> GlassesController.ImuFault(turnAxes = true)
                    else -> { app.log.log("diag: imu_fault needs refuse:<hz>, silent:<hz>, scale, axes or off"); app.viture?.imuFault }
                }
                app.log.log("imu_fault: ${app.viture?.imuFault?.let { f -> when { f.accelScale != 1f -> "accelerometer read x${f.accelScale}"; f.turnAxes -> "axes a quarter turn off"; else -> "${if (f.silent) "silent" else "refused"} above ${f.aboveHz} Hz" } } ?: "off"}")
            }
            // Every <n>th IMU report of the HID link damaged before it is read (#117): the odd-report lines. 0 or off ends it.
            "imu_garble" -> (app.viture?.link as? dev.nargarnd.xrbuddy.glasses.HidLink)?.let { l ->
                l.garble = arg?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                app.log.log("imu_garble: ${if (l.garble > 0) "every ${l.garble}th IMU report damaged" else "off"}")
            } ?: app.log.log("diag: imu_garble needs the HID link (glasses:link:hid)")
            "duty" -> arg?.toIntOrNull()?.let { app.viture?.diagnostics?.setDutyCycle(it) } ?: app.log.log("diag: duty needs a value")
            "mode" -> arg?.toIntOrNull(16)?.let { app.viture?.diagnostics?.tryDisplayMode(it) } ?: app.log.log("diag: mode needs a hex code, e.g. mode:36")
            "keep" -> app.viture?.diagnostics?.keepProbedMode()
            "standard" -> app.glasses.applyStandardMode()
            "usb" -> if (arg == null) app.log.log(UsbInventory.describe(context)) else arg.split(':').let { a ->
                app.log.log(UsbInventory.endpoints(context, a[0].toInt(16), a.getOrNull(1)?.toInt(16) ?: 0))
            }
            "report" -> app.log.log(DeviceReport.build(app))
            // The language Android gives the app, and the one its own texts come in: they must agree (#228).
            "language" -> app.log.log(dev.nargarnd.xrbuddy.ui.AppLanguage.describe(app))
            // The crash record (#194): the stored record; test throws on the main thread (the app
            // closes, and the next start shows the notice); forget deletes the record.
            "crash" -> when (arg) {
                null -> app.log.log(dev.nargarnd.xrbuddy.util.CrashRecord.last.value?.let { "Crash record (${if (dev.nargarnd.xrbuddy.util.CrashRecord.unseen.value != null) "notice shown" else "dismissed"}):\n${it.text}" } ?: "Crash record: none")
                "test" -> android.os.Handler(android.os.Looper.getMainLooper()).post { throw IllegalStateException("diag crash:test, thrown on purpose") }
                "forget" -> { dev.nargarnd.xrbuddy.util.CrashRecord.forget(context); app.log.log("Crash record: deleted") }
                else -> app.log.log("diag: crash takes test or forget")
            }
            // External mouse and keyboard (#123): the state, or passthrough on / off / toggle.
            "input" -> when (arg) {
                null -> app.log.log(app.session.input.report())
                "on", "off" -> app.session.input.setOn(arg == "on", "diag")
                "toggle" -> app.session.input.toggle("diag")
                else -> app.log.log("diag: input takes on, off or toggle")
            }
            // The tours (#122): what was seen; reset all of them; or show one screen's tour again and open
            // that screen (the trackpad's for trackpad and space; film shows with the next film).
            "tour" -> when {
                arg == null -> app.log.log(app.tours.report())
                arg == "reset" -> app.tours.resetAll()
                arg == "skipall" -> app.tours.skipAll()
                arg == "coach" -> app.tours.showHomeCoach()
                arg == "lock" -> { app.tours.setLockExplained(false); app.log.log("Tour: the unlock is explained before the next lock") }
                arg.startsWith("show:") -> {
                    val key = arg.removePrefix("show:")
                    val tour = dev.nargarnd.xrbuddy.tour.Tours.of(key)
                    if (tour == null) app.log.log("diag: tour:show takes one of ${dev.nargarnd.xrbuddy.tour.Tours.all.joinToString(", ") { it.key }}")
                    else {
                        app.tours.reset(tour)
                        app.log.log("Tour: $key shows again")
                        when (key) {
                            "trackpad", "space" -> app.session.openTrackpad()
                            "film" -> Unit
                            else -> context.startActivity(
                                android.content.Intent(context, dev.nargarnd.xrbuddy.ui.MainActivity::class.java)
                                    .putExtra(dev.nargarnd.xrbuddy.ui.MainActivity.EXTRA_SCREEN, key)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    }
                }
                else -> app.log.log("diag: tour takes reset, skipall, lock or show:<tour>")
            }
            // Lock mode (#248): on locks at once, without the explanation before the first lock; off unlocks.
            "lock" -> {
                when (arg) { "on" -> app.session.lock.lock(); "off" -> app.session.lock.unlock("diag") }
                app.log.log("lock: ${if (app.session.lock.locked.value) "locked" else "unlocked"}")
            }
            // Closes the phone maker's DisplayPort error tip if it has the focus.
            "vendortip" -> kotlin.concurrent.thread(name = "diag-vendortip", isDaemon = true) { app.log.log("diag vendortip: ${app.vendorTip.check()}") }
            // The USB permission for the glasses through the shell, without the system dialog.
            "usbgrant" -> kotlin.concurrent.thread(name = "diag-usbgrant", isDaemon = true) {
                val d = app.glasses.viture.state.value.device ?: app.glasses.viture.findGlasses()
                if (d == null) app.log.log("diag usbgrant: no glasses on USB")
                else {
                    val r = app.shell.service?.grantUsbPermission(d.deviceName, context.packageName) ?: "shell not ready"
                    val has = context.getSystemService(android.hardware.usb.UsbManager::class.java).hasPermission(d)
                    app.log.log("diag usbgrant: $r, permission=$has, phase=${app.glasses.viture.state.value.phase}")
                    app.glasses.askPermissionAgain()
                }
            }
            "sdklog" -> arg?.toIntOrNull()?.let { lvl -> app.session.updateSettings { it.copy(sdkLogLevel = lvl) } }
            "link" -> when (arg) {
                "ondemand" -> app.session.updateSettings { it.copy(linkPolicy = SessionManager.LinkPolicy.OnDemand) }
                "session" -> app.session.updateSettings { it.copy(linkPolicy = SessionManager.LinkPolicy.DuringSession) }
                "always" -> app.session.updateSettings { it.copy(linkPolicy = SessionManager.LinkPolicy.Always) }
                else -> app.log.log("diag: link needs ondemand|session|always")
            }
            "connect" -> app.session.connectGlasses()
            "hz120" -> app.session.setRefresh120(arg != "0")
            "dof" -> arg?.toIntOrNull()?.let { app.glasses.setDof(it) } ?: app.log.log("diag: dof needs 0|1|2")
            "brightness" -> arg?.toIntOrNull()?.let { app.glasses.setBrightness(it) }
            "size" -> arg?.toIntOrNull()?.let { app.glasses.setDisplaySize(it) }
            "distance" -> arg?.toIntOrNull()?.let { app.glasses.setDisplayDistance(it) }
            "film" -> arg?.toIntOrNull()?.let { app.glasses.setFilmSteps(it) }
            "side" -> app.glasses.setSideMode(arg == "1")
            "preset" -> app.presets.presets.value.firstOrNull { it.name.equals(arg, true) }?.let { app.glasses.applyPreset(it) }
                ?: app.log.log("diag: unknown preset '$arg'")
            "sbs" -> {
                val (op, value) = rawArg.orEmpty().split(':', limit = 2).let { it[0].lowercase() to it.getOrNull(1) }
                when (op) {
                    "play" -> app.sbs.start()
                    "file" -> value?.let { app.sbs.start(android.net.Uri.fromFile(java.io.File(it))) }
                    // Like picking a file in the change-video sheet: replaces the film that plays.
                    "switch" -> value?.let { app.sbs.choose(android.net.Uri.fromFile(java.io.File(it))) }
                    // The video page's "Start session and play" (#146): a session if there is none, then the film.
                    "startplay" -> app.sbs.startWithSession(value?.let { android.net.Uri.fromFile(java.io.File(it)) } ?: app.sbs.lastUri.value)
                    "pause" -> app.sbs.togglePause()
                    // Which decoders play the film (a phone decoder, or FFmpeg's for what the phone refuses, #89).
                    "decoders" -> app.log.log(app.sbs.decoderReport())
                    "seek" -> app.sbs.seekBy(value?.toLongOrNull() ?: 10_000)
                    "stop" -> app.sbs.stop()
                    // The film remote's tracks (#36): list them, pick one, subtitles off, or a subtitle file the app can read.
                    "tracks" -> app.log.log("SBS tracks: " + app.sbs.tracks.value.let { t ->
                        "audio ${t.audio.joinToString { "${it.key}=${it.label}${if (it.selected) "*" else ""}" }}; " +
                            "subtitles ${if (t.textOff) "off*" else "off"} ${t.text.joinToString { "${it.key}=${it.label}${if (it.selected) "*" else ""}" }}; " +
                            "cues now ${app.sbs.cues.value.size}"
                    })
                    "audio" -> value?.let { app.sbs.selectTrack(androidx.media3.common.C.TRACK_TYPE_AUDIO, it) }
                    "text" -> app.sbs.selectTrack(androidx.media3.common.C.TRACK_TYPE_TEXT, value?.takeIf { it != "off" })
                    "subfile" -> value?.let { app.log.log("SBS: subtitle file: " + (app.sbs.loadSubtitles(android.net.Uri.fromFile(java.io.File(it))) ?: "loaded")) }
                    // The shaping of the depth (curve, black bars) of the AI 3D running: a film's, or the 3D desktop's.
                    "depth" -> app.log.log((app.sbs.depth.value ?: app.session.desktop.depth.value)?.shapingReport() ?: "Depth shaping: no AI 3D running")
                    // What a film set aside and is kept to be put back (after a crash, or an unplug during a film).
                    "hold" -> app.log.log(app.sbs.holdReport())
                    "format" -> SbsSession.Format.entries.firstOrNull { it.name.equals(value, true) }?.let { app.sbs.setFormat(it) }
                    "zoom" -> value?.toFloatOrNull()?.let { app.sbs.setZoom(it) }
                    "strength" -> SbsSession.Strength.entries.firstOrNull { it.name.equals(value, true) }?.let { app.sbs.setStrength(it) }
                    // Flips near/far in case a model outputs depth rather than inverse depth.
                    "depthview" -> app.sbs.showDepth = value == "1"
                    // Takes effect on the next redraw (toggle depthview while paused).
                    "guide" -> dev.nargarnd.xrbuddy.media.StereoDebug.guide = value != "0"
                    "depthinterval" -> value?.toLongOrNull()?.let { dev.nargarnd.xrbuddy.media.StereoDebug.depthIntervalMs = it.coerceIn(0, 1000) }
                    "pinview" -> dev.nargarnd.xrbuddy.media.StereoDebug.pinView = value?.toIntOrNull() ?: 0
                    "pin" -> dev.nargarnd.xrbuddy.media.StereoDebug.forcePin = value == "1"
                    "warp" -> dev.nargarnd.xrbuddy.media.StereoDebug.warp = when (value) { "1" -> true; "0" -> false; else -> null }
                    // Prepare the depth model's input on the GPU (1, where it can) or the CPU (0).
                    "gpuprep" -> dev.nargarnd.xrbuddy.media.StereoDebug.gpuPrep = value != "0"
                    // Redraw the whole frame for every new depth map (1, as before) or only upload it (0).
                    "depthredraw" -> dev.nargarnd.xrbuddy.media.StereoDebug.depthRedraw = value == "1"
                    // Normalise each depth map on a second thread while the model runs on (1) or not (0).
                    "depthoverlap" -> dev.nargarnd.xrbuddy.media.depth.DepthDebug.overlap = value != "0"
                    // An input equal to one of the last two reuses its model output (1) or runs the model (0); counted either way (`depth`).
                    "depthsame" -> dev.nargarnd.xrbuddy.media.depth.DepthDebug.skipSameInput = value != "0"
                    "tapstep" -> value?.toFloatOrNull()?.let { dev.nargarnd.xrbuddy.media.StereoDebug.tapStep = it.coerceIn(0.5f, 8f) }
                    "profile" -> dev.nargarnd.xrbuddy.media.depth.DepthEngine.profileOverride =
                        dev.nargarnd.xrbuddy.media.depth.DepthEngine.Profile.entries.firstOrNull { it.name.equals(value, true) }
                    "depthinvert" -> app.sbs.depth.value?.let { it.invert = value == "1"; app.log.log("diag: depth invert = ${it.invert}") }
                    // Plays on the first non-phone display (the glasses, or a simulated overlay display) without a canvas switch.
                    "preview" -> {
                        // The session's apps display (the work display on Android 17), else the first external display.
                        val active = app.session.state.value as? SessionManager.State.Active
                        val id = active?.let { app.session.appsDisplayId(it) }
                            ?: context.getSystemService(android.hardware.display.DisplayManager::class.java).displays
                                .firstOrNull { it.displayId != android.view.Display.DEFAULT_DISPLAY }?.displayId
                        if (value == null || id == null) app.log.log("diag: sbs:preview needs a path and a second display")
                        else app.sbs.preview(android.net.Uri.fromFile(java.io.File(value)), id)
                    }
                    else -> app.log.log("diag: sbs needs play|file:<path>|startplay[:<path>]|preview:<path>|pause|seek:<ms>|stop|decoders|format:<auto|full|half|topbottom|mono|immersive>|zoom:<1.0-2.0>|strength:<weak|medium|strong>|depthinvert:<0|1>")
                }
            }
            "desktop3d" -> when (arg) {
                "1", "on" -> app.session.setDesktop3D(true)
                "0", "off" -> app.session.setDesktop3D(false)
                else -> SbsSession.Strength.entries.firstOrNull { it.name.equals(arg, true) }?.let { app.setDepthStrength(it) }
                    ?: app.log.log("diag: desktop3d needs on|off|weak|medium|strong")
            }
            "hud" -> when {
                arg == "1" || arg == "on" -> app.session.setHud(true)
                arg == "0" || arg == "off" -> app.session.setHud(false)
                // hud:color:<name> or hud:color:#RRGGBB (case kept from the raw argument)
                arg?.startsWith("color:") == true -> {
                    val v = rawArg!!.substringAfter(':')
                    val argb = SessionManager.HUD_COLORS.firstOrNull { it.first.equals(v, true) }?.second
                        ?: runCatching { android.graphics.Color.parseColor(v) }.getOrNull()
                    argb?.let { app.session.setHudStyle(color = it) } ?: app.log.log("diag: unknown HUD colour '$v'")
                }
                arg?.startsWith("fill:") == true -> arg.substringAfter(':').toFloatOrNull()?.let { app.session.setHudStyle(fill = it) }
                arg?.startsWith("glow:") == true -> arg.substringAfter(':').toFloatOrNull()?.let { app.session.setHudStyle(glow = it) }
                arg?.startsWith("stroke:") == true -> arg.substringAfter(':').toFloatOrNull()?.let { app.session.setHudStyle(stroke = it) }
                arg?.startsWith("debug:") == true -> app.session.hudDebugPolarity = arg.substringAfter(':') == "1"
                else -> app.log.log("diag: hud needs on|off|color:<mint|cyan|amber|magenta|white|#RRGGBB>|fill:<0-0.3>|glow:<0-1>|stroke:<0-1>")
            }
            "vd" -> {
                val (op, value) = arg.orEmpty().split(':', limit = 2).let { it[0] to it.getOrNull(1) }
                when (op) {
                    "create" -> VirtualDisplayProbe.create(context, value?.toIntOrNull() ?: 9, app.log::log)
                    "shell" -> VirtualDisplayProbe.createViaShell(app.shell.service, value?.toIntOrNull() ?: 7499, app.log::log)
                    "shot" -> VirtualDisplayProbe.shot(context, app.log::log)
                    "close" -> VirtualDisplayProbe.close(app.log::log, app.shell.service)
                    else -> app.log.log("diag: vd needs create:<flags>|shell:<flags>|shot|close")
                }
            }
            // XR Space. vd: every shell call a space window needs, on a display made for the check.
            // pose, drift, calib, latency, filter: the head tracker (HeadTrackingDiag).
            // open, exit, state: XR Space over the session (the grid until a window opens).
            // open:<app>|home, close, layout, resume: its windows.
            "space" -> {
                val (op, value) = arg.orEmpty().split(':', limit = 2).let { it[0] to it.getOrNull(1) }
                val diag = dev.nargarnd.xrbuddy.space.tracking.HeadTrackingDiag
                when (op) {
                    "vd" -> kotlin.concurrent.thread(name = "diag-space-vd", isDaemon = true) {
                        runCatching { dev.nargarnd.xrbuddy.space.SpaceDisplayDiag.run(context, app.shell.service, app.log::log) }
                            .onFailure { app.log.log("space:vd: failed ($it)") }
                    }
                    "pose" -> diag.pose(app.headTracking, value?.toIntOrNull() ?: 10, app.log::log)
                    "drift" -> diag.drift(app.headTracking, app.log::log)
                    // The head tracking check when the space opens (#101): a fault forced on it, for the next start.
                    "check" -> {
                        app.headTracking.checkFault = when (value) {
                            "scale" -> dev.nargarnd.xrbuddy.space.tracking.StartCheck.Fault.Scale
                            "axes" -> dev.nargarnd.xrbuddy.space.tracking.StartCheck.Fault.Axes
                            "clock" -> dev.nargarnd.xrbuddy.space.tracking.StartCheck.Fault.Clock
                            else -> null
                        }
                        app.log.log("space:check: ${app.headTracking.checkFault?.name?.lowercase() ?: "no fault"}; last: ${app.headTracking.lastCheck}")
                    }
                    "calib" -> if (value == "forget") app.headTracking.forget() else diag.calib(app.headTracking, app.log::log)
                    "latency" -> diag.latency(app.headTracking, app.log::log)
                    "filter" -> {
                        app.headTracking.gyroOnly = value == "gyro"
                        app.log.log("space:filter: ${if (app.headTracking.gyroOnly) "the gyroscope alone" else "fusion"} from the next start of the tracker")
                    }
                    "open" -> when (value) {
                        null, "" -> app.session.openSpace()
                        // The space without the stored windows Restore last space would reopen (the smoke test); windows kept since an Exit come back.
                        "bare" -> app.session.openSpace(restore = false)
                        "home" -> app.session.spaceOpen(SpaceWindows.Content.Home)
                        // What the dock's Moonlight button does (#132): its library in a window, or the focus to the window it has.
                        "moonlight" -> app.session.spaceOpen(SpaceWindows.Content.Moonlight)
                        // A package, or package/activity; class names keep their case: the raw argument.
                        // :move or :fresh brings an app that runs already in that way, without the question.
                        else -> {
                            val (target, arrival) = openTarget(rawArg.orEmpty().substringAfter(':'))
                            if ('/' in target) {
                                android.content.ComponentName.unflattenFromString(target)?.let { app.session.spaceOpen(SpaceWindows.Content.App(it), arrival = arrival) }
                                    ?: app.log.log("space:open: not a component: $target")
                            } else kotlin.concurrent.thread(name = "diag-space-open", isDaemon = true) {
                                // A package: its launcher activity (the plan, 5.2 step 6).
                                val service = app.shell.service ?: run { app.log.log("space:open: no shell service"); return@thread }
                                val c = runCatching { dev.nargarnd.xrbuddy.space.windows.SpaceLaunch.resolve(service, target) }.getOrNull()
                                if (c == null) app.log.log("space:open: $target has no launcher activity")
                                else android.os.Handler(android.os.Looper.getMainLooper()).post { app.session.spaceOpen(SpaceWindows.Content.App(c), arrival = arrival) }
                            }
                        }
                    }
                    "close" -> {
                        val parts = value.orEmpty().split(':')
                        val how = if (parts.getOrNull(1) == "app") SpaceWindows.Close.App else SpaceWindows.Close.Phone
                        when (val id = parts[0]) {
                            "all" -> app.session.spaceClose(null, how)
                            // The window a check opened last, leaving the others (the smoke test).
                            "newest" -> app.session.space.windows.newest()?.let { app.session.spaceClose(it, how) } ?: app.log.log("space:close: no window")
                            // The window that has the focus: the one a check just opened, or found open and focused.
                            "focused" -> app.session.space.windows.focused()?.let { app.session.spaceClose(it, how) } ?: app.log.log("space:close: no window")
                            else -> id.toIntOrNull()?.let { app.session.spaceClose(it, how) } ?: app.log.log("diag: space:close needs <id|all>[:app|phone]")
                        }
                    }
                    // The phone's screen held at its fastest rate while the space is an activity on the glasses (#93); from the next open.
                    "peak" -> {
                        if (value == "on" || value == "off") app.session.spacePeakRefresh = value == "on"
                        app.log.log("space:peak: ${if (app.session.spacePeakRefresh) "on" else "off"}")
                    }
                    // The question of a new window whose app runs already: what its buttons do.
                    "answer" -> {
                        val parts = value.orEmpty().split(':')
                        val arrival = when (parts.getOrNull(1)) { "move" -> SpaceWindows.Arrival.Move; "fresh" -> SpaceWindows.Arrival.Fresh; else -> null }
                        val id = parts[0].toIntOrNull()
                        if (arrival == null || (id == null && parts[0] != "focused")) app.log.log("diag: space:answer needs <id|focused>:<move|fresh>")
                        else app.session.spaceAnswer(id, arrival)
                    }
                    "layout" -> {
                        val lines = app.session.space.windows.layout()
                        app.log.log("space:layout: ${lines.size} window(s)")
                        lines.forEach { app.log.log("space:layout: $it") }
                        val pip = app.session.space.windows.pip.journaled()
                        if (pip.isNotEmpty()) app.log.log("space:layout: picture-in-picture off for ${pip.sorted().joinToString()}")
                    }
                    "resume" -> app.session.spaceResume()
                    // What Glasses Home's XR Space entry shows; entry:tap does what its tap does.
                    // The state is logged before the tap: what a tap acts on (the open finishes later).
                    "entry" -> {
                        app.log.log("space:entry: ${app.session.spaceEntry()}" + if (value == "tap") "; tapped" else "")
                        if (value == "tap") app.session.spaceEntryTapped()
                    }
                    "exit" -> app.session.exitSpace()
                    // What the XR Space trackpad's settings button does (#133): Settings › XR Space above the trackpad,
                    // which comes to the front first (it closes the screens above it), as the button is tapped on it.
                    "settings" -> if ((app.session.state.value as? SessionManager.State.Active)?.space == null) app.log.log("space:settings: XR Space is not open") else {
                        val main = dev.nargarnd.xrbuddy.ui.MainActivity::class.java
                        context.startActivities(
                            arrayOf(
                                android.content.Intent(context, dev.nargarnd.xrbuddy.trackpad.TrackpadActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                android.content.Intent(context, main).putExtra(dev.nargarnd.xrbuddy.ui.MainActivity.EXTRA_SCREEN, dev.nargarnd.xrbuddy.ui.MainActivity.SCREEN_SPACE_SETTINGS),
                            ),
                            android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle(),
                        )
                        app.log.log("space:settings: Settings › XR Space above the trackpad")
                    }
                    "state" -> kotlin.concurrent.thread(name = "diag-space-state", isDaemon = true) {
                        val open = (app.session.state.value as? SessionManager.State.Active)?.space
                        app.log.log("space:state: ${app.session.space.report()}; session ${if (open != null) "has it open" else "has it closed"}" +
                            (app.session.spaceUnavailable()?.let { "; can't open: $it" } ?: ""))
                    }
                    // The renderer: the text page, the field of view, sampling, cost.
                    "text" -> {
                        val scale = value?.toFloatOrNull() ?: 1f
                        val w = app.session.space.windows
                        val text = w.idOf(SpaceWindows.Content.TextPage)
                        if (text != null && w.setScale(text, scale)) app.log.log("space:text: window $text at scale $scale")
                        else app.session.spaceOpen(SpaceWindows.Content.TextPage, scale)
                    }
                    // scale:<s> for the newest window, scale:<id>:<s> for one.
                    "scale" -> {
                        val w = app.session.space.windows
                        val parts = value.orEmpty().split(':')
                        val id = if (parts.size == 2) parts[0].toIntOrNull() else w.newest()
                        val s = parts.last().toFloatOrNull() ?: 1f
                        if (id == null || !w.setScale(id, s)) app.log.log("space:scale: no window") else app.log.log("space:scale: window $id at $s")
                    }
                    // The pointer (the trackpad's, in the space): the cursor in view pixels.
                    "move", "click", "drag", "scroll", "key", "type", "resize" -> spacePointer(app, op, value, rawArg)
                    "where" -> app.session.space.pointer?.where()?.let { app.log.log("space:where: ${it.joinToString("; ")}") } ?: app.log.log("space:where: XR Space is not open")
                    "grab" -> {
                        // grab:<id>:<yaw>,<pitch>
                        val parts = value.orEmpty().split(':')
                        val angles = parts.getOrNull(1)?.split(',')?.mapNotNull { it.toFloatOrNull() }
                        val id = parts[0].toIntOrNull()
                        if (id == null || angles?.size != 2 || !app.session.space.windows.moveTo(id, angles[0], angles[1])) app.log.log("diag: space:grab needs <id>:<yaw>,<pitch> of a window")
                        else app.log.log("space:grab: window $id at yaw ${angles[0]}, pitch ${angles[1]}")
                    }
                    "rotate" -> value?.toIntOrNull()?.let { id -> app.session.spaceRotate(id) } ?: app.log.log("diag: space:rotate needs <id>")
                    // Settings › XR Space, as the phone's screen sets them: set:<density|pause|restore|ring|tilt|speed>:<value>.
                    "set" -> {
                        val (key, v) = value.orEmpty().split(':', limit = 2).let { it[0] to it.getOrNull(1) }
                        val f = v?.toFloatOrNull()
                        val on = v == "on" || v == "1" || v == "true"
                        val change: ((dev.nargarnd.xrbuddy.space.SpaceSettings) -> dev.nargarnd.xrbuddy.space.SpaceSettings)? = when (key) {
                            "density" -> f?.let { d -> { s -> s.copy(densityDpi = d.toInt().coerceIn(dev.nargarnd.xrbuddy.space.SpaceSettings.DENSITY_RANGE)) } }
                            "pause" -> { s -> s.copy(paused = on) }
                            "restore" -> { s -> s.copy(restoreLastSpace = on) }
                            "ring" -> f?.let { r -> { s -> s.copy(pitchOffsetDeg = 0f - r.coerceIn(-30f, 30f)) } }
                            "tilt" -> f?.let { t -> { s -> s.copy(rollOffsetDeg = t.coerceIn(-10f, 10f)) } }
                            "speed" -> f?.let { k -> { s -> s.copy(pointerSpeed = k.coerceIn(dev.nargarnd.xrbuddy.space.SpaceSettings.POINTER_SPEED_RANGE)) } }
                            else -> null
                        }
                        if (change == null) app.log.log("diag: space:set needs density:<dpi>|pause:<on|off>|restore:<on|off>|ring:<deg>|tilt:<deg>|speed:<k>")
                        else app.session.space.updateSettings(change)
                    }
                    // The trackpad's window chips: chip:<id> focuses, chip:<id>:here brings it to where the head looks.
                    "chip" -> {
                        val parts = value.orEmpty().split(':')
                        val id = parts[0].toIntOrNull()
                        val w = app.session.space.windows
                        val ok = id != null && if (parts.getOrNull(1) == "here") w.bringHere(id) else w.focus(id)
                        app.log.log(if (ok) "space:chip: window $id ${if (parts.getOrNull(1) == "here") "brought here" else "focused"}" else "diag: space:chip needs <id>[:here] of a window")
                    }
                    "fov" -> {
                        app.session.space.scene.fovOverrideDeg = value?.toFloatOrNull()
                        app.log.log("space:fov: ${app.session.space.scene.fovOverrideDeg?.let { "the grid at $it degrees diagonal" } ?: "the model's field of view"}")
                    }
                    "perf" -> kotlin.concurrent.thread(name = "diag-space-perf", isDaemon = true) {
                        app.session.space.perf.reset()
                        Thread.sleep((value?.toLongOrNull() ?: 5L) * 1000)
                        app.log.log("space:perf: ${app.session.space.perf.report()}")
                    }
                    "mtp" -> kotlin.concurrent.thread(name = "diag-space-mtp", isDaemon = true) {
                        Thread.sleep(1_500) // a full ring of frames
                        val service = app.shell.service ?: run { app.log.log("space:mtp: no shell service"); return@thread }
                        app.log.log("space:mtp: " + runCatching { dev.nargarnd.xrbuddy.space.render.MotionToPhoton.run(service, app.session.space.perf) }.getOrElse { "failed ($it)" })
                    }
                    "lead" -> {
                        app.session.space.scene.predictMs = value?.toFloatOrNull()?.coerceIn(0f, 50f)
                        app.log.log("space:lead: ${app.session.space.scene.predictMs?.let { "$it ms" } ?: "the view's own (by the display's rate)"}")
                    }
                    "snap" -> { app.session.space.scene.pixelSnap = value != "off"; app.log.log("space:snap: ${if (app.session.space.scene.pixelSnap) "on" else "off"}") }
                    "hold" -> {
                        app.session.space.scene.holdPx = value?.toFloatOrNull()?.coerceIn(0f, 20f) ?: dev.nargarnd.xrbuddy.space.render.SpaceScene.DEFAULT_HOLD_PX
                        app.log.log("space:hold: ${app.session.space.scene.holdPx.let { if (it == 0f) "off" else "$it px" }}")
                    }
                    "dock" -> {
                        app.session.space.scene.dockPitchDeg = value?.toFloatOrNull()?.let { -kotlin.math.abs(it).coerceIn(0f, 45f) } ?: dev.nargarnd.xrbuddy.space.render.SpaceChromeAtlas.DOCK_PITCH_DEG
                        app.log.log("space:dock: ${-app.session.space.scene.dockPitchDeg} degrees below the horizon")
                    }
                    "chrome" -> { app.session.space.scene.chrome = value != "off"; app.log.log("space:chrome: ${if (app.session.space.scene.chrome) "on" else "off"}") }
                    "sharpen" -> {
                        app.session.space.scene.sharpen = value?.toFloatOrNull()?.coerceIn(0f, 2f) ?: dev.nargarnd.xrbuddy.space.render.SpaceScene.DEFAULT_SHARPEN
                        app.log.log("space:sharpen: ${app.session.space.scene.sharpen}")
                    }
                    "offset" -> {
                        val (p, r) = value.orEmpty().split(':').let { (it.getOrNull(0)?.toFloatOrNull() ?: 0f) to (it.getOrNull(1)?.toFloatOrNull() ?: 0f) }
                        app.session.space.scene.pitchOffsetDeg = p.coerceIn(-30f, 30f)
                        app.session.space.scene.rollOffsetDeg = r.coerceIn(-10f, 10f)
                        app.log.log("space:offset: pitch ${app.session.space.scene.pitchOffsetDeg}, roll ${app.session.space.scene.rollOffsetDeg}")
                    }
                    else -> app.log.log("diag: space needs vd|pose[:<seconds>]|drift|calib[:forget]|latency|filter:<fusion|gyro>|open|exit|state|" +
                        "open:<package[/activity]>|open:home|close:<id|all|newest|focused>[:app|phone]|layout|resume|text[:<scale>]|scale:<s>|fov:<deg>|fov:off|perf[:<seconds>]|mtp|lead:<ms>|snap:<on|off>|hold:<px>|chrome:<on|off>|dock:<deg below>|sharpen:<k>|offset:<pitch>:<roll>|" +
                        "where|move:<x>,<y>|click:<x>,<y>|click:newest|click:focused|drag:<x>,<y>:<x>,<y>|scroll:<ticks>|resize:<x>,<y>:<ticks>|key:<code>|type:<text>|grab:<id>:<yaw>,<pitch>|scale:<id>:<s>|rotate:<id>|open:bare|set:<key>:<value>|chip:<id>[:here]|entry[:tap]")
                }
            }
            "canvas" -> when (arg) {
                "standard" -> app.glasses.setCanvas(Canvas.Standard)
                "wide" -> app.glasses.setCanvas(Canvas.UltraWide)
                "sbs" -> app.glasses.setCanvas(Canvas.Sbs3D)
                else -> app.log.log("diag: canvas needs standard|wide|sbs")
            }
            "show" -> SessionManager.DisplayMode.entries.firstOrNull { it.name.equals(arg, true) }?.let { app.session.setDisplayMode(it) }
                ?: app.log.log("diag: show needs standard|wide|desktop3d|game3d|hud")
            "camera" -> when (arg) {
                // on = the small window, unless the camera is already showing; small / full pick the view.
                "1", "on" -> if (!app.session.camera.on.value) app.session.showCamera(PeekLayout.Size.Small)
                "small" -> app.session.showCamera(PeekLayout.Size.Small)
                "full" -> app.session.showCamera(PeekLayout.Size.Full)
                // What the camera tile on the phone does: off, small window, full view, off.
                "next" -> app.session.stepCamera()
                "0", "off" -> app.session.camera.stop()
                "dump" -> app.session.camera.dumpLeft = 40
                // Which capture the next camera start uses: XR Buddy's own UVC code (uvc, and auto) or
                // the VITURE SDK's (sdk; only in builds that have it).
                "uvc", "sdk", "auto" -> { app.session.camera.source = arg; app.log.log("camera source: $arg") }
                // How frames become bitmaps: kept software bitmaps (bitmap, the default) or a new
                // hardware bitmap per frame (image, as before).
                "decoder:bitmap", "decoder:image" -> { app.session.camera.decoder = arg.removePrefix("decoder:"); app.log.log("camera decoder: ${app.session.camera.decoder}") }
                // What the camera offers (formats, sizes, frame rates) and its exposure controls; the camera must be on.
                "info" -> app.session.camera.info()
                // A frame that lost a packet on USB: show its rows above the loss, the rest from the frame before (1), or drop it (0).
                "patch:1", "patch:0" -> { app.session.camera.patchLost = arg == "patch:1"; app.log.log("camera: damaged frames ${if (arg == "patch:1") "patched" else "dropped"}") }
                // Settings › Camera › Smoother camera: the camera keeps 30 fps and its gain keeps the brightness (1),
                // or the camera sets its own frame rate (0).
                "smooth:1", "smooth:0" -> app.session.updateSettings { it.copy(cameraSmooth = arg == "smooth:1") }
                else -> {
                    // camera:set:<control>:<value>, for example camera:set:ae-priority:0 (keep the frame rate).
                    val set = arg?.takeIf { it.startsWith("set:") }?.removePrefix("set:")?.split(':')
                    val value = set?.getOrNull(1)?.toIntOrNull()
                    if (set != null && value != null) app.session.camera.setControl(set[0], value)
                    else app.log.log("diag: camera needs on|small|full|next|off|dump|uvc|sdk|auto|decoder:<bitmap|image>|smooth:<0|1>|info|set:<control>:<value>")
                }
            }
            // A trackpad tap: a click wherever the pointer currently is.
            "tap" -> app.session.pointer?.click() ?: app.log.log("diag: no pointer")
            // #172: where the pointer is (the trackpad moved it, or not), and TalkBack's passthrough.
            "pointer" -> app.log.log((app.session.pointer as? dev.nargarnd.xrbuddy.trackpad.PointerController)?.let { "pointer at %.0f,%.0f".us(it.x, it.y) } ?: "pointer: none")
            "a11y" -> when (arg) {
                "passthrough:on" -> dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.enabled.value = true
                "passthrough:off" -> dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.enabled.value = false
                else -> app.log.log("a11y: passthrough ${dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.enabled.value}, area ${dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.area.value?.toShortString()} (${dev.nargarnd.xrbuddy.trackpad.TouchPassthrough.describe()}), touch exploration ${(context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)).isTouchExplorationEnabled}")
            }
            // The session remote on the phone and its layout, upright or wide (#189). open: brings it to the
            // front first; the line is logged once the remote had the time to draw.
            "remote" -> {
                val say = { app.log.log("diag: remote: ${dev.nargarnd.xrbuddy.ui.theme.RemoteLayout.shown}") }
                if (arg == "open") {
                    app.session.openTrackpad()
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(say, 1_000)
                } else say()
            }
            // AYANEO consoles (#187, Settings › Display): the console's setting and XR Buddy's record of it; apply,
            // revert and reset as the setting's buttons do; pretend:<on|off> shows the setting on a phone that is not
            // an AYANEO console.
            "ayaneo" -> {
                val fix = app.ayaneoFix
                val shell = app.shell.service
                when (arg) {
                    "pretend:on" -> PhoneProfile.ayaneoOverride = true
                    "pretend:off" -> PhoneProfile.ayaneoOverride = null
                }
                kotlin.concurrent.thread(name = "diag-ayaneo") {
                    if (shell == null) app.log.log("diag: ayaneo: no shell service")
                    else {
                        val problem = when (arg) {
                            "apply" -> fix.apply(shell::exec)
                            "revert" -> fix.revert(shell::exec)
                            "reset" -> fix.reset(shell::exec)
                            else -> fix.refresh(shell::exec)
                        }
                        if (problem != null) app.log.log("diag: ayaneo${arg?.let { " $it" }.orEmpty()}: $problem")
                    }
                    app.log.log(fix.describe())
                }
            }
            // The idle cursor's window: "transparent" (default) leaves no layer to compose, "keep" draws
            // nothing in it as before, "hide" makes it invisible and frees its buffers.
            "cursor" -> {
                val mode = rawArg?.removePrefix("idlewindow:")?.let { m -> dev.nargarnd.xrbuddy.trackpad.CursorDebug.IdleWindow.entries.firstOrNull { it.name.equals(m, true) } }
                if (mode != null) dev.nargarnd.xrbuddy.trackpad.CursorDebug.idleWindow = mode
                else if (rawArg != null) app.log.log("diag: cursor needs idlewindow:<keep|hide|transparent>")
                app.log.log("diag: idle cursor window ${dev.nargarnd.xrbuddy.trackpad.CursorDebug.idleWindow}")
            }
            "display" -> { app.log.log(app.displays.describe()); app.displays.refresh() }
            // The enable-display recovery: how often it ran and whether the display was listed disabled.
            "recovery" -> {
                if (arg == "reset") app.session.recovery.reset()
                app.log.log(app.session.recovery.summary())
            }
            // The guard that stops a session restarting itself again and again (#193): the restarts
            // counted, the mode tries, the display modes this phone did not show. restart: one restart
            // counted as the session's own (the fifth in 60 s stops the session); reset: as an unplug;
            // forget: the modes not shown are tried again; unshown: acts as a phone that does not show
            // the 3840-wide modes (#199), with a memory of its own.
            "loop" -> {
                when {
                    arg == null -> Unit
                    arg == "restart" -> app.session.diagRestart()
                    arg == "reset" -> app.session.diagClearLoop()
                    arg == "forget" -> app.session.forgetUnshownModes()
                    arg.startsWith("unshown:") && app.session.simulateUnshown(arg.substringAfter(':')) -> Unit
                    else -> app.log.log("diag: loop takes restart, reset, forget or unshown:<1200|both|gone|off>")
                }
                app.log.log("loop: ${app.session.loopDiag()}")
            }
            // "Letterbox portrait-only apps": whether Android overrides it on this phone (the setting is
            // then greyed out); "reset" forgets that, so the next session tries the setting again.
            // Settings › Display › Density (applied at the next session start).
            "density" -> arg?.toIntOrNull()?.takeIf { it in 80..640 }?.let { d ->
                app.session.updateSettings { it.copy(display = it.display.copy(density = d)) }
                app.log.log("diag: density $d dpi at the next session start")
            } ?: app.log.log("diag: density needs a dpi value from 80 to 640")
            // "Letterbox portrait-only apps": on|off sets it (next session start); alone, what Android did
            // with it on each kind of display; reset forgets that, so the next session checks again.
            "letterbox" -> {
                if (arg == "on" || arg == "off") app.session.updateSettings { it.copy(display = it.display.copy(ignoreOrientation = arg == "on")) }
                if (arg == "reset") app.session.resetLetterboxCheck()
                val (physical, work) = app.session.letterboxChecks
                app.log.log("Letterbox setting: ${app.session.settings.value.display.ignoreOrientation}; glasses display: ${physical ?: "not checked"}; " +
                    "work display: ${work ?: "not checked"}; forced value where apps run: ${app.session.letterboxForced.value ?: "none"}")
            }
            // Settings › Advanced › Glasses picture: "auto", "composed" or "mirror" sets it (live, or a
            // session restart between the glasses display and the work display), and the "Glasses
            // picture:" line that follows gives the result. With no argument, logs the path and the mirror's state.
            "picture" -> {
                if (arg in PicturePath.entries.map { it.key }) {
                    app.log.log("picture: path=$arg")
                    app.session.setPicturePath(PicturePath.of(arg))
                } else app.log.log("picture: ${app.session.pictureDiag()}")
            }
            // Which glasses layer is used: "generic" treats VITURE glasses as display-only (to try the
            // generic path on them), "auto" goes back. "displays:accept|forget" answer for an unknown display.
            // Guided setup: "reset" makes it first-run again, "show" opens it, "sim:noshizuku|off"
            // pretends Shizuku is not installed (to walk the install step), "state" logs every check.
            // Android 17 work display: "on" always runs apps on a virtual display shown by an overlay,
            // "off" never, "auto" decides from the platform. Takes effect when the session next starts
            // (a canvas change restarts it). A refusal of the glasses display (diag `home`) drops "off".
            "workdisplay" -> {
                app.session.forceWorkDisplay = when (arg) { "on" -> true; "off" -> false; else -> null }
                app.log.log("work display: ${arg ?: "auto"} (glasses host apps now: ${app.session.glassesHostApps()})")
            }
            "setup" -> when (arg) {
                "reset" -> dev.nargarnd.xrbuddy.setup.SetupModel.setWizardDone(app, false)
                "show" -> dev.nargarnd.xrbuddy.setup.SetupModel.showRequests.value++
                "sim:noshizuku" -> dev.nargarnd.xrbuddy.setup.SetupModel.simulateNoShizuku = true
                "sim:off" -> dev.nargarnd.xrbuddy.setup.SetupModel.simulateNoShizuku = false
                "state" -> with(dev.nargarnd.xrbuddy.setup.SetupModel) {
                    app.log.log(
                        "setup: done=${wizardDone(app)} shizuku installed=${shizukuInstalled(app)} shell=${app.shell.state.value::class.simpleName} " +
                            "devOptions=${developerOptionsOn(app)} wirelessDebugging=${wirelessDebuggingOn(app)} " +
                            items.joinToString(" ") { "${it.name}=${isOk(app, it)}" },
                    )
                }
                // What the "Open settings" buttons for the key service open (lands on the focused display).
                "open:keys" -> {
                    val r = runCatching { app.startActivity(dev.nargarnd.xrbuddy.setup.SetupModel.manualIntent(app, dev.nargarnd.xrbuddy.setup.SetupModel.Item.Keys)!!.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    app.log.log("setup: open:keys -> ${r.exceptionOrNull() ?: "started"}; ${dev.nargarnd.xrbuddy.setup.SetupModel.keysWhere()}")
                }
                else -> app.log.log("diag: setup needs reset|show|state|open:keys|sim:noshizuku|sim:off")
            }
            // Models rebuilt from a delta (the game model): "reset" deletes them, so the
            // next 3D Game start rebuilds; otherwise lists them.
            "depthmodels" -> {
                val dir = dev.nargarnd.xrbuddy.media.depth.DepthEngine.rebuiltDir(context)
                if (arg == "reset") dir.listFiles()?.forEach { it.delete() }
                app.log.log("depth models in ${dir.path}: " + (dir.listFiles()?.joinToString { "${it.name} (${it.length()} bytes)" }?.ifEmpty { null } ?: "none"))
            }
            // The Snapdragon NPU with Qualcomm's runtime supplied by the user. install:<path>
            // takes a file the app can read (e.g. /sdcard/Android/data/<package>/files/qnn-runtime-*.aar).
            "npu" -> {
                when {
                    arg == "on" -> app.npu.setEnabled(true)
                    arg == "off" -> app.npu.setEnabled(false)
                    arg == "download" -> app.npu.download()
                    arg == "recompile" -> app.npu.forgetCompiled()
                    // The setup's check on demand (#57): the video model (or the debug override in
                    // files/models/depth.tflite), or with :game the game model, compiled for the NPU,
                    // one inference compared with the CPU's.
                    arg == "test" || arg == "test:game" -> kotlin.concurrent.thread(name = "diag-npu-test", isDaemon = true) {
                        val profile = if (arg == "test:game") dev.nargarnd.xrbuddy.media.depth.DepthEngine.Profile.Game else dev.nargarnd.xrbuddy.media.depth.DepthEngine.Profile.Video
                        val r = runCatching { dev.nargarnd.xrbuddy.media.depth.DepthEngine.prepareNpu(context, profile, app.npu, test = true, log = app.log::log) }
                        app.log.log("NPU test: " + (r.getOrNull()?.let { "${if (it.ok) "passed" else "failed"}, ${it.detail}" } ?: "error ${r.exceptionOrNull()}"))
                    }
                    arg == "remove" -> app.npu.remove()
                    arg?.startsWith("install:") == true -> app.npu.install(java.io.File(rawArg!!.substringAfter(':')))
                    arg?.startsWith("failtest:") == true -> dev.nargarnd.xrbuddy.media.depth.DepthDebug.npuFailTest = arg.endsWith(":1")
                }
                app.log.log(app.npu.report())
            }
            // Mean battery current over N seconds (default 8), sampled every 200 ms. adb can't read the
            // GPU clock or the power supply on the reference phone; an app can read this, and with the
            // glasses on the USB-C port the phone isn't charging, so it compares whole-phone power
            // between two builds or settings.
            "power" -> {
                val secs = (arg?.toIntOrNull() ?: 8).coerceIn(1, 60)
                val battery = context.getSystemService(android.os.BatteryManager::class.java)
                kotlin.concurrent.thread(name = "diag-power", isDaemon = true) {
                    try {
                        val samples = LongArray(secs * 5) {
                            battery.getLongProperty(android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).also { Thread.sleep(200) }
                        }
                        // Long.MIN_VALUE: the phone doesn't report it. Unit (uA on most phones) and sign
                        // (discharging is negative on some, positive on others) are the vendor's.
                        if (samples.any { it == Long.MIN_VALUE }) app.log.log("power: this phone doesn't report its current")
                        else {
                            samples.sort()
                            app.log.log("power: raw CURRENT_NOW over ${secs}s mean ${samples.average().toLong()}, median ${samples[samples.size / 2]} (${samples.size} samples; uA on most phones)")
                        }
                    } catch (e: RuntimeException) {
                        app.log.log("power: could not read the current: $e")
                    }
                }
            }
            "depthperf" -> if (arg == "reset") dev.nargarnd.xrbuddy.media.depth.DepthPerf.reset()
                else app.log.log("depth perf: ${dev.nargarnd.xrbuddy.media.depth.DepthPerf.measures.value}")
            // AI 3D's depth path (#196): the status (the device report's line), or
            // badmap:<nan|inf|const|fail>[:<gpu|gpu32|cpu>] to make the model give unusable maps (fail: its runs fail, #249) on the NPU
            // and every path up to that one (gpu32 without it), from the next map; badmap:off ends it.
            "depth" -> {
                val a = arg.orEmpty().split(':')
                if (a[0] == "badmap") {
                    val kind = dev.nargarnd.xrbuddy.media.depth.DepthDebug.BadMap.Kind.entries.firstOrNull { it.name.equals(a.getOrNull(1), true) }
                    val upTo = when (a.getOrNull(2)) {
                        "gpu" -> dev.nargarnd.xrbuddy.media.depth.DepthPerf.Step.Gpu
                        null, "gpu32" -> dev.nargarnd.xrbuddy.media.depth.DepthPerf.Step.GpuFp32
                        "cpu" -> dev.nargarnd.xrbuddy.media.depth.DepthPerf.Step.Cpu
                        else -> null
                    }
                    when {
                        a.getOrNull(1) == "off" -> {
                            dev.nargarnd.xrbuddy.media.depth.DepthDebug.badMap = null
                            dev.nargarnd.xrbuddy.media.depth.DepthPerf.clearForced()
                        }
                        kind != null && upTo != null -> dev.nargarnd.xrbuddy.media.depth.DepthDebug.badMap = dev.nargarnd.xrbuddy.media.depth.DepthDebug.BadMap(kind, upTo)
                        else -> app.log.log("diag: depth:badmap takes nan, inf, const or fail, then gpu, gpu32 or cpu; or off")
                    }
                    app.log.log("depth: badmap ${dev.nargarnd.xrbuddy.media.depth.DepthDebug.badMap ?: "off"}")
                }
                app.log.log(dev.nargarnd.xrbuddy.media.depth.DepthPerf.report())
            }
            "glasses" -> when (arg) {
                "generic" -> app.glassesStore.setForceGeneric(true)
                "auto" -> app.glassesStore.setForceGeneric(false)
                // Which link drives VITURE glasses at the next connect: VITURE's SDK or XR Buddy's own protocol.
                "link:hid", "link:sdk", "link:auto" -> app.viture?.let { v ->
                    v.linkPreference = arg.substringAfter(':')
                    app.log.log("glasses link preference: ${v.linkPreference} (now ${v.link.kind}); reconnecting")
                    v.reconnect()
                }
                else -> app.log.log("diag: glasses needs generic|auto|link:hid|link:sdk|link:auto")
            }
            // XREAL One series (#210). With adb reverse, tools/xreal-sim is at 127.0.0.1.
            "xreal" -> {
                val x = app.glasses.xreal
                val op = arg?.substringBefore(':')
                val value = arg.orEmpty().substringAfter(':', "")
                val n = value.toIntOrNull()
                val state = x.state.value
                val metres = state.oneSDisplay.distanceMetres
                when {
                    arg == null -> x.report().ifEmpty { listOf("none seen yet") }.forEach { app.log.log("xreal: $it") }
                    arg == "sim:off" -> if (x.isSimulated) x.simulate(null)
                    op == "sim" && value.substringBefore(':') == "replug" ->
                        x.simulateReplug((value.substringAfter(':', "").toLongOrNull() ?: 2_000L).coerceIn(1L, 60_000L))
                    op == "sim" && (app.glasses.viture.usbPresent.value || x.usbPresent.value && !x.isSimulated) ->
                        app.log.log("diag: unplug the glasses before starting the simulator")
                    (op == "sim" || op == "3d") && x.imuInUse -> app.log.log("diag: XREAL head tracking is in use")
                    op == "sim" -> {
                        val oneS = value.substringBefore(':') == "1s"
                        val host = if (oneS) value.substringAfter(':', "") else value
                        x.simulate(host.ifEmpty { "127.0.0.1" }, oneS = oneS)
                    }
                    app.glasses.active.value !== x -> app.log.log("diag: XREAL controls unavailable")
                    op == "bright" && n != null && n in 0..8 -> x.setBrightness(n)
                    op == "tint" && n != null && n in 0..8 -> x.setFilmSteps(n)
                    op == "3d" && (n == 0 || n == 1) -> x.setCanvas(if (n == 1) Canvas.Sbs3D else Canvas.Standard)
                    !x.isOneS -> app.log.log("diag: xreal takes sim, bright:<0..8>, tint:<0..8> or 3d:<0|1>")
                    arg == "bright1s" -> x.refreshBrightness()
                    op == "bright1s" && n != null && n in 0..OneSBrightness.MAX_INDEX ->
                        x.applyBatch(GlassesController.Batch(brightness1s = n))
                    x.imuInUse -> app.log.log("diag: stop head tracking before changing the 1S display")
                    state.oneSSpatial.pending || state.oneSDisplay.pending -> app.log.log("diag: wait for the 1S readback")
                    state.oneSSpatial.mode == null -> app.log.log("diag: read 1S settings with xreal:bright1s first")
                    arg == "mode:anchor" -> x.setOneSMode(OneSMode.Anchor)
                    arg == "mode:follow" -> x.setOneSMode(OneSMode.Follow)
                    op == "stabilizer" && (n == 0 || n == 1) -> x.setOneSStabilizer(n == 1)
                    op == "size" && n != null && n in OneSDisplay.Field.Size.stops && metres != null ->
                        x.setOneSScreenSize(n, metres)
                    op == "distance" && n != null && n in OneSDisplay.Field.Distance.stops -> x.setOneSScreenDistance(n)
                    arg == "recenter" -> x.recenterOneS()
                    else -> app.log.log("diag: check the 1S command and settings in SDK-VERIFICATION.md")
                }
            }
            "displays" -> when (arg) {
                "accept" -> app.displays.unknown.value?.let { app.glassesStore.accept(it.key) } ?: app.log.log("diag: no unknown display")
                "reject" -> app.displays.unknown.value?.let { app.glassesStore.reject(it.key) } ?: app.log.log("diag: no unknown display")
                "forget" -> app.glassesStore.forgetAll()
                else -> app.log.log("diag: displays needs accept|reject|forget")
            }
            "state" -> app.log.log("session state = ${app.session.state.value}; display mode = ${app.session.displayMode().name}; glasses = ${if (app.viture != null) "viture" else if (app.glasses.active.value === app.glasses.xreal) "xreal" else "display-only"}; glasses phase = ${app.glasses.state.value.phase}; control = ${app.glasses.controlUnavailable ?: "ok"}; link releaseWhenIdle = ${app.glasses.releaseWhenIdle}; 3D SBS left by an unplug = ${app.session.sbsLeft ?: "no"}")
            "start" -> app.session.requestStart()
            // The main screen's "On the glasses" line and its button (#145).
            "card" -> app.log.log("Card: " + (dev.nargarnd.xrbuddy.ui.onGlassesNow(app)?.let { "on the glasses: ${it.line}; button: ${it.button}" } ?: "no session"))
            // Settings › Session › Start when the glasses connect, for tests that switch the canvas without a session.
            "autostart" -> app.session.updateSettings { it.copy(autoStart = arg != "off") }
            // As the trackpad's Home button: Glasses Home to the front, then where it is (#197). "where"
            // only says where it is; "simulate-refused" makes the next Glasses Home act as if Android
            // opened it on the phone's display (a session start or restart makes one); "clear" forgets
            // a recorded refusal, as Settings › Advanced › Glasses picture does.
            "home" -> when (arg) {
                null, "where" -> {
                    if (arg == null) app.session.goHome()
                    val shell = app.shell.service
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        kotlin.concurrent.thread(name = "diag-home", isDaemon = true) {
                            val tasks = try {
                                shell?.let { s -> TaskLister.displaysOfActivity(s, app.packageName, dev.nargarnd.xrbuddy.home.GlassesHomeActivity::class.java.name) }
                            } catch (e: android.os.RemoteException) {
                                app.log.log("home: the tasks could not be listed: $e")
                                null
                            }
                            app.log.log(app.session.homeDiag(tasks))
                        }
                    }, if (arg == null) 1_000L else 0L)
                }
                "simulate-refused" -> app.session.simulateHomeRefusal()
                "clear" -> { app.session.forgetHomeRefusal(); app.log.log("home: refusal ${app.session.homeRefusal.value?.where ?: "none"}") }
                else -> app.log.log("diag: home needs nothing, where, simulate-refused or clear")
            }
            // How often the running apps were listed (`am stack list`), and what it cost: #8.
            "tasks" -> {
                val n = TaskLister.calls.get()
                app.log.log("tasks: $n am stack list calls since start, ${if (n > 0) TaskLister.totalMs.get() / n else 0} ms each on average")
            }
            // As a tap in Glasses Home: launch:<package/class> on the session's apps display (case kept).
            "launch" -> {
                val component = rawArg?.let { android.content.ComponentName.unflattenFromString(it) }
                val active = app.session.state.value as? SessionManager.State.Active
                val shell = app.shell.service
                if (component == null || active == null || shell == null) app.log.log("diag: launch needs <package/class>, an active session and the shell")
                else kotlin.concurrent.thread(name = "diag-launch") {
                    val id = app.session.appsDisplayId(active)
                    app.log.log("Launch ${component.flattenToShortString()} on $id: ${AppLauncher.summary(app.session.launcher.launch(shell, component, id))}")
                }
            }
            // The app's garbage so far, from ART's own counters: diff two reports for a rate.
            "gc" -> app.log.log("gc: " + listOf("gc-count", "gc-time", "bytes-allocated", "bytes-freed")
                .joinToString(", ") { "$it=${android.os.Debug.getRuntimeStat("art.gc.$it")}" })
            // The 3D views' shader programs: the last build of each set; fail:<plain|depth|hud|off> breaks one from the next view on.
            "shaders" -> {
                val sets = dev.nargarnd.xrbuddy.media.ShaderSets
                if (arg != null && arg.startsWith("fail:")) sets.failing = dev.nargarnd.xrbuddy.media.ShaderSet.entries.firstOrNull { it.name.equals(arg.substringAfter(':'), ignoreCase = true) }
                app.log.log("shaders: ${sets.report()}; made to fail: ${sets.failing?.label ?: "none"}")
            }
            // As the Stop button: it drops this build's hold on the glasses too.
            "stop" -> app.session.requestStop()
            // Glasses sound: their outputs, Android's preferred one for media, what plays where.
            "audio" -> kotlin.concurrent.thread(name = "diag-audio") { app.log.log("audio: ${app.session.audio.report()}") }
            // The release build installed next to this one: whether it or this build holds the glasses.
            "sibling" -> kotlin.concurrent.thread(name = "diag-sibling") { app.log.log("sibling: ${app.session.siblingReport()}") }
            // Burn-in protection (#235): the state; the wear sensor played; other times; a pause that ends by itself.
            "oled" -> {
                val value = arg?.substringAfter(':', "").orEmpty()
                val p = app.session.protection
                when (arg?.substringBefore(':')) {
                    null, "" -> {}
                    "worn" -> p.simulateWear(when (value) { "1" -> dev.nargarnd.xrbuddy.session.RestRules.Wear.On; "0" -> dev.nargarnd.xrbuddy.session.RestRules.Wear.Off; else -> null })
                    "idle" -> p.simulateAfter(value.toLongOrNull()?.let { it.coerceIn(1, 3600) * 1000 })
                    "nosession" -> app.session.idleLinkForTest = value != "0"
                    "shift" -> p.simulateShift(value.toLongOrNull())
                    "pause" -> p.pause((value.toLongOrNull() ?: 10L).coerceIn(0, 60) * 60_000)
                    else -> app.log.log("diag: oled takes worn:<0|1|auto> | idle:<seconds|auto> | shift:<step|auto> | nosession:<0|1> | pause[:<minutes, 60 at most>]")
                }
                app.log.log("oled: ${p.summary()}")
            }
            "wear" -> app.log.log("wear status (cached) = ${app.glasses.state.value.wearStatus}")
            else -> app.log.log("diag: unknown check '$check'")
        }
    }

    /**
     * The space's pointer driven over adb: move:<x>,<y> and click:<x>,<y> (view pixels),
     * drag:<x>,<y>:<x>,<y> (a long press at the first point, moved to the second in steps, let go),
     * scroll:<ticks>, key:<code>, type:<text>.
     */
    private fun spacePointer(app: XrBuddyApp, op: String, value: String?, rawArg: String?) {
        val p = app.session.space.pointer ?: run { app.log.log("space:$op: XR Space is not open"); return }
        fun point(s: String?): Pair<Float, Float>? = s?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
        when (op) {
            "move" -> point(value)?.let { (x, y) -> p.moveTo(x, y); app.log.log("space:move: ${p.hit()}") } ?: app.log.log("diag: space:move needs <x>,<y>")
            // click:newest brings the newest window to where the head looks and clicks its centre (the smoke test).
            "click" -> if (value == "newest" || value == "focused") {
                val w = app.session.space.windows
                val id = (if (value == "newest") w.newest() else w.focused())?.also { w.bringHere(it) }
                val at = id?.let { n -> p.where().firstOrNull { it.startsWith("w$n ") } }?.substringAfter(' ')?.let { point(it) }
                if (at == null) app.log.log("space:click: no window in view") else { p.moveTo(at.first, at.second); p.click() }
            } else point(value)?.let { (x, y) -> p.moveTo(x, y); p.click() } ?: app.log.log("diag: space:click needs <x>,<y>|newest")
            "drag" -> {
                val ends = value.orEmpty().split(':').map { point(it) }
                val a = ends.getOrNull(0); val b = ends.getOrNull(1)
                if (a == null || b == null) { app.log.log("diag: space:drag needs <x>,<y>:<x>,<y>"); return }
                p.moveTo(a.first, a.second)
                p.dragStart()
                val h = android.os.Handler(android.os.Looper.getMainLooper())
                val steps = 20
                for (i in 1..steps) h.postDelayed({
                    p.moveTo(a.first + (b.first - a.first) * i / steps, a.second + (b.second - a.second) * i / steps)
                    if (i == steps) { p.dragEnd(); app.log.log("space:drag: done at ${b.first},${b.second}") }
                }, i * 30L)
            }
            "scroll" -> p.scroll(value?.toFloatOrNull() ?: 1f, 0f)
            // resize:<x>,<y>:<ticks>: holds the window there and scrolls with two fingers.
            "resize" -> {
                val parts = value.orEmpty().split(':')
                val a = point(parts.getOrNull(0)); val ticks = parts.getOrNull(1)?.toFloatOrNull()
                if (a == null || ticks == null) { app.log.log("diag: space:resize needs <x>,<y>:<ticks>"); return }
                p.moveTo(a.first, a.second); p.dragStart(); p.scroll(ticks, 0f); p.dragEnd()
            }
            "key" -> value?.toIntOrNull()?.let { p.key(it) } ?: app.log.log("diag: space:key needs a key code")
            // The text keeps its case: the raw argument.
            "type" -> p.typeText(rawArg.orEmpty().substringAfter(':'))
        }
    }

    companion object {
        const val ACTION = "dev.nargarnd.xrbuddy.DIAG"

        /**
         * `space:open`'s app and how it comes in when it runs already: `<package[/activity]>[:ask|move|fresh]`,
         * asked when nothing is said (as from the dock).
         */
        fun openTarget(arg: String): Pair<String, SpaceWindows.Arrival> {
            val arrival = when (arg.substringAfterLast(':', "")) {
                "ask" -> SpaceWindows.Arrival.Ask
                "move" -> SpaceWindows.Arrival.Move
                "fresh" -> SpaceWindows.Arrival.Fresh
                else -> return arg to SpaceWindows.Arrival.Ask
            }
            return arg.substringBeforeLast(':') to arrival
        }
    }
}
