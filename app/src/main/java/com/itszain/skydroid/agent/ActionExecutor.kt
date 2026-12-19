package com.itszain.skydroid.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.itszain.skydroid.service.SkyAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlin.math.roundToInt

data class InputOutcome(
    val success: Boolean,
    val method: String = "",
    val failure: String? = null
)

class ActionExecutor(private val service: SkyAccessibilityService) {

    suspend fun tapPoint(x: Int, y: Int): Boolean {
        val px = x.coerceIn(1, service.screenWidth - 2).toFloat()
        val py = y.coerceIn(1, service.screenHeight - 2).toFloat()
        val path = Path().apply {
            moveTo(px, py)
            lineTo(px + 1f, py + 1f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 55L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatch(gesture)
    }

    suspend fun doubleTapPoint(x: Int, y: Int): Boolean {
        val first = tapPoint(x, y)
        delay(85L)
        return tapPoint(x, y) || first
    }

    suspend fun pinchZoom(zoomIn: Boolean): Boolean {
        val cx = (service.screenWidth / 2f).coerceAtLeast(100f)
        val cy = (service.screenHeight / 2f).coerceAtLeast(100f)
        val near = (minOf(service.screenWidth, service.screenHeight) * 0.08f).coerceIn(40f, 120f)
        val far = (minOf(service.screenWidth, service.screenHeight) * 0.30f).coerceIn(160f, 380f)
        val p1 = Path().apply {
            if (zoomIn) {
                moveTo(cx - near, cy)
                lineTo(cx - far, cy)
            } else {
                moveTo(cx - far, cy)
                lineTo(cx - near, cy)
            }
        }
        val p2 = Path().apply {
            if (zoomIn) {
                moveTo(cx + near, cy)
                lineTo(cx + far, cy)
            } else {
                moveTo(cx + far, cy)
                lineTo(cx + near, cy)
            }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, 260L))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, 260L))
            .build()
        return dispatch(gesture)
    }

    suspend fun longPressPoint(x: Int, y: Int, durationMs: Long = 700L): Boolean {
        val px = x.coerceIn(1, service.screenWidth - 2).toFloat()
        val py = y.coerceIn(1, service.screenHeight - 2).toFloat()
        val path = Path().apply {
            moveTo(px, py)
            lineTo(px + 1f, py + 1f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(450L, 1500L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatch(gesture)
    }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val sx = x1.coerceIn(1, service.screenWidth - 2).toFloat()
        val sy = y1.coerceIn(1, service.screenHeight - 2).toFloat()
        val ex = x2.coerceIn(1, service.screenWidth - 2).toFloat()
        val ey = y2.coerceIn(1, service.screenHeight - 2).toFloat()
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatch(gesture)
    }

    private suspend fun dispatch(gesture: GestureDescription): Boolean =
        withTimeoutOrNull(7000L) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { cont ->
                    val callback = object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                    val started = try {
                        service.dispatchGesture(gesture, callback, null)
                    } catch (_: Throwable) {
                        false
                    }
                    if (!started && cont.isActive) cont.resume(false)
                }
            }
        } ?: false

    /** Clicks via accessibility action when possible, falling back to a coordinate tap. */
    suspend fun clickNode(nodeInfo: UiNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = nodeInfo.node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable && current.isEnabled) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            current = try { current.parent } catch (_: Throwable) { null }
            depth++
        }
        return tapPoint(nodeInfo.centerX, nodeInfo.centerY)
    }

    suspend fun longClickNode(nodeInfo: UiNodeInfo): Boolean {
        val n = nodeInfo.node
        if ((n.isLongClickable || n.isClickable) && n.isEnabled) {
            if (n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
        }
        return longPressPoint(nodeInfo.centerX, nodeInfo.centerY)
    }

    suspend fun globalAction(action: Int): Boolean = try {
        service.performGlobalAction(action)
    } catch (_: Throwable) {
        false
    }

    suspend fun pressEnter(): Boolean {
        val focused = findFocusedInput()
        if (focused != null) {
            val ok = try {
                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Throwable) {
                false
            }
            if (ok) return true
        }
        // Try the focused window's root as a last resort.
        val root = service.rootInActiveWindow ?: return false
        return try {
            root.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Writes [text] into the target input. Tries direct ACTION_SET_TEXT on the editable node first,
     * then focuses by tapping and pastes/sets on the focused field.
     */
    suspend fun inputText(
        targetNode: UiNodeInfo?,
        fallbackEditable: UiNodeInfo?,
        x: Int,
        y: Int,
        text: String
    ): InputOutcome {
        val editable = when {
            targetNode?.editable == true -> targetNode
            fallbackEditable?.editable == true -> fallbackEditable
            else -> null
        }
        if (editable?.password == true) {
            return InputOutcome(false, failure = "لا يمكن لـ SkyDroid الكتابة في حقول كلمات المرور. اكتبها بنفسك.")
        }
        if (text.isEmpty()) return InputOutcome(false, failure = "النص المطلوب فارغ.")

        if (editable != null && editable.enabled) {
            if (setTextDirect(editable.node, text)) return InputOutcome(true, "set_text")
        }

        // Focus the field (tap the node, or the grid point) and try again on the focused element.
        if (targetNode != null) {
            if (targetNode.editable) {
                targetNode.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                tapPoint(targetNode.centerX, targetNode.centerY)
            } else {
                clickNode(targetNode)
            }
        } else {
            tapPoint(x, y)
        }

        // Slow devices can take a while to open the keyboard and move input focus; poll instead
        // of assuming a fixed delay is enough.
        val focused = waitForFocusedInput(2200L)
        if (focused != null) {
            if (focused.isPassword) return InputOutcome(false, failure = "لا يمكن لـ SkyDroid الكتابة في حقول كلمات المرور. اكتبها بنفسك.")
            if (setTextDirect(focused, text)) return InputOutcome(true, "focused_set_text")
            if (pasteInto(focused, text)) return InputOutcome(true, "focused_paste")
        }
        return InputOutcome(false, failure = "تعذّر التركيز على حقل الكتابة. جرّب النقر على الحقل أولاً.")
    }

    private suspend fun waitForFocusedInput(timeoutMs: Long): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            findFocusedInput()?.let { return it }
            if (SystemClock.uptimeMillis() >= deadline) return null
            delay(140L)
        }
    }

    private fun setTextDirect(node: AccessibilityNodeInfo, text: String): Boolean {
        return try {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Throwable) {
            false
        }
    }

    private fun pasteInto(node: AccessibilityNodeInfo, text: String): Boolean {
        return try {
            val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SkyDroid", text))
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Throwable) {
            false
        }
    }

    fun findFocusedInput(): AccessibilityNodeInfo? {
        try {
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { if (it.isEditable) return it }
        } catch (_: Throwable) {
            // fall through
        }
        // Check all windows, including IME-adjacent windows that rootInActiveWindow may miss.
        try {
            for (w in service.windows ?: emptyList<AccessibilityWindowInfo>()) {
                val root = w.root ?: continue
                if (root.packageName?.toString() == service.packageName) continue
                findByPredicate(root) { it.isFocused && (it.isEditable || it.className?.toString()?.contains("EditText", true) == true) }?.let { return it }
            }
        } catch (_: Throwable) {
            // ignore
        }
        return null
    }

    private fun findByPredicate(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 900) {
            visited++
            val n = queue.removeFirst()
            if (predicate(n)) return n
            val count = n.childCount.coerceAtMost(60)
            for (i in 0 until count) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    /** Picks the editable node nearest to a point (used when the model targeted a grid cell over an input). */
    fun nearestEditable(nodes: List<UiNodeInfo>, x: Int, y: Int): UiNodeInfo? {
        val editable = nodes.filter { it.editable && it.enabled && !it.password }
        if (editable.isEmpty()) return null
        editable.firstOrNull { it.bounds.contains(x, y) }?.let { return it }
        return editable.minByOrNull { n ->
            val dx = (n.centerX - x).toDouble()
            val dy = (n.centerY - y).toDouble()
            hypot(dx, dy)
        }?.takeIf { n ->
            val insideOrNear = n.bounds.left - 40 <= x && x <= n.bounds.right + 40 &&
                n.bounds.top - 40 <= y && y <= n.bounds.bottom + 40
            insideOrNear || statusBarAdjustedDistance(n, x, y) < 140
        }
    }

    private fun statusBarAdjustedDistance(n: UiNodeInfo, x: Int, y: Int): Double {
        val dx = (n.centerX - x).toDouble()
        val dy = (n.centerY - y).toDouble()
        return hypot(dx, dy)
    }
}
