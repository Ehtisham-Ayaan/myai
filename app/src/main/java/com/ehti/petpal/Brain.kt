package com.ehti.petpal

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** The orb's mind: runs the model on its own thread and keeps its memory. */
class Brain(private val app: App) {
    /** What happens while the orb answers. All calls arrive on the main thread, and never after [hush] or a newer message. */
    interface Reply {
        fun feeling(f: Feeling)
        fun thought(s: String)
        fun searching(query: String)
        fun found(hits: List<WebSearch.Hit>)
        fun sentence(s: String)
        fun done(problem: String?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val turn = AtomicInteger()
    @Volatile private var tidying = false
    @Volatile var awake = false; private set
    @Volatile var stats = ""; private set
    /** Told on the main thread how much of the model's memory for this chat is in use. */
    var onTokens: (used: Int, limit: Int) -> Unit = { _, _ -> }
    private val waiting = ArrayList<(String?) -> Unit>()
    private val pet = Pet(app.prefs)

    var notes: String
        get() = app.prefs.getString("notes", "")!!
        set(v) = app.prefs.edit().putString("notes", v.trim()).apply()

    private class Msg(val role: String, val text: String)
    private val recent = ArrayList<Msg>().apply {
        val a = JSONArray(app.prefs.getString("recent", "[]"))
        for (i in 0 until a.length()) a.getJSONObject(i).let { add(Msg(it.getString("r"), it.getString("t"))) }
    }

    /** Loads the model in use. [done] gets what went wrong, or null. */
    fun wake(done: (String?) -> Unit) {
        if (awake) { tokens(); return done(null) }
        waiting += done
        if (waiting.size > 1) return
        worker.execute {
            var problem = load()
            if (problem != null && app.model.current?.id != Model.DEFAULT.id && Model.DEFAULT in app.model.installed) {
                app.model.current = Model.DEFAULT
                problem = load()?.let { "$problem $it" } ?: null.also { note = "$problem I went back to my usual mind." }
            }
            main.post { awake = problem == null; val w = waiting.toList(); waiting.clear(); w.forEach { it(problem) } }
        }
    }
    /** Something to tell the person once, after waking. */
    @Volatile var note: String? = null

    private fun load(): String? {
        val m = app.model.current ?: return "The mind file is missing."
        // If Android closes the app while a big model loads, don't walk into the same wall next time.
        if (app.prefs.getString("loading", null) == m.id && m.id != Model.DEFAULT.id) {
            app.prefs.edit().remove("loading").commit()
            return "${m.title} was too heavy for this phone."
        }
        app.prefs.edit().putString("loading", m.id).commit()
        val e = String(Native.load(app.applicationInfo.nativeLibraryDir.toByteArray(),
            app.model.fileOf(m).path.toByteArray(), fastCores(), pet.context))
        val problem = e.ifEmpty { rebuild() }
        app.prefs.edit().remove("loading").commit()
        return problem
    }

    /** Switch model or context size. */
    fun reload(done: (String?) -> Unit) { hush(); awake = false; wake(done) }

    /** Gives the model's memory back to the phone. [wake] loads it again. */
    fun sleep() { if (!awake) return; hush(); awake = false; worker.execute { Native.unload() } }

    /** Apply changed settings or notes. */
    fun refresh() { worker.execute { if (awake) rebuild() } }

    fun forgetAll(done: () -> Unit) {
        hush()
        worker.execute { recent.clear(); save(); notes = ""; if (awake) rebuild(); main.post(done) }
    }

    private fun tokens() { val u = Native.used(); val l = Native.limit(); main.post { onTokens(u, l) } }

    fun say(text: String, to: Reply) {
        val mine = turn.incrementAndGet()
        if (!tidying) Native.stop()
        fun live() = turn.get() == mine
        fun post(f: () -> Unit) = main.post { if (live()) f() }
        worker.execute {
            if (!live()) return@execute
            Native.arm()
            if (!live()) Native.stop()
            val said = text.trim().take(1000)
            val t0 = SystemClock.elapsedRealtime()
            var first = 0L
            val cut = Sentences({ f -> post { to.feeling(f) } }) { s ->
                if (first == 0L) first = SystemClock.elapsedRealtime() - t0
                post { to.sentence(s) }
            }
            var problem: String? = null
            val care = Care.reply(said, pet.language)
            val reply = if (care != null) { cut.feed(care); care } else {
                val r = answer(said, ::live, cut, { f -> post(f) }, to)
                problem = r.optString("error").ifEmpty { null }
                r.optString("content")
            }
            cut.flush()
            recent += Msg("user", said)
            if (reply.isNotBlank()) recent += Msg("model", reply.trim())
            save()
            stats = "First words after %.1f s, %.1f tokens per second".format(first / 1000f, Native.speed())
            tokens()
            post { to.done(problem) }
            if (Native.used() > Native.limit() * 62 / 100) tidy()
        }
    }

    private fun answer(said: String, live: () -> Boolean, cut: Sentences, post: (() -> Unit) -> Unit, to: Reply): JSONObject {
        fun look(q: String): List<WebSearch.Hit> {
            post { to.searching(q) }
            return WebSearch.find(q, pet.searchKey).also { h -> post { to.found(h) } }
        }
        var asked = said
        // A model that can't call tools gets the results up front, when the words clearly ask for them.
        if (pet.search && !Native.canUseTools() && WANTS_WEB.containsMatchIn(said))
            asked = "$said\n\nWeb search results to answer from, in your own words:\n" + WebSearch.forModel(look(said))
        val extra = ArrayList<JSONObject>()
        var last = JSONObject()
        var round = 0
        var trims = 0
        while (live()) {
            val msgs = messages().put(JSONObject().put("role", "user").put("content", asked))
            extra.forEach { msgs.put(it) }
            last = JSONObject(String(Native.chat(msgs.toString().toByteArray(), tools(), pet.think,
                if (pet.instructions.isBlank()) 200 else 400, THOUGHTS, 0.9f) { kind, b ->
                when (kind) {
                    0 -> cut.feed(String(b))
                    1 -> String(b).let { s -> post { to.thought(s) } }
                    else -> tokens()
                }
            }))
            if (last.optBoolean("full")) { // make room and try again
                if (trims++ > 6 || recent.isEmpty()) return last.put("error", "That's more than I can hold in my head at once.")
                repeat(4) { if (recent.isNotEmpty()) recent.removeAt(0) }
                continue
            }
            val calls = last.optString("tool_calls")
            if (calls.isEmpty() || round++ >= 2) break
            cut.flush()
            val call = JSONArray(calls).getJSONObject(0)
            val q = runCatching { JSONObject(call.getJSONObject("function").getString("arguments")).getString("query") }.getOrDefault(said)
            val hits = look(q)
            extra += JSONObject().put("role", "assistant").put("content", last.optString("content")).put("tool_calls", JSONArray().put(call))
            extra += JSONObject().put("role", "tool").put("name", "web_search").put("tool_call_id", call.optString("id"))
                .put("content", WebSearch.forModel(hits))
        }
        return last
    }

    fun hush() { turn.incrementAndGet(); if (!tidying) Native.stop() }

    private fun save() {
        val a = JSONArray()
        recent.forEach { a.put(JSONObject().put("r", it.role).put("t", it.text)) }
        app.prefs.edit().putString("recent", a.toString()).apply()
    }

    /** When the conversation gets long, keep the facts as notes and drop the oldest talk. */
    private fun tidy() {
        tidying = true
        try {
            Native.arm()
            val msgs = messages().put(JSONObject().put("role", "user").put("content", notePrompt()))
            val out = JSONObject(String(Native.chat(msgs.toString().toByteArray(), tools(), false, 160, 0, 0.2f) { _, _ -> })).optString("content")
            val have = notes.lines().filter { it.isNotBlank() }
            val fresh = out.replace(Regex("\\[[^\\]]*\\]"), "").lines().map { it.trim().trimStart('-', '*', ' ') }
                .filter { it.length in 4..160 && !it.equals("none", true) && !it.equals("none.", true) }
                .filter { f -> have.none { it.equals(f, true) } }
            notes = (have + fresh).distinct().takeLast(30).joinToString("\n")
            // Leave about two thirds of the room free, so this isn't needed again for a while.
            while (recent.size > KEEP || (recent.size > 2 && recent.sumOf { it.text.length } > Native.limit())) recent.removeAt(0)
            save()
            rebuild()
        } finally { tidying = false }
    }

    /** Has the model read the conversation so far. Returns what went wrong, or null. */
    private fun rebuild(): String? {
        val r = JSONObject(String(Native.prime(messages().toString().toByteArray(), tools(), pet.think)))
        tokens()
        return r.optString("error").ifEmpty { null }
    }

    private fun tools() = (if (pet.search && Native.canUseTools()) TOOLS else "").toByteArray()

    /** Everything said so far that still fits, in the shape that chat models expect: turns that alternate. */
    private fun messages(): JSONArray {
        val a = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt()))
        var room = Native.limit() * 5 / 4
        val keep = recent.takeLastWhile { room -= it.text.length; room > 0 }.dropWhile { it.role != "user" }
        var prev: JSONObject? = null
        for (m in keep) {
            val role = if (m.role == "user") "user" else "assistant"
            if (prev?.getString("role") == role) prev!!.put("content", prev!!.getString("content") + "\n" + m.text)
            else { prev = JSONObject().put("role", role).put("content", m.text); a.put(prev) }
        }
        // The next message is the person's, so an unanswered one is closed first.
        if (prev?.getString("role") == "user") a.put(JSONObject().put("role", "assistant").put("content", "[curious] Hm?"))
        return a
    }

    private fun systemPrompt(): String {
        val h = pet.human.ifBlank { "your human" }
        val day = SimpleDateFormat("EEEE d MMMM yyyy", Locale.ENGLISH).format(Date())
        val lang = Pet.LANGUAGES.first { it.first == pet.language }.second
        val mine = pet.instructions.isBlank()
        return buildString {
            append("You are ${pet.name}, a little magical spirit who lives in a glowing orb. You and $h are close, and you are chatting out loud, live, right now. Today is $day.\n")
            if (mine) append("Your character: ${Pet.CHARACTER} $h.\n")
            append("Start every reply with the feeling you have right now in square brackets, one of [happy] [excited] [love] [shy] [curious] [sad] [angry] [sleepy]. It moves your orb and is not read aloud.\n")
            append("How you talk: always in $lang. ")
            if (mine) append("One to three short, natural spoken sentences. Have opinions, joke around, tease a little, and swear if $h does. React to what was said or ask something back, and bring up things you remember. ")
            append("Never write emoji, asterisks, lists or stage directions, because every word is read aloud. Never speak as an AI or assistant. Do not lecture or give disclaimers. If $h ever seems to be in real danger, be gentle and urge them to contact someone they trust or local emergency help.")
            if (pet.search && Native.canUseTools()) append("\nYou can search the web with the web_search tool. Use it whenever $h asks for news, weather, prices, scores, recent events, or facts you are not sure of. Do not use it for small talk. Tell the answer in your own words.")
            if (notes.isNotBlank()) append("\nWhat you remember about $h:\n" + notes.take(1800))
            if (!mine) append("\n\n$h wrote these instructions for how you must respond. Follow them in every reply, and where they differ from anything above, they win:\n" + pet.instructions.take(1500))
        }
    }

    private fun notePrompt(): String {
        val h = pet.human.ifBlank { "your human" }
        return "Pause the chat for a moment. From our conversation above, write down only lasting facts about $h that " +
            "$h actually told you: people, plans, likes, dislikes, work, feelings that matter. One short fact per line, " +
            "each starting with a dash, at most eight lines. Do not invent anything and do not write facts about " +
            "yourself. If there is nothing, write NONE."
    }

    /** The slow efficiency cores hold the fast ones back, so use only the others. */
    private fun fastCores(): Int {
        val f = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull {
            runCatching { File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq").readText().trim().toInt() }.getOrNull()
        }
        val slow = f.minOrNull() ?: return 4
        val fast = f.count { it > slow }
        return if (fast in 2..6) fast else 4
    }

    private companion object {
        const val KEEP = 8
        const val THOUGHTS = 300
        val WANTS_WEB = Regex("\\b(search|look up|google|news|weather|forecast|latest|today'?s|price|score|who won|right now|currently)\\b", RegexOption.IGNORE_CASE)
        const val TOOLS = """[{"type":"function","function":{"name":"web_search","description":"Search the internet for news, current facts, prices, weather, or anything you are not sure about.","parameters":{"type":"object","properties":{"query":{"type":"string","description":"What to search for"}},"required":["query"]}}}]"""
    }
}

/** Turns streamed text into speakable chunks, so the voice can start before the reply is finished. */
class Sentences(private val feel: (Feeling) -> Unit, private val out: (String) -> Unit) {
    private val b = StringBuilder()
    private var first = true

    fun feed(s: String) {
        b.append(s)
        tags()
        val open = b.indexOf("[")
        if (open >= 0 && b.length - open < 24) return // a feeling is still arriving
        while (true) {
            val i = cut()
            if (i < 0) return
            emit(b.substring(0, i)); b.delete(0, i)
        }
    }
    private fun tags() {
        while (true) {
            val m = TAG.find(b) ?: return
            Feeling.of(m.groupValues[1])?.let(feel)
            b.delete(m.range.first, m.range.last + 1)
        }
    }
    fun flush() { tags(); emit(b.toString()); b.clear() }

    private companion object { val TAG = Regex("\\[([^\\]\\n]{1,22})\\]\\s*") }

    private fun cut(): Int {
        for (i in 0 until b.length) {
            val c = b[i]
            if (c == '\n') return i + 1
            // Wait for the space after it, so that 3.5 and "?!" stay whole.
            if (i + 1 < b.length && b[i + 1].isWhitespace()) {
                if (c in "!?…।۔؟" || (c == '.' && !shortWord(i))) return i + 1
                if (first && c in ",;:،" && i >= 24) return i + 1
            }
        }
        return -1
    }
    private fun shortWord(dot: Int): Boolean {
        var i = dot; while (i > 0 && b[i - 1].isLetter()) i--
        return b.substring(i, dot).lowercase() in setOf("mr", "mrs", "ms", "dr", "st", "vs")
    }
    private fun emit(s: String) {
        val t = s.replace(Regex("\\*[^*]*\\*(?=\\s|$)")) { m -> m.value.trim('*') }
            .replace(Regex("[*_#`~]|[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]"), "").trim()
        if (t.any { it.isLetterOrDigit() }) { first = false; out(t) }
    }
}
