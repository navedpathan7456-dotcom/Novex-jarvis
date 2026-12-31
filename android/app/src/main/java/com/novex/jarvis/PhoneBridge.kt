package com.novex.jarvis

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.app.NotificationManager
import android.graphics.Rect
import android.content.pm.ResolveInfo
import android.provider.CallLog
import android.telecom.TelecomManager
import java.text.SimpleDateFormat
import java.util.Date
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telephony.SmsManager
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.util.Locale

/** JavaScript bridge. Only callable by pages from HOME (see MainActivity). */
class PhoneBridge(private val ctx: Context, private val web: WebView?) {
    companion object {
        /** false = Jarvis only opens the dialer / SMS composer and YOU tap send (safer). true = calls and sends directly. */
        const val AUTO_SEND = true
    }

    @Volatile var trusted = false
    private val main = Handler(Looper.getMainLooper())
    private val acc get() = JarvisAccessibilityService.inst

    private fun js(code: String) { main.post { web?.evaluateJavascript(code, null) } }
    private fun launch(i: Intent) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); (acc ?: ctx).startActivity(i) }
    private val worker = java.util.concurrent.Executors.newCachedThreadPool()

    /** Same as route(), but never freezes the page: the answer comes back through window.onRouteResult(id, result). */
    @JavascriptInterface
    fun routeAsync(id: String, text: String) {
        if (!trusted) return
        worker.execute {
            val out = try { route(text) } catch (e: Exception) { "ERROR: " + (e.message ?: e.javaClass.simpleName) }
            js("window.onRouteResult&&window.onRouteResult(" + JSONObject.quote(id) + "," + JSONObject.quote(out) + ")")
        }
    }

    /** true for commands that need several steps on screen (or stop such a task). */
    @JavascriptInterface
    fun isTask(text: String): Boolean = trusted && Router.task(text) != null
    private fun needAcc() = "ERROR: Turn on the NOVEX Jarvis accessibility service first (tap ENABLE CONTROL)."

    /** Reports an agent / background result to Boss: on screen when the app is open, and out loud. */
    fun agentSay(t: String) {
        js("window.onAgentSay&&window.onAgentSay(" + JSONObject.quote(t) + ")")
        speak(t, "en")
    }

    @JavascriptInterface fun faceLockOn(): Boolean = trusted && ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).getBoolean("face_lock", true)

    @JavascriptInterface fun available(): Boolean = trusted
    @JavascriptInterface fun accessibilityOn(): Boolean = trusted && acc != null
    @JavascriptInterface fun openAccessibilitySettings() { if (trusted) launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

    @JavascriptInterface
    fun run(action: String, arg: String): String {
        if (!trusted) return "ERROR: untrusted page"
        return try { exec(action, arg) } catch (e: Exception) { "ERROR: " + (e.message ?: e.javaClass.simpleName) }
    }

    /** Page hands over the spoken sentence; returns the result text, or "" when this is not a phone command. */
    @JavascriptInterface
    fun route(text: String): String {
        if (!trusted) return ""
        val fast = Router.route(text)
        val r = fast ?: Understand.parse(ctx, text) ?: return ""
        if (r.first == "open_or_play") return ""
        if (r.first == "play_youtube") return if (fast != null) "" else playYt(r.second)
        return try { exec(r.first, r.second) } catch (e: Exception) { "ERROR: " + (e.message ?: e.javaClass.simpleName) }
    }

    private fun playYt(q: String): String = try {
        val (code, body) = Understand.post(ctx, "yt", JSONObject().put("q", q))
        if (code == 401) "ERROR: Please open the app and log in again." else {
            val id = JSONObject(body).optString("id")
            if (id.isEmpty()) throw Exception("no id")
            exec("open_url", "https://www.youtube.com/watch?v=$id")
            "OK: Playing " + JSONObject(body).optString("title", q)
        }
    } catch (e: Exception) {
        exec("open_url", "https://www.youtube.com/results?search_query=" + Uri.encode(q))
        "OK: Opened YouTube search for $q"
    }

    /** true (and the app opens) only when an installed app has exactly this name. */
    @JavascriptInterface
    fun openAppExact(name: String): Boolean {
        if (!trusted) return false
        val b = findApp(name, true) ?: return false
        val li = ctx.packageManager.getLaunchIntentForPackage(b.activityInfo.packageName) ?: return false
        launch(li)
        return true
    }

    @JavascriptInterface
    fun saveSession(token: String) {
        if (trusted) ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).edit().putString("token", token).apply()
    }

    private var tts: JTts? = null
    private var ttsReady = false
    private var pendingSpeech: Pair<String, String>? = null

    private fun speakNow(text: String, lang: String) {
        val t = tts ?: return
        t.setLanguage(if (lang.startsWith("hi")) Locale("hi", "IN") else Locale("en", "IN"))
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + System.currentTimeMillis())
    }

    /** Speaks with the phone's own Android text-to-speech (the WebView has no speech engine of its own). */
    @JavascriptInterface
    fun speak(text: String, lang: String) {
        if (!trusted) return
        main.post {
            if (tts == null) {
                tts = JTts(ctx) { s ->
                    if (s == TextToSpeech.SUCCESS) {
                        ttsReady = true
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(id: String?) { js("window.onNativeTts&&window.onNativeTts('start')") }
                            override fun onDone(id: String?) { js("window.onNativeTts&&window.onNativeTts('end')") }
                            @Deprecated("Deprecated in Java")
                            override fun onError(id: String?) { js("window.onNativeTts&&window.onNativeTts('end')") }
                        })
                        pendingSpeech?.let { speakNow(it.first, it.second) }
                        pendingSpeech = null
                    } else {
                        js("window.onNativeTts&&window.onNativeTts('fail')")
                    }
                }
                pendingSpeech = Pair(text, lang)
            } else if (ttsReady) {
                speakNow(text, lang)
            } else {
                pendingSpeech = Pair(text, lang)
            }
        }
    }

    @JavascriptInterface fun setMood(m: String) { if (trusted) JTts.mood = m }

    /** Saves a generated image (data URL) into the phone's Pictures/Jarvis folder. */
    @JavascriptInterface
    fun saveImage(dataUrl: String, name: String): String {
        if (!trusted) return "ERROR: untrusted page"
        return try {
            val bytes = android.util.Base64.decode(dataUrl.substringAfter("base64,"), android.util.Base64.DEFAULT)
            val safe = name.replace(Regex("[^\\w.-]"), "_")
            if (Build.VERSION.SDK_INT >= 29) {
                val v = android.content.ContentValues()
                v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, safe)
                v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Jarvis")
                val uri = ctx.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                    ?: return "ERROR: Image save nahi ho payi"
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return "ERROR: Image save nahi ho payi"
                "OK: Image gallery ke Jarvis folder me save ho gayi."
            } else {
                val f = java.io.File(ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), safe)
                f.writeBytes(bytes)
                "OK: Image yahan save hui: " + f.absolutePath
            }
        } catch (e: Exception) { "ERROR: " + (e.message ?: "save failed") }
    }

    @JavascriptInterface fun stopSpeak() { if (trusted) main.post { tts?.stop() } }

    @JavascriptInterface
    fun openTtsSettings() {
        if (!trusted) return
        try { launch(Intent("com.android.settings.TTS_SETTINGS")) } catch (e: Exception) { launch(Intent(Settings.ACTION_SETTINGS)) }
    }

    @JavascriptInterface fun backgroundOn(): Boolean = trusted && BackgroundService.inst != null

    @JavascriptInterface
    fun startBackground(): String {
        if (!trusted) return "ERROR: untrusted page"
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return "ERROR: Allow the microphone permission for NOVEX Jarvis first."
        if (!Settings.canDrawOverlays(ctx)) {
            launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)))
            return "ERROR: Allow Display over other apps for NOVEX Jarvis, then say background mode on again."
        }
        ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).edit().putBoolean("bg_off", false).apply()
        ctx.startForegroundService(Intent(ctx, BackgroundService::class.java))
        return "OK: Background mode is on. Minimise the app and say Jarvis, then your command."
    }

    @JavascriptInterface
    fun stopBackground(): String {
        if (!trusted) return "ERROR: untrusted page"
        ctx.stopService(Intent(ctx, BackgroundService::class.java))
        return "OK: Background mode is off."
    }

    private var srActive: SpeechRecognizer? = null

    @JavascriptInterface
    fun listen(lang: String) = listenTag("", lang)

    /** Native listening. tag "" -> window.onNativeSpeech, tag "holo" -> window.onHoloSpeech. Errors are reported instead of staying silent. */
    @JavascriptInterface
    fun listenTag(tag: String, lang: String) {
        if (!trusted) return
        main.post {
            fun deliver(t: String) {
                val fn = if (tag == "holo") "onHoloSpeech" else "onNativeSpeech"
                js("window.$fn&&window.$fn(" + JSONObject.quote(t) + ")")
            }
            fun err(code: String) { js("window.onNativeSpeechError&&window.onNativeSpeechError(" + JSONObject.quote(code) + ")") }
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { err("mic_permission"); deliver(""); return@post }
            if (!SpeechRecognizer.isRecognitionAvailable(ctx)) { err("no_engine"); deliver(""); return@post }
            try { srActive?.cancel(); srActive?.destroy() } catch (_: Exception) {}
            BackgroundService.inst?.pause()
            val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
            srActive = sr
            var finished = false
            fun finish(t: String) {
                if (finished) return
                finished = true
                deliver(t)
                try { sr.destroy() } catch (_: Exception) {}
                if (srActive === sr) srActive = null
            }
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onResults(b: Bundle?) { finish(Hear.best(b)) }
                override fun onError(e: Int) {
                    when (e) {
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> err("network")
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> err("mic_permission")
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> err("busy")
                    }
                    finish("")
                }
                override fun onReadyForSpeech(p: Bundle?) { js("window.onNativeReady&&window.onNativeReady()") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {
                    val l = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!l.isNullOrEmpty()) js("window.onNativePartial&&window.onNativePartial(" + JSONObject.quote(l[0]) + ")")
                }
                override fun onEvent(t: Int, b: Bundle?) {}
            })
            // safety net: never leave the mic hanging for more than 20 seconds
            main.postDelayed({ if (!finished) { try { sr.stopListening() } catch (_: Exception) {}; main.postDelayed({ finish("") }, 1500) } }, 20000)
            try { sr.startListening(Hear.intent(lang)) } catch (e: Exception) { err("busy"); finish("") }
        }
    }

    @JavascriptInterface
    fun callNotes(): String = if (trusted) CallNotes.text(ctx, 15) else ""

    @JavascriptInterface
    fun ttsReport(): String = if (trusted) (tts?.report() ?: "voice engine abhi start nahi hua") else ""

    /** "default=<package>;engines=<pkg>,<pkg>" - which speech engines are installed and which one is the default. */
    @JavascriptInterface
    fun ttsInfo(): String {
        if (!trusted) return ""
        return try {
            val t = TextToSpeech(ctx, null)
            val d = t.defaultEngine ?: ""
            val e = t.engines.joinToString(",") { it.name }
            t.shutdown()
            "default=$d;engines=$e"
        } catch (e: Exception) { "" }
    }

    private fun global(code: Int, ok: String): String {
        val s = acc ?: return needAcc()
        return if (s.performGlobalAction(code)) "OK: $ok" else "ERROR: Android refused that action"
    }

    private fun media(code: Int, ok: String): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return "OK: $ok"
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val t = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = t
            }
        }
        return d[b.length]
    }

    /** Finds a contact even when speech recognition spells the name slightly wrong. */
    private fun findContact(name: String): Pair<String, String>? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val q = norm(Router.cleanName(name))
        if (q.isEmpty()) return null
        val qs = q.split(" ")
        var best: Pair<String, String>? = null
        var bestScore = 0
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                val nn = norm(n)
                val ns = nn.split(" ")
                val score = when {
                    nn == q -> 100
                    ns.contains(q) -> 92
                    nn.startsWith(q) -> 88
                    nn.contains(q) -> 80
                    qs.all { w -> ns.any { x -> x == w || (w.length >= 4 && lev(x, w) <= (if (w.length >= 7) 2 else 1)) } } -> 70
                    else -> 0
                }
                if (score > bestScore) { bestScore = score; best = n to num }
            }
        }
        return best
    }

    private fun lookupName(num: String): String? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            ctx.contentResolver.query(
                Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num)),
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) { null }
    }

    private class CallRec(val name: String?, val number: String, val type: Int, val date: Long)

    private fun recentCalls(limit: Int, missedOnly: Boolean): List<CallRec>? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
        val out = ArrayList<CallRec>()
        val sel = if (missedOnly) CallLog.Calls.TYPE + "=" + CallLog.Calls.MISSED_TYPE else null
        ctx.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE),
            sel, null, CallLog.Calls.DATE + " DESC"
        )?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                val num = c.getString(0) ?: ""
                if (num.isBlank()) continue
                out.add(CallRec(c.getString(1), num, c.getInt(2), c.getLong(3)))
            }
        }
        return out
    }

    private fun recLabel(r: CallRec): String =
        r.name?.takeIf { it.isNotBlank() } ?: lookupName(r.number) ?: r.number.filter { it.isDigit() }.toList().joinToString(" ")

    private fun typeWord(t: Int) = when (t) {
        CallLog.Calls.INCOMING_TYPE -> "incoming"
        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
        CallLog.Calls.MISSED_TYPE -> "missed"
        CallLog.Calls.REJECTED_TYPE -> "rejected"
        else -> "call"
    }

    private val noCallLog = "ERROR: Allow the Call log permission for NOVEX Jarvis in app settings first."

    private fun findApp(q0: String, exactOnly: Boolean = false): ResolveInfo? {
        val pm = ctx.packageManager
        val alias = mapOf("insta" to "instagram", "yt" to "youtube", "fb" to "facebook", "whats app" to "whatsapp", "gpay" to "google pay", "chrome browser" to "chrome")
        val hindi = mapOf("व्हाट्सएप" to "whatsapp", "वॉट्सऐप" to "whatsapp", "यूट्यूब" to "youtube", "कैमरा" to "camera",
            "सेटिंग" to "settings", "सेटिंग्स" to "settings", "इंस्टाग्राम" to "instagram", "फेसबुक" to "facebook", "क्रोम" to "chrome")
        var q = q0.trim().lowercase().replace(Regex("\\s+(app|application)$"), "")
        q = alias[q] ?: hindi[q] ?: q
        if (q.isEmpty()) return null
        val ri = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        fun lab(r: ResolveInfo) = r.loadLabel(pm).toString().lowercase()
        fun sq(x: String) = x.replace(" ", "")
        return ri.firstOrNull { lab(it) == q } ?: ri.firstOrNull { sq(lab(it)) == sq(q) }
            ?: if (exactOnly) null else (ri.firstOrNull { lab(it).contains(q) } ?: ri.firstOrNull { sq(lab(it)).contains(sq(q)) }
                // speech recognition often gets one or two letters wrong
                ?: if (q.length < 5) null else ri.map { it to lev(sq(lab(it)), sq(q)) }
                    .filter { it.second <= (if (q.length >= 8) 2 else 1) }.minByOrNull { it.second }?.first)
    }

    private fun noContact(name: String): String =
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            "ERROR: Allow the Contacts permission for NOVEX Jarvis first."
        else "ERROR: I could not find $name in your contacts."

    fun exec(a: String, arg: String): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (a) {
            "torch_on", "torch_off" -> {
                val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                    ?: return "ERROR: No flashlight found"
                cm.setTorchMode(id, a == "torch_on")
                return "OK: Flashlight " + (if (a == "torch_on") "on" else "off")
            }
            "vol_up" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); return "OK: Volume up" }
            "vol_down" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); return "OK: Volume down" }
            "mute" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI); return "OK: Muted" }
            "unmute" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI); return "OK: Unmuted" }
            "set_volume" -> {
                val p = arg.toIntOrNull()?.coerceIn(0, 100) ?: return "ERROR: I need a number"
                val mx = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, mx * p / 100, AudioManager.FLAG_SHOW_UI)
                return "OK: Volume $p percent"
            }
            "bright_up", "bright_down", "set_brightness" -> {
                if (!Settings.System.canWrite(ctx)) {
                    launch(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).setData(Uri.parse("package:" + ctx.packageName)))
                    return "ERROR: Allow 'Modify system settings' for Jarvis, then repeat the command."
                }
                val cr = ctx.contentResolver
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                val cur = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
                val nv = when (a) {
                    "bright_up" -> cur + 40
                    "bright_down" -> cur - 40
                    else -> (arg.toIntOrNull() ?: 50).coerceIn(0, 100) * 255 / 100
                }.coerceIn(5, 255)
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, nv)
                return "OK: Brightness " + (nv * 100 / 255) + " percent"
            }
            "dnd_on", "dnd_off" -> {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (!nm.isNotificationPolicyAccessGranted) {
                    launch(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    return "ERROR: Allow Do Not Disturb access for Jarvis, then repeat the command."
                }
                nm.setInterruptionFilter(if (a == "dnd_on") NotificationManager.INTERRUPTION_FILTER_NONE else NotificationManager.INTERRUPTION_FILTER_ALL)
                return "OK: Do not disturb " + (if (a == "dnd_on") "on" else "off")
            }
            "wifi_panel" -> { launch(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)); return "OK: Opened the Wi-Fi panel. Android does not let apps switch Wi-Fi directly." }
            "bt_panel" -> { launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); return "OK: Opened Bluetooth settings." }
            "open_app" -> {
                val pm = ctx.packageManager
                val best = findApp(arg) ?: return "ERROR: not found: $arg"
                val li = pm.getLaunchIntentForPackage(best.activityInfo.packageName) ?: return "ERROR: cannot open that app"
                launch(li)
                return "OK: Opening " + best.loadLabel(pm)
            }
            "open_or_play" -> {
                if (findApp(arg, true) != null) return exec("open_app", arg)
                return "PLAY:" + arg
            }
            "open_floating" -> {
                val pm = ctx.packageManager
                val best = findApp(arg) ?: return "ERROR: not found: $arg"
                val li = pm.getLaunchIntentForPackage(best.activityInfo.packageName) ?: return "ERROR: cannot open that app"
                li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
                val dm = ctx.resources.displayMetrics
                val w = dm.widthPixels
                val h = dm.heightPixels
                val opts = ActivityOptions.makeBasic()
                opts.setLaunchBounds(Rect(w / 10, h / 6, w * 9 / 10, h * 2 / 3))
                var freeform = false
                try {
                    ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(opts, 5)
                    freeform = true
                } catch (_: Throwable) {}
                (acc ?: ctx).startActivity(li, opts.toBundle())
                val nm = best.loadLabel(pm)
                return if (freeform) "OK: Opening $nm in a floating window. If it opens full screen, your phone has freeform windows turned off in Developer options."
                else "OK: Opened $nm. This phone does not allow a true floating window for apps, so it may be full screen or split screen."
            }
            "answer_call", "answer_talk" -> {
                val bg = BackgroundService.inst
                if (bg != null) return bg.answerByVoice(a == "answer_talk")
                if (ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED)
                    return "ERROR: Allow the Phone permission for NOVEX Jarvis first."
                (ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).acceptRingingCall()
                return "OK: Call picked up"
            }
            "reject_call" -> {
                if (ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED)
                    return "ERROR: Allow the Phone permission for NOVEX Jarvis first."
                @Suppress("DEPRECATION")
                val ok = (ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).endCall()
                return if (ok) "OK: Call ended" else "ERROR: There is no call to end"
            }
            "who_calling" -> {
                val who = BackgroundService.inst?.callerLabel()
                    ?: return "ERROR: Turn on background mode so I can see incoming calls."
                return if (who.isEmpty()) "OK: No call is ringing right now" else "OK: The call is from $who"
            }
            "call_last" -> {
                val r = recentCalls(1, arg == "missed") ?: return noCallLog
                val rec = r.firstOrNull() ?: return "ERROR: Your call log is empty"
                val out = exec("call", rec.number)
                return if (out.startsWith("OK")) "OK: Calling " + recLabel(rec) else out
            }
            "recent_calls" -> {
                val r = recentCalls(3, arg == "missed") ?: return noCallLog
                if (r.isEmpty()) return "ERROR: No recent calls found"
                val f = SimpleDateFormat("h:mm a, d MMM", Locale.getDefault())
                return "OK: " + r.joinToString(". ") { recLabel(it) + ", " + typeWord(it.type) + ", " + f.format(Date(it.date)) }
            }
            "truecaller" -> {
                var num = arg
                if (arg == "last") {
                    val r = recentCalls(1, false) ?: return noCallLog
                    num = r.firstOrNull()?.number ?: return "ERROR: Your call log is empty"
                }
                val d = num.replace(Regex("[^\\d+]"), "")
                if (d.length < 7) return "ERROR: Tell me the full number"
                val plain = d.removePrefix("+")
                val intl = if (d.startsWith("+")) plain else if (plain.length == 10) "91$plain" else plain
                val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.truecaller.com/search/in/$intl"))
                val tc = ctx.packageManager.getLaunchIntentForPackage("com.truecaller")
                val s = acc
                if (tc != null && s != null) {
                    launch(tc)
                    Thread.sleep(3000)
                    var typed = false
                    for (label in arrayOf("Search", "Search numbers", "Search for")) {
                        if (s.tapText(label)) {
                            Thread.sleep(1200)
                            if (s.typeText(d)) { typed = true; break }
                        }
                    }
                    if (typed) {
                        Thread.sleep(3500)
                        val t = s.screenText().take(250)
                        return "OK: Searched $d on Truecaller. On screen: $t"
                    }
                }
                launch(web)
                return "OK: Opened Truecaller search for $d. " + (if (tc == null) "Truecaller app is not installed, so I used the website." else "Turn on accessibility control so I can type it in the app.")
            }
            "open_url" -> {
                val u = Uri.parse(arg)
                val sc = u.scheme?.lowercase() ?: ""
                val allowed = setOf("http", "https", "geo", "tel", "mailto", "smsto", "market", "vnd.youtube", "whatsapp", "spotify", "tg", "instagram")
                if (sc !in allowed) return "ERROR: link type not allowed"
                launch(Intent(Intent.ACTION_VIEW, u))
                return "OK: Opened"
            }
            "call" -> {
                val n = arg.replace(Regex("[^\\d+]"), "")
                if (AUTO_SEND && ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                    launch(Intent(Intent.ACTION_CALL, Uri.parse("tel:$n"))); return "OK: Calling $n"
                }
                launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n"))); return "OK: Dialer opened for $n. Tap the green button to call."
            }
            "sms" -> {
                val p = arg.split("|", limit = 2)
                if (p.size < 2) return "ERROR: I need a number and a message"
                val n = p[0].replace(Regex("[^\\d+]"), "")
                if (AUTO_SEND && ctx.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                    val sm = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
                    sm.sendMultipartTextMessage(n, null, sm.divideMessage(p[1]), null, null)
                    return "OK: Message sent to $n"
                }
                launch(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$n")).putExtra("sms_body", p[1]))
                return "OK: Message ready for $n. Tap send."
            }
            "call_name" -> {
                val digits = arg.replace(Regex("[^\\d+]"), "")
                if (digits.length >= 7) return exec("call", digits)
                val c = arg.split("|").map { it.trim() }.filter { it.isNotEmpty() }.firstNotNullOfOrNull { findContact(it) }
                    ?: return noContact(arg.substringBefore("|"))
                val out = exec("call", c.second)
                return if (out.startsWith("OK")) "OK: Calling " + c.first else out
            }
            "sms_name" -> {
                val p = arg.split("|", limit = 2)
                if (p.size < 2) return "ERROR: I need a name and a message"
                val digits = p[0].replace(Regex("[^\\d+]"), "")
                val num: String
                val label: String
                if (digits.length >= 7) { num = digits; label = digits }
                else { val c = findContact(p[0]) ?: return noContact(p[0]); num = c.second; label = c.first }
                val out = exec("sms", num + "|" + p[1])
                return if (out.startsWith("OK: Message sent")) "OK: Message sent to " + label else out
            }
            "agent" -> return Agent.start(ctx, this, arg) { agentSay(it) }
            "agent_stop" -> return Agent.stop()
            "agent_yes" -> return Agent.yes(ctx, this) { agentSay(it) }
            "agent_no" -> return Agent.no()
            "read_notes" -> { if (!Notes.connected) launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); return Notes.read() }
            "reply" -> return Notes.reply(ctx, arg)
            "announce_on" -> {
                Notes.setAnnounce(ctx, true)
                if (!Notes.connected) { launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); return "OK: Boss, Notification access ON kijiye, phir message bol kar bataunga." }
                return "OK: Boss, ab message aate hi bol kar bataunga."
            }
            "announce_off" -> { Notes.setAnnounce(ctx, false); return "OK: Boss, ab message bol kar nahi bataunga." }
            "routine" -> {
                val time = SimpleDateFormat("h:mm a, EEEE d MMMM", Locale.getDefault()).format(Date())
                val missed = recentCalls(3, true)?.filter { System.currentTimeMillis() - it.date < 86_400_000 }
                    ?.joinToString(", ") { recLabel(it) }.orEmpty()
                return "OK: Good morning Boss. $time. " + exec("battery", "").removePrefix("OK: ") + ". " +
                    (if (missed.isEmpty()) "" else "Missed calls: $missed. ") +
                    (if (Notes.connected) Notes.read().removePrefix("OK: ") else "")
            }
            "wa_send" -> {
                val name = arg.substringBefore("|").trim()
                val msg = arg.substringAfter("|").trim()
                val c = findContact(name) ?: return noContact(name)
                var num = c.second.filter { it.isDigit() }.trimStart('0')
                if (num.length == 10) num = "91$num"
                launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$num?text=" + Uri.encode(msg))).setPackage("com.whatsapp"))
                // send by itself only when the contact name clearly matches what was said
                val sure = " ${norm(c.first)} ".contains(" ${norm(Router.cleanName(name))} ")
                val s = acc
                if (sure && s != null) {
                    Thread.sleep(2500)
                    if (s.currentPackage() == "com.whatsapp" && s.tapText("Send")) return "OK: ${c.first} ko WhatsApp bhej diya."
                }
                return "OK: ${c.first} ka message taiyar hai, Send daba dijiye."
            }
            "press_enter" -> { val s = acc ?: return needAcc(); return if (s.pressEnter()) "OK: Enter pressed" else "ERROR: No search box found" }
            "jarvis_call" -> {
                val p = arg.split("|", limit = 2)
                val min = p[0].trim().toIntOrNull() ?: 0
                JarvisCall.schedule(ctx, min, p.getOrNull(1)?.trim().orEmpty())
                return if (min <= 0) "OK: Aapko abhi call kar raha hu, Boss" else "OK: Theek hai Boss, main $min minute baad aapko call karunga"
            }
            "tap_xy" -> {
                val s = acc ?: return needAcc()
                val sz = s.screenSize() ?: return "ERROR: Screen not readable"
                val q = arg.split(",")
                val px = q.getOrNull(0)?.trim()?.toFloatOrNull() ?: return "ERROR: need x,y in percent"
                val py = q.getOrNull(1)?.trim()?.toFloatOrNull() ?: return "ERROR: need x,y in percent"
                return if (s.tapXY(sz.first * px / 100f, sz.second * py / 100f)) "OK: Tapped" else "ERROR: Tap failed"
            }
            "swipe" -> {
                val s = acc ?: return needAcc()
                val sz = s.screenSize() ?: return "ERROR: Screen not readable"
                val w = sz.first.toFloat(); val h = sz.second.toFloat()
                val ok = when (arg.trim().lowercase()) {
                    "up" -> s.swipe(w * .5f, h * .75f, w * .5f, h * .25f)
                    "down" -> s.swipe(w * .5f, h * .25f, w * .5f, h * .75f)
                    "left" -> s.swipe(w * .8f, h * .5f, w * .2f, h * .5f)
                    "right" -> s.swipe(w * .2f, h * .5f, w * .8f, h * .5f)
                    else -> return "ERROR: swipe up, down, left or right"
                }
                return if (ok) "OK: Swiped ${arg.trim()}" else "ERROR: Swipe failed"
            }
            "face_lock_on" -> { ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).edit().putBoolean("face_lock", true).apply(); return "OK: Face lock on" }
            "face_lock_off" -> {
                if (web == null) return "ERROR: Face lock can only be turned off inside the app, Boss."
                ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).edit().putBoolean("face_lock", false).apply(); return "OK: Face lock off"
            }
            "alarm" -> {
                val p = arg.split(":")
                val h = p[0].toIntOrNull() ?: return "ERROR: bad time"
                val m = p.getOrNull(1)?.toIntOrNull() ?: 0
                launch(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                return "OK: Alarm set for %02d:%02d".format(h, m)
            }
            "battery" -> {
                val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                return "OK: Battery is at " + bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) + " percent"
            }
            "seek_fwd", "seek_back" -> {
                val s = acc ?: return needAcc()
                val times = ((arg.toIntOrNull() ?: 10) / 10).coerceIn(1, 12)
                val sz = s.screenSize() ?: return "ERROR: I cannot see the screen. Open the video first."
                val w = sz.first.toFloat()
                val h = sz.second.toFloat()
                val y = if (w < h) w * 0.28f + h * 0.04f else h * 0.5f
                val x = if (a == "seek_fwd") w * 0.85f else w * 0.15f
                var ok = false
                repeat(times) {
                    if (s.doubleTap(x, y)) ok = true
                    Thread.sleep(450)
                }
                return if (ok) "OK: " + (times * 10) + " seconds " + (if (a == "seek_fwd") "forward" else "back") else "ERROR: Android refused the tap"
            }
            "media_next" -> return media(KeyEvent.KEYCODE_MEDIA_NEXT, "Next track")
            "media_prev" -> return media(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous track")
            "media_pause" -> return media(KeyEvent.KEYCODE_MEDIA_PAUSE, "Paused")
            "media_play" -> return media(KeyEvent.KEYCODE_MEDIA_PLAY, "Playing")
            "home" -> return global(AccessibilityService.GLOBAL_ACTION_HOME, "Home")
            "back" -> return global(AccessibilityService.GLOBAL_ACTION_BACK, "Back")
            "recents" -> return global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recent apps")
            "notifications" -> return global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Notifications opened")
            "quick_settings" -> return global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "Quick settings opened")
            "lock" -> return global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, "Screen locked")
            "screenshot" -> return global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, "Screenshot taken")
            "tap_text" -> { val s = acc ?: return needAcc(); return if (s.tapText(arg)) "OK: Tapped $arg" else "ERROR: I could not find '$arg' on the screen" }
            "type_text" -> { val s = acc ?: return needAcc(); return if (s.typeText(arg)) "OK: Typed it" else "ERROR: No text box found on screen" }
            "scroll_down" -> { val s = acc ?: return needAcc(); return if (s.scroll(true)) "OK: Scrolled down" else "ERROR: Nothing to scroll" }
            "scroll_up" -> { val s = acc ?: return needAcc(); return if (s.scroll(false)) "OK: Scrolled up" else "ERROR: Nothing to scroll" }
            "read_screen" -> { val s = acc ?: return needAcc(); val t = s.screenText(); return if (t.isBlank()) "ERROR: Nothing readable on screen" else "OK: On screen: $t" }
        }
        return "ERROR: Unknown action $a"
    }
}
