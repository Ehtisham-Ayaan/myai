package com.ehti.petpal

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** Where the sound comes from: 16,000 samples a second. */
interface Mic {
    /** Fills [b] and returns how many samples it got, or less than one when the microphone fails. */
    fun read(b: ShortArray): Int
    fun close()
}

private class PhoneMic : Mic {
    @SuppressLint("MissingPermission") // whoever listens has asked for it
    private val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        maxOf(RATE * 2, AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)))
    init {
        if (r.state == AudioRecord.STATE_INITIALIZED) r.startRecording()
        if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { r.release(); error("no microphone") }
    }
    override fun read(b: ShortArray) = r.read(b, 0, b.size)
    override fun close() { runCatching { r.stop() }; r.release() }
}

private const val RATE = 16_000
private const val BLOCK = 512

/** The words of one turn, put together from what the engine has settled on and what may still change. */
internal class HeardWords {
    private val settled = ArrayList<String>()
    private var open = emptyList<String>()
    /** How sure the engine is that the sentence is over, from 0 to 1, when it has just noticed a pause. */
    var pause: Float? = null; private set

    fun take(json: String) {
        pause = null
        val events = JSONArray(json)
        for (i in 0 until events.length()) events.getJSONObject(i).let { e ->
            fun words(k: String) = e.getJSONArray(k).let { a -> List(a.length()) { a.getJSONObject(it).getString("text").trim() } }
            when (e.getString("type")) {
                "commit" -> { settled += words("words"); open = emptyList() }
                "partial" -> open = words("open") + words("tail")
                "eou" -> pause = e.getDouble("p").toFloat()
            }
        }
    }

    /** Without the dots that stand for "goes on", the comma that Urdu numbers get ("1،500"), and the Russian kind of quotation marks. */
    val text get() = (settled + open).joinToString(" ").replace(DOTS, "").replace(THOUSANDS, "").replace('«', '“').replace('»', '”').replace(HAN_GAP, "").trim()
    /** Only the letters. Commas and full stops come late, and are no sign that the person said more. */
    val letters get() = text.replace(SIGNS, "")

    private companion object {
        val DOTS = Regex("\\s*(?:\\.{2,}|…)$")
        val THOUSANDS = Regex("(?<=\\d)،(?=\\d{3}(?!\\d))")
        /** Chinese and Japanese are written without spaces, but the pieces after a pause come separately. */
        val HAN_GAP = Regex("(?<=[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}。、，？！])\\s+(?=[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}])")
        val SIGNS = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    }
}

/**
 * Decides when the person has finished talking. Times are in blocks of 32 ms of sound, so a slow phone doesn't change them.
 * Tuned on 180 recordings: it ends a turn about a second after the last word, and cut off 1 of 100 in English.
 */
internal class TurnEnd {
    private var now = 0
    private var top = 0f        // how loud the person talks
    private var loudRun = 0
    private var lastLoud = 0
    private var letters = ""
    private var changed = 0     // when the words last changed
    private var pausedAt = -1   // when the engine noticed the pause we are in
    private var sure = false
    private var talking = 0     // loud blocks in a row since that pause
    val spoke get() = letters.isNotEmpty()

    /** One block of sound with its loudness, and the words after it. True when the turn is over. */
    fun over(loudness: Float, words: String, pause: Float?): Boolean {
        now++
        top = maxOf(top * .998f, minOf(loudness, top * 1.2f + 50))
        loudRun = if (loudness > top * .1f) loudRun + 1 else 0
        if (loudRun >= 2) lastLoud = now
        if (words != letters) { letters = words; changed = now; pausedAt = -1 }
        if (pause != null) { pausedAt = now; sure = pause >= .7f; talking = 0 }
        if (!spoke) return now >= NOBODY
        if (pausedAt >= 0) {
            if (talking < 4) talking = if (loudness > top * .5f) talking + 1 else 0
            if (talking < 4 && now - pausedAt >= if (sure) SURE else UNSURE) return true
        } else if (now - lastLoud >= QUIET) return true
        return now - changed >= STUCK || now >= LONGEST
    }

    private companion object {
        fun s(v: Double) = (v * RATE / BLOCK).toInt()
        val SURE = s(.5); val UNSURE = s(1.2)
        /** The Urdu and Hindi pack doesn't notice pauses, so there it goes by the loudness. */
        val QUIET = s(1.3)
        /** In a noisy place there is no silence. */
        val STUCK = s(2.5)
        val NOBODY = s(7.0); val LONGEST = s(120.0)
    }
}

/** Raises a quiet voice, because the engine misses it otherwise. Loud speech is left alone. */
internal class Leveler {
    private var top = 1000f
    /** Returns how loud [b] was, from 0 to 32768. */
    fun level(b: ShortArray, n: Int, to: FloatArray): Float {
        var sum = 0.0; var peak = 1
        for (i in 0 until n) { val v = b[i].toInt(); sum += v.toDouble() * v; peak = maxOf(peak, abs(v)) }
        val loud = sqrt(sum / maxOf(1, n)).toFloat()
        top = maxOf(top * .997f, if (loud > top) top + (loud - top) * .3f else 0f)
        val gain = minOf((3000 / top).coerceIn(1f, 10f), maxOf(1f, 30_000f / peak))
        for (i in 0 until n) to[i] = b[i] * gain / 32768f
        return loud
    }
}

/** Uses TinyASR, on the phone itself. Its speech pack must be [SpeechPacks.ready]. */
class TinyHearing(private val ctx: Context, private val pet: Pet, private val packs: SpeechPacks,
    private val language: () -> Language = { Language.of(pet.language) }, private val mic: () -> Mic = ::PhoneMic) : Hearing {
    private val main = Handler(Looper.getMainLooper())
    private var turn: Turn? = null
    private val leveler = Leveler()

    override fun listen(to: Voice.Ears) {
        deafen()
        // The main screen and the Orb keyboard share one microphone and one engine. The newest one gets them.
        holder?.takeIf { it !== this }?.let { other -> other.turn?.also { other.deafen(); it.to.problem("I'm listening somewhere else now.") } }
        holder = this
        turn = Turn(to).also { it.begin() }
    }
    override fun finish() { turn?.stopped = true }
    override fun deafen() { turn?.let { it.dropped = true; it.stopped = true }; turn = null }
    override fun release() { deafen(); if (holder === this) holder = null }

    private inner class Turn(val to: Voice.Ears) {
        @Volatile var stopped = false
        @Volatile var dropped = false
        private val words = HeardWords()
        private val end = TurnEnd()
        private var number = 0 // the engine's number for this turn, 0 when it could not start
        private var shown = ""

        private fun tell(f: () -> Unit) = main.post { if (!dropped) f() }
        private fun last(f: () -> Unit) = main.post { if (!dropped) { turn = null; dropped = true; f() } }

        fun begin() {
            val pack = packs.fileOf(language().pack); val code = language().code
            // While the model loads, the sound waits in line.
            TinyAsr.run { if (!dropped) number = TinyAsr.start(ctx, pack, code); if (number == 0) stopped = true }
            thread(name = "orb-mic") {
                val m = runCatching(mic).getOrNull()
                var failed = m == null
                try {
                    while (m != null && !stopped) {
                        val b = ShortArray(BLOCK)
                        val n = m.read(b)
                        if (n <= 0) { failed = true; break }
                        val sound = FloatArray(n)
                        val loud = leveler.level(b, n, sound)
                        TinyAsr.run { if (number != 0 && !dropped && !end(sound, loud)) stopped = true }
                    }
                } finally { m?.close(); TinyAsr.run { close(failed) } }
            }
        }

        private var over = false
        private var spelled = ""

        /** Works through one block. False when the turn is over, and what is still in line after that is left out. */
        private fun end(sound: FloatArray, loud: Float): Boolean {
            if (over) return false
            val news = TinyAsr.push(number, sound)
            if (news != null) words.take(news)
            val letters = if (news != null) words.letters.also { spelled = it } else spelled
            if (letters != shown) { shown = letters; val t = words.text; tell { to.partial(t) } }
            val level = ((20 * log10(maxOf(1f, loud)) - 40) / 30).coerceIn(0f, 1f)
            tell { to.loud(level) }
            over = end.over(loud, letters, if (news != null) words.pause else null)
            return !over
        }

        private fun close(micFailed: Boolean) {
            if (number != 0) { TinyAsr.push(number, null)?.let(words::take); TinyAsr.restSoon() }
            val t = words.text
            when {
                dropped -> {}
                number == 0 -> last { to.problem("TinyASR couldn't start on this phone. Choose the phone's own listening in settings.") }
                words.letters.isNotEmpty() -> last { to.heard(t) }
                micFailed -> last { to.problem("I can't use the microphone right now. Another app may be using it, or it isn't allowed for Orb.") }
                else -> last { to.silence() }
            }
        }
    }

    private companion object { var holder: TinyHearing? = null }
}

/** Listens the way the person chose in settings. Until the speech pack has arrived, that is the phone's own recognition. */
class OrbHearing(ctx: Context, private val pet: Pet, private val packs: SpeechPacks,
    private val language: () -> Language = { Language.of(pet.language) }) : Hearing {
    private val tiny = TinyHearing(ctx, pet, packs, language)
    private val phone = PhoneHearing(ctx, pet, language)
    private var now: Hearing = phone

    override fun listen(to: Voice.Ears) {
        val pack = language().pack
        if (pet.tinyEars) packs.want(pack)
        val next = if (pet.tinyEars && packs.ready(pack)) tiny else phone
        if (next !== now) { now.deafen(); now = next }
        next.listen(to)
    }
    override fun finish() = now.finish()
    override fun deafen() = now.deafen()
    override fun release() { tiny.release(); phone.release() }
}
