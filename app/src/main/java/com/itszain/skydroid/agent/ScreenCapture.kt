package com.itszain.skydroid.agent

import android.graphics.Bitmap
import android.util.Base64
import com.itszain.skydroid.service.SkyAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class FrameSignature(
    val samples: IntArray
) {
    fun changedFrom(other: FrameSignature?): Boolean {
        if (other == null || other.samples.size != samples.size) return true
        var changed = 0
        var sumDiff = 0L
        for (i in samples.indices) {
            val d = abs(samples[i] - other.samples[i])
            sumDiff += d
            if (d > 22) changed++
        }
        val fraction = changed.toFloat() / samples.size.coerceAtLeast(1)
        val mean = sumDiff.toFloat() / samples.size.coerceAtLeast(1)
        return fraction > 0.012f || mean > 2.2f
    }

    /**
     * Quantized fingerprint used by the loop detector: identical layouts with small text changes
     * (a wizard step, a counter) hash the same, so the engine can recognise returning screens.
     */
    fun coarseHash(): Long {
        var h = 1125899906842597L
        for (s in samples) {
            h = 31L * h + (s shr 4)
        }
        return h
    }
}

data class CapturedFrame(
    val width: Int,
    val height: Int,
    val jpegBase64: String,
    val tree: TreeSnapshot,
    val signature: FrameSignature,
    val capturedAtMs: Long
)

sealed class CaptureResult {
    data class Success(val frame: CapturedFrame) : CaptureResult()
    data class Failure(val secure: Boolean, val code: Int) : CaptureResult()
}

class FrameGrabber(
    private val service: SkyAccessibilityService,
    private val treeReader: UiTreeReader
) {
    /**
     * Captures a fresh screenshot and reads the UI tree.
     * [beforeShot] is invoked right before every screenshot attempt (used to hide our overlays by
     * setting their window alpha to 0), and [afterShot] is always invoked afterwards.
     */
    suspend fun capture(
        fastest: Boolean,
        beforeShot: suspend () -> Unit,
        afterShot: suspend () -> Unit
    ): CaptureResult {
        var outcome: com.itszain.skydroid.service.ScreenshotOutcome? = null
        var attempts = 0
        while (attempts < 3) {
            if (attempts > 0) delay(if (fastest) 240L else 320L)
            beforeShot()
            try {
                outcome = service.captureScreenBitmap()
            } finally {
                afterShot()
            }
            val o = outcome
            if (o != null && o.bitmap != null) break
            // A secure window will not go away by retrying quickly; other errors are transient.
            if (o != null && !o.isTransient) break
            attempts++
        }
        val o = outcome
        val bitmap = o?.bitmap
        if (o == null || bitmap == null) {
            return CaptureResult.Failure(secure = o?.isSecure == true, code = o?.errorCode ?: -1)
        }
        val (w, h, encoded, sig) = withContext(Dispatchers.Default) {
            val bw = bitmap.width
            val bh = bitmap.height
            val enc = encodeForModel(bitmap, fastest)
            val s = signature(bitmap)
            bitmap.recycle()
            EncodedFrame(bw, bh, enc, s)
        }
        val tree = withContext(Dispatchers.Main) { treeReader.read(fastest, w, h) }
        return CaptureResult.Success(
            CapturedFrame(
                width = w,
                height = h,
                jpegBase64 = encoded,
                tree = tree,
                signature = sig,
                capturedAtMs = System.currentTimeMillis()
            )
        )
    }

    private data class EncodedFrame(
        val width: Int,
        val height: Int,
        val jpegBase64: String,
        val signature: FrameSignature
    )

    companion object {
        fun encodeForModel(src: Bitmap, fastest: Boolean): String {
            val maxDim = if (fastest) 640 else 960
            val quality = if (fastest) 55 else 70
            val w = src.width
            val h = src.height
            val longest = max(w, h)
            val bitmap = if (longest > maxDim) {
                val scale = maxDim.toFloat() / longest
                val nw = (w * scale).roundToInt().coerceAtLeast(2)
                val nh = (h * scale).roundToInt().coerceAtLeast(2)
                Bitmap.createScaledBitmap(src, nw, nh, true)
            } else {
                src
            }
            val out = ByteArrayOutputStream(128 * 1024)
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (bitmap !== src) bitmap.recycle()
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }

        /** 16x16 luminance samples over the main content area (ignores status/navigation bars). */
        fun signature(src: Bitmap): FrameSignature {
            val w = src.width
            val h = src.height
            val top = (h * 0.045f).roundToInt()
            val bottom = (h * 0.955f).roundToInt().coerceAtLeast(top + 1)
            val cropH = bottom - top
            val samples = IntArray(256)
            for (ry in 0 until 16) {
                for (rx in 0 until 16) {
                    val x = ((rx + 0.5f) * w / 16f).toInt().coerceIn(0, w - 1)
                    val y = (top + (ry + 0.5f) * cropH / 16f).toInt().coerceIn(0, h - 1)
                    val p = src.getPixel(x, y)
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    samples[ry * 16 + rx] = (r * 77 + g * 150 + b * 29) shr 8
                }
            }
            return FrameSignature(samples)
        }
    }
}
