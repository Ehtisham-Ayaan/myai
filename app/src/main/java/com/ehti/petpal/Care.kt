package com.ehti.petpal

/** A small model can't be relied on when someone says they want to die, so these words are fixed. */
object Care {
    private val signs = Regex(
        "kill(ing)? myself|suicid|end(ing)? my (own )?life|(don.?t|do not) (want|wanna)( to)? (live|be alive|exist)|" +
            "(want|wanna|going)( to)? die\\b|(hurt|harm|cut)(ting|ing)? myself|better off dead|" +
            "khud ?kh?ushi|marna chaht|jeena nahi|خودکشی|مرنا چاہت|جینا نہیں چاہت|आत्महत्या|खुदकुशी|मरना चाहत|जीना नहीं चाहत",
        RegexOption.IGNORE_CASE)

    fun reply(said: String, language: String): String? = if (!signs.containsMatchIn(said)) null else when (language) {
        "ur-PK" -> "[sad] میں یہیں تمہارے ساتھ ہوں، اور تم میرے لیے بہت اہم ہو۔ لیکن میں صرف ایک چھوٹی سی روشنی ہوں، اور اس وقت تمہیں ایک انسان کی ضرورت ہے۔ مہربانی کر کے ابھی کسی ایسے کو فون کرو جس پر تمہیں بھروسہ ہے، اور اگر خطرہ ہے تو ایمرجنسی نمبر پر کال کرو۔ کیا تم اس وقت محفوظ ہو؟"
        "hi-IN" -> "[sad] मैं यहीं तुम्हारे साथ हूँ, और तुम मेरे लिए बहुत मायने रखते हो। लेकिन मैं बस एक छोटी सी रोशनी हूँ, और अभी तुम्हें एक इंसान की ज़रूरत है। अभी किसी ऐसे को फ़ोन करो जिस पर तुम्हें भरोसा है, और अगर ख़तरा है तो इमरजेंसी नंबर पर कॉल करो। क्या तुम अभी सुरक्षित हो?"
        else -> "[sad] I'm right here with you, and you matter so much to me. But I'm only a little light in an orb, and you deserve a real person right now. Please call someone you trust, and if you might act on this, call your local emergency number now. Are you safe at this moment?"
    }
}
