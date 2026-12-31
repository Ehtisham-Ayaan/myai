package com.ehti.petpal

import android.text.InputType
import android.view.inputmethod.BaseInputConnection
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrbKeyboardTest {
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
        override fun finishing() {}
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

    @Test fun listensOnAfterTheTextIsSent() {
        dictation.start(); dictation.again()
        assertEquals(listOf("listen", "deafen", "listen"), hearing.did)
        dictation.finish(); dictation.again(); assertFalse(dictation.on)
    }

    private val field = EditText(RuntimeEnvironment.getApplication())
    private val box = object : BaseInputConnection(field, true) { override fun getEditable() = field.text }
    private val typist = Typist { box }
    private val cursor get() = field.selectionEnd
    private val underlined get() = BaseInputConnection.getComposingSpanStart(field.text)

    @Test fun wordsShowWhileTheyAreSaid() {
        typist.show("hello"); assertEquals("Hello", "${field.text}")
        typist.show("hello there"); assertEquals("Hello there", "${field.text}")
        typist.type("Hello there."); assertEquals("Hello there.", "${field.text}"); assertFalse(typist.writing)
        typist.show("how"); typist.type("how are you"); assertEquals("Hello there. How are you", "${field.text}")
    }

    @Test fun sentWordsDoNotComeBack() {
        typist.show("on my way"); assertTrue(typist.moved(cursor, -1)) // late news from before
        assertTrue(typist.moved(cursor, underlined))
        field.setText("")
        assertFalse(typist.moved(0, -1)); assertFalse(typist.writing)
        typist.show("next"); assertEquals("Next", "${field.text}")
    }

    @Test fun keepsGoingWhenOnlyTheUnderlineIsLost() {
        typist.show("on my"); typist.moved(cursor, underlined)
        box.finishComposingText()
        assertTrue(typist.moved(cursor, -1))
        typist.show("on my way"); assertEquals("On my way", "${field.text}")
    }

    @Test fun deletesTheLastWord() {
        typist.type("see you soon"); typist.delete(); assertEquals("See you ", "${field.text}")
        typist.delete(); typist.delete(); typist.delete(); assertEquals("", "${field.text}")
    }
}
