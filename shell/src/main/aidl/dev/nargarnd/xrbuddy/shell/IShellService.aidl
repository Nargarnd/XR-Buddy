// Privileged operations executed inside the Shizuku UserService (runs as uid 2000 / shell).
// Keep this surface small: everything here bypasses normal app sandboxing.
// Transaction ids are explicit because Shizuku reserves 16777114 for destroy().
package dev.nargarnd.xrbuddy.shell;

import android.view.Surface;
import android.view.SurfaceControl;

interface IShellService {
    // Reserved transaction code used by the Shizuku server to stop the service.
    void destroy() = 16777114;

    /** Uid the service runs as (expected 2000). */
    int getUid() = 1;

    /** Runs a shell command with `sh -c` and returns stdout+stderr. */
    String exec(String command) = 2;

    /** Diagnostics: which hidden APIs resolved, physical display ids, etc. */
    String probe() = 3;

    // ---- Input injection (events carry displayId so they never hit the phone) ----

    /** Full mouse click (down, button press, button release, up) at (x, y) on displayId. */
    boolean injectClick(int displayId, float x, float y, int button) = 10;

    /**
     * Single mouse MotionEvent. action = MotionEvent.ACTION_*; buttonState = MotionEvent.BUTTON_*;
     * vscroll/hscroll only used with ACTION_SCROLL. downTime lets callers group a gesture.
     */
    boolean injectMouse(int displayId, int action, float x, float y, int buttonState,
                        float vscroll, float hscroll, long downTime) = 11;

    /** Key press (down + up) targeted at displayId. */
    boolean injectKey(int displayId, int keyCode) = 12;

    /** Single key action (ACTION_DOWN / ACTION_UP) with source, for held gamepad buttons. */
    boolean injectKeyAction(int displayId, int action, int keyCode, int metaState, int source, int repeat) = 13;

    // ---- Display power ----

    /** SurfaceControl power mode of the internal panel: true = NORMAL, false = OFF. */
    boolean setInternalDisplayPower(boolean on) = 20;

    /** SurfaceControl brightness of the internal panel; -1 turns the backlight off. */
    boolean setInternalDisplayBrightness(float brightness) = 21;

    // ---- Virtual displays (owned by shell, so they can be trusted and host any app) ----

    /** Creates a virtual display rendering into surface; returns its display id, or -1 (see logcat). */
    int createVirtualDisplay(String name, int width, int height, int densityDpi, int flags, in Surface surface) = 30;

    /** Releases a display created by createVirtualDisplay. */
    void releaseVirtualDisplay(int displayId) = 31;

    /** As createVirtualDisplay, asking for refreshRate (Hz) instead of the default 60. */
    int createVirtualDisplayAt(String name, int width, int height, int densityDpi, int flags, in Surface surface, float refreshRate) = 32;

    /**
     * A mirror of displayId's windows (IWindowManager.mirrorDisplay, READ_FRAME_BUFFER): a layer tree
     * cloned from the display's, the same buffers, no composition of its own. Null if refused.
     */
    SurfaceControl mirrorDisplay(int displayId) = 33;

    /**
     * Grants packageName the permission for the USB device deviceName (UsbManager.grantPermission,
     * MANAGE_USB), as the system dialog would; valid until the device is unplugged. Returns "ok" or why not.
     */
    String grantUsbPermission(String deviceName, String packageName) = 34;

    /** VirtualDisplay.resize on a display this service created. False for a display it does not own. */
    boolean resizeVirtualDisplay(int displayId, int width, int height, int densityDpi) = 35;

    /**
     * Where the soft keyboard of displayId's apps shows (IWindowManager.setDisplayImePolicy):
     * 0 on that display, 1 on the phone's, 2 nowhere. Only for a display this service created.
     * True when the request was made: the system gives no answer to read back.
     */
    boolean setDisplayImePolicy(int displayId, int policy) = 36;

    /**
     * VirtualDisplay.setSurface on a display this service created. Null turns the display off: its
     * apps stay, and stop drawing until it has a surface again.
     */
    boolean setVirtualDisplaySurface(int displayId, in Surface surface) = 37;

    /**
     * Turns displayId on or off (IDisplayManager.requestDisplayPower): some phones create a virtual
     * display off. Only for a display this service created. True when the request was made, also
     * for a display already in that state; the display's state says what came of it. Android 15
     * does not act on it for a virtual display (it stays on); setVirtualDisplaySurface(null) is
     * what turns one off everywhere.
     */
    boolean requestDisplayPower(int displayId, boolean on) = 38;

    /**
     * Holds, or with on false releases, a SCREEN_BRIGHT wake lock for displayId (tag
     * "xrbuddy:vd:<id>"), so that a display in its own group does not go to sleep by itself. Only
     * for a display this service created; releaseVirtualDisplay releases it too. True when the
     * request was made: `dumpsys power` lists the lock when the system took it.
     */
    boolean keepDisplayAwake(int displayId, boolean on) = 39;

    // ---- Audio routing (shell holds MODIFY_AUDIO_ROUTING) ----

    /**
     * Android's preferred output for media (the strategy of USAGE_MEDIA): an AudioDeviceInfo type
     * and address. type 0 removes the preference. Returns "ok" or why it failed.
     */
    String setMediaPreferredDevice(int type, String address) = 40;

    /** The preferred output for media, as "type address", or "none" / why it couldn't be read. */
    String getMediaPreferredDevice() = 41;
}
