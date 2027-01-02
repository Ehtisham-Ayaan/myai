package com.ehti.petpal

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread

internal enum class Face { LETTERS, SIGNS, MORE_SIGNS, NUMBERS, PHONE, EMOJI, VOICE }

/** What the keyboard asks for. */
internal interface Typing {
    fun put(s: String)
    fun space()
    fun enter()
    fun delete()
    fun deleteWord()
    fun moveCursor(by: Int)
    fun pick(suggestion: String)
    fun speak()
    fun face(f: Face)
    fun shift()
    fun language(l: Language)
    fun nextLanguage()
    fun languages()
    fun otherKeyboards()
}

/** What one key does. */
internal class Key(val label: String = "", val art: Int = 0, val says: String = label, val held: List<String> = emptyList(), val hint: String = "",
    val kind: Kind = Kind.LETTER, val act: () -> Unit) {
    enum class Kind { LETTER, TOOL, MAIN, SPACE, DELETE }
}

/** The whole keyboard: a strip with suggestions and the orb, and below it letters, signs, emoji or the listening orb. Everything has the same height, so nothing jumps. */
@SuppressLint("ViewConstructor")
internal class KeyboardView(ctx: Context, private val to: Typing) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()
    private val strip = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; layoutDirection = LAYOUT_DIRECTION_LTR }
    private val body = FrameLayout(ctx)
    private val bubble = Bubble(ctx)
    private val holder = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    var face = Face.LETTERS; private set
    private var language = Language.of("en-US")
    private var many = false
    private var languages = emptyList<Language>()
    private var action = R.drawable.ic_enter to "Enter"
    private var mayListen = true
    private var plain = false
    private val letters = ArrayList<Pair<KeyView, (Boolean) -> Key>>()
    private var shiftKey: KeyView? = null

    /** 0 is off, 1 is for one letter, and 2 stays on. */
    var shift = 0
        set(v) { if (v == field) return; field = v; letters.forEach { (k, f) -> k.key = f(v > 0) }; shiftKey?.key = shiftKey() }

    private var orb: OrbView? = null
    private var words: TextView? = null
    private var offers = emptyList<TextView>()

    init {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF1D1647.toInt(), 0xFF0B0922.toInt()))
        holder.addView(strip, LinearLayout.LayoutParams(-1, px(48f)))
        holder.addView(body, LinearLayout.LayoutParams(-1, px(ROW * 4)))
        addView(holder, LayoutParams(-1, -2)); addView(bubble, LayoutParams(-1, -1))
        holder.setPadding(px(3f), 0, px(3f), px(4f))
        setOnApplyWindowInsetsListener { _, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            holder.setPadding(px(3f) + b.left, 0, px(3f) + b.right, px(4f) + b.bottom); i
        }
    }

    /** As tall as the keys. The layer for pop-ups would otherwise take the whole screen that Android offers. */
    override fun onMeasure(w: Int, h: Int) {
        holder.measure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        super.onMeasure(w, MeasureSpec.makeMeasureSpec(holder.measuredHeight, MeasureSpec.EXACTLY))
    }

    /** Sets the keyboard up for a text box. [plain] is for passwords: no suggestions, no pop-ups with letters. */
    fun prepare(face: Face, language: Language, languages: List<Language>, action: Pair<Int, String>, mayListen: Boolean, plain: Boolean) {
        this.language = language; this.languages = languages; many = languages.size > 1; this.action = action; this.mayListen = mayListen; this.plain = plain
        show(face)
    }

    fun show(f: Face) {
        pending = null; bubble.hide(); letters.clear(); shiftKey = null; orb = null; words = null; offers = emptyList()
        face = f; shift = 0
        body.removeAllViews(); strip.removeAllViews()
        when (f) {
            Face.VOICE -> { voiceStrip(); voice() }
            Face.EMOJI -> { typingStrip(); emoji() }
            else -> { typingStrip(); keys(f) }
        }
    }

    // ---------- the strip ----------
    private fun tool(art: Int, what: String, f: () -> Unit) = ImageButton(context).apply {
        setImageResource(art); contentDescription = what; imageTintList = ColorStateList.valueOf(Ui.DIM)
        background = RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, GradientDrawable().apply { cornerRadius = 24 * d; setColor(-1) })
        setOnClickListener { tick(this); f() }
    }
    private fun typingStrip() {
        if (face == Face.EMOJI) strip.addView(tool(R.drawable.ic_keyboard, "Letters") { to.face(Face.LETTERS) }, LinearLayout.LayoutParams(px(48f), px(48f)))
        else strip.addView(tool(R.drawable.ic_smile, "Emoji") { to.face(Face.EMOJI) }, LinearLayout.LayoutParams(px(48f), px(48f)))
        offers = List(3) {
            TextView(context).apply {
                textSize = 16f; setTextColor(Ui.WHITE); gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE; visibility = INVISIBLE
                background = RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, GradientDrawable().apply { cornerRadius = 12 * d; setColor(-1) })
                setOnClickListener { tick(this); to.pick("$text") }
            }
        }
        offers.forEach { strip.addView(it, LinearLayout.LayoutParams(0, px(40f), 1f)) }
        if (mayListen) strip.addView(OrbKey(context) { to.speak() }, LinearLayout.LayoutParams(px(56f), px(48f)))
    }
    fun suggest(s: List<String>) = offers.forEachIndexed { i, v -> v.text = s.getOrNull(i) ?: ""; v.visibility = if (i < s.size) VISIBLE else INVISIBLE }

    /** The languages to speak. The chosen one is filled in. */
    private fun voiceStrip() {
        strip.addView(tool(R.drawable.ic_keyboard, "Back to the letters") { to.face(Face.LETTERS) }, LinearLayout.LayoutParams(px(48f), px(48f)))
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        var chosen: View? = null
        for (l in languages) row.addView(TextView(context).apply {
            val on = l === language
            text = l.own; contentDescription = l.name + if (on) ", chosen" else ""; isSelected = on
            textSize = 14f; gravity = Gravity.CENTER; setPadding(px(14f), 0, px(14f), 0); setTextColor(if (on) Ui.WHITE else Ui.DIM)
            background = RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), GradientDrawable().apply { cornerRadius = 18 * d; if (on) { setColor(Ui.CHOSEN); setStroke(px(1f), Ui.MINT) } else setStroke(px(1f), Ui.LINE) }, null)
            setOnClickListener { tick(this); to.language(l) }
            if (on) chosen = this
        }, LinearLayout.LayoutParams(-2, px(36f)).apply { marginEnd = px(8f) })
        strip.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(px(16f)); addView(row, LayoutParams(-2, -1))
            post { chosen?.let { scrollTo(it.left - (width - it.width) / 2, 0) } }
        }, LinearLayout.LayoutParams(0, -1, 1f))
        strip.addView(tool(R.drawable.ic_add, "Add a language") { to.languages() }, LinearLayout.LayoutParams(px(48f), px(48f)))
    }

    // ---------- the keys ----------
    private fun letter(s: String, held: List<String> = emptyList(), hint: String = "") = Key(s, held = held, hint = hint, act = { to.put(s) })
    private fun shiftKey() = Key(art = if (shift == 2) R.drawable.ic_shift_lock else if (shift == 1) R.drawable.ic_shift_on else R.drawable.ic_shift,
        says = if (shift == 2) "Shift, locked" else if (shift == 1) "Shift, on" else "Shift", kind = Key.Kind.TOOL) { to.shift() }
    private fun deleteKey() = Key(art = R.drawable.ic_backspace, says = "Delete", kind = Key.Kind.DELETE) { to.delete() }
    private fun enterKey() = Key(art = action.first, says = action.second, kind = Key.Kind.MAIN) { to.enter() }
    private fun faceKey(label: String, says: String, f: Face) = Key(label, says = says, kind = Key.Kind.TOOL) { to.face(f) }

    /** A row of keys. [before] and [after] are empty room at the ends, which still belongs to the keys there. */
    private fun row(keys: List<Pair<Key, Float>>, before: Float = 0f, after: Float = before): List<KeyView> {
        val r = LinearLayout(context).apply { layoutDirection = LAYOUT_DIRECTION_LTR }
        val made = keys.mapIndexed { i, (k, w) ->
            val a = if (i == 0) before else 0f; val b = if (i == keys.lastIndex) after else 0f
            KeyView(k, a / (a + w + b), b / (a + w + b)).also { r.addView(it, LinearLayout.LayoutParams(0, -1, a + w + b)) }
        }
        rows.addView(r, LinearLayout.LayoutParams(-1, px(ROW)))
        return made
    }
    private lateinit var rows: LinearLayout

    private fun keys(f: Face) {
        rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(rows, LayoutParams(-1, -1))
        when (f) {
            Face.NUMBERS, Face.PHONE -> {
                (if (f == Face.PHONE) Keys.PHONE else Keys.NUMBERS).forEach { r -> row(r.map { letter(it) to if (it[0].isDigit()) 1f else .7f }) }
                row(listOf((if (f == Face.PHONE) letter(",") else faceKey("ABC", "Letters", Face.LETTERS)) to .5f, letter(".") to .5f, letter("0") to 1f, deleteKey() to 1f, enterKey() to .7f))
            }
            Face.SIGNS, Face.MORE_SIGNS -> {
                val page = Keys.SIGNS[if (f == Face.SIGNS) 0 else 1]
                fun sign(s: String) = letter(s, Keys.SIGN_HOLDS[s].orEmpty()) to 1f
                row(page[0].map(::sign)); row(page[1].map(::sign))
                row(listOf((if (f == Face.SIGNS) faceKey("=\\<", "More signs", Face.MORE_SIGNS) else faceKey("?123", "Signs", Face.SIGNS)) to 1.5f) + page[2].map(::sign) + (deleteKey() to 1.5f))
                lastRow(faceKey("ABC", "Letters", Face.LETTERS))
            }
            else -> {
                val keys = language.keys
                val wide = keys.low.maxOf { it.size }.toFloat()
                keys.low.forEachIndexed { r, line ->
                    val made = { i: Int -> { on: Boolean -> keys.held(r, i, on).let { letter(keys.letter(r, i, on), it, it.firstOrNull()?.takeIf { h -> h[0].isDigit() }.orEmpty()) } } }
                    val some = line.indices.map { made(it)(false) to 1f }
                    val views = if (r < 2) row(some, (wide - line.size) / 2) else {
                        val side = ((wide - line.size) / if (keys.shifts) 2 else 1).coerceAtLeast(1.25f)
                        val all = row((if (keys.shifts) listOf(shiftKey() to side) else emptyList()) + some + (deleteKey() to side))
                        if (keys.shifts) { shiftKey = all[0]; all.subList(1, all.size - 1) } else all.dropLast(1)
                    }
                    views.forEachIndexed { i, v -> letters += v to made(i) }
                }
                lastRow(faceKey("?123", "Signs and numbers", Face.SIGNS))
            }
        }
    }
    private fun lastRow(first: Key) {
        val globe = Key(art = R.drawable.ic_globe, says = "Next language", kind = Key.Kind.TOOL) { to.nextLanguage() }
        row(listOfNotNull(first to 1.5f, (globe to 1f).takeIf { many }, letter(language.keys.comma) to 1f,
            Key(language.own, says = "Space", kind = Key.Kind.SPACE) { to.space() } to if (many) 4f else 5f,
            letter(language.keys.stop, listOf("?", "!", "-", "'", ":", "…", "@").let { if (language.keys.stop == ".") it else listOf(if (language.keys.comma == "،") "؟" else "?", "!", ".", ":", "…") }) to 1f, enterKey() to 1.5f))
    }

    /** The letter key that is down. It is typed when it is let go, or as soon as the next one goes down, so fast typing keeps its order. */
    private var pending: KeyView? = null
    private fun spot(v: View) = Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }
    private fun tick(v: View) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    internal inner class KeyView(k: Key, private val before: Float, private val after: Float) : View(context) {
        var key = k
            set(v) { field = v; contentDescription = v.says.ifEmpty { v.label }; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val cap = RectF()
        private var done = false
        private var x0 = 0f
        private var choosing = false
        private val hold = Runnable { held() }
        init { contentDescription = k.says.ifEmpty { k.label }; isClickable = true }

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
        override fun performClick(): Boolean { super.performClick(); key.act(); return true }

        private fun held() {
            when {
                key.kind == Key.Kind.DELETE -> { key.act(); postDelayed(hold, 55) }
                key.kind == Key.Kind.SPACE || key.art == R.drawable.ic_globe -> { done = true; tick(this); to.otherKeyboards() }
                key.held.isNotEmpty() && !plain -> { choosing = true; tick(this); bubble.choose(this, key.held) }
            }
        }
        fun finish() { if (!done) { done = true; removeCallbacks(hold); if (choosing) put(bubble.chosen) else key.act() }; let() }
        private fun put(s: String?) { if (s != null) to.put(s) }
        private fun let() { isPressed = false; choosing = false; removeCallbacks(hold); if (pending === this) pending = null; bubble.hide(this) }

        @SuppressLint("ClickableViewAccessibility") // a screen reader uses performClick
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pending?.finish()
                    pending = this; done = false; choosing = false; x0 = e.x; isPressed = true; tick(this)
                    if (key.kind == Key.Kind.DELETE) { done = true; key.act() }
                    else if (key.kind == Key.Kind.LETTER && !plain) bubble.preview(this)
                    postDelayed(hold, if (key.kind == Key.Kind.DELETE) 400L else if (key.kind == Key.Kind.SPACE) 600L else 320L)
                }
                MotionEvent.ACTION_MOVE ->
                    if (choosing) bubble.point(spot(this).left + e.x)
                    else if (key.kind == Key.Kind.SPACE) { // sliding on the space bar moves the cursor
                        val step = 11 * d; val n = ((e.x - x0) / step).toInt()
                        if (n != 0) { if (!done) { done = true; removeCallbacks(hold) }; x0 += n * step; tick(this); to.moveCursor(n) }
                    }
                MotionEvent.ACTION_UP -> finish()
                MotionEvent.ACTION_CANCEL -> let()
            }
            return true
        }
        override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(hold) }
        override fun setPressed(on: Boolean) { super.setPressed(on); invalidate() }

        override fun onDraw(c: Canvas) {
            val k = key
            cap.set(width * before + 2.5f * d, 4 * d, width * (1 - after) - 2.5f * d, height - 4 * d)
            val lit = k.art == R.drawable.ic_shift_on || k.art == R.drawable.ic_shift_lock
            p.color = when (k.kind) { Key.Kind.MAIN -> Ui.GOLD; Key.Kind.LETTER, Key.Kind.SPACE -> 0xFF352C6B.toInt(); else -> if (lit) Ui.CHOSEN else 0xFF211A4B.toInt() }
            val round = if (k.kind == Key.Kind.MAIN) 22 * d else 9 * d
            c.drawRoundRect(cap, round, round, p)
            if (isPressed) { p.color = 0x40FFFFFF; c.drawRoundRect(cap, round, round, p) }
            val cx = cap.centerX(); val cy = cap.centerY()
            if (k.art != 0) {
                val i = context.getDrawable(k.art)!!.mutate(); val h = (12 * d).toInt()
                i.setTint(if (k.kind == Key.Kind.MAIN) Ui.ON_GOLD else if (lit) Ui.MINT else Ui.WHITE)
                i.setBounds(cx.toInt() - h, cy.toInt() - h, cx.toInt() + h, cy.toInt() + h); i.draw(c); return
            }
            p.typeface = Typeface.DEFAULT
            p.color = if (k.kind == Key.Kind.SPACE) Ui.DIM else Ui.WHITE
            p.textSize = (if (k.kind == Key.Kind.LETTER) 23 else 14) * d
            val s = shown(k.label)
            p.measureText(s).let { w -> if (w > cap.width() - 4 * d) p.textSize *= (cap.width() - 4 * d) / w }
            c.drawText(s, cx, cy - (p.ascent() + p.descent()) / 2, p)
            if (k.hint.isNotEmpty() && !plain) { p.textSize = 10 * d; p.color = Ui.DIM; c.drawText(k.hint, cap.right - 7 * d, cap.top + 12 * d, p) }
        }
    }

    /** The letter above the finger, or the choices of a key that is held. It is drawn on top and never takes a touch. */
    private inner class Bubble(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val at = RectF()
        private var items = emptyList<String>()
        private var spot = 0
        private var from: KeyView? = null
        private var choice = false
        val chosen get() = items.getOrNull(spot)
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        private fun place(k: KeyView, wide: Float) {
            val mid = spot(k).exactCenterX()
            val top = spot(k).top - 46 * d
            val x = (mid - (if (choice) 21 * d else wide / 2)).coerceIn(4 * d, (width - wide - 4 * d).coerceAtLeast(4 * d))
            at.set(x, top.coerceAtLeast(0f), x + wide, top.coerceAtLeast(0f) + 50 * d)
        }
        fun preview(k: KeyView) { from = k; choice = false; items = listOf(k.key.label); spot = -1; place(k, 46 * d); invalidate() }
        fun choose(k: KeyView, s: List<String>) {
            from = k; choice = true; items = s.take(((width - 8 * d) / (42 * d)).toInt().coerceAtLeast(1)); place(k, items.size * 42 * d)
            spot = -1; point(spot(k).exactCenterX())
            items = items.drop(1).toMutableList().apply { add(spot, s[0]) } // the first choice is the one under the finger
        }
        fun point(x: Float) { val n = ((x - at.left) / (42 * d)).toInt().coerceIn(0, items.lastIndex); if (n != spot) { spot = n; invalidate() } }
        fun hide(k: KeyView? = null) { if (k != null && k !== from) return; from = null; items = emptyList(); invalidate() }

        override fun onDraw(c: Canvas) {
            if (from == null) return
            p.style = Paint.Style.FILL; p.color = 0xFF4A3F94.toInt(); c.drawRoundRect(at, 14 * d, 14 * d, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Ui.EDGE; c.drawRoundRect(at, 14 * d, 14 * d, p)
            p.style = Paint.Style.FILL
            val w = at.width() / items.size
            items.forEachIndexed { i, s ->
                val x = at.left + w * (i + .5f)
                if (i == spot) { p.color = Ui.MINT; c.drawRoundRect(x - w / 2 + 3 * d, at.top + 4 * d, x + w / 2 - 3 * d, at.bottom - 4 * d, 10 * d, 10 * d, p) }
                p.color = if (i == spot) Ui.ON_GOLD else Color.WHITE; p.textSize = (if (choice) 21 else 27) * d
                val t = shown(s); p.measureText(t).let { if (it > w - 6 * d) p.textSize *= (w - 6 * d) / it }
                c.drawText(t, x, at.centerY() - (p.ascent() + p.descent()) / 2, p)
            }
        }
    }

    // ---------- emoji ----------
    private fun emoji() {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val grid = GridView(context).apply { numColumns = 8; isVerticalScrollBarEnabled = false; selector = android.graphics.drawable.ColorDrawable(0) }
        col.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        val tabs = LinearLayout(context).apply { layoutDirection = LAYOUT_DIRECTION_LTR }
        col.addView(tabs, LinearLayout.LayoutParams(-1, px(44f)))
        body.addView(col, LayoutParams(-1, -1))
        fun fill() {
            val recent = Emoji.recent(context); val groups = listOf(recent) + Emoji.groups
            val all = groups.flatten()
            grid.adapter = object : BaseAdapter() {
                override fun getCount() = all.size
                override fun getItem(i: Int) = all[i]
                override fun getItemId(i: Int) = i.toLong()
                override fun getView(i: Int, old: View?, parent: ViewGroup?) = ((old as? TextView) ?: TextView(context).apply {
                    textSize = 25f; gravity = Gravity.CENTER; setTextColor(-1); layoutParams = android.widget.AbsListView.LayoutParams(-1, px(48f))
                }).apply { text = all[i]; setOnClickListener { tick(this); Emoji.used(context, all[i]); to.put(all[i]) } }
            }
            tabs.removeAllViews()
            tabs.addView(KeyView(faceKey("ABC", "Letters", Face.LETTERS), 0f, 0f), LinearLayout.LayoutParams(0, -1, 1.6f))
            var start = 0
            groups.forEachIndexed { i, g ->
                val at = start; start += g.size
                if (g.isNotEmpty()) tabs.addView(TextView(context).apply {
                    text = if (i == 0) "🕘" else g[0]; contentDescription = if (i == 0) "Recently used" else Emoji.NAMES[i - 1]; textSize = 17f; gravity = Gravity.CENTER; setTextColor(-1)
                    setOnClickListener { tick(this); grid.setSelection(at) }
                }, LinearLayout.LayoutParams(0, -1, 1f))
            }
            tabs.addView(KeyView(deleteKey(), 0f, 0f), LinearLayout.LayoutParams(0, -1, 1.6f))
        }
        Emoji.load(context) { if (grid.parent === col && face == Face.EMOJI) fill() }
    }

    // ---------- listening ----------
    private fun voice() {
        fun side(vararg v: Pair<Key, Int>) = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM
            for ((k, h) in v) addView(KeyView(k, 0f, 0f), LinearLayout.LayoutParams(-1, h))
        }
        val middle = FrameLayout(context).apply { clipChildren = false }
        val big = OrbView(context).apply { isFocusable = true; contentDescription = "Speak to type"; setOnClickListener { tick(this); poke(); to.speak() } }
        middle.addView(big, LayoutParams(-1, px(ROW * 4 - 44)))
        val s = TextView(context).apply {
            textSize = 15f; setTextColor(Ui.WHITE); gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        middle.addView(s, LayoutParams(-1, px(44f), Gravity.BOTTOM))
        val h = px(ROW)
        body.addView(LinearLayout(context).apply {
            layoutDirection = LAYOUT_DIRECTION_LTR
            addView(side(letter(language.keys.comma) to h, letter(language.keys.stop) to h, faceKey("ABC", "Letters", Face.LETTERS) to h), LinearLayout.LayoutParams(px(60f), -1))
            addView(middle, LinearLayout.LayoutParams(0, -1, 1f))
            addView(side(Key(art = R.drawable.ic_backspace, says = "Delete the last word", kind = Key.Kind.TOOL) { to.deleteWord() } to h,
                Key("␣", says = "Space", kind = Key.Kind.TOOL) { to.space() } to h, enterKey() to h), LinearLayout.LayoutParams(px(60f), -1))
        }, LayoutParams(-1, -1))
        orb = big; words = s
    }
    fun say(s: String) { words?.text = s }
    fun listening(on: Boolean) {
        orb?.doing = if (on) OrbView.Doing.LISTENING else OrbView.Doing.IDLE
        orb?.contentDescription = if (on) "Stop listening" else "Speak to type"; orb?.loudness = 0f; keepScreenOn = on
    }
    fun finishing() { orb?.doing = OrbView.Doing.THINKING }
    fun loud(v: Float) { orb?.loudness = v }

    companion object {
        const val ROW = 54f
        /** A mark that sits on a letter gets a circle to sit on, and the invisible one a name. */
        internal fun shown(s: String) = when {
            s == "\u200C" -> "نیم"
            s.length == 1 && Character.getType(s[0]).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt() } -> "\u25CC$s"
            else -> s
        }
    }
}

/** The emoji that this phone can draw, and the ones used last. */
internal object Emoji {
    val NAMES = listOf("Smileys", "People", "Animals and nature", "Food and drink", "Travel", "Activities", "Objects", "Symbols", "Flags")
    var groups = emptyList<List<String>>(); private set
    private fun prefs(c: Context) = (c.applicationContext as App).prefs

    fun load(c: Context, then: () -> Unit) {
        if (groups.isNotEmpty()) return then()
        val app = c.applicationContext; val main = android.os.Handler(android.os.Looper.getMainLooper())
        thread(name = "emoji") {
            val p = Paint()
            val all = app.assets.open("keyboard/emoji.txt").bufferedReader().readLines().map { l -> l.split(' ').filter { p.hasGlyph(it) } }
            main.post { groups = all; then() }
        }
    }
    fun recent(c: Context) = prefs(c).getString("recentEmoji", "")!!.split(' ').filter { it.isNotEmpty() }
    fun used(c: Context, e: String) = prefs(c).edit().putString("recentEmoji", (listOf(e) + (recent(c) - e)).take(24).joinToString(" ")).apply()
}

/** The small orb that starts listening. */
@SuppressLint("ViewConstructor")
internal class OrbKey(ctx: Context, tap: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private fun pic(id: Int) = android.graphics.BitmapFactory.decodeResource(resources, id, android.graphics.BitmapFactory.Options().apply { inScaled = false; inSampleSize = 2 })
    private val calm = pic(R.drawable.orb_calm); private val glass = pic(R.drawable.orb_glass)
    private val mic = ctx.getDrawable(R.drawable.ic_mic)!!.mutate()
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    init {
        contentDescription = "Speak to type"; setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CONFIRM); tap() }
        foreground = RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, null)
    }
    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = height / 2f; val r = 19 * d; val h = (10 * d).toInt()
        box.set(x - r, y - r, x + r, y + r)
        c.drawBitmap(calm, null, box, p); c.drawBitmap(glass, null, box, p)
        mic.setTint(Ui.WHITE); mic.setBounds(x.toInt() - h, y.toInt() - h, x.toInt() + h, y.toInt() + h); mic.draw(c)
    }
}
