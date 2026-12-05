package com.skat.coupondash

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.skat.coupondash.core.LabelMatch

/**
 * Reads the foreground app's accessibility tree and taps the node whose text matches.
 *
 * Deliberately passive: no event subscriptions are acted on, no screen content leaves the device,
 * and every action is bounded (node cap, depth cap, tap cap enforced by the caller).
 */
class ClickService : AccessibilityService() {

    data class TapOutcome(
        val tapped: Boolean,
        val matched: String?,
        val how: String,
        val reason: String
    )

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Polling on a schedule is more predictable than reacting to every content change.
    }

    override fun onInterrupt() = Unit

    fun isReady(): Boolean = rootInActiveWindow != null

    /** Visible labels, for the dry-run report. Bounded and de-duplicated. */
    fun screenLabels(limit: Int = 40): List<String> {
        val seen = LinkedHashSet<String>()
        for (n in nodes()) {
            val label = labelOf(n)
            if (label.isNotBlank()) seen.add(label)
            if (seen.size >= limit) break
        }
        return seen.toList()
    }

    private fun visibleLabels(): List<String> = nodes().mapNotNull { n ->
        labelOf(n).takeIf { it.isNotBlank() }
    }

    /** Returns the first stop keyword currently on screen, if any. */
    fun findAny(keywords: List<String>): String? = LabelMatch.firstHit(visibleLabels(), keywords)

    fun tapByKeywords(keywords: List<String>, maxDepth: Int): TapOutcome {
        if (keywords.isEmpty()) return TapOutcome(false, null, "none", "策略没有可点文案")
        val all = nodes()
        if (all.isEmpty()) return TapOutcome(false, null, "none", "无法读取当前界面（无障碍权限或窗口未就绪）")

        var fallback: AccessibilityNodeInfo? = null
        for (node in all) {
            val label = labelOf(node)
            if (label.isBlank()) continue
            val hit = LabelMatch.firstHit(listOf(label), keywords) ?: continue
            if (fallback == null) fallback = node
            if (tapNode(node, maxDepth, requireClickable = true)) {
                return TapOutcome(true, hit, "click", "已点击「$hit」")
            }
        }
        if (fallback != null) {
            val label = labelOf(fallback)
            if (tapNode(fallback, maxDepth, requireClickable = false)) {
                return TapOutcome(true, label.take(24), "gesture", "已按坐标点击「${label.take(24)}」")
            }
        }
        return TapOutcome(false, null, "none", "未找到含 ${keywords.joinToString("/")} 的可点节点")
    }

    private fun tapNode(start: AccessibilityNodeInfo, maxDepth: Int, requireClickable: Boolean): Boolean {
        var cur: AccessibilityNodeInfo? = start
        var depth = 0
        while (cur != null && depth <= maxDepth) {
            if (cur.isClickable && cur.isEnabled && cur.isVisibleToUser) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            depth++
        }
        if (requireClickable) return false

        val rect = Rect()
        start.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        val path = Path().apply { moveTo(rect.exactCenterX(), rect.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 45))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>(192)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        while (queue.isNotEmpty() && out.size < MAX_NODES) {
            val n = queue.removeFirst()
            out.add(n)
            for (i in 0 until n.childCount) {
                val child = n.getChild(i) ?: continue
                queue.addLast(child)
            }
        }
        return out
    }

    private fun labelOf(n: AccessibilityNodeInfo): String {
        val text = n.text?.toString()?.trim().orEmpty()
        val desc = n.contentDescription?.toString()?.trim().orEmpty()
        return when {
            text.isEmpty() -> desc
            desc.isEmpty() -> text
            text == desc -> text
            else -> "$text $desc"
        }
    }

    companion object {
        private const val MAX_NODES = 1200

        @Volatile
        private var instance: ClickService? = null

        fun instance(): ClickService? = instance

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, ClickService::class.java).flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
