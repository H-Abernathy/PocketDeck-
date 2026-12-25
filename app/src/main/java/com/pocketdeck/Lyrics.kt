package com.pocketdeck

import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaMetadata
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

private fun PlayerActivity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

private fun fetch(url: String): String? = try {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 8000
    c.readTimeout = 8000
    c.setRequestProperty("User-Agent", "PocketDeck/5.0")
    if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else null
} catch (e: Exception) { null }

private fun words(j: JSONObject): String {
    fun field(k: String) = if (j.isNull(k)) "" else j.getString(k)
    return field("syncedLyrics").ifEmpty { field("plainLyrics") }
}

// lrclib (streaming apps don't expose lyrics)
private fun findLyrics(title: String, artist: String, seconds: Long): String {
    try {
        val q = "track_name=${URLEncoder.encode(title, "UTF-8")}&artist_name=${URLEncoder.encode(artist, "UTF-8")}"
        for (url in listOf("get?$q&duration=$seconds", "get?$q")) {
            val body = fetch("https://lrclib.net/api/$url") ?: continue
            val text = words(JSONObject(body))
            if (text.isNotEmpty()) return text
        }
        val found = JSONArray(fetch("https://lrclib.net/api/search?$q") ?: return "")
        for (i in 0 until found.length()) {
            val text = words(found.getJSONObject(i))
            if (text.isNotEmpty()) return text
        }
    } catch (e: Exception) { }
    return ""
}

fun PlayerActivity.lyrics() {
    val page = LinearLayout(this)
    page.orientation = LinearLayout.VERTICAL
    page.setPadding(dp(24), dp(52), dp(24), dp(260))
    val scroll = ScrollView(this)
    scroll.setBackgroundColor(Prefs.theme(this))
    scroll.addView(page)
    fun add(line: String, size: Float, alpha: Float): TextView {
        val v = TextView(this)
        v.text = line
        v.textSize = size
        v.alpha = alpha
        v.typeface = Typeface.SERIF
        v.setTextColor(Color.WHITE)
        v.setPadding(0, dp(8), 0, dp(8))
        page.addView(v)
        return v
    }
    add("← Player", 15f, 0.8f).setOnClickListener { home() }
    inList = true
    listName = "Lyrics"
    scroller = scroll
    setContentView(scroll)
    val m = MusicWatcher.meta
    val title = m?.getString(MediaMetadata.METADATA_KEY_TITLE)
    if (m == null || title == null) {
        add("Play a song first.", 18f, 0.7f)
        return
    }
    val wait = add("Looking for lyrics…", 18f, 0.7f)
    val artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
    val seconds = m.getLong(MediaMetadata.METADATA_KEY_DURATION) / 1000
    thread {
        val found = findLyrics(title, artist, seconds)
        runOnUiThread {
            page.removeView(wait)
            if (found.isEmpty()) {
                add("No lyrics found for this song.", 18f, 0.7f)
                return@runOnUiThread
            }
            val stamp = Regex("""^\[(\d+):(\d+(?:\.\d+)?)\](.*)""")
            val lines = found.lines().map { raw ->
                val hit = stamp.find(raw.trim())
                if (hit == null) Pair(-1L, raw.trim())
                else {
                    val (minutes, secs, text) = hit.destructured
                    Pair(((minutes.toInt() * 60 + secs.toDouble()) * 1000).toLong(), text.trim())
                }
            }.filter { it.second.isNotEmpty() }
            val views = lines.map { add(it.second, 20f, if (it.first < 0) 0.9f else 0.4f) }
            if (lines.any { it.first >= 0 }) follow(scroll, lines.map { it.first }, views)
        }
    }
}

// keep current line 1/3 down
private fun PlayerActivity.follow(scroll: ScrollView, times: List<Long>, views: List<TextView>) {
    var last = -1
    val tick = object : Runnable {
        override fun run() {
            if (!inList || listName != "Lyrics") return
            val now = MusicWatcher.position()
            val i = times.indexOfLast { it in 0..now }
            if (i >= 0 && i != last) {
                last = i
                views.forEachIndexed { n, v -> v.animate().alpha(if (n == i) 1f else 0.4f).setDuration(250).start() }
                scroll.smoothScrollTo(0, views[i].top - scroll.height / 3)
            }
            scroll.postDelayed(this, 250)
        }
    }
    scroll.post(tick)
}
