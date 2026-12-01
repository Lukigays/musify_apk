package com.music.bitchord.audio

/**
 * Strips non-lexical vocalization syllables ("la la la", "mm", "ooh") from
 * sung speech-recognition transcripts so real words become a clean search query.
 */
object SungLyrics {

    const val MIN_WORDS: Int = 2
    const val MAX_WORDS: Int = 12

    private val FILLERS = setOf(
        "la", "lah", "na", "nah", "da", "dah", "doo", "dum", "ba", "pa", "ra",
        "oh", "ooh", "oooh", "ah", "aah", "eh", "er", "mm", "mmm", "mhm", "hmm",
        "hm", "uh", "um", "uhh",
    )

    fun normalize(transcript: String): String =
        words(transcript)
            .filterNot(::isFiller)
            .joinToString(" ")

    fun searchPhrase(transcript: String): String? {
        val kept = words(transcript).filterNot(::isFiller)
        if (kept.size < MIN_WORDS) return null
        return kept.take(MAX_WORDS).joinToString(" ")
    }

    fun words(text: String): List<String> {
        val out = ArrayList<String>()
        val token = StringBuilder()
        for (character in text) {
            val holds = character.isLetterOrDigit() || character == '\'' || character == '\u2019'
            if (holds) {
                token.append(character)
            } else if (token.isNotEmpty()) {
                out.add(token.toString())
                token.clear()
            }
        }
        if (token.isNotEmpty()) out.add(token.toString())
        return out
    }

    fun isFiller(word: String): Boolean {
        val trimmed = word.trim('\'', '\u2019').lowercase()
        if (trimmed.isEmpty()) return true
        if (trimmed in FILLERS) return true
        val drawnOut = trimmed.length >= 2 && trimmed.all { it == trimmed.first() }
        return drawnOut || collapsesToFiller(trimmed)
    }

    private fun collapsesToFiller(word: String): Boolean {
        val collapsed = StringBuilder()
        for (character in word) {
            if (collapsed.isEmpty() || collapsed.last() != character) collapsed.append(character)
        }
        return collapsed.toString() in FILLERS
    }
}
