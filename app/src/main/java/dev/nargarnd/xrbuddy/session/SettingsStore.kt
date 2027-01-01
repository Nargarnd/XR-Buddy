package dev.nargarnd.xrbuddy.session

import android.content.SharedPreferences
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.media.SbsSession
import dev.nargarnd.xrbuddy.session.SessionManager.LinkPolicy
import dev.nargarnd.xrbuddy.session.SessionManager.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The session's [Settings], kept in [prefs]. A new setting goes in the class, in [load] and in
 * [save]: SettingsStoreTest fails for one that is missing. [filmStrength]: the films' stored depth
 * strength, which the desktop's depends on.
 */
class SettingsStore(private val prefs: SharedPreferences, private val filmStrength: () -> String?) {
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings

    /**
     * Any thread, one change at a time: the app and the glasses' worker both change settings, and
     * neither may write back an older copy over the other's change (#251).
     */
    @Synchronized
    fun update(transform: (Settings) -> Settings) {
        val new = transform(_settings.value)
        // Stored first: a collector that changes a setting in turn stores after this, not before.
        save(new)
        _settings.value = new
    }

    private fun load(): Settings {
        val d = Settings() // the defaults
        return Settings(
            autoStart = prefs.getBoolean("autoStart", d.autoStart),
            applyGlassesMode = prefs.getBoolean("applyGlassesMode", d.applyGlassesMode),
            openTrackpadOnStart = prefs.getBoolean("openTrackpadOnStart", d.openTrackpadOnStart),
            pointerSpeed = prefs.getFloat("pointerSpeed", d.pointerSpeed),
            scrollSpeed = prefs.getFloat("scrollSpeed", d.scrollSpeed),
            mouseSpeed = prefs.getFloat("mouseSpeed", d.mouseSpeed),
            dimTrackpad = prefs.getBoolean("dimTrackpad", d.dimTrackpad),
            useXiaomiRecents = prefs.getBoolean("useXiaomiRecents", d.useXiaomiRecents),
            launchOnConnect = prefs.getString("launchOnConnect", null),
            linkPolicy = prefs.getString("linkPolicy", null)?.let { n -> LinkPolicy.entries.firstOrNull { it.name == n } }
                // Migration from the old boolean: "keep open" meant Always; otherwise the new default.
                ?: if (prefs.getBoolean("holdGlassesLink", false)) LinkPolicy.Always else LinkPolicy.DuringSession,
            sdkLogLevel = prefs.getInt("sdkLogLevel", d.sdkLogLevel),
            canvas = prefs.getString("canvas", null)?.let { n -> Canvas.entries.firstOrNull { it.name == n } }
                ?: if (prefs.getBoolean("wideCanvas", false)) Canvas.UltraWide else Canvas.Standard,
            refresh120 = prefs.getBoolean("refresh120", d.refresh120),
            drawCursor = prefs.getBoolean("drawCursor", d.drawCursor),
            picturePath = PicturePath.of(prefs.getString("picturePath", null)),
            displayAudio = prefs.getBoolean("displayAudio", d.displayAudio),
            cameraSmooth = prefs.getBoolean("cameraSmooth", d.cameraSmooth),
            desktop3d = prefs.getBoolean("desktop3d", d.desktop3d),
            desktopGame = prefs.getBoolean("desktopGame", d.desktopGame),
            desktopStrength = SbsSession.Strength.ofDesktop(prefs.getString("desktopStrength", null), film = filmStrength()),
            desktopRevertCanvas = prefs.getString("desktopRevertCanvas", null)?.let { n -> Canvas.entries.firstOrNull { it.name == n } }
                ?: Canvas.Standard,
            hud = prefs.getBoolean("hud", d.hud),
            hudColor = prefs.getInt("hudColor", d.hudColor),
            hudFill = prefs.getFloat("hudFill", d.hudFill),
            hudGlow = prefs.getFloat("hudGlow", d.hudGlow),
            protectScreen = prefs.getBoolean("protectScreen", d.protectScreen),
            protectOffAfterS = prefs.getInt("protectOffAfterS", d.protectOffAfterS).takeIf { it in RestRules.OFF_AFTER_S } ?: d.protectOffAfterS,
            protectDimAfterS = prefs.getInt("protectDimAfterS", d.protectDimAfterS).takeIf { it in RestRules.DIM_AFTER_S } ?: d.protectDimAfterS,
            protectDarkAfterS = prefs.getInt("protectDarkAfterS", d.protectDarkAfterS).takeIf { it in RestRules.DARK_AFTER_S } ?: d.protectDarkAfterS,
            protectClock = prefs.getBoolean("protectClock", d.protectClock),
            protectShift = prefs.getBoolean("protectShift", d.protectShift),
            hudStroke = prefs.getFloat("hudStroke", d.hudStroke),
            display = DisplayConfig.Prefs(
                density = prefs.getInt("density", d.display.density),
                ignoreOrientation = prefs.getBoolean("ignoreOrientation", d.display.ignoreOrientation),
                // Multi-window on the glasses is parked: HyperOS scales freeform tasks down and the
                // desktop-mode setting breaks the trackpad. Both stay off regardless of old prefs.
                forceDesktopMode = false,
                freeform = false,
            ),
        )
    }

    private fun save(s: Settings) {
        prefs.edit()
            .putBoolean("autoStart", s.autoStart)
            .putBoolean("applyGlassesMode", s.applyGlassesMode)
            .putBoolean("openTrackpadOnStart", s.openTrackpadOnStart)
            .putFloat("pointerSpeed", s.pointerSpeed)
            .putFloat("scrollSpeed", s.scrollSpeed)
            .putFloat("mouseSpeed", s.mouseSpeed)
            .putBoolean("dimTrackpad", s.dimTrackpad)
            .putBoolean("useXiaomiRecents", s.useXiaomiRecents)
            .putString("launchOnConnect", s.launchOnConnect)
            .putString("linkPolicy", s.linkPolicy.name)
            .remove("holdGlassesLink")
            .putInt("sdkLogLevel", s.sdkLogLevel)
            .putString("canvas", s.canvas.name)
            .remove("wideCanvas")
            .putBoolean("refresh120", s.refresh120)
            .putBoolean("drawCursor", s.drawCursor)
            .putString("picturePath", s.picturePath.key)
            .putBoolean("displayAudio", s.displayAudio)
            .putBoolean("cameraSmooth", s.cameraSmooth)
            .putBoolean("desktop3d", s.desktop3d)
            .putBoolean("desktopGame", s.desktopGame)
            .putString("desktopStrength", s.desktopStrength.name)
            .putString("desktopRevertCanvas", s.desktopRevertCanvas.name)
            .putBoolean("hud", s.hud)
            .putInt("hudColor", s.hudColor)
            .putFloat("hudFill", s.hudFill)
            .putFloat("hudGlow", s.hudGlow)
            .putFloat("hudStroke", s.hudStroke)
            .putBoolean("protectScreen", s.protectScreen)
            .putInt("protectOffAfterS", s.protectOffAfterS)
            .putInt("protectDimAfterS", s.protectDimAfterS)
            .putInt("protectDarkAfterS", s.protectDarkAfterS)
            .putBoolean("protectClock", s.protectClock)
            .putBoolean("protectShift", s.protectShift)
            .putInt("density", s.display.density)
            .putBoolean("ignoreOrientation", s.display.ignoreOrientation)
            // freeform / forceDesktopMode are parked and forced off in [load]; not persisted.
            .remove("freeform")
            .remove("forceDesktopMode")
            .apply()
    }
}
