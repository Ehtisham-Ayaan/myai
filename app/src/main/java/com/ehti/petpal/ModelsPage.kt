package com.ehti.petpal

import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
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
    private val bar = a.bar().apply { visibility = View.VISIBLE }
    private val barText = a.text("", 14f, MainActivity.DIM)
    private val barBox = a.column()
    private val wifi = a.toggle("Download on Wi-Fi only. Models are big, so this saves your mobile data.", true)
    private val query = a.field("", "Name or Hugging Face link").apply {
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setOnEditorActionListener { _, _, _ -> search(); true }
    }

    private val scroller = ScrollView(a)
    val view: View

    init {
        val col = a.column()
        a.section(col, "On this phone").apply { setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6)); addView(mine) }
        barBox.background = a.card().background; barBox.setPadding(a.dp(16), a.dp(16), a.dp(16), a.dp(16))
        barBox.addView(barText); barBox.addView(bar, a.row(6))
        barBox.addView(a.outline("Cancel download") { app.model.cancel(); watch() }, a.row(10))
        col.addView(barBox, a.row(12))
        val hub = a.section(col, "Import from Hugging Face")
        hub.addView(a.label("Model")); hub.addView(query, a.row(6))
        hub.addView(a.outline("Search", R.drawable.ic_search) { search() }, a.row(12))
        hub.addView(wifi, a.row(12))
        found.background = a.card().background; found.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8))
        col.addView(found, a.row(12))
        view = a.page("Its mind", col, null, scroller) { leave() }
        showMine(); suggest(); watch()
    }

    fun close() { open = false; main.removeCallbacksAndMessages(null) }

    private fun line(v: TextView) = v.apply { setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(4)) }

    private fun showMine() {
        mine.removeAllViews()
        val now = app.model.current
        for (m in app.model.installed) {
            val using = m.id == now?.id
            mine.addView(a.item(m.title, ModelStore.gb(m.size) + if (using) "" else ". Tap to use or delete", if (using) 0 else R.drawable.ic_chevron, if (using) "In use" else "", if (using) null else { ->
                AlertDialog.Builder(a).setTitle(m.title)
                    .setPositiveButton("Use this") { _, _ -> use(m) }
                    .setNeutralButton("Delete") { _, _ -> app.model.delete(m); showMine() }
                    .setNegativeButton("Cancel", null).show()
            }))
        }
    }

    private fun use(m: Model) { app.model.current = m; switched = true; leave() }

    private fun suggest() {
        found.removeAllViews()
        found.addView(line(a.label("Good to start with")))
        if (Model.DEFAULT !in app.model.installed)
            found.addView(a.item(Model.DEFAULT.title, "3.1 GB. The usual mind, quick and chatty", R.drawable.ic_chevron) { download(Model.DEFAULT) })
        for ((repo, name, why) in SUGGESTED) found.addView(a.item(name, why, R.drawable.ic_chevron) { files(repo) })
    }

    private fun search() {
        val q = query.text.toString().trim()
        a.hideKeyboard()
        if (q.isEmpty()) return suggest()
        Hub.repoIn(q)?.let { return files(it) }
        ask("Searching Hugging Face", { Hub.search(q) }) { repos ->
            if (repos.isEmpty()) found.addView(line(a.text("No models in the GGUF format match that. Try a shorter name.", 15f)))
            repos.forEach { r -> found.addView(a.item(r.id, "%,d downloads a month".format(r.downloads), R.drawable.ic_chevron) { files(r.id) }) }
        }
    }

    private fun <T> ask(what: String, work: () -> T, show: (T) -> Unit) {
        val mine = ++lookup
        found.removeAllViews(); found.addView(line(a.text(what, 15f, MainActivity.DIM)))
        thread {
            val r = runCatching(work)
            main.post {
                if (!open || mine != lookup) return@post
                found.removeAllViews()
                r.onSuccess(show).onFailure { found.addView(line(a.text("Couldn't reach that on Hugging Face. Check the name and your internet, then try again.", 15f))) }
            }
        }
    }

    private fun files(repo: String) = ask("Opening $repo", { Hub.files(repo) }) { files ->
        found.addView(line(a.text(repo, 16f)))
        found.addView(line(a.text(if (files.isEmpty()) "This one has no single GGUF file the app can use." else
            "Pick a version. Bigger is smarter but slower. Q4_K_M is a good middle.", 13f, MainActivity.DIM)))
        for (m in files) {
            val heavy = m.size > app.model.comfortable
            found.addView(a.item(m.title, ModelStore.gb(m.size) + if (heavy) ", probably too big for this phone" else "", R.drawable.ic_chevron) {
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
        scroller.smoothScrollTo(0, 0)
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
