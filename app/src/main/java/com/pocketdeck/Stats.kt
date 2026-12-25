package com.pocketdeck

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// play history db. imports the old stats file on first run
private class Db(private val ctx: Context) : SQLiteOpenHelper(ctx, "deck.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE plays(ts INTEGER, secs INTEGER, title TEXT, artist TEXT, app TEXT)")
        db.execSQL("CREATE INDEX plays_ts ON plays(ts)")
        val old = File(ctx.filesDir, "stats.tsv")
        if (old.exists()) {
            for (line in old.readLines()) {
                val p = line.split('\t')
                if (p.size >= 5) db.execSQL("INSERT INTO plays VALUES(?,?,?,?,?)",
                    arrayOf<Any>(p[0].toLongOrNull() ?: 0L, p[1].toLongOrNull() ?: 0L, p[2], p[3], p[4]))
            }
            old.delete()
        }
    }
    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {}
}

object History {
    private var helper: Db? = null
    private fun db(c: Context): SQLiteDatabase {
        val h = helper ?: Db(c.applicationContext).also { helper = it }
        return h.writableDatabase
    }
    fun add(c: Context, at: Long, secs: Long, title: String, artist: String, app: String) {
        db(c).execSQL("INSERT INTO plays VALUES(?,?,?,?,?)", arrayOf<Any>(at, secs, title, artist, app))
    }
    fun query(c: Context, sql: String, vararg args: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        db(c).rawQuery(sql, args).use { cur ->
            while (cur.moveToNext()) out += List(cur.columnCount) { cur.getString(it) ?: "" }
        }
        return out
    }
}

private fun PlayerActivity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
private fun span(secs: Long) = if (secs >= 3600) "${secs / 3600} h ${secs % 3600 / 60} min" else "${secs / 60} min"
private fun at(col: String, fmt: String) = "strftime('$fmt', $col/1000, 'unixepoch', 'localtime')"
private fun num(s: String?) = s?.toLongOrNull() ?: 0L

fun PlayerActivity.stats(tab: String = "Overview", sort: String = "") {
    val page = LinearLayout(this)
    page.orientation = LinearLayout.VERTICAL
    page.setPadding(dp(18), dp(48), dp(18), dp(40))
    page.addView(TextView(this).apply { text = "Listening"; textSize = 28f; typeface = Typeface.SERIF; setTextColor(Color.WHITE) })
    fun strip(items: List<Pair<String, () -> Unit>>, current: String) {
        val bar = LinearLayout(this)
        for ((name, act) in items) {
            val p = pill(name, act)
            if (name == current) {
                p.setTextColor(0xFF0B0E13.toInt())
                p.background = GradientDrawable().apply { setColor(0xFFE8C39E.toInt()); cornerRadius = dp(20).toFloat() }
            }
            bar.addView(p, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        page.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(bar) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }
    strip(listOf("← Player" to { home() }, "More" to { more() }), "")
    strip(listOf("Overview", "Artists", "Songs", "Habits", "Months", "Recent").map { t -> t to { stats(t) } }, tab)
    val sorts = when (tab) {
        "Artists" -> listOf("Time", "Plays", "A–Z")
        "Songs" -> listOf("Plays", "Time", "Recent", "A–Z")
        else -> emptyList()
    }
    val chosen = if (sort in sorts) sort else sorts.firstOrNull() ?: ""
    if (sorts.isNotEmpty()) strip(sorts.map { s -> s to { stats(tab, s) } }, chosen)

    var shown = 0
    fun note(text: String) {
        page.addView(TextView(this).apply { this.text = text; textSize = 12f; setTextColor(0xFFE8C39E.toInt()); setPadding(0, dp(20), 0, dp(4)) })
    }
    fun line(label: String, sub: String, share: Float?) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = card()
        box.setPadding(dp(16), dp(12), dp(16), dp(12))
        box.addView(TextView(this).apply { text = label; textSize = 15f; maxLines = 1; setTextColor(Color.WHITE) })
        if (share != null) {
            val track = LinearLayout(this)
            val f = share.coerceIn(0.02f, 1f)
            track.addView(View(this).apply { background = GradientDrawable().apply { setColor(0xFFE8C39E.toInt()); cornerRadius = dp(3).toFloat() } },
                LinearLayout.LayoutParams(0, dp(6), f))
            track.addView(View(this), LinearLayout.LayoutParams(0, dp(6), (1f - f).coerceAtLeast(0.001f)))
            box.addView(track, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        box.addView(TextView(this).apply { text = sub; textSize = 12f; setTextColor(0xB3FFFFFF.toInt()) })
        box.alpha = 0f
        box.animate().alpha(1f).setStartDelay(minOf(shown++, 12) * 30L).setDuration(300).start()
        page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    if (History.query(this, "SELECT COUNT(*) FROM plays")[0][0] == "0") {
        note("Nothing yet. Play some music and it will show up here.")
    } else when (tab) {
        "Overview" -> {
            val all = History.query(this, "SELECT COALESCE(SUM(secs),0), COUNT(*), COUNT(DISTINCT ${at("ts", "%Y-%m-%d")}) FROM plays")[0]
            val month = History.query(this, "SELECT COALESCE(SUM(secs),0), COUNT(*) FROM plays WHERE ${at("ts", "%Y-%m")} = strftime('%Y-%m', 'now', 'localtime')")[0]
            val days = num(all[2])
            line("This month", "${span(num(month[0]))}, ${month[1]} songs", 1f)
            line("All time", "${span(num(all[0]))}, ${all[1]} songs over $days days", 1f)
            line("Average on a day you listen", span(if (days > 0) num(all[0]) / days else 0L), 1f)
            note("LAST 7 DAYS")
            val key = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val names = SimpleDateFormat("EEEE", Locale.getDefault())
            val perDay = History.query(this, "SELECT ${at("ts", "%Y-%m-%d")} d, SUM(secs) FROM plays WHERE ts > ? GROUP BY d",
                (System.currentTimeMillis() - 8L * 86400000L).toString()).associate { it[0] to num(it[1]) }
            val week = (6 downTo 0).map { back -> Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -back) }.time }
            val top = week.maxOf { perDay[key.format(it)] ?: 0L }.coerceAtLeast(1L)
            for (d in week) {
                val s = perDay[key.format(d)] ?: 0L
                line(names.format(d), span(s), s.toFloat() / top)
            }
        }
        "Artists" -> {
            val order = when (chosen) { "Plays" -> "COUNT(*) DESC"; "A–Z" -> "artist COLLATE NOCASE"; else -> "SUM(secs) DESC" }
            val rows = History.query(this, "SELECT artist, SUM(secs), COUNT(*) FROM plays GROUP BY artist ORDER BY $order LIMIT 40")
            val top = (rows.maxOfOrNull { num(it[1]) } ?: 1L).coerceAtLeast(1L)
            rows.forEach { line(it[0], "${span(num(it[1]))}, ${it[2]} plays", num(it[1]).toFloat() / top) }
        }
        "Songs" -> {
            val order = when (chosen) { "Time" -> "SUM(secs) DESC"; "Recent" -> "MAX(ts) DESC"; "A–Z" -> "title COLLATE NOCASE"; else -> "COUNT(*) DESC" }
            val rows = History.query(this, "SELECT title, artist, COUNT(*), SUM(secs) FROM plays GROUP BY title, artist ORDER BY $order LIMIT 40")
            val top = (rows.maxOfOrNull { num(it[2]) } ?: 1L).coerceAtLeast(1L)
            rows.forEach { line(it[0], "${it[1]}, ${it[2]} plays, ${span(num(it[3]))}", num(it[2]).toFloat() / top) }
        }
        "Habits" -> {
            val hours = LongArray(24)
            for (r in History.query(this, "SELECT CAST(${at("ts", "%H")} AS INTEGER), SUM(secs) FROM plays GROUP BY 1")) hours[r[0].toInt()] = num(r[1])
            val parts = listOf("Morning, 5 to 12" to (5..11).toList(), "Afternoon, 12 to 17" to (12..16).toList(),
                "Evening, 17 to 22" to (17..21).toList(), "Night, 22 to 5" to listOf(22, 23, 0, 1, 2, 3, 4))
            val sums = parts.map { (n, hs) -> n to hs.sumOf { hours[it] } }
            val top = sums.maxOf { it.second }.coerceAtLeast(1L)
            note("TIME OF DAY")
            sums.forEach { line(it.first, span(it.second), it.second.toFloat() / top) }
            val peak = hours.indices.maxByOrNull { hours[it] } ?: 0
            line("Busiest hour", "%02d:00".format(peak), null)
            note("WEEKDAYS")
            val week = LongArray(7)
            for (r in History.query(this, "SELECT CAST(${at("ts", "%w")} AS INTEGER), SUM(secs) FROM plays GROUP BY 1")) week[r[0].toInt()] = num(r[1])
            val wtop = week.max().coerceAtLeast(1L)
            listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday").forEachIndexed { i, n ->
                line(n, span(week[i]), week[i].toFloat() / wtop)
            }
            note("WHERE YOU LISTEN")
            val apps = History.query(this, "SELECT app, SUM(secs) FROM plays GROUP BY app ORDER BY 2 DESC")
            val atop = (apps.maxOfOrNull { num(it[1]) } ?: 1L).coerceAtLeast(1L)
            for (r in apps) {
                val label = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(r[0], 0)).toString() } catch (e: Exception) { r[0] }
                line(label, span(num(r[1])), num(r[1]).toFloat() / atop)
            }
        }
        "Months" -> {
            val rows = History.query(this, "SELECT ${at("ts", "%Y-%m")} m, SUM(secs), COUNT(*) FROM plays GROUP BY m ORDER BY m DESC")
            val top = (rows.maxOfOrNull { num(it[1]) } ?: 1L).coerceAtLeast(1L)
            val parse = SimpleDateFormat("yyyy-MM", Locale.US)
            val show = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
            for (r in rows) {
                val best = History.query(this, "SELECT artist FROM plays WHERE ${at("ts", "%Y-%m")} = ? GROUP BY artist ORDER BY SUM(secs) DESC LIMIT 1", r[0])
                    .firstOrNull()?.get(0) ?: "none"
                line(parse.parse(r[0])?.let { show.format(it) } ?: r[0], "${span(num(r[1]))}, ${r[2]} songs, top artist $best", num(r[1]).toFloat() / top)
            }
        }
        else -> {
            val show = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
            for (r in History.query(this, "SELECT title, artist, ts, secs FROM plays ORDER BY ts DESC LIMIT 60"))
                line(r[0], "${r[1]}, ${show.format(Date(num(r[2])))}, ${span(num(r[3]))}", null)
        }
    }
    val scroll = ScrollView(this)
    scroll.setBackgroundColor(Prefs.theme(this))
    scroll.addView(page)
    inList = true
    listName = "Stats"
    scroller = scroll
    setContentView(scroll)
}
