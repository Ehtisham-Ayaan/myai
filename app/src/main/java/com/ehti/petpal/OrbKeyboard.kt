package com.ehti.petpal

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import java.util.Locale

/** Ordinary text boxes only: no passwords, and no phone numbers, dates or codes. */
internal fun takesDictation(inputType: Int): Boolean {
    if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
    return when (inputType and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
        else -> true
    }
}

/** Chinese and Japanese put no spaces between words. */
private fun unspaced(c: Char) = Character.isIdeographic(c.code) || c in '\u3040'..'\u30FF' || c in "。、，？！：；"

/** Makes [words] fit between what is already in the box: a space where one is missing, and a capital to start a sentence. */
internal fun fitted(words: String, before: CharSequence, after: CharSequence, sentences: Boolean = true): String {
    var s = words.trim()
    if (s.isEmpty()) return s
    val written = before.trimEnd()
    if (sentences && (written.isEmpty() || written.last() in ".!?…۔।。？！" || before.substring(written.length).contains('\n')))
        s = s.replaceFirstChar { it.titlecase() }
    if (before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in "([{\"“‘/@#" && !(unspaced(before.last()) && unspaced(s[0])) && s[0] !in ".,!?;:") s = " $s"
    if (after.isNotEmpty() && after[0].isLetterOrDigit() && !unspaced(after[0])) s += " "
    return s
}

internal fun isAddress(inputType: Int) = when (inputType and InputType.TYPE_MASK_VARIATION) {
    InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> true
    else -> false
}

/** One spell of voice typing: listens again after each pause, until it is tapped or hears nothing twice. */
internal class Dictation(private val hearing: Hearing, private val type: (String) -> Boolean, private val show: Show) : Voice.Ears {
    interface Show { fun listening(on: Boolean); fun finishing(); fun words(s: String); fun loud(v: Float); fun note(s: String) }
    var on = false; private set
    private var last = false
    private var silences = 0

    fun start() { on = true; last = false; silences = 0; show.listening(true); hearing.listen(this) }
    /** Stops listening, and types what was said so far. */
    fun finish() { if (on && !last) { last = true; show.finishing(); hearing.finish() } }
    /** Stops, and drops what was not typed yet. */
    fun cancel() { if (on) { hearing.deafen(); end() } }
    /** Drops the words not typed yet and listens on, because the text they belong to has just been sent or cleared. */
    fun again() { if (!on) return; hearing.deafen(); if (last) end() else hearing.listen(this) }
    private fun end() { on = false; show.listening(false) }
    private fun next() { if (last) end() else { show.words(""); hearing.listen(this) } }

    override fun partial(s: String) { if (on) show.words(s) }
    override fun loud(v: Float) { if (on) show.loud(v) }
    override fun heard(s: String) {
        if (!on) return
        silences = 0
        if (type(s)) next() else { end(); show.note("I couldn't type here. Tap the text box and try again.") }
    }
    override fun silence() {
        if (!on) return
        if (last) end() else if (++silences >= 2) { end(); show.note("I didn't hear anything.") } else next()
    }
    override fun problem(s: String) { if (on) { end(); show.note(s) } }
}

/** Puts words into the text box in use. They show while they are being said, underlined, and settle at the end of a sentence. */
internal class Typist(private val box: () -> InputConnection?) {
    /** What is in the box but may still change, or null. */
    private var open: String? = null
    private var before: CharSequence = ""
    private var after: CharSequence = ""
    private var marked = false
    /** Addresses get no capitals. */
    var sentences = true
    val writing get() = open != null

    private fun fit(words: String, to: InputConnection): String {
        if (open == null) { before = to.getTextBeforeCursor(40, 0) ?: ""; after = to.getTextAfterCursor(1, 0) ?: "" }
        return fitted(words, before, after, sentences)
    }
    fun show(words: String) {
        val to = box() ?: return
        val s = fit(words, to)
        if (s.isEmpty() || s == open) return
        if (open == null) marked = false
        open = s; to.setComposingText(s, 1)
    }
    fun type(words: String): Boolean {
        val to = box() ?: return false
        val s = fit(words, to)
        open = null
        return to.commitText(s, 1)
    }
    /** Leaves the words as they are. */
    fun settle() { if (open != null) { open = null; box()?.finishComposingText() } }

    /** The app reports the cursor, and where the underlined words start, or -1 when there are none. False when our words are gone. */
    fun moved(cursor: Int, underlined: Int): Boolean {
        if (open == null) return true
        if (underlined >= 0) { marked = true; return true }
        return !marked || still(cursor) // before the first mark this is old news about the sentence before
    }
    /** True if the words are still there. Some apps only drop the underline, for example when they change the Send button. */
    fun still(cursor: Int): Boolean {
        val s = open ?: return true
        val to = box()
        if (to != null && cursor >= s.length && to.getTextBeforeCursor(s.length, 0)?.toString() == s) {
            marked = false; to.setComposingRegion(cursor - s.length, cursor); return true
        }
        open = null
        return false
    }

    /** Takes away the selected text, or else the last word. */
    fun delete() {
        val to = box() ?: return
        settle()
        if (!to.getSelectedText(0).isNullOrEmpty()) { to.commitText("", 1); return }
        to.deleteSurroundingText(lastWord(to.getTextBeforeCursor(60, 0) ?: ""), 0)
    }
}

/** How many characters the last word of [s] takes, with the spaces around it. */
internal fun lastWord(s: CharSequence): Int {
    val word = s.trimEnd()
    if (word.isEmpty()) return s.length
    return s.length - (word.indexOfLast { it.isWhitespace() } + 1)
}

/** Offers other spellings of the word being typed, from the spell checker the person chose on their phone. */
internal class Spelling(private val ctx: Context, private val show: (List<String>) -> Unit) : SpellCheckerSession.SpellCheckerSessionListener {
    private var session: SpellCheckerSession? = null
    private var tag = ""
    var word = ""; private set

    fun look(at: String, tag: String) {
        if (at == word) return
        word = at
        show(emptyList())
        if (at.length < 2) return
        if (tag != this.tag) {
            session?.close(); this.tag = tag
            session = ctx.getSystemService(TextServicesManager::class.java)?.newSpellCheckerSession(null, Locale.forLanguageTag(tag), this, false)
        }
        session?.getSentenceSuggestions(arrayOf(TextInfo(at, 0, at.length, at.hashCode(), at.hashCode())), 3)
    }
    override fun onGetSentenceSuggestions(r: Array<out SentenceSuggestionsInfo>?) {
        val s = r?.firstOrNull()?.takeIf { it.suggestionsCount > 0 }?.getSuggestionsInfoAt(0) ?: return
        if (s.cookie != word.hashCode() && s.sequence != word.hashCode()) return // about an earlier word
        show(List(s.suggestionsCount.coerceAtLeast(0)) { s.getSuggestionAt(it) }.filter { it.isNotBlank() && it != word }.take(3))
    }
    @Deprecated("Deprecated in Java") override fun onGetSuggestions(r: Array<out SuggestionsInfo>?) {}
    fun close() { session?.close(); session = null; tag = "" }
}

/** The letters just before the cursor, back to the last space or sign. */
internal fun wordAtEnd(s: CharSequence) = s.takeLastWhile { it.isLetter() || it == '\'' || Character.getType(it) == Character.NON_SPACING_MARK.toInt() || Character.getType(it) == Character.COMBINING_SPACING_MARK.toInt() }.toString().trim('\'')

/**
 * The Orb keyboard: letters, signs and emoji, and an orb that types what it hears. It listens only after a tap on the orb,
 * and only the person's own tap on the Enter key can send something. Nothing that is typed is kept or sent anywhere by the app.
 */
internal class OrbKeyboard : InputMethodService(), Typing {
    private val app get() = application as App
    private val pet by lazy { Pet(app.prefs) }
    private val main = Handler(Looper.getMainLooper())
    private val hearing: Hearing by lazy { OrbHearing(this, pet, app.speech, { pet.keyboardLanguage }) }
    private val typist = Typist { currentInputConnection }
    private val spelling by lazy { Spelling(this) { board?.suggest(it) } }
    private val dictation by lazy {
        Dictation(hearing, typist::type, object : Dictation.Show {
            override fun listening(on: Boolean) { board?.listening(on); if (!on) typist.settle(); board?.say(if (on) "Listening. Tap the orb when you're done." else READY) }
            override fun finishing() { board?.finishing(); board?.say("Typing the last words") }
            override fun words(s: String) = typist.show(s)
            override fun loud(v: Float) { board?.loud(v) }
            override fun note(s: String) { board?.say(s) }
        })
    }
    internal var board: KeyboardView? = null; private set
    private var mayListen = false
    private var spells = false
    private var spaced = 0L

    override fun onCreate() { super.onCreate(); on = true }
    override fun onDestroy() { on = false; main.removeCallbacksAndMessages(null); dictation.cancel(); hearing.release(); spelling.close(); super.onDestroy() }
    override fun onEvaluateFullscreenMode() = false
    override fun onCreateInputView(): View = KeyboardView(this, this).also { board = it }

    override fun onStartInput(box: EditorInfo, restarting: Boolean) {
        super.onStartInput(box, restarting)
        if (!restarting) dictation.cancel() // words are never typed in a different box from the one they were spoken for
        else if (typist.writing && !typist.still(box.initialSelEnd)) dictation.again()
    }

    override fun onStartInputView(box: EditorInfo, restarting: Boolean) {
        super.onStartInputView(box, restarting)
        mayListen = takesDictation(box.inputType)
        typist.sentences = !isAddress(box.inputType)
        spells = mayListen && typist.sentences && box.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0 && box.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0
        // An app may start the same box again after every message. The keyboard stays as it was then.
        if (!restarting || board?.face == null) prepare(when (box.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_PHONE -> Face.PHONE
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_DATETIME -> Face.NUMBERS
            else -> Face.LETTERS
        })
        settled()
    }
    private fun prepare(f: Face) {
        val secret = !mayListen && currentInputEditorInfo?.inputType?.let { it and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT } == true
        board?.prepare(f, pet.keyboardLanguage, pet.keyboardLanguages, enterKey(currentInputEditorInfo), mayListen, secret)
        if (f == Face.VOICE) board?.say(READY)
    }
    override fun onFinishInputView(finishing: Boolean) { dictation.cancel(); super.onFinishInputView(finishing) }
    override fun onUpdateSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int, from: Int, to: Int) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, from, to)
        if (!typist.moved(end, from)) dictation.again()
        main.removeCallbacks(settle); main.postDelayed(settle, 60) // once, after a burst of typing
    }
    private val settle = Runnable { settled() }

    /** Capitals at the start of a sentence, and other spellings of the last word. */
    private fun settled() {
        val b = board ?: return
        if (b.face != Face.LETTERS) return
        val to = currentInputConnection ?: return
        val kind = currentInputEditorInfo?.inputType ?: return
        if (pet.keyboardLanguage.keys.cased && b.shift != 2) b.shift = if (kind != 0 && to.getCursorCapsMode(kind) != 0) 1 else 0
        if (spells) spelling.look(wordAtEnd(to.getTextBeforeCursor(40, 0) ?: ""), pet.keyboardLanguage.tag)
    }

    // ---- what the keys do ----
    override fun put(s: String) {
        currentInputConnection?.commitText(s, 1); spaced = 0
        board?.let { if (it.shift == 1) it.shift = 0 }
    }
    override fun space() {
        val to = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        // Two quick spaces after a word end the sentence.
        if (now - spaced < 700 && spells && to.getTextBeforeCursor(2, 0)?.let { it.length == 2 && it[0].isLetterOrDigit() && it[1] == ' ' } == true) {
            to.beginBatchEdit(); to.deleteSurroundingText(1, 0); to.commitText(pet.keyboardLanguage.keys.stop + " ", 1); to.endBatchEdit(); spaced = 0
        } else { to.commitText(" ", 1); spaced = now }
    }
    override fun enter() {
        dictation.cancel()
        if (!sendDefaultEditorAction(true)) sendKeyChar('\n')
    }
    override fun delete() { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) }
    override fun deleteWord() { val redo = typist.writing; typist.delete(); if (redo) dictation.again() }
    override fun moveCursor(by: Int) {
        val to = currentInputConnection ?: return
        // At the end of the text an arrow would jump to another box.
        val room = (if (by > 0) to.getTextAfterCursor(by, 0) else to.getTextBeforeCursor(-by, 0))?.length ?: 0
        repeat(room) { sendDownUpKeyEvents(if (by > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT) }
    }
    override fun pick(suggestion: String) {
        val to = currentInputConnection ?: return
        val word = wordAtEnd(to.getTextBeforeCursor(40, 0) ?: "")
        if (word != spelling.word) return // the text has changed since
        to.beginBatchEdit(); to.deleteSurroundingText(word.length, 0); to.commitText("$suggestion ", 1); to.endBatchEdit()
    }
    override fun shift() {
        val b = board ?: return
        val now = SystemClock.uptimeMillis()
        b.shift = if (b.shift == 0) 1 else if (b.shift == 1 && now - shifted < 400) 2 else 0
        shifted = now
    }
    private var shifted = 0L

    override fun face(f: Face) { dictation.cancel(); board?.show(f); settled() }
    override fun language(l: Language) {
        val listening = dictation.on
        dictation.cancel(); pet.keyboardLanguage = l; prepare(Face.VOICE)
        if (listening) listen()
    }
    override fun nextLanguage() {
        val all = pet.keyboardLanguages
        pet.keyboardLanguage = all[(all.indexOf(pet.keyboardLanguage) + 1) % all.size]
        prepare(Face.LETTERS); settled()
    }
    override fun languages() = open("languages")
    override fun otherKeyboards() { dictation.cancel(); getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
    private fun open(what: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("orb://$what"), this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    override fun speak() {
        if (dictation.on) return dictation.finish()
        if (!mayListen) return
        if (board?.face != Face.VOICE) prepare(Face.VOICE)
        listen()
    }
    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            board?.say("Allow the microphone in Orb first.")
            return open("microphone")
        }
        dictation.start()
    }

    companion object {
        private const val READY = "Tap the orb and speak"
        /** It is the keyboard in use, so Android keeps the app running. */
        @Volatile var on = false; private set
        /** The person has turned it on in their phone's settings. */
        fun turnedOn(c: Context) = c.getSystemService(InputMethodManager::class.java).enabledInputMethodList.any { it.packageName == c.packageName }

        /** The picture and name for the Enter key, as the app asked for it. */
        internal fun enterKey(box: EditorInfo?): Pair<Int, String> {
            val o = box?.imeOptions ?: 0
            return when (if (o and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) 0 else o and EditorInfo.IME_MASK_ACTION) {
                EditorInfo.IME_ACTION_SEND -> R.drawable.ic_send to "Send"
                EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_search to "Search"
                EditorInfo.IME_ACTION_GO -> R.drawable.ic_next to "Go"
                EditorInfo.IME_ACTION_NEXT -> R.drawable.ic_next to "Next"
                EditorInfo.IME_ACTION_DONE -> R.drawable.ic_check to "Done"
                else -> R.drawable.ic_enter to "New line"
            }
        }
    }
}
