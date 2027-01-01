package com.ehti.petpal

import java.text.Normalizer
import java.util.Locale

/** The letter keys for a language: three rows, a second set behind Shift, and what each key offers when it is held. */
class Keys(rows: String, shifted: String? = null, holds: String = "", val stop: String = ".", val comma: String = ",", private val locale: Locale = Locale.ROOT, val own: Boolean = true) {
    val low = split(rows)
    private val up = shifted?.let(::split)
    /** The letters have capitals, or a second set takes their place. */
    val cased = up == null && low[0].any { it.uppercase(locale) != it }
    val shifts = up != null || cased
    private val holds = holds.split(' ').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=').split(',') }

    /** The letter at a place, or the same one again where there is nothing behind Shift. */
    fun letter(row: Int, i: Int, shift: Boolean) = low[row][i].let { l ->
        if (!shift) l else if (up != null) up.getOrNull(row)?.getOrNull(i)?.takeIf { it != "-" } ?: l else if (l == "ß") "ẞ" else l.uppercase(locale)
    }
    fun held(row: Int, i: Int, shift: Boolean): List<String> {
        val l = low[row][i]
        val more = holds[l] ?: if (up == null && l.length == 1 && l[0] in 'a'..'z') LATIN[l[0]].orEmpty() else emptyList()
        val other = if (up == null) null else letter(row, i, !shift).takeIf { it != letter(row, i, shift) }
        return listOfNotNull(DIGITS.getOrNull(i).takeIf { row == 0 }, other) + more.map { if (shift && up == null) it.uppercase(locale) else it }
    }

    companion object {
        private val DIGITS = "1 2 3 4 5 6 7 8 9 0".split(' ')
        private fun split(s: String) = s.split('/').map { it.trim().split(' ') }
        private const val QWERTY = "q w e r t y u i o p / a s d f g h j k l / z x c v b n m"
        private const val CYRILLIC = "й ц у к е н г ш щ з х / ф ы в а п р о л д ж э / я ч с м и т ь б ю"
        private val LATIN = mapOf(
            'a' to "à á â ä æ ã å ā ą ă", 'c' to "ç ć č ċ", 'd' to "ď đ ð", 'e' to "è é ê ë ē ę ė ě ə", 'g' to "ğ ģ ġ", 'h' to "ħ", 'i' to "ì í î ï ī į ı",
            'k' to "ķ", 'l' to "ł ľ ļ ĺ", 'n' to "ñ ń ň ņ", 'o' to "ò ó ô ö õ ø œ ō ő", 'r' to "ř ŕ", 's' to "ß ś š ş ș", 't' to "ť ț ţ þ", 'u' to "ù ú û ü ū ů ű ų",
            'w' to "ŵ", 'y' to "ý ÿ", 'z' to "ž ź ż").mapValues { it.value.split(' ') }
        private val ENGLISH = Keys(QWERTY)
        private val VOICE_ONLY = Keys(QWERTY, own = false)

        /** Latin letters, with the language's own ones first when a key is held. */
        private fun latin(l: Language, own: String, rows: String = QWERTY): Keys {
            val odd = mapOf('æ' to 'a', 'ß' to 's', 'ł' to 'l', 'đ' to 'd', 'ð' to 'd', 'ø' to 'o', 'œ' to 'o', 'ı' to 'i', 'ə' to 'e', 'þ' to 't', 'ơ' to 'o', 'ư' to 'u')
            val by = own.groupBy { odd[it] ?: Normalizer.normalize("$it", Normalizer.Form.NFD)[0] }
            val holds = by.entries.joinToString(" ") { (k, v) -> "$k=" + (v.map { "$it" } + LATIN[k].orEmpty()).distinct().joinToString(",") }
            return Keys(rows, holds = holds, locale = Locale.forLanguageTag(l.tag))
        }
        private fun cyrillic(holds: String = "", rows: String = CYRILLIC) = Keys(rows, holds = "е=ё ь=ъ $holds")

        fun of(l: Language): Keys = when (l.code) {
            "en" -> ENGLISH
            // The phonetic layout, where ق is on Q and ر on R.
            "ur" -> Keys("ق و ع ر ت ے ء ی ہ پ / ا س د ف گ ح ج ک ل / ز ش چ ط ب ن م", "ْ ّ ٰ ڑ ٹ َ ئ ِ ۃ ُ / آ ص ڈ - غ ھ ض خ - / ذ ژ ث ظ - ں -",
                "و=ؤ ا=أ,إ ہ=ۂ ل=لا ی=ي", "۔", "،")
            "ar" -> Keys("ض ص ث ق ف غ ع ه خ ح ج / ش س ي ب ل ا ت ن م ك ط / ذ ء ؤ ر ى ة و ز ظ د", holds = "ا=أ,إ,آ,ٱ ي=ئ,ى ه=ة ل=لا,لأ,لإ,لآ ك=گ ج=چ ب=پ ف=ڤ ء=َ,ُ,ِ,ّ,ْ,ً,ٌ,ٍ", comma = "،")
            "fa" -> Keys("ض ص ث ق ف غ ع ه خ ح ج چ / ش س ی ب ل ا ت ن م ک گ / ظ ط ژ ز ر ذ د پ و", holds = "ا=آ,أ,إ,ء ی=ئ,ي ه=\u200C,ة,ۀ و=ؤ", comma = "،")
            "ku-Sorani" -> Keys("ق و ە ر ت ی ێ ئ ۆ پ / ا س ش د ف ه ژ ل ک گ / ز ع ح ج چ خ ب ن م", holds = "ر=ڕ ل=ڵ و=وو ف=ڤ ع=غ ا=ئا ه=ھ", comma = "،")
            "hi", "mr" -> Keys("ौ ै ा ी ू ब ह ग द ज ड / ो े ् ि ु प र क त च ट / ॉ ं म न व ल स य", "औ ऐ आ ई ऊ भ ङ घ ध झ ढ / ओ ए अ इ उ फ ऱ ख थ छ ठ / ऑ ँ ण ऩ ळ श ष ञ",
                "ू=ृ,ऋ ु=ृ,ऋ ं=ः ड=ड़,ढ़,़ ज=ज़,ज्ञ ग=ग़ क=क़,क्ष प=फ़ त=त्र र=र् ो=ॅ स=ऽ", "।")
            "ru" -> cyrillic()
            "uk" -> cyrillic("г=ґ и=ы", "й ц у к е н г ш щ з х ї / ф і в а п р о л д ж є / я ч с м и т ь б ю")
            "be" -> cyrillic("г=ґ", "й ц у к е н г ш ў з х / ф ы в а п р о л д ж э / я ч с м і т ь б ю")
            "bg" -> Keys("я в е р т ъ у и о п ч / а с д ф г х й к л ш щ / з ь ц ж б н м ю", holds = "и=ѝ")
            "sr" -> Keys("љ њ е р т з у и о п ш / а с д ф г х ј к л ч ћ / ђ џ ц в б н м ж")
            "mk" -> Keys("љ њ е р т ѕ у и о п ш / а с д ф г х ј к л ч ќ / ѓ з џ ц в б н м ж", holds = "е=ѐ и=ѝ")
            "kk" -> cyrillic("а=ә и=і н=ң г=ғ у=ү,ұ к=қ о=ө х=һ")
            "ky" -> cyrillic("н=ң о=ө у=ү")
            "tt" -> cyrillic("а=ә о=ө у=ү ж=җ н=ң х=һ")
            "ba" -> cyrillic("а=ә о=ө у=ү г=ғ д=ҙ к=ҡ н=ң с=ҫ х=һ э=ә")
            "tg" -> cyrillic("г=ғ и=ӣ к=қ у=ӯ х=ҳ ч=ҷ")
            "mn" -> cyrillic("о=ө у=ү")
            "uz-Cyrl" -> cyrillic("у=ў к=қ г=ғ х=ҳ")
            "el" -> Keys("ς ε ρ τ υ θ ι ο π / α σ δ φ γ η ξ κ λ / ζ χ ψ ω β ν μ", holds = "ε=έ υ=ύ,ϋ,ΰ ι=ί,ϊ,ΐ ο=ό α=ά η=ή ω=ώ")
            "he" -> Keys("ק ר א ט ו ן ם פ / ש ד ג כ ע י ח ל ך ף / ז ס ב ה נ מ צ ת ץ", holds = "ש=₪")
            "fr" -> latin(l, "éèêëàâçùûîïôœæ", "a z e r t y u i o p / q s d f g h j k l m / w x c v b n")
            "de" -> latin(l, "äöüß", "q w e r t z u i o p ü / a s d f g h j k l ö ä / y x c v b n m")
            "es" -> latin(l, "ñáéíóúü", "q w e r t y u i o p / a s d f g h j k l ñ / z x c v b n m")
            "tr" -> latin(l, "çğıöşüâîû", "q w e r t y u ı o p ğ ü / a s d f g h j k l ş i / z x c v b n m ö ç")
            "az" -> latin(l, "çəğıöşü", "q ü e r t y u i o p ö ğ / a s d f g h j k l ı ə / z x c v b n m ç ş")
            "sv", "fi" -> latin(l, "åäö", "q w e r t y u i o p å / a s d f g h j k l ö ä / z x c v b n m")
            "da" -> latin(l, "æøå", "q w e r t y u i o p å / a s d f g h j k l æ ø / z x c v b n m")
            "no-Bokmål", "no-Nynorsk" -> latin(l, "øæå", "q w e r t y u i o p å / a s d f g h j k l ø æ / z x c v b n m")
            "et" -> latin(l, "äöõüšž", "q w e r t y u i o p ü õ / a s d f g h j k l ö ä / z x c v b n m")
            "is" -> latin(l, "áéíóúýþæöð", "q w e r t y u i o p ð / a s d f g h j k l æ ö / z x c v b n m þ")
            "pt" -> latin(l, "ãõáâàéêíóôúç"); "it" -> latin(l, "àèéìòù"); "pl" -> latin(l, "ąćęłńóśżź"); "cs" -> latin(l, "áčďéěíňóřšťúůýž"); "sk" -> latin(l, "áäčďéíĺľňóôŕšťúýž")
            "hu" -> latin(l, "áéíóöőúüű"); "ro" -> latin(l, "ăâîșț"); "hr", "bs", "sr_latn" -> latin(l, "čćžšđ"); "sl" -> latin(l, "čšž"); "lv" -> latin(l, "āčēģīķļņšūž"); "lt" -> latin(l, "ąčęėįšųūž")
            "sq" -> latin(l, "çë"); "nl" -> latin(l, "éëïóöü"); "af" -> latin(l, "êëéïôû"); "tk" -> latin(l, "äçňöşüýž"); "ku-Kurmanji" -> latin(l, "çêîşû"); "uz-Latn" -> latin(l, "ʻ")
            "id", "ms" -> latin(l, "é")
            "vi" -> latin(l, "ăâđêôơưáàảãạấầẩẫậắằẳẵặéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ")
            else -> VOICE_ONLY
        }

        /** Two pages of signs. */
        val SIGNS = listOf(
            listOf("1 2 3 4 5 6 7 8 9 0", "@ # $ _ & - + ( ) /", "* \" ' : ; ! ?"),
            listOf("~ ` | • √ π ÷ × § ∆", "£ € ₨ ₹ ^ ° = { } %", "\\ © ® ™ [ ] < >")).map { page -> page.map { it.split(' ') } }
        val SIGN_HOLDS = mapOf("$" to "₨ ₹ € £ ¥ ¢", "-" to "– — ·", "+" to "±", "(" to "[ { <", ")" to "] } >", "\"" to "“ ” „ « »", "'" to "‘ ’ ‹ ›", "!" to "¡", "?" to "¿ ؟", "%" to "‰", "*" to "★ †",
            "/" to "\\", ";" to "؛", "=" to "≠ ≈", "<" to "≤", ">" to "≥", "1" to "½ ¼ ⅓ ¹", "2" to "⅔ ²", "3" to "¾ ³", "0" to "° ∅").mapValues { it.value.split(' ') }
        val NUMBERS = listOf("1 2 3 -", "4 5 6 /", "7 8 9 :").map { it.split(' ') }
        val PHONE = listOf("1 2 3 +", "4 5 6 *", "7 8 9 #").map { it.split(' ') }
    }
}
