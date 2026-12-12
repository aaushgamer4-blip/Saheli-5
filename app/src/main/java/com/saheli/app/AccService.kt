package com.saheli.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Executes the user's own voice commands: back/home, scroll, swipe, tap a visible label, type text.
 * It never reads screen content out to the network; screen text is only compared locally with what the user said.
 */
class AccService : AccessibilityService() {
    companion object {
        @Volatile var inst: AccService? = null
    }

    override fun onServiceConnected() { super.onServiceConnected(); inst = this }
    override fun onUnbind(intent: Intent?): Boolean { inst = null; return super.onUnbind(intent) }
    override fun onDestroy() { if (inst === this) inst = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** Taps the on-screen element whose text/description matches [query]. Never touches password fields. */
    fun clickText(query: String): Boolean {
        val q = Txt.norm(query)
        if (q.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var best: AccessibilityNodeInfo? = null
        var visited = 0
        while (queue.isNotEmpty() && visited < 900) {
            val n = queue.removeFirst()
            visited++
            if (!n.isPassword && n.isVisibleToUser) {
                val label = Txt.norm(listOfNotNull(n.text, n.contentDescription).joinToString(" "))
                if (label.isNotEmpty() && (label == q || label.contains(q))) {
                    if (best == null || label == q) best = n
                    if (label == q) break
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        val target = best ?: return false
        var node: AccessibilityNodeInfo? = target
        var hops = 0
        while (node != null && hops < 6) {
            if (node.isClickable && node.isEnabled) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node = node.parent
            hops++
        }
        val r = Rect()
        target.getBoundsInScreen(r)
        return tap(r.centerX().toFloat(), r.centerY().toFloat())
    }

    /** Types into the currently focused text box (never into password fields). */
    fun typeText(text: String): Boolean {
        val f = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!f.isEditable || f.isPassword) return false
        val hint = Build.VERSION.SDK_INT >= 26 && f.isShowingHintText
        val cur = if (hint) "" else f.text?.toString().orEmpty()
        val b = Bundle()
        b.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
            cur + (if (cur.isNotEmpty()) " " else "") + text
        )
        return f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
    }

    fun tap(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build()
        return dispatchGesture(g, null, null)
    }

    /** dir = direction the FINGER moves: up, down, left, right. */
    fun swipe(dir: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val p = Path()
        when (dir) {
            "up" -> { p.moveTo(w * .5f, h * .75f); p.lineTo(w * .5f, h * .25f) }
            "down" -> { p.moveTo(w * .5f, h * .25f); p.lineTo(w * .5f, h * .75f) }
            "left" -> { p.moveTo(w * .85f, h * .5f); p.lineTo(w * .15f, h * .5f) }
            "right" -> { p.moveTo(w * .15f, h * .5f); p.lineTo(w * .85f, h * .5f) }
            else -> return false
        }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 320)).build()
        return dispatchGesture(g, null, null)
    }
}
