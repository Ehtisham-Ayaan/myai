package com.ehti.petpal

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TinyHearingTest {
    private val app get() = RuntimeEnvironment.getApplication() as App
    private fun word(s: String) = """{"text":"$s","start":0,"end":1}"""

    @Test fun wordsSettleAndChange() {
        val h = HeardWords()
        h.take("""[{"type":"partial","open":[${word("Hey")}],"tail":[${word("Loo...")}]}]""")
        assertEquals("Hey Loo", h.text); assertNull(h.pause)
        h.take("""[{"type":"eou","at":1.9,"p":0.94},{"type":"commit","words":[${word("Hey")},${word("Lumi.")}]},{"type":"partial","open":[],"tail":[]}]""")
        assertEquals("Hey Lumi.", h.text); assertEquals(.94f, h.pause!!, .001f); assertEquals("HeyLumi", h.letters)
        h.take("""[{"type":"commit","words":[${word("1،500")}]}]""")
        assertEquals("Hey Lumi. 1500", h.text); assertNull(h.pause)
        h.take("""[{"type":"commit","words":[${word("«Hi.»")}]}]"""); assertEquals("Hey Lumi. 1500 “Hi.”", h.text)
    }

    /** Seconds until the turn ends, for a voice that talks until [voice] with its words arriving at [words]. */
    private fun ends(voice: Double, words: List<Double>, pauses: Map<Double, Float> = emptyMap(), room: Float = 40f): Double {
        val e = TurnEnd()
        for (i in 1..5000) {
            val t = i * .032
            val loud = if (t in .5..voice && i % 12 > 1) 2000f else room
            if (e.over(loud, "x".repeat(words.count { it <= t }), pauses.entries.firstOrNull { it.key <= t && it.key > t - .032 }?.value)) return t
        }
        return -1.0
    }

    @Test fun aTurnEndsWhenThePersonHasFinished() {
        assertEquals("nobody speaks", 7.0, ends(0.0, emptyList()), .1)
        assertEquals("the engine is sure", 4.0, ends(3.0, listOf(1.0, 2.0, 3.0), mapOf(3.5 to .9f)), .1)
        assertEquals("the engine thinks more will come", 4.7, ends(3.0, listOf(1.0, 2.0, 3.0), mapOf(3.5 to .3f)), .1)
        assertEquals("they went on after a pause", 6.0, ends(5.0, listOf(1.0, 2.0, 4.0, 5.0), mapOf(2.6 to .3f, 5.5 to .9f)), .1)
        assertEquals("a pack that notices no pauses", 4.3, ends(3.0, listOf(1.0, 2.0, 3.0)), .1)
        assertEquals("a room as loud as the voice", 5.5, ends(3.0, listOf(1.0, 2.0, 3.0), room = 1500f), .1)
    }

    @Test fun quietVoicesAreRaised() {
        fun after(size: Int): Float {
            val l = Leveler(); val b = ShortArray(512) { (size * sin(it * 2 * PI / 32)).toInt().toShort() }; val f = FloatArray(512)
            repeat(300) { l.level(b, 512, f) }
            return f.max()
        }
        assertTrue(after(300) > .05f)
        assertEquals("loud speech is left alone", 12000 / 32768f, after(12000), .01f)
        assertTrue(after(32767) <= 1f)
    }

    @Test fun onlyAnIntactPackIsKept() {
        val dir = app.cacheDir; val zip = File(dir, "a.gz"); val to = File(dir, "a")
        val data = ByteArray(300_000) { (it * 7).toByte() }
        GZIPOutputStream(zip.outputStream()).use { it.write(data) }
        val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        assertFalse(SpeechPacks.install(zip, to, 300_000, "00")); assertFalse(to.exists())
        assertFalse(SpeechPacks.install(zip, to, 299_999, sha)); assertFalse(to.exists())
        assertTrue(SpeechPacks.install(zip, to, 300_000, sha)); assertArrayEquals(data, to.readBytes())
        zip.writeBytes(zip.readBytes().copyOf(200)); to.delete()
        assertFalse(SpeechPacks.install(zip, to, 300_000, sha)); assertFalse(to.exists() || File(dir, "a.part").exists())
    }

    @Test fun thePackIsAskedForOnceAndWaitsForWifi() {
        val dm = shadowOf(app.getSystemService(android.app.DownloadManager::class.java))
        val packs = SpeechPacks(app, app.prefs)
        assertEquals(SpeechPacks.Step.MISSING, packs.state(SpeechPack.ENGLISH).step)
        packs.want(SpeechPack.ENGLISH); packs.want(SpeechPack.ENGLISH)
        assertEquals(1, dm.requestCount)
        assertFalse(shadowOf(dm.getRequest(app.prefs.getLong("speech-ENGLISH", -1))).allowedOverMetered)
        packs.want(SpeechPack.ENGLISH, anyNetwork = true)
        assertEquals("the waiting one is replaced", 1, dm.requestCount)
        assertTrue(shadowOf(dm.getRequest(app.prefs.getLong("speech-ENGLISH", -1))).allowedOverMetered)
        assertEquals(SpeechPack.URDU_HINDI, SpeechPack.of("ur-PK")); assertEquals(SpeechPack.URDU_HINDI, SpeechPack.of("hi-IN"))
    }

    // ---- with the real engine: needs liborbears for this computer on java.library.path, and SPEECH=<folder with the pack and .wav files> ----
    private class Tape(file: File?, private val gapMs: Long = 0) : Mic {
        private val sound: ByteBuffer = if (file == null) ByteBuffer.allocate(0) else ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).apply { position(44) }
        override fun read(b: ShortArray): Int {
            Thread.sleep(gapMs)
            for (i in b.indices) b[i] = if (sound.remaining() >= 4) (sound.getFloat() * 32767).toInt().toShort() else ((i * 37 % 41) - 20).toShort()
            return b.size
        }
        override fun close() {}
    }
    private class Heard : Voice.Ears {
        val all = ArrayList<String>(); var partials = 0
        override fun partial(s: String) { partials++ }
        override fun loud(v: Float) {}
        override fun heard(s: String) { all += s }
        override fun silence() { all += "(silence)" }
        override fun problem(s: String) { all += "(problem) $s" }
    }
    private fun until(what: String, f: () -> Boolean) {
        for (i in 0..3000) { ShadowLooper.idleMainLooper(); if (f()) return; Thread.sleep(10) }
        fail("never: $what")
    }

    @Test fun theRealEngineListens() {
        val dir = System.getenv("SPEECH")?.let(::File)
        assumeTrue("no engine for this computer", dir != null && runCatching { System.loadLibrary("orbears") }.isSuccess)
        val pet = Pet(app.prefs)
        val packs = SpeechPacks(app, app.prefs)
        File(dir, SpeechPack.ENGLISH.file).copyTo(packs.fileOf(SpeechPack.ENGLISH))
        assertTrue(packs.ready(SpeechPack.ENGLISH))
        var tape: File? = null; var gap = 8L // four times as fast as a real microphone
        val a = TinyHearing(app, pet, packs) { Tape(tape, gap) }; val b = TinyHearing(app, pet, packs) { Tape(tape, gap) }
        fun hear(h: TinyHearing, f: File?): Heard { tape = f; return Heard().also { h.listen(it); until("an answer") { it.all.isNotEmpty() } } }

        for (f in dir!!.listFiles { f -> f.extension == "wav" }!!.sorted()) {
            val h = hear(a, f)
            println("${f.name}: ${h.all} after ${h.partials} updates")
            assertEquals(1, h.all.size)
            f.resolveSibling(f.nameWithoutExtension + ".txt").takeIf { it.exists() }?.let { assertEquals(it.readText().trim(), h.all[0]) }
        }
        val some = dir.listFiles { f -> f.extension == "wav" }!!.sorted().first()
        assertEquals(listOf("(silence)"), hear(a, null).all)

        gap = 32 // as fast as a real microphone
        tape = some
        val dropped = Heard(); a.listen(dropped); Thread.sleep(300); a.deafen()
        val second = Heard(); a.listen(second); until("the second turn") { second.all.isNotEmpty() }
        assertTrue("nothing arrives after deafen", dropped.all.isEmpty())
        assertTrue(second.all[0], second.all[0].startsWith("Hey Lumi"))

        val early = Heard(); a.listen(early); until("some words") { early.partials > 0 }; a.finish()
        until("what was said so far") { early.all.isNotEmpty() }; assertTrue(early.all[0].startsWith("Hey"))

        val first = Heard(); a.listen(first); until("some words") { first.partials > 0 }
        val other = Heard(); b.listen(other); until("the other one") { other.all.isNotEmpty() }
        assertTrue(first.all.single().startsWith("(problem)")); assertTrue(other.all.single().startsWith("Hey Lumi"))

        val broken = Heard(); TinyHearing(app, pet, packs) { error("busy") }.listen(broken); until("a problem") { broken.all.isNotEmpty() }
        assertTrue(broken.all.single().contains("microphone"))
        packs.fileOf(SpeechPack.ENGLISH).writeBytes(ByteArray(100)); pet.language = "ur-PK"; packs.fileOf(SpeechPack.URDU_HINDI).writeBytes(ByteArray(100))
        val bad = Heard(); a.listen(bad); until("a problem") { bad.all.isNotEmpty() }
        assertTrue(bad.all.single().contains("couldn't start"))
    }
}
