package com.itszain.skydroid.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen, non-touchable overlay that draws SkyDroid's agent presence:
 * a gliding cursor dot, a dimmed spotlight around the target, tap ripples and short action labels.
 * It is drawn in the accessibility overlay layer and is hidden (window alpha = 0) while a
 * screenshot is taken so it never leaks into the pixels sent to Gemini.
 */
@SuppressLint("ViewConstructor")
class EffectCanvasView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private fun dp(v: Float): Float = v * density

    // Dim scrim around the spotlight
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }
    private val spotFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val spotGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(8f)
        color = COLOR_CYAN
    }
    private val spotStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
        color = COLOR_CYAN
    }
    private val spotCorner = dp(16f)

    // Agent cursor
    private val cursorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_CYAN
    }
    private val cursorBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF0C1428.toInt()
    }
    private val cursorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        color = COLOR_CYAN
    }
    private val cursorDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val cursorGradientRadius = dp(26f)
    private val cursorGradient: android.graphics.RadialGradient by lazy {
        android.graphics.RadialGradient(
            0f, 0f, cursorGradientRadius,
            intArrayOf(0x9958E1FF.toInt(), 0x3358E1FF, 0x0058E1FF),
            floatArrayOf(0f, 0.55f, 1f),
            android.graphics.Shader.TileMode.CLAMP
        )
    }

    // Ripple
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    // Action label pill
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xEB0B1226.toInt()
    }
    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        color = 0x8858E1FF.toInt()
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = scaledDensity * 13.5f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val labelRect = RectF()

    // Cursor state
    private var cursorVisible = false
    private var cursorX = 0f
    private var cursorY = 0f
    private var cursorFromX = 0f
    private var cursorFromY = 0f
    private var cursorAnimStart = 0L
    private var cursorAnimDur = 0L
    private var cursorShowAt = 0L

    // Spotlight state
    private var spotRect: RectF? = null
    private var spotStart = 0L
    private var spotUntil = 0L

    // Ripple state
    private var rippleActive = false
    private var rippleX = 0f
    private var rippleY = 0f
    private var rippleStart = 0L
    private var rippleColor = COLOR_CYAN

    // Label state
    private var labelText = ""
    private var labelX = 0f
    private var labelY = 0f
    private var labelStart = 0L
    private var labelUntil = 0L

    private val rippleDuration = 520L
    private val cursorSize = dp(13f)

    /** Glides the cursor to (x, y) and optionally spotlights [spotlight] with a label. */
    fun focusTarget(x: Float, y: Float, spotlight: RectF?, label: String?, durationMs: Long) {
        val now = SystemClock.uptimeMillis()
        if (cursorVisible) {
            cursorFromX = cursorX
            cursorFromY = cursorY
        } else {
            cursorFromX = x
            cursorFromY = y
            cursorShowAt = now
        }
        cursorX = x
        cursorY = y
        cursorVisible = true
        cursorAnimStart = now
        cursorAnimDur = durationMs.coerceIn(0L, 750L)
        if (spotlight != null) {
            spotRect = RectF(spotlight)
            spotStart = now
            spotUntil = now + 2300L
        } else {
            spotRect = null
        }
        if (!label.isNullOrBlank()) {
            labelText = label
            labelX = x
            labelY = y
            labelStart = now
            labelUntil = now + 1900L
        } else {
            labelText = ""
        }
        invalidate()
    }

    fun ripple(x: Float, y: Float, color: Int = COLOR_CYAN) {
        rippleX = x
        rippleY = y
        rippleColor = color
        rippleStart = SystemClock.uptimeMillis()
        rippleActive = true
        invalidate()
    }

    fun labelAt(text: String, x: Float, y: Float, durationMs: Long = 1300L) {
        if (text.isBlank()) return
        val now = SystemClock.uptimeMillis()
        labelText = text
        labelX = x
        labelY = y
        labelStart = now
        labelUntil = now + durationMs.coerceIn(400L, 5000L)
        invalidate()
    }

    /** Clears the spotlight/label but leaves the cursor where it is. */
    fun clearSpotlight() {
        spotRect = null
        labelText = ""
        if (!rippleActive) cursorVisible = false
        invalidate()
    }

    fun clearAll() {
        cursorVisible = false
        spotRect = null
        rippleActive = false
        labelText = ""
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val w = width.toFloat()
        val h = height.toFloat()
        var more = false

        // 1. Spotlight: dim everything outside the target rect.
        val sr = spotRect
        if (sr != null) {
            if (now >= spotUntil) {
                spotRect = null
            } else {
                val fadeIn = ((now - spotStart) / 130f).coerceIn(0f, 1f)
                val fadeOut = ((spotUntil - now) / 260f).coerceIn(0f, 1f)
                val a = min(fadeIn, fadeOut)
                val dimAlpha = (150f * a).toInt().coerceIn(0, 255)
                val left = sr.left.coerceIn(0f, w)
                val right = sr.right.coerceIn(0f, w)
                val top = sr.top.coerceIn(0f, h)
                val bottom = sr.bottom.coerceIn(0f, h)
                if (top > 0f) {
                    scrimPaint.alpha = dimAlpha
                    canvas.drawRect(0f, 0f, w, top, scrimPaint)
                }
                if (bottom < h) {
                    scrimPaint.alpha = dimAlpha
                    canvas.drawRect(0f, bottom, w, h, scrimPaint)
                }
                if (left > 0f && bottom > top) {
                    scrimPaint.alpha = dimAlpha
                    canvas.drawRect(0f, top, left, bottom, scrimPaint)
                }
                if (right < w && bottom > top) {
                    scrimPaint.alpha = dimAlpha
                    canvas.drawRect(right, top, w, bottom, scrimPaint)
                }
                spotFillPaint.alpha = (24f * a).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(sr, spotCorner, spotCorner, spotFillPaint)
                spotGlowPaint.alpha = (80f * a).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(sr, spotCorner, spotCorner, spotGlowPaint)
                spotStrokePaint.alpha = (240f * a).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(sr, spotCorner, spotCorner, spotStrokePaint)
                more = true
            }
        }

        // 2. Ripple.
        if (rippleActive) {
            val p = ((now - rippleStart).toFloat() / rippleDuration).coerceIn(0f, 1f)
            if (p >= 1f) {
                rippleActive = false
            } else {
                val ease = 1f - (1f - p) * (1f - p) * (1f - p)
                val radius = dp(8f) + dp(38f) * ease
                ripplePaint.color = rippleColor
                ripplePaint.alpha = ((1f - p) * 230f).toInt().coerceIn(0, 255)
                ripplePaint.strokeWidth = dp(3.2f) * (1f - 0.55f * p)
                canvas.drawCircle(rippleX, rippleY, radius, ripplePaint)
                more = true
            }
        }

        // 3. Cursor.
        if (cursorVisible) {
            var cx = cursorX
            var cy = cursorY
            if (cursorAnimDur > 0L) {
                val p = ((now - cursorAnimStart).toFloat() / cursorAnimDur.toFloat()).coerceIn(0f, 1f)
                val ease = 1f - (1f - p) * (1f - p) * (1f - p)
                cx = cursorFromX + (cursorX - cursorFromX) * ease
                cy = cursorFromY + (cursorY - cursorFromY) * ease
                if (p < 1f) more = true
            }
            val appear = ((now - cursorShowAt) / 110f).coerceIn(0f, 1f)

            // Halo
            canvas.save()
            canvas.translate(cx, cy)
            cursorHaloPaint.shader = cursorGradient
            cursorHaloPaint.alpha = (210f * appear).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, cursorGradientRadius, cursorHaloPaint)
            canvas.restore()

            // Body + ring + center dot
            cursorBodyPaint.alpha = (235f * appear).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, cursorSize, cursorBodyPaint)
            cursorRingPaint.alpha = (255f * appear).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, cursorSize, cursorRingPaint)
            cursorDotPaint.alpha = (255f * appear).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, cursorSize * 0.34f, cursorDotPaint)
        }

        // 4. Action label pill.
        if (labelText.isNotEmpty()) {
            if (now >= labelUntil) {
                labelText = ""
            } else {
                val fadeIn = ((now - labelStart) / 110f).coerceIn(0f, 1f)
                val fadeOut = ((labelUntil - now) / 220f).coerceIn(0f, 1f)
                val a = min(fadeIn, fadeOut)
                drawLabel(canvas, w, h, a)
                more = true
            }
        }

        if (more) postInvalidateOnAnimation()
    }

    private fun drawLabel(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val padH = dp(12f)
        val padV = dp(7f)
        val textWidth = labelTextPaint.measureText(labelText)
        val fm = labelTextPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val pillW = textWidth + padH * 2
        val pillH = textHeight + padV * 2
        val margin = dp(10f)

        var left = labelX - pillW / 2f
        left = left.coerceIn(margin, max(margin, w - pillW - margin))

        val sr = spotRect
        var top: Float = when {
            sr != null && sr.bottom + dp(12f) + pillH < h - margin -> sr.bottom + dp(12f)
            sr != null && sr.top - dp(12f) - pillH > margin -> sr.top - dp(12f) - pillH
            labelY - dp(46f) - pillH > margin -> labelY - dp(46f) - pillH
            else -> (labelY + dp(42f)).coerceAtMost(h - pillH - margin)
        }
        top = top.coerceIn(margin, max(margin, h - pillH - margin))
        labelRect.set(left, top, left + pillW, top + pillH)

        labelBgPaint.alpha = (235f * alpha).toInt().coerceIn(0, 255)
        labelBorderPaint.alpha = (140f * alpha).toInt().coerceIn(0, 255)
        labelTextPaint.alpha = (255f * alpha).toInt().coerceIn(0, 255)
        val radius = pillH / 2f
        canvas.drawRoundRect(labelRect, radius, radius, labelBgPaint)
        canvas.drawRoundRect(labelRect, radius, radius, labelBorderPaint)
        val baseline = top + padV - fm.ascent
        canvas.drawText(labelText, left + padH, baseline, labelTextPaint)
    }

    companion object {
        const val COLOR_CYAN = 0xFF58E1FF.toInt()
        const val COLOR_AMBER = 0xFFFFC857.toInt()
        const val COLOR_GREEN = 0xFF4ADE80.toInt()
        const val COLOR_RED = 0xFFFF6B7A.toInt()
    }
}
