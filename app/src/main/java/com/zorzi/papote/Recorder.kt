package com.zorzi.papote

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Records the mic as 16 kHz mono 16-bit PCM and reports a 0..1 loudness every
 * 512 samples (32 ms), from the recording thread.
 */
class Recorder(private val onLevel: (Float) -> Unit) {

    class Recording(val wav: ByteArray, val durationMs: Long, val peak: Int)

    companion object {
        private const val RATE = 16_000
        /** 10 minutes of this WAV is about 19 MB, under OpenAI's 25 MB limit. */
        const val MAX_MILLIS = 10 * 60 * 1000L
    }

    private val pcm = ByteArrayOutputStream()
    @Volatile private var running = false
    @Volatile private var peak = 0
    private var record: AudioRecord? = null
    private var worker: Thread? = null

    /** Throws when the mic can't be opened. */
    @SuppressLint("MissingPermission") // Checked by the caller.
    fun start() {
        val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBuffer > 0) { "Microphone unavailable" }
        val r = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuffer, RATE),
        )
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            error("Microphone unavailable")
        }
        r.startRecording()
        if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            r.release()
            error("Microphone busy")
        }
        record = r
        running = true
        worker = thread(name = "papote-recorder") { capture(r) }
    }

    private fun capture(r: AudioRecord) {
        val samples = ShortArray(512)
        val bytes = ByteArray(samples.size * 2)
        while (running) {
            val n = r.read(samples, 0, samples.size)
            if (n < 0) break
            if (n == 0) continue
            var squares = 0.0
            for (i in 0 until n) {
                val s = samples[i].toInt()
                bytes[2 * i] = (s and 0xff).toByte()
                bytes[2 * i + 1] = ((s shr 8) and 0xff).toByte()
                squares += (s * s).toDouble()
                if (abs(s) > peak) peak = abs(s)
            }
            synchronized(pcm) { pcm.write(bytes, 0, n * 2) }
            onLevel(loudness(sqrt(squares / n)))
        }
    }

    /** Speech sits around -52 to -17 dBFS: that range is 0..1. */
    private fun loudness(rms: Double): Float {
        if (rms < 1) return 0f
        val db = 20 * log10(rms / 32768)
        return ((db + 52) / 35).toFloat().coerceIn(0f, 1f)
    }

    fun stop(): Recording {
        release()
        val data = synchronized(pcm) { pcm.toByteArray() }
        return Recording(wav(data), data.size / 2 * 1000L / RATE, peak)
    }

    fun cancel() = release()

    private fun release() {
        running = false
        worker?.join(500)
        record?.let {
            runCatching { it.stop() }
            it.release()
        }
        record = null
    }

    private fun wav(data: ByteArray): ByteArray =
        ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.size); put(data)
        }.array()
}
