package com.ehti.petpal

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/** Ordinary text boxes only: no passwords, and no phone numbers, dates or codes. */
internal fun takesDictation(inputType: Int): Boolean {
    if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
    return when (inputType and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
        else -> true
    }
}

/** Makes [words] fit between what is already in the box: a space where one is missing, and a capital to start a sentence. */
internal fun fitted(words: String, before: CharSequence, after: CharSequence, sentences: Boolean = true): String {
    var s = words.trim()
    if (s.isEmpty()) return s
    val written = before.trimEnd()
    if (sentences && (written.isEmpty() || written.last() in ".!?…۔।" || before.substring(written.length).contains('\n')))
        s = s.replaceFirstChar { it.titlecase() }
    if (before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in "([{\"“‘/@#" && s[0] !in ".,!?;:") s = " $s"
    if (after.isNotEmpty() && after[0].isLetterOrDigit()) s += " "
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

/**
 * A keyboard with one key, the orb. It listens only after a tap, and types what it hears where the cursor is.
 * It never presses Send. Another key goes back to the keyboard the person used before.
 */
class OrbKeyboard : InputMethodService() {
    private val app get() = application as App
    private val d get() = resources.displayMetrics.density
    private val hearing: Hearing by lazy { OrbHearing(this, Pet(app.prefs), app.speech) }
    internal val typist = Typist { currentInputConnection }
    private val dictation by lazy {
        Dictation(hearing, typist::type, object : Dictation.Show {
            override fun listening(on: Boolean) { orb?.listening = on; orb?.keepScreenOn = on; if (!on) typist.settle(); say(if (on) HEARING else READY) }
            override fun finishing() { orb?.listening = false; say("Typing the last words") }
            override fun words(s: String) = typist.show(s)
            override fun loud(v: Float) { orb?.loudness = v }
            override fun note(s: String) = say(s)
        })
    }
    private var orb: OrbKey? = null
    private var words: TextView? = null
    private var delete: View? = null
    private var allowed = false

    override fun onCreate() { super.onCreate(); on = true }
    override fun onDestroy() { on = false; dictation.cancel(); hearing.release(); super.onDestroy() }
    override fun onEvaluateFullscreenMode() = false

    override fun onStartInput(box: EditorInfo, restarting: Boolean) {
        super.onStartInput(box, restarting)
        if (!restarting) dictation.cancel() // words are never typed in a different box from the one they were spoken for
        else if (typist.writing && !typist.still(box.initialSelEnd)) dictation.again()
    }
    override fun onStartInputView(box: EditorInfo, restarting: Boolean) {
        super.onStartInputView(box, restarting)
        allowed = takesDictation(box.inputType)
        typist.sentences = !isAddress(box.inputType)
        orb?.isEnabled = allowed; delete?.isEnabled = allowed; delete?.alpha = if (allowed) 1f else .4f
        if (!allowed) { dictation.cancel(); say("I only type in ordinary text boxes. Use your other keyboard here.") }
        else if (!dictation.on) say(READY)
    }
    override fun onFinishInputView(finishing: Boolean) { dictation.cancel(); super.onFinishInputView(finishing) }
    override fun onUpdateSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int, from: Int, to: Int) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, from, to)
        if (!typist.moved(end, from)) dictation.again()
    }

    private fun tapped() {
        if (dictation.on) return dictation.finish()
        if (!allowed) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            say("Allow the microphone in Orb first.")
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("orb://microphone"), this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        dictation.start()
    }
    private fun erase() { val redo = typist.writing; typist.delete(); if (redo) dictation.again() }
    private fun goBack() {
        dictation.cancel()
        if (!switchToPreviousInputMethod()) getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }

    // ---- what it looks like ----
    private fun say(s: String) { words?.text = s }

    override fun onCreateInputView(): View {
        fun px(v: Int) = (v * d).toInt()
        fun label(s: String) = TextView(this).apply { text = s; textSize = 13f; setTextColor(Ui.DIM); gravity = Gravity.CENTER }
        fun key(art: Int, what: String, f: () -> Unit) = ImageButton(this).apply {
            setImageResource(art); contentDescription = what; layoutParams = LinearLayout.LayoutParams(px(56), px(56))
            fun round(fill: Int, edge: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill); setStroke(px(1), edge) }
            background = RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), round(Ui.CARD, Ui.EDGE), round(-1, 0))
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); f() }
        }
        val hears = TextView(this).apply {
            textSize = 15f; setTextColor(Ui.WHITE); gravity = Gravity.CENTER; minLines = 2; maxLines = 3
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val big = OrbKey(this, ::tapped)
        val erase = key(R.drawable.ic_backspace, "Delete the last word", ::erase).apply {
            val more = object : Runnable { override fun run() { if (isPressed && isAttachedToWindow) { erase(); postDelayed(this, 250) } } }
            setOnLongClickListener { more.run(); true }
        }
        words = hears; orb = big; delete = erase
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF0B0922.toInt())
            addView(hears, LinearLayout.LayoutParams(-1, -2))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                fun spot(v: View, name: String) = addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    addView(v); if (name.isNotEmpty()) addView(label(name).apply { setPadding(0, px(6), 0, 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                spot(key(R.drawable.ic_keyboard, "Back to my other keyboard", ::goBack), "Keyboard")
                spot(big, "")
                spot(erase, "Delete")
            }, LinearLayout.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { v, i ->
                val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(px(16) + b.left, px(14), px(16) + b.right, px(10) + b.bottom); i
            }
            setPadding(px(16), px(14), px(16), px(10))
        }
    }

    companion object {
        private const val READY = "Tap the orb and speak"
        private const val HEARING = "Listening. Tap the orb when you're done."
        /** It is the keyboard in use, so Android keeps the app running. */
        @Volatile var on = false; private set
        /** The person has turned it on in their phone's settings. */
        fun turnedOn(c: Context) = c.getSystemService(InputMethodManager::class.java).enabledInputMethodList.any { it.packageName == c.packageName }
    }
}

/** The orb as a key. It draws only when something changes, so it costs nothing while it waits. */
@SuppressLint("ViewConstructor")
internal class OrbKey(ctx: Context, tap: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private fun pic(id: Int) = BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply { inScaled = false })
    private val calm = pic(R.drawable.orb_calm); private val hears = pic(R.drawable.orb_listen); private val halo = pic(R.drawable.orb_halo); private val glass = pic(R.drawable.orb_glass)
    private val mic = ctx.getDrawable(R.drawable.ic_mic)!!.mutate(); private val stop = ctx.getDrawable(R.drawable.ic_stop)!!.mutate()
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()

    var listening = false
        set(v) {
            field = v; loudness = 0f
            contentDescription = if (v) "Stop listening" else "Speak to type"
            glow.colorFilter = PorterDuffColorFilter(if (v) Ui.MINT else Feeling.CALM.glow, PorterDuff.Mode.SRC_IN)
            invalidate()
        }
    /** From 0 to 1. */
    var loudness = 0f
        set(v) { field = if (v == 0f) 0f else field + (v - field) * .5f; invalidate() }

    init { listening = false; setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CONFIRM); tap() } }
    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((SIZE * d).toInt(), (SIZE * d).toInt())
    override fun setEnabled(on: Boolean) { super.setEnabled(on); alpha = if (on) 1f else .4f }

    override fun onDraw(c: Canvas) {
        val m = width / 2f
        val r = 42 * d * (1 + .14f * loudness)
        fun put(b: Bitmap, half: Float, with: Paint) { box.set(m - half, m - half, m + half, m + half); c.drawBitmap(b, null, box, with) }
        put(halo, minOf(m, r * (1.4f + .2f * loudness)), glow)
        put(if (listening) hears else calm, r, p)
        put(glass, r, p)
        val icon = if (listening) stop else mic
        val half = (17 * d).toInt()
        icon.setTint(Ui.WHITE); icon.setBounds((m - half).toInt(), (m - half).toInt(), (m + half).toInt(), (m + half).toInt())
        icon.draw(c)
    }
    companion object { const val SIZE = 124 }
}
