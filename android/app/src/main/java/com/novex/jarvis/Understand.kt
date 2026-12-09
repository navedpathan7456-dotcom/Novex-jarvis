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
        "truecaller", "who_calling"
    )
    private val NEEDS_ARG = setOf("call_name", "call", "play_youtube", "open_app", "open_floating")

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

    private val PROMPT = """
You convert ONE spoken command into ONE Android phone action. The speaker talks Hindi, Hinglish or English, may misspell words, and may say things in any order or in an indirect way. Understand the MEANING. Reply with ONLY a JSON object and nothing else.

Actions:
{"action":"call_name","name":"<contact name>"}  call a saved contact
{"action":"call","number":"<digits>"}  call a number
{"action":"play_youtube","query":"<what to search>"}  play a video or song on YouTube. If a youtuber/artist is named, query = their name plus "latest video". If they only say any video or any song, make a good popular query.
{"action":"open_app","app":"<app name>"}
{"action":"open_floating","app":"<app name>"}  open the app in a floating or small window
{"action":"answer_call"}  pick up the ringing call and take a message
{"action":"answer_talk"}  pick up the ringing call and talk to the caller politely for the speaker
{"action":"reject_call"}  cut or decline the ringing call
{"action":"who_calling"}  who is calling now
{"action":"media_pause"}  pause or stop the video or music
{"action":"media_play"}  play or resume the video or music
{"action":"seek_fwd","seconds":10}  skip forward in the video
{"action":"seek_back","seconds":10}  go back in the video
{"action":"call_last"}  call the most recent number from the call log
{"action":"recent_calls"}  tell the recent calls
{"action":"truecaller","number":"<digits or last>"}  look a number up on Truecaller
{"action":"chat"}  anything else: questions, talking, jokes, advice

Examples:
"jarvis noman ko call kar" -> {"action":"call_name","name":"Noman"}
"mere dost noman se baat karwa de" -> {"action":"call_name","name":"Noman"}
"youtube pe koi bhi youtuber ka video laga de" -> {"action":"play_youtube","query":"popular Indian youtuber latest video"}
"carryminati ka kuch chala" -> {"action":"play_youtube","query":"CarryMinati latest video"}
"koi mast gaana bajao" -> {"action":"play_youtube","query":"latest Hindi songs"}
"mera call utha le aur pyar se baat kar" -> {"action":"answer_talk"}
"call utha ke bol dena main busy hoon" -> {"action":"answer_talk"}
"gana band kar de" -> {"action":"media_pause"}
"thoda sa piche le ja" -> {"action":"seek_back","seconds":10}
"kya haal hai tera" -> {"action":"chat"}

Command: 
""".trimIndent()

    /** Returns (action, argument) or null when the sentence is just conversation / not understood. */
    fun parse(ctx: Context, text: String): Pair<String, String>? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 120) return null
        if (Regex("""^(what|why|how|explain|define|tell me|write|translate)\b""", RegexOption.IGNORE_CASE).containsMatchIn(t)) return null
        return try {
            val body = JSONObject()
                .put("message", PROMPT + "\"" + t.replace("\"", "'") + "\"")
                .put("language", "en-US")
                .put("context", JSONObject().put("mode", "intent"))
            val (code, resp) = post(ctx, "", body, 20000)
            if (code >= 400) return null
            val answer = JSONObject(resp).optString("response", "")
            val m = Regex("""\{[^{}]*\}""").find(answer) ?: return null
            val j = JSONObject(m.value)
            val act = j.optString("action").trim()
            if (act !in ACTIONS) return null
            val arg = when (act) {
                "call_name" -> j.optString("name")
                "call" -> j.optString("number")
                "play_youtube" -> j.optString("query")
                "open_app", "open_floating" -> j.optString("app")
                "seek_fwd", "seek_back" -> j.optInt("seconds", 10).toString()
                "truecaller" -> j.optString("number").ifBlank { "last" }
                "call_last", "recent_calls" -> "any"
                else -> ""
            }.trim()
            if (act in NEEDS_ARG && arg.isBlank()) return null
            act to arg
        } catch (e: Exception) { null }
    }
}
