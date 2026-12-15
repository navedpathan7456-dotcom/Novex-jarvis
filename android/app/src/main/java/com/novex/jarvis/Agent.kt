package com.novex.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Multi-step phone control. Loop: read the screen -> ask the AI for the ONE next step -> do it -> repeat.
 * Anything that looks like paying, deleting or sending money is never tapped automatically; Jarvis stops and asks Boss.
 */
object Agent {
    @Volatile private var running = false
    private const val MAX_STEPS = 10
    private val RISKY = Regex("pay|send money|transfer|buy now|purchase|place order|delete|uninstall|factory|erase|checkout|payment|confirm order", RegexOption.IGNORE_CASE)

    fun start(ctx: Context, pb: PhoneBridge, goal: String, say: (String) -> Unit): String {
        if (JarvisAccessibilityService.inst == null) return "ERROR: Turn on the NOVEX Jarvis accessibility service first (tap ENABLE CONTROL)."
        if (goal.isBlank()) return "ERROR: Boss, kaam batayiye."
        if (running) return "OK: Main pehle se ek kaam kar raha hu, Boss."
        running = true
        Thread {
            val hist = ArrayList<String>()
            try {
                var finished = false
                for (step in 1..MAX_STEPS) {
                    val acc = JarvisAccessibilityService.inst
                    if (acc == null) { say("Boss, ye dekhiye, accessibility service band ho gayi, isliye kaam rok diya."); finished = true; break }
                    val screen = acc.screenText()
                    val (code, resp) = Understand.post(ctx, "agent", JSONObject().put("goal", goal).put("screen", screen).put("history", JSONArray(hist)), 25000)
                    if (code >= 400) { say("Boss, ye dekhiye, AI se jawab nahi aaya, isliye kaam rok diya."); finished = true; break }
                    val j = JSONObject(resp)
                    val act = j.optString("action")
                    val arg = j.optString("arg")
                    val msg = j.optString("say")
                    if (act == "done") { say(msg.ifBlank { "Boss, kaam ho gaya." }); finished = true; break }
                    if (act == "stuck") { say("Boss, ye dekhiye, main yahan atak gaya: $msg"); finished = true; break }
                    if (act == "confirm") { say("Boss, ye karne se pehle aapki permission chahiye: $msg"); finished = true; break }
                    if (act == "tap_text" && RISKY.containsMatchIn(arg)) {
                        say("Boss, '$arg' dabane se pehle aapki permission chahiye. Ye main khud nahi dabaunga."); finished = true; break
                    }
                    if (act != "wait") {
                        val r = pb.exec(act, arg)
                        hist.add("$act $arg -> " + r.take(40))
                    } else hist.add("wait")
                    Thread.sleep(1600)
                }
                if (!finished) say("Boss, maine $MAX_STEPS step try kiye par kaam poora nahi hua. Aap ek baar dekh lijiye.")
            } catch (e: Exception) {
                say("Boss, ye dekhiye, task me error aaya: " + (e.message ?: e.javaClass.simpleName))
            } finally { running = false }
        }.start()
        return "OK: Ji Boss, kar raha hu: $goal"
    }
}
