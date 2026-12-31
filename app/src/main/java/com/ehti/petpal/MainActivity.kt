package com.ehti.petpal

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private enum class Mood(val does: OrbView.Doing, val glow: Int) {
        REST(OrbView.Doing.IDLE, 0xFF9CC9FF.toInt()), LISTEN(OrbView.Doing.LISTENING, 0xFF7DFFD6.toInt()),
        THINK(OrbView.Doing.THINKING, 0xFFFF9BE8.toInt()), SPEAK(OrbView.Doing.SPEAKING, 0xFFFFC65C.toInt())
    }

    private val app get() = application as App
    private val pet by lazy { Pet(app.prefs) }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var voice: Voice
    private lateinit var root: FrameLayout
    private lateinit var orb: OrbView
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var heard: TextView
    private lateinit var said: TextView
    private lateinit var tokens: TextView
    private lateinit var tokenBar: ProgressBar
    private lateinit var thoughtsLink: TextView
    private lateinit var sourcesLink: TextView
    private var thoughts = ""
    private var sources = emptyList<WebSearch.Hit>()
    private var models: ModelsPage? = null
    private var sms: SmsPage? = null
    private lateinit var talk: Button
    private lateinit var typeRow: LinearLayout
    private lateinit var typed: EditText
    private var mood = Mood.REST
    private var live = false      // hands-free conversation is on
    private var silences = 0
    private var visible = false
    private var checking = false
    private var settings: View? = null
    private var home: View? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.setDecorFitsSystemWindows(false)
        voice = Voice(this, pet).apply { onProblem = { s -> Toast.makeText(this@MainActivity, s, Toast.LENGTH_LONG).show() } }
        root = FrameLayout(this)
        root.addView(ImageView(this).apply { setImageResource(R.drawable.backdrop); scaleType = ImageView.ScaleType.CENTER_CROP }, fill())
        setContentView(root)
        if (app.model.ready) showHome() else showSetup()
        // Some phones drop an app's alarms when it is swiped away, so waiting texts are set again.
        thread { runCatching { ScheduledSms.restore(applicationContext) } }
        if (b == null) smsFrom(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); smsFrom(i) }
    /** A tap on a text message notification. */
    private fun smsFrom(i: Intent) { if (i.data?.host == "sms") openSms(SmsDraft()) }

    override fun onStart() { super.onStart(); visible = true; models?.watch()
        main.removeCallbacks(rest)
        if (home != null && resting) { resting = false; wakeUp { app.brain.wake(it) } }
        if (home == null && app.model.started) watchDownload()
    }
    override fun onStop() { visible = false; stopLive(); main.postDelayed(rest, 120_000); super.onStop() }
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null); voice.release(); sms?.close()
        if (isFinishing && ScheduledSmsService.waiting) app.brain.sleep()
        super.onDestroy()
    }
    /** Waiting texts keep the app running in the background, and the model must not fill the phone's memory all that time. */
    private val rest = Runnable { if (!visible && ScheduledSmsService.waiting && app.brain.awake) { resting = true; app.brain.sleep() } }
    private var resting = false

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (sms != null) closeSms() else if (models != null) closeModels() else if (settings != null) closeSettings() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ---------- first run ----------
    private var setup: View? = null
    private lateinit var progress: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var download: Button

    private fun showSetup() {
        val col = column().apply { clipChildren = false; setPadding(dp(28), dp(24), dp(28), dp(24)); gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(OrbView(this), LinearLayout.LayoutParams(-1, dp(270)))
        col.addView(text("Something is waking inside the orb", 25f, serif = true).apply { gravity = Gravity.CENTER })
        col.addView(text("It lives on your phone. Its mind downloads once (3.1 GB), and after that it thinks without the internet.", 15f, DIM).apply { gravity = Gravity.CENTER }, row(10))
        val name = field(pet.name, "Its name")
        val human = field(pet.human, "Your name")
        col.addView(label("What will you call it?"), row(22)); col.addView(name, row(6))
        col.addView(label("What should it call you?"), row(14)); col.addView(human, row(6))
        val wifi = CheckBox(this).apply { text = "Download on Wi-Fi only"; isChecked = true; setTextColor(Color.WHITE); textSize = 15f; minHeight = dp(48) }
        col.addView(wifi, row(10))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        progressText = text("", 15f, DIM).apply { gravity = Gravity.CENTER }
        download = pill("Wake it up") {
            pet.name = name.text.toString().ifBlank { "Lumi" }; pet.human = human.text.toString()
            val problem = app.model.start(Model.DEFAULT, wifi.isChecked)
            if (problem != null) progressText.text = problem else watchDownload()
        }
        // Names typed while the download runs still count.
        listOf(name, human).forEach { f -> f.setOnFocusChangeListener { _, on -> if (!on) { pet.name = name.text.toString().ifBlank { "Lumi" }; pet.human = human.text.toString() } } }
        keepNames = { pet.name = name.text.toString().ifBlank { "Lumi" }; pet.human = human.text.toString() }
        col.addView(download, row(12, dp(56)))
        col.addView(progress, row(18)); col.addView(progressText, row(8))
        setup = scroll(col).also { root.addView(it, fill()) }
    }
    private var keepNames = {}

    private fun watchDownload() {
        if (!visible || checking || !app.model.started) return
        val s = app.model.state()
        progress.visibility = View.VISIBLE
        progress.progress = s.percent
        progressText.text = s.text
        download.visibility = if (s.failed) View.VISIBLE else View.GONE
        if (s.failed) return
        if (!s.done) { main.removeCallbacks(tick); main.postDelayed(tick, 1000); return }
        checking = true
        progress.isIndeterminate = true
        thread {
            val ok = app.model.verify() != null
            main.post {
                checking = false
                if (isDestroyed) return@post
                if (ok) { keepNames(); root.removeView(setup); setup = null; showHome() }
                else {
                    progress.isIndeterminate = false; progress.visibility = View.GONE; download.visibility = View.VISIBLE
                    progressText.text = "The download arrived damaged, so it was deleted. Tap to try again."
                }
            }
        }
    }
    private val tick = Runnable { watchDownload() }

    // ---------- home ----------
    private fun showHome() {
        val col = column().apply { gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false } // the glow may spill over
        title = text(pet.name, 32f, serif = true).apply { gravity = Gravity.CENTER }
        status = text("Waking up", 15f, Mood.REST.glow).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        col.addView(title, row(18)); col.addView(status, row(2))
        tokens = text("", 13f, DIM).apply { gravity = Gravity.CENTER }
        tokenBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        col.addView(tokens, row(8)); col.addView(tokenBar, LinearLayout.LayoutParams(dp(180), dp(6)).apply { topMargin = dp(4) })
        app.brain.onTokens = { used, limit ->
            tokens.text = "%,d of %,d tokens".format(used, limit)
            tokenBar.max = maxOf(1, limit); tokenBar.progress = used
        }
        orb = OrbView(this).apply {
            contentDescription = "Magic orb. Tap to talk or to interrupt."
            setOnClickListener { orbTapped() }
        }
        col.addView(orb, LinearLayout.LayoutParams(-1, 0, 1.15f))
        heard = text("", 15f, DIM).apply { gravity = Gravity.CENTER; maxLines = 2; setPadding(dp(28), 0, dp(28), 0) }
        col.addView(heard, row(0))
        said = text("", 20f).apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(28), dp(8), dp(28), dp(8)) }
        captions = ScrollView(this).apply { addView(said); isVerticalFadingEdgeEnabled = true }
        col.addView(FrameLayout(this).apply { addView(captions, fill()) }, LinearLayout.LayoutParams(-1, 0, 0.75f))

        thoughtsLink = link("Thoughts") {
            AlertDialog.Builder(this).setTitle("What it was thinking").setMessage(thoughts.trim()).setPositiveButton("Close", null).show()
        }
        sourcesLink = link("Sources") {
            AlertDialog.Builder(this).setTitle("From the web").setItems(sources.map { it.title }.toTypedArray()) { _, i ->
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(sources[i].url))) }
            }.setNegativeButton("Close", null).show()
        }
        col.addView(LinearLayout(this).apply { gravity = Gravity.CENTER; addView(thoughtsLink); addView(sourcesLink) }, row(0))

        typed = field("", "Say something").apply {
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setOnEditorActionListener { _, _, _ -> sendTyped(); true }
        }
        typeRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(dp(20), 0, dp(20), dp(10))
            addView(typed, LinearLayout.LayoutParams(0, -2, 1f))
            addView(pill("Send") { sendTyped() }, LinearLayout.LayoutParams(-2, dp(50)).apply { marginStart = dp(10) })
        }
        col.addView(typeRow, row(0))
        talk = pill("Talk") { if (live) stopLive() else startLive() }.apply { isEnabled = false; alpha = .5f }
        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding(dp(20), dp(4), dp(20), dp(18))
            addView(icon(R.drawable.ic_keyboard, "Type instead") { toggleTyping() })
            addView(icon(R.drawable.ic_sms, "Text messages") { openSms(SmsDraft()) }.apply { (layoutParams as ViewGroup.MarginLayoutParams).marginStart = dp(8) })
            addView(talk, LinearLayout.LayoutParams(0, dp(58), 1f).apply { marginStart = dp(14); marginEnd = dp(14) })
            addView(icon(R.drawable.ic_settings, "Settings") { openSettings() })
        }, row(0))
        home = inset(col).also { root.addView(it, fill()) }
        wakeUp { app.brain.wake(it) }
    }

    /** Runs [load], which starts the model, and shows how it went. */
    private fun wakeUp(load: ((String?) -> Unit) -> Unit) {
        talk.isEnabled = false; talk.alpha = .5f
        status.setTextColor(Mood.REST.glow); status.text = "Waking up"
        load { problem ->
            if (isDestroyed) return@load
            if (problem != null) { status.text = "I couldn't wake up"; said.text = "$problem Open settings to choose another model, or close other apps and open me again."; return@load }
            talk.isEnabled = true; talk.alpha = 1f
            show(Mood.REST)
            app.brain.note?.let { said.text = it; app.brain.note = null }
            if (said.text.isEmpty()) said.text = "Tap Talk and speak to me."
        }
    }
    private lateinit var captions: ScrollView

    private fun show(m: Mood) {
        orb.doing = m.does
        mood = m
        status.setTextColor(m.glow)
        status.text = when (m) { Mood.REST -> "Resting"; Mood.LISTEN -> "Listening"; Mood.THINK -> "Thinking"; Mood.SPEAK -> "Speaking. Tap the orb to interrupt." }
        talk.text = if (live) "Stop" else "Talk"
        if (live || m != Mood.REST) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun orbTapped() {
        orb.poke()
        if (!app.brain.awake) return
        when (mood) {
            Mood.REST -> startLive()
            Mood.LISTEN -> stopLive()
            else -> { app.brain.hush(); voice.quiet(); if (live) listen() else show(Mood.REST) }
        }
    }

    private fun startLive() {
        if (!app.brain.awake) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        app.brain.hush(); voice.quiet()
        hideKeyboard(); typeRow.visibility = View.GONE
        live = true; silences = 0
        listen()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        if (code == ASK) { val f = asked; asked = null; f?.invoke(r.firstOrNull() == PackageManager.PERMISSION_GRANTED); return }
        if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) startLive()
        else said.text = "I need the microphone to hear you. You can allow it in your phone's settings, or type to me."
    }

    private var asked: ((Boolean) -> Unit)? = null
    private var opened: ((Intent?) -> Unit)? = null

    /** Asks for one permission if needed, and tells [then] whether it is allowed. */
    internal fun ask(permission: String, then: (Boolean) -> Unit) {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return then(true)
        asked = then
        requestPermissions(arrayOf(permission), ASK)
    }

    /** Opens another app's screen and gives [then] what the person picked there. */
    @Suppress("DEPRECATION")
    internal fun open(i: Intent, then: (Intent?) -> Unit) { opened = then; startActivityForResult(i, ASK) }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val f = opened; opened = null
        if (code == ASK && result == RESULT_OK) f?.invoke(data)
    }

    // ---------- text messages ----------
    private fun openSms(draft: SmsDraft) {
        if (home == null) return
        if (sms != null) { if (draft == SmsDraft()) return; closeSms() }
        if (models != null) closeModels()
        if (settings != null) closeSettings()
        stopLive(); hideKeyboard()
        home?.visibility = View.INVISIBLE
        sms = SmsPage(this, draft) { closeSms() }.also { root.addView(it.view, fill()) }
    }

    private fun closeSms() {
        val page = sms ?: return
        hideKeyboard(); page.close(); root.removeView(page.view); sms = null
        home?.visibility = View.VISIBLE
    }

    private fun stopLive() {
        live = false
        voice.deafen(); voice.quiet()
        if (home != null) { app.brain.hush(); if (app.brain.awake) show(Mood.REST) }
    }

    private fun listen() {
        if (!live || !visible) return
        show(Mood.LISTEN)
        voice.listen(object : Voice.Ears {
            override fun partial(s: String) { heard.text = s }
            override fun loud(v: Float) { orb.loudness = v }
            override fun heard(s: String) { silences = 0; answer(s) }
            override fun silence() {
                if (++silences < 6) listen()
                else { stopLive(); said.text = "I dozed off. Tap me when you want to talk." }
            }
            override fun problem(s: String) { stopLive(); said.text = s }
        })
    }

    private fun answer(words: String) {
        // Asked to text someone: open the message for checking. The model itself never sends anything.
        if (Care.reply(words, pet.language) == null) SmsWords.read(words)?.let {
            openSms(it)
            heard.text = words; said.text = "I put your text message together for you to check."
            return
        }
        heard.text = words
        said.text = ""
        show(Mood.THINK)
        voice.begin { if (live) main.postDelayed({ if (live && mood == Mood.SPEAK) listen() }, 200) else show(Mood.REST) }
        thoughts = ""; sources = emptyList()
        thoughtsLink.visibility = View.GONE; sourcesLink.visibility = View.GONE
        var speaking = false
        fun speakUp(line: String) {
            if (!speaking) { speaking = true; said.text = ""; said.setTextColor(Color.WHITE); said.textSize = 20f }
            if (mood != Mood.SPEAK) show(Mood.SPEAK)
            said.append(if (said.text.isEmpty()) line else " $line")
            captions.post { captions.fullScroll(View.FOCUS_DOWN) }
            voice.speak(line)
        }
        app.brain.say(words, object : Brain.Reply {
            override fun feeling(f: Feeling) { orb.feeling = f }
            override fun thought(s: String) {
                thoughts += s
                if (speaking) return
                said.setTextColor(DIM); said.textSize = 14f
                said.text = thoughts.replace(Regex("[*#`]|</?think>"), "").trim().takeLast(260)
            }
            override fun searching(query: String) {
                if (!speaking) speakUp("Hold on, let me look that up.")
                status.text = "Searching the web for “$query”"
            }
            override fun found(hits: List<WebSearch.Hit>) {
                sources = sources + hits
                if (WebSearch.limited) Toast.makeText(this@MainActivity, "Live search is at its free limit, so I used Wikipedia. A free Tavily key in settings fixes that.", Toast.LENGTH_LONG).show()
                if (sources.isNotEmpty()) sourcesLink.visibility = View.VISIBLE
                status.text = if (hits.isEmpty()) "Nothing found" else "Reading what I found"
            }
            override fun sentence(s: String) = speakUp(s)
            override fun done(problem: String?) {
                if (thoughts.isNotBlank()) thoughtsLink.visibility = View.VISIBLE
                if (!speaking) { said.setTextColor(Color.WHITE); said.textSize = 20f; said.text = problem ?: "Hmm, I lost my words. Say that again?"; show(Mood.SPEAK) }
                voice.close()
            }
        })
    }

    private fun toggleTyping() {
        if (typeRow.visibility == View.VISIBLE) { hideKeyboard(); typeRow.visibility = View.GONE; return }
        if (live) stopLive()
        typeRow.visibility = View.VISIBLE
        typed.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(typed, 0)
    }

    private fun sendTyped() {
        val t = typed.text.toString().trim()
        if (t.isEmpty() || (!app.brain.awake && SmsWords.read(t) == null)) return // texting someone doesn't need the model
        typed.setText("")
        voice.deafen()
        answer(t)
    }

    // ---------- settings ----------
    private var saveSettings = {}
    private var mustReload = false

    private fun openSettings() {
        if (settings != null) return
        stopLive(); hideKeyboard()
        val col = column().apply { setPadding(dp(24), dp(20), dp(24), dp(28)) }
        col.addView(text("Settings", 28f, serif = true))
        val name = field(pet.name, "Lumi"); val human = field(pet.human, "Your name")
        val orders = field(pet.instructions, "For example: Be sarcastic. Keep answers to one line. Call me boss. Explain things simply.", lines = true)
        val notes = field(app.brain.notes, "Nothing yet. Facts you mention in longer chats appear here.", lines = true)
        fun part(t: String, v: View) { col.addView(label(t), row(20)); col.addView(v, row(6)) }
        part("Its name", name); part("Your name", human); part("Your instructions for how it responds", orders)
        col.addView(text("Write anything you like. Leave it empty for its usual playful self.", 13f, DIM), row(6))

        val think = toggle("Think before answering. Smarter on hard questions, but much slower to reply.", pet.think)
        val search = toggle("Web search. It looks things up when it needs to. Only the search words leave your phone.", pet.search)
        part("Its mind: " + (app.model.current?.title ?: "none"), outline("Choose or import a model") { openModels() }.also { it.minHeight = dp(50) })
        col.addView(think, row(18)); col.addView(search, row(18))
        val key = field(pet.searchKey, "Tavily key (optional)")
        col.addView(key, row(10))
        col.addView(text("Search works without a key, with a limit. A free key from tavily.com raises it.", 13f, DIM), row(6))
        val sizes = RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        Pet.CONTEXTS.forEachIndexed { i, n ->
            sizes.addView(RadioButton(this).apply { id = 100 + i; text = "%,d".format(n); setTextColor(Color.WHITE); textSize = 16f; minHeight = dp(48); setPadding(dp(4), 0, dp(18), 0) })
            if (n == pet.context) sizes.check(100 + i)
        }
        part("Context limit, in tokens", sizes)
        col.addView(text("How much of the chat it can hold at once. Bigger uses more memory and wakes up slower.", 13f, DIM), row(2))

        val langs = RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        Pet.LANGUAGES.forEachIndexed { i, (code, label) ->
            langs.addView(RadioButton(this).apply { id = i + 1; text = label; setTextColor(Color.WHITE); textSize = 16f; minHeight = dp(48); setPadding(dp(4), 0, dp(18), 0) })
            if (code == pet.language) langs.check(i + 1)
        }
        part("Language you both speak", langs)
        val pitch = slider(pet.pitch, .6f, 2f); part("Voice, from deep to tiny", pitch)
        val rate = slider(pet.rate, .7f, 1.6f); part("Talking speed", rate)
        col.addView(outline("Hear the voice") {
            pet.pitch = value(pitch, .6f, 2f); pet.rate = value(rate, .7f, 1.6f)
            voice.tune(); voice.begin { }; voice.speak("Hello! Do you like my voice?"); voice.close()
        }, row(12, dp(50)))
        val offline = toggle("Offline listening. Your voice stays on the phone, but it may hear less accurately.", pet.offlineEars)
        col.addView(offline, row(24))
        part("What it remembers about you", notes)
        col.addView(outline("Forget everything") {
            AlertDialog.Builder(this).setTitle("Forget everything?")
                .setMessage("This erases its memories and your past chats. It can't be undone.")
                .setPositiveButton("Forget") { _, _ -> notes.setText(""); app.brain.forgetAll { said.text = ""; heard.text = "" } }
                .setNegativeButton("Keep", null).show()
        }, row(12, dp(50)))
        col.addView(outline("Phone voice settings") {
            runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }, row(10, dp(50)))
        if (app.brain.stats.isNotEmpty()) col.addView(text(app.brain.stats, 13f, DIM), row(18))
        col.addView(text("It can be wrong, so check anything important.", 13f, DIM), row(12))

        saveSettings = {
            pet.name = name.text.toString().ifBlank { "Lumi" }; pet.human = human.text.toString()
            pet.instructions = orders.text.toString().take(1500)
            pet.think = think.isChecked; pet.search = search.isChecked; pet.searchKey = key.text.toString()
            val size = Pet.CONTEXTS.getOrElse(sizes.checkedRadioButtonId - 100) { pet.context }
            if (size != pet.context) { pet.context = size; mustReload = true }
            pet.language = Pet.LANGUAGES[(langs.checkedRadioButtonId - 1).coerceAtLeast(0)].first
            pet.pitch = value(pitch, .6f, 2f); pet.rate = value(rate, .7f, 1.6f)
            pet.offlineEars = offline.isChecked
            app.brain.notes = notes.text.toString()
        }
        val page = column().apply { setBackgroundColor(0xF20B0922.toInt()); isClickable = true }
        page.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(pill("Save") { closeSettings() }, row(8, dp(56)).apply { marginStart = dp(24); marginEnd = dp(24); bottomMargin = dp(16) })
        home?.visibility = View.INVISIBLE
        settings = inset(page).also { root.addView(it, fill()) }
    }

    private fun closeSettings() {
        saveSettings(); hideKeyboard(); voice.quiet(); voice.tune()
        root.removeView(settings); settings = null
        home?.visibility = View.VISIBLE
        title.text = pet.name
        if (mustReload) { mustReload = false; said.text = ""; wakeUp { app.brain.reload(it) } } else app.brain.refresh()
    }

    private fun openModels() {
        saveSettings(); hideKeyboard()
        settings?.visibility = View.INVISIBLE
        models = ModelsPage(this) { closeModels() }.also { root.addView(it.view, fill()) }
    }

    private fun closeModels() {
        val page = models ?: return
        if (page.switched) mustReload = true
        hideKeyboard(); page.close(); root.removeView(page.view); models = null
        root.removeView(settings); settings = null
        if (mustReload) { home?.visibility = View.VISIBLE; mustReload = false; said.text = ""; wakeUp { app.brain.reload(it) } } else openSettings()
    }

    // ---------- small view helpers ----------
    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    internal fun fill() = FrameLayout.LayoutParams(-1, -1)
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun row(top: Int, h: Int = -2) = LinearLayout.LayoutParams(-1, h).apply { topMargin = dp(top) }
    private fun scroll(v: View): View = inset(ScrollView(this).apply { isFillViewport = true; addView(v) })

    /** Keeps content clear of the system bars, the camera cut-out and the keyboard. */
    internal fun inset(v: View): View {
        v.setOnApplyWindowInsetsListener { s, i ->
            val x = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            s.setPadding(x.left, x.top, x.right, x.bottom); i
        }
        v.post { v.requestApplyInsets() }
        return v
    }
    internal fun text(s: String, size: Float, color: Int = Color.WHITE, serif: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f)
        if (serif) typeface = Typeface.SERIF
    }
    internal fun label(s: String) = text(s, 14f, DIM)
    private fun shape(fill: Int, stroke: Int, r: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(dp(1), stroke) }
    internal fun field(value: String, hintText: String, lines: Boolean = false) = EditText(this).apply {
        setText(value); hint = hintText; textSize = 16f; setTextColor(Color.WHITE); setHintTextColor(0x99C9C4E8.toInt())
        background = shape(0x99140F38.toInt(), 0x66A79BEA, 14); setPadding(dp(16), dp(13), dp(16), dp(13))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or (if (lines) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        if (lines) { minLines = 3; gravity = Gravity.TOP }
    }
    private fun button(s: String, bg: Int, stroke: Int, fg: Int, f: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 17f; setTextColor(fg); stateListAnimator = null; setPadding(dp(22), 0, dp(22), 0)
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape(bg, stroke, 29), null)
        setOnClickListener { f() }
    }
    internal fun pill(s: String, f: () -> Unit) = button(s, 0xFFFFD98A.toInt(), 0, 0xFF1B1140.toInt(), f)
    internal fun outline(s: String, f: () -> Unit) = button(s, 0, 0x99A79BEA.toInt(), Color.WHITE, f)
    private fun icon(res: Int, what: String, f: () -> Unit) = ImageButton(this).apply {
        setImageResource(res); contentDescription = what; layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape(0x99140F38.toInt(), 0x66A79BEA, 27), null)
        setOnClickListener { f() }
    }
    internal fun toggle(s: String, on: Boolean) = Switch(this).apply { text = s; setTextColor(Color.WHITE); textSize = 15f; isChecked = on; minHeight = dp(48) }
    private fun link(s: String, f: () -> Unit) = text(s, 14f, Mood.LISTEN.glow).apply {
        visibility = View.GONE; gravity = Gravity.CENTER; minHeight = dp(44); setPadding(dp(16), 0, dp(16), 0); setOnClickListener { f() }
    }
    private fun slider(v: Float, lo: Float, hi: Float) = SeekBar(this).apply { max = 100; progress = ((v - lo) / (hi - lo) * 100).toInt(); minimumHeight = dp(44) }
    private fun value(s: SeekBar, lo: Float, hi: Float) = lo + s.progress / 100f * (hi - lo)
    internal fun hideKeyboard() { getSystemService(Context.INPUT_METHOD_SERVICE).let { (it as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0) }; currentFocus?.clearFocus() }

    companion object { internal const val DIM = 0xFFC9C4E8.toInt(); private const val ASK = 2 }
}
