package com.pocketdeck

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioManager
import android.view.MotionEvent
import android.view.View
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// side bars, bass at the bottom
class Bars(context: Context, private val fromRight: Boolean) : View(context) {
    var color = Color.WHITE
    val goal = FloatArray(28)
    private val now = FloatArray(28)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    fun step() {
        for (i in now.indices) {
            val ease = if (goal[i] > now[i]) 0.5f else 0.09f
            now[i] += (goal[i] - now[i]) * ease
        }
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        val gap = height / now.size.toFloat()
        val edge = if (fromRight) width.toFloat() else 0f
        for (i in now.indices) {
            val y = height - gap * (i + 0.5f)
            val reach = 2f + now[i] * now[i] * width
            val end = if (fromRight) width - reach else reach
            paint.color = color
            paint.alpha = 55
            paint.strokeWidth = gap * 0.8f
            canvas.drawLine(edge, y, end, y, paint)
            paint.alpha = 230
            paint.strokeWidth = gap * 0.32f
            canvas.drawLine(edge, y, end, y, paint)
        }
    }
}

class VolumeBar(context: Context) : View(context) {
    var color = Color.WHITE
    var touched: () -> Unit = {}
    private val audio = context.getSystemService(AudioManager::class.java)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val level = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toFloat()
        paint.color = 0xCC15181F.toInt()
        canvas.drawRoundRect(0f, 0f, w, h, w / 2, w / 2, paint)
        paint.color = color
        canvas.save()
        canvas.clipRect(0f, h * (1 - level), w, h)
        canvas.drawRoundRect(0f, 0f, w, h, w / 2, w / 2, paint)
        canvas.restore()
        paint.color = if (level > 0.9f) 0xFF0B0E13.toInt() else Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = w * 0.32f
        canvas.drawText("${(level * 100).roundToInt()}", w / 2, w * 0.75f, paint)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, ((1 - event.y / height).coerceIn(0f, 1f) * max).roundToInt(), 0)
        parent?.requestDisallowInterceptTouchEvent(true)
        invalidate()
        touched()
        return true
    }
}

// glitter vis: 28 columns/bands, loud ones launch particles, beats send a shockwave
class Ambient(context: Context) : View(context) {
    var color = Color.WHITE
    var cy = 0f
    var span = 0f
    var pulse = 0f
    val bands = FloatArray(28)
    private val cap = 520
    private val rnd = java.util.Random(3)
    private val qx = FloatArray(cap)
    private val qy = FloatArray(cap)
    private val qvx = FloatArray(cap)
    private val qvy = FloatArray(cap)
    private val life = FloatArray(cap)
    private val size = FloatArray(cap)
    private val tilt = FloatArray(cap)
    private val tiltSpeed = FloatArray(cap)
    private val rot = FloatArray(cap)
    private val rotSpeed = FloatArray(cap)
    private val phase = FloatArray(cap)
    private val shape = IntArray(cap)
    private val tone = IntArray(cap)
    private val alive = BooleanArray(cap)
    private val level = FloatArray(28)
    private val acc = FloatArray(28)
    private val shards = Array(8) { s ->
        val sides = 3 + s % 4
        Path().apply {
            for (k in 0 until sides) {
                val a = 6.2832f * k / sides + (rnd.nextFloat() - 0.5f) * 0.9f
                val r = 0.6f + rnd.nextFloat() * 0.4f
                if (k == 0) moveTo(cos(a) * r, sin(a) * r) else lineTo(cos(a) * r, sin(a) * r)
            }
            close()
        }
    }
    private val sprite: Bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
    private val flake = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        colorFilter = PorterDuffColorFilter(0xFFDCE8FF.toInt(), PorterDuff.Mode.SRC_IN)
    }
    private val box = RectF()
    private var cursor = 0
    private var last = 0L
    private var prev = 0f
    private var t = 0f

    init {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(32f, 32f, 32f, intArrayOf(Color.WHITE, 0x55FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.2f, 1f), Shader.TileMode.CLAMP)
        Canvas(sprite).drawCircle(32f, 32f, 32f, p)
    }
    private fun tint(i: Int): Int = when (tone[i]) {
        0 -> 0xFFEAF2FF.toInt()
        1 -> 0xFFFFE2A8.toInt()
        2 -> Color.WHITE
        3 -> 0xFFBFD8FF.toInt()
        else -> color
    }
    // apex height follows band energy
    private fun launch(b: Int, x: Float, floor: Float, colW: Float, g: Float) {
        val i = cursor
        cursor = (cursor + 1) % cap
        val apex = span * (0.12f + 0.95f * level[b]) * (0.8f + 0.2f * rnd.nextFloat())
        qx[i] = x + (rnd.nextFloat() - 0.5f) * colW
        qy[i] = floor
        qvx[i] = (rnd.nextFloat() - 0.5f) * colW * 2f
        qvy[i] = -sqrt(2f * g * apex) * 1.12f
        life[i] = 1f
        size[i] = 1f + rnd.nextFloat() * rnd.nextFloat() * rnd.nextFloat() * 4.5f
        tilt[i] = rnd.nextFloat() * 6.2832f
        tiltSpeed[i] = (rnd.nextFloat() - 0.5f) * 10f
        rot[i] = rnd.nextFloat() * 360f
        rotSpeed[i] = (rnd.nextFloat() - 0.5f) * 240f
        phase[i] = rnd.nextFloat() * 6.2832f
        shape[i] = rnd.nextInt(8)
        tone[i] = rnd.nextInt(5)
        alive[i] = true
    }
    fun step() {
        val clock = System.nanoTime()
        val dt = if (last == 0L) 0.016f else ((clock - last) / 1e9f).coerceIn(0.004f, 0.05f)
        last = clock
        t += dt
        if (span <= 0f) return
        val left = width / 2f - span / 2f
        val floor = cy + span / 2f
        val colW = span / 28f
        val g = span * 7f
        for (b in 0 until 28) {
            level[b] += (bands[b] - level[b]) * (if (bands[b] > level[b]) 0.6f else 0.12f)
            acc[b] += level[b] * level[b] * 80f * dt
            while (acc[b] >= 1f) {
                acc[b] -= 1f
                launch(b, left + (b + 0.5f) * colW, floor, colW, g)
            }
        }
        val beat = pulse > 0.85f && prev <= 0.85f
        prev = pulse
        for (i in 0 until cap) {
            if (!alive[i]) continue
            if (beat) {
                qvy[i] -= span * 0.9f
                qvx[i] += (qx[i] - width / 2f) * 0.8f
            }
            qvy[i] += g * dt
            val drag = 1f - 1.1f * dt
            qvx[i] *= drag
            qvy[i] *= drag
            qx[i] += qvx[i] * dt
            qy[i] += qvy[i] * dt
            if (qy[i] > floor) {
                qy[i] = floor
                qvy[i] = if (qvy[i] > span * 0.3f) -qvy[i] * 0.42f else 0f
                qvx[i] *= 0.85f
            }
            if (qx[i] < left) {
                qx[i] = left
                qvx[i] = -qvx[i] * 0.5f
            }
            if (qx[i] > left + span) {
                qx[i] = left + span
                qvx[i] = -qvx[i] * 0.5f
            }
            life[i] -= dt * (if (qy[i] >= floor && qvy[i] == 0f) 1.2f else 0.3f)
            if (life[i] <= 0f) alive[i] = false
            tilt[i] += tiltSpeed[i] * dt * (1f + pulse * 2f)
            rot[i] += rotSpeed[i] * dt
        }
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        if (span <= 0f) return
        val unit = resources.displayMetrics.density
        val left = width / 2f - span / 2f
        val floor = cy + span / 2f
        val colW = span / 28f
        bar.color = color
        for (b in 0 until 28) {
            val h = span * 0.3f * level[b]
            for (k in 0..2) {
                bar.alpha = 40 - k * 12
                canvas.drawRoundRect(left + b * colW + colW * 0.18f + k, floor - h * (1f - k * 0.28f),
                    left + (b + 1) * colW - colW * 0.18f - k, floor, colW * 0.3f, colW * 0.3f, bar)
            }
        }
        bar.alpha = (70 + pulse * 150).toInt().coerceAtMost(255)
        bar.strokeWidth = unit * 1.5f
        canvas.drawLine(left, floor, left + span, floor, bar)
        val light = t * 0.9f
        for (i in 0 until cap) {
            if (!alive[i]) continue
            val squash = max(0.1f, abs(cos(tilt[i])))
            val flash = Math.pow(max(0.0, cos((tilt[i] * 2 + phase[i] - light).toDouble())), 8.0).toFloat()
            val a = ((0.25f + 0.75f * flash) * (life[i] * 1.4f).coerceAtMost(1f)).coerceIn(0f, 1f)
            val s = size[i] * unit * (1f + pulse * 0.4f)
            canvas.save()
            canvas.translate(qx[i], qy[i])
            canvas.rotate(rot[i])
            canvas.scale(s, s * squash)
            flake.color = tint(i)
            flake.alpha = (a * 255).toInt()
            canvas.drawPath(shards[shape[i]], flake)
            canvas.restore()
            if (flash > 0.6f) {
                glow.alpha = (flash * a * 150).toInt()
                val g = s * (2.2f + flash * 2f)
                box.set(qx[i] - g, qy[i] - g, qx[i] + g, qy[i] + g)
                canvas.drawBitmap(sprite, null, box, glow)
            }
        }
    }
}

class Aurora(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hues = intArrayOf(0xFF1FD6A4.toInt(), 0xFF7A5CFF.toInt(), 0xFF2B8CFF.toInt())
    private var t = 0f
    override fun onDraw(canvas: Canvas) {
        t += 0.006f
        for (i in hues.indices) {
            val x = width * (0.5f + 0.4f * sin(t * (1 + i * 0.6f) + i * 2f))
            val y = height * (0.3f + 0.25f * cos(t * (0.8f + i * 0.5f) + i))
            val r = width * 0.8f
            paint.shader = RadialGradient(x, y, r, (hues[i] and 0x00FFFFFF) or 0x55000000, hues[i] and 0x00FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, r, paint)
        }
        postInvalidateOnAnimation()
    }
}

class NeonGrid(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3f; color = 0x88FF2BD6.toInt() }
    private var t = 0f
    override fun onDraw(canvas: Canvas) {
        t = (t + 0.01f) % 1f
        val horizon = height * 0.55f
        val mid = width / 2f
        for (i in -8..8) canvas.drawLine(mid, horizon, mid + i * width * 0.28f, height.toFloat(), paint)
        for (k in 0 until 9) {
            val f = (k + t) / 9f
            val y = horizon + (height - horizon) * f * f
            canvas.drawLine(0f, y, width.toFloat(), y, paint)
        }
        postInvalidateOnAnimation()
    }
}

// glass pane: shadow, gradient, top-left rim, tilt sheen
class Glass(context: Context) : View(context) {
    val rects = mutableListOf<RectF>()
    var tilt = 0f
    var corner = 60f
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    override fun onDraw(canvas: Canvas) {
        for (r in rects) {
            shadow.alpha = 18
            for (k in 1..4) canvas.drawRoundRect(r.left - k * 4f, r.top + k * 3f, r.right + k * 4f, r.bottom + k * 7f,
                corner + k * 4f, corner + k * 4f, shadow)
            fill.shader = LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(0x38FFFFFF, 0x10FFFFFF), null, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(r, corner, corner, fill)
            canvas.save()
            path.reset()
            path.addRoundRect(r, corner, corner, Path.Direction.CW)
            canvas.clipPath(path)
            val cx = r.left + r.width() * (0.5f + 0.7f * tilt)
            sheen.shader = LinearGradient(cx - r.width() * 0.3f, r.top, cx + r.width() * 0.3f, r.bottom,
                intArrayOf(0x00FFFFFF, 0x40FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
            canvas.drawRect(r, sheen)
            canvas.restore()
            edge.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
                intArrayOf(0xEEFFFFFF.toInt(), 0x33FFFFFF, 0x14FFFFFF, 0x88FFFFFF.toInt()), floatArrayOf(0f, 0.4f, 0.7f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRoundRect(r, corner, corner, edge)
        }
    }
}
