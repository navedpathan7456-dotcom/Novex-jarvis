package com.novex.jarvis

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Multi-step phone control. Loop: read the screen -> ask the AI for the ONE next step -> do it -> check what changed.
 * Paying, deleting or sending money is never tapped automatically; Jarvis stops and leaves that tap to Boss.
 */
object Agent {
    @Volatile var running = false
        private set
    @Volatile private var cancel = false
    private class Pending(val goal: String, val act: String, val arg: String, val label: String, val pkg: String, val at: Long)
    @Volatile private var pending: Pending? = null
    private val MONEY = Regex("pay|send money|transfer|buy|purchase|order|checkout|भुगतान|पैसे|खरीद", RegexOption.IGNORE_CASE)
    fun waiting() = pending?.let { System.currentTimeMillis() - it.at < 120_000 } == true

    fun no(): String { pending = null; return "OK: Theek hai Boss, nahi karunga." }

    fun yes(ctx: Context, pb: PhoneBridge, say: (String) -> Unit): String {
        val p = pending?.takeIf { waiting() } ?: return "ERROR: Boss, permission ke liye kuch pending nahi hai."
        pending = null
        return start(ctx, pb, p.goal, p, say)
    }

    private const val MAX_STEPS = 25
    private const val MAX_MS = 180_000L
    private val RISKY = Regex(
        "\\b(pay|pay now|send money|transfer|buy now|purchase|place order|delete|uninstall|factory|erase|checkout|payment|confirm order)\\b" +
            "|भुगतान|पैसे भेज|हटाएं|हटाएँ|डिलीट|ख़रीदें|खरीदें", RegexOption.IGNORE_CASE)

    /** The agent may only drive the screen. Calls, SMS and settings switches stay with direct voice commands. */
    private val ALLOWED = setOf(
        "open_app", "open_url", "tap_text", "tap_xy", "type_text", "press_enter", "swipe",
        "scroll_down", "scroll_up", "back", "home", "recents", "notifications", "quick_settings"
    )
    private val ALIAS = mapOf(
        "tap" to "tap_text", "click" to "tap_text", "type" to "type_text", "enter" to "press_enter",
        "open" to "open_app", "launch" to "open_app"
    )

    fun stop(): String {
        if (!running) return "OK: Boss, abhi koi kaam nahi chal raha."
        cancel = true
        return "OK: Rok raha hu, Boss."
    }

    @Synchronized
    fun start(ctx: Context, pb: PhoneBridge, goal: String, ok: Any? = null, say: (String) -> Unit): String {
        if (JarvisAccessibilityService.inst == null) return "ERROR: Turn on the NOVEX Jarvis accessibility service first (tap ENABLE CONTROL)."
        if (goal.isBlank()) return "ERROR: Boss, kaam batayiye."
        if (running) return "OK: Main pehle se ek kaam kar raha hu, Boss. Rokne ke liye boliye: kaam roko."
        running = true
        cancel = false
        pending = null
        Thread {
            try { say(loop(ctx, pb, goal, ok as? Pending)) }
            catch (e: Exception) { say("Boss, ye dekhiye, task me error aaya: " + (e.message ?: e.javaClass.simpleName)) }
            finally { running = false }
        }.start()
        return "OK: Ji Boss, kar raha hu: $goal"
    }

    private fun toast(ctx: Context, t: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx.applicationContext, t, Toast.LENGTH_SHORT).show() }
    }

    /** Waits until the screen stops changing (page loaded), instead of a fixed sleep. */
    private fun settle(maxMs: Long = 4000) {
        Thread.sleep(600)
        var last = ""
        val end = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < end && !cancel) {
            val now = JarvisAccessibilityService.inst?.describeScreen() ?: return
            if (now == last && now.count { it == '\n' } > 2) return
            last = now
            Thread.sleep(500)
        }
    }

    /** One AI call with retries, so a single slow or failed request does not kill the whole task. */
    private fun think(ctx: Context, goal: String, screen: String, hist: List<String>): Pair<JSONObject?, String> {
        var why = "no reply"
        for (attempt in 1..3) {
            if (cancel) break
            try {
                val body = JSONObject().put("goal", goal).put("screen", screen).put("history", JSONArray(hist.takeLast(10)))
                val (code, resp) = Understand.post(ctx, "agent", body, 30000)
                if (code == 401) return null to "login expire ho gaya, app khol kar dobara login kijiye"
                if (code < 400) {
                    // the model sometimes wraps its JSON in extra words
                    val a = resp.indexOf('{'); val b = resp.lastIndexOf('}')
                    if (a >= 0 && b > a) {
                        val j = JSONObject(resp.substring(a, b + 1))
                        if (j.optString("action").isNotBlank()) return j to ""
                    }
                    why = "AI ka jawab samajh nahi aaya"
                } else why = "server error $code"
            } catch (e: Exception) { why = e.message ?: e.javaClass.simpleName }
            Thread.sleep(1200L * attempt)
        }
        return null to why
    }

    private fun risky(acc: JarvisAccessibilityService, act: String, arg: String): String? {
        if (act == "tap_text" && RISKY.containsMatchIn(arg)) return arg
        if (act == "tap_xy") {
            val sz = acc.screenSize() ?: return null
            val p = arg.split(",").mapNotNull { it.trim().toFloatOrNull() }
            if (p.size < 2) return null
            val l = acc.labelAt(sz.first * p[0] / 100f, sz.second * p[1] / 100f)
            if (RISKY.containsMatchIn(l)) return l.take(40)
        }
        return null
    }

    private fun loop(ctx: Context, pb: PhoneBridge, goal: String, ok: Pending?): String {
        val hist = ArrayList<String>()
        val seen = HashMap<String, Int>()
        var stuckOnce = false
        val end = System.currentTimeMillis() + MAX_MS

        // do not let the agent poke at Jarvis' own screen
        if (JarvisAccessibilityService.inst?.currentPackage() == ctx.packageName) { pb.exec("home", ""); settle(2000) }

        if (ok != null) {
            // go back to the app where Jarvis asked, and tap only if the same button is still there
            if (JarvisAccessibilityService.inst?.currentPackage() != ok.pkg) {
                ctx.packageManager.getLaunchIntentForPackage(ok.pkg)?.let {
                    (JarvisAccessibilityService.inst ?: ctx).startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    settle()
                }
            }
            val acc = JarvisAccessibilityService.inst
            if (ok.act.isNotEmpty() && acc != null && acc.currentPackage() == ok.pkg && risky(acc, ok.act, ok.arg) == ok.label) {
                hist.add("Boss approved: ${ok.act} ${ok.arg} -> " + pb.exec(ok.act, ok.arg).take(60))
                settle()
            } else hist.add("Boss said yes, continue")
        }

        for (step in 1..MAX_STEPS) {
            if (cancel) return "Boss, kaam rok diya."
            if (System.currentTimeMillis() > end) break
            val acc = JarvisAccessibilityService.inst ?: return "Boss, ye dekhiye, accessibility service band ho gayi, isliye kaam rok diya."
            val screen = acc.describeScreen()
            val help = "(Each line: label | kind | x,y percent. Actions: ${ALLOWED.joinToString()}, wait, done, stuck, confirm. " +
                "Use tap_xy \"x,y\" when tap_text fails. Use press_enter after typing a search.)\n"
            val (j, why) = think(ctx, goal, screen + help, hist)
            if (cancel) return "Boss, kaam rok diya."
            if (j == null) return "Boss, ye dekhiye, AI se jawab nahi mila ($why), isliye kaam rok diya."

            var act = j.optString("action").trim().lowercase()
            act = ALIAS[act] ?: act
            val arg = j.optString("arg").trim()
            val msg = j.optString("say")

            when (act) {
                "done" -> return msg.ifBlank { "Boss, kaam ho gaya." }
                "confirm" -> {
                    pending = Pending(goal, "", "", "", acc.currentPackage(), System.currentTimeMillis())
                    return "Boss, $msg. Aage badhu? Haan ya nahi boliye."
                }
                "stuck" -> {
                    if (stuckOnce) return "Boss, ye dekhiye, main yahan atak gaya: $msg"
                    stuckOnce = true
                    hist.add("stuck: try another way (scroll, back, search, or tap_xy)")
                    continue
                }
                "wait" -> { hist.add("wait"); Thread.sleep(1500); continue }
            }
            if (act !in ALLOWED) { hist.add("$act $arg -> ERROR: action not available"); continue }
            val danger = risky(acc, act, arg)
            if (danger != null) {
                if (MONEY.containsMatchIn(danger)) return "Boss, '$danger' paise wala button hai, ye aap khud dabaiye."
                pending = Pending(goal, act, arg, danger, acc.currentPackage(), System.currentTimeMillis())
                return "Boss, '$danger' dabau? Haan ya nahi boliye."
            }

            // same step on the same screen again means it is not working
            val key = "$act|$arg|${screen.hashCode()}"
            val n = (seen[key] ?: 0) + 1
            seen[key] = n
            if (n == 3) { hist.add("$act $arg -> repeated with no effect, do something DIFFERENT"); continue }
            if (n > 3) return "Boss, ek hi step baar baar fail ho raha hai ($act $arg). Aap ek baar screen dekh lijiye."

            toast(ctx, "Jarvis $step: $act $arg".take(60))
            var r = try { pb.exec(act, arg) } catch (e: Exception) { "ERROR: " + (e.message ?: e.javaClass.simpleName) }
            // "tap Search / Enter" usually means the keyboard key, which is not part of the app's screen
            if (act == "tap_text" && r.startsWith("ERROR") && arg.lowercase() in setOf("search", "enter", "go")) r = pb.exec("press_enter", "")
            settle(if (act == "open_app" || act == "open_url") 7000 else 3500)
            val changed = (JarvisAccessibilityService.inst?.describeScreen() ?: "") != screen
            hist.add("$act $arg -> ${r.take(60)}" + (if (changed) "" else " (screen did not change)"))
        }
        return "Boss, kaam abhi poora nahi hua. Jahan tak hua hai, aap dekh lijiye."
    }
}
