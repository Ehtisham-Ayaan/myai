package com.ehti.petpal

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** The pet's ears and mouth, using the phone's own speech services. Main thread only. */
class Voice(private val ctx: Context, private val pet: Pet) {
    private val main = Handler(Looper.getMainLooper())

    // ---- ears ----
    interface Ears { fun partial(s: String); fun loud(v: Float); fun heard(s: String); fun silence(); fun problem(s: String) }
    private var ears: SpeechRecognizer? = null
    private var earsOffline = false
    private var round = 0
    private var retries = 0

    fun listen(to: Ears) { retries = 0; open(to) }

    private fun open(to: Ears) {
        val mine = ++round
        val offline = pet.offlineEars && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)
        if (!offline && !SpeechRecognizer.isRecognitionAvailable(ctx))
            return to.problem("This phone has no speech recognition. Install Speech Recognition and Synthesis from Google, or type to me.")
        if (ears == null || earsOffline != offline) {
            ears?.destroy()
            ears = if (offline) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx)
            earsOffline = offline
        }
        var last = ""
        fun text(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
        ears!!.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(b: Bundle?) { if (mine == round) text(b).let { if (it.isNotEmpty()) { last = it; to.partial(it) } } }
            override fun onResults(b: Bundle?) {
                if (mine != round) return
                round++
                val t = text(b).ifEmpty { last }
                if (t.isEmpty()) to.silence() else to.heard(t)
            }
            override fun onError(e: Int) {
                if (mine != round) return
                round++
                when (e) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        if (last.isNotEmpty()) to.heard(last) else to.silence()
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER_DISCONNECTED ->
                        if (retries++ < 3) {
                            ears?.destroy(); ears = null
                            val now = round
                            main.postDelayed({ if (now == round) open(to) }, 350)
                        } else to.problem("My ears are stuck. Tap the orb to try again.")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                        to.problem("I can't hear without internet. Connect, or turn on offline listening in settings.")
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        to.problem("Microphone access is off, for this app or for Google's speech service. Allow it in your phone's settings.")
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                        to.problem("I can't listen in this language yet. If offline listening is on, turn it off or download the language in your phone's speech settings.")
                    else -> to.problem("I couldn't listen (error $e). Tap the orb to try again.")
                }
            }
            override fun onReadyForSpeech(b: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) { if (mine == round) to.loud((v / 10f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        ears!!.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, pet.language)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L))
    }

    fun deafen() { round++; ears?.cancel() }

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

    fun release() { deafen(); ears?.destroy(); ears = null; quiet(); tts.shutdown() }
}
