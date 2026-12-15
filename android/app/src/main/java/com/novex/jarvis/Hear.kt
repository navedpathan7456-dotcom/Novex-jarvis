package com.novex.jarvis

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** One place that decides how well Jarvis hears: longer patience, more candidates, picks the most confident one. */
object Hear {
    fun intent(lang: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)

    /** Best guess out of all candidates the recogniser returned. */
    fun best(b: Bundle?): String {
        if (b == null) return ""
        val l = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return ""
        if (l.isEmpty()) return ""
        val c = b.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
        if (c == null || c.size != l.size) return l[0]
        var bi = 0
        for (i in c.indices) if (c[i] > c[bi] + 0.05f) bi = i
        return l[bi]
    }
}
