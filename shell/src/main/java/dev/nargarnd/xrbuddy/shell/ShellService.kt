package dev.nargarnd.xrbuddy.shell

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceControl
import androidx.annotation.Keep
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService. Instantiated by the Shizuku server in a fresh process running as the
 * shell uid, with this app's APK on the classpath. Everything privileged lives here.
 *
 * Shizuku requires a public no-arg constructor or a (Context) constructor.
 */
@Keep
// Hidden APIs work in this class: it runs in its own process, where init() lifts Android's limits.
@SuppressLint("PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi")
class ShellService : IShellService.Stub {

    /** Context from Shizuku, when it passed one; needed for DisplayManager. */
    private var context: Context? = null

    @Keep
    constructor() : super() {
        init()
    }

    @Keep
    constructor(context: Context) : super() {
        this.context = context
        init()
    }

    private fun init() {
        // Exempt every hidden API for this process; reflection below relies on it.
        HiddenApiBypass.addHiddenApiExemptions("")
        Log.i(TAG, "ShellService started, uid=${Process.myUid()} pid=${Process.myPid()}")
    }

    override fun destroy() {
        Log.i(TAG, "destroy()")
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    // ------------------------------------------------------------------ shell

    /**
     * Runs [command] under toybox `timeout`, so a command that never exits (logcat, top, a stuck
     * `am`) is killed instead of blocking this binder thread forever while stdout is drained.
     */
    override fun exec(command: String): String {
        return try {
            val proc = ProcessBuilder("timeout", "-k", "5", EXEC_TIMEOUT_S.toString(), "sh", "-c", command)
                .redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
            if (!proc.waitFor(EXEC_TIMEOUT_S + 10, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                out + "\n[timeout]"
            } else if (proc.exitValue() == 124) {
                out.trimEnd() + "\n[timeout after ${EXEC_TIMEOUT_S}s]"
            } else {
                out.trimEnd()
            }
        } catch (t: Throwable) {
            "[exec failed: $t]"
        }
    }

    // ------------------------------------------------------------------ probe

    override fun probe(): String = buildString {
        appendLine("uid=${Process.myUid()} sdk=${Build.VERSION.SDK_INT}")
        appendLine("InputManagerGlobal: ${runCatching { inputManagerGlobal(); "ok" }.getOrElse { "FAIL $it" }}")
        appendLine("InputEvent.setDisplayId: ${runCatching {
            val ev = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
            setDisplayId(ev, 2)
            "ok (displayId=${HiddenApiBypass.invoke(InputEvent::class.java, ev, "getDisplayId")})"
        }.getOrElse { "FAIL $it" }}")
        appendLine("DisplayControl: ${runCatching { displayControlClass(); "ok" }.getOrElse { "FAIL $it" }}")
        appendLine("physical ids: ${runCatching { physicalDisplayIds().joinToString() }.getOrElse { "FAIL $it" }}")
        appendLine("internal id: ${runCatching { internalPhysicalDisplayId().toString() }.getOrElse { "FAIL $it" }}")
        appendLine("SurfaceControl.setDisplayPowerMode: ${runCatching {
            HiddenApiBypass.getDeclaredMethod(SurfaceControl::class.java, "setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType); "ok"
        }.getOrElse { "FAIL $it" }}")
        appendLine("SurfaceControl.setDisplayBrightness: ${runCatching {
            HiddenApiBypass.getDeclaredMethod(SurfaceControl::class.java, "setDisplayBrightness", IBinder::class.java, Float::class.javaPrimitiveType); "ok"
        }.getOrElse { "FAIL $it" }}")
    }

    // ------------------------------------------------------------------ input

    private var inputManagerGlobalInstance: Any? = null

    private fun inputManagerGlobal(): Any {
        inputManagerGlobalInstance?.let { return it }
        val cls = Class.forName("android.hardware.input.InputManagerGlobal")
        val inst = HiddenApiBypass.invoke(cls, null, "getInstance")
        inputManagerGlobalInstance = inst
        return inst
    }

    // Hidden methods called for every injected event, resolved once: HiddenApiBypass.invoke looks a
    // method up by name, scanning the class's methods, on every call. The process is exempt from
    // hidden-API checks (init), so plain reflection reaches them; should a lookup fail, the by-name
    // call is used as before.
    private val injectInputEvent: Method? by lazy {
        runCatching { inputManagerGlobal().javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType) }
            .onFailure { Log.w(TAG, "injectInputEvent lookup failed; using HiddenApiBypass", it) }.getOrNull()
    }
    private val setDisplayIdMethod: Method? by lazy {
        runCatching { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }.getOrNull()
    }
    private val setActionButtonMethod: Method? by lazy {
        runCatching { MotionEvent::class.java.getMethod("setActionButton", Int::class.javaPrimitiveType) }.getOrNull()
    }

    private fun inject(event: InputEvent): Boolean {
        val img = inputManagerGlobal()
        // INJECT_INPUT_EVENT_MODE_ASYNC = 0
        return (injectInputEvent?.invoke(img, event, 0) ?: HiddenApiBypass.invoke(img.javaClass, img, "injectInputEvent", event, 0)) as Boolean
    }

    private fun setDisplayId(event: InputEvent, displayId: Int) {
        // Both are void: invoke() returns null, so no elvis here.
        val m = setDisplayIdMethod
        if (m != null) m.invoke(event, displayId) else HiddenApiBypass.invoke(InputEvent::class.java, event, "setDisplayId", displayId)
    }

    private fun mouseEvent(
        displayId: Int, action: Int, x: Float, y: Float, buttonState: Int,
        vscroll: Float, hscroll: Float, downTime: Long, eventTime: Long, actionButton: Int = 0
    ): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = if (buttonState != 0) 1f else 0f
            size = 1f
            if (vscroll != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, vscroll)
            if (hscroll != 0f) setAxisValue(MotionEvent.AXIS_HSCROLL, hscroll)
        })
        val ev = MotionEvent.obtain(
            downTime, eventTime, action, 1, props, coords,
            0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
        setDisplayId(ev, displayId)
        if (actionButton != 0) {
            val m = setActionButtonMethod
            if (m != null) m.invoke(ev, actionButton) else HiddenApiBypass.invoke(MotionEvent::class.java, ev, "setActionButton", actionButton)
        }
        return ev
    }

    override fun injectMouse(
        displayId: Int, action: Int, x: Float, y: Float, buttonState: Int,
        vscroll: Float, hscroll: Float, downTime: Long
    ): Boolean {
        return try {
            val now = SystemClock.uptimeMillis()
            val down = if (downTime > 0) downTime else now
            val actionButton = when (action) {
                MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE ->
                    if (buttonState != 0) buttonState else MotionEvent.BUTTON_PRIMARY
                else -> 0
            }
            val ev = mouseEvent(displayId, action, x, y, buttonState, vscroll, hscroll, down, now, actionButton)
            val ok = inject(ev)
            ev.recycle()
            ok
        } catch (t: Throwable) {
            Log.e(TAG, "injectMouse failed", t)
            false
        }
    }

    override fun injectClick(displayId: Int, x: Float, y: Float, button: Int): Boolean {
        val btn = if (button != 0) button else MotionEvent.BUTTON_PRIMARY
        val down = SystemClock.uptimeMillis()
        var ok = injectMouse(displayId, MotionEvent.ACTION_DOWN, x, y, btn, 0f, 0f, down)
        ok = injectMouse(displayId, MotionEvent.ACTION_BUTTON_PRESS, x, y, btn, 0f, 0f, down) && ok
        ok = injectMouse(displayId, MotionEvent.ACTION_BUTTON_RELEASE, x, y, 0, 0f, 0f, down) && ok
        ok = injectMouse(displayId, MotionEvent.ACTION_UP, x, y, 0, 0f, 0f, down) && ok
        return ok
    }

    override fun injectKey(displayId: Int, keyCode: Int): Boolean {
        return try {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(
                now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
            )
            setDisplayId(down, displayId)
            val up = KeyEvent(
                now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
            )
            setDisplayId(up, displayId)
            inject(down) && inject(up)
        } catch (t: Throwable) {
            Log.e(TAG, "injectKey failed", t)
            false
        }
    }

    override fun injectKeyAction(displayId: Int, action: Int, keyCode: Int, metaState: Int, source: Int, repeat: Int): Boolean {
        return try {
            val now = SystemClock.uptimeMillis()
            val ev = KeyEvent(now, now, action, keyCode, repeat, metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                if (source != 0) source else InputDevice.SOURCE_GAMEPAD)
            setDisplayId(ev, displayId)
            inject(ev)
        } catch (t: Throwable) {
            Log.e(TAG, "injectKeyAction failed", t)
            false
        }
    }

    // ------------------------------------------------------------------ display power

    private var displayControl: Class<*>? = null

    /**
     * com.android.server.display.DisplayControl lives in services.jar (API 34+). Load it the way
     * scrcpy and Extinguish do: a class loader over services.jar plus the android_servers JNI lib.
     */
    private fun displayControlClass(): Class<*> {
        displayControl?.let { return it }
        val factory = Class.forName("com.android.internal.os.ClassLoaderFactory")
        val create = factory.getDeclaredMethod(
            "createClassLoader",
            String::class.java, String::class.java, String::class.java, ClassLoader::class.java,
            Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java
        )
        val loader = create.invoke(
            null, "/system/framework/services.jar", null, null,
            ClassLoader.getSystemClassLoader(), 0, true, null
        ) as ClassLoader
        val cls = loader.loadClass("com.android.server.display.DisplayControl")
        val load = Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java)
        load.isAccessible = true
        load.invoke(Runtime.getRuntime(), cls, "android_servers")
        displayControl = cls
        return cls
    }

    private fun physicalDisplayIds(): LongArray =
        displayControlClass().getMethod("getPhysicalDisplayIds").invoke(null) as LongArray

    private fun physicalDisplayToken(id: Long): IBinder =
        displayControlClass().getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
            .invoke(null, id) as IBinder

    /**
     * The phone panel's physical id. A foldable (Honor Magic V3) has two internal panels and shows
     * Android's default display on the one in use, which changes on fold: so the panel is looked up
     * on every call, as the one behind display 0, and only falls back to the first Internal
     * SurfaceFlinger display (one-panel phones, or when the lookup fails).
     */
    private fun internalPhysicalDisplayId(): Long =
        activePanelPhysicalId() ?: fallbackInternalId ?: findInternalPhysicalDisplayId().also { fallbackInternalId = it }

    private var fallbackInternalId: Long? = null

    /** The panel that was powered off, so power-on reaches the same one even after a fold. */
    @Volatile private var poweredOffPanel: Long? = null

    /** Physical id of the panel behind logical display 0, through DisplayManagerGlobal; null if it can't tell. */
    private fun activePanelPhysicalId(): Long? = runCatching {
        val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val dmg = dmgClass.getMethod("getInstance").invoke(null)
        val info = HiddenApiBypass.invoke(dmgClass, dmg, "getDisplayInfo", 0) ?: return null
        val address = info.javaClass.getField("address").get(info) ?: return null
        if (address.javaClass.simpleName != "Physical") return null
        HiddenApiBypass.invoke(address.javaClass, address, "getPhysicalDisplayId") as Long
    }.onFailure { Log.w(TAG, "active panel lookup failed, using the first internal display", it) }.getOrNull()

    /** Internal panel = the SurfaceFlinger display whose connectionType is Internal. */
    private fun findInternalPhysicalDisplayId(): Long {
        val dump = exec("dumpsys SurfaceFlinger --displays")
        val re = Regex("""Display (\d+)[\s\S]*?connectionType=(\w+)""")
        val internal = re.findAll(dump).firstOrNull { it.groupValues[2].equals("Internal", true) }
        if (internal != null) return internal.groupValues[1].toLong()
        return physicalDisplayIds().first()
    }

    override fun setInternalDisplayPower(on: Boolean): Boolean {
        return try {
            val id = if (on) poweredOffPanel ?: internalPhysicalDisplayId() else internalPhysicalDisplayId()
            val token = physicalDisplayToken(id)
            val mode = if (on) POWER_MODE_NORMAL else POWER_MODE_OFF
            HiddenApiBypass.invoke(SurfaceControl::class.java, null, "setDisplayPowerMode", token, mode)
            poweredOffPanel = if (on) null else id
            Log.i(TAG, "setDisplayPowerMode($mode) ok on panel $id")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "setInternalDisplayPower failed", t)
            false
        }
    }

    override fun setInternalDisplayBrightness(brightness: Float): Boolean {
        return try {
            val token = physicalDisplayToken(internalPhysicalDisplayId())
            val r = HiddenApiBypass.invoke(SurfaceControl::class.java, null, "setDisplayBrightness", token, brightness)
            (r as? Boolean) ?: true
        } catch (t: Throwable) {
            Log.e(TAG, "setInternalDisplayBrightness failed", t)
            false
        }
    }

    // ------------------------------------------------------------------ virtual displays

    private val virtualDisplays = mutableMapOf<Int, VirtualDisplay>()

    /**
     * A DisplayManager whose calls are made in the name of the shell package. DisplayManagerService
     * checks that the package passed with createVirtualDisplay belongs to the calling uid, and ours
     * (this APK's) does not belong to uid 2000; "com.android.shell" does, and with it come shell's
     * ADD_TRUSTED_DISPLAY / CAPTURE_VIDEO_OUTPUT, which let the display host any app.
     */
    private val shellDisplayManager: DisplayManager by lazy {
        val base = context ?: error("Shizuku gave no Context")
        val asShell = object : ContextWrapper(base) {
            override fun getPackageName() = "com.android.shell"
            override fun getOpPackageName() = "com.android.shell"
        }
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java).newInstance(asShell)
    }

    override fun createVirtualDisplay(name: String, width: Int, height: Int, densityDpi: Int, flags: Int, surface: Surface): Int {
        return try {
            val vd = shellDisplayManager.createVirtualDisplay(name, width, height, densityDpi, surface, flags)
                ?: return -1
            val id = vd.display.displayId
            synchronized(virtualDisplays) { virtualDisplays[id] = vd }
            Log.i(TAG, "virtual display $id '$name' ${width}x$height@$densityDpi flags=0x${Integer.toHexString(flags)}")
            id
        } catch (t: Throwable) {
            Log.e(TAG, "createVirtualDisplay failed", t)
            -1
        }
    }

    override fun createVirtualDisplayAt(name: String, width: Int, height: Int, densityDpi: Int, flags: Int, surface: Surface, refreshRate: Float): Int {
        return try {
            val config = android.hardware.display.VirtualDisplayConfig.Builder(name, width, height, densityDpi)
                .setFlags(flags).setSurface(surface).setRequestedRefreshRate(refreshRate).build()
            val vd = shellDisplayManager.createVirtualDisplay(config, null, null) ?: return -1
            val id = vd.display.displayId
            synchronized(virtualDisplays) { virtualDisplays[id] = vd }
            Log.i(TAG, "virtual display $id '$name' ${width}x$height@$densityDpi ${refreshRate}Hz flags=0x${Integer.toHexString(flags)}")
            id
        } catch (t: Throwable) {
            Log.e(TAG, "createVirtualDisplayAt failed", t)
            -1
        }
    }

    // The work display's windows, cloned, for the overlay to show on the glasses without composing
    // the virtual display first. Sent back with PARCELABLE_WRITE_RETURN_VALUE, which releases this
    // side's reference; the app's holds the layer.
    // The window manager is asked through its binder: WindowManagerGlobal's getter throws on its first
    // call in a process that is not an app on Android 17 (ApplicationSharedMemory not initialized).
    // A virtual display created a moment ago may not be known to the window manager yet, so a refusal
    // is retried for up to MIRROR_WAIT_MS.
    override fun mirrorDisplay(displayId: Int): SurfaceControl? = try {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "window")
        val wm = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
        val mirror = wm.javaClass.getMethod("mirrorDisplay", Int::class.javaPrimitiveType, SurfaceControl::class.java)
        val deadline = android.os.SystemClock.uptimeMillis() + MIRROR_WAIT_MS
        var tries = 0
        var result: SurfaceControl? = null
        while (result == null) {
            tries++
            val out = SurfaceControl::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            if (mirror.invoke(wm, displayId, out) as Boolean && out.isValid) result = out
            else if (android.os.SystemClock.uptimeMillis() >= deadline) break
            else Thread.sleep(MIRROR_RETRY_MS)
        }
        if (result != null) Log.i(TAG, "mirror of display $displayId" + if (tries > 1) " (try $tries)" else "")
        else Log.w(TAG, "mirrorDisplay($displayId) refused ($tries tries)")
        result
    } catch (t: Throwable) {
        Log.e(TAG, "mirrorDisplay failed", t)
        null
    }

    override fun grantUsbPermission(deviceName: String, packageName: String): String = try {
        val base = context ?: error("Shizuku gave no Context")
        val usb = base.getSystemService(android.hardware.usb.UsbManager::class.java)
        // Shizuku runs this process as a system thread, where UsbDevice refuses (checkArgument, Android 17)
        // the system's serial reader proxy when it is unparcelled; read the list as an app would.
        val device = asAppThread { usb.deviceList[deviceName] } ?: error("no USB device $deviceName")
        android.hardware.usb.UsbManager::class.java
            .getMethod("grantPermission", android.hardware.usb.UsbDevice::class.java, String::class.java)
            .invoke(usb, device, packageName)
        Log.i(TAG, "USB permission for $deviceName granted to $packageName")
        "ok"
    } catch (t: Throwable) {
        val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        Log.w(TAG, "grantUsbPermission($deviceName, $packageName) failed", cause)
        "failed: ${cause.javaClass.simpleName}: ${cause.message}"
    }

    /**
     * Runs [block] with ActivityThread.isSystem() false; one at a time, the flag restored after.
     * `mSystemThread` belongs to the whole process, not to this thread: while [block] runs, every other
     * binder thread of this service (a createVirtualDisplay, an exec) also sees isSystem() false.
     * [SYSTEM_FLAG_LOCK] only keeps two of these blocks apart, so keep [block] short (a few ms).
     * A later Android may drop the private field: the caller's catch then answers
     * `failed: NoSuchFieldException`, and the app falls back to the system dialog.
     */
    private fun <T> asAppThread(block: () -> T): T = synchronized(SYSTEM_FLAG_LOCK) {
        val cls = Class.forName("android.app.ActivityThread")
        val thread = cls.getMethod("currentActivityThread").invoke(null) ?: return block()
        val flag = cls.getDeclaredField("mSystemThread").apply { isAccessible = true }
        val was = flag.getBoolean(thread)
        flag.setBoolean(thread, false)
        try { block() } finally { flag.setBoolean(thread, was) }
    }

    override fun releaseVirtualDisplay(displayId: Int) {
        // The display leaves the map first, so that no wake lock can be taken for it from here on
        // ([keepDisplayAwake] takes one only for a display in the map); then its lock, then itself.
        val vd = synchronized(virtualDisplays) { virtualDisplays.remove(displayId) }
        keepDisplayAwake(displayId, false)
        vd?.release()
    }

    /** A display this service created, or null (logged): the calls below act on no other. */
    private fun owned(displayId: Int, what: String): VirtualDisplay? =
        synchronized(virtualDisplays) { virtualDisplays[displayId] } ?: null.also { Log.w(TAG, "$what: display $displayId is not this service's") }

    /** A system service's binder interface, as in [mirrorDisplay]: its manager class may not work in this process. */
    private fun systemInterface(service: String, stub: String): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, service)
        return Class.forName("$stub\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
    }

    override fun resizeVirtualDisplay(displayId: Int, width: Int, height: Int, densityDpi: Int): Boolean = try {
        val vd = owned(displayId, "resizeVirtualDisplay")
        vd?.resize(width, height, densityDpi)
        if (vd != null) Log.i(TAG, "virtual display $displayId resized to ${width}x$height@$densityDpi")
        vd != null
    } catch (t: Throwable) {
        Log.e(TAG, "resizeVirtualDisplay($displayId) failed", t)
        false
    }

    // Only for a display of this service's, as the calls around it: the window manager keeps the
    // policy in the display's settings, and a wrong id would hide the keyboard of the phone's own screen.
    override fun setDisplayImePolicy(displayId: Int, policy: Int): Boolean = try {
        val vd = owned(displayId, "setDisplayImePolicy")
        if (vd != null) {
            val wm = systemInterface("window", "android.view.IWindowManager")
            wm.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(wm, displayId, policy)
        }
        vd != null
    } catch (t: Throwable) {
        Log.e(TAG, "setDisplayImePolicy($displayId, $policy) failed", (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t)
        false
    }

    override fun setVirtualDisplaySurface(displayId: Int, surface: Surface?): Boolean = try {
        val vd = owned(displayId, "setVirtualDisplaySurface")
        vd?.surface = surface
        vd != null
    } catch (t: Throwable) {
        Log.e(TAG, "setVirtualDisplaySurface($displayId) failed", t)
        false
    }

    // The second parameter was a boolean when the call came (Android 15) and is a Display state since.
    // The system answers false when the display is already in that state, so its answer is not ours:
    // true here means the request was made, for a display of this service's (a wrong id would
    // power the phone's own panel off).
    override fun requestDisplayPower(displayId: Int, on: Boolean): Boolean = try {
        val vd = owned(displayId, "requestDisplayPower")
        if (vd != null) {
            val dm = systemInterface("display", "android.hardware.display.IDisplayManager")
            val call = dm.javaClass.methods.firstOrNull { it.name == "requestDisplayPower" && it.parameterTypes.size == 2 }
                ?: error("no IDisplayManager.requestDisplayPower on this Android")
            val state: Any = if (call.parameterTypes[1] == Boolean::class.javaPrimitiveType) on
                else if (on) android.view.Display.STATE_ON else android.view.Display.STATE_OFF
            Log.i(TAG, "display $displayId power ${if (on) "on" else "off"}: the system answered ${call.invoke(dm, displayId, state)}")
        }
        vd != null
    } catch (t: Throwable) {
        Log.e(TAG, "requestDisplayPower($displayId, $on) failed", (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t)
        false
    }

    /** The wake lock tokens of [keepDisplayAwake], by display. They die with this process. */
    private val displayWakeLocks = mutableMapOf<Int, android.os.IBinder>()

    // Asked of the power service itself, in the name of the shell package (as the display manager
    // above): a PowerManager made here would name this APK's package, which is not uid 2000's.
    // acquireWakeLock's parameters are filled by type and order, which have held since Android 13:
    // (lock, flags, tag, packageName, workSource, historyTag, displayId, callback).
    override fun keepDisplayAwake(displayId: Int, on: Boolean): Boolean = try {
        val pm = systemInterface("power", "android.os.IPowerManager")
        synchronized(displayWakeLocks) {
            val held = displayWakeLocks[displayId]
            // Only for a display of this service's: nothing else would ever release the lock.
            if (on && owned(displayId, "keepDisplayAwake") == null) return false
            if (on && held == null) {
                val token = android.os.Binder()
                // The one with eight parameters, should a phone maker have added another of the name.
                val acquire = pm.javaClass.methods.filter { it.name == "acquireWakeLock" }.let { all -> all.firstOrNull { it.parameterTypes.size == 8 } ?: all.first() }
                var ints = 0
                var strings = 0
                val args = acquire.parameterTypes.map { type ->
                    when (type) {
                        android.os.IBinder::class.java -> token
                        Int::class.javaPrimitiveType -> if (ints++ == 0) SCREEN_BRIGHT_WAKE_LOCK else displayId
                        String::class.java -> when (strings++) { 0 -> "xrbuddy:vd:$displayId"; 1 -> "com.android.shell"; else -> null }
                        else -> null
                    }
                }
                check(ints == 2) { "acquireWakeLock takes no display id on this Android" }
                acquire.invoke(pm, *args.toTypedArray())
                displayWakeLocks[displayId] = token
            } else if (!on && held != null) {
                pm.javaClass.getMethod("releaseWakeLock", android.os.IBinder::class.java, Int::class.javaPrimitiveType).invoke(pm, held, 0)
                displayWakeLocks.remove(displayId) // after the call: a release that failed can be tried again
            }
        }
        true
    } catch (t: Throwable) {
        Log.e(TAG, "keepDisplayAwake($displayId, $on) failed", (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t)
        false
    }

    // ------------------------------------------------------------------ audio routing

    /**
     * Android's preferred device per audio strategy (system API, MODIFY_AUDIO_ROUTING, which shell
     * holds). Glasses with both USB audio and DisplayPort audio get media on the one that connected
     * last; on some phones their USB audio crackles, so the app asks for the other.
     */
    private val audioManager: android.media.AudioManager by lazy {
        val base = context ?: error("Shizuku gave no Context")
        base.getSystemService(android.media.AudioManager::class.java)
    }

    /** The product strategy that plays USAGE_MEDIA. */
    private fun mediaStrategy(): Any {
        val strategies = HiddenApiBypass.invoke(android.media.AudioManager::class.java, null, "getAudioProductStrategies") as List<*>
        val media = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
        return strategies.firstOrNull { s -> s != null && HiddenApiBypass.invoke(s.javaClass, s, "supportsAudioAttributes", media) == true }
            ?: error("no audio strategy for media")
    }

    override fun setMediaPreferredDevice(type: Int, address: String?): String = try {
        val strategy = mediaStrategy()
        val am = audioManager
        val done = if (type == 0) {
            // Removing a preference that isn't there is refused (BAD_VALUE): nothing to do is done.
            if (HiddenApiBypass.invoke(android.media.AudioManager::class.java, am, "getPreferredDeviceForStrategy", strategy) == null) true
            else HiddenApiBypass.invoke(android.media.AudioManager::class.java, am, "removePreferredDeviceForStrategy", strategy)
        } else {
            val device = HiddenApiBypass.newInstance(
                Class.forName("android.media.AudioDeviceAttributes"), AUDIO_ROLE_OUTPUT, type, address.orEmpty(),
            )
            HiddenApiBypass.invoke(android.media.AudioManager::class.java, am, "setPreferredDeviceForStrategy", strategy, device)
        }
        Log.i(TAG, "media preferred device ${if (type == 0) "removed" else "$type '$address'"}: $done")
        if (done == true) "ok" else "refused ($done)"
    } catch (t: Throwable) {
        val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        Log.e(TAG, "setMediaPreferredDevice failed", cause)
        cause.toString()
    }

    override fun getMediaPreferredDevice(): String = try {
        val d = HiddenApiBypass.invoke(android.media.AudioManager::class.java, audioManager, "getPreferredDeviceForStrategy", mediaStrategy())
        if (d == null) "none" else "${HiddenApiBypass.invoke(d.javaClass, d, "getType")} ${HiddenApiBypass.invoke(d.javaClass, d, "getAddress")}"
    } catch (t: Throwable) {
        ((t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t).toString()
    }

    companion object {
        private const val TAG = "XrBuddyShell"
        private const val MIRROR_WAIT_MS = 1000L
        /** PowerManager.SCREEN_BRIGHT_WAKE_LOCK. */
        private const val SCREEN_BRIGHT_WAKE_LOCK = 0x0000000a
        private const val MIRROR_RETRY_MS = 50L
        private val SYSTEM_FLAG_LOCK = Any()
        private const val EXEC_TIMEOUT_S = 30L
        private const val POWER_MODE_OFF = 0
        private const val POWER_MODE_NORMAL = 2
        /** AudioDeviceAttributes.ROLE_OUTPUT. */
        private const val AUDIO_ROLE_OUTPUT = 2
    }
}
