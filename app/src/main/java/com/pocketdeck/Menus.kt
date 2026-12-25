package com.pocketdeck

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.net.Uri
import android.provider.Settings

private val EARS = listOf("headphone", "earbud", "buds", "earphone", "sound connect", "smart control", "wearable", "soundcore",
    "jabra", "bose", "sennheiser", "jbl", "beats", "heymelody", "nothing x", "marshall", "skullcandy", "edifier", "1more",
    "technics", "audio-technica", "shokz", "soundpeats", "qcy", "hearable", "enco", "airpods", "earfun")

fun PlayerActivity.more() {
    val viz = listOf("Off", "Spectrum", "Ambient")[Prefs.get(this, "viz")]
    screen("More", emptyList(), listOf(
        Row("Settings", "Look, behaviour and permissions") { settings() },
        Row("Visualiser", viz) { visualiser() },
        Row("Headphones app", "Open your headphones’ own app") { headphones() },
        Row("Equalizer", "The phone’s sound effects") { equalizer() },
        Row("Listening stats", "Time, favourite artists, monthly summaries") { stats() },
        Row("Headphone tools", "Tests, calibration and profiles") { tools() },
        Row("Headphone profiles", "Volume and autoplay for each headphones") { profiles() },
        Row("Sound settings", "Android’s sound page") { startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) },
        Row("Open music app", "Jump to the app that’s playing") { openSource() },
        Row("Share song", "Send the title and artist") { shareSong() }), "")
}

fun PlayerActivity.settings() {
    val rows = Prefs.sections.map { (name, keys) -> Row(name, "${keys.size} options") { section(name) } } + listOf(
        Row("Permissions and access", "Everything PocketDeck needs") { access() },
        Row("Reset settings", "Back to the defaults") {
            Prefs.reset(this)
            settings()
        })
    screen("Settings", listOf("More" to { more() }), rows, "")
}

fun PlayerActivity.section(name: String) {
    val rows = Prefs.sections.getValue(name).map { key ->
        val s = Prefs.all.first { it.key == key }
        Row(s.title, s.options[Prefs.get(this, key)]) {
            AlertDialog.Builder(this).setTitle(s.title)
                .setSingleChoiceItems(s.options.toTypedArray(), Prefs.get(this, key)) { d, i ->
                    Prefs.set(this, key, i)
                    d.dismiss()
                    if (key == "viz" && i > 0) askMic(false)
                    if (key == "icon") applyIcon(i)
                    section(name)
                }.show()
        }
    }
    screen(name, listOf("Settings" to { settings() }), rows, "")
}

fun PlayerActivity.access() {
    val me = Uri.parse("package:$packageName")
    screen("Permissions and access", listOf("Settings" to { settings() }), listOf(
        Row("Notification access", "Needed to see what’s playing") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
        Row("Accessibility", "Lock screen player and Dolby") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
        Row("Microphone", "Lets the visualiser hear the sound") { askMic(true) },
        Row("Unblock restricted settings", "Open this app’s info if Android blocks a permission") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me))
        },
        Row("Battery", "Stop the phone closing the app") { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
        Row("Make Alexa the assistant", "Voice assistant settings") { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }), "")
}

fun PlayerActivity.askMic(tell: Boolean) {
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
        if (tell) say("Microphone is already allowed")
    } else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
}

fun PlayerActivity.visualiser() {
    val names = listOf("Off", "Spectrum", "Ambient")
    AlertDialog.Builder(this).setTitle("Visualiser").setSingleChoiceItems(names.toTypedArray(), Prefs.get(this, "viz")) { d, i ->
        Prefs.set(this, "viz", i)
        d.dismiss()
        if (i > 0) askMic(false)
        more()
    }.show()
}

// headphone app, or a picker / play store
fun PlayerActivity.headphones() {
    val pm = packageManager
    val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .filter { (p, l) -> p != packageName && (p == "com.sony.songpal.mdr" || EARS.any { l.contains(it, true) }) }
        .distinctBy { it.first }
    fun store() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=headphones&c=apps"))) }
        catch (e: Exception) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=headphones&c=apps"))) }
    }
    fun open(pkg: String) {
        pm.getLaunchIntentForPackage(pkg)?.let { startActivity(it) }
    }
    when {
        apps.isEmpty() -> store()
        apps.size == 1 -> open(apps[0].first)
        else -> AlertDialog.Builder(this).setTitle("Headphones apps")
            .setItems((apps.map { it.second } + "Find more in the Play Store").toTypedArray()) { _, i ->
                if (i < apps.size) open(apps[i].first) else store()
            }.show()
    }
}

fun PlayerActivity.openSource() {
    val pkg = MusicWatcher.controller?.packageName
    val launch = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
    if (launch == null) say("Nothing is playing") else startActivity(launch)
}

fun PlayerActivity.shareSong() {
    val m = MusicWatcher.meta
    if (m == null) {
        say("Nothing is playing")
        return
    }
    val text = "${m.getString(MediaMetadata.METADATA_KEY_TITLE)} — ${m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""}"
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share song"))
}

private fun PlayerActivity.appLabel(pkg: String) =
    try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }

fun PlayerActivity.profiles() {
    val rows = Profiles.names(this).map { n ->
        Row(n, "Tap to edit", listOf("✕" to { Profiles.remove(this, n); profiles() })) { editProfile(n) }
    }
    screen("Headphone profiles", listOf("Add connected" to { addProfile() }, "More" to { more() }), rows,
        "Connect your headphones, then tap Add connected. A profile sets the volume and can start your music when they connect.")
}

fun PlayerActivity.addProfile() {
    val ok = listOf(3, 4, 8, 11, 22, 26)
    val names = getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filter { it.type in ok }.map { it.productName.toString() }.distinct()
    if (names.isEmpty()) {
        say("Connect your headphones first")
        return
    }
    AlertDialog.Builder(this).setTitle("Which headphones?").setItems(names.toTypedArray()) { _, i ->
        Profiles.add(this, names[i])
        editProfile(names[i])
    }.show()
}

fun PlayerActivity.editProfile(name: String) {
    val p = getSharedPreferences("deck", 0)
    val volumes = listOf(0, 20, 30, 40, 50, 60, 70, 80, 100)
    val apps = listOf("") + MusicWatcher.streaming(this)
    val vol = volumes.indexOf(p.getInt("p.$name.vol", 0)).coerceAtLeast(0)
    val app = apps.indexOf(p.getString("p.$name.app", "") ?: "").coerceAtLeast(0)
    val play = p.getInt("p.$name.play", 0)
    fun pick(heading: String, labels: List<String>, current: Int, save: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(heading).setSingleChoiceItems(labels.toTypedArray(), current) { d, i ->
            save(i)
            d.dismiss()
            editProfile(name)
        }.show()
    }
    val appNames = apps.map { if (it.isEmpty()) "Whatever was used last" else appLabel(it) }
    val volNames = volumes.map { if (it == 0) "Leave as it is" else "$it%" }
    screen(name, listOf("Profiles" to { profiles() }), listOf(
        Row("Volume", volNames[vol]) { pick("Volume", volNames, vol) { p.edit().putInt("p.$name.vol", volumes[it]).apply() } },
        Row("Start playing", if (play == 1) "Yes" else "No") {
            pick("Start playing when they connect", listOf("No", "Yes"), play) { p.edit().putInt("p.$name.play", it).apply() }
        },
        Row("Music app", appNames[app]) { pick("Music app", appNames, app) { p.edit().putString("p.$name.app", apps[it]).apply() } }), "")
}

// icon change = toggle which launcher entry is enabled
fun PlayerActivity.applyIcon(index: Int) {
    val names = listOf("Classic", "Neon", "Sunset", "Mono", "Aurora", "Gold")
    fun set(i: Int, on: Boolean) {
        packageManager.setComponentEnabledSetting(ComponentName(packageName, "com.pocketdeck.Icon" + names[i]),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
    }
    set(index, true)
    for (i in names.indices) if (i != index) set(i, false)
    say("Icon changed. Your home screen can take a few seconds to update")
}
