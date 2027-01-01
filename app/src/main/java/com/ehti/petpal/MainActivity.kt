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
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.text.LineBreaker
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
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
    private lateinit var tokenRing: TokenRing
    private lateinit var offers: LinearLayout
    private lateinit var dock: LinearLayout
    private lateinit var talkLabel: TextView
    private lateinit var thoughtsLink: TextView
    private lateinit var sourcesLink: TextView
    private var thoughts = ""
    private var sources = emptyList<WebSearch.Hit>()
    private var models: ModelsPage? = null
    private var languages: LanguagesPage? = null
    private var sms: SmsPage? = null
    private lateinit var talk: TalkButton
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
        voice = Voice(this, pet, OrbHearing(this, pet, app.speech)).apply { onProblem = { s -> Toast.makeText(this@MainActivity, s, Toast.LENGTH_LONG).show() } }
        root = FrameLayout(this)
        root.addView(ImageView(this).apply { setImageResource(R.drawable.backdrop); scaleType = ImageView.ScaleType.CENTER_CROP }, fill())
        setContentView(root)
        if (app.model.ready) showHome() else showSetup()
        // Some phones drop an app's alarms when it is swiped away, so waiting texts are set again.
        thread { runCatching { ScheduledSms.restore(applicationContext) } }
        if (b == null) sentFrom(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); sentFrom(i) }
    /** A tap on a text message notification, or on the Orb keyboard before it may use the microphone. */
    private fun sentFrom(i: Intent) {
        when (i.data?.host) { "sms" -> openSms(SmsDraft()); "microphone" -> allowMicrophone {}; "languages" -> openLanguages() }
    }
    private fun allowMicrophone(then: () -> Unit) = ask(Manifest.permission.RECORD_AUDIO) { ok ->
        if (ok) then() else AlertDialog.Builder(this).setTitle("Orb can't hear you")
            .setMessage("Voice typing needs the microphone. Allow it under Permissions.")
            .setPositiveButton("Open settings") { _, _ -> appInfo() }.setNegativeButton("Not now", null).show()
    }
    private fun appInfo() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))

    override fun onStart() { super.onStart(); visible = true; models?.watch()
        typingTag?.text = typingState // it is changed in the phone's settings
        main.removeCallbacks(rest)
        if (home != null && resting) { resting = false; wakeUp { app.brain.wake(it) } }
        if (home == null && app.model.started) watchDownload()
        if (home != null) wantSpeech()
    }
    override fun onStop() { visible = false; stopLive(); main.postDelayed(rest, 120_000); super.onStop() }
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null); voice.release(); sms?.close()
        if (isFinishing && staysOpen) app.brain.sleep()
        super.onDestroy()
    }
    private val staysOpen get() = ScheduledSmsService.waiting || OrbKeyboard.on
    /** Waiting texts and the Orb keyboard keep the app running in the background, and the model must not fill the phone's memory all that time. */
    private val rest = Runnable { if (!visible && staysOpen && app.brain.awake) { resting = true; app.brain.sleep() } }
    private var resting = false

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (typing) stopTyping() else if (languages != null) closeLanguages() else if (sms != null) closeSms() else if (models != null) closeModels() else if (settings != null) closeSettings() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ---------- first run ----------
    private var setup: View? = null
    private lateinit var progress: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var download: Button

    private fun showSetup() {
        val col = column().apply { clipChildren = false; clipToPadding = false; setPadding(dp(20), dp(8), dp(20), dp(24)); gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(OrbView(this), LinearLayout.LayoutParams(-1, dp(250)))
        col.addView(text("Something is waking inside the orb", 28f, serif = true).apply { gravity = Gravity.CENTER; isAccessibilityHeading = true })
        col.addView(text("It lives on your phone. Its mind downloads once (3.1 GB), and after that it thinks without the internet.", 15f, DIM).apply { balance(); gravity = Gravity.CENTER }, row(8))
        val name = field(pet.name, "Lumi")
        val human = field(pet.human, "Your name")
        val wifi = toggle("Download on Wi-Fi only. Saves your mobile data.", true)
        val form = card()
        form.addView(label("What will you call it?")); form.addView(name, row(6))
        form.addView(label("What should it call you?"), row(16)); form.addView(human, row(6))
        form.addView(wifi, row(12))
        col.addView(form, row(20))
        progress = bar()
        progressText = text("", 15f, DIM).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        download = pill("Wake it up") {
            pet.name = name.text.toString().ifBlank { "Lumi" }; pet.human = human.text.toString()
            val problem = app.model.start(Model.DEFAULT, wifi.isChecked)
            if (problem != null) progressText.text = problem else watchDownload()
        }
        // Names typed while the download runs still count.
        listOf(name, human).forEach { f -> f.setOnFocusChangeListener { _, on -> if (!on) keepNames() } }
        keepNames = { pet.name = name.text.toString().ifBlank { "Lumi" }; pet.human = human.text.toString() }
        col.addView(download, row(16))
        col.addView(progress, row(20)); col.addView(progressText, row(8))
        col.isFocusableInTouchMode = true // or the first box would take the focus right away
        setup = scroll(col).also { root.addView(it, fill()) }
    }
    private var keepNames = {}

    private fun watchDownload() {
        if (!visible || checking || !app.model.started) return
        val s = app.model.state()
        progress.visibility = View.VISIBLE
        progress.setProgress(s.percent, true)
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
                if (ok) { keepNames(); setup?.let(::leave); setup = null; showHome() }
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
        tokenRing = TokenRing(this).apply { visibility = View.INVISIBLE }
        tokens = text("", 13f, DIM)
        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(8), dp(12), 0)
            addView(tokenRing, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(tokens, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
            addView(icon(R.drawable.ic_settings, "Settings") { openSettings() })
        }, row(0))
        app.brain.onTokens = { used, limit ->
            tokens.text = "%,d of %,d tokens".format(used, limit)
            tokenRing.visibility = View.VISIBLE
            tokenRing.part = used / maxOf(1f, limit.toFloat())
        }
        title = text(pet.name, 36f, serif = true).apply { gravity = Gravity.CENTER; isAccessibilityHeading = true }
        status = text("Waking up", 15f, Mood.REST.glow).apply { gravity = Gravity.CENTER; setPadding(dp(24), 0, dp(24), 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        col.addView(title, row(0)); col.addView(status, row(2))
        orb = OrbView(this).apply {
            contentDescription = "Magic orb. Tap to talk or to interrupt."
            setOnClickListener { orbTapped() }
        }
        col.addView(orb, LinearLayout.LayoutParams(-1, 0, 1.2f))

        heard = text("", 15f, DIM).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            background = shape(Ui.CARD, Ui.LINE, 20); setPadding(dp(16), dp(8), dp(16), dp(8)); visibility = View.GONE
        }
        col.addView(heard, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(24); marginEnd = dp(24) })
        said = text("", 20f).apply { balance(); gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(28), dp(10), dp(28), dp(8)) }
        offers = column().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), 0, dp(24), dp(8)) }
        val words = column().apply { addView(said); addView(offers) }
        captions = ScrollView(this).apply { addView(words); isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24)) }
        col.addView(FrameLayout(this).apply { addView(captions, fill()) }, LinearLayout.LayoutParams(-1, 0, 1f)) // the frame keeps long text off the buttons below

        thoughtsLink = chip("Thoughts", R.drawable.ic_idea) {
            AlertDialog.Builder(this).setTitle("What it was thinking").setMessage(thoughts.trim()).setPositiveButton("Close", null).show()
        }
        sourcesLink = chip("Sources", R.drawable.ic_globe) {
            AlertDialog.Builder(this).setTitle("From the web").setItems(sources.map { it.title }.toTypedArray()) { _, i ->
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(sources[i].url))) }
            }.setNegativeButton("Close", null).show()
        }
        thoughtsLink.visibility = View.GONE; sourcesLink.visibility = View.GONE
        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            for (v in listOf(thoughtsLink, sourcesLink)) addView(v, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4); marginEnd = dp(4) })
        }, row(0))

        typed = field("", "Say something").apply {
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setOnEditorActionListener { _, _, _ -> sendTyped(); true }
        }
        typeRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(dp(12), dp(8), dp(12), dp(12))
            addView(icon(R.drawable.ic_close, "Stop typing") { stopTyping() })
            addView(typed, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
            addView(icon(R.drawable.ic_send, "Send") { sendTyped() }.apply {
                background = RippleDrawable(ColorStateList.valueOf(0x33000000), shape(Ui.GOLD, 0, 26), null)
                imageTintList = ColorStateList.valueOf(Ui.ON_GOLD)
            })
        }
        col.addView(typeRow, row(0))
        talk = TalkButton(this).apply { isEnabled = false; setOnClickListener { buzz(); if (live) stopLive() else startLive() } }
        talkLabel = text("Talk", 13f, DIM)
        dock = LinearLayout(this).apply {
            gravity = Gravity.BOTTOM; setPadding(dp(12), 0, dp(12), dp(12))
            fun spot(v: View, name: TextView) = addView(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL; name.gravity = Gravity.CENTER
                name.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // the button says it already
                addView(v); addView(name, row(if (v === talk) 0 else 6))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            spot(icon(R.drawable.ic_keyboard, "Type instead") { startTyping() }, text("Type", 13f, DIM))
            spot(talk, talkLabel)
            spot(icon(R.drawable.ic_sms, "Text messages") { openSms(SmsDraft()) }, text("Texts", 13f, DIM))
        }
        col.addView(dock, row(4))
        home = inset(col).also { root.addView(it, fill()); arrive(it) }
        wantSpeech()
        wakeUp { app.brain.wake(it) }
    }

    /** Fetches the speech pack for the chosen language, on Wi-Fi. */
    private fun wantSpeech() { if (pet.tinyEars) app.speech.want(SpeechPack.of(pet.language)) }

    /** Runs [load], which starts the model, and shows how it went. */
    private fun wakeUp(load: ((String?) -> Unit) -> Unit) {
        talk.isEnabled = false
        status.setTextColor(Mood.REST.glow); status.text = "Waking up"
        load { problem ->
            if (isDestroyed) return@load
            if (problem != null) {
                status.text = "I couldn't wake up"; said.text = "$problem Choose another model, or close other apps and open me again."
                offer("Choose another model" to { openSettings(); openModels() }, "Try again" to { said.text = ""; offer(); wakeUp { app.brain.reload(it) } })
                return@load
            }
            talk.isEnabled = true
            show(Mood.REST)
            app.brain.note?.let { said.text = it; app.brain.note = null }
            if (said.text.isEmpty()) greet()
        }
    }

    /** Something to start with, so the first screen is never a blank one. */
    private fun greet() {
        said.text = "Tap the microphone and talk to me."
        val ideas = listOf("Tell me a short story", "How are you feeling?", if (pet.search) "What's in the news today?" else "Teach me something strange")
        offer(*ideas.map { s -> s to { answer(s) } }.toTypedArray())
    }

    /** Buttons under the captions for what the person can do next. */
    private fun offer(vararg what: Pair<String, () -> Unit>) {
        offers.removeAllViews()
        for ((s, f) in what) offers.addView(chip(s) { offer(); f() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
    }

    private fun hear(s: String) { heard.text = s; heard.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }
    private fun buzz() { talk.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
    private lateinit var captions: ScrollView

    private fun show(m: Mood) {
        orb.doing = m.does
        mood = m
        status.setTextColor(m.glow)
        status.text = when (m) { Mood.REST -> "Resting"; Mood.LISTEN -> "Listening"; Mood.THINK -> "Thinking"; Mood.SPEAK -> "Speaking. Tap the orb to interrupt." }
        talk.live = live; talk.glow = m.glow; talk.loudness = 0f; talkLabel.text = if (live) "Stop" else "Talk"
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
        stopTyping(); offer()
        live = true; silences = 0
        listen()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        if (code == ASK) { val f = asked; asked = null; f?.invoke(r.firstOrNull() == PackageManager.PERMISSION_GRANTED); return }
        if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) startLive()
        else {
            said.text = "I need the microphone to hear you."
            offer("Allow it in settings" to { appInfo() },
                "Type instead" to { startTyping() })
        }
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
        sms = SmsPage(this, draft) { closeSms() }.also { root.addView(it.view, fill()); arrive(it.view) }
    }

    private fun closeSms() {
        val page = sms ?: return
        hideKeyboard(); page.close(); leave(page.view); sms = null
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
            override fun partial(s: String) = hear(s)
            override fun loud(v: Float) { orb.loudness = v; talk.loudness = v }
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
            offer(); hear(words); said.text = "I put your text message together for you to check."
            return
        }
        hear(words); offer()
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

    private val typing get() = home?.visibility == View.VISIBLE && typeRow.visibility == View.VISIBLE

    private fun startTyping() {
        if (live) stopLive()
        dock.visibility = View.GONE; title.visibility = View.GONE // leaves room for the orb above the keyboard
        typeRow.visibility = View.VISIBLE
        typed.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(typed, 0)
    }

    private fun stopTyping() {
        if (typeRow.visibility != View.VISIBLE) return
        hideKeyboard(); typeRow.visibility = View.GONE
        dock.visibility = View.VISIBLE; title.visibility = View.VISIBLE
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
        val col = column()
        val name = field(pet.name, "Lumi"); val human = field(pet.human, "Your name")
        val orders = field(pet.instructions, "For example: Be sarcastic. Keep answers to one line. Call me boss. Explain things simply.", lines = true)
        val notes = field(app.brain.notes, "Nothing yet. Facts you mention in longer chats appear here.", lines = true)
        fun part(to: LinearLayout, t: String, v: View) { to.addView(label(t), row(if (to.childCount == 0) 0 else 18)); to.addView(v, row(6)) }
        fun hint(to: LinearLayout, s: String) = to.addView(text(s, 13f, DIM), row(6))

        val who = section(col, "You two")
        part(who, "Its name", name); part(who, "Your name", human); part(who, "Your instructions for how it responds", orders)
        hint(who, "Write anything you like. Leave it empty for its usual playful self.")

        val mind = section(col, "Its mind")
        mind.addView(item("Choose or import a model", app.model.current?.title ?: "None yet", R.drawable.ic_chevron) { openModels() }, wide(0))
        val think = toggle("Think before answering. Smarter on hard questions, but much slower to reply.", pet.think)
        val search = toggle("Web search. It looks things up when it needs to. Only the search words leave your phone.", pet.search)
        val key = field(pet.searchKey, "Tavily key (optional)")
        val keyPart = column().apply {
            addView(label("Search key"), row(8)); addView(key, row(6))
            hint(this, "Search works without a key, with a limit. A free key from tavily.com raises it.")
            visibility = if (pet.search) View.VISIBLE else View.GONE
        }
        search.setOnCheckedChangeListener { _, on -> keyPart.visibility = if (on) View.VISIBLE else View.GONE }
        mind.addView(think, row(12)); mind.addView(search, row(12)); mind.addView(keyPart)
        val sizes = segments(Pet.CONTEXTS.map { "%,d".format(it) }, Pet.CONTEXTS.indexOf(pet.context))
        part(mind, "Context limit, in tokens", sizes)
        hint(mind, "How much of the chat it can hold at once. Bigger uses more memory and wakes up slower.")

        val sound = section(col, "Its voice")
        val langs = segments(Pet.LANGUAGES.map { it.second }, Pet.LANGUAGES.indexOfFirst { it.first == pet.language })
        part(sound, "Language you both speak", langs)
        val pitch = slider(pet.pitch, .6f, 2f, "Voice, from deep to tiny"); val rate = slider(pet.rate, .7f, 1.6f, "Talking speed")
        part(sound, "Voice", ends("Deep", pitch, "Tiny")); part(sound, "Talking speed", ends("Slow", rate, "Fast"))
        sound.addView(outline("Hear the voice", R.drawable.ic_play) {
            pet.pitch = value(pitch, .6f, 2f); pet.rate = value(rate, .7f, 1.6f)
            voice.tune(); voice.begin { }; voice.speak("Hello! Do you like my voice?"); voice.close()
        }, row(12))
        sound.addView(item("Phone voice settings", "Install or change your phone's voices", R.drawable.ic_chevron) {
            runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }, wide(8))

        val hearing = section(col, "Its hearing")
        val ears = segments(listOf("TinyASR", "Phone's own"), if (pet.tinyEars) 0 else 1)
        part(hearing, "What turns your speech into words", ears)
        val pack = SpeechPart { Pet.LANGUAGES[(langs.checkedRadioButtonId - 1).coerceAtLeast(0)].first }
        val offline = toggle("Offline listening. Your voice stays on the phone, but it may hear less accurately.", pet.offlineEars)
        hearing.addView(pack.view, row(12)); hearing.addView(offline, row(12))
        fun showEars() {
            val tiny = ears.checkedRadioButtonId == 1
            pack.view.visibility = if (tiny) View.VISIBLE else View.GONE; offline.visibility = if (tiny) View.GONE else View.VISIBLE
        }
        ears.setOnCheckedChangeListener { _, _ -> showEars() }; langs.setOnCheckedChangeListener { _, _ -> pack.show() }
        showEars(); pack.show()

        val typing = section(col, "Typing in other apps")
        typing.addView(item("Orb keyboard", "Type or speak in WhatsApp and every other app, without changing keyboards.",
            R.drawable.ic_chevron, typingState) { openKeyboard() }.also { typingTag = it.getChildAt(1) as TextView }, wide(0))
        typing.addView(item("Keyboard languages", keyboardNames(), R.drawable.ic_chevron) { openLanguages() }
            .also { languagesTag = (it.getChildAt(0) as LinearLayout).getChildAt(1) as TextView }, wide(0))
        hint(typing, "It listens only after you tap the orb on it, and never in password boxes. Orb doesn't keep or send what you type. Spelling help comes from your phone's own spell checker.")

        val memory = section(col, "Its memory")
        part(memory, "What it remembers about you", notes)
        memory.addView(outline("Forget everything") {
            AlertDialog.Builder(this).setTitle("Forget everything?")
                .setMessage("This erases its memories and your past chats. It can't be undone.")
                .setPositiveButton("Forget") { _, _ -> notes.setText(""); app.brain.forgetAll { said.text = ""; hear(""); greet() } }
                .setNegativeButton("Keep", null).show()
        }.apply { setTextColor(Ui.DANGER) }, row(14))
        col.addView(text((if (app.brain.stats.isEmpty()) "" else app.brain.stats + "\n") + "It can be wrong, so check anything important.", 13f, DIM).apply { gravity = Gravity.CENTER }, row(24))

        saveSettings = {
            pet.name = name.text.toString().ifBlank { "Lumi" }; pet.human = human.text.toString()
            pet.instructions = orders.text.toString().take(1500)
            pet.think = think.isChecked; pet.search = search.isChecked; pet.searchKey = key.text.toString()
            val size = Pet.CONTEXTS.getOrElse(sizes.checkedRadioButtonId - 1) { pet.context }
            if (size != pet.context) { pet.context = size; mustReload = true }
            pet.language = Pet.LANGUAGES[(langs.checkedRadioButtonId - 1).coerceAtLeast(0)].first
            pet.pitch = value(pitch, .6f, 2f); pet.rate = value(rate, .7f, 1.6f)
            pet.offlineEars = offline.isChecked; pet.tinyEars = ears.checkedRadioButtonId == 1
            wantSpeech()
            app.brain.notes = notes.text.toString()
        }
        home?.visibility = View.INVISIBLE
        settings = page("Settings", col, pill("Save") { closeSettings() }) { closeSettings() }.also { root.addView(it, fill()); arrive(it) }
    }

    private fun closeSettings() {
        val page = settings ?: return
        saveSettings(); hideKeyboard(); voice.quiet(); voice.tune()
        leave(page); settings = null
        home?.visibility = View.VISIBLE
        title.text = pet.name
        if (mustReload) { mustReload = false; said.text = ""; offer(); wakeUp { app.brain.reload(it) } } else app.brain.refresh()
    }

    /** Says how the speech pack for a language is doing, for as long as it is on screen. */
    private inner class SpeechPart(private val language: () -> String) {
        private val words = text("", 14f, DIM)
        private val bar = bar()
        private val now = outline("Download now") { app.speech.want(SpeechPack.of(language()), anyNetwork = true); show() }
        val view = column().apply { addView(words); addView(bar, row(8)); addView(now, row(12)) }
        private val again = Runnable { if (view.isAttachedToWindow) show() }

        fun show() {
            view.removeCallbacks(again)
            val pack = SpeechPack.of(language())
            val s = app.speech.state(pack)
            val meanwhile = "Until then your phone's own recognition listens, which may send your voice to Google."
            val line = when (s.step) {
                SpeechPacks.Step.READY -> "Ready. Your voice never leaves this phone, and it works without the internet."
                SpeechPacks.Step.MISSING -> "Needs ${pack.megabytes} once for this language. It downloads on Wi-Fi after you save. $meanwhile"
                SpeechPacks.Step.WAITING -> "Waiting for Wi-Fi to download ${pack.megabytes}. $meanwhile"
                SpeechPacks.Step.DOWNLOADING -> "Downloading ${pack.megabytes}. $meanwhile"
                SpeechPacks.Step.UNPACKING -> "Checking the download."
                SpeechPacks.Step.FAILED -> "The download didn't work. Check your internet and free space (150 MB). $meanwhile"
            }
            if (words.text.toString() != line) words.text = line
            bar.visibility = if (s.step == SpeechPacks.Step.DOWNLOADING || s.step == SpeechPacks.Step.UNPACKING) View.VISIBLE else View.GONE
            bar.progress = s.percent
            now.text = if (s.step == SpeechPacks.Step.FAILED) "Try again" else "Download now, also on mobile data"
            now.contentDescription = now.text
            now.visibility = if (s.step in listOf(SpeechPacks.Step.MISSING, SpeechPacks.Step.WAITING, SpeechPacks.Step.FAILED)) View.VISIBLE else View.GONE
            view.postDelayed(again, 1000)
        }
    }

    private val typingState get() = if (OrbKeyboard.turnedOn(this)) "On" else "Off"
    private var typingTag: TextView? = null
    private fun openKeyboard() {
        fun phoneKeyboards() = startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        if (OrbKeyboard.turnedOn(this)) {
            AlertDialog.Builder(this).setTitle("Using the Orb keyboard")
                .setMessage("1. In WhatsApp, tap the message box.\n2. Tap the small keyboard icon at the bottom of the screen, or hold the space bar on your usual keyboard, and choose Orb.\n" +
                    "3. Type, or tap the orb at the top right and speak.\n\nThe globe key changes the language. Hold the space bar to choose another keyboard.")
                .setPositiveButton("Got it", null)
                .setNeutralButton("Switch now") { _, _ -> getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
                .setNegativeButton("Phone settings") { _, _ -> phoneKeyboards() }.show()
            return
        }
        allowMicrophone {
            AlertDialog.Builder(this).setTitle("Turn on the Orb keyboard")
                .setMessage("Turn on Orb keyboard in the next screen, then come back here to see how to use it.\n\n" +
                    "Android warns about every new keyboard, because a keyboard could collect what you type. Orb doesn't keep or send what you type.")
                .setPositiveButton("Continue") { _, _ -> phoneKeyboards() }.setNegativeButton("Not now", null).show()
        }
    }

    private fun openLanguages() {
        if (languages != null) return
        hideKeyboard(); stopLive()
        listOf(home, settings, setup).forEach { it?.visibility = View.INVISIBLE }
        languages = LanguagesPage(this) { closeLanguages() }.also { root.addView(it.view, fill()); arrive(it.view) }
    }
    private fun closeLanguages() { val page = languages ?: return; hideKeyboard(); leave(page.view); languages = null; languagesTag?.text = keyboardNames(); (settings ?: home ?: setup)?.visibility = View.VISIBLE }
    private var languagesTag: TextView? = null
    private fun keyboardNames() = pet.keyboardLanguages.joinToString(", ") { it.name }

    private fun openModels() {
        saveSettings(); hideKeyboard()
        settings?.visibility = View.INVISIBLE
        models = ModelsPage(this) { closeModels() }.also { root.addView(it.view, fill()); arrive(it.view) }
    }

    private fun closeModels() {
        val page = models ?: return
        if (page.switched) mustReload = true
        hideKeyboard(); page.close(); root.removeView(page.view); models = null
        root.removeView(settings); settings = null
        if (mustReload) { home?.visibility = View.VISIBLE; mustReload = false; said.text = ""; offer(); wakeUp { app.brain.reload(it) } } else openSettings()
    }

    // ---------- small view helpers ----------
    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    internal fun fill() = FrameLayout.LayoutParams(-1, -1)
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun row(top: Int, h: Int = -2) = LinearLayout.LayoutParams(-1, h).apply { topMargin = dp(top) }
    /** Lets a row's highlight reach a little past the text around it. */
    private fun wide(top: Int) = row(top).apply { marginStart = -dp(8); marginEnd = -dp(8) }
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
    private val fancy by lazy { resources.getFont(R.font.orb_display) }
    internal fun text(s: String, size: Float, color: Int = Color.WHITE, serif: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); setLineSpacing(0f, 1.2f)
        if (serif) { typeface = fancy; balance() }
    }
    /** Lines of about the same length, so a centred text has no single word left on its last line. */
    private fun TextView.balance() { breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED }
    internal fun label(s: String) = text(s, 14f, DIM)
    private fun shape(fill: Int, stroke: Int, r: Int, width: Int = 1) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(dp(width), stroke) }
    private fun ripple(under: Drawable?, r: Int) = RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), under, shape(Color.WHITE, 0, r))

    /** A group of settings that belong together. */
    internal fun card() = column().apply { background = shape(Ui.CARD, Ui.LINE, 20); setPadding(dp(16), dp(16), dp(16), dp(16)) }
    /** Adds a heading and its card to [to], and returns the card. */
    internal fun section(to: LinearLayout, name: String): LinearLayout {
        to.addView(text(name, 20f, serif = true).apply { isAccessibilityHeading = true; setPadding(dp(4), 0, dp(4), 0) }, row(if (to.childCount == 0) 4 else 28))
        return card().also { to.addView(it, row(10)) }
    }

    /** A full screen with a back arrow and a title that stay put while [body] scrolls. */
    internal fun page(name: String, body: LinearLayout, foot: View?, scroller: ScrollView = ScrollView(this), back: () -> Unit): View {
        val page = column().apply { setBackgroundColor(Ui.PAGE); isClickable = true }
        page.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(20), dp(8))
            addView(icon(R.drawable.ic_back, "Back", plain = true) { back() })
            addView(text(name, 28f, serif = true).apply { isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
        }, row(0))
        body.setPadding(dp(16), 0, dp(16), dp(24))
        page.addView(scroller.apply { addView(body); isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(16)) }, LinearLayout.LayoutParams(-1, 0, 1f))
        if (foot != null) page.addView(foot, row(8).apply { marginStart = dp(16); marginEnd = dp(16); bottomMargin = dp(12) })
        return inset(page)
    }
    /** New screens rise into place, and leave a little faster. Android skips this when animations are turned off. */
    private fun arrive(v: View) {
        v.alpha = 0f; v.translationY = dp(24).toFloat()
        v.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(DecelerateInterpolator(2f))
    }
    private fun leave(v: View) { v.animate().alpha(0f).translationY(dp(16).toFloat()).setDuration(150).withEndAction { root.removeView(v) } }

    internal fun field(value: String, hintText: String, lines: Boolean = false) = EditText(this).apply {
        setText(value); hint = hintText; textSize = 16f; setTextColor(Color.WHITE); setHintTextColor(Ui.HINT)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(Ui.WELL, Ui.MINT, 14, 2)); addState(intArrayOf(), shape(Ui.WELL, Ui.EDGE, 14))
        }
        setPadding(dp(16), dp(13), dp(16), dp(13)); minHeight = dp(52)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or (if (lines) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        if (lines) { minLines = 3; gravity = Gravity.TOP }
    }
    private fun button(s: String, bg: Int, stroke: Int, fg: Int, high: Int, f: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 16f; setTextColor(fg); stateListAnimator = null
        minHeight = dp(high); minimumHeight = dp(high); setPadding(dp(20), dp(10), dp(20), dp(10))
        background = ripple(shape(bg, stroke, high / 2), high / 2)
        setOnClickListener { f() }
    }
    internal fun pill(s: String, f: () -> Unit) = button(s, Ui.GOLD, 0, Ui.ON_GOLD, 56, f)
    internal fun outline(s: String, art: Int = 0, f: () -> Unit) = button(s, 0, Ui.EDGE, Color.WHITE, 50, f).apply {
        if (art != 0) { // the icon sits next to the words, not at the far edge
            val i = getDrawable(art)!!.apply { setBounds(0, 0, dp(20), dp(20)) }
            text = SpannableString("\u00A0  $s").apply { setSpan(ImageSpan(i, ImageSpan.ALIGN_CENTER), 0, 1, 0) }
            contentDescription = s
        }
    }
    /** A small button with a suggestion or a link. */
    private fun chip(s: String, art: Int = 0, f: () -> Unit) = button(s, Ui.CARD, Ui.EDGE, Color.WHITE, 48, f).apply {
        textSize = 15f; typeface = Typeface.DEFAULT
        if (art != 0) { setCompoundDrawablesRelative(getDrawable(art)!!.apply { setBounds(0, 0, dp(18), dp(18)); setTint(Ui.MINT) }, null, null, null); compoundDrawablePadding = dp(8) }
    }
    internal fun icon(res: Int, what: String, plain: Boolean = false, f: () -> Unit) = ImageButton(this).apply {
        setImageResource(res); contentDescription = what; layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        background = ripple(if (plain) null else shape(Ui.CARD, Ui.EDGE, 26), 26)
        setOnClickListener { f() }
    }
    /** A line in a list that opens or does something. [tag] is a short word at the end, such as "In use". */
    internal fun item(name: String, detail: String, art: Int = 0, tag: String = "", tap: (() -> Unit)?) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(60); setPadding(dp(8), dp(10), dp(8), dp(10))
        addView(column().apply { addView(text(name, 16f)); addView(text(detail, 13f, DIM), row(2)) }, LinearLayout.LayoutParams(0, -2, 1f))
        if (tag.isNotEmpty()) addView(text(tag, 13f, Ui.MINT), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
        if (art != 0) addView(ImageView(this@MainActivity).apply { setImageResource(art); imageTintList = ColorStateList.valueOf(DIM) }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(12) })
        if (tap != null) { background = ripple(null, 12); setOnClickListener { tap() } }
    }
    /** A switch. The first sentence is its name, and the rest explains it in smaller type. */
    internal fun toggle(s: String, on: Boolean) = Switch(this).apply {
        val end = s.indexOf(". ")
        text = if (end < 0) s else SpannableString(s.substring(0, end) + "\n" + s.substring(end + 2)).apply {
            setSpan(RelativeSizeSpan(13 / 16f), end + 1, length, 0); setSpan(ForegroundColorSpan(DIM), end + 1, length, 0)
        }
        setTextColor(Color.WHITE); textSize = 16f; setLineSpacing(0f, 1.2f); isChecked = on; minHeight = dp(56); switchPadding = dp(16)
        fun tint(yes: Int, no: Int) = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(yes, no))
        thumbTintList = tint(Ui.MINT, DIM); trackTintList = tint(0x997DFFD6.toInt(), Ui.EDGE)
    }
    /** Choices side by side. The chosen one's id is its place in the list, from 1. */
    internal fun segments(names: List<String>, chosen: Int) = RadioGroup(this).apply {
        orientation = LinearLayout.HORIZONTAL; background = shape(Ui.WELL, Ui.LINE, 16); setPadding(dp(4), dp(4), dp(4), dp(4))
        names.forEachIndexed { i, s ->
            addView(RadioButton(this@MainActivity).apply {
                id = i + 1; text = s; textSize = 15f; gravity = Gravity.CENTER; buttonDrawable = null; minHeight = dp(48); setPadding(dp(4), dp(4), dp(4), dp(4))
                val on = intArrayOf(android.R.attr.state_checked)
                setTextColor(ColorStateList(arrayOf(on, intArrayOf()), intArrayOf(Color.WHITE, DIM)))
                background = ripple(StateListDrawable().apply { addState(on, shape(Ui.CHOSEN, Ui.MINT, 12)); addState(intArrayOf(), shape(0, 0, 12)) }, 12)
            }, RadioGroup.LayoutParams(0, -1, 1f))
        }
        check(chosen.coerceAtLeast(0) + 1)
    }
    internal fun bar() = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100; visibility = View.GONE; progressTintList = ColorStateList.valueOf(Ui.MINT); indeterminateTintList = progressTintList
    }
    private fun slider(v: Float, lo: Float, hi: Float, what: String) = SeekBar(this).apply {
        max = 100; progress = ((v - lo) / (hi - lo) * 100).toInt(); minimumHeight = dp(48); contentDescription = what
    }
    private fun ends(low: String, bar: SeekBar, high: String) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(text(low, 14f)); addView(bar, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(text(high, 14f))
    }
    private fun value(s: SeekBar, lo: Float, hi: Float) = lo + s.progress / 100f * (hi - lo)
    internal fun hideKeyboard() { getSystemService(Context.INPUT_METHOD_SERVICE).let { (it as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0) }; currentFocus?.clearFocus() }

    companion object { internal const val DIM = Ui.DIM; private const val ASK = 2 }
}
