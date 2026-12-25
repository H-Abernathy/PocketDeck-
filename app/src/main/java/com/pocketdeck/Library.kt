package com.pocketdeck

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.SearchManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Track(val title: String, val artist: String, val app: String, val uri: String = "") {
    fun play(c: Context, pauseOthers: Boolean = true) {
        if (pauseOthers) MusicWatcher.controller?.takeIf { it.packageName != app }?.transportControls?.pause()
        if (uri.isNotEmpty()) {
            LocalPlayer.start(c, listOf(this), 0)
            return
        }
        val query = "$title $artist"
        MusicWatcher.preferred = app
        val live = MusicWatcher.all.firstOrNull { it.packageName == app }
        val actions = live?.playbackState?.actions ?: 0L
        if (live != null && (actions and PlaybackState.ACTION_PLAY_FROM_SEARCH) != 0L) live.transportControls.playFromSearch(query, null)
        else try {
            c.startActivity(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(app)
                .putExtra(SearchManager.QUERY, query).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(c, "That app can’t be asked to play a song", Toast.LENGTH_LONG).show()
        }
    }
}

// all playlists in one file. mix queue = the one named "Mix queue"
object Library {
    private fun file(c: Context) = File(c.filesDir, "playlists.json")
    private fun read(c: Context) = try { JSONObject(file(c).readText()) } catch (e: Exception) { JSONObject() }
    fun names(c: Context): List<String> = read(c).keys().asSequence().toList()
    fun get(c: Context, name: String): List<Track> {
        val a = read(c).optJSONArray(name) ?: return emptyList()
        return List(a.length()) { i ->
            val t = a.getJSONArray(i)
            Track(t.getString(0), t.getString(1), t.getString(2), t.getString(3))
        }
    }
    fun put(c: Context, name: String, list: List<Track>) {
        val all = read(c).put(name, JSONArray(list.map { JSONArray(listOf(it.title, it.artist, it.app, it.uri)) }))
        file(c).writeText(all.toString())
    }
    fun delete(c: Context, name: String) {
        val all = read(c)
        all.remove(name)
        file(c).writeText(all.toString())
    }
    private fun scan(c: Context, tree: Uri, dir: String): List<Track> {
        val found = mutableListOf<Track>()
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        c.contentResolver.query(kids, columns, null, null, null)?.use {
            while (it.moveToNext()) {
                val id = it.getString(0)
                val type = it.getString(2) ?: ""
                if (type == Document.MIME_TYPE_DIR) found += scan(c, tree, id)
                else if (type.startsWith("audio/")) found += Track(it.getString(1).substringBeforeLast('.'), "",
                    c.packageName, DocumentsContract.buildDocumentUriUsingTree(tree, id).toString())
            }
        }
        return found
    }
    fun folder(c: Context): List<Track> {
        val saved = c.getSharedPreferences("deck", 0).getString("folder", null) ?: return emptyList()
        val tree = Uri.parse(saved)
        return try { scan(c, tree, DocumentsContract.getTreeDocumentId(tree)).sortedBy { it.title } }
        catch (e: Exception) { emptyList() }
    }
    // re-picking a folder only appends new files
    fun remember(c: Context, tree: Uri): String {
        c.getSharedPreferences("deck", 0).edit().putString("folder", tree.toString()).apply()
        val name = DocumentsContract.getTreeDocumentId(tree).substringAfterLast('/').substringAfterLast(':').ifEmpty { "My music" }
        val kept = get(c, name)
        put(c, name, kept + folder(c).filter { f -> kept.none { it.uri == f.uri } })
        return name
    }
}

// cross-app playback: advance once the app moves off our track
object Mix {
    private var name = ""
    private var at = -1
    private var before: String? = null
    private var mine: String? = null
    fun stop() { at = -1 }
    fun play(c: Context, list: String, i: Int) {
        val track = Library.get(c, list).getOrNull(i) ?: return stop()
        name = list
        at = i
        before = MusicWatcher.meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
        mine = null
        track.play(c)
    }
    fun onTrack(c: Context, title: String) {
        if (at < 0) return
        if (mine == null) {
            val want = Library.get(c, name).getOrNull(at)?.title?.take(10) ?: return stop()
            if (title != before || title.contains(want, true)) mine = title
        } else if (title != mine) play(c, name, at + 1)
    }
    fun next(c: Context): Boolean {
        if (at < 0) return false
        play(c, name, at + 1)
        return true
    }
}

class LocalPlayer : Service() {
    companion object {
        var tracks: List<Track> = emptyList()
        var index = 0
        private var live: LocalPlayer? = null
        fun start(c: Context, list: List<Track>, i: Int) {
            tracks = list
            index = i
            val running = live
            if (running != null) running.load(i)
            else try { c.startForegroundService(Intent(c, LocalPlayer::class.java)) }
            catch (e: Exception) { Toast.makeText(c, "Open PocketDeck to play your files", Toast.LENGTH_LONG).show() }
        }
    }
    private var player: MediaPlayer? = null
    private lateinit var session: MediaSession
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }.build()

    override fun onCreate() {
        super.onCreate()
        live = this
        session = MediaSession(this, "PocketDeck")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { resume() }
            override fun onPause() { pause() }
            override fun onSkipToNext() { if (!Mix.next(this@LocalPlayer)) load(index + 1) }
            override fun onSkipToPrevious() { load(index - 1) }
            override fun onSeekTo(pos: Long) { player?.seekTo(pos.toInt()); publish() }
            override fun onSkipToQueueItem(id: Long) { load(id.toInt()) }
        })
        session.isActive = true
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = NotificationChannel("play", "Playback", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val note = Notification.Builder(this, "play").setSmallIcon(R.drawable.ic_play).setContentTitle("PocketDeck")
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken)).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, note)
        load(index)
        return START_NOT_STICKY
    }
    fun load(i: Int) {
        val track = tracks.getOrNull(i) ?: return
        index = i
        player?.release()
        player = null
        try {
            val uri = Uri.parse(track.uri)
            val p = MediaPlayer()
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            p.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            p.setDataSource(this, uri)
            p.prepare()
            p.setOnCompletionListener { if (!Mix.next(this)) load(index + 1) }
            player = p
            val tags = MediaMetadataRetriever()
            tags.setDataSource(this, uri)
            val info = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST,
                    tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "On this phone")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, p.duration.toLong())
            tags.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                ?.let { info.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
            tags.release()
            session.setMetadata(info.build())
            session.setQueueTitle("Local files")
            session.setQueue(tracks.mapIndexed { n, t ->
                MediaSession.QueueItem(MediaDescription.Builder().setTitle(t.title).setMediaId(t.uri).build(), n.toLong())
            })
            resume()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn’t play ${track.title}", Toast.LENGTH_LONG).show()
        }
    }
    private fun resume() {
        getSystemService(AudioManager::class.java).requestAudioFocus(focus)
        player?.start()
        publish()
    }
    private fun pause() {
        player?.pause()
        publish()
    }
    private fun publish() {
        val p = player ?: return
        val state = if (p.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(state, p.currentPosition.toLong(), 1f).build())
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        live = null
        player?.release()
        session.release()
        super.onDestroy()
    }
}
