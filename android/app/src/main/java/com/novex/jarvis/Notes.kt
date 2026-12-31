package com.novex.jarvis

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Keeps the latest notifications in memory so Jarvis can read them and reply. */
class Notes : NotificationListenerService() {
    private class Item(val key: String, val who: String, val text: String, val reply: Notification.Action?, val at: Long)
    companion object {
        @Volatile var connected = false
        private val items = ArrayList<Item>()

        private val spoken = LinkedHashMap<String, Long>() // same message is not announced twice

        fun announceOn(ctx: Context) = ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).getBoolean("announce", true)
        fun setAnnounce(ctx: Context, on: Boolean) { ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).edit().putBoolean("announce", on).apply() }

        @Synchronized private fun fresh(k: String): Boolean {
            val now = System.currentTimeMillis()
            spoken.values.removeAll { now - it > 120_000 }
            if (spoken.containsKey(k)) return false
            spoken[k] = now
            return true
        }

        @Synchronized fun read(): String {
            if (!connected) return "ERROR: Notification access ON kijiye, phir dobara boliye."
            if (items.isEmpty()) return "OK: Boss, koi naya message nahi hai."
            return "OK: " + items.takeLast(5).reversed().joinToString(". ") {
                val secret = Regex("otp|code|password|pin", RegexOption.IGNORE_CASE).containsMatchIn(it.text)
                it.who + ": " + (if (secret) "private code wala message" else it.text.take(100))
            }
        }

        @Synchronized fun reply(ctx: Context, msg: String): String {
            val i = items.lastOrNull { it.reply != null && System.currentTimeMillis() - it.at < 600_000 }
                ?: return "ERROR: Reply karne layak koi taaza message nahi hai."
            val a = i.reply ?: return "ERROR: Reply nahi ho sakta."
            val inputs = a.remoteInputs ?: return "ERROR: Reply nahi ho sakta."
            val data = Bundle()
            for (r in inputs) data.putCharSequence(r.resultKey, msg)
            val intent = Intent()
            RemoteInput.addResultsToIntent(inputs, intent, data)
            a.actionIntent.send(ctx, 0, intent)
            return "OK: ${i.who} ko reply bhej diya."
        }

        @Synchronized private fun add(i: Item) {
            items.removeAll { it.key == i.key }
            items.add(i)
            if (items.size > 30) items.removeAt(0)
        }
    }

    override fun onListenerConnected() { connected = true }
    override fun onListenerDisconnected() { connected = false }
    override fun onNotificationPosted(s: StatusBarNotification) {
        val n = s.notification
        if (s.packageName == packageName || s.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val who = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
        add(Item(s.key, who, text, n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }, System.currentTimeMillis()))
        announce(s.packageName, who, text)
    }

    /** Speaks new chat / SMS messages by itself. Other apps' notifications stay quiet. */
    private fun announce(pkg: String, who: String, text: String) {
        if (!announceOn(this)) return
        val app = when (pkg) {
            "com.whatsapp", "com.whatsapp.w4b" -> "WhatsApp"
            "org.telegram.messenger" -> "Telegram"
            "com.instagram.android" -> "Instagram"
            android.provider.Telephony.Sms.getDefaultSmsPackage(this) -> "SMS"
            else -> return
        }
        // respect silent / vibrate, and never talk over a phone or internet call
        val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        if (am.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL || am.mode != android.media.AudioManager.MODE_NORMAL) return
        if (!fresh("$pkg|$who|$text")) return
        val secret = Regex("\\b(otp|code|password|passcode|pin|cvv)\\b|ओटीपी|पासवर्ड", RegexOption.IGNORE_CASE).containsMatchIn(text)
        val body = if (secret) "private code wala message hai" else text.take(150)
        BackgroundService.inst?.announce("Boss, $app par $who ka message. $body")
    }
}
