package com.pocketdeck

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

class Setting(val key: String, val title: String, val options: List<String>, val default: Int = 0)

// settings screen is built from this list
object Prefs {
    val actions = listOf("Nothing", "Play / pause", "Next song", "Previous song", "Shuffle", "Repeat", "Lyrics", "Queue",
        "Playlists", "Volume slider", "Sleep timer")
    val sections = linkedMapOf(
        "Appearance" to listOf("theme", "icon", "accent", "dim", "blur", "drift", "art", "round", "font", "titlesize", "buttons", "anim"),
        "Visualiser" to listOf("viz", "asize", "sens", "width", "bounce"),
        "Gestures" to listOf("g_left", "g_right", "g_up", "g_down", "g_tap", "g_double", "g_hold"),
        "Playback" to listOf("adhop", "noisy", "others"),
        "Screen and feedback" to listOf("lock", "awake", "haptic"))
    val all = listOf(
        Setting("viz", "Visualiser", listOf("Off", "Spectrum", "Ambient"), 1),
        Setting("sens", "Visualiser strength", listOf("Gentle", "Normal", "Strong"), 1),
        Setting("width", "Spectrum width", listOf("Thin", "Medium", "Wide"), 1),
        Setting("bounce", "Cover bounce", listOf("Off", "Subtle", "Strong"), 1),
        Setting("asize", "Ambient size", listOf("Small", "Medium", "Large"), 1),
        Setting("accent", "Accent colour", listOf("From the cover", "Warm", "Blue", "Green", "Pink", "White"), 0),
        Setting("dim", "Backdrop darkness", listOf("Light", "Medium", "Dark", "Black"), 1),
        Setting("blur", "Backdrop blur", listOf("Off", "Soft", "Strong"), 2),
        Setting("drift", "Backdrop motion", listOf("On", "Off"), 0),
        Setting("art", "Cover size", listOf("Small", "Medium", "Large"), 1),
        Setting("round", "Cover corners", listOf("Square", "Rounded", "Very round"), 1),
        Setting("font", "Title font", listOf("Serif", "Sans", "Mono"), 0),
        Setting("buttons", "Button size", listOf("Normal", "Large", "Extra large"), 1),
        Setting("anim", "Animations", listOf("Full", "Reduced"), 0),
        Setting("lock", "Lock screen player", listOf("On", "Off"), 0),
        Setting("awake", "Keep the screen on", listOf("Off", "On"), 0),
        Setting("haptic", "Vibrate on taps", listOf("Off", "On"), 0),
        Setting("noisy", "Pause when headphones disconnect", listOf("On", "Off"), 0),
        Setting("others", "Track other media apps", listOf("On", "Off"), 0),
        Setting("adhop", "Dodge ads by switching apps", listOf("On", "Off"), 0),
        Setting("icon", "App icon", listOf("Classic", "Neon", "Sunset", "Mono", "Aurora", "Gold"), 0),
        Setting("theme", "App theme", listOf("Midnight", "Pure black", "Slate", "Forest", "Wine", "Ocean", "Liquid glass", "Aurora", "Sunset", "Terminal", "Neon", "Gold"), 0),
        Setting("titlesize", "Song title size", listOf("Small", "Normal", "Large"), 1),
        Setting("g_left", "Swipe cover left", actions, 2),
        Setting("g_right", "Swipe cover right", actions, 3),
        Setting("g_up", "Swipe cover up", actions, 0),
        Setting("g_down", "Swipe cover down", actions, 0),
        Setting("g_tap", "Tap cover", actions, 1),
        Setting("g_double", "Double-tap cover", actions, 0),
        Setting("g_hold", "Hold cover", actions, 0))

    fun get(c: Context, key: String): Int {
        val s = all.first { it.key == key }
        return try { c.getSharedPreferences("deck", 0).getInt(key, s.default).coerceIn(0, s.options.size - 1) } catch (e: Exception) { s.default }
    }
    fun theme(c: Context): Int =
        listOf(0xFF0B0E13, 0xFF000000, 0xFF1A1D23, 0xFF0C1A14, 0xFF1A0B12, 0xFF08161F,
            0xFF05070D, 0xFF040912, 0xFF1B0A22, 0xFF000000, 0xFF07000F, 0xFF0D0B06)[get(c, "theme")].toInt()
    fun set(c: Context, key: String, value: Int) {
        c.getSharedPreferences("deck", 0).edit().putInt(key, value).apply()
    }
    fun reset(c: Context) {
        val edit = c.getSharedPreferences("deck", 0).edit()
        for (s in Prefs.all) edit.remove(s.key)
        edit.apply()
    }
}

// per-headphone: volume, app, autoplay
object Profiles {
    private fun prefs(c: Context) = c.getSharedPreferences("deck", 0)
    fun names(c: Context): List<String> = (prefs(c).getStringSet("profiles", null) ?: emptySet()).sorted()
    fun add(c: Context, name: String) {
        prefs(c).edit().putStringSet("profiles", names(c).toSet() + name).apply()
    }
    fun remove(c: Context, name: String) {
        prefs(c).edit().putStringSet("profiles", names(c).toSet() - name)
            .remove("p.$name.vol").remove("p.$name.play").remove("p.$name.app").apply()
    }
    fun apply(c: Context, name: String) {
        if (name !in names(c)) return
        val p = prefs(c)
        val audio = c.getSystemService(AudioManager::class.java)
        val vol = p.getInt("p.$name.vol", 0)
        if (vol > 0) audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * vol / 100, 0)
        val app = p.getString("p.$name.app", "") ?: ""
        if (app.isNotEmpty()) MusicWatcher.preferred = app
        if (p.getInt("p.$name.play", 0) == 1) Handler(Looper.getMainLooper()).postDelayed({
            val target = MusicWatcher.all.firstOrNull { it.packageName == app } ?: MusicWatcher.controller
            target?.transportControls?.play()
        }, 2000)
    }
}
