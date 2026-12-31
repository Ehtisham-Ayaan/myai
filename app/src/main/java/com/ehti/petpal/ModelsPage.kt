package com.ehti.petpal

import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

/** Choose, download and delete chat models. */
class ModelsPage(private val a: MainActivity, private val leave: () -> Unit) {
    var switched = false; private set
    private val app = a.application as App
    private val main = Handler(Looper.getMainLooper())
    private var open = true
    private var checking = false
    private var lookup = 0

    private val mine = a.column()
    private val found = a.column()
    private val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
    private val barText = a.text("", 14f, MainActivity.DIM)
    private val barBox = a.column()
    private val wifi = CheckBox(a).apply { text = "Download on Wi-Fi only"; isChecked = true; setTextColor(-1); textSize = 15f; minHeight = a.dp(48) }
    private val query = a.field("", "Name or Hugging Face link").apply {
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setOnEditorActionListener { _, _, _ -> search(); true }
    }

    val view: View

    init {
        val col = a.column().apply { setPadding(a.dp(24), a.dp(20), a.dp(24), a.dp(28)) }
        col.addView(a.text("Its mind", 28f, serif = true))
        col.addView(a.label("On this phone"), a.row(18)); col.addView(mine, a.row(4))
        barBox.addView(barText); barBox.addView(bar, a.row(6))
        barBox.addView(a.outline("Cancel download") { app.model.cancel(); watch() }, a.row(8, a.dp(46)))
        col.addView(barBox, a.row(14))
        col.addView(a.label("Import from Hugging Face"), a.row(26)); col.addView(query, a.row(6))
        col.addView(a.outline("Search") { search() }, a.row(10, a.dp(50)))
        col.addView(wifi, a.row(8))
        col.addView(found, a.row(4))
        val page = a.column().apply { setBackgroundColor(0xF20B0922.toInt()); isClickable = true }
        page.addView(ScrollView(a).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(a.pill("Done") { leave() }, a.row(8, a.dp(56)).apply { marginStart = a.dp(24); marginEnd = a.dp(24); bottomMargin = a.dp(16) })
        view = a.inset(page)
        showMine(); suggest(); watch()
    }

    fun close() { open = false; main.removeCallbacksAndMessages(null) }

    private fun item(title: String, detail: String, tap: () -> Unit) = a.column().apply {
        setPadding(0, a.dp(12), 0, a.dp(12)); minimumHeight = a.dp(56)
        addView(a.text(title, 16f)); addView(a.text(detail, 13f, MainActivity.DIM))
        setOnClickListener { tap() }
    }

    private fun showMine() {
        mine.removeAllViews()
        val now = app.model.current
        for (m in app.model.installed) {
            val using = m.id == now?.id
            mine.addView(item(m.title, ModelStore.gb(m.size) + if (using) ", in use" else ". Tap to use or delete") {
                if (!using) AlertDialog.Builder(a).setTitle(m.title)
                    .setPositiveButton("Use this") { _, _ -> use(m) }
                    .setNeutralButton("Delete") { _, _ -> app.model.delete(m); showMine() }
                    .setNegativeButton("Cancel", null).show()
            })
        }
    }

    private fun use(m: Model) { app.model.current = m; switched = true; leave() }

    private fun suggest() {
        found.removeAllViews()
        found.addView(a.label("Good to start with"), a.row(8))
        if (Model.DEFAULT !in app.model.installed)
            found.addView(item(Model.DEFAULT.title, "3.1 GB. The usual mind, quick and chatty") { download(Model.DEFAULT) })
        for ((repo, name, why) in SUGGESTED) found.addView(item(name, why) { files(repo) })
    }

    private fun search() {
        val q = query.text.toString().trim()
        a.hideKeyboard()
        if (q.isEmpty()) return suggest()
        Hub.repoIn(q)?.let { return files(it) }
        ask("Searching Hugging Face", { Hub.search(q) }) { repos ->
            if (repos.isEmpty()) found.addView(a.text("No models in the GGUF format match that. Try a shorter name.", 15f))
            repos.forEach { r -> found.addView(item(r.id, "%,d downloads a month".format(r.downloads)) { files(r.id) }) }
        }
    }

    private fun <T> ask(what: String, work: () -> T, show: (T) -> Unit) {
        val mine = ++lookup
        found.removeAllViews(); found.addView(a.text(what, 15f, MainActivity.DIM), a.row(8))
        thread {
            val r = runCatching(work)
            main.post {
                if (!open || mine != lookup) return@post
                found.removeAllViews()
                r.onSuccess(show).onFailure { found.addView(a.text("Couldn't reach that on Hugging Face. Check the name and your internet, then try again.", 15f), a.row(8)) }
            }
        }
    }

    private fun files(repo: String) = ask("Opening $repo", { Hub.files(repo) }) { files ->
        found.addView(a.text(repo, 16f), a.row(8))
        found.addView(a.text(if (files.isEmpty()) "This one has no single GGUF file the app can use." else
            "Pick a version. Bigger is smarter but slower. Q4_K_M is a good middle.", 13f, MainActivity.DIM))
        for (m in files) {
            val heavy = m.size > app.model.comfortable
            found.addView(item(m.title, ModelStore.gb(m.size) + if (heavy) ", probably too big for this phone" else "") {
                AlertDialog.Builder(a).setTitle("Download ${m.title}?")
                    .setMessage(ModelStore.gb(m.size) + (if (heavy) ". This is probably too big for your phone, and Android may close the app when it loads." else ".") +
                        " It comes from $repo on Hugging Face, which this app doesn't check.")
                    .setPositiveButton("Download") { _, _ -> download(m) }.setNegativeButton("Cancel", null).show()
            })
        }
    }

    private fun download(m: Model) {
        app.model.installed.firstOrNull { it.id == m.id }?.let { return use(it) }
        if (app.model.started) return say("Another model is still downloading. Wait for it, or cancel it first.")
        app.model.start(m, wifi.isChecked)?.let { return say(it) }
        watch()
        ((view as LinearLayout).getChildAt(0) as ScrollView).smoothScrollTo(0, 0)
    }

    private fun say(s: String) { AlertDialog.Builder(a).setMessage(s).setPositiveButton("OK", null).show() }

    private val tick = Runnable { watch() }

    /** Keeps the progress bar honest while a download runs, then checks the file. */
    fun watch() {
        main.removeCallbacks(tick)
        if (!open || checking) return
        barBox.visibility = if (app.model.started) View.VISIBLE else View.GONE
        if (!app.model.started) return
        val s = app.model.state()
        val m = app.model.pending
        bar.progress = s.percent
        barText.text = m.title + "\n" + s.text
        if (s.failed) { app.model.cancel(); barBox.visibility = View.GONE; return say(s.text.replace("Tap to try again.", "You can try again.")) }
        if (!s.done) { main.postDelayed(tick, 1000); return }
        checking = true
        thread {
            val got = app.model.verify()
            main.post {
                checking = false
                if (!open) return@post
                watch(); showMine()
                if (got == null) say("The download arrived damaged, so it was deleted. Please try again.")
                else AlertDialog.Builder(a).setTitle("${got.title} is ready").setMessage("Use it now?")
                    .setPositiveButton("Use it") { _, _ -> use(got) }.setNegativeButton("Later", null).show()
            }
        }
    }

    private companion object {
        val SUGGESTED = listOf(
            Triple("mradermacher/Huihui-Qwen3.5-4B-abliterated-GGUF", "Qwen 3.5 4B, uncensored", "A thinking model. Smarter, but slower than the usual one"),
            Triple("mradermacher/Huihui-Qwen3.5-2B-abliterated-GGUF", "Qwen 3.5 2B, uncensored", "A small thinking model. Lighter on the phone, makes more mistakes"))
    }
}
