package com.example.ai

import java.text.BreakIterator
import java.util.Locale

/**
 * Fast, offline extractive summarizer that ranks sentences by term frequency,
 * headline overlap, and lead position with redundancy suppression.
 * Runs in a few milliseconds with zero model downloads.
 */
object ExtractiveSummarizer {

    fun summarize(
        articleTitle: String,
        articleText: String,
        maxBullets: Int = 2,
    ): List<String> {
        val cleanedBody = articleText
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
        if (cleanedBody.length < MIN_BODY_CHARS) return emptyList()

        val rawSentences = splitSentences(cleanedBody)
        val titleTokens = tokenize(articleTitle)
        val candidates = rawSentences
            .mapIndexedNotNull { index, sentence ->
                val trimmed = sentence.trim()
                if (trimmed.length !in MIN_SENTENCE_CHARS..MAX_SENTENCE_CHARS) return@mapIndexedNotNull null
                if (isBoilerplateOrNoise(trimmed)) return@mapIndexedNotNull null
                val tokens = tokenize(trimmed)
                if (tokens.size < 4) return@mapIndexedNotNull null
                if (titleTokens.isNotEmpty() && jaccard(tokens.toSet(), titleTokens.toSet()) >= 0.8) {
                    return@mapIndexedNotNull null
                }
                SentenceCandidate(
                    index = index,
                    text = trimmed,
                    tokens = tokens,
                    tokenSet = tokens.toSet(),
                )
            }

        if (candidates.isEmpty()) return emptyList()
        if (candidates.size <= maxBullets) return candidates.map { it.text }

        // Build normalized term frequency map across all candidate sentences.
        val frequencies = HashMap<String, Int>()
        for (candidate in candidates) {
            for (token in candidate.tokens) {
                frequencies[token] = (frequencies[token] ?: 0) + 1
            }
        }
        val maxFreq = (frequencies.values.maxOrNull() ?: 1).toDouble()
        val titleSet = titleTokens.toSet()

        val scored = candidates.map { candidate ->
            val tfScore = candidate.tokens.sumOf { (frequencies[it] ?: 0) / maxFreq } /
                kotlin.math.sqrt(candidate.tokens.size.toDouble())
            val titleOverlap = if (titleSet.isNotEmpty()) {
                candidate.tokenSet.intersect(titleSet).size.toDouble() / titleSet.size.toDouble()
            } else {
                0.0
            }
            val leadBonus = when (candidate.index) {
                0 -> 0.55
                1 -> 0.35
                2 -> 0.20
                else -> 0.0
            }
            val lengthFactor = when {
                candidate.text.length < 60 -> 0.85
                candidate.text.length > 220 -> 0.90
                else -> 1.0
            }
            val score = (tfScore + titleOverlap * 0.8 + leadBonus) * lengthFactor
            candidate to score
        }.sortedByDescending { it.second }

        val selected = mutableListOf<SentenceCandidate>()
        for ((candidate, _) in scored) {
            if (selected.size >= maxBullets) break
            val isRedundant = selected.any { picked ->
                jaccard(candidate.tokenSet, picked.tokenSet) >= 0.52
            }
            if (!isRedundant) {
                selected += candidate
            }
        }

        // Fallback if redundancy filtering left fewer than requested bullets.
        if (selected.size < maxBullets) {
            for ((candidate, _) in scored) {
                if (selected.size >= maxBullets) break
                if (selected.none { it.index == candidate.index }) {
                    selected += candidate
                }
            }
        }

        return selected
            .sortedBy { it.index }
            .map { it.text }
    }

    /**
     * Condenses a full article down to its highest-signal sentences within [maxChars] so on-device
     * Gemini Nano prefill stays fast while still seeing key points from across the whole article.
     */
    fun condenseForPrompt(
        articleTitle: String,
        articleText: String,
        maxSentences: Int = 7,
        maxChars: Int = 1_800,
    ): String {
        val cleanedBody = articleText
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
        if (cleanedBody.length <= maxChars) return cleanedBody

        val selected = summarize(
            articleTitle = articleTitle,
            articleText = cleanedBody,
            maxBullets = maxSentences,
        )
        val joined = if (selected.size >= 2) {
            selected.joinToString(" ")
        } else {
            cleanedBody
        }
        return if (joined.length > maxChars) {
            joined.substring(0, maxChars).substringBeforeLast(' ')
        } else {
            joined
        }
    }

    private fun splitSentences(text: String): List<String> {
        val iterator = BreakIterator.getSentenceInstance(Locale.US)
        iterator.setText(text)
        val merged = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val part = text.substring(start, end).trim()
            if (part.isNotEmpty()) {
                if (merged.isNotEmpty() && endsWithAbbreviation(merged.last())) {
                    merged[merged.lastIndex] = "${merged.last()} $part"
                } else {
                    merged += part
                }
            }
            start = end
            end = iterator.next()
        }
        return merged
    }

    private fun endsWithAbbreviation(sentence: String): Boolean {
        val lastWord = sentence.substringAfterLast(' ').lowercase(Locale.US)
        return lastWord in ABBREVIATIONS
    }

    private fun isBoilerplateOrNoise(sentence: String): Boolean {
        if (sentence.contains("http://", ignoreCase = true) ||
            sentence.contains("https://", ignoreCase = true)
        ) {
            return true
        }
        val lower = sentence.lowercase(Locale.US)
        return NOISE_PHRASES.any { lower.contains(it) }
    }

    private fun tokenize(text: String): List<String> {
        return WORD_REGEX.findAll(text.lowercase(Locale.US))
            .map { it.value }
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .toList()
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val intersection = a.intersect(b).size.toDouble()
        val union = (a.size + b.size - intersection).coerceAtLeast(1.0)
        return intersection / union
    }

    private data class SentenceCandidate(
        val index: Int,
        val text: String,
        val tokens: List<String>,
        val tokenSet: Set<String>,
    )

    private const val MIN_BODY_CHARS = 80
    private const val MIN_SENTENCE_CHARS = 35
    private const val MAX_SENTENCE_CHARS = 290

    private val MULTI_WHITESPACE_REGEX = Regex("""\s+""")
    private val WORD_REGEX = Regex("""[a-z0-9]+""")

    private val ABBREVIATIONS = setOf(
        "mr.", "mrs.", "ms.", "dr.", "prof.", "sr.", "jr.", "st.", "vs.", "etc.",
        "e.g.", "i.e.", "u.s.", "u.k.", "u.n.", "no.", "fig.", "jan.", "feb.",
        "mar.", "apr.", "aug.", "sept.", "oct.", "nov.", "dec.",
    )

    private val NOISE_PHRASES = listOf(
        "subscribe to our newsletter",
        "sign up for our",
        "all rights reserved",
        "read more:",
        "click here",
        "follow us on",
        "affiliate link",
        "earn a commission",
    )

    private val STOP_WORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "are", "was", "were",
        "been", "being", "have", "has", "had", "not", "but", "you", "your", "their",
        "there", "they", "them", "she", "her", "his", "him", "its", "our", "out",
        "about", "into", "over", "after", "under", "again", "more", "most", "some",
        "such", "only", "own", "same", "than", "too", "very", "can", "will", "just",
        "should", "now", "also", "would", "could", "said", "says", "one", "two",
        "who", "what", "when", "where", "why", "how", "all", "any", "both", "each",
        "few", "other", "while", "which", "these", "those", "because", "before",
        "between", "during", "through", "until", "against", "among", "around",
        "like", "new", "even", "may", "might", "much", "many", "still", "well",
    )
}
