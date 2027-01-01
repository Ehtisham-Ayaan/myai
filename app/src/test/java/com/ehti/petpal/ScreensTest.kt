package com.ehti.petpal

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.RandomAccessFile

/**
 * Opens the screens and checks that everything to tap is big enough and has a name.
 * With SHOTS set to a folder it also saves pictures there. Home needs the native library, so it is
 * only opened when java.library.path has a libpetpal for this computer.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w420dp-h933dp-480dpi")
class ScreensTest {
    private val app get() = RuntimeEnvironment.getApplication() as App
    private val shots: String? = System.getenv("SHOTS")
    private var tag = "v40"

    @Before fun still() { ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, 0f) }

    private fun open() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private fun call(o: Any, m: String, vararg args: Any?) = o.javaClass.declaredMethods.first { it.name == m }.apply { isAccessible = true }.invoke(o, *args)
    private fun all(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun look(a: MainActivity, name: String) {
        val v = a.window.decorView
        repeat(if (shots != null) 12 else 2) { Thread.sleep(100); ShadowLooper.idleMainLooper() } // the orb's pictures load on their own thread
        if (shots != null) {
            fun save(n: String) {
                val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
                File(shots, "$tag-$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            save(name)
            all(v).filterIsInstance<ScrollView>().lastOrNull()?.let { s ->
                var i = 2
                while (s.canScrollVertically(1) && i < 6) { s.scrollBy(0, s.height * 9 / 10); save("$name-${i++}") }
                s.scrollTo(0, 0)
            }
        }
        val px = a.resources.displayMetrics.density
        for (t in all(v).filter { it.isClickable && it.hasOnClickListeners() || it is EditText || it is android.widget.CompoundButton }) {
            val what = t.contentDescription ?: (t as? TextView)?.let { it.text.ifEmpty { it.hint } } ?: (t as? ViewGroup)?.let { g -> all(g).filterIsInstance<TextView>().firstOrNull()?.text }
            assertTrue("$name: something to tap has no name: $t", !what.isNullOrBlank())
            assertTrue("$name: \"$what\" is ${t.width / px} by ${t.height / px}", t.width >= 48 * px - 1 && t.height >= 48 * px - 1)
        }
        for (t in all(v).filterIsInstance<TextView>().filter { it !is EditText && it.maxLines > 2 && it.layout != null })
            assertTrue("$name: \"${t.text}\" is cut off", t.layout.height + t.compoundPaddingTop + t.compoundPaddingBottom <= t.height + 2)
    }

    private fun needsHome() {
        val native = runCatching { System.loadLibrary("petpal") }.isSuccess
        assumeTrue("no libpetpal for this computer", native)
        app.applicationInfo.nativeLibraryDir = "/none"
        RandomAccessFile(app.model.fileOf(Model.DEFAULT), "rw").use { it.setLength(Model.DEFAULT.size) } // an empty file that takes no space
    }

    private fun tour() {
        look(open(), "setup")
        needsHome()
        val h = open()
        look(h, "home")
        call(h, "answer", "Tell me a short story"); look(h, "reply")
        val talking = Class.forName("com.ehti.petpal.MainActivity\$Mood").enumConstants.first { "$it" == "LISTEN" }
        MainActivity::class.java.getDeclaredField("live").apply { isAccessible = true }.set(h, true)
        call(h, "show", talking); look(h, "listening"); call(h, "stopLive")
        call(h, "startTyping"); look(h, "typing"); call(h, "stopTyping")
        call(h, "openSettings"); look(h, "settings")
        call(h, "openModels"); look(h, "models"); call(h, "closeModels"); call(h, "openLanguages"); look(h, "languages"); call(h, "closeLanguages"); call(h, "closeSettings")
        call(h, "openSms", SmsDraft(phone = "+12025550100", message = "On my way", everyMinutes = 5, forMinutes = 30)); look(h, "sms")
    }

    /** The words on the screen now. */
    private fun words(a: MainActivity): List<String> { ShadowLooper.idleMainLooper(); return all(a.window.decorView).filterIsInstance<TextView>().map { "${it.text}" } }

    @Suppress("DEPRECATION")
    @Test fun backAndRefusedMicrophone() {
        needsHome()
        val h = open()
        fun back(open: String, gone: String) { call(h, open); assertTrue(gone in words(h)); h.onBackPressed(); assertTrue("back leaves $gone", gone !in words(h)) }
        back("openSettings", "Its memory")
        call(h, "openSms", SmsDraft()); assertTrue("When to send" in words(h)); h.onBackPressed(); assertTrue("When to send" !in words(h))
        call(h, "startTyping"); assertTrue("Texts" !in words(h)); h.onBackPressed(); assertTrue("Texts" in words(h))
        h.onRequestPermissionsResult(1, arrayOf(), intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED))
        look(h, "refused")
        assertTrue("Allow it in settings" in words(h) && "Type instead" in words(h))
        assertTrue(!h.isFinishing)
    }

    @Test fun vivo() = tour()
    @Test @Config(qualifiers = "w360dp-h640dp-320dpi") fun smallPhone() { tag = "small"; tour() }
    @Test @Config(qualifiers = "w420dp-h933dp-480dpi", fontScale = 1.6f) fun largeText() { tag = "large"; tour() }
}
