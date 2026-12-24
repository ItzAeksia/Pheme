package io.github.itzaeksia.pheme.modeltest

import java.text.Normalizer

class Word(val text: String, val start: Float)

/** A stretch of speech between pauses. [words] is empty when the model gives no word timings. */
class Phrase(val start: Float, val end: Float, val text: String, val words: List<Word>)

/** Joins a model's word pieces into words. A piece that starts with a space starts a new word. */
fun wordsFrom(tokens: Array<String>, times: FloatArray, offset: Float): List<Word> {
    if (tokens.isEmpty() || times.size != tokens.size) return emptyList()
    val words = mutableListOf<Word>()
    val current = StringBuilder()
    var start = 0f
    for (i in tokens.indices) {
        val piece = tokens[i].replace('▁', ' ')
        if (piece.startsWith(" ") || current.isEmpty()) {
            if (current.isNotBlank()) words += Word(current.trim().toString(), start)
            current.clear()
            start = offset + times[i]
        }
        current.append(piece)
    }
    if (current.isNotBlank()) words += Word(current.trim().toString(), start)
    return words
}

class Errors(val wrong: Int, val total: Int) {
    val percent get() = if (total == 0) 0f else 100f * wrong / total
}

private fun plainWords(text: String) = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKC)
    .replace(Regex("['’]"), "")
    .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ")
    .trim().split(" ").filter { it.isNotEmpty() }

/** Fewest words to change, add or remove to turn [heard] into [said], ignoring capitals and punctuation. */
fun countErrors(said: String, heard: String): Errors? {
    val a = plainWords(said)
    val b = plainWords(heard)
    if (a.isEmpty()) return null
    var previous = IntArray(b.size + 1) { it }
    for (i in 1..a.size) {
        val row = IntArray(b.size + 1)
        row[0] = i
        for (j in 1..b.size) {
            row[j] = minOf(previous[j] + 1, row[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        }
        previous = row
    }
    return Errors(previous[b.size], a.size)
}
