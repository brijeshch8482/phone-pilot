package dev.phonepilot.core

/**
 * Tells Hindi from English, so that the app answers in the language it was spoken to.
 *
 * The script is not enough: Hindi is often typed in Latin letters, and the Hindi speech service
 * writes English in Hindi letters, such as "ओपन यूट्यूब".
 */
object Language {
    private fun words(text: String) = text.trim().split(Regex("\\s+")).toSet()

    /** Commands in Hindi. One of them settles it, as in "YouTube open karo". */
    private val hindiVerbs = words(
        """
        karo kardo karna karke kariye kijiye kholo kholna khol chalao chala chalana lagao laga lagana bajao dikhao dikha batao bata bataiye bhejo bhej bhejna
        likho likh likhna dhundo dhoondo dhundho hatao mitao bolo sunao padho padhkar jao rakho lelo dedo
        करो कर करना करके करिए कीजिए कीजिये करदो खोलो खोल खोलना खोलिए चलाओ चला चलाना लगाओ लगा लगाना बजाओ बजा दिखाओ दिखा दिखाना बताओ बता बताना बताइए बताइये
        भेजो भेज भेजना भेजिए लिखो लिख लिखना ढूंढो ढूंढ ढूंढना खोजो खोज हटाओ हटा मिटाओ मिटा बोलो बोल बोलना सुनाओ सुना पढ़ो पढ़ पढ़कर जाओ रखो दो दे दीजिए लो देखो बनाओ बना डालो रोको
        """,
    )

    /** English words that open a command or a question. */
    private val englishStarts = words(
        """
        open play search send call tell show set turn go find write type read start stop close take what what's which who when where why how is are can could would will
        do does did please hey hi hello check message text make add create delete remove scroll look give let book navigate i i'm the my any
        ओपन प्ले सेंड टेल शो सेट टर्न गो फाइंड राइट टाइप रीड स्टार्ट क्लोज टेक व्हाट व्हाट्स वॉट विच हू व्हेन वेन व्हेयर वेयर व्हाई हाउ इज आर कैन कुड वुड विल डू डज
        प्लीज हेलो हैलो हाय चेक मेक ऐड एड क्रिएट डिलीट रिमूव स्क्रॉल लुक गिव लेट द माय आई
        """,
    )

    /** Everyday Hindi words that also appear in names and song titles. */
    private val hindiWords = words(
        """
        hai hain tha thi hua kya kaun kaise kaisa kaisi kab kahan kyon kyun kitna kitne kitni mera mere meri mujhe tum tera tere teri aap apna apne yeh ye woh wo ka ke ki ko se mein pe
        aur nahi nahin haan abhi kal aaj wala wale wali gaana gaane gana bhai koi kuch sab bahut accha acha theek
        है हैं था थी थे हुआ क्या कौन कौनसा कैसे कैसा कैसी कब कहां क्यों कितना कितने कितनी मेरा मेरे मेरी मुझे मैं मैंने तुम तू तेरा तेरे तेरी आप अपना अपने अपनी यह ये वह वो का के की को से में पे पर ने
        और नहीं नही हां अभी कल आज वाला वाले वाली गाना गाने भाई कोई कुछ सब बहुत अच्छा ठीक रहा रहे रही जो तो भी ही हो एक इस उस
        """,
    )

    /** Common English words. "to" and "me" are left out, as they are Hindi words too. */
    private val englishWords = words(
        """
        the and that this it you of for with from then now next after also want need have has some an at in on let please is are was open play set stop send tell search show
        द एंड ऐंड दैट दिस इट यू ऑफ फॉर फ़ॉर विद फ्रॉम देन नाउ नेक्स्ट आफ्टर ऑल्सो आल्सो वांट वॉन्ट नीड हैव हैज़ हैज सम एन ऐन एट इन ऑन टू माय माई मी लेट्स इज आर वाज
        ओपन प्ले सेट स्टॉप सेंड टेल सर्च शो कॉल टर्न आई आइ प्लीज
        """,
    )

    private val hindiEnding = Regex("[\\u0900-\\u097F]+(?:ाओ|ाइए|िए|िये|ूं|ेगा|ेगी|ेंगे|ोगे)")
    private val hindiLetter = Regex("[\\u0904-\\u0939\\u0958-\\u0961]")

    fun hasHindiLetters(text: String) = hindiLetter.containsMatchIn(text)

    /** Text in quotes is a message or a title, not the user's own words. */
    fun isHindi(text: String): Boolean {
        val own = text.replace(Regex("[\"“][^\"”]*[\"”]"), " ").ifBlank { text }
        val said = own.lowercase().replace('ँ', 'ं').replace('’', '\'').split(Regex("[^\\p{L}\\p{M}\\p{N}']+")).filter { it.isNotEmpty() }
        return when {
            said.firstOrNull() in englishStarts && said.none { it in hindiVerbs && it !in englishStarts } -> false
            said.any { it in hindiVerbs || hindiEnding.matches(it) } -> true
            // The Hindi speech service can put a Hindi word into an English sentence, and the other way round.
            said.any { it in englishWords } && said.count { it in englishWords } > said.count { it in hindiWords } -> false
            said.any { it in hindiWords } -> true
            else -> hasHindiLetters(own)
        }
    }
}
