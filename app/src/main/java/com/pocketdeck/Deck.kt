package com.pocketdeck

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaMetadata
import android.media.audiofx.Visualizer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.WindowInsets
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

private const val WARM = 0xFFE8C39E.toInt()
private const val GLASS = 0x24FFFFFF
private const val INK = 0xFF0B0E13.toInt()
// backdrop refraction
private const val LENS = """
uniform shader content;
uniform float4 rects[4];
uniform float radius;
uniform float tilt;
half4 main(float2 p) {
    float2 q = p;
    float rim = 0.0;
    float inside = 0.0;
    for (int i = 0; i < 4; i++) {
        float2 c = (rects[i].xy + rects[i].zw) * 0.5;
        float2 h = (rects[i].zw - rects[i].xy) * 0.5;
        float2 d = abs(p - c) - (h - float2(radius));
        float sdf = length(max(d, float2(0.0))) + min(max(d.x, d.y), 0.0) - radius;
        if (sdf < 0.0 && h.x > 1.0) {
            float depth = clamp(-sdf / 60.0, 0.0, 1.0);
            float bend = (1.0 - depth) * (1.0 - depth);
            float2 dir = normalize(p - c + float2(0.001));
            q = p - dir * bend * 46.0 + float2(tilt * 14.0 * bend, 0.0);
            q = c + (q - c) * (0.95 + 0.05 * depth);
            rim = max(rim, bend * (0.5 + 0.5 * dot(dir, normalize(float2(-0.6 - tilt, -0.8)))));
            inside = 1.0;
        }
    }
    float2 off = (q - p) * 0.14;
    float3 col = float3(content.eval(q + off).r, content.eval(q).g, content.eval(q - off).b);
    col = col * (1.0 + 0.08 * inside) + float3(rim * 0.26);
    return half4(half3(col), 1.0);
}
"""

// per-icon lens: refraction, fresnel, moving highlight
private const val GLYPH_GLASS = """
uniform shader content;
uniform shader bg;
uniform float4 rects[4];
uniform float4 dim;
uniform float tilt;
uniform float time;
float cov(float2 p) { return content.eval(p).a; }
half4 main(float2 p) {
    half4 base = content.eval(p);
    float inside = 0.0;
    for (int i = 0; i < 4; i++) {
        if (p.x > rects[i].x && p.x < rects[i].z && p.y > rects[i].y && p.y < rects[i].w) inside = 1.0;
    }
    if (inside < 0.5) return base;
    float hx = 0.0;
    float hy = 0.0;
    for (int k = 1; k <= 3; k++) {
        float r = 3.0 * float(k);
        float w = 1.0 / float(k);
        hx += (cov(p + float2(r, 0.0)) - cov(p - float2(r, 0.0))) * w;
        hy += (cov(p + float2(0.0, r)) - cov(p - float2(0.0, r))) * w;
    }
    float a = cov(p);
    float edge = abs(hx) + abs(hy);
    if (a < 0.02 && edge < 0.04) return half4(0.0);
    float3 n = normalize(float3(-hx * 1.2, -hy * 1.2, 1.0));
    float wob = sin(time * 1.6 + p.x * 0.04) * cos(time * 1.3 + p.y * 0.05);
    n = normalize(n + float3(wob, wob * 0.7, 0.0) * 0.1);
    float2 off = n.xy * 30.0;
    float3 col = float3(bg.eval(p + off).r, bg.eval(p + off * 1.07).g, bg.eval(p + off * 1.14).b);
    col = mix(col, dim.rgb, dim.a);
    col = mix(col, float3(0.92, 0.96, 1.0), 0.18);
    float fres = pow(1.0 - n.z, 2.5);
    float3 L = normalize(float3(-0.55 - tilt, -0.7, 0.55));
    float spec = pow(max(dot(reflect(-L, n), float3(0.0, 0.0, 1.0)), 0.0), 36.0);
    col = col * (0.8 + 0.32 * n.z) + float3(fres * 0.6 + spec * 0.9);
    float alpha = clamp(max(a, edge * 0.7), 0.0, 1.0);
    return half4(half3(col * alpha), half(alpha));
}
"""

// main player view, also used on the lockscreen
class Deck(context: Context, private val locked: Boolean, private val onMenu: (String) -> Unit) : FrameLayout(context) {
    private var accent = WARM
    private var shown = ""
    private var base = 1f
    private var pulse = 0f
    private var mean = 0f
    private var frames = 0
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var artY = 0f
    private var held = false
    private var lastTap = 0L
    private val hold = Runnable { held = true; gesture("g_hold") }
    private val single = Runnable { gesture("g_tap") }
    private var viz: Visualizer? = null
    private var compat: MediaControllerCompat? = null
    private var compatFor: MediaSession.Token? = null
    private val vizMode = Prefs.get(context, "viz")
    private val ambientSize = listOf(0.32f, 0.42f, 0.55f)[Prefs.get(context, "asize")]
    private val skin = Prefs.get(context, "theme")
    private val skinAccent: Int? = listOf<Int?>(null, null, null, null, null, null, null, 0xFF5CF2C0.toInt(), 0xFFFF8A5B.toInt(),
        0xFF39FF14.toInt(), 0xFFFF2BD6.toInt(), 0xFFE5B84B.toInt())[skin]
    private val glass = Glass(context)
    private var shader: Any? = null
    private var lensBroken = false
    private val rows = mutableListOf<RectF>()
    private var glyph: Any? = null
    private var bgBitmap: Bitmap? = null
    private var bgFor: Bitmap? = null
    private var bgShader: BitmapShader? = null
    private var bgSize = 0
    private val flatBitmap: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { it.eraseColor(Prefs.theme(context)) } }
    private val tilter = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            glass.tilt += ((-event.values[0] / 6f).coerceIn(-1f, 1f) - glass.tilt) * 0.12f
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    private val sens = listOf(0.7f, 1f, 1.4f)[Prefs.get(context, "sens")]
    private val bounce = listOf(0f, 0.08f, 0.16f)[Prefs.get(context, "bounce")]
    private val drift = Prefs.get(context, "drift") == 0
    private val animate = Prefs.get(context, "anim") == 0
    private val haptic = Prefs.get(context, "haptic") == 1
    private val fixedAccent: Int? = listOf<Int?>(null, WARM, 0xFF6FA8FF.toInt(), 0xFF7DDC9A.toInt(), 0xFFFF8FB8.toInt(), Color.WHITE)[Prefs.get(context, "accent")]
    // scale buttons with screen, capped so the row fits
    private val k = min(max(resources.configuration.screenWidthDp / 360f, 1f) * listOf(1f, 1.12f, 1.25f)[Prefs.get(context, "buttons")],
        (resources.configuration.screenWidthDp - 48) / 305f)
    private val ambient = Ambient(context)
    private val page = LinearLayout(context)

    private val backdrop = ImageView(context)
    private val art = ImageView(context)
    private val barsL = Bars(context, false)
    private val barsR = Bars(context, true)
    private val volume = VolumeBar(context)
    private val source = label(12f, WARM)
    private val song = label(listOf(20f, 24f, 29f)[Prefs.get(context, "titlesize")], Color.WHITE)
    private val artist = label(14f, 0xB3FFFFFF.toInt())
    private val elapsed = label(12f, Color.WHITE)
    private val total = label(12f, Color.WHITE)
    private val seek = SeekBar(context)
    private val playBg = GradientDrawable()
    private val play = button(R.drawable.ic_play, (78 * k).toInt()) { if (MusicWatcher.isPlaying()) ctl()?.pause() else ctl()?.play() }
    private val shuffle = button(R.drawable.ic_shuffle, (46 * k).toInt()) { mode("shuffle") }
    private val loop = button(R.drawable.ic_repeat, (46 * k).toInt()) { mode("repeat") }
    private val knob = button(R.drawable.ic_volume, 36) { showVolume() }
    private val quality = button(R.drawable.ic_hd, 40) { onMenu("quality") }

    private val hideVolume = Runnable {
        volume.animate().translationX(dp(80).toFloat()).setDuration(220).withEndAction { volume.visibility = View.GONE }.start()
        knob.animate().alpha(1f).start()
    }
    // state comes from callbacks, timer is just clock + seekbar
    private val refresh: () -> Unit = { render() }
    private var beats = 0
    private val ticker: Runnable = object : Runnable {
        override fun run() {
            progress()
            if (viz == null && vizMode != 0 && ++beats % 10 == 0) listen()
            postDelayed(this, 200)
        }
    }
    private val frame: Runnable = object : Runnable {
        override fun run() {
            frames++
            if (skin == 6) syncGlass()
            pulse *= 0.86f
            art.scaleX += (base + pulse * bounce - art.scaleX) * 0.45f
            art.scaleY = art.scaleX
            barsL.step()
            barsR.step()
            ambient.cy = art.top + art.height / 2f
            ambient.span = art.width * ambientSize * 2.4f
            ambient.pulse = pulse
            ambient.step()
            if (drift && skin != 6) backdrop.rotation = sin(frames / 500f) * 4f
            postOnAnimation(this)
        }
    }

    init {
        setBackgroundColor(Prefs.theme(context))
        keepScreenOn = Prefs.get(context, "awake") == 1
        backdrop.scaleType = ImageView.ScaleType.CENTER_CROP
        backdrop.setColorFilter(Color.argb(listOf(0x55, 0x99, 0xCC, 0xF2)[Prefs.get(context, "dim")], Color.red(Prefs.theme(context)), Color.green(Prefs.theme(context)), Color.blue(Prefs.theme(context))), PorterDuff.Mode.SRC_ATOP)
        backdrop.scaleX = if (skin == 6) 1f else 1.35f
        backdrop.scaleY = if (skin == 6) 1f else 1.35f
        val blur = listOf(0f, 30f, 70f)[Prefs.get(context, "blur")]
        if (Build.VERSION.SDK_INT >= 31 && blur > 0f) backdrop.setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP))
        addView(backdrop, -1, -1)
        when (skin) {
            7 -> addView(Aurora(context), -1, -1)
            8 -> background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF1B0A3A.toInt(), 0xFF7A2A6B.toInt(), 0xFFFF7A59.toInt()))
            10 -> addView(NeonGrid(context), -1, -1)
        }
        if (skin >= 7) backdrop.visibility = View.GONE
        ambient.visibility = if (vizMode == 2) View.VISIBLE else View.GONE
        addView(ambient, -1, -1)

        page.orientation = LinearLayout.VERTICAL
        page.gravity = Gravity.CENTER
        page.setPadding(dp(24), dp(40), dp(24), dp(36))
        page.addView(source, row(-2, 0))

        val config = resources.configuration
        val side = (dp(min(config.screenWidthDp - 56, config.screenHeightDp * 9 / 26)) * listOf(0.8f, 0.92f, 1f)[Prefs.get(context, "art")]).toInt()
        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.background = box(GLASS, if (skin == 9) 0 else listOf(0, 24, 60)[Prefs.get(context, "round")])
        art.clipToOutline = true
        art.elevation = dp(20).toFloat()
        if (vizMode == 2) {
            art.background = null
            art.elevation = 0f
        }
        art.cameraDistance = 8000f * resources.displayMetrics.density
        art.setOnTouchListener { v, e ->
            val dx = e.rawX - downX
            val dy = e.rawY - artY
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    artY = e.rawY
                    v.postDelayed(hold, 550)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > dp(8) || abs(dy) > dp(8)) v.removeCallbacks(hold)
                    v.translationX = dx
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(hold)
                    if (held) held = false
                    else if (dx < -dp(80)) gesture("g_left")
                    else if (dx > dp(80)) gesture("g_right")
                    else if (dy < -dp(80)) gesture("g_up")
                    else if (dy > dp(80)) gesture("g_down")
                    else if (abs(dx) < dp(8) && abs(dy) < dp(8) && e.action == MotionEvent.ACTION_UP) coverTap()
                    v.animate().translationX(0f).setInterpolator(OvershootInterpolator()).setDuration(350).start()
                }
            }
            true
        }
        page.addView(Space(context), LinearLayout.LayoutParams(0, 0, 0.6f))
        page.addView(art, LinearLayout.LayoutParams(side, side).apply { topMargin = dp(8) })

        song.typeface = if (skin == 9) Typeface.MONOSPACE else if (skin == 11) Typeface.SERIF else listOf(Typeface.SERIF, Typeface.SANS_SERIF, Typeface.MONOSPACE)[Prefs.get(context, "font")]
        song.isSingleLine = true
        song.ellipsize = TextUtils.TruncateAt.MARQUEE
        song.isSelected = true
        page.addView(Space(context), LinearLayout.LayoutParams(0, 0, 0.7f))
        page.addView(song, row(-2, 12))
        page.addView(artist, row(-2, 6))
        page.addView(seek, row(-2, 22))
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {}
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) {
                dragging = false
                ctl()?.seekTo(s.progress.toLong())
            }
        })
        elapsed.gravity = Gravity.START
        total.gravity = Gravity.END
        val times = LinearLayout(context)
        times.setPadding(dp(14), 0, dp(14), 0)
        times.addView(elapsed, LinearLayout.LayoutParams(0, -2, 1f))
        times.addView(total, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(times, row(-2, 0))

        playBg.shape = GradientDrawable.OVAL
        play.background = playBg
        play.setColorFilter(INK)
        if (skin == 6) {
            play.setColorFilter(Color.WHITE)
            play.background = null
        }
        val transport = LinearLayout(context)
        transport.gravity = Gravity.CENTER
        val previous = button(R.drawable.ic_prev, (56 * k).toInt()) { ctl()?.skipToPrevious() }
        val next = button(R.drawable.ic_next, (56 * k).toInt()) { ctl()?.skipToNext() }
        for (b in listOf(shuffle, previous, play, next, loop)) transport.addView(b)
        transport.tag = "glass"
        page.addView(Space(context), LinearLayout.LayoutParams(0, 0, 1f))
        page.addView(transport, row(-2, 10))

        if (locked) {
            val hint = label(13f, 0x99FFFFFF.toInt())
            hint.text = "Swipe up to unlock"
            page.addView(hint, row(-2, 22))
        } else {
            val items = listOf(
                listOf("lists" to R.drawable.ic_playlist, "queue" to R.drawable.ic_queue, "source" to R.drawable.ic_apps,
                    "lyrics" to R.drawable.ic_lyrics, "sleep" to R.drawable.ic_moon),
                listOf("dolby" to R.drawable.ic_surround, "output" to R.drawable.ic_bluetooth, "voice" to R.drawable.ic_mic,
                    "more" to R.drawable.ic_more))
            items.forEachIndexed { n, group ->
                val icons = LinearLayout(context)
                for ((id, res) in group) {
                    val b = button(res, (36 * k).toInt()) { onMenu(id) }
                    b.contentDescription = id
                    icons.addView(b, LinearLayout.LayoutParams(0, dp(56), 1f))
                }
                icons.tag = "glass"
                if (n == 0) page.addView(Space(context), LinearLayout.LayoutParams(0, 0, 0.8f))
                page.addView(icons, row(-2, if (n == 0) 6 else 12))
            }
        }
        for (i in 0 until page.childCount) {
            val child = page.getChildAt(i)
            child.alpha = 0f
            child.translationY = dp(24).toFloat()
            child.animate().alpha(1f).translationY(0f).setStartDelay(i * 60L).setDuration(if (animate) 400 else 0).start()
        }
        glass.visibility = if (skin == 6) View.VISIBLE else View.GONE
        glass.corner = dp(28).toFloat()
        addView(glass, -1, -1)
        addView(page, -1, -1)
        page.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncGlass() }
        val bw = dp(listOf(70, 110, 160)[Prefs.get(context, "width")])
        barsL.visibility = if (vizMode == 1) View.VISIBLE else View.GONE
        barsR.visibility = barsL.visibility
        addView(barsL, FrameLayout.LayoutParams(bw, -1, Gravity.START))
        addView(barsR, FrameLayout.LayoutParams(bw, -1, Gravity.END))

        // line the tab up with volume-up
        knob.background = box(0x66000000, 16)
        volume.visibility = View.GONE
        volume.touched = { poke() }
        addView(knob, FrameLayout.LayoutParams(dp(40), dp(64), Gravity.END or Gravity.TOP).apply { marginEnd = dp(6) })
        val slider = FrameLayout.LayoutParams(dp(46), dp(250), Gravity.END or Gravity.TOP)
        slider.marginEnd = dp(8)
        addView(volume, slider)
        // stop the back gesture eating volume drags
        for (v in listOf<View>(knob, volume)) v.addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
            if (Build.VERSION.SDK_INT >= 29) view.systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t))
        }
        quality.visibility = View.GONE
        addView(quality, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.TOP).apply { setMargins(dp(8), dp(8), 0, 0) })
        tint(WARM)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        knob.translationY = h * 0.24f
        volume.translationY = h * 0.24f
    }
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val top = insets.systemWindowInsetTop
        page.setPadding(dp(24), top + dp(16), dp(24), insets.systemWindowInsetBottom + dp(24))
        quality.translationY = top.toFloat()
        return super.onApplyWindowInsets(insets)
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(frame)
        removeCallbacks(ticker)
        MusicWatcher.listeners.remove(refresh)
        tilt(false)
        quiet()
        if (visibility == View.VISIBLE) {
            MusicWatcher.listeners.add(refresh)
            render()
            post(frame)
            post(ticker)
            tilt(true)
        }
    }
    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        if (screenState == View.SCREEN_STATE_OFF) quiet()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) downY = event.rawY
        if (locked && event.action == MotionEvent.ACTION_UP && downY - event.rawY > dp(70)) onMenu("unlock")
        return true
    }

    private fun quiet() {
        viz?.release()
        viz = null
    }
    private fun listen() {
        if (vizMode == 0) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        viz = try {
            Visualizer(0).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1]
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer, wave: ByteArray, rate: Int) {}
                    override fun onFftDataCapture(v: Visualizer, fft: ByteArray, rate: Int) { beat(fft) }
                }, Visualizer.getMaxCaptureRate(), false, true)
                enabled = true
            }
        } catch (e: Exception) { null }
    }
    private fun beat(fft: ByteArray) {
        val bins = (fft.size / 2 - 1).toDouble()
        for (i in barsL.goal.indices) {
            val low = max(1, bins.pow(i / 28.0).toInt())
            var peak = 0f
            for (k in low..max(low, bins.pow((i + 1) / 28.0).toInt())) {
                peak = max(peak, hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat()))
            }
            barsL.goal[i] = (ln(1f + peak) / ln(128f) * sens).coerceIn(0f, 1f)
        }
        barsL.goal.copyInto(barsR.goal)
        barsL.goal.copyInto(ambient.bands)
        val bass = (barsL.goal[0] + barsL.goal[1] + barsL.goal[2] + barsL.goal[3]) / 4
        if (bass > mean * 1.12f && bass > 0.35f) pulse = 1f
        mean = mean * 0.8f + bass * 0.2f
    }

    private fun render() {
        val c = MusicWatcher.controller
        val m = MusicWatcher.meta
        val s = c?.playbackState
        val playing = MusicWatcher.isPlaying()
        if (c?.sessionToken != compatFor) {
            compatFor = c?.sessionToken
            compat = compatFor?.let { MediaControllerCompat(context, MediaSessionCompat.Token.fromToken(it)) }
        }
        val name = m?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: "Nothing playing"
        val who = m?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: if (MusicWatcher.connected) "Start a song in your music app" else "Open setup and allow notification access"
        val cover = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val key = "$name|$who|${cover != null}"
        if (key != shown) {
            shown = key
            swap(name, who, cover)
        }
        base = if (playing) 1f else 0.88f
        play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        progress()
        source.text = c?.let { appName(it.packageName) } ?: ""
        quality.visibility = if (!locked && c?.packageName == "com.amazon.mp3") View.VISIBLE else View.GONE
        look(shuffle, "shuffle", R.drawable.ic_shuffle, (compat?.shuffleMode ?: 0) > 0)
        look(loop, "repeat", R.drawable.ic_repeat, (compat?.repeatMode ?: 0) > 0)
    }
    private fun progress() {
        val pos = MusicWatcher.position()
        val length = max(0L, MusicWatcher.meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
        seek.max = length.toInt()
        if (!dragging) seek.progress = pos.toInt()
        elapsed.text = DateUtils.formatElapsedTime(pos / 1000)
        total.text = DateUtils.formatElapsedTime(length / 1000)
    }
    private fun tilt(on: Boolean) {
        if (skin != 6) return
        val sm = context.getSystemService(SensorManager::class.java)
        sm.unregisterListener(tilter)
        if (on) sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(tilter, it, SensorManager.SENSOR_DELAY_UI) }
    }
    private fun bounds(v: View): RectF {
        var px = 0f
        var py = 0f
        var cur: View? = v
        while (cur != null && cur !== this) {
            px += cur.left + cur.translationX
            py += cur.top + cur.translationY
            cur = cur.parent as? View
        }
        return RectF(px, py, px + v.width, py + v.height)
    }
    // re-measure every frame so the glass tracks animations
    private fun syncGlass() {
        if (skin != 6) return
        glass.rects.clear()
        rows.clear()
        var pane: RectF? = null
        for (i in 0 until page.childCount) {
            val v = page.getChildAt(i)
            if (v.tag != "glass") continue
            val b = bounds(v)
            rows.add(b)
            val p = pane
            if (p == null) pane = RectF(b) else p.union(b)
        }
        val area = pane
        if (area != null) {
            area.inset(-dp(14).toFloat(), -dp(12).toFloat())
            glass.rects.add(area)
        }
        glass.invalidate()
        if (Build.VERSION.SDK_INT >= 33 && frames % 2 == 0) refract()
    }
    // A13+ only
    private fun refract() {
        if (lensBroken) return
        try {
            val s = (shader as? RuntimeShader) ?: RuntimeShader(LENS).also { shader = it }
            val flat = FloatArray(16)
            glass.rects.take(4).forEachIndexed { i, r ->
                flat[i * 4] = r.left
                flat[i * 4 + 1] = r.top
                flat[i * 4 + 2] = r.right
                flat[i * 4 + 3] = r.bottom
            }
            s.setFloatUniform("rects", flat)
            s.setFloatUniform("radius", dp(28).toFloat())
            s.setFloatUniform("tilt", glass.tilt)
            backdrop.setRenderEffect(RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(s, "content"),
                RenderEffect.createBlurEffect(10f, 10f, Shader.TileMode.CLAMP)))

            val g = (glyph as? RuntimeShader) ?: RuntimeShader(GLYPH_GLASS).also { glyph = it }
            val bmp = bgBitmap ?: flatBitmap
            if (bgFor !== bmp || bgSize != width * 10000 + height) {
                bgFor = bmp
                bgSize = width * 10000 + height
                val m = Matrix()
                val k = max(width / bmp.width.toFloat(), height / bmp.height.toFloat())
                m.setScale(k, k)
                m.postTranslate((width - bmp.width * k) / 2f, (height - bmp.height * k) / 2f)
                bgShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { it.setLocalMatrix(m) }
            }
            val sh = bgShader ?: return
            g.setInputShader("bg", sh)
            val rr = FloatArray(16)
            rows.take(4).forEachIndexed { i, r ->
                rr[i * 4] = r.left
                rr[i * 4 + 1] = r.top
                rr[i * 4 + 2] = r.right
                rr[i * 4 + 3] = r.bottom
            }
            g.setFloatUniform("rects", rr)
            val theme = Prefs.theme(context)
            g.setFloatUniform("dim", Color.red(theme) / 255f, Color.green(theme) / 255f, Color.blue(theme) / 255f,
                listOf(0x55, 0x99, 0xCC, 0xF2)[Prefs.get(context, "dim")] / 255f)
            g.setFloatUniform("tilt", glass.tilt)
            g.setFloatUniform("time", frames / 60f)
            page.setRenderEffect(RenderEffect.createRuntimeShaderEffect(g, "content"))
        } catch (e: Exception) {
            lensBroken = true
            page.setRenderEffect(null)
        }
    }
    private fun swap(name: String, who: String, cover: Bitmap?) {
        art.animate().rotationY(90f).setStartDelay(0).setInterpolator(AccelerateInterpolator()).setDuration(if (animate) 170 else 0).withEndAction {
            song.text = name
            artist.text = who
            if (vizMode == 2) {
                art.setImageDrawable(null)
            } else if (cover == null) {
                art.scaleType = ImageView.ScaleType.FIT_CENTER
                art.setPadding(dp(36), dp(36), dp(36), dp(36))
                art.setImageResource(R.drawable.ic_logo)
            } else {
                art.scaleType = ImageView.ScaleType.CENTER_CROP
                art.setPadding(0, 0, 0, 0)
                art.setImageBitmap(cover)
            }
            art.rotationY = -90f
            art.animate().rotationY(0f).setInterpolator(DecelerateInterpolator()).setDuration(if (animate) 280 else 0).start()
            bgBitmap = cover?.let { Bitmap.createScaledBitmap(it, 40, 40, true) }
            backdrop.setImageBitmap(bgBitmap)
            backdrop.alpha = 0f
            backdrop.animate().alpha(1f).setDuration(900).start()
            tint(cover?.let { accentOf(it) } ?: WARM)
        }.start()
        song.alpha = 0f
        song.animate().alpha(1f).setStartDelay(170).setDuration(350).start()
    }
    private fun accentOf(cover: Bitmap): Int {
        val small = Bitmap.createScaledBitmap(cover, 16, 16, true)
        val hsv = FloatArray(3)
        var best = 0.15f
        var pick = WARM
        for (i in 0 until 256) {
            val pixel = small.getPixel(i % 16, i / 16)
            Color.colorToHSV(pixel, hsv)
            if (hsv[1] * hsv[2] > best) {
                best = hsv[1] * hsv[2]
                pick = pixel
            }
        }
        Color.colorToHSV(pick, hsv)
        hsv[1] = minOf(hsv[1], 0.7f)
        hsv[2] = maxOf(hsv[2], 0.9f)
        return Color.HSVToColor(hsv)
    }
    private fun tint(to: Int) {
        ValueAnimator.ofArgb(accent, fixedAccent ?: skinAccent ?: to).apply {
            duration = 700
            addUpdateListener {
                accent = it.animatedValue as Int
                seek.progressTintList = ColorStateList.valueOf(accent)
                seek.thumbTintList = ColorStateList.valueOf(accent)
                playBg.setColor(accent)
                source.setTextColor(accent)
                knob.setColorFilter(accent)
                barsL.color = accent
                barsR.color = accent
                ambient.color = accent
                volume.color = accent
                volume.invalidate()
            }
            start()
        }
    }

    private fun gesture(key: String) {
        val a = Prefs.get(context, key)
        if (locked && a in 6..10) return
        when (a) {
            1 -> play.performClick()
            2 -> ctl()?.skipToNext()
            3 -> ctl()?.skipToPrevious()
            4 -> mode("shuffle")
            5 -> mode("repeat")
            6 -> onMenu("lyrics")
            7 -> onMenu("queue")
            8 -> onMenu("lists")
            9 -> showVolume()
            10 -> onMenu("sleep")
        }
    }
    private fun coverTap() {
        if (Prefs.get(context, "g_double") == 0) {
            gesture("g_tap")
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastTap < 300) {
            removeCallbacks(single)
            lastTap = 0L
            gesture("g_double")
        } else {
            lastTap = now
            postDelayed(single, 300)
        }
    }
    private fun ctl() = MusicWatcher.controller?.transportControls
    private fun action(word: String): PlaybackState.CustomAction? =
        MusicWatcher.controller?.playbackState?.customActions?.firstOrNull { "${it.action} ${it.name}".contains(word, true) }
    private fun mode(word: String) {
        val own = action(word)
        if (own != null) {
            ctl()?.sendCustomAction(own, null)
            return
        }
        val x = compat ?: return
        if (word == "shuffle") {
            val next = (max(0, x.shuffleMode) + 1) % 3
            x.transportControls.setShuffleMode(next)
            say("Shuffle: " + listOf("off", "all songs", "by group")[next])
        } else {
            val next = when (x.repeatMode) { 0 -> 2; 2 -> 1; else -> 0 }
            x.transportControls.setRepeatMode(next)
            say("Repeat: " + listOf("off", "one song", "all")[next])
        }
    }
    // prefer the source app's shuffle/repeat icons
    private fun look(b: ImageButton, word: String, fallback: Int, on: Boolean) {
        val pkg = MusicWatcher.controller?.packageName
        val own = action(word)
        val icon = try {
            if (own == null || pkg == null) null
            else context.packageManager.getResourcesForApplication(pkg).getDrawable(own.icon, null)
        } catch (e: Exception) { null }
        if (icon != null) b.setImageDrawable(icon) else b.setImageResource(fallback)
        b.setColorFilter(if (on || icon != null) accent else Color.WHITE)
    }
    private fun appName(pkg: String) = try {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    private fun showVolume() {
        volume.visibility = View.VISIBLE
        volume.translationX = dp(80).toFloat()
        volume.animate().translationX(0f).setInterpolator(OvershootInterpolator()).setDuration(300).start()
        knob.animate().alpha(0f).start()
        poke()
    }
    private fun poke() {
        removeCallbacks(hideVolume)
        postDelayed(hideVolume, 3000)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun row(tall: Int, top: Int) = LinearLayout.LayoutParams(-1, tall).apply { topMargin = dp(top) }
    private fun box(fill: Int, radius: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat() }
    private fun label(sp: Float, ink: Int): TextView =
        TextView(context).apply { textSize = sp; setTextColor(ink); gravity = Gravity.CENTER }
    private fun button(res: Int, size: Int, act: () -> Unit): ImageButton = ImageButton(context).apply {
        setImageResource(res)
        background = null
        setPadding(0, 0, 0, 0)
        setColorFilter(Color.WHITE)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { setMargins(dp(2), 0, dp(2), 0) }
        setOnClickListener {
            if (haptic) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            act()
        }
        setOnTouchListener { v, e ->
            val to = if (e.action == MotionEvent.ACTION_DOWN) 0.8f else 1f
            if (e.action != MotionEvent.ACTION_MOVE) v.animate().scaleX(to).scaleY(to).setInterpolator(OvershootInterpolator(4f)).setDuration(220).start()
            false
        }
    }
    private fun say(s: String) {
        Toast.makeText(context, s, Toast.LENGTH_SHORT).show()
    }
}
