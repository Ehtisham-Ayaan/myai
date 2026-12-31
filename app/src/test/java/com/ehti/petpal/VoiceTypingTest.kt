package com.ehti.petpal

import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceTypingTest {
    private val text = InputType.TYPE_CLASS_TEXT

    @Test fun staysAwayFromPasswordsAndNumbers() {
        assertTrue(takesDictation(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        for (secret in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
            assertFalse(takesDictation(text or secret))
        for (other in listOf(InputType.TYPE_NULL, InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE)) assertFalse(takesDictation(other))
    }

    @Test fun fitsWordsToTheText() {
        assertEquals("On my way", fitted(" on my way ", "", ""))
        assertEquals(" and bring milk", fitted("and bring milk", "Come home", ""))
        assertEquals("and bring milk", fitted("and bring milk", "Come home ", ""))
        assertEquals(" See you", fitted("see you", "Come home.", ""))
        assertEquals("See you", fitted("see you", "Come home\n", ""))
        assertEquals("really ", fitted("really", "I ", "like it"))
        assertEquals("example.com", fitted("example.com", "", "", sentences = false))
        assertEquals("", fitted("  ", "a", "b"))
    }

    private class Fake : Hearing {
        val did = ArrayList<String>(); lateinit var to: Voice.Ears
        override fun listen(to: Voice.Ears) { did += "listen"; this.to = to }
        override fun finish() { did += "finish" }
        override fun deafen() { did += "deafen" }
        override fun release() {}
    }
    private val hearing = Fake()
    private val typed = ArrayList<String>()
    private val notes = ArrayList<String>()
    private var works = true
    private val dictation = Dictation(hearing, { typed += it; works }, object : Dictation.Show {
        override fun listening(on: Boolean) {}
        override fun words(s: String) {}
        override fun loud(v: Float) {}
        override fun note(s: String) { notes += s }
    })

    @Test fun keepsListeningUntilTapped() {
        dictation.start()
        hearing.to.heard("one"); hearing.to.silence(); hearing.to.heard("two")
        assertTrue(dictation.on)
        dictation.finish(); dictation.finish()
        assertTrue(dictation.on) // still waiting for the last words
        hearing.to.heard("three")
        assertFalse(dictation.on)
        assertEquals(listOf("one", "two", "three"), typed)
        assertEquals(listOf("listen", "listen", "listen", "listen", "finish"), hearing.did)
    }

    @Test fun stopsAfterTwoSilences() {
        dictation.start(); hearing.to.silence(); hearing.to.silence()
        assertFalse(dictation.on); assertEquals(1, notes.size)
    }

    @Test fun typesNothingAfterLeavingTheBox() {
        dictation.start(); dictation.cancel(); hearing.to.heard("private")
        assertTrue(typed.isEmpty()); assertEquals("deafen", hearing.did.last())
    }

    @Test fun saysSoWhenItCannotType() {
        works = false; dictation.start(); hearing.to.heard("hello")
        assertFalse(dictation.on); assertEquals(1, notes.size)
    }

    private fun shown(s: VoiceTypingService) =
        (Shadows.shadowOf(s.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl).views.filterIsInstance<FloatingOrb>().size
    private fun box(from: String, type: Int = text) = EditorInfo().apply { packageName = from; inputType = type }
    @Suppress("DEPRECATION")
    private fun opened(from: String) = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply { packageName = from }

    @Test fun orbComesAndGoesWithTheTextBox() {
        val s = Robolectric.buildService(VoiceTypingService::class.java).create().get()
        VoiceTypingService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(s)
        assertTrue(VoiceTyping.on)
        s.entered(box("com.whatsapp"), true); assertEquals(1, shown(s))
        s.onAccessibilityEvent(opened("com.android.systemui")); assertEquals(1, shown(s))
        s.onAccessibilityEvent(opened("com.some.launcher")); assertEquals(0, shown(s))
        s.entered(box("com.whatsapp"), true); s.left(); assertEquals(0, shown(s))
        s.entered(box("com.whatsapp", text or InputType.TYPE_TEXT_VARIATION_PASSWORD), true); assertEquals(0, shown(s))
        s.entered(box(s.packageName), true); assertEquals(0, shown(s))
        s.entered(box("com.whatsapp"), false); assertEquals(0, shown(s))
        s.entered(box("com.whatsapp"), true); s.onDestroy(); assertEquals(0, shown(s))
        assertFalse(VoiceTyping.on)
    }
}
