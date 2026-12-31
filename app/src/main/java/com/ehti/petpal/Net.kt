package com.ehti.petpal

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class Busy : IOException("Too many requests")

/** Plain web requests. Call from a background thread. */
object Net {
    fun get(url: String) = send(url, null, emptyMap())

    fun send(url: String, body: String?, headers: Map<String, String>): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 12000
            c.setRequestProperty("User-Agent", "OrbApp/1.1 (Android)")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            if (c.responseCode == 429 || c.responseCode == 432) throw Busy()
            if (c.responseCode !in 200..299) throw IOException("The server answered ${c.responseCode}")
            return c.inputStream.use { String(it.readBytes()) }
        } finally { c.disconnect() }
    }
}

/** Looks things up: Tavily for the whole web, or Wikipedia when Tavily can't be reached. */
object WebSearch {
    /** True when the last search had to do without the live web because the free limit was reached. */
    @Volatile var limited = false; private set

    class Hit(val title: String, val url: String, val text: String)

    fun find(query: String, key: String): List<Hit> {
        val q = query.trim().take(300)
        limited = false
        runCatching { tavily(q, key) }.onFailure { limited = it is Busy }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        return runCatching { wikipedia(q) }.getOrDefault(emptyList())
    }

    private fun tavily(q: String, key: String): List<Hit> {
        val auth = if (key.isBlank()) mapOf("X-Tavily-Access-Mode" to "keyless") else mapOf("Authorization" to "Bearer ${key.trim()}")
        val r = JSONObject(Net.send("https://api.tavily.com/search", JSONObject().put("query", q).put("max_results", 4).toString(), auth))
        val a = r.optJSONArray("results") ?: return emptyList()
        return List(a.length()) { a.getJSONObject(it) }.map { Hit(it.optString("title"), it.optString("url"), tidy(it.optString("content"), 450)) }
    }

    fun wikipedia(q: String): List<Hit> {
        val u = Uri.parse("https://en.wikipedia.org/w/api.php").buildUpon()
        mapOf("action" to "query", "format" to "json", "formatversion" to "2", "generator" to "search", "gsrsearch" to q, "gsrlimit" to "3",
            "prop" to "extracts|info", "inprop" to "url", "exintro" to "1", "explaintext" to "1", "exlimit" to "3").forEach { (k, v) -> u.appendQueryParameter(k, v) }
        val a = JSONObject(Net.get(u.build().toString())).optJSONObject("query")?.optJSONArray("pages") ?: return emptyList()
        return List(a.length()) { a.getJSONObject(it) }.sortedBy { it.optInt("index") }
            .map { Hit(it.optString("title"), it.optString("fullurl"), tidy(it.optString("extract"), 450)) }.filter { it.text.isNotEmpty() }
    }

    private fun tidy(s: String, max: Int) = s.replace(Regex("\\s+"), " ").trim().let { if (it.length > max) it.take(max) + "…" else it }

    fun forModel(hits: List<Hit>) = if (hits.isEmpty()) "Nothing was found, or there is no internet right now. Say so honestly."
        else hits.withIndex().joinToString("\n") { (i, h) -> "${i + 1}. ${h.title}: ${h.text}" } +
            "\nThese are the results. Answer the question from them now."
}

/** Finds chat models on Hugging Face that this app can run. */
object Hub {
    class Repo(val id: String, val downloads: Int)

    fun search(q: String): List<Repo> {
        val u = Uri.parse("https://huggingface.co/api/models").buildUpon().appendQueryParameter("search", q)
            .appendQueryParameter("filter", "gguf").appendQueryParameter("sort", "downloads").appendQueryParameter("limit", "30")
        val a = JSONArray(Net.get(u.build().toString()))
        return List(a.length()) { a.getJSONObject(it) }.map { Repo(it.getString("id"), it.optInt("downloads")) }
    }

    fun files(repo: String): List<Model> {
        val a = JSONArray(Net.get("https://huggingface.co/api/models/$repo/tree/main?recursive=true"))
        return List(a.length()) { a.getJSONObject(it) }.mapNotNull { f ->
            val path = f.getString("path"); val low = path.lowercase()
            // Leaves out picture readers, helper files and models split over several files.
            if (!low.endsWith(".gguf") || Regex("mmproj|imatrix|-of-\\d|draft|dflash").containsMatchIn(low)) return@mapNotNull null
            val name = path.substringAfterLast('/').removeSuffix(".gguf")
            val sha = f.optJSONObject("lfs")?.optString("oid").orEmpty()
            Model("$repo/$path", name, "m" + (sha.take(16).ifEmpty { Integer.toHexString("$repo/$path".hashCode()) }) + ".gguf", f.getLong("size"),
                sha, "https://huggingface.co/$repo/resolve/main/" + path.split('/').joinToString("/") { Uri.encode(it) })
        }.sortedBy { it.size }
    }

    /** Reads "owner/name" out of a pasted link or name, or returns null for ordinary search words. */
    fun repoIn(s: String): String? {
        val t = s.trim().substringAfter("huggingface.co/", s.trim()).substringBefore('?').trim('/')
        val p = t.split('/')
        return if (p.size >= 2 && p.take(2).all { Regex("[\\w.-]+").matches(it) } && ' ' !in t) p[0] + "/" + p[1] else null
    }
}
