package com.ehti.petpal

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.Button

/** The app's colours. Text colours keep at least 4.5:1 contrast on [CARD] and on the night sky. */
internal object Ui {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val DIM = 0xFFC9C4E8.toInt()
    const val HINT = 0xFF9F99C4.toInt()
    const val GOLD = 0xFFFFD98A.toInt()      // the one main action on a screen
    const val ON_GOLD = 0xFF1B1140.toInt()
    const val MINT = 0xFF7DFFD6.toInt()      // on, chosen, listening
    const val DANGER = 0xFFFFA3AE.toInt()
    const val CARD = 0xCC17113C.toInt()
    const val WELL = 0xB30B0922.toInt()      // boxes to type in, inside a card
    const val LINE = 0x4DA79BEA
    const val EDGE = 0xFF9288D2.toInt()      // the outline of something to tap
    const val CHOSEN = 0xFF4A3F94.toInt()
    const val RIPPLE = 0x33FFFFFF
    const val PAGE = 0xF20B0922.toInt()
}

/** The big round button. Its ring follows the orb's mood, and swells with the person's voice. */
internal class TalkButton(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val mic = ctx.getDrawable(R.drawable.ic_mic)!!.mutate()
    private val stop = ctx.getDrawable(R.drawable.ic_stop)!!.mutate()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var live = false
        set(v) { field = v; contentDescription = if (v) "Stop talking" else "Talk"; invalidate() }
    var glow = Ui.GOLD
        set(v) { field = v; invalidate() }
    /** From 0 to 1. */
    var loudness = 0f
        set(v) { field += (v - field) * .5f; invalidate() }

    init {
        isClickable = true; isFocusable = true; live = false
        val round = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(-1) }
        foreground = RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, round)
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((SIZE * d).toInt(), (SIZE * d).toInt())
    override fun setEnabled(on: Boolean) { super.setEnabled(on); alpha = if (on) 1f else .5f }

    override fun onDraw(c: Canvas) {
        val m = width / 2f
        val r = 36 * d
        val ring = if (live) glow else Ui.GOLD
        p.style = Paint.Style.FILL; p.color = ring; p.alpha = 40
        c.drawCircle(m, m, r + (5 + if (live) 7 * loudness else 0f) * d, p)
        p.color = if (live) 0xFF17113C.toInt() else Ui.GOLD
        c.drawCircle(m, m, r, p)
        if (live) { p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * d; p.color = ring; c.drawCircle(m, m, r - d, p) }
        val icon: Drawable = if (live) stop else mic
        val half = (15 * d).toInt()
        icon.setTint(if (live) Ui.WHITE else Ui.ON_GOLD)
        icon.setBounds((m - half).toInt(), (m - half).toInt(), (m + half).toInt(), (m + half).toInt())
        icon.draw(c)
    }
    private companion object { const val SIZE = 96 }
}

/** How full the model's memory for this chat is, as a small ring. */
internal class TokenRing(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    var part = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    override fun onDraw(c: Canvas) {
        val e = 2 * d
        p.color = Ui.LINE; c.drawArc(e, e, width - e, height - e, 0f, 360f, false, p)
        p.color = Ui.MINT; c.drawArc(e, e, width - e, height - e, -90f, 360 * part, false, p)
    }
}
