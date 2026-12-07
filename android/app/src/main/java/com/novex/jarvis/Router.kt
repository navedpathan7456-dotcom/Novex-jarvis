package com.novex.jarvis

/** Turns a spoken sentence into (action, argument) for PhoneBridge.exec. Used by the background service. */
object Router {
    private class R(val re: Regex, val act: String, val g: Int = 0)
    private fun r(p: String, a: String, g: Int = 0) = R(Regex(p, RegexOption.IGNORE_CASE), a, g)

    private val rules = listOf(
        r("""\bunmute\b""", "unmute"),
        r("""(flash ?light|torch).*\b(off|band)\b|\b(off|band)\b.*(flash ?light|torch)""", "torch_off"),
        r("""flash ?light|torch""", "torch_on"),
        r("""volume (?:to |set to |at )?(\d{1,3})""", "set_volume", 1),
        r("""volume.*(up|badha|zyada|increase)""", "vol_up"),
        r("""volume.*(down|kam|ghata|decrease)""", "vol_down"),
        r("""\bmute\b|silent mode""", "mute"),
        r("""brightness (?:to |set to |at )?(\d{1,3})""", "set_brightness", 1),
        r("""brightness.*(up|badha|zyada|increase)""", "bright_up"),
        r("""brightness.*(down|kam|decrease)""", "bright_down"),
        r("""(do not disturb|dnd).*\b(off|band)\b""", "dnd_off"),
        r("""do not disturb|\bdnd\b""", "dnd_on"),
        r("""^(?=.*\b(on|off|turn|settings)\b).*wi-?fi""", "wifi_panel"),
        r("""^(?=.*\b(on|off|turn|settings)\b).*bluetooth""", "bt_panel"),
        r("""lock (the )?(phone|screen)|phone lock""", "lock"),
        r("""screenshot""", "screenshot"),
        r("""^(go )?home( screen)?$|go home""", "home"),
        r("""^go back$""", "back"),
        r("""recent apps|^recents$""", "recents"),
        r("""(open|show).*notification""", "notifications"),
        r("""quick settings""", "quick_settings"),
        r("""scroll down""", "scroll_down"),
        r("""scroll up""", "scroll_up"),
        r("""^(?:tap|click|press) (?:on )?(.+)$""", "tap_text", 1),
        r("""^type (.+)$""", "type_text", 1),
        r("""read (my |the )?screen""", "read_screen"),
        r("""\bbattery\b""", "battery"),
        r("""(next|agla) (song|track|gaana)""", "media_next"),
        r("""(previous|pichla) (song|track|gaana)""", "media_prev"),
        r("""^(pause|rok do)( music| song)?$""", "media_pause"),
        r("""^(resume|play music)$""", "media_play"),
        r("""^call (\+?\d[\d\s-]{7,14})""", "call", 1),
        r("""^call (.+)$""", "call_name", 1),
        r("""^(.+?) ko call (?:karo|kar do|lagao)$""", "call_name", 1),
        r("""^(?:play|youtube pe|youtube par)\s+(.+?)(?:\s+(?:on|in) youtube)?$""", "play_youtube", 1),
        r("""^(?:open|launch|kholo|khol) (.+?)(?: app)?$""", "open_app", 1)
    )

    fun route(c: String): Pair<String, String>? {
        Regex("""set (?:an )?alarm (?:for |at )?(\d{1,2})(?::(\d{2}))? ?(am|pm)?""", RegexOption.IGNORE_CASE).find(c)?.let { m ->
            var h = m.groupValues[1].toInt()
            val mi = m.groupValues[2].ifEmpty { "0" }.toInt()
            val ap = m.groupValues[3].lowercase()
            if (ap == "pm" && h < 12) h += 12
            if (ap == "am" && h == 12) h = 0
            return "alarm" to "$h:$mi"
        }
        Regex("""^(?:sms|text) (\+?\d[\d\s-]{7,14}) (.+)""", RegexOption.IGNORE_CASE).find(c)?.let {
            return "sms" to (it.groupValues[1] + "|" + it.groupValues[2])
        }
        Regex("""^(?:send (?:a )?(?:message|text|sms) to|message|text|sms)\s+(\D.*?)\s+(?:saying|that|ki|bolo)\s+(.+)$""", RegexOption.IGNORE_CASE).find(c)?.let {
            return "sms_name" to (it.groupValues[1] + "|" + it.groupValues[2])
        }
        Regex("""^(?:message|text|sms)\s+(\S+)\s+(.+)$""", RegexOption.IGNORE_CASE).find(c)?.let {
            return "sms_name" to (it.groupValues[1] + "|" + it.groupValues[2])
        }
        for (x in rules) {
            val m = x.re.find(c) ?: continue
            return x.act to (if (x.g > 0) m.groupValues[x.g] else "")
        }
        return null
    }
}
