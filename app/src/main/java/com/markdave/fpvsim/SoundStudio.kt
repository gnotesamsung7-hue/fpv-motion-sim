package com.markdave.fpvsim

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

enum class SoundEvent(val label: String) {
    GAP_CLEAR("Gap cleared"), CLIP("Clip / bump"), STREAK("Streak x5"),
    START("Start / reset"), CONNECT("Controller connected"), REC("Recording start/stop"),
    BOOT("Boot sound"), BUTTON("Button tap"), WHOOSH("Screen change"),
}

/**
 * In-game sound studio: record your own voice-over for each event with the mic, preview it,
 * or reset to the built-in synthesized sound. Recordings are saved in the app's private storage.
 */
class SoundStudio(private val context: Context) {
    private val dir = File(context.filesDir, "sounds").apply { mkdirs() }
    private val tones = HashMap<SoundEvent, AudioTrack>()
    private var recorder: MediaRecorder? = null
    var recordingEvent: SoundEvent? = null
        private set
    private var player: MediaPlayer? = null

    fun file(e: SoundEvent) = File(dir, e.name + ".m4a")
    fun hasCustom(e: SoundEvent) = file(e).let { it.exists() && it.length() > 0 }

    fun play(e: SoundEvent) {
        if (recordingEvent != null || Fx.muted || Fx.volume <= 0f) return
        if (hasCustom(e)) {
            try {
                player?.release()
                player = MediaPlayer().apply {
                    setDataSource(file(e).absolutePath)
                    setVolume(Fx.volume, Fx.volume)
                    setOnCompletionListener { it.release(); if (player === it) player = null }
                    prepare(); start()
                }
                return
            } catch (_: Exception) {}
        }
        playTone(e)
    }

    private fun playTone(e: SoundEvent) {
        val t = tones.getOrPut(e) { makeTrack(synth(e)) }
        try {
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.setVolume(Fx.volume)
            t.reloadStaticData()
            t.play()
        } catch (_: Exception) {}
    }

    private fun synth(e: SoundEvent): ShortArray {
        val rate = 22050
        val notes: List<Pair<Float, Float>> = when (e) {   // (frequency Hz, seconds)
            SoundEvent.GAP_CLEAR -> listOf(880f to 0.09f, 1320f to 0.14f)
            SoundEvent.CLIP -> listOf(150f to 0.2f)
            SoundEvent.STREAK -> listOf(660f to 0.07f, 880f to 0.07f, 1100f to 0.07f, 1320f to 0.18f)
            SoundEvent.START -> listOf(523f to 0.1f, 784f to 0.18f)
            SoundEvent.CONNECT -> listOf(1000f to 0.07f, 1500f to 0.12f)
            SoundEvent.REC -> listOf(1200f to 0.12f)
            SoundEvent.BOOT -> listOf(110f to 0.7f)
            SoundEvent.BUTTON -> listOf(1800f to 0.035f)
            SoundEvent.WHOOSH -> listOf(0f to 0.32f)
        }
        val total = notes.sumOf { (it.second * rate).toInt() }
        val out = ShortArray(total)
        var i = 0
        val noise = java.util.Random(3)
        var lp = 0f
        for ((f, d) in notes) {
            val n = (d * rate).toInt()
            for (k in 0 until n) {
                val tt = k.toFloat() / rate
                var env = exp(-tt * 9f) * (if (k < 200) k / 200f else 1f)
                var v = sin(2 * PI * f * tt).toFloat()
                if (e == SoundEvent.CLIP) v = if (v > 0) 0.7f else -0.7f   // buzzy square for bumps
                if (e == SoundEvent.BOOT) {                                // low hum rising an octave, with a soft fifth
                    val fr = 110f * (1f + tt / d)
                    v = (sin(2 * PI * fr * tt) * 0.7 + sin(2 * PI * fr * 1.5 * tt) * 0.3).toFloat()
                    env = sin(PI * tt / d).toFloat() * 0.8f
                }
                if (e == SoundEvent.WHOOSH) {                              // filtered noise sweeping up then fading
                    val cut = 0.05f + 0.5f * (tt / d)
                    lp += (noise.nextFloat() * 2f - 1f - lp) * cut
                    v = lp * 1.6f
                    env = sin(PI * tt / d).toFloat()
                }
                if (e == SoundEvent.BUTTON) env *= 0.5f
                out[i++] = (v.coerceIn(-1f, 1f) * env * 0.6f * Short.MAX_VALUE).toInt().toShort()
            }
        }
        return out
    }

    private fun makeTrack(pcm: ShortArray): AudioTrack {
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(22050).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        t.write(pcm, 0, pcm.size)
        return t
    }

    /** Start recording the mic for an event. Caller must hold RECORD_AUDIO permission. */
    fun startRecording(e: SoundEvent): Boolean {
        stopRecording()
        val tmp = File(dir, e.name + ".tmp.m4a")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(96_000)
            r.setOutputFile(tmp.absolutePath)
            r.prepare(); r.start()
            recorder = r; recordingEvent = e
            true
        } catch (_: Exception) {
            r.release(); false
        }
    }

    /** Stop recording and keep the take. Returns true if saved. */
    fun stopRecording(): Boolean {
        val r = recorder ?: return false
        val e = recordingEvent
        recorder = null; recordingEvent = null
        var ok = true
        try { r.stop() } catch (_: RuntimeException) { ok = false }
        r.release()
        if (e == null) return false
        val tmp = File(dir, e.name + ".tmp.m4a")
        return if (ok && tmp.length() > 0) { file(e).delete(); tmp.renameTo(file(e)) } else { tmp.delete(); false }
    }

    fun reset(e: SoundEvent) { file(e).delete() }

    fun release() {
        stopRecording()
        player?.release(); player = null
        tones.values.forEach { it.release() }; tones.clear()
    }
}
