package com.novex.jarvis

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/** Jarvis rings YOUR phone like an incoming call (now, or later) and speaks the message when you answer. */
object JarvisCall {
    private const val CH = "jarvis_call"
    private const val NID = 77

    fun schedule(ctx: Context, minutes: Int, text: String) {
        if (minutes <= 0) { ring(ctx, text); return }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val rc = (System.currentTimeMillis() % 1000000).toInt()
        val pi = PendingIntent.getBroadcast(ctx, rc, Intent(ctx, CallReceiver::class.java).putExtra("t", text), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(System.currentTimeMillis() + minutes * 60_000L, show), pi)
    }

    fun cancelNotification(ctx: Context) { try { ctx.getSystemService(NotificationManager::class.java).cancel(NID) } catch (_: Exception) {} }

    fun ring(ctx: Context, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            val c = NotificationChannel(CH, "Jarvis call", NotificationManager.IMPORTANCE_HIGH)
            c.setSound(null, null)
            c.enableVibration(false)
            nm.createNotificationChannel(c)
        }
        val i = Intent(ctx, JarvisCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("t", text)
        val pi = PendingIntent.getActivity(ctx, NID, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CH)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("JARVIS is calling")
            .setContentText(text.ifBlank { "Boss, Jarvis aapko bula raha hai" })
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setAutoCancel(true)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .build()
        nm.notify(NID, n)
        try { ctx.startActivity(i) } catch (_: Exception) {}
    }
}

class CallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { JarvisCall.ring(c, i.getStringExtra("t") ?: "") }
}

class JarvisCallActivity : Activity() {
    private var ringtone: Ringtone? = null
    private var tts: TextToSpeech? = null
    private val h = Handler(Looper.getMainLooper())

    @Suppress("DEPRECATION")
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val msg = intent.getStringExtra("t").orEmpty().ifBlank { "Boss, Jarvis aapko bula raha hai." }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Color.parseColor("#05080f")); setPadding(48, 48, 48, 48) }
        fun tv(t: String, sp: Float, c: String, bold: Boolean = false) = TextView(this).apply { text = t; textSize = sp; setTextColor(Color.parseColor(c)); gravity = Gravity.CENTER; if (bold) typeface = Typeface.DEFAULT_BOLD }
        root.addView(tv("INCOMING CALL", 12f, "#6fb8cc"))
        root.addView(tv("JARVIS", 40f, "#00efff", true).apply { setPadding(0, 16, 0, 16) })
        root.addView(tv("NOVEX AI Assistant", 14f, "#9fb4c8"))
        root.addView(tv("", 10f, "#000000").apply { setPadding(0, 120, 0, 120) })
        fun btn(t: String, bg: String, f: () -> Unit) = Button(this).apply {
            text = t; setTextColor(Color.WHITE); textSize = 16f
            background = GradientDrawable().apply { setColor(Color.parseColor(bg)); cornerRadius = 90f }
            setOnClickListener { f() }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val lp = LinearLayout.LayoutParams(0, 170, 1f).apply { setMargins(16, 0, 16, 0) }
        row.addView(btn("DECLINE", "#c62828") { stopRing(); JarvisCall.cancelNotification(this); finish() }, lp)
        row.addView(btn("ANSWER", "#2e9e4f") { answer(msg) }, lp)
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        startRing()
        h.postDelayed({ if (tts == null) { stopRing(); JarvisCall.cancelNotification(this); finish() } }, 45000)
    }

    private fun startRing() {
        try {
            ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
            if (Build.VERSION.SDK_INT >= 28) ringtone?.isLooping = true
            ringtone?.play()
        } catch (_: Exception) {}
        try {
            val v = getSystemService(Vibrator::class.java)
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 700), 0))
        } catch (_: Exception) {}
    }

    private fun stopRing() {
        try { ringtone?.stop() } catch (_: Exception) {}
        try { getSystemService(Vibrator::class.java).cancel() } catch (_: Exception) {}
    }

    private fun answer(msg: String) {
        stopRing()
        JarvisCall.cancelNotification(this)
        tts = TextToSpeech(this) { st ->
            if (st != TextToSpeech.SUCCESS) { finish(); return@TextToSpeech }
            tts?.language = Locale("en", "IN")
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { h.post { finish() } }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { h.post { finish() } }
            })
            tts?.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "jc")
        }
    }

    override fun onDestroy() {
        stopRing()
        h.removeCallbacksAndMessages(null)
        try { tts?.shutdown() } catch (_: Exception) {}
        super.onDestroy()
    }
}
