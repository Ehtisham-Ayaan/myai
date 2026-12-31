package com.ehti.petpal

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.view.Choreographer
import android.view.View
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** What the pet can feel. The model picks one at the start of each reply. */
enum class Feeling(val art: Int, val glow: Int) {
    CALM(R.drawable.orb_calm, 0xFF78A5FF.toInt()),
    HAPPY(R.drawable.orb_happy, 0xFFFFB04E.toInt()), EXCITED(R.drawable.orb_happy, 0xFFFFC65C.toInt()),
    LOVE(R.drawable.orb_love, 0xFFFF6FA0.toInt()), SHY(R.drawable.orb_love, 0xFFFF9AB8.toInt()),
    CURIOUS(R.drawable.orb_think, 0xFFE07BF0.toInt()), SAD(R.drawable.orb_sad, 0xFF5570C8.toInt()),
    ANGRY(R.drawable.orb_angry, 0xFFFF4A3A.toInt()), SLEEPY(R.drawable.orb_sad, 0xFF6F93E0.toInt());
    companion object {
        fun of(s: String) = entries.firstOrNull { it.name.equals(s.trim(), true) } ?: when (s.trim().lowercase()) {
            "sympathetic", "worried", "concerned", "gentle", "lonely" -> SAD
            "playful", "cheeky", "proud", "amused" -> HAPPY
            "surprised", "confused", "thoughtful" -> CURIOUS
            "tired" -> SLEEPY
            else -> null
        }
    }
}

/**
 * The living orb. It only moves a few ready-made pictures around on the graphics chip, at most 60 times
 * a second, and stops completely when it can't be seen, so the language model keeps the processor.
 */
class OrbView(ctx: Context) : View(ctx), Choreographer.FrameCallback {
    enum class Doing { IDLE, LISTENING, THINKING, SPEAKING }

    var doing = Doing.IDLE
        set(v) { if (v != field) { field = v; paint(); if (v == Doing.LISTENING) squash.v += 2f; nextWhim = clock + 2.5f } }
    var feeling = Feeling.CALM
        set(v) { field = v; paint(); act(v) }
    /** How loud the person is, from 0 to 1. */
    var loudness = 0f

    /** A value that springs toward its goal. */
    private class Spring(var x: Float, val stiff: Float, val damp: Float) {
        var goal = x; var v = 0f
        fun step(dt: Float) { v += ((goal - x) * stiff - v * damp) * dt; x += v * dt }
    }
    private val px = Spring(0f, 14f, 5f)
    private val py = Spring(0f, 14f, 5f)
    private val size = Spring(1f, 60f, 8f)
    private val squash = Spring(0f, 170f, 9f)
    private val hop = Spring(0f, 90f, 6f)
    private val springs = arrayOf(px, py, size, squash, hop)
    private var spin = 0f
    private var spinSpeed = 10f
    private var spinKick = 0f
    private var shake = 0f
    private var beat = 0f
    private var loud = 0f
    private var clock = 0f
    private var nextWhim = 4f
    private var hopsLeft = 0
    private var nextHop = 0f
    private var last = 0L
    private var running = false

    /** The pictures are read on their own thread. Until one is ready it is simply not drawn. */
    private val pics = ConcurrentHashMap<Int, Bitmap>()
    init {
        thread(name = "orb-pictures", isDaemon = true) {
            val first = listOf(R.drawable.orb_calm, R.drawable.orb_halo, R.drawable.orb_glass, R.drawable.orb_stars)
            val how = BitmapFactory.Options().apply { inScaled = false }
            for (id in (first + Feeling.entries.map { it.art }).distinct()) {
                BitmapFactory.decodeResource(resources, id, how)?.let { pics[id] = it; postInvalidate() }
            }
        }
    }
    private fun Canvas.pic(id: Int, box: RectF, paint: Paint) { pics[id]?.let { drawBitmap(it, null, box, paint) } }
    private var now = R.drawable.orb_calm
    private var was = now
    private var glowNow = Feeling.CALM.glow
    private var glowWas = glowNow
    private var mix = 1f
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint(Paint.FILTER_BITMAP_FLAG)
    private var haloTint = 0
    private val box = RectF()

    private fun paint() {
        val art = when (doing) { Doing.LISTENING -> R.drawable.orb_listen; Doing.THINKING -> R.drawable.orb_think; else -> feeling.art }
        glowWas = blend(glowWas, glowNow, mix)
        glowNow = when (doing) { Doing.LISTENING -> 0xFF4FF0C8.toInt(); Doing.THINKING -> 0xFFE07BF0.toInt(); else -> feeling.glow }
        was = now; now = art
        mix = 0f
        if (!running) { mix = 1f; invalidate() }
    }

    /** Show a feeling with the whole body. */
    private fun act(f: Feeling) {
        nextWhim = clock + 5f
        when (f) {
            Feeling.HAPPY -> hops(2)
            Feeling.EXCITED -> { hops(4); spinKick = 420f }
            Feeling.LOVE -> { beat = 4f; near(0f, .05f, 1.12f) }
            Feeling.SHY -> near(if (Random.nextBoolean()) .22f else -.22f, .12f, .8f)
            Feeling.CURIOUS -> { near(Random.nextFloat() * .2f - .1f, 0f, 1.16f); spinKick = 90f }
            Feeling.SAD -> near(0f, .16f, .86f)
            Feeling.ANGRY -> { shake = 1f; near(0f, 0f, 1.12f) }
            Feeling.SLEEPY -> near(0f, .1f, .9f)
            Feeling.CALM -> near(0f, 0f, 1f)
        }
    }
    private fun near(x: Float, y: Float, s: Float) { px.goal = x; py.goal = y; size.goal = s }
    private fun hops(n: Int) { hopsLeft = n; nextHop = clock; size.goal = 1.04f; py.goal = 0f }

    fun poke() { squash.v += 3.2f; spinKick += 160f }

    /** Left alone, it does whatever it likes. */
    private fun whim() {
        nextWhim = clock + 2.5f + Random.nextFloat() * 5f
        if (doing == Doing.LISTENING) return near(0f, 0f, 1.08f) // it holds still to listen closely
        if (doing == Doing.THINKING) { spinKick = 120f; return near(Random.nextFloat() * .24f - .12f, -.05f, .97f) }
        when (Random.nextInt(8)) {
            0, 1, 2 -> near(Random.nextFloat() * .5f - .25f, Random.nextFloat() * .26f - .13f, .9f + Random.nextFloat() * .16f)
            3 -> hops(1 + Random.nextInt(2))
            4 -> spinKick = if (Random.nextBoolean()) 500f else -500f
            5 -> near(0f, .04f, 1.2f)                   // comes up close to look at you
            6 -> { squash.v += 2.6f; near(0f, 0f, 1f) } // a little jelly wobble
            7 -> near(if (Random.nextBoolean()) .3f else -.3f, -.12f, .72f) // drifts far off
        }
    }

    private fun step(dt: Float) {
        clock += dt
        if (clock >= nextWhim) whim()
        if (hopsLeft > 0 && clock >= nextHop) { hopsLeft--; nextHop = clock + .5f; hop.v -= 1.7f; squash.v -= 1.8f }
        loud += ((if (doing == Doing.LISTENING) loudness else 0f) - loud) * min(1f, dt * 14)
        for (s in springs) s.step(dt)
        spinKick *= .25f.pow(dt)
        val pace = when (doing) { Doing.THINKING -> 70f; Doing.SPEAKING -> 26f; Doing.LISTENING -> 16f; else -> if (feeling == Feeling.SLEEPY) 5f else 11f }
        spinSpeed += (pace - spinSpeed) * min(1f, dt * 3)
        spin = (spin + (spinSpeed + spinKick) * dt) % 360f
        shake = max(0f, shake - dt * .8f)
        beat = max(0f, beat - dt)
        mix = min(1f, mix + dt * 2.6f)
    }

    override fun doFrame(t: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        val dt = (t - last) / 1e9f
        if (last != 0L && dt < 1 / 70f) return // 60 frames a second is plenty, also on a 120 Hz screen
        last = t
        step(min(dt, 1 / 30f))
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w == 0f || h == 0f) return
        val base = min(w * .29f, h * .30f)
        var s = size.x + sin(clock * 1.5f) * .012f + loud * .16f
        // Two overlapping rhythms look like speech without having to analyse the sound.
        if (doing == Doing.SPEAKING) s += .045f * abs(sin(clock * 9.1f) * sin(clock * 3.7f + 1))
        if (beat > 0) s += .07f * sin(clock * 2 * PI.toFloat() * 1.3f).coerceAtLeast(0f).pow(6)
        val cy = (h / 2 + (py.x + sin(clock * 1.1f) * .022f + hop.x) * h).coerceIn(base * .9f, h - base * .8f)
        val r = base * s.coerceIn(.5f, 1.5f)
        val side = min(r * 1.1f, w / 2)
        val cx = (w / 2 + (px.x + sin(clock * .7f) * .02f + sin(clock * 55f) * .035f * shake) * w).coerceIn(side, w - side)
        c.save()
        c.translate(cx, cy)

        val tint = blend(glowWas, glowNow, mix)
        if (tint != haloTint) { haloTint = tint; halo.colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN) }
        val g = r * (1.96f + loud * .5f + .06f * sin(clock * 2.1f))
        halo.alpha = (205 + 50 * loud).toInt().coerceAtMost(255)
        box.set(-g, -g, g, g)
        c.pic(R.drawable.orb_halo, box, halo)

        val q = squash.x.coerceIn(-.22f, .22f)
        c.scale(1 + q, 1 - q)
        box.set(-r, -r, r, r)
        c.save(); c.rotate(spin)
        if (mix < 1f) { p.alpha = 255; c.pic(was, box, p) }
        p.alpha = (255 * mix).toInt(); c.pic(now, box, p)
        c.restore()
        c.save(); c.rotate(-spin)
        p.alpha = (190 + 65 * sin(clock * 2.6f)).toInt().coerceIn(0, 255)
        c.pic(R.drawable.orb_stars, box, p)
        c.restore()
        p.alpha = 255; c.pic(R.drawable.orb_glass, box, p)
        c.restore()
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun m(x: Int, y: Int) = (x + (y - x) * t).toInt()
        return Color.rgb(m(Color.red(a), Color.red(b)), m(Color.green(a), Color.green(b)), m(Color.blue(a), Color.blue(b)))
    }

    override fun onVisibilityAggregated(on: Boolean) {
        super.onVisibilityAggregated(on)
        val go = on && ValueAnimator.areAnimatorsEnabled() // respects the phone's "remove animations" setting
        if (go == running) return
        running = go; last = 0
        if (go) Choreographer.getInstance().postFrameCallback(this) else Choreographer.getInstance().removeFrameCallback(this)
    }
}
