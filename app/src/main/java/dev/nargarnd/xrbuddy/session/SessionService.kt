package dev.nargarnd.xrbuddy.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.os.IBinder
import android.os.LocaleList
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.input.ExternalInput
import dev.nargarnd.xrbuddy.input.KeyRouting
import dev.nargarnd.xrbuddy.input.place
import dev.nargarnd.xrbuddy.trackpad.TrackpadActivity
import dev.nargarnd.xrbuddy.ui.AppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/** Foreground service that keeps the process (and the Shizuku binding) alive during a session. */
class SessionService : Service() {

    private val ownResources = AppLanguage.OwnResources()
    override fun getResources(): Resources = ownResources.of(baseContext, super.getResources())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    /** Again when the language changes: Android then shows the channel's new name. */
    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = XrBuddyApp.from(this)
        when (intent?.action) {
            ACTION_STOP -> { app.session.requestStop(); return START_NOT_STICKY }
            ACTION_LOCK -> app.session.lockRequested()
            ACTION_UNLOCK -> app.session.lock.unlock("notification")
            ACTION_CANVAS_STANDARD -> app.glasses.setCanvas(Canvas.Standard)
            ACTION_RECENTER -> {
                app.log.log("Recenter (notification)")
                // In XR Space the app tracks the head itself, with the glasses' own tracking off.
                if (app.session.space.isOpen) app.session.space.recenter() else app.glasses.recenter()
            }
        }
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (lockJob == null) {
            // Only whether the session is Active shows in the notification: the Starting steps and
            // Restoring of a restart would otherwise rebuild it about eight times per mode switch.
            lockJob = combine(
                app.session.lock.locked, app.session.state.map { it is SessionManager.State.Active }.distinctUntilChanged(),
                app.glasses.state.map { Canvas.of(it.displayMode) to it.supportsNativeDof }.distinctUntilChanged(),
                app.session.input.state.map { (it.devices > 0) to it.on }.distinctUntilChanged(),
                app.tours.state.map { it.lockExplained }.distinctUntilChanged(),
            ) { l, s, c, i, e -> listOf(l, s, c, i, e) }
                .onEach { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification()) }
                .launchIn(CoroutineScope(Dispatchers.Main))
        }
        return START_STICKY
    }

    /** The language changed (Android's setting for the app, or the phone's): the notification follows. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.refresh(this)
        val locales = resources.configuration.locales
        if (locales == shownLocales || lockJob == null) return
        createChannel()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    /** The languages the notification was last built in. */
    private var shownLocales: LocaleList? = null

    private var lockJob: Job? = null

    override fun onDestroy() {
        lockJob?.cancel(); lockJob = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        shownLocales = resources.configuration.locales
        val app = XrBuddyApp.from(this)
        val locked = app.session.lock.locked.value
        val active = app.session.state.value is SessionManager.State.Active
        val input = app.session.input.state.value
        val trackpad = PendingIntent.getActivity(
            this, 0, Intent(this, TrackpadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
        )
        fun svc(action: String, req: Int) = PendingIntent.getService(
            this, req, Intent(this, SessionService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_glasses_glyph)
            .setContentTitle(if (active) getString(R.string.notification_title) else getString(R.string.notification_title_standby))
            .setContentText(
                when {
                    !active -> getString(R.string.notification_text_standby)
                    locked -> getString(R.string.notification_text_locked)
                    // An external mouse and keyboard: where they are; tapping opens the trackpad, which has the switch (#123).
                    input.devices > 0 -> getString(inputText(input), KeyRouting.SHORTCUT)
                    else -> getString(R.string.notification_text)
                },
            )
            .setContentIntent(trackpad)
            .setOngoing(true)
        // Android shows three actions at most. In a session: Lock, Recenter, then Stop; while a
        // 3D SBS or UltraWide canvas is active the third slot goes to "Back to Standard" instead, so
        // that desktop is never a trap (Stop stays in the app, and unplugging stops too).
        fun action(title: Int, act: String, req: Int) =
            builder.addAction(Notification.Action.Builder(null, getString(title), svc(act, req)).build())
        val canvas = Canvas.of(app.glasses.state.value.displayMode)
        val nonStandard = canvas != null && canvas != Canvas.Standard
        if (active) {
            when {
                locked -> action(R.string.notification_unlock, ACTION_UNLOCK, 2)
                // The first lock opens the trackpad, which explains the unlock first (#122).
                !app.tours.state.value.lockExplained -> builder.addAction(
                    Notification.Action.Builder(
                        null, getString(R.string.notification_lock),
                        TrackpadActivity.lockPendingIntent(this, 5),
                    ).build(),
                )
                else -> action(R.string.notification_lock, ACTION_LOCK, 2)
            }
            if (app.glasses.state.value.supportsNativeDof) action(R.string.notification_recenter, ACTION_RECENTER, 4)
        }
        if (nonStandard) action(R.string.notification_canvas_standard, ACTION_CANVAS_STANDARD, 3)
        else action(R.string.notification_stop, ACTION_STOP, 1)
        return builder.build()
    }

    /** Where the external mouse and keyboard are, and how to send them to the other side; as [ExternalInput.State.place] says. */
    private fun inputText(input: ExternalInput.State): Int = when (input.place()) {
        ExternalInput.Place.Phone -> R.string.notification_input_on_phone
        ExternalInput.Place.Glasses -> R.string.notification_input_on_glasses
        ExternalInput.Place.GlassesWithTrackpad -> R.string.notification_input_on_trackpad
    }

    companion object {
        const val CHANNEL_ID = "session"
        const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "dev.nargarnd.xrbuddy.action.STOP_SESSION"
        const val ACTION_LOCK = "dev.nargarnd.xrbuddy.action.LOCK"
        const val ACTION_UNLOCK = "dev.nargarnd.xrbuddy.action.UNLOCK"
        const val ACTION_CANVAS_STANDARD = "dev.nargarnd.xrbuddy.action.CANVAS_STANDARD"
        const val ACTION_RECENTER = "dev.nargarnd.xrbuddy.action.RECENTER"
    }
}
