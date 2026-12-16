package com.itszain.skydroid.agent

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.itszain.skydroid.api.NodeOption
import com.itszain.skydroid.service.SkyAccessibilityService
import java.util.Locale

data class UiNodeInfo(
    val index: Int,
    val id: String,
    val node: AccessibilityNodeInfo,
    val label: String,
    val className: String,
    val viewId: String,
    val bounds: Rect,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val enabled: Boolean,
    val password: Boolean,
    val textValue: String
) {
    val centerX: Int get() = bounds.centerX()
    val centerY: Int get() = bounds.centerY()

    fun role(): String = when {
        editable -> "input field"
        checkable -> "checkbox/switch"
        className.contains("Button", ignoreCase = true) -> "button"
        clickable -> "clickable control"
        longClickable -> "long-pressable control"
        scrollable -> "scrollable container"
        else -> "element"
    }

    fun flagsString(): String = buildList {
        if (clickable) add("clickable")
        if (longClickable) add("long-clickable")
        if (editable) add("editable")
        if (scrollable) add("scrollable")
        if (checkable) add(if (checked) "checked" else "unchecked")
        if (password) add("password")
        if (!enabled) add("disabled")
    }.joinToString(" ").ifEmpty { "non-clickable" }

    fun displayLabel(): String {
        val raw = label.ifBlank { if (editable) (viewId.ifBlank { "text field" }) else viewId.ifBlank { className.substringAfterLast('.') } }
        return raw.replace('\n', ' ').replace(Regex("\\s+"), " ").trim().take(64)
    }
}

data class TreeSnapshot(
    val packageName: String,
    val appLabel: String,
    val nodes: List<UiNodeInfo>,
    val contextLines: List<String>,
    val focusedFieldText: String,
    val visibleTexts: List<String>
)

class UiTreeReader(private val service: SkyAccessibilityService) {

    fun read(fastest: Boolean, screenW: Int, screenH: Int): TreeSnapshot {
        val root = service.topApplicationRoot()
        val wpkg = root?.packageName?.toString()?.takeIf { it.isNotBlank() }
        val pkg = wpkg ?: service.activeWindowPackage() ?: ""
        val appLabel = service.appLabel(pkg)
        if (root == null || pkg == service.packageName) {
            return TreeSnapshot(pkg, appLabel, emptyList(), emptyList(), "", emptyList())
        }

        val maxNodes = if (fastest) 44 else 72
        val candidates = ArrayList<UiNodeInfo>(96)
        val allTexts = LinkedHashSet<String>()
        val visibleTexts = ArrayList<String>()
        val contextOut = ArrayList<String>()
        var scanned = 0
        var lastIndex = 0
        var focusedFieldText = ""

        fun addContextText(raw: String?, bounds: Rect) {
            val text = clean(raw) ?: return
            if (text.length > 110 || allTexts.size >= 48) return
            if (allTexts.add(text)) {
                visibleTexts.add(text.take(110))
                if (allTexts.size <= 36) {
                    val cx = (bounds.centerX() * 1000f / screenW).toInt().coerceIn(0, 1000)
                    val cy = (bounds.centerY() * 1000f / screenH).toInt().coerceIn(0, 1000)
                    contextOut.add("\"${text.take(70)}\" @($cx,$cy)")
                }
            }
        }

        fun collectDescendantText(node: AccessibilityNodeInfo, depth: Int, limit: Int): String {
            if (depth > 5 || limit <= 0) return ""
            val parts = ArrayList<String>(limit)
            fun walk(n: AccessibilityNodeInfo, d: Int) {
                if (parts.size >= limit || d > 5) return
                clean(n.text?.toString())?.let { if (parts.size < limit) parts.add(it) }
                if (parts.size < limit) clean(n.contentDescription?.toString())?.let { parts.add(it) }
                val count = n.childCount.coerceAtMost(20)
                for (i in 0 until count) {
                    if (parts.size >= limit) break
                    n.getChild(i)?.let { walk(it, d + 1) }
                }
            }
            walk(node, depth)
            return parts.distinct().joinToString(" / ")
        }

        fun visit(node: AccessibilityNodeInfo, depth: Int, clickableAncestorBounds: Rect?) {
            if (depth > 60 || scanned >= 2600) return
            scanned++
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() <= 0 || bounds.height() <= 0) return
            // Ignore nodes fully off screen.
            if (bounds.right <= 0 || bounds.bottom <= 0 || bounds.left >= screenW || bounds.top >= screenH) return
            // Ignore our own overlays / package.
            val nodePkg = node.packageName?.toString()
            if (nodePkg == service.packageName) return

            val className = node.className?.toString().orEmpty()
            val viewId = node.viewIdResourceName?.substringAfterLast('/')?.take(40).orEmpty()
            val rawText = clean(node.text?.toString())
            val desc = clean(node.contentDescription?.toString())
            val hint = clean(node.hintText?.toString())
            val editable = node.isEditable || className.contains("EditText", ignoreCase = true)
            val password = node.isPassword
            val clickable = node.isClickable
            val longClickable = node.isLongClickable
            val scrollable = node.isScrollable
            val checkable = node.isCheckable
            val checked = node.isChecked
            val enabled = node.isEnabled

            if (node.isFocused && editable) {
                focusedFieldText = rawText.orEmpty()
            }

            if (!password && !rawText.isNullOrBlank()) {
                addContextText(rawText, bounds)
            } else if (!password && !desc.isNullOrBlank() && (clickable || checkable)) {
                addContextText(desc, bounds)
            }

            val interactive = clickable || longClickable || editable || scrollable || checkable
            val redundantByAncestor = clickable && !editable && clickableAncestorBounds != null &&
                overlapFraction(bounds, clickableAncestorBounds) >= 0.88f

            if (interactive && !redundantByAncestor && enabled) {
                var label = rawText.orEmpty()
                if (label.isBlank()) label = desc.orEmpty()
                if (label.isBlank() && editable) label = hint.orEmpty()
                if (label.isBlank() && clickable) label = collectDescendantText(node, 0, 2)
                if (label.isBlank() && desc.isNullOrBlank() && viewId.isNotBlank()) label = viewId
                val id = "n$lastIndex"
                val info = UiNodeInfo(
                    index = lastIndex,
                    id = id,
                    node = node,
                    label = label.take(72),
                    className = className,
                    viewId = viewId,
                    bounds = Rect(bounds),
                    clickable = clickable,
                    longClickable = longClickable,
                    editable = editable,
                    scrollable = scrollable,
                    checkable = checkable,
                    checked = checked,
                    enabled = enabled,
                    password = password,
                    textValue = rawText.orEmpty()
                )
                candidates.add(info)
                lastIndex++
            }

            val nextAncestorBounds = if ((clickable || checkable) && !editable && !scrollable) bounds else clickableAncestorBounds
            val count = node.childCount.coerceAtMost(80)
            for (i in 0 until count) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1, nextAncestorBounds)
                if (scanned >= 2600) break
            }
        }

        visit(root, 0, null)

        // Keep the most useful nodes if the screen is very dense, preserving traversal order.
        val kept = if (candidates.size <= maxNodes) candidates else {
            val top = candidates.sortedByDescending { score(it) }.take(maxNodes)
            val keepIds = top.map { it.index }.toHashSet()
            candidates.filter { it.index in keepIds }
        }

        return TreeSnapshot(
            packageName = pkg,
            appLabel = appLabel,
            nodes = kept,
            contextLines = contextOut.toList(),
            focusedFieldText = focusedFieldText,
            visibleTexts = visibleTexts.take(36)
        )
    }

    private fun score(n: UiNodeInfo): Int = buildList {
        if (n.editable) add(40)
        if (n.editable && n.node.isFocused) add(30)
        if (n.clickable) add(12)
        if (n.longClickable) add(4)
        if (n.scrollable) add(3)
        if (n.label.isNotBlank()) add(6)
        if (n.label.length in 1..28) add(2)
        if (n.className.contains("Button", ignoreCase = true)) add(8)
    }.sum()

    private fun clean(raw: String?): String? {
        if (raw == null) return null
        val s = raw.replace('\u200b', ' ').replace(Regex("\\s+"), " ").trim()
        return s.ifEmpty { null }
    }

    private fun overlapFraction(child: Rect, parent: Rect): Float {
        val interLeft = maxOf(child.left, parent.left)
        val interTop = maxOf(child.top, parent.top)
        val interRight = minOf(child.right, parent.right)
        val interBottom = minOf(child.bottom, parent.bottom)
        if (interRight <= interLeft || interBottom <= interTop) return 0f
        val interArea = (interRight - interLeft).toLong() * (interBottom - interTop).toLong()
        val childArea = child.width().toLong() * child.height().toLong()
        return if (childArea <= 0L) 0f else interArea.toFloat() / childArea.toFloat()
    }

    companion object {
        fun nodeOptions(nodes: List<UiNodeInfo>, screenW: Int, screenH: Int): List<NodeOption> =
            nodes.map { n ->
                val bx0 = (n.bounds.left * 1000f / screenW).toInt().coerceIn(0, 1000)
                val by0 = (n.bounds.top * 1000f / screenH).toInt().coerceIn(0, 1000)
                val bx1 = (n.bounds.right * 1000f / screenW).toInt().coerceIn(0, 1000)
                val by1 = (n.bounds.bottom * 1000f / screenH).toInt().coerceIn(0, 1000)
                val cx = (n.centerX * 1000f / screenW).toInt().coerceIn(0, 1000)
                val cy = (n.centerY * 1000f / screenH).toInt().coerceIn(0, 1000)
                val label = n.displayLabel().replace('"', '\'')
                val criteria = String.format(
                    Locale.US,
                    "Accessibility node %s: %s \"%s\" [%s]; center (%d,%d), box x%d-%d y%d-%d (0-1000).",
                    n.id, n.role(), label, n.flagsString(), cx, cy, bx0, bx1, by0, by1
                )
                val promptLine = String.format(
                    Locale.US,
                    "[%s] %s \"%s\" [%s] @center(%d,%d) box(%d,%d,%d,%d)",
                    n.id, n.className.substringAfterLast('.'), label, n.flagsString(), cx, cy, bx0, by0, bx1, by1
                )
                NodeOption(id = n.id, promptLine = promptLine, criteria = criteria)
            }
    }
}
