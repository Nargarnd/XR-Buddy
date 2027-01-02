package dev.nargarnd.xrbuddy

import android.app.Application
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.home.AppCatalog
import dev.nargarnd.xrbuddy.session.GlassesDisplayMonitor
import dev.nargarnd.xrbuddy.session.SessionManager
import dev.nargarnd.xrbuddy.shell.ShellClient
import dev.nargarnd.xrbuddy.util.AppLog
import kotlin.concurrent.thread
import dev.nargarnd.xrbuddy.session.GlassesDisplayStore
import dev.nargarnd.xrbuddy.session.GlassesSelector
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Process-wide singletons. Small enough that a DI framework would be noise. */
class XrBuddyApp : Application() {

    val log = AppLog()
    lateinit var shell: ShellClient
    /** The glasses as the app sees them: VITURE ([GlassesController]), XREAL One or display-only ([GlassesSelector]). */
    lateinit var glasses: GlassesSelector
    /** VITURE-only controls and diagnostics; null while other glasses are in use. */
    val viture: GlassesController? get() = glasses.viture.takeIf { glasses.active.value === it }
    /** What the user said about external displays the app doesn't recognise. */
    lateinit var glassesStore: GlassesDisplayStore
    private val appScope = kotlinx.coroutines.MainScope()
    lateinit var displays: GlassesDisplayMonitor
    /** Closes the phone maker's DisplayPort error tip on plug-in. */
    lateinit var vendorTip: dev.nargarnd.xrbuddy.session.VendorTip
    lateinit var session: SessionManager
    /** Settings › Display: AYANEO consoles keep their screen on with the glasses (experimental, #187). */
    val ayaneoFix by lazy { dev.nargarnd.xrbuddy.session.AyaneoScreenFix(dev.nargarnd.xrbuddy.session.AyaneoScreenFix.PrefsStore(this), log::log) }
    /** The head tracker on the glasses in use (XR Space, and its diag checks). */
    val headTracking by lazy {
        dev.nargarnd.xrbuddy.space.tracking.HeadTracking(glasses, dev.nargarnd.xrbuddy.space.tracking.SpaceCalibrationStore(this), log::log)
    }
    /** Diagnostics › Check head tracking (#118). */
    val headCheck by lazy { dev.nargarnd.xrbuddy.space.tracking.HeadCheckRunner(this, glasses, headTracking, log::log) }
    /** Diag `hostimu` (debug builds). */
    val hostImuDiag by lazy { dev.nargarnd.xrbuddy.session.HostImuDiag(glasses, log::log) }
    lateinit var presets: dev.nargarnd.xrbuddy.ui.PresetStore
    /** The phone screens' tours and the unlock explanation (#122). */
    lateinit var tours: dev.nargarnd.xrbuddy.tour.TourStore
    lateinit var sbs: dev.nargarnd.xrbuddy.media.SbsSession
    lateinit var homeLayout: dev.nargarnd.xrbuddy.home.HomeLayoutStore
    /** The Snapdragon NPU for the depth model, with Qualcomm's runtime supplied by the user. */
    lateinit var npu: dev.nargarnd.xrbuddy.media.depth.NpuRuntime
    /** Counted down at the end of [onCreate]: the other build's calls (SiblingProvider) wait for it. */
    val ready = java.util.concurrent.CountDownLatch(1)

    private val ownResources = dev.nargarnd.xrbuddy.ui.AppLanguage.OwnResources()
    override fun getResources(): android.content.res.Resources = ownResources.of(baseContext, super.getResources())

    override fun onCreate() {
        super.onCreate()
        dev.nargarnd.xrbuddy.ui.AppLanguage.refresh(this)
        // A new language opens the screens again, also when the process' own configuration stays as it was.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(a: android.app.Activity, s: android.os.Bundle?) = followLanguage()
            override fun onActivityCreated(a: android.app.Activity, s: android.os.Bundle?) = Unit
            override fun onActivityStarted(a: android.app.Activity) = Unit
            override fun onActivityResumed(a: android.app.Activity) = Unit
            override fun onActivityPaused(a: android.app.Activity) = Unit
            override fun onActivityStopped(a: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(a: android.app.Activity, s: android.os.Bundle) = Unit
            override fun onActivityDestroyed(a: android.app.Activity) = Unit
        })
        shownLocales = resources.configuration.locales
        // Before anything can log a message for the user: the log has it in English.
        dev.nargarnd.xrbuddy.text.UiText.english = dev.nargarnd.xrbuddy.text.ResourceTexts.english(this)
        // First: a crash anywhere below is kept for the next start's notice (#194).
        dev.nargarnd.xrbuddy.util.CrashRecord.install(this) { ready.count > 0 }
        thread(name = "crash-record", isDaemon = true) { dev.nargarnd.xrbuddy.util.CrashRecord.load(this, log::log) }
        presets = dev.nargarnd.xrbuddy.ui.PresetStore(this)
        tours = dev.nargarnd.xrbuddy.tour.TourStore(this, log::log)
        dev.nargarnd.xrbuddy.media.depth.DepthPerf.init(this)
        npu = dev.nargarnd.xrbuddy.media.depth.NpuRuntime(this, log::log)
        dev.nargarnd.xrbuddy.setup.SetupModel.hasTelephony =
            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY)
        shell = ShellClient(this, BuildConfig.DEBUG, log::log).also { it.attach() }
        glassesStore = GlassesDisplayStore(this)
        // The other XR Buddy build (release or debug) may drive the glasses: no USB link to them
        // then, from the very first connect (its commands would fail, or take the interface).
        val sibling = dev.nargarnd.xrbuddy.session.SiblingBuild(this, shell, log::log)
        thread(name = "sibling-ask", isDaemon = true) { sibling.state() }
        val vitureGlasses = GlassesController(this, log::log)
        vitureGlasses.linkAllowed = { (::session.isInitialized && session.holdsGlasses) || !sibling.mayHoldGlasses() }
        // The shell grants the USB permission, so no system dialog can hide behind the trackpad.
        vitureGlasses.grantPermission = { d -> shell.call("USB permission through the shell") { it.grantUsbPermission(d.deviceName, packageName) } }
        vitureGlasses.shellComing = {
            when (shell.state.value) {
                is ShellClient.State.Binding -> true
                // At the app's start Shizuku's binder comes a moment after the glasses are seen.
                is ShellClient.State.Unavailable -> android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime() < 3_000
                else -> false
            }
        }
        vitureGlasses.attach()
        val xrealGlasses = dev.nargarnd.xrbuddy.glasses.XrealGlasses(this, log::log)
        xrealGlasses.linkAllowed = {
            ::glasses.isInitialized && glasses.active.value === xrealGlasses && !glassesStore.forceGeneric.value && vitureGlasses.linkAllowed()
        }
        vendorTip = dev.nargarnd.xrbuddy.session.VendorTip(shell, appScope, log::log)
        appScope.launch { vitureGlasses.usbPresent.collect { if (it) vendorTip.watch() } }
        // A dialog asked for before the shell was ready: grant through the shell once it is.
        appScope.launch {
            shell.state.collect { if (it is ShellClient.State.Ready && vitureGlasses.permissionPending) vitureGlasses.askPermissionAgain() }
        }
        displays = GlassesDisplayMonitor(this, glassesStore, {
            when {
                vitureGlasses.usbPresent.value -> dev.nargarnd.xrbuddy.session.KnownGlasses.VITURE
                xrealGlasses.usbPresent.value -> dev.nargarnd.xrbuddy.session.KnownGlasses.XREAL
                else -> null
            }
        }, log::log).also { it.start() }
        // Which display is the glasses depends on glasses the app knows being on USB and on the user's answers.
        appScope.launch {
            combine(vitureGlasses.usbPresent, xrealGlasses.usbPresent, glassesStore.accepted, glassesStore.rejected) { _, _, _, _ -> }.collect { displays.refresh() }
        }
        // The display's size keeps a stale mode read back from the glasses from being trusted.
        vitureGlasses.displayShown = {
            displays.display.value?.takeIf { it.viture }?.let { GlassesController.Shown(it.width, it.refreshRate, it.height) }
        }
        glasses = GlassesSelector(vitureGlasses, xrealGlasses, displays, glassesStore, appScope, log::log)
        // USB detection can trigger a connection immediately, once the selector can arbitrate it.
        xrealGlasses.attach()
        session = SessionManager(this, shell, displays, glasses, vitureGlasses, sibling, headTracking, log::log).also { it.start() }
        session.lockExplained = { tours.state.value.lockExplained }
        sbs = dev.nargarnd.xrbuddy.media.SbsSession(this)
        homeLayout = dev.nargarnd.xrbuddy.home.HomeLayoutStore(this)
        // Moonlight's stream profiles (its own Application class did this).
        if (!com.limelight.profiles.ProfilesManager.getInstance().load(this)) log.log("Moonlight: stream profiles failed to load")
        // Moonlight's screens, for XR Space: a window of the space holds them (#132).
        // Not needed to start: a failure leaves Moonlight out of XR Space's windows, and is logged (#194).
        try { dev.nargarnd.xrbuddy.moonlight.MoonlightScreens.register(this, log::log) }
        catch (e: Exception) { log.log("Moonlight: its screens can't be watched, so XR Space can't hold them: $e") }
        // Our in-stream menu instead of Artemis' list dialogs.
        com.limelight.Game.menuFactory = java.util.function.Function { dev.nargarnd.xrbuddy.moonlight.StreamMenu(it) }
        session.bringPlayerToFront = sbs::bringToFront
        // Glasses Home shows the app grid at once if the catalog is already warm.
        AppCatalog.watch(this)
        thread(name = "app-catalog", isDaemon = true) { runCatching { AppCatalog.load(this) } }
        log.log("XR Buddy ${BuildConfig.VERSION_NAME} started on ${dev.nargarnd.xrbuddy.session.PhoneProfile.describe()}")
        ready.countDown()
    }

    /** Goes to a new value when the app's language changes: the notification follows it. */
    val language = kotlinx.coroutines.flow.MutableStateFlow<android.os.LocaleList?>(null)

    /** The languages the names of the apps, and XR Space's texts, were last read in. */
    private var shownLocales: android.os.LocaleList? = null

    /**
     * The language changed (Android's setting for the app, or the phone's). The activities follow by
     * themselves; what lives outside them is told here: the list of the apps, and XR Space (#225).
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        followLanguage()
    }

    private fun followLanguage() {
        dev.nargarnd.xrbuddy.ui.AppLanguage.refresh(this)
        // Not the new configuration's: it can come without the app's own language.
        val locales = resources.configuration.locales
        if (locales == shownLocales) return
        shownLocales = locales
        language.value = locales
        AppCatalog.invalidate()
        if (::session.isInitialized) session.space.languageChanged()
    }

    /** One 3D depth for the 3D desktop and AI 3D video alike (Settings › 3D). */
    fun setDepthStrength(strength: dev.nargarnd.xrbuddy.media.SbsSession.Strength) {
        session.setDesktopStrength(strength)
        sbs.setStrength(strength)
    }

    companion object {
        fun from(context: android.content.Context): XrBuddyApp = context.applicationContext as XrBuddyApp
    }
}
