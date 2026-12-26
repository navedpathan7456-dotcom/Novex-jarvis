package com.novex.jarvis

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Turns ANY way of speaking (Hindi, Hinglish, English, misspelled, Devanagari) into one phone action
 * by asking the AI. Router.kt stays as the instant first try; this is the "understands my language" layer.
 */
object Understand {
    private val ACTIONS = setOf(
        "call_name", "call", "play_youtube", "open_app", "open_floating", "answer_call", "answer_talk",
        "reject_call", "media_pause", "media_play", "seek_fwd", "seek_back", "call_last", "recent_calls",
        "truecaller", "who_calling",
        "tap_text", "type_text", "scroll_down", "scroll_up", "home", "back", "recents", "notifications", "lock",
        "screenshot", "read_screen", "torch_on", "torch_off", "vol_up", "vol_down", "mute", "unmute",
        "set_volume", "set_brightness", "jarvis_call", "agent", "press_enter", "wa_send", "read_notes", "reply", "routine"
    )
    private val NEEDS_ARG = setOf("call_name", "call", "play_youtube", "open_app", "open_floating", "tap_text", "type_text", "agent", "set_volume", "set_brightness", "wa_send", "reply")

    fun post(ctx: Context, path: String, body: JSONObject, readMs: Int = 40000): Pair<Int, String> {
        val token = ctx.getSharedPreferences("novex", Context.MODE_PRIVATE).getString("token", "") ?: ""
        val c = URL(BackgroundService.ENDPOINT + path).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000
        c.readTimeout = readMs
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer $token")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return code to text
    }

    /** Returns (action, argument) or null when the sentence is just conversation / not understood. */
    fun parse(ctx: Context, text: String): Pair<String, String>? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 600 || Router.negated(t)) return null
        if (Regex("""^(what|why|how|explain|define|tell me|write|translate)\b""", RegexOption.IGNORE_CASE).containsMatchIn(t)) return null
        return try {
            val (code, resp) = post(ctx, "intent", JSONObject().put("text", t), 20000)
            if (code >= 400) return null
            val j = JSONObject(resp)
            val act = j.optString("action").trim()
            if (act !in ACTIONS) return null
            val arg = when (act) {
                "call_name" -> {
                    val n = j.optString("name").trim()
                    val hi = j.optString("name_hi").trim()
                    if (hi.isNotEmpty() && !hi.equals(n, true)) "$n|$hi" else n
                }
                "call" -> j.optString("number")
                "play_youtube" -> j.optString("query")
                "open_app", "open_floating" -> j.optString("app")
                "seek_fwd", "seek_back" -> j.optInt("seconds", 10).toString()
                "truecaller" -> j.optString("number").ifBlank { "last" }
                "call_last", "recent_calls" -> "any"
                "tap_text", "type_text" -> j.optString("text")
                "agent" -> j.optString("goal")
                "reply" -> j.optString("text")
                "wa_send" -> j.optString("name").trim().let { n -> val m = j.optString("text").trim(); if (n.isEmpty() || m.isEmpty()) "" else "$n|$m" }
                "set_volume", "set_brightness" -> j.optInt("percent", -1).let { if (it < 0) "" else it.toString() }
                "jarvis_call" -> j.optInt("minutes", 0).toString() + "|" + j.optString("text")
                else -> ""
            }.trim()
            if (act in NEEDS_ARG && arg.isBlank()) return null
            act to arg
        } catch (e: Exception) { null }
    }
}
