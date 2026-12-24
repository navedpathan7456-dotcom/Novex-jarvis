package com.novex.jarvis

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CallLog
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Call notes. Android does not let any app record or listen inside a normal phone call,
 * so Jarvis notes what it is allowed to see: who, when, how long, and the type of every call.
 */
class CallNotes : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val st = i.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val sp = c.getSharedPreferences("novex", Context.MODE_PRIVATE)
        val prev = sp.getString("ph_state", "IDLE")
        sp.edit().putString("ph_state", st).apply()
        if (st == TelephonyManager.EXTRA_STATE_IDLE && prev != TelephonyManager.EXTRA_STATE_IDLE) {
            val pr = goAsync()
            Thread {
                try { Thread.sleep(2500); record(c.applicationContext) } catch (_: Exception) {} finally { pr.finish() }
            }.start()
        }
    }

    companion object {
        private const val KEY = "call_notes"

        fun record(c: Context) {
            if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return
            val cur = c.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                null, null, CallLog.Calls.DATE + " DESC"
            ) ?: return
            cur.use {
                if (!it.moveToFirst()) return
                val date = it.getLong(3)
                val sp = c.getSharedPreferences("novex", Context.MODE_PRIVATE)
                val arr = try { JSONArray(sp.getString(KEY, "[]")) } catch (_: Exception) { JSONArray() }
                for (k in 0 until arr.length()) if (arr.getJSONObject(k).optLong("d") == date) return
                val o = JSONObject()
                    .put("n", it.getString(0) ?: "")
                    .put("name", it.getString(1) ?: "")
                    .put("t", when (it.getInt(2)) {
                        CallLog.Calls.INCOMING_TYPE -> "incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                        CallLog.Calls.MISSED_TYPE -> "missed"
                        CallLog.Calls.REJECTED_TYPE -> "rejected"
                        else -> "call"
                    })
                    .put("d", date)
                    .put("s", it.getLong(4))
                val out = JSONArray().put(o)
                for (k in 0 until minOf(arr.length(), 99)) out.put(arr.get(k))
                sp.edit().putString(KEY, out.toString()).apply()
            }
        }

        fun addMessage(c: Context, who: String, note: String) {
            val sp = c.getSharedPreferences("novex", Context.MODE_PRIVATE)
            val old = try { JSONArray(sp.getString("call_msgs", "[]")) } catch (_: Exception) { JSONArray() }
            val time = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date())
            val out = JSONArray().put("$who ($time): $note")
            for (k in 0 until minOf(old.length(), 29)) out.put(old.get(k))
            sp.edit().putString("call_msgs", out.toString()).apply()
        }

        private fun messages(c: Context): String {
            val a = try { JSONArray(c.getSharedPreferences("novex", Context.MODE_PRIVATE).getString("call_msgs", "[]")) } catch (_: Exception) { JSONArray() }
            if (a.length() == 0) return ""
            return "Jarvis ko mile messages:\n" + (0 until minOf(a.length(), 5)).joinToString("\n") { a.getString(it) } + "\n\n"
        }

        fun text(c: Context, limit: Int): String {
            record(c)
            val msgs = messages(c)
            val arr = try { JSONArray(c.getSharedPreferences("novex", Context.MODE_PRIVATE).getString(KEY, "[]")) } catch (_: Exception) { JSONArray() }
            if (arr.length() == 0) return msgs.ifEmpty { "Boss, abhi tak koi call note nahi hui." }.trim()
            val f = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault())
            val sb = StringBuilder()
            for (k in 0 until minOf(limit, arr.length())) {
                val o = arr.getJSONObject(k)
                val who = o.optString("name").ifBlank { o.optString("n").ifBlank { "unknown number" } }
                val sec = o.optLong("s")
                val dur = if (sec > 0) (sec / 60).toString() + " min " + (sec % 60) + " sec" else "no talk time"
                sb.append(k + 1).append(". ").append(who).append(" - ").append(o.optString("t")).append(", ")
                    .append(f.format(Date(o.optLong("d")))).append(", ").append(dur).append("\n")
            }
            return (msgs + sb.toString()).trim()
        }
    }
}
