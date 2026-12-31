package com.ehti.petpal

import android.app.ActivityManager
import android.app.DownloadManager
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** A chat model file from Hugging Face. */
class Model(val id: String, val title: String, val file: String, val size: Long, val sha: String, val url: String) {
    fun json() = JSONObject().put("id", id).put("title", title).put("file", file).put("size", size).put("sha", sha).put("url", url)
    companion object {
        fun of(j: JSONObject) = Model(j.getString("id"), j.getString("title"), j.getString("file"), j.getLong("size"), j.getString("sha"), j.getString("url"))
        val DEFAULT = Model("default", "Gemma 4 E2B Ultra Uncensored Heretic", "pet-model.gguf", 3_094_874_720L,
            "beaf647ba90904d3bfba9b74a562f76a557fb35d537adbc6b7923feb5124f661",
            "https://huggingface.co/JMingo/gemma-4-E2B-it-ultra-uncensored-heretic-UD-GGUF/resolve/" +
                "d5afd4d0d80a9b19abf3ca5cb792753c552a1cc0/gemma-4-E2B-it-ultra-uncensored-heretic-Q4_K_M.gguf")
    }
}

/** Downloads models one at a time, checks that each arrived intact, and knows which one is in use. */
class ModelStore(private val app: App) {
    private val dm = app.getSystemService(DownloadManager::class.java)
    private val dir: File get() = app.getExternalFilesDir(null) ?: app.filesDir
    fun fileOf(m: Model) = File(dir, m.file)
    private fun partOf(m: Model) = File(dir, m.file.removeSuffix(".gguf") + ".download")
    private fun here(m: Model) = fileOf(m).length() == m.size

    private var imported: List<Model>
        get() = JSONArray(app.prefs.getString("models", "[]")).let { a -> List(a.length()) { Model.of(a.getJSONObject(it)) } }
        set(v) = app.prefs.edit().putString("models", JSONArray(v.map { it.json() }).toString()).apply()
    val installed: List<Model> get() = (listOf(Model.DEFAULT) + imported).filter(::here)
    var current: Model?
        get() = installed.let { all -> all.firstOrNull { it.id == app.prefs.getString("current", "default") } ?: all.firstOrNull() }
        set(v) = app.prefs.edit().putString("current", v?.id).apply()
    val ready: Boolean get() = current != null

    fun delete(m: Model) { fileOf(m).delete(); imported = imported.filter { it.id != m.id } }

    /** Models much above half the phone's memory get slow or are shut down by Android. */
    val comfortable: Long by lazy {
        ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem * 45 / 100
    }

    private var id: Long
        get() = app.prefs.getLong("download", -1)
        set(v) = app.prefs.edit().putLong("download", v).apply()
    val started: Boolean get() = id != -1L
    val pending: Model get() = app.prefs.getString("pending", null)?.let { Model.of(JSONObject(it)) } ?: Model.DEFAULT

    /** Returns a problem to show, or null when the download has started. */
    fun start(m: Model, wifiOnly: Boolean): String? {
        cancel()
        if (dir.usableSpace < m.size + 300_000_000L)
            return "Your phone needs about ${gb(m.size + 300_000_000L)} of free space for this. Clear some and try again."
        app.prefs.edit().putString("pending", m.json().toString()).apply()
        id = dm.enqueue(DownloadManager.Request(Uri.parse(m.url))
            .setTitle("Orb: ${m.title}")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(!wifiOnly)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(app, null, partOf(m).name))
        return null
    }

    fun cancel() {
        if (id != -1L) dm.remove(id)
        id = -1
        partOf(pending).delete()
    }

    class State(val done: Boolean, val failed: Boolean, val percent: Int, val text: String)

    fun state(): State {
        val total = pending.size
        dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) return State(false, true, 0, "The download was removed. Tap to start again.")
            fun n(k: String) = c.getLong(c.getColumnIndexOrThrow(k))
            val got = n(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val pc = (got * 100 / total).toInt().coerceIn(0, 100)
            val size = "%.2f of %.2f GB".format(got / 1e9, total / 1e9)
            return when (n(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> State(true, false, 100, "Checking the download")
                DownloadManager.STATUS_FAILED -> State(false, true, pc, when (val why = n(DownloadManager.COLUMN_REASON).toInt()) {
                    401, 403 -> "This model needs a Hugging Face account, so the app can't download it. Try another one."
                    else -> "The download failed (code $why). Tap to try again."
                })
                DownloadManager.STATUS_PAUSED -> State(false, false, pc,
                    if (n(DownloadManager.COLUMN_REASON).toInt() == DownloadManager.PAUSED_QUEUED_FOR_WIFI)
                        "$size\nWaiting for Wi-Fi" else "$size\nWaiting for the network")
                else -> State(false, false, pc, "$size\nYou can leave the app while this runs.")
            }
        }
    }

    /** Slow: reads the whole file. Returns the new model, or null if it arrived damaged. */
    fun verify(): Model? {
        val m = pending; val f = partOf(m)
        val ok = f.length() == m.size && (m.sha.isEmpty() || sha256(f) == m.sha) && f.renameTo(fileOf(m))
        if (!ok) { cancel(); return null }
        id = -1
        if (m.id != "default") imported = imported.filter { it.id != m.id } + m
        return m
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s ->
            val b = ByteArray(1 shl 20)
            while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object { fun gb(n: Long) = "%.1f GB".format(n / 1e9) }
}
