package com.pocketdeck

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRouter2
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.ScrollView
import android.widget.Toast
import java.io.File

class PlayerActivity : Activity() {
    lateinit var deck: Deck
    var inList = false
    var listName = ""
    var scroller: ScrollView? = null

    override fun onBackPressed() {
        if (gating) finish() else if (inList) home() else super.onBackPressed()
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val tree = data?.data
        if (requestCode == 7 && tree != null) folderPicked(tree)
    }
    var gating = false
    var gateSig = ""
    val gatePoll = Runnable { if (gating) home() }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        splash()
    }
    override fun onResume() {
        super.onResume()
        if (gating) home()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (gating) home()
    }
    fun tapped(id: String) {
        when (id) {
            "source" -> services()
            "output" -> outputs()
            "dolby" -> flip("Dolby")
            "more" -> more()
            "eq" -> equalizer()
            "voice" -> alexa()
            "history" -> history()
            "lists" -> playlists()
            "queue" -> queues()
            "lyrics" -> lyrics()
            "sleep" -> sleep()
            "quality" -> quality()
            "setup" -> setup()
        }
    }
    private fun flip(word: String) {
        val helper = Toggler.instance
        if (helper == null) {
            say("Turn on PocketDeck in Accessibility")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        if (word == "DSEE") {
            val sony = packageManager.getLaunchIntentForPackage("com.sony.songpal.mdr")
            if (sony == null) { say("Sony Sound Connect isn’t installed"); return }
            startActivity(sony)
        }
        helper.flip(word)
    }
    private fun services() {
        val apps = listOf(packageName) + MusicWatcher.streaming(this)
        val names = apps.map { if (it == packageName) "My files" else packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)).toString() }
        AlertDialog.Builder(this).setTitle("Play from").setItems(names.toTypedArray()) { _, i -> playFrom(apps[i]) }.show()
    }
    private fun playFrom(pkg: String) {
        if (pkg == packageName) { playlists(); return }
        MusicWatcher.preferred = pkg
        val live = MusicWatcher.all.firstOrNull { it.packageName == pkg }
        if (live == null) {
            packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) }
            return
        }
        MusicWatcher.controller?.takeIf { it.packageName != pkg }?.transportControls?.pause()
        MusicWatcher.controller = live
        MusicWatcher.meta = live.metadata
        live.transportControls.play()
    }
    // can't reroute another app's audio, so open the system switcher
    private fun outputs() {
        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }
    fun equalizer() {
        try {
            startActivityForResult(Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0), 3)
        } catch (e: ActivityNotFoundException) { say("No system equalizer on this phone") }
    }
    private fun alexa() {
        val app = "com.amazon.dee.app"
        try { startActivity(Intent(Intent.ACTION_VOICE_COMMAND).setPackage(app)) }
        catch (e: Exception) { packageManager.getLaunchIntentForPackage(app)?.let { startActivity(it) } ?: say("Alexa isn’t installed") }
    }
    fun history() {
        val file = File(filesDir, "history.tsv")
        val lines = if (file.exists()) file.readLines() else emptyList()
        val top = lines.map { it.substringAfter('\t') }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5)
        val body = if (lines.isEmpty()) "Songs show up here as you play them." else
            "Most played\n" + top.joinToString("\n") { "${it.value}×  ${it.key}" } +
                "\n\nRecent\n" + lines.takeLast(100).reversed().joinToString("\n") { it.replace("\t", "  ") }
        AlertDialog.Builder(this).setTitle("Your music").setMessage(body).setPositiveButton("Done", null).show()
    }
    private fun sleep() {
        if (SleepService.running) {
            SleepService.stop(this)
            say("Sleep timer cancelled")
            return
        }
        val times = listOf(15, 30, 45, 60, 90)
        val sounds = listOf("No sounds", "Rain", "Forest", "Ocean", "Wind", "White noise", "Pink noise", "Brown noise")
        AlertDialog.Builder(this).setTitle("Stop the music after").setItems(times.map { "$it minutes" }.toTypedArray()) { _, a ->
            AlertDialog.Builder(this).setTitle("Then play (for an hour)").setItems(sounds.toTypedArray()) { _, b ->
                SleepService.start(this, times[a], if (b == 0) "" else sounds[b])
                say("Sleep timer set for ${times[a]} minutes")
            }.show()
        }.show()
    }
    private fun quality() {
        val helper = Toggler.instance
        if (helper == null) {
            say("Turn on PocketDeck in Accessibility")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        packageManager.getLaunchIntentForPackage("com.amazon.mp3")?.let { startActivity(it) }
        helper.quality()
    }
    private fun setup() {
        val items = arrayOf("Unblock restricted settings (if blocked)", "Notification access",
            "Accessibility (lock screen, Dolby, DSEE)", "Make Alexa the assistant")
        AlertDialog.Builder(this).setTitle("Setup").setItems(items) { _, i ->
            startActivity(when (i) {
                0 -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                1 -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                2 -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                else -> Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
            })
        }.show()
    }
    fun say(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    }
}
