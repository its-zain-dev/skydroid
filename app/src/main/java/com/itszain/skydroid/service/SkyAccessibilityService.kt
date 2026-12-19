package com.itszain.skydroid.service

import android.accessibilityservice.AccessibilityService
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.itszain.skydroid.agent.AgentEngine
import com.itszain.skydroid.agent.AppRegistry
import com.itszain.skydroid.audio.TtsSpeaker
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.overlay.OverlayController
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class ScreenshotOutcome(
    val bitmap: Bitmap?,
    val errorCode: Int
) {
    val isSecure: Boolean get() = errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
    val isInterval: Boolean get() = errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
    val isTransient: Boolean
        get() = isInterval || errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR
}

class SkyAccessibilityService : AccessibilityService() {

    private lateinit var prefs: Prefs
    private lateinit var appRegistry: AppRegistry
    private lateinit var tts: TtsSpeaker
    private lateinit var overlays: OverlayController
    private var engine: AgentEngine? = null

    @Volatile
    private var lastAppPackage: String = ""

    @Volatile
    private var lastUiEventAt: Long = 0L

    var screenWidth: Int = 0
        private set
    var screenHeight: Int = 0
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = Prefs(this)
        appRegistry = AppRegistry(this)
        tts = TtsSpeaker(this)
        overlays = OverlayController(this, prefs)
        engine = AgentEngine(this, prefs, overlays, appRegistry, tts)
        updateMetrics()
        SkyCore.setServiceConnected(true)
        SkyCore.controller = engine
        overlays.attach()
        // Auto-start click-free hands-free listening if permission was already granted.
        if (prefs.handsFreeVoice && prefs.voiceEnabled &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            VoiceService.start(this)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        // Track UI activity of the app under control so the engine can wait for the screen to
        // settle before taking the next screenshot. Our own overlays and the status bar clock
        // must never count as activity.
        if (!pkg.isNullOrBlank() && pkg != packageName && pkg != "com.android.systemui") {
            lastUiEventAt = SystemClock.uptimeMillis()
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!pkg.isNullOrBlank() && pkg != packageName) lastAppPackage = pkg
        }
    }

    /** Milliseconds since the foreground app last reported an accessibility event. */
    fun millisSinceLastUiEvent(): Long {
        val t = lastUiEventAt
        if (t == 0L) return Long.MAX_VALUE / 4
        return (SystemClock.uptimeMillis() - t).coerceAtLeast(0L)
    }

    override fun onInterrupt() {
        // Nothing to interrupt: gestures are short and independently dispatched.
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateMetrics()
        if (::overlays.isInitialized) overlays.onScreenChanged()
    }

    override fun onDestroy() {
        try {
            engine?.shutdown()
        } catch (_: Throwable) {
            // ignore
        }
        try {
            if (::overlays.isInitialized) overlays.detach()
        } catch (_: Throwable) {
            // ignore
        }
        try {
            if (::tts.isInitialized) tts.shutdown()
        } catch (_: Throwable) {
            // ignore
        }
        engine = null
        SkyCore.setServiceConnected(false)
        instance = null
        super.onDestroy()
    }

    fun updateMetrics() {
        try {
            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                screenWidth = bounds.width()
                screenHeight = bounds.height()
                return
            }
        } catch (_: Throwable) {
            // fallback below
        }
        val dm = resources.displayMetrics
        screenWidth = dm.widthPixels.coerceAtLeast(1)
        screenHeight = dm.heightPixels.coerceAtLeast(1)
    }

    fun appLabel(pkg: String): String = appRegistry.labelForPackage(pkg)

    /**
     * Root node of the top-most application window. Accessibility overlay windows (the bubble,
     * HUD and effect canvas) are not TYPE_APPLICATION, so they are never returned here even if
     * one of them briefly holds input focus. A SkyDroid activity (home or panel) *is* returned,
     * which lets the engine detect that its own UI is still in front.
     */
    fun topApplicationRoot(): AccessibilityNodeInfo? {
        try {
            val list = windows
            if (list != null) {
                val appWindows = list.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                val ordered = appWindows.sortedByDescending {
                    (if (it.isActive) 4 else 0) + (if (it.isFocused) 2 else 0)
                }
                for (w in ordered) {
                    val root = try {
                        w.root
                    } catch (_: Throwable) {
                        null
                    }
                    if (root != null) return root
                }
            }
        } catch (_: Throwable) {
            // fall through to rootInActiveWindow
        }
        return try {
            rootInActiveWindow
        } catch (_: Throwable) {
            null
        }
    }

    /** Best-effort package of the app the user is currently looking at (ignores our own windows). */
    fun activeWindowPackage(): String? {
        try {
            val list = windows
            if (list != null) {
                val appWindows = list.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                val ordered = appWindows.sortedByDescending { (if (it.isFocused) 2 else 0) + (if (it.isActive) 1 else 0) }
                for (w in ordered) {
                    val pkg = try {
                        w.root?.packageName?.toString()
                    } catch (_: Throwable) {
                        null
                    }
                    if (!pkg.isNullOrBlank() && pkg != packageName) return pkg
                }
            }
        } catch (_: Throwable) {
            // ignore and use last event package
        }
        return lastAppPackage.takeIf { it.isNotBlank() && it != packageName }
    }

    /**
     * Takes a full-display screenshot through the accessibility API.
     * The caller must hide its own overlays beforehand (their alpha is set to 0).
     */
    suspend fun captureScreenBitmap(): ScreenshotOutcome = withTimeoutOrNull(4500L) {
        suspendCancellableCoroutine { cont ->
            val callback = object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    var bitmap: Bitmap? = null
                    try {
                        val buffer = screenshot.hardwareBuffer
                        try {
                            val wrapped = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            if (wrapped != null) {
                                bitmap = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                                wrapped.recycle()
                            }
                        } finally {
                            buffer.close()
                        }
                    } catch (_: Throwable) {
                        bitmap = null
                    }
                    if (cont.isActive) {
                        cont.resume(
                            ScreenshotOutcome(
                                bitmap = bitmap,
                                errorCode = if (bitmap != null) 0 else AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR
                            )
                        )
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resume(ScreenshotOutcome(null, errorCode))
                }
            }
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(ScreenshotOutcome(null, -100))
            }
        }
    } ?: ScreenshotOutcome(null, -200)

    companion object {
        @Volatile
        var instance: SkyAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
