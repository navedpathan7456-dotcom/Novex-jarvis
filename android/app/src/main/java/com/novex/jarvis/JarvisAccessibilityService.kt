package com.novex.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class JarvisAccessibilityService : AccessibilityService() {
    companion object { @Volatile var inst: JarvisAccessibilityService? = null }

    override fun onServiceConnected() { inst = this }
    override fun onUnbind(intent: Intent?): Boolean { inst = null; return super.onUnbind(intent) }
    override fun onDestroy() { inst = null; super.onDestroy() }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    // ---------------- gestures ----------------

    /** Sends a gesture and, off the main thread, waits until Android has really finished it. */
    private fun gesture(g: GestureDescription): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return dispatchGesture(g, null, null)
        val latch = CountDownLatch(1)
        var done = false
        val sent = dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done = true; latch.countDown() }
            override fun onCancelled(d: GestureDescription?) { latch.countDown() }
        }, null)
        if (!sent) return false
        latch.await(3, TimeUnit.SECONDS)
        return done
    }

    /** Two quick taps at one spot. On the YouTube player, left side = back 10 s, right side = forward 10 s. */
    fun doubleTap(x: Float, y: Float): Boolean {
        val p = Path()
        p.moveTo(x, y)
        return gesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 40))
            .addStroke(GestureDescription.StrokeDescription(p, 140, 40))
            .build())
    }

    fun tapXY(x: Float, y: Float, hold: Long = 60): Boolean {
        val p = Path(); p.moveTo(x, y)
        return gesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, hold)).build())
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long = 320): Boolean {
        val p = Path(); p.moveTo(x1, y1); p.lineTo(x2, y2)
        return gesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build())
    }

    /** Size of the whole display (follows rotation). Gesture coordinates are in this space. */
    fun screenSize(): Pair<Int, Int>? {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Pair(b.width(), b.height())
        } else {
            val p = Point()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p)
            Pair(p.x, p.y)
        }
    }

    // ---------------- reading the screen ----------------

    private fun nodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || out.size >= 600 || depth > 40) return
            if (n.isVisibleToUser) out.add(n)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(rootInActiveWindow, 0)
        return out
    }

    private fun bounds(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }

    private fun idName(n: AccessibilityNodeInfo) =
        n.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ') ?: ""

    /** Visible label of a node; a clickable row with no text of its own borrows its children's text. */
    private fun label(n: AccessibilityNodeInfo, depth: Int = 0): String {
        if (n.isPassword) return "password box"
        val own = (n.text?.toString()?.takeIf { it.isNotBlank() }
            ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString() else null) ?: ""
        if (own.isNotBlank() || depth >= 3) return own
        val parts = ArrayList<String>()
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            val t = label(c, depth + 1)
            if (t.isNotBlank()) parts.add(t)
            if (parts.size >= 3) break
        }
        return parts.joinToString(" ")
    }

    fun currentPackage(): String = rootInActiveWindow?.packageName?.toString() ?: ""

    /**
     * What the agent "sees": app name, then one line per useful element as  label | kind | x,y  (percent of screen).
     * Buttons and text boxes come first so they survive if the server shortens the text.
     */
    fun describeScreen(maxChars: Int = 2400): String {
        val sz = screenSize() ?: return ""
        val controls = ArrayList<String>()
        val texts = ArrayList<String>()
        for (n in nodes()) {
            val act = n.isClickable || n.isEditable || n.isCheckable
            var t = label(n).replace(Regex("\\s+"), " ").trim().take(50)
            if (t.isEmpty() && act) t = idName(n)
            if (t.isEmpty()) continue
            val r = bounds(n)
            val x = (r.centerX() * 100 / sz.first).coerceIn(0, 100)
            val y = (r.centerY() * 100 / sz.second).coerceIn(0, 100)
            val kind = when {
                n.isEditable -> "textbox" + (if (n.isFocused) " focused" else "")
                n.isCheckable -> if (n.isChecked) "switch on" else "switch off"
                n.isClickable -> "button"
                else -> "text"
            }
            (if (act) controls else texts).add("$t | $kind | $x,$y")
        }
        val sb = StringBuilder("APP: ${currentPackage()}\n")
        for (line in (controls + texts).distinct()) {
            if (sb.length + line.length > maxChars) break
            sb.append(line).append('\n')
        }
        return sb.toString()
    }

    fun screenText(): String {
        val sb = StringBuilder()
        for (n in nodes()) {
            if (sb.length > 1500) break
            if (n.isPassword) continue
            val t = n.text ?: n.contentDescription ?: continue
            sb.append(t).append(". ")
        }
        return sb.toString()
    }

    // ---------------- acting ----------------

    private fun find(q0: String): AccessibilityNodeInfo? {
        val q = q0.trim().lowercase()
        if (q.isEmpty()) return null
        val word = Regex("(^|[^\\p{L}\\p{N}])" + Regex.escape(q) + "($|[^\\p{L}\\p{N}])")
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        for (n in nodes()) {
            val own = (n.text ?: n.contentDescription
                ?: if (Build.VERSION.SDK_INT >= 26) n.hintText else null)?.toString()?.trim()?.lowercase() ?: ""
            var s = when {
                own == q -> 100
                own.startsWith(q) -> 80
                word.containsMatchIn(own) -> 70
                q.length >= 3 && own.contains(q) -> 55
                idName(n).lowercase().contains(q) -> 40
                else -> 0
            }
            if (s > 0 && (n.isClickable || n.isEditable)) s += 5
            if (s > bestScore) { bestScore = s; best = n }
        }
        return best
    }

    private fun click(n: AccessibilityNodeInfo): Boolean {
        var c: AccessibilityNodeInfo? = n
        var up = 0
        while (c != null && !c.isClickable && up < 5) { c = c.parent; up++ }
        if (c != null && c.isClickable && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = bounds(n)
        return !r.isEmpty && tapXY(r.exactCenterX(), r.exactCenterY())
    }

    fun tapText(t: String): Boolean = find(t)?.let { click(it) } ?: false

    /** Label of whatever sits under a point, used to stop blind taps on pay/delete buttons. */
    fun labelAt(x: Float, y: Float): String = nodes()
        .filter { (it.isClickable || it.text != null || it.contentDescription != null) && bounds(it).contains(x.toInt(), y.toInt()) }
        .minByOrNull { bounds(it).let { r -> r.width().toLong() * r.height() } }
        ?.let { label(it) } ?: ""

    private fun inputBox(): AccessibilityNodeInfo? =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: nodes().firstOrNull { it.isEditable }

    /** Types into the focused box, or the first box on screen. Never types into password / PIN boxes. */
    fun typeText(t: String): Boolean {
        val f = inputBox() ?: return false
        if (f.isPassword) return false
        if (!f.isFocused) { click(f); f.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val b = Bundle()
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t)
        return f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
    }

    /** Presses the keyboard's Enter / Search key. */
    fun pressEnter(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            val f = inputBox()
            if (f != null && f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return true
        }
        return tapText("search") || tapText("go")
    }

    /** Scrolls the biggest scrollable area; falls back to a finger swipe. */
    fun scroll(forward: Boolean): Boolean {
        val n = nodes().filter { it.isScrollable }
            .maxByOrNull { bounds(it).let { r -> r.width().toLong() * r.height() } }
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (n != null && n.performAction(action)) return true
        val sz = screenSize() ?: return false
        val x = sz.first * .5f
        val h = sz.second.toFloat()
        return if (forward) swipe(x, h * .75f, x, h * .3f) else swipe(x, h * .3f, x, h * .75f)
    }
}
