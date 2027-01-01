package com.ehti.petpal

import android.app.AlertDialog
import android.net.ConnectivityManager
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.TextView

/** Where the person chooses the languages of the Orb keyboard. Each one downloads its speech pack once. */
internal class LanguagesPage(private val a: MainActivity, leave: () -> Unit) {
    private val app = a.application as App
    private val pet = Pet(app.prefs)
    private val mine = a.column()
    private val others = a.column()
    private val states = HashMap<Language, TextView>()
    private val find = a.field("", "Find a language")
    val view: View

    init {
        val col = a.column()
        a.section(col, "On your keyboard").apply { setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6)); addView(mine) }
        col.addView(a.text("The globe key goes through these in order. Each one listens on the phone once its download is done. Until then your phone's own recognition listens, which may send your voice to Google.", 13f, Ui.DIM), a.row(10))
        val more = a.section(col, "Add a language")
        more.addView(find); more.addView(others, a.row(8))
        find.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = list()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        view = a.page("Keyboard languages", col, null) { leave() }
        col.isFocusableInTouchMode = true // or the search box would open the keyboard right away
        show()
    }

    private fun title(l: Language) = if (l.name == l.own) l.name else "${l.name}  ${l.own}"
    private fun show() {
        mine.removeAllViews(); states.clear()
        for (l in pet.keyboardLanguages) {
            val line = a.item(title(l), " ", R.drawable.ic_chevron) { change(l) }
            states[l] = (line.getChildAt(0) as android.view.ViewGroup).getChildAt(1) as TextView
            mine.addView(line)
        }
        list(); tick()
    }
    private fun list() {
        others.removeAllViews()
        val s = find.text.toString().trim()
        val have = pet.keyboardLanguages
        val found = Language.ALL.filter { it !in have && (it.name.contains(s, true) || it.own.contains(s, true)) }
        for (l in found) others.addView(a.item(title(l), l.pack.megabytes + if (l.keys.own) "" else ". For speaking only, the letter keys stay English", R.drawable.ic_add) { add(l) })
        if (found.isEmpty()) others.addView(a.text("No other language matches.", 14f, Ui.DIM), a.row(8))
    }

    private fun add(l: Language) {
        pet.keyboardLanguages = pet.keyboardLanguages + l
        a.hideKeyboard(); find.setText(""); download(l); show()
    }
    /** Downloads at once on Wi-Fi, and asks first on mobile data. */
    private fun download(l: Language) {
        if (!pet.tinyEars || app.speech.ready(l.pack)) return
        val paid = a.getSystemService(ConnectivityManager::class.java).let { it.activeNetwork != null && it.isActiveNetworkMetered }
        app.speech.want(l.pack, again = true)
        if (paid) AlertDialog.Builder(a).setTitle("Use mobile data?").setMessage("Hearing ${l.name} needs a download of ${l.pack.megabytes}, once.")
            .setPositiveButton("Download now") { _, _ -> app.speech.want(l.pack, anyNetwork = true); tick() }.setNegativeButton("Wait for Wi-Fi", null).show()
    }
    private fun change(l: Language) {
        val all = pet.keyboardLanguages
        val can = ArrayList<Pair<String, () -> Unit>>()
        if (pet.tinyEars && app.speech.state(l.pack).step in listOf(SpeechPacks.Step.MISSING, SpeechPacks.Step.WAITING, SpeechPacks.Step.FAILED)) can += "Download now" to { app.speech.want(l.pack, anyNetwork = true); tick() }
        if (all.first() != l) can += "Put first" to { pet.keyboardLanguages = listOf(l) + (all - l); show() }
        if (all.size > 1) can += "Remove" to {
            val left = all - l
            pet.keyboardLanguages = left
            if (left.none { it.pack == l.pack } && SpeechPack.of(pet.language) != l.pack) app.speech.drop(l.pack)
            show()
        }
        if (can.isEmpty()) return
        AlertDialog.Builder(a).setTitle(l.name).setItems(can.map { it.first }.toTypedArray()) { _, i -> can[i].second() }.setNegativeButton("Cancel", null).show()
    }

    private val again = Runnable { if (view.isAttachedToWindow) tick() }
    private fun tick() {
        view.removeCallbacks(again)
        for ((l, t) in states) {
            val s = app.speech.state(l.pack)
            val line = if (!pet.tinyEars) "Uses your phone's own recognition" else when (s.step) {
                SpeechPacks.Step.READY -> "Ready. Works without the internet"
                SpeechPacks.Step.MISSING -> "Needs a download of ${l.pack.megabytes}"
                SpeechPacks.Step.WAITING -> "Waiting for Wi-Fi to download ${l.pack.megabytes}"
                SpeechPacks.Step.DOWNLOADING -> "Downloading, ${s.percent}%"
                SpeechPacks.Step.UNPACKING -> "Checking the download"
                SpeechPacks.Step.FAILED -> "The download didn't work. Tap to try again"
            }
            if ("${t.text}" != line) t.text = line
        }
        view.postDelayed(again, 1000)
    }
}
