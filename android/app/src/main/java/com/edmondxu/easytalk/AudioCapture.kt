package com.edmondxu.easytalk

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** While EasyTalk speaks, the mic sends silence so the phone's own voice is not transcribed. */
val micMuted = AtomicBoolean(false)

/** 16 kHz mono 16-bit microphone audio, delivered in 100 ms chunks on a background thread. */
class AudioCapture(private val onChunk: (ByteArray, Int, Float) -> Unit) {
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false

    @SuppressLint("MissingPermission")  // checked by MainActivity before starting
    fun start() {
        val rate = 16000
        val chunk = rate / 10 * 2  // 100 ms of 16-bit samples
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, chunk * 4),
        )
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            throw IllegalStateException("麦克风无法启动")
        }
        r.startRecording()
        record = r
        running = true
        thread = Thread({
            val buf = ByteArray(chunk)
            while (running) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (micMuted.get()) buf.fill(0.toByte(), 0, n)
                var peak = 0
                var i = 0
                while (i + 1 < n) {
                    val s = (buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)
                    val v = abs(s.toShort().toInt())
                    if (v > peak) peak = v
                    i += 2
                }
                onChunk(buf, n, peak / 32768f)
            }
        }, "easytalk-mic").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
        record?.let {
            try { it.stop() } catch (_: Exception) { }
            it.release()
        }
        record = null
    }
}
