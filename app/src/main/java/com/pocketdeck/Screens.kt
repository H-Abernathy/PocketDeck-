package com.pocketdeck

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class Row(val label: String, val sub: String = "", val tools: List<Pair<String, () -> Unit>> = emptyList(), val tap: () -> Unit = {})

private fun PlayerActivity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

// bg for rows, stats, buttons
fun PlayerActivity.card(radius: Int = 18): GradientDrawable = GradientDrawable().apply {
    setColor(0x1AFFFFFF)
    setStroke(dp(1), 0x26FFFFFF)
    cornerRadius = dp(radius).toFloat()
}

private fun glow(c: Int): Int = Color.rgb(minOf(255, Color.red(c) + 26), minOf(255, Color.green(c) + 18), minOf(255, Color.blue(c) + 48))

fun PlayerActivity.pill(label: String, act: () -> Unit): TextView = TextView(this).apply {
    text = label
    textSize = 14f
    setTextColor(Color.WHITE)
    setPadding(dp(16), dp(10), dp(16), dp(10))
    background = card(22)
    setOnClickListener { act() }
}

// shared by playlists + queue
fun PlayerActivity.screen(heading: String, top: List<Pair<String, () -> Unit>>, rows: List<Row>, empty: String, back: Boolean = true) {
    val same = inList && listName == heading
    val keep = scroller?.scrollY ?: 0
    val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(56), dp(20), dp(48)) }
    page.addView(TextView(this).apply { text = heading; textSize = 32f; typeface = Typeface.SERIF; setTextColor(Color.WHITE) })
    page.addView(View(this).apply { background = GradientDrawable().apply { setColor(0xFFE8C39E.toInt()); cornerRadius = dp(2).toFloat() } },
        LinearLayout.LayoutParams(dp(44), dp(4)).apply { topMargin = dp(10) })
    val bar = LinearLayout(this)
    val buttons = (if (back) listOf<Pair<String, () -> Unit>>("← Player" to { home() }) else emptyList()) + top
    for ((name, act) in buttons) bar.addView(pill(name, act), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
    page.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(bar) },
        LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(18), 0, dp(14)) })
    if (rows.isEmpty()) page.addView(TextView(this).apply { text = empty; textSize = 15f; setLineSpacing(0f, 1.2f); setTextColor(0xB3FFFFFF.toInt()) })
    rows.forEachIndexed { i, row ->
        val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = card(); setPadding(dp(18), dp(14), dp(14), dp(14)) }
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        words.addView(TextView(this).apply { text = row.label; textSize = 16.5f; maxLines = 2; setTextColor(Color.WHITE) })
        if (row.sub.isNotEmpty()) words.addView(TextView(this).apply {
            text = row.sub
            textSize = 13f
            setLineSpacing(0f, 1.1f)
            setTextColor(0xA6FFFFFF.toInt())
            setPadding(0, dp(3), 0, 0)
        })
        line.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        line.setOnClickListener { row.tap() }
        for ((name, act) in row.tools) line.addView(pill(name, act), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        if (!same) {
            line.alpha = 0f
            line.translationX = dp(60).toFloat()
            line.animate().alpha(1f).translationX(0f).setStartDelay(minOf(i, 12) * 40L).setDuration(260).start()
        }
        page.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }
    val scroll = ScrollView(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(glow(Prefs.theme(context)), Prefs.theme(context)))
        addView(page)
    }
    inList = true
    listName = heading
    scroller = scroll
    setContentView(scroll)
    if (same) scroll.post { scroll.scrollTo(0, keep) }
}

fun PlayerActivity.home() {
    inList = false
    if (!ready()) {
        gate()
        return
    }
    gating = false
    deck = Deck(this, false) { tapped(it) }
    setContentView(deck)
}

fun PlayerActivity.playlists() {
    val rows = Library.names(this).map { name ->
        Row(name, "${Library.get(this, name).size} songs",
            listOf("▶" to { playList(name, 0) }, "✕" to { Library.delete(this, name); playlists() })) { playlist(name) }
    }
    screen("Playlists", listOf("Choose folder" to { pickFolder() }, "New" to { newList() }), rows,
        "Choose a music folder, or save a queue as a playlist.")
}

fun PlayerActivity.playlist(name: String) {
    val list = Library.get(this, name).toMutableList()
    fun save() {
        Library.put(this, name, list)
        playlist(name)
    }
    val rows = list.mapIndexed { i, t ->
        Row(t.title, t.artist, listOf(
            "▲" to { if (i > 0) { list.add(i - 1, list.removeAt(i)); save() } },
            "▼" to { if (i < list.lastIndex) { list.add(i + 1, list.removeAt(i)); save() } },
            "✕" to { list.removeAt(i); save() },
            "+Q" to { addToMix(t) })) { playList(name, i) }
    }
    screen(name, listOf("▶ Play" to { playList(name, 0) }, "+ Add" to { addTo(name) }, "Playlists" to { playlists() }),
        rows, "Empty. Tap + Add.")
}

fun PlayerActivity.playList(name: String, i: Int) {
    val list = Library.get(this, name)
    if (list.isEmpty()) return
    if (list.all { it.uri.isNotEmpty() }) {
        Mix.stop()
        LocalPlayer.start(this, list, i)
    } else Mix.play(this, name, i)
    home()
}

fun PlayerActivity.addToMix(t: Track) {
    Library.put(this, "Mix queue", Library.get(this, "Mix queue") + t)
    say("Added to the mix queue")
}

fun PlayerActivity.addTo(name: String) {
    val meta = MusicWatcher.meta
    val app = MusicWatcher.controller?.packageName
    val now: Track? = if (app == packageName) LocalPlayer.tracks.getOrNull(LocalPlayer.index) else {
        val title = meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
        if (meta == null || title == null) null
        else Track(title, meta.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: "", app ?: "")
    }
    val pool = listOfNotNull(now) + Library.folder(this)
    val picked = BooleanArray(pool.size)
    AlertDialog.Builder(this).setTitle(if (now != null) "Add songs (first is playing now)" else "Add songs")
        .setMultiChoiceItems(pool.map { it.title }.toTypedArray(), picked) { _, i, on -> picked[i] = on }
        .setPositiveButton("Add") { _, _ ->
            Library.put(this, name, Library.get(this, name) + pool.filterIndexed { i, _ -> picked[i] })
            playlist(name)
        }.show()
}

fun PlayerActivity.newList() {
    val input = EditText(this)
    AlertDialog.Builder(this).setTitle("New playlist").setView(input).setPositiveButton("Create") { _, _ ->
        val name = input.text.toString().trim()
        if (name.isNotEmpty()) {
            Library.put(this, name, Library.get(this, name))
            playlist(name)
        }
    }.show()
}

fun PlayerActivity.pickFolder() {
    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 7)
}

fun PlayerActivity.folderPicked(tree: Uri) {
    contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    playlist(Library.remember(this, tree))
}

fun PlayerActivity.queues() {
    screen("Queues", listOf("This app’s queue" to { appQueue() }, "Mix queue" to { playlist("Mix queue") }), emptyList(),
        "One follows the app you’re playing. The other mixes songs from any app and your files.")
}

fun PlayerActivity.appQueue() {
    val c = MusicWatcher.controller
    val items = c?.queue.orEmpty()
    val songs = items.mapIndexed { i, item ->
        val app = c?.packageName ?: ""
        if (app == packageName) LocalPlayer.tracks.getOrNull(i) ?: Track("?", "", app)
        else Track(item.description.title?.toString() ?: "?", item.description.subtitle?.toString() ?: "", app)
    }
    val rows = items.mapIndexed { i, item ->
        Row(songs[i].title, songs[i].artist, listOf("+Q" to { addToMix(songs[i]) })) {
            c?.transportControls?.skipToQueueItem(item.queueId)
            home()
        }
    }
    val title = c?.queueTitle?.toString() ?: "Saved queue"
    screen("App queue", listOf("Save as playlist" to { Library.put(this, title, songs); say("Saved to Playlists") },
        "Mix queue" to { playlist("Mix queue") }), rows, "This app isn’t sharing a queue right now.")
}
