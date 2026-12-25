package com.pocketdeck

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import java.util.Random
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

private const val RATE = 22050

// synthesised, no audio assets
private class Noise(private val kind: String) {
    private val rnd = Random()
    private val b = DoubleArray(7)
    private var brown = 0.0
    private var soft = 0.0
    private var drop = 0.0
    private var chirp = 0
    private var pitch = 0.0
    private var phase = 0.0
    private var t = 0L

    private fun slow(seconds: Double) = 0.5 + 0.5 * sin(2 * PI * t / (RATE * seconds))
    private fun pink(w: Double): Double {
        b[0] = 0.99886 * b[0] + w * 0.0555179
        b[1] = 0.99332 * b[1] + w * 0.0750759
        b[2] = 0.96900 * b[2] + w * 0.1538520
        b[3] = 0.86650 * b[3] + w * 0.3104856
        b[4] = 0.55000 * b[4] + w * 0.5329522
        b[5] = -0.7616 * b[5] - w * 0.0168980
        val out = b[0] + b[1] + b[2] + b[3] + b[4] + b[5] + b[6] + w * 0.5362
        b[6] = w * 0.115926
        return out * 0.11
    }
    private fun deep(w: Double): Double {
        brown = (brown + 0.02 * w) / 1.02
        return brown * 3.5
    }
    private fun wind(w: Double) = pink(w) * (0.25 + 0.75 * slow(7.0) * slow(19.0))
    private fun birds(): Double {
        if (chirp == 0 && rnd.nextInt(RATE * 2) == 0) {
            chirp = RATE / 8
            pitch = 2400 + rnd.nextDouble() * 1800
        }
        if (chirp == 0) return 0.0
        val k = chirp / (RATE / 8.0)
        phase += 2 * PI * (pitch + (1 - k) * 900) / RATE
        chirp--
        return sin(phase) * k * 0.2
    }
    fun next(): Double {
        t++
        val w = rnd.nextDouble() * 2 - 1
        return when (kind) {
            "White noise" -> w * 0.5
            "Pink noise" -> pink(w)
            "Brown noise" -> deep(w)
            "Ocean" -> deep(w) * (0.2 + 0.8 * slow(10.0))
            "Rain" -> {
                soft = soft * 0.9 + w * 0.1
                if (rnd.nextInt(700) == 0) drop = 0.5 + 0.5 * rnd.nextDouble()
                drop *= 0.985
                (w - soft) * 0.3 + pink(w) * 0.3 + w * drop * 0.4
            }
            "Forest" -> wind(w) * 0.5 + birds()
            else -> wind(w)
        }
    }
}

// countdown -> pause everything -> optional sleep sound for 1h
class SleepService : Service() {
    companion object {
        var running = false
        fun start(c: Context, minutes: Int, sound: String) {
            val go = Intent(c, SleepService::class.java).putExtra("minutes", minutes).putExtra("sound", sound)
            try { c.startForegroundService(go) }
            catch (e: Exception) { Toast.makeText(c, "Open PocketDeck to set a timer", Toast.LENGTH_LONG).show() }
        }
        fun stop(c: Context) {
            c.stopService(Intent(c, SleepService::class.java))
        }
    }
    private val ui = Handler(Looper.getMainLooper())
    private var track: AudioTrack? = null
    private var wake: PowerManager.WakeLock? = null
    @Volatile private var going = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val minutes = intent?.getIntExtra("minutes", 30) ?: 30
        val sound = intent?.getStringExtra("sound") ?: ""
        val end = System.currentTimeMillis() + minutes * 60_000L
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("sleep", "Sleep timer", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, "sleep").setSmallIcon(R.drawable.ic_moon).setContentTitle("Sleep timer")
            .setContentText(if (sound.isEmpty()) "Music stops when it ends" else "Then $sound")
            .setWhen(end).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(2, note)
        running = true
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketdeck:sleep")
        lock.acquire((minutes + 70) * 60_000L)
        wake = lock
        ui.removeCallbacksAndMessages(null)
        ui.postDelayed({ hush(sound) }, minutes * 60_000L)
        return START_NOT_STICKY
    }
    private fun hush(sound: String) {
        MusicWatcher.all.forEach { it.transportControls.pause() }
        if (sound.isEmpty()) stopSelf() else lull(sound)
    }
    private fun lull(kind: String) {
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val size = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(format).setBufferSizeInBytes(size * 4).setTransferMode(AudioTrack.MODE_STREAM).build()
        track = t
        going = true
        t.play()
        thread {
            val noise = Noise(kind)
            val block = ShortArray(2048)
            val total = RATE * 3600L
            var done = 0L
            while (going && done < total) {
                val fade = min(1.0, min(done / (RATE * 5.0), (total - done) / (RATE * 60.0)))
                for (i in block.indices) block[i] = (noise.next() * fade * 9000).toInt().coerceIn(-32000, 32000).toShort()
                t.write(block, 0, block.size)
                done += block.size
            }
            ui.post { stopSelf() }
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        going = false
        ui.removeCallbacksAndMessages(null)
        track?.release()
        wake?.release()
        running = false
        super.onDestroy()
    }
}
