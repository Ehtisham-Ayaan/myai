package com.ehti.petpal

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.TextView
import kotlin.math.abs

internal object VoiceTyping {
    /** The person has turned voice typing on in their phone's settings. */
    @Volatile var on = false
}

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

/** One spell of voice typing: listens again after each pause, until it is tapped or hears nothing twice. */
internal class Dictation(private val hearing: Hearing, private val type: (String) -> Boolean, private val show: Show) : Voice.Ears {
    interface Show { fun listening(on: Boolean); fun words(s: String); fun loud(v: Float); fun note(s: String) }
    var on = false; private set
    private var last = false
    private var silences = 0

    fun start() { on = true; last = false; silences = 0; show.listening(true); hearing.listen(this) }
    /** Stops listening, and types what was said so far. */
    fun finish() { if (on && !last) { last = true; hearing.finish() } }
    /** Stops, and drops what was not typed yet. */
    fun cancel() { if (on) { hearing.deafen(); end() } }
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

/**
 * Shows a small orb over other apps while a text box is in use, and types what the person says into it.
 * It asks Android only for the box being typed in, never for the contents of the screen.
 */
@TargetApi(33) // the manifest turns it off on older phones
class VoiceTypingService : AccessibilityService() {
    private val app get() = application as App
    private val main = Handler(Looper.getMainLooper())
    private val windows by lazy { getSystemService(WindowManager::class.java) }
    private val d get() = resources.displayMetrics.density
    private lateinit var hearing: Hearing
    private lateinit var dictation: Dictation
    private var orb: FloatingOrb? = null
    private var caption: TextView? = null
    /** The app whose text box is in use, or null when there is none to type in. */
    private var target: String? = null

    override fun onServiceConnected() {
        hearing = OrbHearing(this, Pet(app.prefs), app.speech)
        dictation = Dictation(hearing, ::type, object : Dictation.Show {
            override fun listening(on: Boolean) { orb?.listening = on; if (on) say("Listening") else hush() }
            override fun words(s: String) = say(s.ifEmpty { "Listening" })
            override fun loud(v: Float) { orb?.loudness = v }
            override fun note(s: String) { say(s); main.postDelayed(hushLater, 4000) }
        })
        VoiceTyping.on = true
    }

    override fun onCreateInputMethod() = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            entered(attribute, currentInputConnection != null)
        }
        override fun onFinishInput() { super.onFinishInput(); left() }
    }

    internal fun entered(box: EditorInfo, connected: Boolean) {
        if (!connected || box.packageName == packageName || !takesDictation(box.inputType)) return left()
        target = box.packageName
        showOrb()
    }

    /** Words are never typed in a different box from the one they were spoken for. */
    internal fun left() {
        target = null
        if (::dictation.isInitialized) dictation.cancel()
        hush(); hideOrb()
    }

    /** Some apps give up a text box without saying so, for example when the person goes to the home screen. */
    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val from = e.packageName?.toString() ?: return
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || target == null || from == target) return
        val keyboard = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        if (from != keyboard && from != packageName && from != "com.android.systemui" && from != "android") left()
    }

    override fun onInterrupt() { if (::dictation.isInitialized) dictation.cancel() }
    override fun onUnbind(i: Intent?): Boolean { stop(); return super.onUnbind(i) }
    override fun onDestroy() { stop(); super.onDestroy() }
    private fun stop() {
        VoiceTyping.on = false
        left(); main.removeCallbacksAndMessages(null)
        if (::hearing.isInitialized) hearing.release()
    }

    private fun type(words: String): Boolean {
        val box = inputMethod?.currentInputConnection ?: return false
        val kind = inputMethod?.currentInputEditorInfo?.inputType ?: return false
        val around = box.getSurroundingText(40, 1, 0)
        val all = around?.text ?: ""
        val from = minOf(around?.selectionStart ?: 0, around?.selectionEnd ?: 0).coerceIn(0, all.length)
        val to = maxOf(around?.selectionStart ?: 0, around?.selectionEnd ?: 0).coerceIn(from, all.length)
        val address = when (kind and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> true
            else -> false
        }
        box.commitText(fitted(words, all.subSequence(0, from), all.subSequence(to, all.length), !address && around != null), 1, null)
        return true
    }

    private fun tapped() {
        if (dictation.on) return dictation.finish()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("orb://microphone"), this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        dictation.start()
    }

    // ---- the orb and its caption ----
    private fun window(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT)
        .apply { gravity = Gravity.TOP or Gravity.START; fitInsetsTypes = 0 }

    /** Puts the orb where the person last left it. At first that is the right edge, above the keyboard and the Send button. */
    private fun place(p: WindowManager.LayoutParams) {
        val b = windows.currentWindowMetrics.bounds
        p.x = (app.prefs.getFloat("orbX", 1f) * (b.width() - p.width)).toInt()
        p.y = (app.prefs.getFloat("orbY", .38f) * (b.height() - p.height)).toInt()
    }

    private fun showOrb() {
        if (orb != null) return
        val size = (FloatingOrb.SIZE * d).toInt()
        val p = window(size, size, 0).also(::place)
        orb = FloatingOrb(this, tap = ::tapped, hold = { left() }, moved = { dx, dy, done ->
            val b = windows.currentWindowMetrics.bounds
            val wide = b.width() - size; val high = b.height() - size
            p.x = (p.x + dx).coerceIn(0, wide); p.y = (p.y + dy).coerceIn(0, high)
            if (done) {
                p.x = if (p.x * 2 > wide) wide else 0 // rests at an edge, off the text
                app.prefs.edit().putFloat("orbX", if (p.x == 0) 0f else 1f).putFloat("orbY", p.y / high.toFloat()).apply()
            }
            orb?.let { windows.updateViewLayout(it, p) }
            placeCaption()
        })
        windows.addView(orb, p)
    }
    private fun hideOrb() { orb?.let { windows.removeView(it) }; orb = null }

    private fun captionPlace(p: WindowManager.LayoutParams) {
        val at = orb?.layoutParams as? WindowManager.LayoutParams ?: return
        val gap = (8 * d).toInt(); val b = windows.currentWindowMetrics.bounds
        p.width = b.width() - at.width - gap * 3
        p.x = if (at.x * 2 > b.width() - at.width) gap else at.width + gap * 2
        p.y = at.y
    }
    private fun placeCaption() { caption?.let { c -> windows.updateViewLayout(c, (c.layoutParams as WindowManager.LayoutParams).also(::captionPlace)) } }

    /** What is being heard, beside the orb. It lets touches through. */
    private fun say(s: String) {
        main.removeCallbacks(hushLater)
        if (orb == null) return
        val c = caption ?: TextView(this).apply {
            textSize = 16f; setTextColor(Ui.WHITE); maxLines = 3; ellipsize = TextUtils.TruncateAt.START
            background = GradientDrawable().apply { setColor(0xF217113C.toInt()); cornerRadius = 18 * d; setStroke(d.toInt(), Ui.EDGE) }
            val h = (14 * d).toInt(); val v = (10 * d).toInt(); setPadding(h, v, h, v); minHeight = (FloatingOrb.SIZE * d).toInt(); gravity = Gravity.CENTER_VERTICAL
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also {
            caption = it
            windows.addView(it, window(0, -2, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).also(::captionPlace))
        }
        // Only the newest words fit, and TextView can't cut the start of several lines by itself.
        c.text = if (s.length > 90) "…" + s.takeLast(88).substringAfter(' ') else s
    }
    private fun hush() { main.removeCallbacks(hushLater); caption?.let { windows.removeView(it) }; caption = null }
    private val hushLater = Runnable { hush() }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        orb?.let { o -> windows.updateViewLayout(o, (o.layoutParams as WindowManager.LayoutParams).also(::place)); placeCaption() }
    }
}

/** The orb over other apps. It draws only when something changes, so it costs nothing while it waits. */
@SuppressLint("ViewConstructor")
internal class FloatingOrb(ctx: Context, private val tap: () -> Unit, private val hold: () -> Unit, private val moved: (Int, Int, Boolean) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private fun pic(id: Int) = BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply { inScaled = false; inSampleSize = 2 })
    private val calm = pic(R.drawable.orb_calm); private val hears = pic(R.drawable.orb_listen); private val halo = pic(R.drawable.orb_halo); private val glass = pic(R.drawable.orb_glass)
    private val mic = ctx.getDrawable(R.drawable.ic_mic)!!.mutate(); private val stop = ctx.getDrawable(R.drawable.ic_stop)!!.mutate()
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f; private var downY = 0f; private var x0 = 0f; private var y0 = 0f
    private var dragging = false

    var listening = false
        set(v) {
            field = v; loudness = 0f
            contentDescription = if (v) "Stop and type what I said" else "Speak to type"
            glow.colorFilter = PorterDuffColorFilter(if (v) Ui.MINT else Feeling.CALM.glow, PorterDuff.Mode.SRC_IN)
            invalidate()
        }
    /** From 0 to 1. */
    var loudness = 0f
        set(v) { field = if (v == 0f) 0f else field + (v - field) * .5f; invalidate() }

    init {
        listening = false; isClickable = true; isLongClickable = true
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CONFIRM); tap() }
        setOnLongClickListener { if (!dragging) hold(); true }
    }
    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    @SuppressLint("ClickableViewAccessibility") // taps go to performClick through super
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; x0 = downX; y0 = downY; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop)) {
                    dragging = true
                    val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }; super.onTouchEvent(c); c.recycle()
                }
                if (dragging) { moved((e.rawX - x0).toInt(), (e.rawY - y0).toInt(), false); x0 = e.rawX; y0 = e.rawY }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) { moved(0, 0, true); dragging = false; return true }
        }
        return if (dragging) true else super.onTouchEvent(e)
    }

    override fun onDraw(c: Canvas) {
        val m = width / 2f
        val r = 20 * d * (1 + .12f * loudness)
        fun put(b: android.graphics.Bitmap, half: Float, with: Paint) { box.set(m - half, m - half, m + half, m + half); c.drawBitmap(b, null, box, with) }
        put(halo, minOf(m, r * (1.45f + .25f * loudness)), glow)
        put(if (listening) hears else calm, r, p)
        put(glass, r, p)
        val icon = if (listening) stop else mic
        val half = (10 * d).toInt()
        icon.setTint(Ui.WHITE); icon.setBounds((m - half).toInt(), (m - half).toInt(), (m + half).toInt(), (m + half).toInt())
        icon.draw(c)
    }
    companion object { const val SIZE = 64 }
}
