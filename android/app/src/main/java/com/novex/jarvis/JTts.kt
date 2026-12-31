package com.novex.jarvis

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Two-engine Jarvis voice.
 *  - English  -> Sherpa/Piper British engine if it is installed (else the phone's default engine, British accent preferred)
 *  - Hindi    -> Google speech engine if installed (else the default engine)
 * Hindi text is detected by its Devanagari letters, so mixed replies pick the right voice automatically.
 * Exposes the same small API the app already used on TextToSpeech, so call sites barely change.
 */
class JTts(ctx: Context, onInit: (Int) -> Unit) {
    companion object {
        /** Mood of the next sentence: changes speed and pitch of the phone voice. */
        @Volatile var mood = "calm"
    }

    private val cloud = CloudVoice(ctx.applicationContext)
    private var en: TextToSpeech? = null
    private var hi: TextToSpeech? = null
    private var enOk = false
    private var hiOk = false
    private var lang: Locale = Locale("en", "IN")
    private var listener: UtteranceProgressListener? = null
    private var attrs: AudioAttributes? = null
    private var enUsed = "default"
    private var hiUsed = "-"
    private var fellBack = false

    var language: Locale?
        get() = lang
        set(v) { if (v != null) setLanguage(v) }

    init {
        var names: List<String> = emptyList()
        var def = ""
        try {
            val t = TextToSpeech(ctx, null)
            names = t.engines.map { it.name }
            def = t.defaultEngine ?: ""
            t.shutdown()
        } catch (_: Exception) {}
        val enPkg = names.firstOrNull { it.contains("sherpa", true) || it.contains("k2fsa", true) || it.contains("kaldi", true) }
        val enEff = enPkg ?: def
        val hiPkg = names.firstOrNull { it == "com.google.android.tts" }
        enUsed = enPkg ?: "default($def)"
        initEn(ctx, enPkg, onInit)
        if (hiPkg != null && hiPkg != enEff) {
            hiUsed = hiPkg
            hi = make(ctx, hiPkg) { s ->
                hiOk = s == TextToSpeech.SUCCESS
                if (hiOk) hi?.let { prep(it); it.setLanguage(Locale("hi", "IN")); it.setPitch(0.9f) }
            }
        }
    }

    private fun make(ctx: Context, pkg: String?, cb: (Int) -> Unit): TextToSpeech {
        val l = TextToSpeech.OnInitListener { s -> cb(s) }
        return if (pkg != null) TextToSpeech(ctx, l, pkg) else TextToSpeech(ctx, l)
    }

    /** English engine; if the Sherpa engine fails to start we fall back to the default engine instead of going silent. */
    private fun initEn(ctx: Context, pkg: String?, onInit: (Int) -> Unit) {
        en = make(ctx, pkg) { s ->
            if (s == TextToSpeech.SUCCESS) {
                enOk = true
                en?.let { prep(it) }
                onInit(TextToSpeech.SUCCESS)
            } else if (pkg != null) {
                try { en?.shutdown() } catch (_: Exception) {}
                fellBack = true
                enUsed = "default(fallback: $pkg failed to start)"
                initEn(ctx, null, onInit)
            } else {
                onInit(TextToSpeech.ERROR)
            }
        }
    }

    private fun prep(t: TextToSpeech) {
        listener?.let { t.setOnUtteranceProgressListener(it) }
        attrs?.let { t.setAudioAttributes(it) }
    }

    private fun applyEn(t: TextToSpeech): Int {
        var r = t.setLanguage(Locale("en", "GB"))
        if (r < 0) r = t.setLanguage(Locale("en", "IN"))
        if (r < 0) r = t.setLanguage(Locale.ENGLISH)
        return r
    }

    fun setLanguage(loc: Locale): Int {
        lang = loc
        return if (loc.language == "hi") {
            val t = if (hi != null && hiOk) hi else en
            t?.setLanguage(Locale("hi", "IN")) ?: TextToSpeech.ERROR
        } else {
            en?.let { applyEn(it) } ?: TextToSpeech.ERROR
        }
    }

    /** ElevenLabs first (through the worker); the phone voice is used only if that fails. */
    fun speak(text: CharSequence, mode: Int, params: Bundle?, id: String): Int {
        try { en?.stop(); hi?.stop() } catch (_: Exception) {}
        cloud.speak(text.toString(), mood, attrs,
            onStart = { listener?.onStart(id) },
            onDone = { listener?.onDone(id) },
            onFail = { if (speakLocal(text, mode, params, id) != TextToSpeech.SUCCESS) listener?.onDone(id) })
        return TextToSpeech.SUCCESS
    }

    private fun speakLocal(text: CharSequence, mode: Int, params: Bundle?, id: String): Int {
        val hindi = text.any { it in '\u0900'..'\u097F' }
        val t = (if (hindi && hi != null && hiOk) hi else en) ?: return TextToSpeech.ERROR
        if (hindi) t.setLanguage(Locale("hi", "IN")) else applyEn(t)
        val (rate, pitch) = when (mood) {
            "happy" -> 1.05f to 1.12f
            "excited" -> 1.15f to 1.2f
            "playful" -> 1.08f to 1.15f
            "proud" -> 0.98f to 1.0f
            "sad" -> 0.85f to 0.85f
            "concerned" -> 0.9f to 0.9f
            else -> 1.0f to 1.0f
        }
        t.setSpeechRate(rate)
        t.setPitch(if (t === hi) 0.9f * pitch else pitch)
        if (mode == TextToSpeech.QUEUE_FLUSH) { (if (t === en) hi else en)?.stop() }
        return t.speak(text, mode, params, id)
    }

    fun setOnUtteranceProgressListener(l: UtteranceProgressListener): Int {
        listener = l
        en?.setOnUtteranceProgressListener(l)
        hi?.setOnUtteranceProgressListener(l)
        return TextToSpeech.SUCCESS
    }

    fun setAudioAttributes(a: AudioAttributes): Int {
        attrs = a
        en?.setAudioAttributes(a)
        hi?.setAudioAttributes(a)
        return TextToSpeech.SUCCESS
    }

    /** Which engines are really in use (shown by "jarvis voice setup"). */
    fun report(): String =
        "English: " + enUsed + (if (enOk) " [ready]" else " [not ready]") +
        " | Hindi: " + (if (hi != null) hiUsed + (if (hiOk) " [ready]" else " [not ready]") else "same engine as English") +
        (if (fellBack) " | NOTE: Sherpa engine could not start, using default" else "")

    fun stop(): Int {
        cloud.stop()
        try { en?.stop() } catch (_: Exception) {}
        try { hi?.stop() } catch (_: Exception) {}
        return TextToSpeech.SUCCESS
    }

    fun shutdown() {
        cloud.stop()
        try { en?.shutdown() } catch (_: Exception) {}
        try { hi?.shutdown() } catch (_: Exception) {}
    }
}
