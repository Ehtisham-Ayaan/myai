package com.ehti.petpal

import android.app.Application
import android.content.Context
import android.content.SharedPreferences

class App : Application() {
    val prefs: SharedPreferences by lazy { getSharedPreferences("pet", Context.MODE_PRIVATE) }
    val model by lazy { ModelStore(this) }
    val brain by lazy { Brain(this) }
    val speech by lazy { SpeechPacks(this, prefs) }
    override fun onCreate() { super.onCreate(); speech.watch() }
}

/** What the person chose about their pet. */
class Pet(private val p: SharedPreferences) {
    var name by Text("name", "Lumi")
    var human by Text("human", "")
    var instructions by Text("instructions", "")
    var searchKey by Text("searchKey", "")
    var language by Text("language", "en-US")
    var pitch: Float get() = p.getFloat("pitch", 1.3f); set(v) = p.edit().putFloat("pitch", v).apply()
    var rate: Float get() = p.getFloat("rate", 1.05f); set(v) = p.edit().putFloat("rate", v).apply()
    /** TinyASR listens, and not the phone's own recognition. */
    var tinyEars: Boolean get() = p.getBoolean("tinyEars", true); set(v) = p.edit().putBoolean("tinyEars", v).apply()
    /** For the phone's own recognition: without the internet. */
    var offlineEars: Boolean get() = p.getBoolean("offlineEars", false); set(v) = p.edit().putBoolean("offlineEars", v).apply()

    var search: Boolean get() = p.getBoolean("search", true); set(v) = p.edit().putBoolean("search", v).apply()
    var think: Boolean get() = p.getBoolean("think", false); set(v) = p.edit().putBoolean("think", v).apply()
    var context: Int get() = p.getInt("context", 4096); set(v) = p.edit().putInt("context", v).apply()

    init { // version 1.0 had a "nature" box: keep it as instructions if it was changed
        p.getString("nature", null)?.let {
            if (it != OLD_NATURE && instructions.isEmpty()) instructions = it
            p.edit().remove("nature").apply()
        }
    }

    private inner class Text(val key: String, val default: String) {
        operator fun getValue(o: Any?, k: kotlin.reflect.KProperty<*>): String = p.getString(key, null) ?: default
        operator fun setValue(o: Any?, k: kotlin.reflect.KProperty<*>, v: String) = p.edit().putString(key, v.trim()).apply()
    }

    /** The languages on the Orb keyboard, in the order the globe key goes through them. */
    var keyboardLanguages: List<Language>
        get() = p.getString("keyboardLanguages", null)?.split(',')?.mapNotNull(Language::find)?.ifEmpty { null } ?: listOf(Language.of("en-US"), Language.of(language)).distinct()
        set(v) = p.edit().putString("keyboardLanguages", v.joinToString(",") { it.tag }).apply()
    var keyboardLanguage: Language
        get() = keyboardLanguages.let { all -> p.getString("keyboardLanguage", null)?.let(Language::find)?.takeIf { it in all } ?: all.first() }
        set(v) = p.edit().putString("keyboardLanguage", v.tag).apply()

    companion object {
        private const val OLD_NATURE = "a tiny ancient spirit creature who lives inside a glowing magic orb. Playful, " +
            "loyal, a bit cheeky, curious about the human world, greedy for stardust, and deeply fond of your human."
        const val CHARACTER = "playful, loyal, a bit cheeky, curious about the human world, greedy for stardust, and deeply fond of"
        val CONTEXTS = listOf(4096, 8192, 16384)
        val LANGUAGES = listOf("en-US" to "English", "ur-PK" to "Urdu", "hi-IN" to "Hindi")
    }
}
