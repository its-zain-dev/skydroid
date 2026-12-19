package com.itszain.skydroid.overlay

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.itszain.skydroid.PanelActivity
import com.itszain.skydroid.R
import com.itszain.skydroid.core.AgentPhase
import com.itszain.skydroid.core.AgentUiState
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.service.SkyAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * Owns SkyDroid's overlay windows: the draggable floating bubble, the top HUD pill, and the
 * full-screen effects canvas.
 *
 * Important: overlay windows deliberately do NOT use FLAG_SECURE. On Android, a secure window
 * makes AccessibilityService.takeScreenshot() fail with ERROR_TAKE_SCREENSHOT_SECURE_WINDOW.
 * Instead, overlays are hidden by animating their window alpha to 0 right before each capture.
 */
class OverlayController(
    private val service: SkyAccessibilityService,
    private val prefs: Prefs
) {
    private val wm: WindowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val density = service.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

    private var attached = false
    private var captureHidden = false
    private var passThrough = false

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleX = -1
    private var bubbleY = -1

    private var hudView: View? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var hudStatus: TextView? = null
    private var hudLatency: TextView? = null
    private var hudDot: View? = null
    private var hudPause: ImageButton? = null
    private var hudStop: ImageButton? = null
    private var hudHideJob: Job? = null

    private var orbView: VoiceOrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var orbFlashText: String? = null
    private var orbFlashError: Boolean = false
    private var orbFlashJob: Job? = null
    private var lastHeardClearJob: Job? = null
    private var latestState: AgentUiState = SkyCore.state.value
    private var latestVoice: com.itszain.skydroid.core.VoiceUiState = SkyCore.voice.value

    private var effectView: EffectCanvasView? = null
    private var effectParams: WindowManager.LayoutParams? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.KEY_SHOW_BUBBLE -> if (prefs.showBubble) showBubble() else hideBubble()
            Prefs.KEY_SHOW_VOICE_ORB -> {
                if (prefs.showVoiceOrb) {
                    hideHud()
                    ensureOrb()
                    renderOrb()
                } else {
                    hideOrb()
                    onState(latestState)
                }
            }
        }
    }

    fun attach() {
        if (attached) return
        attached = true
        prefs.sp.registerOnSharedPreferenceChangeListener(prefsListener)
        if (prefs.showBubble) showBubble()
        if (prefs.showVoiceOrb) {
            ensureOrb()
            renderOrb()
        }
        scope.launch {
            SkyCore.state.collect {
                latestState = it
                onState(it)
                renderOrb()
            }
        }
        scope.launch {
            SkyCore.voice.collect { v ->
                val prevHeardAt = latestVoice.lastHeardAtMs
                latestVoice = v
                if (v.lastHeardAtMs > 0L && v.lastHeardAtMs != prevHeardAt) {
                    lastHeardClearJob?.cancel()
                    lastHeardClearJob = scope.launch {
                        delay(2400L)
                        renderOrb()
                    }
                }
                renderOrb()
            }
        }
    }

    fun detach() {
        if (!attached) return
        attached = false
        try {
            prefs.sp.unregisterOnSharedPreferenceChangeListener(prefsListener)
        } catch (_: Throwable) {
            // ignore
        }
        scope.cancel()
        hideBubble()
        hideHud()
        hideOrb()
        removeEffects()
    }

    /** Shows a short transient caption on the bottom floating circle (e.g. instant command feedback). */
    fun flashOrbStatus(text: String, isError: Boolean = false, durationMs: Long = 1900L) {
        orbFlashText = text.trim().ifBlank { null }
        orbFlashError = isError
        orbFlashJob?.cancel()
        renderOrb()
        if (orbFlashText != null) {
            orbFlashJob = scope.launch {
                delay(durationMs)
                orbFlashText = null
                orbFlashError = false
                renderOrb()
            }
        }
    }

    fun onScreenChanged() {
        orbParams?.let { p ->
            orbView?.let { v ->
                p.y = navBarHeight() + dp(10f)
                try {
                    wm.updateViewLayout(v, p)
                } catch (_: Throwable) {
                    // ignore
                }
            }
        }
        val params = bubbleParams ?: return
        val view = bubbleView ?: return
        val size = dp(58f)
        val sw = service.screenWidth.coerceAtLeast(1)
        val sh = service.screenHeight.coerceAtLeast(1)
        bubbleX = bubbleX.coerceIn(0, (sw - size).coerceAtLeast(0))
        bubbleY = bubbleY.coerceIn(dp(32f), (sh - size - dp(32f)).coerceAtLeast(dp(32f)))
        params.x = bubbleX
        params.y = bubbleY
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
            // ignore
        }
    }

    // -------------------------------------------------------------- voice orb

    private fun navBarHeight(): Int {
        val resId = service.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) service.resources.getDimensionPixelSize(resId) else dp(24f)
    }

    private fun ensureOrb() {
        if (!attached || !prefs.showVoiceOrb || orbView != null) return
        val view = VoiceOrbView(service)
        // Completely click-free & touch pass-through: touches go directly to the app underneath.
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = navBarHeight() + dp(10f)
            alpha = if (captureHidden) 0f else 1f
        }
        try {
            wm.addView(view, params)
        } catch (_: Throwable) {
            return
        }
        orbView = view
        orbParams = params
    }

    private fun hideOrb() {
        val v = orbView ?: return
        orbView = null
        orbParams = null
        try {
            wm.removeView(v)
        } catch (_: Throwable) {
            // ignore
        }
    }

    private fun renderOrb() {
        if (!attached) return
        if (!prefs.showVoiceOrb) {
            hideOrb()
            return
        }
        ensureOrb()
        val orb = orbView ?: return
        val st = latestState
        val v = latestVoice
        val nowMs = System.currentTimeMillis()
        val flash = orbFlashText
        val recentHeard = v.lastHeard.isNotBlank() && v.lastHeardAtMs > 0L && (nowMs - v.lastHeardAtMs) < 2300L

        val mode: VoiceOrbView.Mode
        val caption: String
        var live = false
        when {
            v.partial.isNotBlank() -> {
                mode = VoiceOrbView.Mode.SPEAKING
                caption = v.partial
                live = true
            }
            flash != null -> {
                mode = if (orbFlashError) VoiceOrbView.Mode.ERROR else VoiceOrbView.Mode.DONE
                caption = flash
            }
            st.phase == AgentPhase.WAITING_CONFIRM || st.phase == AgentPhase.WAITING_USER || st.phase == AgentPhase.PAUSED -> {
                mode = VoiceOrbView.Mode.WAITING
                caption = st.statusLine.ifBlank { defaultStatus(st.phase) }
            }
            st.phase == AgentPhase.THINKING || st.phase == AgentPhase.ACTING -> {
                mode = VoiceOrbView.Mode.WORKING
                val lat = st.lastLatencyMs
                val base = st.statusLine.ifBlank { defaultStatus(st.phase) }
                caption = if (lat != null && lat > 0L) "$base · ${lat}ms" else base
            }
            st.phase == AgentPhase.COMPLETED && !st.noticeTitle.isNullOrBlank() && hudHideJob != null -> {
                mode = VoiceOrbView.Mode.DONE
                caption = st.noticeTitle.orEmpty()
            }
            (st.phase == AgentPhase.ERROR || st.phase == AgentPhase.REFUSED) && !st.noticeTitle.isNullOrBlank() && hudHideJob != null -> {
                mode = VoiceOrbView.Mode.ERROR
                caption = st.noticeTitle.orEmpty()
            }
            recentHeard -> {
                mode = if (v.listening) VoiceOrbView.Mode.LISTENING else VoiceOrbView.Mode.IDLE
                caption = v.lastHeard
            }
            !v.error.isNullOrBlank() -> {
                mode = VoiceOrbView.Mode.ERROR
                caption = v.error
            }
            v.listening -> {
                mode = VoiceOrbView.Mode.LISTENING
                caption = ""
            }
            else -> {
                mode = VoiceOrbView.Mode.IDLE
                caption = ""
            }
        }
        orb.update(mode, caption, live, v.micLevel)
    }

    // ---------------------------------------------------------------- bubble

    private fun showBubble() {
        if (!attached || bubbleView != null) return
        val size = dp(58f)
        val sw = service.screenWidth.coerceAtLeast(1)
        val sh = service.screenHeight.coerceAtLeast(1)
        if (bubbleX < 0) {
            bubbleX = sw - size - dp(12f)
            bubbleY = (sh * 0.62f).toInt()
        }
        bubbleX = bubbleX.coerceIn(0, (sw - size).coerceAtLeast(0))
        bubbleY = bubbleY.coerceIn(dp(32f), (sh - size - dp(32f)).coerceAtLeast(dp(32f)))

        val container = FrameLayout(service).apply {
            background = ContextCompat.getDrawable(service, R.drawable.bg_bubble)
            contentDescription = "SkyDroid"
        }
        val icon = ImageView(service).apply {
            setImageResource(R.drawable.ic_sky_mark)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        container.addView(icon, FrameLayout.LayoutParams(dp(26f), dp(26f), Gravity.CENTER))
        container.setOnClickListener { openPanel("panel") }

        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            if (passThrough) baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else baseFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bubbleX
            y = bubbleY
            alpha = if (captureHidden) 0f else 1f
        }

        val touchSlop = ViewConfiguration.get(service).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        container.setOnTouchListener { v, ev ->
            val p = bubbleParams ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = p.x
                    startY = p.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!moved && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) moved = true
                    if (moved) {
                        val curW = service.screenWidth.coerceAtLeast(1)
                        val curH = service.screenHeight.coerceAtLeast(1)
                        p.x = (startX + dx.toInt()).coerceIn(0, (curW - size).coerceAtLeast(0))
                        p.y = (startY + dy.toInt()).coerceIn(dp(32f), (curH - size - dp(32f)).coerceAtLeast(dp(32f)))
                        bubbleX = p.x
                        bubbleY = p.y
                        try {
                            wm.updateViewLayout(v, p)
                        } catch (_: Throwable) {
                            // ignore
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved && ev.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(container, params)
        } catch (_: Throwable) {
            return
        }
        bubbleView = container
        bubbleParams = params
    }

    private fun hideBubble() {
        val v = bubbleView ?: return
        bubbleView = null
        bubbleParams = null
        try {
            wm.removeView(v)
        } catch (_: Throwable) {
            // ignore
        }
    }

    // ------------------------------------------------------------------- HUD

    private fun statusBarHeight(): Int {
        val resId = service.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) service.resources.getDimensionPixelSize(resId) else dp(26f)
    }

    private fun ensureHud() {
        if (!attached || hudView != null) return
        val ctx = service
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(6f), dp(8f), dp(6f))
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_hud)
            minimumHeight = dp(44f)
        }
        val dot = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF58E1FF.toInt())
            }
        }
        root.addView(dot, LinearLayout.LayoutParams(dp(9f), dp(9f)))

        val status = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(200f)
            setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD))
        }
        root.addView(
            status,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f)
            }
        )

        val latency = TextView(ctx).apply {
            setTextColor(0xFF58E1FF.toInt())
            textSize = 11f
            typeface = Typeface.MONOSPACE
            maxLines = 1
        }
        root.addView(
            latency,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f)
            }
        )

        val pause = ImageButton(ctx).apply {
            setBackgroundResource(R.drawable.bg_hud_button)
            setImageResource(R.drawable.ic_hud_pause)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            contentDescription = "إيقاف مؤقت"
            setOnClickListener { SkyCore.controller?.togglePause() }
        }
        root.addView(pause, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginStart = dp(6f) })

        val stop = ImageButton(ctx).apply {
            setBackgroundResource(R.drawable.bg_hud_button)
            setImageResource(R.drawable.ic_hud_stop)
            setColorFilter(0xFFFF6B7A.toInt())
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            contentDescription = "إيقاف المهمة"
            setOnClickListener { SkyCore.controller?.stopTask() }
        }
        root.addView(stop, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginStart = dp(4f) })

        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            if (passThrough) baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else baseFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarHeight() + dp(10f)
            alpha = if (captureHidden) 0f else 1f
        }
        try {
            wm.addView(root, params)
        } catch (_: Throwable) {
            return
        }
        hudView = root
        hudParams = params
        hudStatus = status
        hudLatency = latency
        hudDot = dot
        hudPause = pause
        hudStop = stop
    }

    private fun hideHud() {
        val v = hudView ?: return
        hudView = null
        hudParams = null
        hudStatus = null
        hudLatency = null
        hudDot = null
        hudPause = null
        hudStop = null
        try {
            wm.removeView(v)
        } catch (_: Throwable) {
            // ignore
        }
    }

    private fun onState(state: AgentUiState) {
        // When the minimal bottom voice orb is active, keep the screen clean: no bulky top HUD
        // bar. We still use hudHideJob as a short timer for terminal status flashes on the orb.
        if (prefs.showVoiceOrb) {
            hideHud()
            hudHideJob?.cancel()
            hudHideJob = null
            if (state.phase == AgentPhase.IDLE) effectView?.clearAll()
            if (state.phase.isTerminal && !state.noticeTitle.isNullOrBlank()) {
                hudHideJob = scope.launch {
                    delay(2400L)
                    hudHideJob = null
                    renderOrb()
                }
            }
            return
        }
        val show = state.phase.isActive || (state.phase.isTerminal && !state.noticeTitle.isNullOrBlank())
        if (!show) {
            hudHideJob?.cancel()
            hudHideJob = null
            hideHud()
            if (state.phase == AgentPhase.IDLE) effectView?.clearAll()
            return
        }
        ensureHud()
        val status = hudStatus ?: return
        status.text = state.statusLine.ifBlank { defaultStatus(state.phase) }
        val lat = state.lastLatencyMs
        hudLatency?.text = when {
            lat == null -> ""
            state.phase == AgentPhase.COMPLETED || state.phase == AgentPhase.CANCELLED ||
                state.phase == AgentPhase.ERROR || state.phase == AgentPhase.REFUSED || state.phase == AgentPhase.IDLE -> ""
            else -> "⚡${lat}ms"
        }
        val dotColor = when (state.phase) {
            AgentPhase.THINKING, AgentPhase.ACTING -> 0xFF58E1FF.toInt()
            AgentPhase.WAITING_CONFIRM, AgentPhase.WAITING_USER -> 0xFFFFC857.toInt()
            AgentPhase.PAUSED -> 0xFF9A7BFF.toInt()
            AgentPhase.COMPLETED -> 0xFF4ADE80.toInt()
            AgentPhase.ERROR, AgentPhase.REFUSED -> 0xFFFF6B7A.toInt()
            AgentPhase.CANCELLED -> 0xFF9AA4BF.toInt()
            else -> 0xFF58E1FF.toInt()
        }
        (hudDot?.background as? GradientDrawable)?.setColor(dotColor)

        val pausable = state.phase == AgentPhase.THINKING || state.phase == AgentPhase.ACTING || state.phase == AgentPhase.PAUSED
        hudPause?.visibility = if (pausable) View.VISIBLE else View.GONE
        hudPause?.setImageResource(if (state.phase == AgentPhase.PAUSED) R.drawable.ic_hud_play else R.drawable.ic_hud_pause)
        hudStop?.visibility = if (state.phase.isActive) View.VISIBLE else View.GONE

        hudHideJob?.cancel()
        hudHideJob = null
        if (state.phase.isTerminal) {
            hudHideJob = scope.launch {
                delay(3000L)
                hideHud()
            }
        }
    }

    private fun defaultStatus(phase: AgentPhase): String = when (phase) {
        AgentPhase.THINKING -> "أستجيب…"
        AgentPhase.ACTING -> "أنفّذ…"
        AgentPhase.WAITING_CONFIRM -> "بانتظار تأكيدك"
        AgentPhase.WAITING_USER -> "أحتاج مساعدتك"
        AgentPhase.PAUSED -> "متوقف مؤقتاً"
        AgentPhase.COMPLETED -> "تمت المهمة"
        AgentPhase.ERROR -> "حدث خطأ"
        AgentPhase.REFUSED -> "إجراء محظور"
        AgentPhase.CANCELLED -> "تم إيقاف المهمة"
        AgentPhase.IDLE -> "جاهز"
    }

    // --------------------------------------------------------------- effects

    private fun showEffects() {
        if (!attached) return
        if (effectView != null) return
        val view = EffectCanvasView(service)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = if (captureHidden) 0f else 1f
        }
        try {
            wm.addView(view, params)
        } catch (_: Throwable) {
            return
        }
        effectView = view
        effectParams = params
    }

    private fun removeEffects() {
        val v = effectView ?: return
        effectView = null
        effectParams = null
        try {
            wm.removeView(v)
        } catch (_: Throwable) {
            // ignore
        }
    }

    /** Glides the agent cursor to (x, y); optionally dims around [spotlight] and shows [label]. */
    fun moveCursorTo(x: Int, y: Int, durationMs: Long, spotlight: IntArray? = null, label: String? = null) {
        showEffects()
        val view = effectView ?: return
        val inset = dp(5f).toFloat()
        val rect = spotlight?.let {
            RectF(it[0] - inset, it[1] - inset, it[2] + inset, it[3] + inset)
        }
        view.focusTarget(x.toFloat(), y.toFloat(), rect, label, durationMs)
    }

    fun ripple(x: Int, y: Int, color: Int = EffectCanvasView.COLOR_CYAN) {
        showEffects()
        effectView?.ripple(x.toFloat(), y.toFloat(), color)
    }

    fun showLabel(text: String, x: Int, y: Int, durationMs: Long = 1400L) {
        showEffects()
        effectView?.labelAt(text, x.toFloat(), y.toFloat(), durationMs)
    }

    /** Clears spotlight/label/cursor, e.g. when waiting for the user or finishing. */
    fun clearTarget() {
        effectView?.clearSpotlight()
    }

    fun clearAllEffects() {
        effectView?.clearAll()
    }

    // ---------------------------------------------------------------- capture

    /**
     * Hides or restores all overlay windows by toggling their window alpha.
     * Called around every screenshot so our UI never appears in the pixels sent to Gemini.
     */
    fun setCaptureHidden(hidden: Boolean) {
        captureHidden = hidden
        val alpha = if (hidden) 0f else 1f
        val entries = listOfNotNull(
            bubbleView?.let { it to bubbleParams },
            hudView?.let { it to hudParams },
            orbView?.let { it to orbParams },
            effectView?.let { it to effectParams }
        )
        for ((view, params) in entries) {
            if (params == null) continue
            if (params.alpha == alpha) continue
            params.alpha = alpha
            try {
                wm.updateViewLayout(view, params)
            } catch (_: Throwable) {
                // ignore
            }
        }
    }

    /**
     * Temporarily makes the bubble and HUD non-touchable (FLAG_NOT_TOUCHABLE) so an injected
     * gesture can never land on our own controls instead of the target app underneath.
     */
    fun setActionPassThrough(enabled: Boolean) {
        if (passThrough == enabled) return
        passThrough = enabled
        val entries = listOfNotNull(
            bubbleView?.let { it to bubbleParams },
            hudView?.let { it to hudParams }
        )
        for ((view, params) in entries) {
            if (params == null) continue
            params.flags = if (enabled) {
                params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            try {
                wm.updateViewLayout(view, params)
            } catch (_: Throwable) {
                // ignore
            }
        }
    }

    // ------------------------------------------------------------------ panel

    fun openPanel(mode: String) {
        SkyCore.requestPanel(mode)
        try {
            val intent = Intent(service, PanelActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                putExtra(PanelActivity.EXTRA_MODE, mode)
            }
            service.startActivity(intent)
        } catch (_: Throwable) {
            // Opening the panel is best-effort; the HUD and bubble remain usable.
        }
    }
}
