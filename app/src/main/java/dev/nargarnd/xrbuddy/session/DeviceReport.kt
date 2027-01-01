package dev.nargarnd.xrbuddy.session

import android.hardware.display.DisplayManager
import dev.nargarnd.xrbuddy.BuildConfig
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.depth.DepthPerf
import dev.nargarnd.xrbuddy.text.us

/**
 * Everything needed to add support for a phone or glasses nobody here can test: what the phone is,
 * what every display announces (product name, modes), what is on USB, which glasses layer the app
 * picked and what it can do, how its head tracking stream did, and how fast the depth model runs.
 * Copied from Diagnostics and sent by whoever has the hardware. No serial numbers or account data.
 */
object DeviceReport {

    fun build(app: XrBuddyApp): String = buildString {
        appendLine("XR Buddy ${BuildConfig.VERSION_NAME} device report")
        appendLine("Phone: ${PhoneProfile.describe()}")
        appendLine()

        appendLine("Displays:")
        app.getSystemService(DisplayManager::class.java).displays.forEach { d ->
            val modes = d.supportedModes.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${"%.0f".us(it.refreshRate)}" }
            appendLine("  id=${d.displayId} '${d.name}' product='${d.deviceProductInfo?.name ?: ""}' maker=${d.deviceProductInfo?.manufacturerPnpId ?: "?"} " +
                "flags=0x${Integer.toHexString(d.flags)} now=${d.mode.physicalWidth}x${d.mode.physicalHeight}@${"%.0f".us(d.mode.refreshRate)} modes=[$modes]")
        }
        val glassesDisplay = app.displays.display.value
        val unknown = app.displays.unknown.value
        appendLine("Glasses display: ${glassesDisplay?.let { "id=${it.displayId} '${it.productName.ifEmpty { it.name }}' model=${it.model?.brand ?: "unknown (user said glasses)"}" } ?: "none"}")
        if (unknown != null) appendLine("Unanswered external display: '${unknown.productName.ifEmpty { unknown.name }}' ${unknown.width}x${unknown.height}")
        appendLine()

        appendLine(UsbInventory.describe(app))
        appendLine()

        val viture = app.viture
        appendLine("Glasses layer: ${if (viture != null) "VITURE (${viture.link.kind}${if (dev.nargarnd.xrbuddy.glasses.GlassesBridge.available) ", SDK in this build" else ", no SDK in this build"})" else if (app.glasses.active.value === app.glasses.xreal) "XREAL One series (USB network)" else "display-only"}${if (app.glassesStore.forceGeneric.value) " (forced)" else ""}")
        app.glasses.state.value.let { s ->
            appendLine("  name='${s.marketName}' firmware='${s.firmware}' sdk='${s.sdkVersion}' phase=${s.phase} nativeDof=${s.supportsNativeDof} displayMode=0x${Integer.toHexString(s.displayMode)}")
        }
        appendLine("  capabilities: ${app.glasses.capabilities.value}")
        appendLine("  canvas now: ${app.glasses.currentCanvas?.label ?: "?"}")
        appendLine()

        appendLine("Session: ${app.session.state.value}; display mode ${app.session.displayMode().label}")
        SessionManager.DisplayMode.entries.forEach { m -> app.session.unavailableReason(m)?.let { appendLine("  ${m.label}: $it") } }
        appendLine("Shizuku / shell: ${app.shell.state.value::class.simpleName}")
        appendLine("Display: ${app.session.recovery.summary()}")
        appendLine("Restart guard: ${app.session.loopDiag()}")
        val (letterboxPhysical, letterboxWork) = app.session.letterboxChecks
        appendLine("Glasses picture: ${app.session.pictureDiag()}")
        appendLine("Apps on the glasses display: ${app.session.glassesHostApps()}; letterbox setting: glasses display ${letterboxPhysical?.let { "${it.wanted} ${it.outcome}" } ?: "not checked"}, work display ${letterboxWork?.let { "${it.wanted} ${it.outcome}" } ?: "not checked"}")
        appendLine()
        // What an owner of a model nobody here has sends to show how its head tracking does (#117).
        appendLine("Head tracking:")
        val caps = app.glasses.capabilities.value
        appendLine("  by the app on these glasses: ${when { !caps.hostImu -> "no (${app.glasses.hostImuUnavailable ?: "not available"})"; caps.hostImuVerified -> "yes, verified on this model"; else -> "yes, NOT verified on this model" }}")
        // The axes in use, and whether the owner stored their own for this pair (#195).
        appendLine("  axes: ${app.glasses.hostImuAxes?.describe() ?: "not known (no glasses connected whose motion sensor XR Buddy reads)"}")
        viture?.hostImuReport()?.forEach { appendLine("  $it") }
        // Everything XREAL One glasses answered: nobody here has a pair (#210).
        app.glasses.xreal.report().takeIf { it.isNotEmpty() }?.let { lines -> appendLine("  XREAL One series:"); lines.forEach { appendLine("    $it") } }
        appendLine("  start check (XR Space): ${app.headTracking.lastCheck}")
        // Diagnostics › Check head tracking (#118): what the owner's glasses showed, move by move.
        app.headCheck.stored()?.forEach { appendLine("  $it") } ?: appendLine("  Check head tracking: not run yet (Diagnostics › Check head tracking)")
        appendLine("  stored bias: " + (app.headTracking.storedBias()?.let { b ->
            "%.4f %.4f %.4f rad/s at %.1f °C, %s, %d h old".format(java.util.Locale.US, b.x, b.y, b.z, b.tempC, if (b.manual) "measured by hand" else "learned", (System.currentTimeMillis() - b.atMs) / 3_600_000)
        } ?: "none"))
        appendLine()
        appendLine("External input: ${app.session.input.summary()}")
        appendLine("Screen protection: ${app.session.protection.summary()}")
        appendLine("Depth model: ${DepthPerf.measures.value.entries.joinToString { (p, m) -> "${p.name} ${m.ms} ms on ${m.accelerator}" }.ifEmpty { "not run yet" }}")
        // Which path the model runs on and what its maps looked like (#196).
        appendLine("  ${DepthPerf.report()}")
        appendLine("  Shaders: ${dev.nargarnd.xrbuddy.media.ShaderSets.report()}")
        appendLine(app.npu.report())
        appendLine()
        // The last time an error closed the app (#194).
        appendLine(dev.nargarnd.xrbuddy.util.CrashRecord.last.value?.text?.replaceFirst("XR Buddy closed last time", "Last crash:") ?: "Last crash: none recorded")
    }
}
