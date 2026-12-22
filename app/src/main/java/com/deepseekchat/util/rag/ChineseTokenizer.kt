package com.deepseekchat.util.rag

import java.util.Locale
import kotlin.math.ln

/**
 * Lightweight CJK + alphanumeric tokenizer and BM25 scorer for Android SQLite FTS4.
 * Tokenizing CJK text into bigrams + unigrams ensures FTS4 matches Chinese phrases
 * across all Android devices (API 26+) without needing custom native ICU tokenizers.
 */
object ChineseTokenizer {
    private val latinTokenRegex = Regex("[a-z0-9_+#.-]{2,}")

    fun tokenizeForIndex(text: String): String {
        return extractTokens(text).joinToString(" ")
    }

    fun buildFtsMatchQuery(query: String, maxTerms: Int = 12): String? {
        val tokens = extractQueryTokens(query).distinct().take(maxTerms)
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" OR ") { token ->
            val sanitized = token.replace("\"", "")
            "\"$sanitized\""
        }
    }

    fun extractQueryTokens(query: String): List<String> {
        val lower = query.lowercase(Locale.ROOT)
        val tokens = mutableListOf<String>()
        latinTokenRegex.findAll(lower).forEach { tokens.add(it.value) }

        val cjkRuns = extractCjkRuns(lower)
        for (run in cjkRuns) {
            if (run.length == 1) {
                tokens.add(run)
            } else {
                for (i in 0 until run.length - 1) {
                    tokens.add(run.substring(i, i + 2))
                }
                if (run.length <= 3) {
                    run.forEach { tokens.add(it.toString()) }
                }
            }
        }
        return tokens.distinct()
    }

    fun extractTokens(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val lower = text.lowercase(Locale.ROOT)
        val tokens = mutableListOf<String>()
        latinTokenRegex.findAll(lower).forEach { tokens.add(it.value) }

        for (run in extractCjkRuns(lower)) {
            for (ch in run) {
                tokens.add(ch.toString())
            }
            for (i in 0 until run.length - 1) {
                tokens.add(run.substring(i, i + 2))
            }
        }
        return tokens
    }

    fun scoreBm25(
        queryTokens: List<String>,
        docTokenizedTexts: List<String>,
        k1: Double = 1.5,
        b: Double = 0.75
    ): List<Double> {
        if (queryTokens.isEmpty() || docTokenizedTexts.isEmpty()) {
            return List(docTokenizedTexts.size) { 0.0 }
        }
        val docs = docTokenizedTexts.map { text ->
            if (text.isBlank()) emptyList() else text.split(' ')
        }
        val avgLen = docs.map { it.size }.average().coerceAtLeast(1.0)
        val nDocs = docs.size.toDouble()
        val df = mutableMapOf<String, Int>()
        val docFreqMaps = docs.map { tokens ->
            val counts = mutableMapOf<String, Int>()
            tokens.forEach { t -> counts[t] = (counts[t] ?: 0) + 1 }
            counts.keys.forEach { t -> df[t] = (df[t] ?: 0) + 1 }
            counts
        }

        val uniqueQuery = queryTokens.distinct()
        return docs.indices.map { idx ->
            val docLen = docs[idx].size.toDouble()
            val tfMap = docFreqMaps[idx]
            var score = 0.0
            for (term in uniqueQuery) {
                val tf = (tfMap[term] ?: 0).toDouble()
                if (tf <= 0.0) continue
                val docFreq = (df[term] ?: 0).toDouble()
                val idf = ln(((nDocs - docFreq + 0.5) / (docFreq + 0.5)) + 1.0)
                val denom = tf + k1 * (1.0 - b + b * (docLen / avgLen))
                score += idf * ((tf * (k1 + 1.0)) / denom)
            }
            score
        }
    }

    private fun extractCjkRuns(text: String): List<String> {
        val runs = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in text) {
            if (isCjk(ch)) {
                current.append(ch)
            } else if (current.isNotEmpty()) {
                runs.add(current.toString())
                current.clear()
            }
        }
        if (current.isNotEmpty()) runs.add(current.toString())
        return runs
    }

    private fun isCjk(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch)
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
    }
}
