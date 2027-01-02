package com.ehti.petpal

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** Turns speech into words, for the main screen and for typing in other apps. Main thread only. */
interface Hearing {
    /** Listens until the person pauses, then tells [to] once: heard, silence or problem. */
    fun listen(to: Voice.Ears)
    /** Stops the microphone now. What was said so far still arrives as heard, or silence if there was nothing. */
    fun finish()
    /** Stops, and drops what was said. */
    fun deafen()
    fun release()
}

/** Uses the phone's own speech recognition. */
class PhoneHearing(private val ctx: Context, private val pet: Pet, private val language: () -> Language = { Language.of(pet.language) }) : Hearing {
    private val main = Handler(Looper.getMainLooper())
    private var wrapUp: (() -> Unit)? = null
    private var ears: SpeechRecognizer? = null
    private var earsOffline = false
    private var round = 0
    private var retries = 0

    override fun listen(to: Voice.Ears) { retries = 0; open(to) }

    private fun open(to: Voice.Ears) {
        val mine = ++round
        wrapUp = null
        val offline = Build.VERSION.SDK_INT >= 31 && pet.offlineEars && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)
        if (!offline && !SpeechRecognizer.isRecognitionAvailable(ctx))
            return to.problem("This phone has no speech recognition. Install Speech Recognition and Synthesis from Google, or type to me.")
        if (ears == null || earsOffline != offline) {
            ears?.destroy()
            ears = if (offline) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx)
            earsOffline = offline
        }
        var last = ""
        var finishing = false
        wrapUp = {
            finishing = true
            ears?.stopListening()
            // Some recognizers never answer after being stopped.
            main.postDelayed({ if (mine == round) { deafen(); if (last.isEmpty()) to.silence() else to.heard(last) } }, 2500)
        }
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
                if (finishing) return if (last.isNotEmpty()) to.heard(last) else to.silence()
                when (e) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        if (last.isNotEmpty()) to.heard(last) else to.silence()
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER_DISCONNECTED ->
                        if (retries++ < 3) {
                            ears?.destroy(); ears = null
                            val now = round
                            wrapUp = { round++; if (last.isNotEmpty()) to.heard(last) else to.silence() }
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
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language().tag)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L))
    }

    override fun finish() { wrapUp?.let { wrapUp = null; it() } }
    override fun deafen() { round++; wrapUp = null; ears?.cancel() }
    override fun release() { deafen(); ears?.destroy(); ears = null }
}
