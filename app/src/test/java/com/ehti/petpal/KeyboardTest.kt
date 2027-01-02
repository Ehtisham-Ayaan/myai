package com.ehti.petpal

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Presses the keys of the real keyboard view. With SHOTS set to a folder it also saves pictures there. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w420dp-h933dp-480dpi")
class KeyboardTest {
    private class Hands : Typing {
        val did = ArrayList<String>()
        override fun put(s: String) { did += s }
        override fun space() { did += "space" }
        override fun enter() { did += "enter" }
        override fun delete() { did += "delete" }
        override fun deleteWord() { did += "word" }
        override fun moveCursor(by: Int) { did += "move $by" }
        override fun pick(suggestion: String) { did += "pick $suggestion" }
        override fun speak() { did += "speak" }
        override fun face(f: Face) { did += "$f" }
        override fun shift() { did += "shift" }
        override fun language(l: Language) { did += l.name }
        override fun nextLanguage() { did += "next" }
        override fun languages() { did += "languages" }
        override fun otherKeyboards() { did += "others" }
    }
    private val hands = Hands()
    private val app = org.robolectric.RuntimeEnvironment.getApplication()
    private val board by lazy { Robolectric.buildActivity(android.app.Activity::class.java).setup().get().let { a -> KeyboardView(a, hands).also { a.setContentView(it, ViewGroup.LayoutParams(1260, -2)) } } }
    private val three = listOf("en-US", "ur-PK", "hi-IN").map(Language::of)

    @Before fun still() { ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, 0f) }

    private fun open(f: Face, tag: String = "en-US", languages: List<Language> = three, listen: Boolean = true, plain: Boolean = false) {
        board.prepare(f, Language.of(tag), languages, R.drawable.ic_enter to "New line", listen, plain); lay()
    }
    private fun lay() {
        board.measure(View.MeasureSpec.makeMeasureSpec(1260, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2800, View.MeasureSpec.AT_MOST)) // Android offers a keyboard the whole screen
        board.layout(0, 0, board.measuredWidth, board.measuredHeight)
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun key(name: String) = all(board).first { it is KeyboardView.KeyView && it.contentDescription == name } as KeyboardView.KeyView
    private fun touch(v: View, what: Int, x: Float = v.width / 2f) { val t = SystemClock.uptimeMillis(); MotionEvent.obtain(t, t, what, x, v.height / 2f, 0).let { v.dispatchTouchEvent(it); it.recycle() } }
    private fun tap(name: String) { touch(key(name), MotionEvent.ACTION_DOWN); touch(key(name), MotionEvent.ACTION_UP) }
    private fun shot(name: String) {
        val to = System.getenv("SHOTS") ?: return
        repeat(8) { Thread.sleep(60); ShadowLooper.idleMainLooper() }; lay()
        val b = Bitmap.createBitmap(board.width, board.height, Bitmap.Config.ARGB_8888); board.draw(Canvas(b))
        File(to, "kb-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun isOnlyAsTallAsItsKeys() {
        for (f in Face.entries) { open(f); assertTrue("$f ${board.height}", board.height in 600..1100) }
    }

    @Test fun typesInOrderEvenWhenKeysOverlap() {
        open(Face.LETTERS)
        val t = key("t"); val h = key("h")
        touch(t, MotionEvent.ACTION_DOWN); touch(h, MotionEvent.ACTION_DOWN); touch(h, MotionEvent.ACTION_UP); touch(t, MotionEvent.ACTION_UP)
        tap("Space"); tap("New line"); tap("Signs and numbers"); tap("Next language")
        assertEquals(listOf("t", "h", "space", "enter", "SIGNS", "next"), hands.did)
    }

    @Test fun shiftGivesCapitals() {
        open(Face.LETTERS); board.shift = 1
        tap("Q"); assertEquals(listOf("Q"), hands.did)
        board.shift = 0; tap("q"); assertEquals("q", hands.did.last())
        open(Face.LETTERS, "ur-PK"); tap("ر"); board.shift = 1; tap("ڑ"); assertEquals(listOf("ر", "ڑ"), hands.did.takeLast(2))
    }

    @Test fun holdingOffersMoreLetters() {
        open(Face.LETTERS)
        val e = key("e")
        touch(e, MotionEvent.ACTION_DOWN); ShadowLooper.idleMainLooper(330, java.util.concurrent.TimeUnit.MILLISECONDS); shot("held")
        touch(e, MotionEvent.ACTION_UP); assertEquals(listOf("3"), hands.did) // the sign in the corner of the key
        touch(e, MotionEvent.ACTION_DOWN); ShadowLooper.idleMainLooper(330, java.util.concurrent.TimeUnit.MILLISECONDS)
        touch(e, MotionEvent.ACTION_MOVE, e.width / 2f + 42 * 3f); touch(e, MotionEvent.ACTION_UP); assertEquals("é", hands.did.last())
    }

    @Test fun deleteRepeatsAndSpaceMovesTheCursor() {
        open(Face.LETTERS)
        touch(key("Delete"), MotionEvent.ACTION_DOWN); ShadowLooper.idleMainLooper(600, java.util.concurrent.TimeUnit.MILLISECONDS); touch(key("Delete"), MotionEvent.ACTION_UP)
        val n = hands.did.size; assertTrue("$n", n in 4..6)
        ShadowLooper.idleMainLooper(600, java.util.concurrent.TimeUnit.MILLISECONDS); assertEquals(n, hands.did.size)
        hands.did.clear(); val s = key("Space"); touch(s, MotionEvent.ACTION_DOWN); touch(s, MotionEvent.ACTION_MOVE, s.width / 2f - 70f); touch(s, MotionEvent.ACTION_UP)
        assertEquals(listOf("move -2"), hands.did)
    }

    @Test fun passwordsGetNoOrbAndNoPopUps() {
        open(Face.LETTERS, listen = false, plain = true)
        assertFalse(all(board).any { it is OrbKey }); tap("a"); assertEquals(listOf("a"), hands.did); shot("password")
    }

    @Test fun everyLanguageHasWorkingKeys() {
        for (l in Language.ALL) {
            val k = l.keys
            assertEquals(l.name, 3, k.low.size)
            for (on in listOf(false, true)) for (r in 0..2) for (i in k.low[r].indices) { assertTrue(l.name, k.letter(r, i, on).isNotBlank()); k.held(r, i, on).forEach { assertTrue("${l.name} ${k.low[r][i]}", it.isNotEmpty()) } }
            assertEquals(l.name, k.low.flatten().distinct().size, k.low.flatten().size)
            assertTrue(l.name, k.low.maxOf { it.size } <= 12)
            open(Face.LETTERS, l.tag, listOf(l))
        }
        assertEquals(Language.ALL.size, Language.ALL.map { it.tag }.distinct().size)
        assertEquals("İ", Language.of("tr-TR").keys.let { it.letter(1, it.low[1].indexOf("i"), true) })
    }

    @Test fun faces() {
        open(Face.LETTERS); board.suggest(listOf("there", "their", "three")); shot("english")
        all(board).filterIsInstance<TextView>().first { "${it.text}" == "their" }.performClick(); assertEquals(listOf("pick their"), hands.did)
        for ((n, t) in listOf("urdu" to "ur-PK", "hindi" to "hi-IN", "russian" to "ru-RU", "arabic" to "ar")) { open(Face.LETTERS, t); shot(n); open(Face.LETTERS, t); board.shift = 1; shot("$n-shift") }
        open(Face.SIGNS); shot("signs"); open(Face.PHONE, listen = false); shot("phone")
        open(Face.EMOJI); repeat(20) { Thread.sleep(50); ShadowLooper.idleMainLooper() }; assertEquals(9, Emoji.groups.size); shot("emoji")
        open(Face.VOICE, "ur-PK"); board.listening(true); board.say("Listening. Tap the orb when you're done."); board.loud(.7f); shot("voice")
        all(board).first { it.contentDescription == "Hindi" }.performClick(); assertEquals("Hindi", hands.did.last())
    }

    @Test fun enterKeyFollowsTheApp() {
        fun name(o: Int) = OrbKeyboard.enterKey(EditorInfo().apply { imeOptions = o; inputType = InputType.TYPE_CLASS_TEXT }).second
        assertEquals("Send", name(EditorInfo.IME_ACTION_SEND)); assertEquals("New line", name(EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION))
    }

    @Test fun findsTheLastWord() { assertEquals("don't", wordAtEnd("I don't")); assertEquals("", wordAtEnd("I ")); assertEquals("हिन्दी", wordAtEnd("मैं हिन्दी")) }

    @Test fun chineseHasNoSpaces() {
        assertEquals("你好", fitted("你好", "早上", "")); assertEquals(" hello", fitted("hello", "ok", "", false))
        val h = HeardWords(); h.take("""[{"type":"commit","words":[{"text":"你好。"},{"text":"今天"}]}]"""); assertEquals("你好。今天", h.text)
    }

    @Test fun remembersLanguages() {
        val pet = Pet((app as App).prefs)
        assertEquals(listOf("English"), pet.keyboardLanguages.map { it.name })
        pet.keyboardLanguages = three; pet.keyboardLanguage = three[2]; assertEquals("Hindi", pet.keyboardLanguage.name)
        pet.keyboardLanguages = three.take(2); assertEquals("English", pet.keyboardLanguage.name)
    }

    // ---- the service with a real text box ----
    private val field by lazy { android.widget.EditText(app) }
    private fun service(kind: Int, options: Int = 0): OrbKeyboard {
        val s = Robolectric.buildService(OrbKeyboard::class.java).create().get()
        s.onCreateInputView()
        fun set(n: String, v: Any?) = android.inputmethodservice.InputMethodService::class.java.getDeclaredField(n).apply { isAccessible = true }.set(s, v)
        field.inputType = kind
        val box = EditorInfo().apply { inputType = kind; imeOptions = options }
        set("mStartedInputConnection", object : android.view.inputmethod.BaseInputConnection(field, true) {
            override fun getEditable() = field.text
            override fun performEditorAction(a: Int) = true.also { hands.did += "action $a" }
        }); set("mInputEditorInfo", box)
        s.onStartInputView(box, false)
        return s
    }
    private val sentence = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE

    @Test fun serviceTypes() {
        val s = service(sentence)
        assertEquals(1, s.board!!.shift) // a capital to start with
        s.put("H"); assertEquals(0, s.board!!.shift); s.put("i"); s.space(); s.space(); assertEquals("Hi. ", "${field.text}")
        s.shift(); assertEquals(1, s.board!!.shift); s.shift(); assertEquals(2, s.board!!.shift); s.put("A"); assertEquals(2, s.board!!.shift)
        s.deleteWord(); assertEquals("Hi. ", "${field.text}")
        s.pick("old"); assertEquals("Hi. old ", "${field.text}".replace("  ", " "))
    }
    @Test fun serviceFollowsTheBox() {
        assertEquals(Face.PHONE, service(InputType.TYPE_CLASS_PHONE).board!!.face)
        val p = service(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD); p.speak(); assertEquals(Face.LETTERS, p.board!!.face)
        val s = service(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND); s.enter(); assertEquals(listOf("action 4"), hands.did)
        Pet((app as App).prefs).keyboardLanguages = three
        s.nextLanguage(); assertEquals("Urdu", Pet(app.prefs).keyboardLanguage.name)
        s.face(Face.VOICE); s.language(three[2]); assertEquals(Face.VOICE, s.board!!.face); assertEquals("Hindi", Pet(app.prefs).keyboardLanguage.name)
    }
}
