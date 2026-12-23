package dev.phonepilot.core

/**
 * Tells the user's words from the app's own voice. The microphone hears both while the app speaks,
 * so what it says is known and can be taken out.
 */
object Echo {
    private fun split(text: String) = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun plain(word: String) = word.lowercase().replace('ँ', 'ं').filter { it.isLetterOrDigit() || it.category.code.startsWith("M") }

    /** The same word, allowing for small mistakes of the speech service. */
    private fun same(a: String, b: String): Boolean {
        if (a == b) return true
        val longest = maxOf(a.length, b.length)
        return longest >= 4 && distance(a, b) * 3 <= longest
    }

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1)
            next[0] = i + 1
            for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            row = next
        }
        return row[b.length]
    }

    /** How many words of [heard] the app did not say. */
    fun newWords(heard: String, said: List<String>): Int {
        val own = said.flatMap(::split).map(::plain)
        return split(heard).map(::plain).count { word -> word.isNotEmpty() && own.none { same(word, it) } }
    }

    /** [heard] without the app's own words at its start; empty if there was nothing else. */
    fun strip(heard: String, said: List<String>): String {
        if (said.isEmpty()) return heard.trim()
        if (newWords(heard, said) == 0) return ""
        val own = said.flatMap(::split).map(::plain)
        val words = split(heard)
        // The longest start that is mostly the app's voice.
        var end = 0
        var matches = 0
        words.forEachIndexed { i, word ->
            if (own.any { same(plain(word), it) }) {
                matches++
                if (matches >= 2 && matches * 10 >= (i + 1) * 7) end = i + 1
            }
        }
        return words.drop(end).joinToString(" ")
    }
}
