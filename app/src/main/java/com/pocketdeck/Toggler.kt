package com.pocketdeck

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import kotlin.math.abs

private typealias Node = AccessibilityNodeInfo

// lockscreen overlay + dolby/dsee taps
class Toggler : AccessibilityService() {
    companion object { var instance: Toggler? = null }
    private val ui = Handler(Looper.getMainLooper())
    private var overlay: Deck? = null
    private var armed = 0L
    private var scope: String? = null
    // only read the screen briefly after a request, and only in the target app
    private fun arm(pkg: String) {
        scope = pkg
        armed = SystemClock.uptimeMillis() + 25000
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            try {
                val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
                if (intent.action == Intent.ACTION_USER_PRESENT || (intent.action == Intent.ACTION_SCREEN_ON && !locked)) hide()
                else if (MusicWatcher.isPlaying() && Prefs.get(this@Toggler, "lock") == 0) show()
            } catch (e: Exception) {
                overlay = null
            }
        }
    }

    override fun onServiceConnected() {
        instance = this
        val events = IntentFilter(Intent.ACTION_SCREEN_OFF)
        events.addAction(Intent.ACTION_SCREEN_ON)
        events.addAction(Intent.ACTION_USER_PRESENT)
        try { registerReceiver(screen, events) } catch (e: Exception) { }
    }
    override fun onUnbind(intent: Intent?): Boolean {
        hide()
        try { unregisterReceiver(screen) } catch (e: Exception) { }
        instance = null
        return false
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun show() {
        if (overlay != null) return
        val deck = Deck(ContextThemeWrapper(this, android.R.style.Theme_Material_NoActionBar), true) { hide() }
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val params = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT)
        try {
            getSystemService(WindowManager::class.java).addView(deck, params)
            overlay = deck
        } catch (e: Exception) {
            overlay = null
        }
    }
    private fun hide() {
        try { overlay?.let { getSystemService(WindowManager::class.java).removeView(it) } } catch (e: Exception) { }
        overlay = null
    }

    fun flip(word: String) {
        arm(if (word == "Dolby") "systemui" else "com.sony.songpal.mdr")
        if (word == "Dolby") performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        step(word, 0)
    }
    private fun step(word: String, n: Int) {
        ui.postDelayed({
            val nodes = screenNodes()
            val label = nodes.firstOrNull { "${it.text} ${it.contentDescription}".contains(word, true) }
            if (label != null) {
                press(word, label, nodes)
                ui.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 900)
            } else if (n >= 14) {
                val seen = nodes.mapNotNull { (it.text ?: it.contentDescription)?.toString() }.joinToString("\n")
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("screen", seen))
                say("Couldn’t find $word. I copied what I saw, so paste it to Claude.")
            } else {
                if (word == "Dolby") swipe(if (n % 4 < 2) -1f else 1f, 0f)
                else {
                    val tab = nodes.firstOrNull { node ->
                        listOf("Sound", "Sound quality", "Device settings").any { node.text?.toString().equals(it, true) }
                    }
                    if (tab != null && (n == 1 || n == 8)) click(tab) else swipe(0f, -1f)
                }
                step(word, n + 1)
            }
        }, 800)
    }
    private fun press(word: String, label: Node, nodes: List<Node>) {
        val row = bounds(label)
        if (word == "Dolby") {
            if (!click(label)) tap(row.exactCenterX(), row.exactCenterY())
            say("Tapped Dolby Atmos")
            return
        }
        // sound connect: switch is beside or just below the DSEE label
        val near = nodes.filter { it.isCheckable && abs(bounds(it).centerY() - row.centerY()) < dp(170) }
            .sortedBy { abs(bounds(it).centerY() - row.centerY()) }
        val target = if (near.size > 1) (near.firstOrNull { !it.isChecked } ?: near[0]) else near.firstOrNull()
        if (!label.isEnabled || target?.isEnabled == false) say("DSEE is greyed out in Sound Connect")
        else if (target != null) {
            if (!click(target)) tap(bounds(target).exactCenterX(), bounds(target).exactCenterY())
            say("Toggled DSEE")
        } else {
            tap(resources.displayMetrics.widthPixels - dp(56).toFloat(), row.exactCenterY())
            say("Tapped the DSEE row")
        }
    }
    private fun bounds(n: Node): Rect {
        val r = Rect()
        n.getBoundsInScreen(r)
        return r
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun tap(x: Float, y: Float) {
        gesture(Path().apply { moveTo(x, y); lineTo(x + 1, y) }, 60)
    }
    private fun swipe(dx: Float, dy: Float) {
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f
        val y = m.heightPixels * (if (dy == 0f) 0.12f else 0.55f) // keep side swipes off the notification shade
        val w = m.widthPixels * 0.38f * dx
        val h = m.heightPixels * 0.25f * dy
        gesture(Path().apply { moveTo(x - w, y - h); lineTo(x + w, y + h) }, 260)
    }
    private fun gesture(path: Path, ms: Long) {
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(), null, null)
    }
    // amazon music: open quality settings, scrape the options, show a picker
    fun quality() {
        arm("com.amazon.mp3")
        val words = listOf("best available", "ultra hd", "hd", "standard", "data saver", "dolby", "360")
        fun look(n: Int) {
            ui.postDelayed({
                val nodes = screenNodes()
                val options = nodes.mapNotNull { it.text?.toString() }
                    .filter { t -> t.length in 2..28 && words.any { t.contains(it, true) } }.distinct()
                if (options.size >= 2) choose(options)
                else if (n >= 14) {
                    val seen = nodes.mapNotNull { (it.text ?: it.contentDescription)?.toString() }.joinToString("\n")
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("screen", seen))
                    say("Couldn’t find the quality options. I copied what I saw, so paste it to Claude.")
                } else {
                    val next = nodes.firstOrNull { "${it.text} ${it.contentDescription}".contains("quality", true) }
                        ?: nodes.firstOrNull { it.text?.toString().equals("Settings", true) || it.contentDescription?.toString().equals("Settings", true) }
                    if (next != null) click(next)
                    look(n + 1)
                }
            }, 900)
        }
        look(0)
    }
    private fun choose(options: List<String>) {
        val wm = getSystemService(WindowManager::class.java)
        val box = LinearLayout(ContextThemeWrapper(this, android.R.style.Theme_Material_NoActionBar))
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(16), dp(20), dp(16))
        box.background = GradientDrawable().apply { setColor(0xF20B0E13.toInt()); cornerRadius = dp(20).toFloat() }
        fun row(label: String, size: Float, act: (() -> Unit)?): TextView {
            val v = TextView(box.context)
            v.text = label
            v.textSize = size
            v.setTextColor(Color.WHITE)
            v.setPadding(0, dp(10), 0, dp(10))
            if (act != null) v.setOnClickListener { wm.removeView(box); act() }
            box.addView(v)
            return v
        }
        row("Audio quality", 20f, null)
        row("Songs without a tier play at the best they have.", 13f, null).alpha = 0.7f
        for (o in options) row(o, 17f) {
            arm("com.amazon.mp3")
            val hit = screenNodes().firstOrNull { it.text?.toString() == o }
            if (hit != null) click(hit)
            say("Chose $o")
            ui.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 900)
        }
        row("Cancel", 15f) {}
        val params = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        params.gravity = Gravity.CENTER
        wm.addView(box, params)
    }
    private fun click(n: Node): Boolean {
        var p: Node? = n
        while (p != null && !p.isClickable) p = p.parent
        return p?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }
    private fun all(n: Node?): List<Node> =
        if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { all(n.getChild(it)) }
    // ignore our own windows
    private fun screenNodes(): List<Node> {
        val only = scope
        if (only == null || SystemClock.uptimeMillis() > armed) return emptyList()
        return try {
            windows.mapNotNull { it.root }.filter { it.packageName?.toString()?.contains(only) == true }.flatMap { all(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }
    private fun say(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    }
}
