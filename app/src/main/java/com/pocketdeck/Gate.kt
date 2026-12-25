package com.pocketdeck

import android.Manifest
import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min
import kotlin.math.sin

private var passed = false
private var lastRebind = 0L
private var splashShown = false

private class Need(val title: String, val why: String, val ok: Boolean, val fix: () -> Unit)

private fun PlayerActivity.tried() {
    getSharedPreferences("deck", 0).edit().putBoolean("tried", true).apply()
}

private fun PlayerActivity.needs(): List<Need> {
    fun on(key: String) = Settings.Secure.getString(contentResolver, key)?.contains(packageName) == true
    val list = mutableListOf(
        Need("Notification access", if (on("enabled_notification_listeners") && !MusicWatcher.connected) "Switched on but not running. Turn it off and on again" else "Lets PocketDeck see what your music apps are playing",
            on("enabled_notification_listeners") && MusicWatcher.connected) {
            tried()
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        },
        Need("Accessibility", if (on(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) && Toggler.instance == null) "Switched on but not running. Turn it off and on again" else "Draws the lock screen player and taps Dolby for you",
            on(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) && Toggler.instance != null) {
            tried()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        },
        Need("Microphone", "Lets the visualiser hear the sound. Nothing is recorded",
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        },
        Need("Battery", "Keeps PocketDeck running with the screen off",
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        })
    if (Build.VERSION.SDK_INT >= 33) list += Need("Notifications", "Shows the sleep timer and local playback",
        checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED) {
        requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
    }
    return list
}

// don't bounce to setup if a service drops for a sec
fun PlayerActivity.ready(): Boolean {
    if (passed) return true
    val now = System.currentTimeMillis()
    if (!MusicWatcher.connected && now - lastRebind > 10000) {
        lastRebind = now
        try { NotificationListenerService.requestRebind(ComponentName(this, MusicWatcher::class.java)) } catch (e: Exception) { }
    }
    passed = needs().all { it.ok }
    return passed
}

// permission screen
fun PlayerActivity.gate() {
    gating = true
    val list = needs()
    // poll, only redraw on change
    val sig = list.joinToString("|") { "${it.title}${it.ok}${it.why}" }
    window.decorView.removeCallbacks(gatePoll)
    window.decorView.postDelayed(gatePoll, 1500)
    if (sig == gateSig && inList && listName == "Set up PocketDeck") return
    gateSig = sig
    val rows = mutableListOf(Row("PocketDeck needs all of these", "Allow each one. This screen goes away by itself when they’re all on."))
    for (n in list) rows += Row(n.title, if (n.ok) "Allowed" else "Tap to allow. ${n.why}", emptyList(), n.fix)
    if (getSharedPreferences("deck", 0).getBoolean("tried", false) && list.take(2).any { !it.ok }) {
        rows += Row("Android says it’s restricted?", "Open App info, tap the three dots, choose Allow restricted settings, then come back") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }
    screen("Set up PocketDeck", emptyList(), rows, "", false)
}

object Icons {
    // bg start, bg end, bars, middle bar (matches launcher icons)
    private val looks = listOf(
        intArrayOf(0xFF2B2D6E.toInt(), 0xFF7A3FD1.toInt(), Color.WHITE, 0xFFFFD27D.toInt()),
        intArrayOf(0xFF05000F.toInt(), 0xFF2A0A3C.toInt(), 0xFF00E5FF.toInt(), 0xFFFF2BD6.toInt()),
        intArrayOf(0xFFFF7A59.toInt(), 0xFFB5179E.toInt(), Color.WHITE, 0xFFFFE08A.toInt()),
        intArrayOf(0xFF0B0B0B.toInt(), 0xFF2A2A2A.toInt(), Color.WHITE, 0xFFBBBBBB.toInt()),
        intArrayOf(0xFF0B3D4F.toInt(), 0xFF1FD6A4.toInt(), Color.WHITE, 0xFFB9FFE8.toInt()),
        intArrayOf(0xFF1A1405.toInt(), 0xFF3A2A08.toInt(), 0xFFE5B84B.toInt(), 0xFFFFE08A.toInt()))
    fun look(i: Int): IntArray = looks[i.coerceIn(0, looks.size - 1)]
}

class Logo(context: Context) : View(context) {
    var t = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val heights = floatArrayOf(0.34f, 0.62f, 0.9f, 0.5f, 0.28f)
    private val look = Icons.look(Prefs.get(context, "icon"))
    private val box = RectF()
    private val clip = Path()
    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        val left = (width - s) / 2f
        val top = (height - s) / 2f
        box.set(left, top, left + s, top + s)
        paint.shader = LinearGradient(left, top, left + s, top + s, look[0], look[1], Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, s * 0.22f, s * 0.22f, paint)
        canvas.save()
        clip.reset()
        clip.addRoundRect(box, s * 0.22f, s * 0.22f, Path.Direction.CW)
        canvas.clipPath(clip)
        val x = left + s * (((t / 8f) % 1f) * 2.2f - 0.6f)
        paint.shader = LinearGradient(x - s * 0.2f, top, x + s * 0.2f, top + s, intArrayOf(0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        canvas.drawRect(box, paint)
        canvas.restore()
        paint.shader = null
        for (i in heights.indices) {
            val h = s * 0.62f * heights[i] * (0.75f + 0.25f * sin(t * 2f + i * 1.1f))
            val cx = left + s * (0.22f + 0.14f * i)
            paint.color = if (i == 2) look[3] else look[2]
            canvas.drawRoundRect(cx - s * 0.04f, top + s / 2f - h / 2f, cx + s * 0.04f, top + s / 2f + h / 2f, s * 0.04f, s * 0.04f, paint)
        }
    }
}

fun PlayerActivity.splash() {
    if (splashShown) {
        home()
        return
    }
    splashShown = true
    val d = resources.displayMetrics.density
    val root = FrameLayout(this)
    root.setBackgroundColor(Prefs.theme(this))
    val column = LinearLayout(this)
    column.orientation = LinearLayout.VERTICAL
    column.gravity = Gravity.CENTER
    val logo = Logo(this)
    column.addView(logo, LinearLayout.LayoutParams((140 * d).toInt(), (140 * d).toInt()))
    val name = TextView(this)
    name.text = "PocketDeck"
    name.textSize = 30f
    name.typeface = Typeface.SERIF
    name.setTextColor(Color.WHITE)
    name.setPadding(0, (20 * d).toInt(), 0, 0)
    column.addView(name)
    val tag = TextView(this)
    tag.text = "All your music, one deck"
    tag.textSize = 14f
    tag.setTextColor(Color.WHITE)
    column.addView(tag)
    root.addView(column, FrameLayout.LayoutParams(-1, -1))
    setContentView(root)
    logo.scaleX = 0.5f
    logo.scaleY = 0.5f
    logo.alpha = 0f
    logo.rotation = -12f
    logo.animate().scaleX(1f).scaleY(1f).alpha(1f).rotation(0f).setInterpolator(OvershootInterpolator(1.6f)).setDuration(700).start()
    name.alpha = 0f
    name.translationY = 30 * d
    name.animate().alpha(1f).translationY(0f).setStartDelay(350).setDuration(500).start()
    tag.alpha = 0f
    tag.animate().alpha(0.7f).setStartDelay(700).setDuration(500).start()
    ValueAnimator.ofFloat(0f, 8f).apply {
        duration = 1900
        addUpdateListener {
            logo.t = it.animatedValue as Float
            logo.invalidate()
        }
        start()
    }
    root.postDelayed({ home() }, 1900)
}
