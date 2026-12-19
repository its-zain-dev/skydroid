package com.itszain.skydroid.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Compact, click-free bottom floating circle (orb) inspired by Freefall's `BuddyView` and
 * `SpeechBubble`.
 *
 * Always hosted inside a `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` accessibility overlay window
 * so touches pass straight through to the app underneath. Displays:
 *  - a small glowing 50 dp circle at bottom-center with live microphone-level rings;
 *  - a sleek 1-2 line floating caption pill right above it showing the live text you're saying
 *    (or a brief action status while executing); nothing else covers the screen.
 */
@SuppressLint("ViewConstructor")
class VoiceOrbView(context: Context) : View(context) {

    enum class Mode { IDLE, LISTENING, SPEAKING, WORKING, WAITING, DONE, ERROR }

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private fun dp(v: Float): Float = v * density

    private val orbRadius = dp(24f)
    private val ringMaxExtra = dp(18f)
    private val bottomPadding = dp(10f)
    private val pillGap = dp(10f)
    private val pillPadH = dp(14f)
    private val pillPadV = dp(7f)
    private val topClearance = dp(8f)

    private var mode: Mode = Mode.IDLE
    private var caption: String = ""
    private var isLiveTranscript: Boolean = false
    private var targetMicLevel: Float = 0f
    private var smoothedMicLevel: Float = 0f
    private var lastFrameMs: Long = 0L

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.0f)
        color = Color.WHITE
    }
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.6f)
        strokeCap = Paint.Cap.ROUND
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
    }
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE60B1226.toInt()
    }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
    }
    private val captionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = scaledDensity * 13.5f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val pillRect = RectF()
    private val arcRect = RectF()

    private val animTick = object : Runnable {
        override fun run() {
            invalidate()
            if (isAttachedToWindow && shouldAnimate()) {
                postOnAnimation(this)
            }
        }
    }

    fun update(
        newMode: Mode,
        newCaption: String,
        liveTranscript: Boolean,
        micLevel: Float
    ) {
        val changed = mode != newMode ||
            caption != newCaption ||
            isLiveTranscript != liveTranscript
        mode = newMode
        caption = newCaption.trim()
        isLiveTranscript = liveTranscript
        targetMicLevel = micLevel.coerceIn(0f, 1f)
        if (changed) requestLayout()
        invalidate()
        removeCallbacks(animTick)
        if (isAttachedToWindow && shouldAnimate()) {
            postOnAnimation(animTick)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrameMs = SystemClock.uptimeMillis()
        if (shouldAnimate()) postOnAnimation(animTick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(animTick)
        super.onDetachedFromWindow()
    }

    private fun shouldAnimate(): Boolean =
        mode == Mode.LISTENING || mode == Mode.SPEAKING || mode == Mode.WORKING || mode == Mode.WAITING || smoothedMicLevel > 0.01f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(dp(120f).toInt())
        val pillAreaH = if (caption.isNotEmpty()) {
            val layout = buildLayout((maxWidth - dp(56f)).toInt().coerceAtLeast(dp(80f).toInt()))
            layout.height + (pillPadV * 2f).toInt() + pillGap.toInt()
        } else {
            0
        }
        val orbAreaH = (orbRadius * 2f + ringMaxExtra * 2f + bottomPadding).toInt()
        val totalH = (topClearance + pillAreaH + orbAreaH).toInt()
        setMeasuredDimension(maxWidth, totalH)
    }

    private fun buildLayout(maxTextWidth: Int): StaticLayout {
        val text = if (caption.length > 160) "…" + caption.takeLast(159) else caption
        return StaticLayout.Builder.obtain(text, 0, text.length, captionPaint, maxTextWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.START)
            .build()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs).coerceIn(1L, 80L)) / 1000f
        lastFrameMs = now
        val lerpRate = if (targetMicLevel > smoothedMicLevel) 16f else 6f
        smoothedMicLevel += (targetMicLevel - smoothedMicLevel) * (lerpRate * dt).coerceIn(0f, 1f)

        val cx = width / 2f
        val orbCy = height - bottomPadding - ringMaxExtra - orbRadius
        val breath = (0.5f + 0.5f * sin(now / 900.0)).toFloat()
        val accent = accentColor()

        // 1. Live text caption pill above the circle (hidden when idle & silent).
        if (caption.isNotEmpty()) {
            val maxTextW = (width - dp(56f)).toInt().coerceAtLeast(dp(80f).toInt())
            val layout = buildLayout(maxTextW)
            var contentW = 0f
            for (i in 0 until layout.lineCount) {
                contentW = maxOf(contentW, layout.getLineWidth(i))
            }
            val pillW = (contentW + pillPadH * 2f).coerceIn(dp(64f), (width - dp(28f)).coerceAtLeast(dp(64f)))
            val pillH = layout.height + pillPadV * 2f
            val pillBottom = orbCy - orbRadius - dp(10f)
            val pillTop = pillBottom - pillH
            pillRect.set(cx - pillW / 2f, pillTop, cx + pillW / 2f, pillBottom)

            val corner = pillH / 2f
            pillBgPaint.color = if (mode == Mode.ERROR) 0xEB2A0E16.toInt() else 0xE60B1226.toInt()
            pillBorderPaint.color = when {
                isLiveTranscript -> 0xB358E1FF.toInt()
                mode == Mode.DONE -> 0x994ADE80.toInt()
                mode == Mode.ERROR -> 0x99FF6B7A.toInt()
                mode == Mode.WAITING -> 0x99FFC857.toInt()
                else -> 0x6658E1FF.toInt()
            }
            canvas.drawRoundRect(pillRect, corner, corner, pillBgPaint)
            canvas.drawRoundRect(pillRect, corner, corner, pillBorderPaint)

            val textX = pillRect.centerX() - layout.width / 2f
            val textY = pillTop + pillPadV
            canvas.save()
            canvas.translate(textX, textY)
            layout.draw(canvas)
            canvas.restore()

            // Subtle blinking transcript indicator dot on live speech.
            if (isLiveTranscript && (now / 420L) % 2L == 0L) {
                glyphPaint.color = accent
                canvas.drawCircle(pillRect.right - dp(9f), pillRect.top + dp(9f), dp(2.3f), glyphPaint)
            }
        }

        // 2. Soft radial glow under the circle.
        val glowR = orbRadius + dp(10f) + smoothedMicLevel * dp(10f) + breath * dp(2.5f)
        glowPaint.shader = RadialGradient(
            cx, orbCy, glowR,
            intArrayOf(withAlpha(accent, 0x66), withAlpha(accent, 0x1F), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, orbCy, glowR, glowPaint)

        // 3. Concentric reactive mic-level rings (Freefall BuddyView style).
        if (mode == Mode.LISTENING || mode == Mode.SPEAKING) {
            val lv = smoothedMicLevel
            val r1 = orbRadius + dp(2.5f) + lv * dp(10f) + (if (mode == Mode.LISTENING) breath * dp(2.5f) else 0f)
            ringPaint.strokeWidth = dp(1.8f)
            ringPaint.color = withAlpha(accent, (95 + (lv * 130)).toInt().coerceIn(70, 225))
            canvas.drawCircle(cx, orbCy, r1, ringPaint)

            if (lv > 0.08f || mode == Mode.SPEAKING) {
                val r2 = orbRadius + dp(8f) + lv * dp(15f)
                ringPaint.strokeWidth = dp(1.2f)
                ringPaint.color = withAlpha(accent, (35 + (lv * 95)).toInt().coerceIn(25, 130))
                canvas.drawCircle(cx, orbCy, r2, ringPaint)
            }
        }

        // 4. Main floating circle body.
        val scale = 1f + 0.04f * breath + 0.08f * smoothedMicLevel
        val r = orbRadius * scale
        val c1 = when (mode) {
            Mode.DONE -> 0xFF22C55E.toInt()
            Mode.ERROR -> 0xFFEF4444.toInt()
            Mode.WAITING -> 0xFFF59E0B.toInt()
            Mode.WORKING -> 0xFF7C3AED.toInt()
            Mode.SPEAKING -> 0xFF06B6D4.toInt()
            Mode.LISTENING -> 0xFF0EA5E9.toInt()
            Mode.IDLE -> 0xFF1E293B.toInt()
        }
        val c2 = when (mode) {
            Mode.DONE -> 0xFF0D9488.toInt()
            Mode.ERROR -> 0xFF9F1239.toInt()
            Mode.WAITING -> 0xFFD97706.toInt()
            Mode.WORKING -> 0xFF06B6D4.toInt()
            Mode.SPEAKING -> 0xFF8B5CF6.toInt()
            Mode.LISTENING -> 0xFF6366F1.toInt()
            Mode.IDLE -> 0xFF0F172A.toInt()
        }
        bodyPaint.shader = LinearGradient(
            cx - r, orbCy - r, cx + r, orbCy + r,
            c1, c2, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, orbCy, r, bodyPaint)

        // Crisp translucent outer rim.
        rimPaint.color = withAlpha(Color.WHITE, if (mode == Mode.IDLE) 120 else 225)
        canvas.drawCircle(cx, orbCy, r - dp(1f), rimPaint)

        // 5. Rotating shimmer arc while working/thinking.
        if (mode == Mode.WORKING) {
            val angle = ((now % 1100L) / 1100f) * 360f
            val arcR = r + dp(4.5f)
            arcRect.set(cx - arcR, orbCy - arcR, cx + arcR, orbCy + arcR)
            shimmerPaint.shader = SweepGradient(
                cx, orbCy,
                intArrayOf(Color.TRANSPARENT, 0xFF58E1FF.toInt(), Color.WHITE, Color.TRANSPARENT),
                floatArrayOf(0f, 0.35f, 0.55f, 0.85f)
            )
            canvas.save()
            canvas.rotate(angle, cx, orbCy)
            canvas.drawArc(arcRect, 0f, 260f, false, shimmerPaint)
            canvas.restore()
        }

        // 6. Inner minimal glyph (sound bars / status symbol).
        glyphPaint.color = Color.WHITE
        when (mode) {
            Mode.LISTENING, Mode.SPEAKING -> {
                val barW = dp(3.0f)
                val gap = dp(4.8f)
                val t = now / 170.0
                for (idx in -1..1) {
                    val phase = t + idx * 1.1
                    val wave = (0.35 + 0.65 * (0.5 + 0.5 * sin(phase))).toFloat()
                    val centerBias = if (idx == 0) 1.0f else 0.72f
                    val barH = dp(6f) + (smoothedMicLevel * dp(11f) + dp(2.5f)) * wave * centerBias
                    val bx = cx + idx * gap
                    canvas.drawRoundRect(
                        bx - barW / 2f,
                        orbCy - barH / 2f,
                        bx + barW / 2f,
                        orbCy + barH / 2f,
                        barW / 2f,
                        barW / 2f,
                        glyphPaint
                    )
                }
            }
            Mode.WORKING -> {
                // Orbiting subtle trio of dots.
                val rad = dp(7.5f)
                val base = (now / 260.0)
                for (i in 0 until 3) {
                    val a = base + i * (2.0 * PI / 3.0)
                    val dx = (cos(a) * rad).toFloat()
                    val dy = (sin(a) * rad).toFloat()
                    glyphPaint.alpha = 180 + i * 25
                    canvas.drawCircle(cx + dx, orbCy + dy, dp(2.4f), glyphPaint)
                }
                glyphPaint.alpha = 255
            }
            Mode.WAITING -> {
                val w = dp(3.2f)
                val h = dp(12f)
                canvas.drawRoundRect(cx - dp(4.5f), orbCy - h / 2f, cx - dp(4.5f) + w, orbCy + h / 2f, dp(1.5f), dp(1.5f), glyphPaint)
                canvas.drawRoundRect(cx + dp(1.3f), orbCy - h / 2f, cx + dp(1.3f) + w, orbCy + h / 2f, dp(1.5f), dp(1.5f), glyphPaint)
            }
            Mode.DONE -> {
                glyphPaint.style = Paint.Style.STROKE
                glyphPaint.strokeWidth = dp(2.8f)
                glyphPaint.strokeJoin = Paint.Join.ROUND
                val p = android.graphics.Path().apply {
                    moveTo(cx - dp(7f), orbCy + dp(0.5f))
                    lineTo(cx - dp(2f), orbCy + dp(5.5f))
                    lineTo(cx + dp(7.5f), orbCy - dp(5f))
                }
                canvas.drawPath(p, glyphPaint)
                glyphPaint.style = Paint.Style.FILL
            }
            Mode.ERROR -> {
                glyphPaint.style = Paint.Style.FILL
                canvas.drawRoundRect(cx - dp(1.8f), orbCy - dp(7.5f), cx + dp(1.8f), orbCy + dp(1.5f), dp(1.5f), dp(1.5f), glyphPaint)
                canvas.drawCircle(cx, orbCy + dp(5.8f), dp(2.0f), glyphPaint)
            }
            Mode.IDLE -> {
                glyphPaint.alpha = 160
                canvas.drawCircle(cx, orbCy, dp(4.5f), glyphPaint)
                glyphPaint.alpha = 255
            }
        }
    }

    private fun accentColor(): Int = when (mode) {
        Mode.DONE -> 0xFF4ADE80.toInt()
        Mode.ERROR -> 0xFFFF6B7A.toInt()
        Mode.WAITING -> 0xFFFFC857.toInt()
        Mode.WORKING -> 0xFF9A7BFF.toInt()
        Mode.SPEAKING -> 0xFF58E1FF.toInt()
        Mode.LISTENING -> 0xFF38BDF8.toInt()
        Mode.IDLE -> 0xFF64748B.toInt()
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
