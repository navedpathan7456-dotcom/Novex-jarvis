package com.novex.jarvis

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Records one sentence from the mic (the caller is on speaker) and returns it as a base64 WAV, or null if nobody spoke. */
class CallAudio {
    @Volatile private var cancelled = false
    fun cancel() { cancelled = true }

    @SuppressLint("MissingPermission")
    fun listen(): String? {
        val rate = 16000
        val frame = ShortArray(1600) // 100 ms
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        var rec: AudioRecord? = null
        return try {
            val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, frame.size * 4))
            rec = r
            r.startRecording()
            val pcm = ByteArrayOutputStream()
            var floor = 2000.0
            var voiced = 0
            var quiet = 0
            var total = 0
            while (!cancelled && total < 180) { // at most 18 s
                val n = r.read(frame, 0, frame.size)
                if (n <= 0) break
                total++
                var sum = 0.0
                for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
                val level = sqrt(sum / n)
                floor = minOf(floor, maxOf(level, 60.0))
                val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until n) bytes.putShort(frame[i])
                pcm.write(bytes.array())
                if (level > maxOf(300.0, floor * 3)) { voiced++; quiet = 0 } else quiet++
                if (voiced >= 3 && quiet >= 18) break // finished speaking
                if (voiced < 3 && total >= 80) break // 8 s of silence
            }
            if (cancelled || voiced < 3) null else Base64.encodeToString(wav(pcm.toByteArray(), rate), Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        } finally {
            try { rec?.stop() } catch (_: Exception) {}
            rec?.release()
        }
    }

    private fun wav(data: ByteArray, rate: Int): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(data.size)
        return h.array() + data
    }
}
