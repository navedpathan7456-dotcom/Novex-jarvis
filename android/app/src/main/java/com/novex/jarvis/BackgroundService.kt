package com.novex.jarvis

import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import org.vosk.android.RecognitionListener as VoskListener
import java.io.File
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.Manifest
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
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
        const val USE_GRAMMAR = true // wake detector only listens for "jarvis"; set false if wake never triggers
        const val ANSWER_AFTER_MS = 20000L // pick up an unanswered call after this long
        const val CALL_MAX_MS = 180000L    // hang up after this long no matter what
        const val OWNER = "Naved"
        const val OWNER_HI = "नावेद"
        const val LANG = "en-IN" // speech recognition language (e.g. "hi-IN" for Hindi)
    }

    private val main = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    private var tts: JTts? = null
    private var speaking = false
    private var srGen = 0
    private var sayGen = 0
    private var running = false
    private var armedUntil = 0L
    private var dot: View? = null
    private var wake: PowerManager.WakeLock? = null
    private var tone: ToneGenerator? = null
    private var vModel: Model? = null
    private var vRec: Recognizer? = null
    private var vSvc: SpeechService? = null
    private var vLoading = false
    private var wakeOn = false
    private val callHandler = Handler(Looper.getMainLooper())
    private var callNum: String? = null
    private var ringTimer: Runnable? = null
    private var autoAnswered = false
    private var callMode = false
    private var callMsg = ""
    private var callTries = 0
    private var callHindi = true
    private var ringing = false
    private var callTalk = false
    private var callTurns = 0
    private var csr: SpeechRecognizer? = null
    private val callLog = ArrayList<Pair<String, String>>() // role to text
    private var callSession = 0
    private var callEar: CallAudio? = null
    private val wakeRe = Regex("\\b(jarvis|jarvish|jarwis|jarvas|jarvice|jervis)\\b|जार्?विस|जारविस|जरविस|जार्विश", RegexOption.IGNORE_CASE)
    private lateinit var pb: PhoneBridge
    private val am by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        inst = this
        pb = PhoneBridge(this, null)
        pb.trusted = true
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 70) } catch (_: Exception) { null }
        initVosk()
        initCallAssistant()
        main.postDelayed(watchdog, 60000)
        tts = JTts(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                tts?.setLanguage(Locale("en", "IN"))
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { main.post { if (id != null && id.startsWith("call_")) onCallSpeechDone(id) else { speaking = false; listenSoon(300) } } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { main.post { if (id != null && id.startsWith("call_")) onCallSpeechDone(id) else { speaking = false; listenSoon(300) } } }
                })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { setOff(true); stopSelf(); return START_NOT_STICKY }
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
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(1, n)
        } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
        if (!running) {
            running = true
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "novex:bg").apply { acquire() }
            muteBeeps(true)
            showDot()
            if (!appForeground) listenSoon(300)
        }
        return START_STICKY
    }

    private fun setOff(v: Boolean) { getSharedPreferences("novex", Context.MODE_PRIVATE).edit().putBoolean("bg_off", v).apply() }
    /** Offline wake word with Vosk: model sits in assets/model-en, it only listens for "jarvis". Falls back to the old speech loop if the model is missing. */
    private fun initVosk() {
        vLoading = true
        Thread {
            var m: Model? = null
            try {
                val dir = File(filesDir, "vosk-model")
                if (!File(dir, "am/final.mdl").exists()) { dir.deleteRecursively(); copyAssets("model-en", dir) }
                m = Model(dir.absolutePath)
            } catch (e: Throwable) { m = null }
            main.post { vModel = m; vLoading = false; if (running) listenSoon(100) }
        }.start()
    }

    private fun copyAssets(src: String, dst: File) {
        val list = assets.list(src) ?: return
        if (list.isEmpty()) {
            try {
                dst.parentFile?.mkdirs()
                assets.open(src).use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
            } catch (_: java.io.IOException) {}
        } else {
            dst.mkdirs()
            for (n in list) copyAssets("$src/$n", File(dst, n))
        }
    }

    private fun wakeHit(h: String) = Regex("jarvis|jarvish|jervis|jar vis", RegexOption.IGNORE_CASE).containsMatchIn(h)

    private fun startWake() {
        val m = vModel ?: return
        if (!running || speaking || appForeground || wakeOn || callMode) return
        try {
            val rec = if (USE_GRAMMAR) Recognizer(m, 16000f, "[\"jarvis\", \"hey jarvis\", \"[unk]\"]") else Recognizer(m, 16000f)
            val svc = SpeechService(rec, 16000f)
            vRec = rec
            vSvc = svc
            wakeOn = true
            val ok = svc.startListening(object : VoskListener {
                override fun onPartialResult(h: String?) { if (wakeOn && h != null && wakeHit(h)) onWake() }
                override fun onResult(h: String?) { if (wakeOn && h != null && wakeHit(h)) onWake() }
                override fun onFinalResult(h: String?) {}
                override fun onError(e: Exception?) { stopWake(); listenSoon(2000) }
                override fun onTimeout() {}
            })
            if (!ok) { stopWake(); listenSoon(2000) }
        } catch (e: Exception) { stopWake(); listenSoon(2000) }
    }

    private fun stopWake() {
        val s = vSvc
        val r = vRec
        wakeOn = false
        vSvc = null
        vRec = null
        try { s?.stop() } catch (_: Exception) {}
        try { s?.shutdown() } catch (_: Exception) {}
        try { r?.close() } catch (_: Exception) {}
    }

    /** Boss, ye dekhiye: Jarvis calls you by itself when something needs attention (low battery for now). */
    private var lowBatSaid = false
    private val watchdog = object : Runnable {
        override fun run() {
            try {
                if (!getSharedPreferences("novex", Context.MODE_PRIVATE).getBoolean("watch_off", false)) {
                    val bm = getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
                    val lvl = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    if (lvl in 1..15 && !bm.isCharging) {
                        if (!lowBatSaid) { lowBatSaid = true; JarvisCall.ring(this@BackgroundService, "Boss, ye dekhiye, battery sirf $lvl percent bachi hai. Charger laga dijiye.") }
                    } else if (lvl > 25 || bm.isCharging) lowBatSaid = false
                }
            } catch (_: Exception) {}
            main.postDelayed(this, 120000)
        }
    }

    private fun onWake() {
        if (!running || speaking || appForeground) return
        stopWake()
        beep()
        main.postDelayed({ startListening(true) }, 250)
    }

    private fun handleCommand(raw: String) {
        val t = raw.trim()
        val m = wakeRe.find(t)
        var cmd = t
        if (m != null) {
            val a = t.substring(m.range.last + 1).trim(' ', ',', '.', ':', '!', '-')
            cmd = if (a.isNotEmpty()) a else t.substring(0, m.range.first).trim(' ', ',', '.', ':', '!', '-')
        }
        if (cmd.isBlank()) { listenSoon(200); return }
        execute(cmd)
    }

    private fun beep() { try { tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150) } catch (_: Exception) {} }

    // ------------------------------------------------------------------
    // CALL ASSISTANT: if you do not pick up within ANSWER_AFTER_MS, Jarvis answers on speaker,
    // talks to the caller, listens for a message, hangs up and leaves you a notification.
    // ------------------------------------------------------------------
    private val phoneRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val st = i.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            val num = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
            main.post { onPhoneState(st, num) }
        }
    }

    private fun initCallAssistant() {
        val f = IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(phoneRx, f, Context.RECEIVER_EXPORTED) else registerReceiver(phoneRx, f)
        } catch (_: Exception) {}
    }

    private fun autoAnswerOn() = getSharedPreferences("novex", Context.MODE_PRIVATE).getBoolean("auto_answer", true)
    private fun setAuto(v: Boolean) { getSharedPreferences("novex", Context.MODE_PRIVATE).edit().putBoolean("auto_answer", v).apply() }

    private fun cancelRing() { ringTimer?.let { callHandler.removeCallbacks(it) }; ringTimer = null }

    private fun onPhoneState(st: String, num: String?) {
        when (st) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                ringing = true
                if (!num.isNullOrBlank()) callNum = num
                if (ringTimer == null && !callMode && autoAnswerOn()) {
                    val r = Runnable { ringTimer = null; answerNow() }
                    ringTimer = r
                    callHandler.postDelayed(r, ANSWER_AFTER_MS)
                }
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                ringing = false
                cancelRing()
                if (autoAnswered && !callMode) startCallScript()
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                ringing = false
                cancelRing()
                if (autoAnswered || callMode) finishCall()
                callNum = null
            }
        }
    }

    private fun answerNow(): Boolean {
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            autoAnswered = true
            (getSystemService(Context.TELECOM_SERVICE) as TelecomManager).acceptRingingCall()
            true
        } catch (e: Exception) { autoAnswered = false; false }
    }

    /** "Jarvis, call utha lo" (message mode) or "Jarvis, usse baat karo" (talk mode, up to a few turns with the AI). */
    fun answerByVoice(talk: Boolean): String {
        if (!ringing) return "ERROR: No call is ringing right now"
        cancelRing()
        callTalk = talk
        return if (answerNow()) (if (talk) "OK: Picking up and talking to the caller" else "OK: Picking up and taking a message")
        else "ERROR: Allow the Phone permission for NOVEX Jarvis first"
    }

    /** "" when nothing is ringing, otherwise the contact name or the number. */
    fun callerLabel(): String {
        if (!ringing) return ""
        val n = callNum ?: return "an unknown number"
        return lookupName(n) ?: n.filter { it.isDigit() }.toList().joinToString(" ")
    }

    private fun startCallScript() {
        callMode = true
        callMsg = ""
        callTries = 0
        callTurns = 0
        callLog.clear()
        callSession++
        stopWake()
        try { sr?.cancel() } catch (_: Exception) {}
        try {
            am.isSpeakerphoneOn = true
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0)
        } catch (_: Exception) {}
        val t = tts
        if (t != null) {
            t.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            val r = t.setLanguage(Locale("hi", "IN"))
            callHindi = r == TextToSpeech.LANG_AVAILABLE || r == TextToSpeech.LANG_COUNTRY_AVAILABLE || r == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
            if (!callHindi) t.setLanguage(Locale("en", "IN"))
        }
        callHandler.postDelayed({ endCallNow() }, CALL_MAX_MS)
        callHandler.postDelayed({
            if (!callMode) return@postDelayed
            val hello = if (callHindi)
                "नमस्ते! मैं जार्विस बोल रहा हूँ, $OWNER_HI सर का एआई असिस्टेंट। $OWNER_HI सर अभी बिज़ी हैं। अगर आपका कोई नोट या मैसेज है तो आप बता दीजिए, मैं $OWNER_HI सर को बता दूँगा।"
            else "Hello! This is Jarvis, $OWNER sir's A I assistant. $OWNER sir is busy right now. If you have a message, please tell me and I will pass it on to him."
            callLog.add("assistant" to hello)
            JTts.mood = "happy"
            callSay("call_greet", hello)
        }, 1200)
    }

    private fun callSay(id: String, text: String) {
        val t = tts
        if (t == null) { callHandler.post { onCallSpeechDone(id) }; return }
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun onCallSpeechDone(id: String) {
        if (!callMode) return
        when (id) {
            "call_greet", "call_retry", "call_reply" -> listenCaller()
            "call_bye" -> endCallNow()
        }
    }

    private fun bye() = if (callHindi) "ठीक है, मैं आपका संदेश $OWNER_HI सर तक पहुँचा दूँगा। धन्यवाद, अपना ध्यान रखिए।" else "Alright, I will pass your message to $OWNER sir. Thank you, take care."

    /** Android gives ordinary apps silence during a call; with the accessibility service on, we may record the mic ourselves. */
    private fun listenCaller() {
        if (!callMode) return
        callTries++
        if (JarvisAccessibilityService.inst != null && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            val session = callSession
            val ear = CallAudio()
            callEar = ear
            Thread {
                val wav = ear.listen()
                main.post {
                    if (!callMode || session != callSession) return@post
                    if (wav == null) failTry() else askCallAi(JSONObject().put("audio", wav))
                }
            }.start()
        } else listenWithPhone()
    }

    /** Fallback: the phone's own speech recogniser. */
    private fun listenWithPhone() {
        try { csr?.destroy() } catch (_: Exception) {}
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { callSay("call_bye", byeFail()); return }
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        csr = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) {
                val t = Hear.best(b)
                if (t.isBlank()) failTry() else askCallAi(JSONObject().put("text", t))
            }
            override fun onError(e: Int) { failTry() }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        r.startListening(Hear.intent(if (callHindi) "hi-IN" else "en-IN"))
    }

    private fun historyJson(log: List<Pair<String, String>>): org.json.JSONArray {
        val a = org.json.JSONArray()
        for ((role, text) in log) a.put(JSONObject().put("role", role).put("content", text))
        return a
    }

    private fun askCallAi(input: JSONObject) {
        val session = callSession
        input.put("history", historyJson(callLog)).put("lang", if (callHindi) "hi-IN" else "en-US")
        Thread {
            val res = try {
                val (code, body) = post("call", input)
                if (code >= 400) null else JSONObject(body)
            } catch (e: Exception) { null }
            main.post {
                if (!callMode || session != callSession) return@post
                if (res == null) { callSay("call_bye", bye()); return@post }
                val heard = res.optString("heard")
                val reply = res.optString("response")
                if (heard.isBlank() || reply.isBlank()) { failTry(); return@post }
                callLog.add("user" to heard)
                callLog.add("assistant" to reply)
                callMsg = if (callMsg.isEmpty()) heard else "$callMsg | $heard"
                callTries = 0
                callTurns++
                JTts.mood = res.optString("mood", "calm")
                val limit = if (callTalk) 6 else 1 // message mode: take one message, then say bye
                val over = res.optBoolean("end") || callTurns >= limit
                callSay(if (over) "call_bye" else "call_reply", if (callTurns >= limit && !res.optBoolean("end")) bye() else reply.take(300))
            }
        }.start()
    }

    private fun byeFail() = if (callHindi) "कोई बात नहीं, कृपया थोड़ी देर बाद फिर से कॉल कीजिए। धन्यवाद।" else "No problem, please call again later. Thank you."

    private fun failTry() {
        if (!callMode) return
        if (callTries < 2) callSay("call_retry", if (callHindi) "माफ़ कीजिए, मैं सुन नहीं पाया। कृपया फिर से बताइए।" else "Sorry, I could not hear you. Please say it again.")
        else callSay("call_bye", if (callMsg.isEmpty()) byeFail() else bye())
    }

    private fun endCallNow() {
        callEar?.cancel()
        try { csr?.cancel() } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= 28 && checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            try { (getSystemService(Context.TELECOM_SERVICE) as TelecomManager).endCall() } catch (_: Exception) {}
        }
    }

    private fun finishCall() {
        val msg = callMsg.trim()
        val number = callNum
        val wasAuto = autoAnswered
        callHandler.removeCallbacksAndMessages(null)
        ringTimer = null
        try { csr?.destroy() } catch (_: Exception) {}
        csr = null
        callEar?.cancel()
        callEar = null
        JTts.mood = "calm"
        try { tts?.stop() } catch (_: Exception) {}
        try { am.isSpeakerphoneOn = false } catch (_: Exception) {}
        tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        tts?.setLanguage(Locale("en", "IN"))
        autoAnswered = false
        callMode = false
        callTalk = false
        callTurns = 0
        callMsg = ""
        if (wasAuto) saveCallNote(number, msg, ArrayList(callLog))
        callSession++
        listenSoon(800)
    }

    private fun lookupName(num: String): String? {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            contentResolver.query(
                Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num)),
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) { null }
    }

    /** Asks the server for a short note; if that fails the caller's own words are kept. */
    private fun saveCallNote(num: String?, msg: String, log: List<Pair<String, String>>) {
        Thread {
            var note = msg
            if (msg.isNotEmpty()) try {
                val (code, body) = post("call", JSONObject().put("summary", true).put("history", historyJson(log)))
                if (code < 400) note = JSONObject(body).optString("note").ifBlank { msg }
            } catch (_: Exception) {}
            main.post { postCallNote(num, note) }
        }.start()
    }

    private fun postCallNote(num: String?, msg: String) {
        val who = if (num.isNullOrBlank()) "Unknown number" else (lookupName(num) ?: num)
        val ch = "jarvis_calls"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(ch, "Jarvis call assistant", NotificationManager.IMPORTANCE_DEFAULT))
        val body = if (msg.isEmpty()) "Jarvis picked up, but could not hear a message." else "Message: $msg"
        CallNotes.addMessage(this, who, body)
        val n = Notification.Builder(this, ch)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("Jarvis answered: $who")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .build()
        try { nm.notify((System.currentTimeMillis() % 100000).toInt() + 100, n) } catch (_: Exception) {}
    }

    fun pause() { main.post {
        main.removeCallbacksAndMessages(null)
        speaking = false
        srGen++
        stopWake()
        try { sr?.cancel() } catch (_: Exception) {}
        main.postDelayed(watchdog, 60000)
    } }
    fun resumeFromActivity() { main.post { listenSoon(600) } }

    private fun listenSoon(ms: Long) { main.postDelayed({ startListening() }, ms) }

    private fun startListening(commandOnly: Boolean = false) {
        if (!running || speaking || appForeground || callMode) return
        if (!commandOnly) {
            if (vLoading) { listenSoon(500); return }
            if (vModel != null) { startWake(); return }
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { say("Speech recognition is not available on this phone."); return }
        try { sr?.destroy() } catch (_: Exception) {}
        val gen = ++srGen
        sr = SpeechRecognizer.createSpeechRecognizer(this)
        sr?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) {
                srGen++
                val t = Hear.best(b)
                if (t.isBlank()) listenSoon(200) else if (commandOnly) handleCommand(t) else handle(t)
            }
            override fun onError(e: Int) {
                srGen++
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
        sr?.startListening(Hear.intent(LANG))
        // some phones never call back; restart the mic instead of staying stuck
        main.postDelayed({ if (gen == srGen && running) { try { sr?.cancel() } catch (_: Exception) {}; listenSoon(300) } }, 20000)
    }

    private fun handle(raw: String) {
        val t = raw.trim()
        val m = Regex("\\b(jarvis|jarvish|jarwis|jarvas|jarvice|jervis)\\b|जार्?विस|जारविस|जरविस|जार्विश", RegexOption.IGNORE_CASE).find(t)
        var cmd: String? = null
        if (m != null) {
            beep()
            val after = t.substring(m.range.last + 1).trim(' ', ',', '.', ':', '!', '-')
            val before = t.substring(0, m.range.first).trim(' ', ',', '.', ':', '!', '-')
            cmd = if (after.isNotEmpty()) after else before.ifEmpty { null }
            if (cmd == null) { armedUntil = System.currentTimeMillis() + 10000; say("Ji Boss?"); return }
        } else if (System.currentTimeMillis() < armedUntil) {
            armedUntil = 0
            cmd = t
        }
        if (cmd == null) { listenSoon(200); return }
        execute(cmd)
    }

    private fun execute(cmd: String) {
        JTts.mood = "calm"
        val low = cmd.lowercase()
        if (Regex("^(stop listening|go to sleep|background band|so jao)").containsMatchIn(low)) {
            setOff(true)
            say("Going to sleep, sir.")
            main.postDelayed({ stopSelf() }, 2500)
            return
        }
        if (Regex("what('?s| is) the time|\\btime now\\b|kitne baje").containsMatchIn(low)) {
            say("It is " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())); return
        }
        if (Regex("auto[ -]?answer (off|band)|call (utha(na|o)|utha lena) band").containsMatchIn(low)) { setAuto(false); say("Auto answer is off."); return }
        if (Regex("auto[ -]?answer (on|chalu)|call (utha(na|o)|utha lena) chalu").containsMatchIn(low)) { setAuto(true); say("Auto answer is on. I will pick up after 20 seconds."); return }
        val r = Router.route(cmd)
        Thread {
            val act = r ?: Understand.parse(this, cmd)
            if (act == null) { main.post { askAi(cmd) }; return@Thread }
            val out = try {
                val first = if (act.first == "play_youtube") playYoutube(act.second) else pb.exec(act.first, act.second)
                if (first.startsWith("PLAY:")) playYoutube(first.removePrefix("PLAY:")) else first
            } catch (e: Exception) { "ERROR: " + (e.message ?: e.javaClass.simpleName) }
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
            if (id.isEmpty()) throw Exception("no id")
            pb.exec("open_url", "https://www.youtube.com/watch?v=$id")
            "OK: Playing " + j.optString("title", q)
        } catch (e: Exception) {
            pb.exec("open_url", "https://www.youtube.com/results?search_query=" + Uri.encode(q))
            "OK: Opened YouTube search for $q"
        }
    }

    private fun askAi(cmd: String) {
        Thread {
            val reply = try {
                val lang = if (Regex("[\\u0900-\\u097F]").containsMatchIn(cmd)) "hi-IN" else "en-US"
                val ctx = JSONObject().put("now", Date().toString()).put("timezone", TimeZone.getDefault().id)
                val (code, body) = post("", JSONObject().put("message", cmd).put("language", lang).put("context", ctx))
                if (code == 401) "Please open the app and log in again."
                else JSONObject(body).also { JTts.mood = it.optString("mood", "calm") }.optString("response", "Sorry, I could not answer that.")
            } catch (e: Exception) { "I could not reach my server." }
            main.post { say(reply.take(400)) }
        }.start()
    }

    /** A new message arrived: wait if Jarvis is already talking or on a call, then speak it. */
    fun announce(text: String, tries: Int = 0) { main.post {
        if (callMode || ringing || speaking) {
            if (tries < 10) main.postDelayed({ announce(text, tries + 1) }, 3000)
            return@post
        }
        JTts.mood = "calm"
        stopWake() // so Jarvis does not hear his own voice
        say(text)
    } }

    private fun say(text: String) {
        speaking = true
        try { sr?.cancel() } catch (_: Exception) {}
        val t = tts
        if (t == null) { speaking = false; listenSoon(300); return }
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + System.currentTimeMillis())
        // if the voice engine never reports "done", start listening again anyway
        val g = ++sayGen
        main.postDelayed({ if (g == sayGen && speaking) { speaking = false; listenSoon(100) } }, 15000L + text.length * 100L)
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
        try { tone?.release() } catch (_: Exception) {}
        stopWake()
        try { unregisterReceiver(phoneRx) } catch (_: Exception) {}
        callHandler.removeCallbacksAndMessages(null)
        try { csr?.destroy() } catch (_: Exception) {}
        try { vModel?.close() } catch (_: Exception) {}
        muteBeeps(false)
        hideDot()
        try { wake?.release() } catch (_: Exception) {}
        super.onDestroy()
    }
}
