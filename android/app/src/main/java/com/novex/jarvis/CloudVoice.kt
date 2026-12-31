package com.novex.jarvis

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * ElevenLabs voice for the native side (calls, background "Jarvis", Jarvis Call).
 * Asks the worker's /tts route, keeps the mp3 in the app cache and plays it.
 */
class CloudVoice(private val ctx: Context) {
    companion object {
        @Volatile private var offUntil = 0L // after a failure, do not make Boss wait again for a while
    }

    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    @Volatile private var gen = 0

    fun stop() {
        gen++
        release()
    }

    private fun release() {
        try { player?.release() } catch (_: Exception) {}
        player = null
    }

    fun speak(text: String, mood: String, attrs: AudioAttributes?, onStart: () -> Unit, onDone: () -> Unit, onFail: () -> Unit) {
        stop()
        val my = gen
        if (System.currentTimeMillis() < offUntil) { main.post { if (my == gen) onFail() }; return }
        Thread {
            val file = try { fetch(text.take(900), mood) } catch (_: Exception) { offUntil = System.currentTimeMillis() + 15000; null }
            main.post {
                if (my != gen) return@post // something newer was said, or stop() was called
                if (file == null) { onFail(); return@post }
                try {
                    val p = MediaPlayer()
                    player = p
                    if (attrs != null) p.setAudioAttributes(attrs)
                    p.setDataSource(file.absolutePath)
                    p.setOnCompletionListener { if (my == gen) { release(); onDone() } }
                    p.setOnErrorListener { _, _, _ -> if (my == gen) { release(); file.delete(); onFail() }; true }
                    p.setOnPreparedListener { if (my == gen) { onStart(); it.start() } }
                    p.prepareAsync()
                } catch (e: Exception) { release(); file.delete(); onFail() }
            }
        }.start()
    }

    private fun fetch(text: String, mood: String): File? {
        val dir = File(ctx.cacheDir, "voice").apply { mkdirs() }
        val key = MessageDigest.getInstance("SHA-256").digest("$mood|$text".toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(dir, "$key.mp3")
        if (file.length() > 0) return file
        val token = ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).getString("token", "") ?: ""
        val c = URL(BackgroundService.ENDPOINT + "tts").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 4000
        c.readTimeout = 7000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer $token")
        c.outputStream.use { it.write(JSONObject().put("text", text).put("mood", mood).toString().toByteArray()) }
        val code = c.responseCode
        if (code != 200) {
            offUntil = System.currentTimeMillis() + if (code == 429 || code == 501) 600000 else 15000
            return null
        }
        val tmp = File.createTempFile("v", ".part", dir)
        c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(file)) return null
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(60)?.forEach { it.delete() }
        return file
    }
}
