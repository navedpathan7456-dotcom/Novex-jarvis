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
        r("""^(resume|play music|gaana chalao|music chalao|song chalao)$""", "media_play"),
        r("""^call (\+?\d[\d\s-]{7,14})""", "call", 1),
        r("""^call (.+)$""", "call_name", 1),
        r("""^(.+?) ko call (?:karo|kar do|lagao)$""", "call_name", 1),
        r("""^(?:play|youtube pe|youtube par|youtube me|youtube mein|youtube pr)\s+(.+)$""", "play_youtube", 1),
        r("""^(\S+\s+\S.*?)\s+(?:chalao|chalo|chala do|chalado|chalana|bajao|baja do|bajado|laga do|lagao|lagado|play karo|play kar do|dikhao|dikha do)$""", "play_youtube", 1),
        r("""^(\S+)\s+(?:chalao|chalo|chala do|chalado|chalana|bajao|baja do|bajado|laga do|lagao|lagado|play karo|play kar do|dikhao|dikha do)$""", "open_or_play", 1),
        r("""^(?:open|launch|kholo|khol) (.+?)(?: app)?$""", "open_app", 1)
    )

    private val NUM = """(\+?\d[\d\s-]{6,14}\d)"""
    private val RECENT = """\b(recent|last|latest|pichl[ae]|aakhri|abhi (?:wale|waale|ka)|missed)\b"""

    /** strips "mera / mere / my" and trailing "ko / se / ji" from a spoken name */
    fun cleanName(n: String): String =
        n.trim().replace(Regex("""^(?:mera|mere|meri|my|apne|apna|please|jarvis)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:ko|se|ji|ka|ki)$""", RegexOption.IGNORE_CASE), "").trim()

    private fun cleanQuery(q: String): String {
        var s = q.trim()
        s = s.replace(Regex("""\s+(?:on|in|par|pe|me|mein)\s+youtube$""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s+(?:chalao|chalo|chala do|chalado|chalana|bajao|baja do|bajado|laga do|lagao|lagado|play karo|play kar do|dikhao|dikha do|dikhana|sunao|suna do|kholo)$""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s+(?:ka|ke|ki)\s+(?:video|videos|song|gaana|gana)$""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s+(?:video|videos)$""", RegexOption.IGNORE_CASE), "")
        return s.trim()
    }

    private val APPS = "whats ?app|instagram|insta|telegram|facebook|snapchat|gmail|amazon|flipkart|chrome|google maps|maps|settings|spotify|play ?store|twitter|linkedin|youtube|camera|contacts|calculator|clock|gallery"
    private val VERBS = "bhej\\w*|send|message|msg|likh\\w*|search|dhund\\w*|dhoond\\w*|order|post|reply|follow|like|install|download|on kar\\w*|off kar\\w*|band kar\\w*|chalu kar\\w*|photo (?:lo|le|khicho|khincho)"

    private fun ic(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    /** Commands that need the on-screen agent. Returns ("agent", goal), ("agent_stop", "") or null. */
    fun task(c0: String): Pair<String, String>? {
        var c = c0.trim().trimEnd('.', '!', '?', ',', '।')
        c = c.replace(ic("^(?:hey |ok )?(?:jarvis|please|zara)[ ,]+"), "")
        c = c.replace(ic("(?:[ ,]+(?:please|boss|jarvis|na|zara))+$"), "")
        if (Agent.waiting()) {
            if (ic("^(?:haa?n|yes|ha|kar do|haa?n kar do|ok kar do)(?: ji)?$").containsMatchIn(c)) return "agent_yes" to ""
            if (ic("^(?:nahi|nahin|no|mat karo|rehne do)$").containsMatchIn(c)) return "agent_no" to ""
        }
        (ic("^whats ?app (?:pe|par|me|mein) (.+?) ko (?:(?:message|msg) (?:bhejo|bhej do|karo|kar do) (?:ki )?)(.+)$").find(c)
            ?: ic("^whats ?app (?:pe|par|me|mein) (.+?) ko (.+?) (?:bhejo|bhej do|likho|send karo)$").find(c)
            ?: ic("^(?:send|message) (.+?) on whats ?app (?:saying|that) (.+)$").find(c))
            ?.let { return "wa_send" to (it.groupValues[1] + "|" + it.groupValues[2]) }
        if (ic("^(?:good morning|suprabhat|morning routine)$").containsMatchIn(c)) return "routine" to ""
        if (ic("^(?:(?:naya|new) (?:message|msg) (?:kya )?(?:aaya|aya)(?: hai)?|(?:read|padho) (?:my )?(?:messages|notifications)|(?:messages?|notifications?) (?:padho|sunao))$").containsMatchIn(c)) return "read_notes" to ""
        ic("^(?:reply (?:karo|do|kar do)(?: ki)?|reply) (.+)$").find(c)?.let { return "reply" to it.groupValues[1] }
        if (ic("^(?:(?:stop|cancel) (?:the )?(?:agent|task|kaam)|(?:kaam|task|agent) (?:rok\\w*|ruko|band karo|cancel karo|stop karo))$").containsMatchIn(c))
            return "agent_stop" to ""
        if (Agent.running && ic("^(?:stop|ruko|ruk jao|bas|cancel)$").containsMatchIn(c)) return "agent_stop" to ""
        ic("^(?:agent|task)\\s*[: ]\\s*(.{3,})$").find(c)?.let { return "agent" to it.groupValues[1] }
        // questions, floating windows and direct phone numbers are handled elsewhere
        if (ic("^(?:how|what|why|when|who|explain|tell me|write|translate|kaise|kya|kyu\\w*)\\b").containsMatchIn(c)) return null
        if (ic("\\b(?:floating|float|pop ?up)\\b|\\d{7,}").containsMatchIn(c)) return null
        // chat / writing / memory requests that merely mention an app stay with the normal assistant
        if (ic("^(?:remember|remind|note|save|add note|set)\\b|\\b(?:caption|prompt|idea\\w*|script|suggest\\w*|batao|bataiye|kaise|banao|bana do|yaad|reminder|timer|note karo)\\b").containsMatchIn(c)) return null
        val multi = ic("^(?:open|launch|go to)\\s+.+?(?:\\s+(?:and|then|aur|phir|fir)|\\s*,)\\s+\\S.+$").containsMatchIn(c) ||
            ic("^.+?\\s+(?:kholo|khol ?k[ae]r?|open k(?:ar|arke|aro))\\s*(?:,|aur|phir|fir|usme|uske baad)?\\s+\\S.{2,}$").containsMatchIn(c) ||
            (ic("\\b(?:$APPS)\\b").containsMatchIn(c) && ic("\\b(?:$VERBS)\\b").containsMatchIn(c)) ||
            ic("\\b(?:and then|aur phir|uske baad)\\b.*\\b(?:$VERBS|tap|click|open|kholo)\\b").containsMatchIn(c)
        return if (multi) "agent" to c else null
    }

    /** "call mat karo", "torch mat jalao", "don't open..." must never trigger the action. */
    fun negated(c: String): Boolean =
        !ic("""\b(message|msg|sms|whats ?app|reply|type)\b""").containsMatchIn(c) &&
        ic("""\b(?:mat|nahi|nahin)\s+(?:call|phone|karo|karna|kar|lagao|lagana|uthao|uthana|utha|kaato|kaatna|kaat|kholo|kholna|chalao|chalana|jalao|jalana|bajao)\b|^(?:jarvis )?(?:don'?t|do not(?! disturb))\b""").containsMatchIn(c)

    fun route(c0: String): Pair<String, String>? {
        val c = c0.trim().trimEnd('.', '!', '?', ',', '।')
        if (negated(c)) return null
        ic("""^(?:jarvis )?(?:message|msg|messages) (?:bolna|sunana|batana|announce karna) (band|chalu|on|off)(?: karo| kar do| kardo)?$""").find(c)?.let {
            return (if (it.groupValues[1].lowercase() in listOf("chalu", "on")) "announce_on" else "announce_off") to ""
        }
        ic("""^(?:jarvis )?(?:(?:mujhe|muje) (\d{1,3}) (?:min|minute|minutes) (?:baad|me|mein) (?:call|phone) (?:karo|karna|kar do|kardo)|call me (?:in|after) (\d{1,3}) (?:min|mins|minute|minutes))$""").find(c)?.let {
            return "jarvis_call" to (it.groupValues[1].ifEmpty { it.groupValues[2] } + "|")
        }
        ic("""^(?:jarvis )?($APPS) (?:kholo|khol do|open karo|open kar do|chalu karo)$""").find(c)?.let { return "open_app" to it.groupValues[1] }
        task(c)?.let { return it }
        ic("^(?:navigate to|directions? to|take me to) (.+)$|^(.+?) (?:ka rasta|ka route)(?: dikhao| batao)?$").find(c)?.let {
            val place = it.groupValues[1].ifEmpty { it.groupValues[2] }
            return "open_url" to ("https://www.google.com/maps/dir/?api=1&destination=" + android.net.Uri.encode(place))
        }

        // ---- video / music controls ----
        val low = c.lowercase()
        if (Regex("""^(?:please |jarvis )?(?:pause|stop|rok|ruk|ruko|rukk)\s*(?:karo|kar do|kardo|do|dena|kar)?\s*(?:the |this |ye |is )?(?:video|vid|music|song|gaana|gana|youtube)?\s*(?:karo|kar do|kardo|do|dena)?$|^(?:video|music|song|gaana|gana|youtube)\s*(?:ko )?(?:pause|stop|rok|ruk|ruko|band)\s*(?:karo|kar do|kardo|do)?$""", RegexOption.IGNORE_CASE).containsMatchIn(c))
            return "media_pause" to ""
        if (Regex("""^(?:please |jarvis )?(?:play|resume|continue|chalu|start|chalao|chalo|phir se chalao|dobara chalao)\s*(?:karo|kar do|kardo|do)?\s*(?:the |this |ye |is )?(?:video|vid|music|song|gaana|gana)?\s*(?:karo|kar do|kardo|do)?$|^(?:video|music|song|gaana|gana)\s*(?:ko )?(?:play|resume|chalu|chalao|chalo|start)\s*(?:karo|kar do|kardo|do)?$""", RegexOption.IGNORE_CASE).containsMatchIn(c))
            return "media_play" to ""
        if (low.length <= 40) {
            val hasSec = Regex("""\d|sec|second""").containsMatchIn(low)
            val n = Regex("""(\d{1,3})\s*(?:sec\w*|second\w*|s\b)""").find(low)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""\b(\d{1,3})\b""").find(low)?.groupValues?.get(1)?.toIntOrNull() ?: 10
            val fwd = Regex("""\b(aage|agge|aagey|forward|skip|fast forward)\b""").containsMatchIn(low)
            val back = Regex("""\b(peeche|piche|pichhe|pichche|pichhe|backward|rewind)\b""").containsMatchIn(low) ||
                (Regex("""\bback\b""").containsMatchIn(low) && hasSec)
            if ((hasSec || low.length <= 24) && (fwd || back)) return (if (back) "seek_back" else "seek_fwd") to n.toString()
        }

        // ---- incoming call control ----
        if (Regex("""(usse|isse|unse|us se|is se|un se)\s*baat\s*(karo|kar lo|kar do|karna|kardo)|talk to (him|her|them|the caller)|^(?:jarvis )?baat kar lo$""", RegexOption.IGNORE_CASE).containsMatchIn(c))
            return "answer_talk" to ""
        if (Regex("""^(?:please )?(?:answer|pick up|accept|receive|attend)(?: the| this| that)?(?: incoming)?(?: call| phone)?$|(?:call|phone|fone)\s*(?:utha|uthao|utha lo|utha lena|utha do|receive kar|attend kar|pick up)|(?:utha|uthao|utha lo|utha do|utha lena)\s*(?:call|phone|fone)""", RegexOption.IGNORE_CASE).containsMatchIn(c))
            return "answer_call" to ""
        if (Regex("""^(?:reject|decline|cut|hang ?up|end|disconnect)(?: the| this)?(?: call)?$|(?:(?:call|phone|fone)\s*(?:kaat|kat|cut|reject|disconnect)|call\s*band)(?:\s*(?:do|karo|kar do|dena))?|(?:kaat|kat)\s*(?:do|dena)(?:\s*(?:call|phone))?$""", RegexOption.IGNORE_CASE).containsMatchIn(c))
            return "reject_call" to ""
        if (Regex("""who(?:'s| is) (?:calling|call(?:ing)? me)|kaun (?:call|phone|fone) kar raha|kiska (?:call|phone|fone) (?:aa raha|aaya|hai)|caller (?:kaun|who)""", RegexOption.IGNORE_CASE).containsMatchIn(c))
            return "who_calling" to ""

        // ---- Truecaller ----
        if (Regex("true ?caller|ट्रूकॉलर", RegexOption.IGNORE_CASE).containsMatchIn(c)) {
            Regex(NUM).find(c)?.let { return "truecaller" to it.groupValues[1] }
            return "truecaller" to "last"
        }

        // ---- recent / last call number ----
        if (Regex("""$RECENT.*(?:number|call|caller).*(?:ko|pe|par|per|se)?\s*(?:call|phone|fone|dial)\s*(?:karo|kar do|kardo|lagao|laga do)?$""", RegexOption.IGNORE_CASE).containsMatchIn(c)
            || Regex("""^(?:redial|call back|callback)$""", RegexOption.IGNORE_CASE).containsMatchIn(c)
            || Regex("""(?:call|phone)\s*back""", RegexOption.IGNORE_CASE).containsMatchIn(c))
            return "call_last" to (if (Regex("missed", RegexOption.IGNORE_CASE).containsMatchIn(c)) "missed" else "any")
        if (Regex("""recent (?:calls?|numbers?)|call (?:log|history)|last call|missed calls?|(?:kisne|kiska|kaun).*(?:call|phone|fone).*(?:kiya|tha|aaya|aaye)|who called""", RegexOption.IGNORE_CASE).containsMatchIn(c))
            return "recent_calls" to (if (Regex("missed", RegexOption.IGNORE_CASE).containsMatchIn(c)) "missed" else "any")

        // ---- floating window app ----
        Regex("""^(?:open|launch|kholo|khol|start|chalao|chalo)\s+(.+?)\s+(?:in |on |as )?(?:a )?(?:floating|float|pop ?up|window)(?: window| mode)?(?: me| mein)?$""", RegexOption.IGNORE_CASE).find(c)?.let {
            return "open_floating" to it.groupValues[1].replace(Regex("""\s+app$""", RegexOption.IGNORE_CASE), "")
        }
        Regex("""^(?:floating|float|pop ?up)(?: window| mode)?\s*(?:me|mein|mai|main|in)?\s+(.+?)(?:\s+(?:app|apk))?(?:\s+(?:chalo|chalao|kholo|khol|open|launch|start|chala do|kholna))?$""", RegexOption.IGNORE_CASE).find(c)?.let {
            val a = it.groupValues[1].trim()
            if (a.isNotEmpty() && !a.equals("window", true)) return "open_floating" to a
        }
        Regex("""^(.+?)(?:\s+(?:app|apk))?\s+(?:floating|float|pop ?up)\s*(?:window|mode)?\s*(?:me|mein|mai|main)\s*(?:chalo|chalao|kholo|khol|open|chala do)?$""", RegexOption.IGNORE_CASE).find(c)?.let {
            return "open_floating" to it.groupValues[1].replace(Regex("""^(?:open|kholo|khol)\s+""", RegexOption.IGNORE_CASE), "")
        }

        // ---- call by name (Hinglish) ----
        Regex("""^(?:please |jarvis )?(.+?)\s+(?:ko|se)\s+(?:call|phone|fone|ring)\s*(?:karo|kar do|kardo|kar|lagao|laga do|lagado|milao|mila do)?$""", RegexOption.IGNORE_CASE).find(c)?.let {
            val n = cleanName(it.groupValues[1])
            if (n.isNotEmpty()) {
                val d = n.replace(Regex("[^\\d+]"), "")
                return (if (d.length >= 7) "call" else "call_name") to (if (d.length >= 7) d else n)
            }
        }
        Regex("""^(?:call|phone|fone)\s+(?:karo|kar do|kardo|lagao|laga do)\s+(.+)$""", RegexOption.IGNORE_CASE).find(c)?.let {
            val n = cleanName(it.groupValues[1])
            if (n.isNotEmpty()) return "call_name" to n
        }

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
            var a = if (x.g > 0) m.groupValues[x.g] else ""
            if (x.act == "play_youtube") {
                a = cleanQuery(a)
                if (a.isEmpty() || Regex("""^(?:music|song|songs|video|the music|gaana|gana)$""", RegexOption.IGNORE_CASE).matches(a)) continue
            }
            if (x.act == "call_name") a = cleanName(a)
            return x.act to a
        }
        return null
    }
}
