package com.ehti.petpal

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/** A TinyASR model for a few languages. [size] and [sha] are of the unpacked file. */
enum class SpeechPack(val file: String, val zipped: Long, val size: Long, val sha: String) {
    ENGLISH("en-ru-uk.tzf", 33_400_935L, 38_257_705L, "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"),
    URDU_HINDI("hi-mr-ur.tzf", 31_845_582L, 42_916_681L, "8b936c34c4aa1857425c016e5e304db87419129d3509835fd539ade5ddd4a133");

    val url get() = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/$file.gz"
    val megabytes get() = "${(zipped + 500_000) / 1_000_000} MB"

    companion object {
        /** [language] is one of [Pet.LANGUAGES]. TinyASR's own code for it is the part before the dash. */
        fun of(language: String) = if (language.startsWith("en")) ENGLISH else URDU_HINDI
    }
}

/** Downloads speech packs, checks that they arrived intact, and unpacks them. Main thread only. */
class SpeechPacks(private val app: Context, private val prefs: android.content.SharedPreferences) {
    enum class Step { MISSING, WAITING, DOWNLOADING, UNPACKING, FAILED, READY }
    class State(val step: Step, val percent: Int = 0)

    private val dm = app.getSystemService(DownloadManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val unpacking = HashSet<SpeechPack>()
    private val failed = HashSet<SpeechPack>()

    fun fileOf(p: SpeechPack) = File(app.noBackupFilesDir, p.file)
    fun ready(p: SpeechPack) = fileOf(p).length() == p.size
    private fun zipOf(p: SpeechPack) = File(app.getExternalFilesDir(null) ?: app.filesDir, "${p.file}.gz.download")
    private fun key(p: SpeechPack) = "speech-${p.name}"
    private fun id(p: SpeechPack) = prefs.getLong(key(p), -1)
    private fun forget(p: SpeechPack) { id(p).let { if (it != -1L) dm.remove(it) }; prefs.edit().remove(key(p)).apply() }

    /** Unpacks a download as soon as it arrives, if the app is still running then. Otherwise [want] does it the next time. */
    fun watch() {
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val done = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -2)
                SpeechPack.entries.filter { id(it) == done }.forEach(::state)
            }
        }, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED) // it comes from Android's download app
    }

    /** Starts the download if it is needed. It waits for Wi-Fi unless [anyNetwork] is set. After a failure only [again] retries. */
    fun want(p: SpeechPack, anyNetwork: Boolean = false, again: Boolean = anyNetwork) {
        val s = state(p).step
        if (s == Step.READY || s == Step.UNPACKING || s == Step.DOWNLOADING) return
        if (s == Step.FAILED && !again || s == Step.WAITING && !anyNetwork) return
        forget(p); failed -= p; zipOf(p).delete()
        if (app.noBackupFilesDir.usableSpace < p.size + p.zipped + 50_000_000L) { failed += p; return }
        val id = dm.enqueue(DownloadManager.Request(Uri.parse(p.url))
            .setTitle("Orb: speech to text")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(anyNetwork)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(app, null, zipOf(p).name))
        prefs.edit().putLong(key(p), id).apply()
    }

    /** Where the download is. Begins to unpack it when it has arrived. */
    fun state(p: SpeechPack): State {
        if (ready(p)) return State(Step.READY)
        if (p in unpacking) return State(Step.UNPACKING, 100)
        if (p in failed) return State(Step.FAILED)
        if (id(p) == -1L) return State(Step.MISSING)
        dm.query(DownloadManager.Query().setFilterById(id(p))).use { c ->
            if (!c.moveToFirst()) { forget(p); return State(Step.MISSING) }
            fun n(k: String) = c.getLong(c.getColumnIndexOrThrow(k))
            val percent = (n(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR) * 100 / p.zipped).toInt().coerceIn(0, 100)
            return when (n(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> { unpack(p); State(Step.UNPACKING, 100) }
                DownloadManager.STATUS_FAILED -> { forget(p); failed += p; State(Step.FAILED) }
                DownloadManager.STATUS_RUNNING -> State(Step.DOWNLOADING, percent)
                else -> State(Step.WAITING, percent)
            }
        }
    }

    private fun unpack(p: SpeechPack) {
        unpacking += p
        worker.execute {
            val ok = install(zipOf(p), fileOf(p), p.size, p.sha)
            main.post { unpacking -= p; forget(p); if (!ok) failed += p }
        }
    }

    companion object {
        /** Unpacks [zip] to [to], and keeps it only when it is exactly the file that was tested. */
        internal fun install(zip: File, to: File, size: Long, sha: String): Boolean {
            val part = File(to.path + ".part")
            try {
                val md = MessageDigest.getInstance("SHA-256")
                var total = 0L
                GZIPInputStream(zip.inputStream().buffered()).use { from ->
                    part.outputStream().use { out ->
                        val b = ByteArray(1 shl 17)
                        while (total <= size) { val n = from.read(b); if (n < 0) break; md.update(b, 0, n); out.write(b, 0, n); total += n }
                    }
                }
                return total == size && md.digest().joinToString("") { "%02x".format(it) } == sha && part.renameTo(to)
            } catch (_: java.io.IOException) { return false } finally { part.delete() }
        }
    }
}
