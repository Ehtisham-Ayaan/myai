package com.ehti.petpal

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** The pet's ears and mouth. Main thread only. */
class Voice(private val ctx: Context, private val pet: Pet) {
    interface Ears { fun partial(s: String); fun loud(v: Float); fun heard(s: String); fun silence(); fun problem(s: String) }
    private val hearing: Hearing = PhoneHearing(ctx, pet)
    fun listen(to: Ears) = hearing.listen(to)
    fun deafen() = hearing.deafen()

    private val main = Handler(Looper.getMainLooper())

    // ---- mouth ----
    private var ready = false
    private var failed = false
    private var batch = 0
    private var queued = 0
    private var closed = false
    private var after: (() -> Unit)? = null
    private val waiting = ArrayList<String>()
    private lateinit var tts: TextToSpeech
    var onProblem: (String) -> Unit = {}

    init {
        tts = TextToSpeech(ctx) { s ->
            main.post {
                ready = s == TextToSpeech.SUCCESS
                failed = !ready
                if (ready) tune()
                val w = waiting.toList(); waiting.clear()
                w.forEach(::send)
                finish()
            }
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = ended(id)
            @Deprecated("Deprecated in Java") override fun onError(id: String?) = ended(id)
            override fun onError(id: String?, code: Int) = ended(id)
        })
    }

    private fun ended(id: String?) {
        main.post { if (id?.substringBefore(':') == "$batch") { queued--; finish() } }
    }

    fun tune() {
        if (!ready) return
        if (tts.setLanguage(Locale.forLanguageTag(pet.language)) < TextToSpeech.LANG_AVAILABLE)
            onProblem("Your phone has no voice for this language yet. Add it under your phone's text-to-speech settings.")
        tts.setPitch(pet.pitch)
        tts.setSpeechRate(pet.rate)
    }

    /** Begin a reply: call [speak] for each sentence, then [close]. */
    fun begin(whenFinished: () -> Unit) { quiet(); closed = false; after = whenFinished }
    fun speak(s: String) { if (ready || failed) send(s) else waiting += s }
    fun close() { closed = true; finish() }
    fun quiet() { batch++; queued = 0; after = null; waiting.clear(); if (ready) tts.stop() }

    private fun send(s: String) {
        if (ready && tts.speak(s, TextToSpeech.QUEUE_ADD, null, "$batch:${queued}") == TextToSpeech.SUCCESS) queued++
    }
    private fun finish() {
        if (closed && queued <= 0 && waiting.isEmpty()) after?.let { after = null; it() }
    }

    fun release() { hearing.release(); quiet(); tts.shutdown() }
}
