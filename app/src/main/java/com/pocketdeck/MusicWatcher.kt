package com.pocketdeck

import android.content.ComponentName
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import android.service.notification.NotificationListenerService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MusicWatcher : NotificationListenerService() {
    companion object {
        var controller: MediaController? = null
        var meta: MediaMetadata? = null
        var connected = false
        var preferred: String? = null
        var all: List<MediaController> = emptyList()
        val listeners = mutableListOf<() -> Unit>()
        private val KNOWN = setOf("com.spotify.music", "com.spotify.lite", "com.amazon.mp3",
            "com.google.android.apps.youtube.music", "app.revanced.android.apps.youtube.music",
            "app.rvx.android.apps.youtube.music", "com.apple.android.music", "com.aspiro.tidal", "deezer.android.app",
            "com.pandora.android", "com.soundcloud.android", "com.jio.media.jiobeats", "com.gaana",
            "com.bsbportal.music", "com.sec.android.app.music", "com.miui.player", "com.vanced.android.apps.youtube.music",
            "com.qobuz.music", "com.clearchannel.iheartradio.controller", "com.audiomack", "com.anghami", "com.hungama.myplay.activity",
            "com.moonvideo.android.resso", "com.afmobi.boomplayer", "com.maxmpz.audioplayer", "in.krosbits.musicolet", "com.google.android.music")

        fun isPlaying() = controller?.playbackState?.state == PlaybackState.STATE_PLAYING

        // ad check: title, or short clip with skip/seek locked
        fun isAd(c: MediaController, m: MediaMetadata?): Boolean {
            val keys = listOf(MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM,
                MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_MEDIA_ID)
            val text = keys.joinToString(" ") { m?.getString(it) ?: "" }.lowercase()
            if ("advert" in text || ":ad:" in text || "sponsored" in text) return true
            if (m?.getString(MediaMetadata.METADATA_KEY_TITLE).equals("ad", true)) return true
            val actions = c.playbackState?.actions ?: 0L
            val locked = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) == 0L && (actions and PlaybackState.ACTION_SEEK_TO) == 0L
            val seconds = (m?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L) / 1000
            return locked && seconds in 3L..90L
        }

        fun position(): Long {
            val s = controller?.playbackState ?: return 0L
            if (!isPlaying()) return s.position
            return s.position + ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        }

        fun streaming(c: Context): List<String> = KNOWN.filter { c.packageManager.getLaunchIntentForPackage(it) != null }

        // music apps + anything exposing a media library (like Android Auto does)
        fun musicApps(c: Context): Set<String> {
            val base = KNOWN + c.packageName
            if (Prefs.get(c, "others") != 0) return base
            return base + c.packageManager.queryIntentServices(Intent("android.media.browse.MediaBrowserService"), 0)
                .map { it.serviceInfo.packageName } - "com.google.android.youtube"
        }
    }

    private var last = ""
    private var upNext: Track? = null
    private var left: String? = null
    private var muted = false
    private var since = 0L
    private var heard = 0L
    private var began = 0L
    private var current: String? = null
    private var watching = 0L
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (SystemClock.elapsedRealtime() - watching < 3000) return
            for (d in addedDevices) if (d.isSink) Profiles.apply(this@MusicWatcher, d.productName.toString())
        }
    }
    private val ui = Handler(Looper.getMainLooper())
    private val sessions by lazy { getSystemService(MediaSessionManager::class.java) }
    private val me by lazy { ComponentName(this, MusicWatcher::class.java) }
    private val changes = MediaSessionManager.OnActiveSessionsChangedListener { watch(it) }
    private val callbacks = mutableMapOf<MediaController, MediaController.Callback>()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (Prefs.get(this@MusicWatcher, "noisy") == 0) all.forEach { it.transportControls.pause() }
        }
    }

    override fun onListenerConnected() {
        connected = true
        sessions.addOnActiveSessionsChangedListener(changes, me)
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        watching = SystemClock.elapsedRealtime()
        getSystemService(AudioManager::class.java).registerAudioDeviceCallback(devices, null)
        refresh()
    }
    override fun onListenerDisconnected() {
        connected = false
        sessions.removeOnActiveSessionsChangedListener(changes)
        unregisterReceiver(noisy)
        getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(devices)
        flush()
        watch(emptyList())
    }
    private fun refresh() {
        watch(sessions.getActiveSessions(me))
    }
    // watch all sessions to catch app switches
    private fun watch(list: List<MediaController>?) {
        callbacks.forEach { (c, callback) -> c.unregisterCallback(callback) }
        callbacks.clear()
        val apps = musicApps(this)
        all = list.orEmpty().filter { it.packageName in apps }
        for (c in all) {
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    choose(if (state?.state == PlaybackState.STATE_PLAYING) c else null)
                }
                override fun onMetadataChanged(metadata: MediaMetadata?) { choose(null) }
                override fun onSessionDestroyed() { refresh() }
            }
            c.registerCallback(callback)
            callbacks[c] = callback
        }
        choose(null)
    }
    private fun choose(started: MediaController?) {
        val playing = all.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        val current = controller?.sessionToken
        controller = started
            ?: playing.firstOrNull { it.sessionToken == current } ?: playing.firstOrNull()
            ?: all.firstOrNull { it.packageName == preferred }
            ?: all.firstOrNull { it.sessionToken == current } ?: all.firstOrNull()
        meta = controller?.metadata
        dodgeAds()
        log()
        tick()
        listeners.toList().forEach { it() }
    }
    // save playlists from other apps. they only expose a few queue items,
    // so keep appending as it plays
    private fun rememberPlaylist() {
        val c = controller ?: return
        val name = c.queueTitle?.toString() ?: return
        if (c.packageName == packageName || name.isBlank()) return
        val seen = c.queue.orEmpty().map { Track(it.description.title?.toString() ?: "?", it.description.subtitle?.toString() ?: "", c.packageName) }
        val now = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.let { Track(it, meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "", c.packageName) }
        val old = Library.get(this, name)
        val fresh = (listOfNotNull(now) + seen).filter { s -> old.none { it.title == s.title && it.artist == s.artist } }
            .distinctBy { it.title + it.artist }
        if (fresh.isNotEmpty()) Library.put(this, name, old + fresh)
    }
    // log finished track: start, secs heard, app
    private fun flush() {
        if (since > 0L) {
            heard += System.currentTimeMillis() - since
            since = 0L
        }
        val line = current
        if (line != null && heard >= 5000L) {
            val p = line.split('\t')
            History.add(this, began, heard / 1000, p[0], p[1], p[2])
        }
        current = null
        heard = 0L
    }
    private fun tick() {
        val live = isPlaying() && controller?.let { !isAd(it, meta) } == true
        val now = System.currentTimeMillis()
        if (live && since == 0L && current != null) since = now
        else if (!live && since > 0L) {
            heard += now - since
            since = 0L
        }
    }
    private fun unmute() {
        if (!muted) return
        muted = false
        getSystemService(AudioManager::class.java).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
    }
    // cache next track for ad skipping
    private fun rememberNext(c: MediaController, title: String) {
        val queue = c.queue.orEmpty().map { it.description }
        val at = queue.indexOfFirst { it.title?.toString() == title }
        val d = if (at >= 0) queue.getOrNull(at + 1) else queue.firstOrNull { it.title?.toString() != title }
        upNext = if (d != null) Track(d.title?.toString() ?: "?", d.subtitle?.toString() ?: "", c.packageName)
        else c.queueTitle?.toString()?.let { Library.get(this, it) }?.let { list ->
            val i = list.indexOfFirst { it.title == title }
            list.getOrNull(i + 1)?.takeIf { i >= 0 }
        }
    }
    // on ad: mute, play next track in the other app
    private fun dodgeAds() {
        val c = controller ?: return
        if (c.packageName == packageName || Prefs.get(this, "adhop") != 0) return
        if (!isAd(c, meta)) {
            if (c.packageName == left) left = null
            if (c.packageName != left && isPlaying()) unmute()
            return
        }
        if (c.packageName == left || !isPlaying()) return
        val other = all.firstOrNull { it.packageName != c.packageName && it.packageName != packageName } ?: return
        val next = upNext ?: return
        left = c.packageName
        muted = true
        getSystemService(AudioManager::class.java).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        ui.postDelayed({ unmute() }, 7000)
        val item = other.queue.orEmpty().firstOrNull { it.description.title?.toString().equals(next.title, true) }
        if (item != null) {
            other.transportControls.skipToQueueItem(item.queueId)
            other.transportControls.play()
        } else next.copy(app = other.packageName).play(this, false)
        Toast.makeText(this, "Ad dodged: carrying on in the other app", Toast.LENGTH_SHORT).show()
    }
    private fun log() {
        val m = meta ?: return
        if (controller?.let { isAd(it, m) } == true) return
        val title = m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return
        val song = "$title — ${m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "?"}".replace(Regex("[\t\n]"), " ")
        if (!isPlaying() || song == last) return
        last = song
        controller?.let { rememberNext(it, title) }
        flush()
        current = "${title.replace('\t', ' ')}\t${(m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "Unknown").replace('\t', ' ')}\t${controller?.packageName}"
        began = System.currentTimeMillis()
        since = began
        Mix.onTrack(this, title)
        rememberPlaylist()
    }
}
