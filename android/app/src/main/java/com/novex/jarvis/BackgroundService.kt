package com.novex.jarvis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Background mode: a visible foreground service (notification + small orange dot) that listens for
 * "Jarvis ..." while the app is minimised, runs phone commands, and speaks answers.
 */
class BackgroundService : Service() {
    companion object {
        @Volatile var inst: BackgroundService? = null
        @Volatile var appForeground = false
        const val ENDPOINT = "https://wild-queen-d53d.navedpathan7456.workers.dev/"
        const val LANG = "en-IN" // speech recognition language (e.g. "hi-IN" for Hindi)
    }

    private val main = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var speaking = false
    private var running = false
    private var armedUntil = 0L
    private var dot: View? = null
    private var wake: PowerManager.WakeLock? = null
    private lateinit var pb: PhoneBridge
    private val am by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        inst = this
        pb = PhoneBridge(this, null)
        pb.trusted = true
        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                tts?.setLanguage(Locale("en", "IN"))
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { main.post { speaking = false; listenSoon(300) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { main.post { speaking = false; listenSoon(300) } }
                })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        val ch = "jarvis_bg"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(ch, "Jarvis background mode", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, BackgroundService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, ch)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("NOVEX Jarvis is listening")
            .setContentText("Say \"Jarvis ...\" . Tap STOP to turn it off.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_delete, "STOP", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(1, n)
        if (!running) {
            running = true
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "novex:bg").apply { acquire() }
            muteBeeps(true)
            showDot()
            if (!appForeground) listenSoon(300)
        }
        return START_STICKY
    }

    fun pause() { main.post { main.removeCallbacksAndMessages(null); try { sr?.cancel() } catch (_: Exception) {} } }
    fun resumeFromActivity() { main.post { listenSoon(600) } }

    private fun listenSoon(ms: Long) { main.postDelayed({ startListening() }, ms) }

    private fun startListening() {
        if (!running || speaking || appForeground) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { say("Speech recognition is not available on this phone."); return }
        try { sr?.destroy() } catch (_: Exception) {}
        sr = SpeechRecognizer.createSpeechRecognizer(this)
        sr?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                if (t.isBlank()) listenSoon(200) else handle(t)
            }
            override fun onError(e: Int) {
                when (e) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> stopSelf()
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> listenSoon(1500)
                    else -> listenSoon(300)
                }
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANG)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        sr?.startListening(i)
    }

    private fun handle(raw: String) {
        val t = raw.trim()
        val m = Regex("\\b(jarvis|jarvish|jarwis|jarvas|jarvice)\\b", RegexOption.IGNORE_CASE).find(t)
        var cmd: String? = null
        if (m != null) {
            val after = t.substring(m.range.last + 1).trim(' ', ',', '.', ':', '!', '-')
            val before = t.substring(0, m.range.first).trim(' ', ',', '.', ':', '!', '-')
            cmd = if (after.isNotEmpty()) after else before.ifEmpty { null }
            if (cmd == null) { armedUntil = System.currentTimeMillis() + 10000; say("Yes, sir?"); return }
        } else if (System.currentTimeMillis() < armedUntil) {
            armedUntil = 0
            cmd = t
        }
        if (cmd == null) { listenSoon(200); return }
        execute(cmd)
    }

    private fun execute(cmd: String) {
        val low = cmd.lowercase()
        if (Regex("^(stop listening|go to sleep|background band|so jao)").containsMatchIn(low)) {
            say("Going to sleep, sir.")
            main.postDelayed({ stopSelf() }, 2500)
            return
        }
        if (Regex("what('?s| is) the time|\\btime now\\b|kitne baje").containsMatchIn(low)) {
            say("It is " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())); return
        }
        val r = Router.route(cmd)
        if (r == null) { askAi(cmd); return }
        Thread {
            val out = if (r.first == "play_youtube") playYoutube(r.second) else pb.exec(r.first, r.second)
            main.post { say(out.removePrefix("OK: ").removePrefix("ERROR: ").take(300)) }
        }.start()
    }

    private fun post(path: String, body: JSONObject): Pair<Int, String> {
        val token = getSharedPreferences("novex", Context.MODE_PRIVATE).getString("token", "") ?: ""
        val c = URL(ENDPOINT + path).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000
        c.readTimeout = 40000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer $token")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return code to text
    }

    private fun playYoutube(q: String): String {
        return try {
            val (code, body) = post("yt", JSONObject().put("q", q))
            if (code == 401) return "ERROR: Please open the app and log in again."
            val j = JSONObject(body)
            val id = j.optString("id")
            if (id.isEmpty()) return "ERROR: I could not find that video."
            pb.exec("open_url", "https://www.youtube.com/watch?v=$id")
            "OK: Playing " + j.optString("title", q)
        } catch (e: Exception) { "ERROR: I could not reach YouTube." }
    }

    private fun askAi(cmd: String) {
        Thread {
            val reply = try {
                val lang = if (Regex("[\\u0900-\\u097F]").containsMatchIn(cmd)) "hi-IN" else "en-US"
                val ctx = JSONObject().put("now", Date().toString()).put("timezone", TimeZone.getDefault().id)
                val (code, body) = post("", JSONObject().put("message", cmd).put("language", lang).put("context", ctx))
                if (code == 401) "Please open the app and log in again."
                else JSONObject(body).optString("response", "Sorry, I could not answer that.")
            } catch (e: Exception) { "I could not reach my server." }
            main.post { say(reply.take(400)) }
        }.start()
    }

    private fun say(text: String) {
        speaking = true
        try { sr?.cancel() } catch (_: Exception) {}
        val t = tts
        if (t == null) { speaking = false; listenSoon(300); return }
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + System.currentTimeMillis())
    }

    private fun muteBeeps(on: Boolean) {
        val d = if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        for (s in intArrayOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
            try { am.adjustStreamVolume(s, d, 0) } catch (_: Exception) {}
        }
    }

    private fun showDot() {
        if (!Settings.canDrawOverlays(this)) return
        val v = View(this)
        v.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFF8A1F.toInt()) }
        val p = WindowManager.LayoutParams(
            28, 28, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT)
        p.gravity = Gravity.TOP or Gravity.END
        p.x = 12
        p.y = 70
        try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(v, p); dot = v } catch (_: Exception) {}
    }

    private fun hideDot() {
        dot?.let { try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {} }
        dot = null
    }

    override fun onDestroy() {
        running = false
        inst = null
        main.removeCallbacksAndMessages(null)
        try { sr?.destroy() } catch (_: Exception) {}
        tts?.shutdown()
        muteBeeps(false)
        hideDot()
        try { wake?.release() } catch (_: Exception) {}
        super.onDestroy()
    }
}
