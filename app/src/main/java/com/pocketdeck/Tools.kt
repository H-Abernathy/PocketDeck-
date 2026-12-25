package com.pocketdeck

import android.app.AlertDialog
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.Random
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

// generated test tones, auto-stop after 30s
object Tones {
    @Volatile private var going = false
    private var track: AudioTrack? = null

    fun stop() {
        going = false
        track?.release()
        track = null
    }

    fun play(kind: String, hz: Double = 1000.0) {
        stop()
        val rate = 44100
        val format = AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val size = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(format).setBufferSizeInBytes(size * 4).setTransferMode(AudioTrack.MODE_STREAM).build()
        track = t
        going = true
        t.play()
        thread {
            val block = ShortArray(2048)
            val rnd = Random()
            val b = DoubleArray(7)
            var n = 0L
            var phase = 0.0
            while (going && n < rate * 30L) {
                for (i in 0 until block.size / 2) {
                    val s = (n + i) / rate.toDouble()
                    var l = 0.0
                    var r = 0.0
                    when (kind) {
                        "sides" -> {
                            val burst = if (s % 0.8 < 0.5) sin(2 * PI * 1000 * s) else 0.0
                            if ((s / 0.8).toLong() % 2 == 0L) l = burst else r = burst
                        }
                        "sweep" -> {
                            phase += 2 * PI * 20.0 * 1000.0.pow((s % 20.0) / 20.0) / rate
                            l = sin(phase)
                            r = l
                        }
                        "pink" -> {
                            val w = rnd.nextDouble() * 2 - 1
                            b[0] = 0.99886 * b[0] + w * 0.0555179; b[1] = 0.99332 * b[1] + w * 0.0750759
                            b[2] = 0.969 * b[2] + w * 0.153852; b[3] = 0.8665 * b[3] + w * 0.3104856
                            b[4] = 0.55 * b[4] + w * 0.5329522; b[5] = -0.7616 * b[5] - w * 0.016898
                            l = (b[0] + b[1] + b[2] + b[3] + b[4] + b[5] + b[6] + w * 0.5362) * 0.11
                            b[6] = w * 0.115926
                            r = l
                        }
                        else -> {
                            l = sin(2 * PI * hz * s)
                            r = l
                        }
                    }
                    block[i * 2] = (l * 0.25 * 32767).toInt().toShort()
                    block[i * 2 + 1] = (r * 0.25 * 32767).toInt().toShort()
                }
                t.write(block, 0, block.size)
                n += block.size / 2
            }
        }
    }
}

fun PlayerActivity.tools() {
    fun test(kind: String, hz: Double = 1000.0): () -> Unit = {
        MusicWatcher.all.forEach { it.transportControls.pause() }
        Tones.play(kind, hz)
        say("Playing. Tap Stop test to end it")
    }
    screen("Headphone tools", listOf("Stop test" to { Tones.stop() }, "More" to { more() }), listOf(
        Row("Start with the volume low", "Every test stops by itself after 30 seconds."),
        Row("Left and right check", "A tone hops between your ears, so you can confirm each side works", emptyList(), test("sides")),
        Row("Frequency sweep", "20 Hz to 20 kHz over 20 seconds. Listen for where it fades or distorts", emptyList(), test("sweep")),
        Row("Tone generator", "Pick a steady tone") { pickTone(::test) },
        Row("Pink noise reference", "Even noise for judging balance and comfort", emptyList(), test("pink")),
        Row("Calibrate volume", "Set a comfortable level and save it for these headphones") { calibrate() },
        Row("Headphone profiles", "Volume and autoplay for each headphones") { profiles() }), "")
}

private fun PlayerActivity.pickTone(test: (String, Double) -> () -> Unit) {
    val names = listOf("100 Hz", "440 Hz", "1 kHz", "5 kHz", "10 kHz", "15 kHz")
    val hz = listOf(100.0, 440.0, 1000.0, 5000.0, 10000.0, 15000.0)
    AlertDialog.Builder(this).setTitle("Tone").setItems(names.toTypedArray()) { _, i -> test("tone", hz[i])() }.show()
}

fun PlayerActivity.calibrate() {
    MusicWatcher.all.forEach { it.transportControls.pause() }
    Tones.play("pink")
    AlertDialog.Builder(this).setTitle("Calibrate volume")
        .setMessage("Use your volume buttons until the noise is comfortable, not loud. Then tap Save.")
        .setPositiveButton("Save") { _, _ ->
            Tones.stop()
            val audio = getSystemService(AudioManager::class.java)
            val pct = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).coerceAtLeast(5)
            val names = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in listOf(3, 4, 8, 11, 22, 26) }
                .map { it.productName.toString() }.distinct()
            if (names.isEmpty()) say("Connect your headphones first")
            else {
                Profiles.add(this, names[0])
                getSharedPreferences("deck", 0).edit().putInt("p.${names[0]}.vol", pct).apply()
                say("Saved $pct% for ${names[0]}")
            }
        }
        .setNegativeButton("Cancel") { _, _ -> Tones.stop() }
        .setOnCancelListener { Tones.stop() }.show()
}
