package dev.phonepilot.core

/** Spoken phrases that the app understands itself, without asking a model. */
object VoiceWords {
    private val end = setOf(
        "stop listening", "stop voice mode", "turn off voice mode", "exit voice mode", "voice mode off", "voice mode band karo", "voice band karo",
        "वॉइस मोड बंद करो", "वॉइस मोड बंद कर दो", "वॉइस बंद करो", "वॉयस मोड बंद करो", "वॉयस मोड बंद कर दो", "वॉयस बंद करो", "सुनना बंद करो",
    )
    private val name = Regex("^(?:(?:hey|hi|ok|okay|हे|हाय|ओके|सुनो|अरे)[\\s,]+)?(?:phone |फोन |फ़ोन )?(?:pilot|पायलट|पाइलट|पायलेट)(?=$|[\\s,.!।])[\\s,.!।]*", RegexOption.IGNORE_CASE)

    private val yes = setOf(
        "yes", "yeah", "yep", "ok", "okay", "sure", "send", "haan", "han", "haa", "ha", "ji", "theek", "bhejo", "bhej", "karo",
        "हाँ", "हां", "हा", "जी", "ओके", "ठीक", "भेज", "भेजो", "भेजिए", "करो", "करिए", "यस", "बिल्कुल", "सेंड",
    )
    private val no = setOf(
        "no", "nope", "not", "don't", "dont", "cancel", "stop", "wait", "nahi", "nahin", "mat", "ruko", "rehne",
        "नहीं", "नही", "नहि", "मत", "रुको", "रुक", "रुकिए", "रहने", "कैंसल", "कैंसिल", "रद्द", "नो", "अभी", "बाद",
    )

    /** A question back, or a wish to change something first. */
    private val unsure = setOf(
        "what", "who", "whom", "why", "which", "when", "but", "change", "first", "if", "kya", "kisko", "kaun", "kyon", "badal", "pehle", "lekin",
        "क्या", "किसको", "किसे", "कौन", "क्यों", "कब", "कौनसा", "बदल", "बदलो", "बदलकर", "पहले", "लेकिन", "पर", "मगर", "अगर", "फिर",
    )

    /** Only the exact phrase counts, so "stop listening to this song" is still a task. */
    fun endsVoiceMode(heard: String) = heard.trim().trimEnd('.', '।', '!').lowercase() in end

    private val stop = setOf(
        "stop", "stop it", "stop that", "stop now", "cancel", "cancel it", "cancel that", "ruko", "ruk jao", "bas", "bas karo", "band karo", "rehne do",
        "रुको", "रुक जाओ", "रुक जा", "बस", "बस करो", "बंद करो", "बंद कर दो", "रहने दो", "स्टॉप", "कैंसल", "कैंसल करो", "कैंसिल करो",
    )

    /** An order to stop the running task. Only the exact phrase counts, so "stop the music" is still a task. */
    fun stops(heard: String) = heard.trim().trimEnd('.', '।', '!').lowercase() in stop

    /** A yes that can't be mistaken for the app's own question, which it was spoken over. */
    fun saysYes(heard: String, over: List<String> = emptyList()) =
        words(heard).any { it in clearYes } || order.containsMatchIn(heard) && over.none { order.containsMatchIn(it) }

    /** "Do it", which the app never says when it asks. */
    private val order = Regex("(?<![\\p{L}\\p{M}])(?:भेज दो|भेज दे|भेजो|कर दो|कर दे|bhej do|bhejo|kar do|kardo)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE)

    private fun words(heard: String) = heard.lowercase().split(Regex("[\\s,.!?।]+")).filter { it.isNotEmpty() }

    private val clearYes = setOf("yes", "yeah", "yep", "haan", "han", "हाँ", "हां", "यस", "जी")

    /** What was said after the app's name, or null if it was not called by name. */
    fun afterName(heard: String): String? = name.find(heard.trim())?.let { heard.trim().substring(it.range.last + 1) }

    /**
     * Whether the answer to "shall I?" is yes. Null if that is not clear: a yes needs a short answer,
     * as a long one is probably part of another conversation, and any "no" wins.
     */
    fun yesOrNo(heard: String): Boolean? {
        val words = words(heard)
        return when {
            words.any { it in no } || words.firstOrNull() in setOf("ना", "na") -> false
            words.any { it in unsure } -> null
            words.size <= 6 && (words.any { it in yes } || order.containsMatchIn(heard)) -> true
            else -> null
        }
    }
}
