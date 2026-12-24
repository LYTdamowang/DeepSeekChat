package com.deepseekchat.util.rag

import java.util.Locale
import kotlin.math.ln

/**
 * Lightweight CJK + alphanumeric tokenizer, stopword filter, and BM25 scorer for Android SQLite FTS4.
 * Tokenizing CJK text into bigrams + unigrams ensures FTS4 matches Chinese phrases
 * across all Android devices (API 26+) without needing custom native ICU tokenizers.
 */
object ChineseTokenizer {
    private val latinTokenRegex = Regex("[a-z0-9_+#.-]{2,}")
    private val cjkPhraseSplitRegex = Regex("[^\\p{IsHan}]+")

    private val chineseStopPhrases = listOf(
        "请问一下", "帮我查一下", "帮我看看", "告诉我", "我想知道", "能不能", "可不可以",
        "是什么", "是什么意思", "有什么", "有没有", "为什么", "怎么样", "怎么回事",
        "请问", "怎么", "什么", "如何", "一下", "可以", "能否", "帮我", "告诉",
        "这个", "那个", "这些", "那些", "以及", "因为", "所以", "但是", "如果",
        "需要", "应该", "关于", "我们", "你们", "他们", "她们", "它们", "是否",
        "多少", "哪些", "哪里", "哪位", "现在", "目前", "这里", "那里", "还是",
        "或者", "然后", "就是", "只是", "不是", "没有", "已经", "可能", "比较",
        "非常", "特别", "觉得", "希望", "麻烦", "谢谢", "你好", "您好", "一下吧",
        "里面", "文档里", "知识库里", "提到的", "说的", "写的"
    ).sortedByDescending { it.length }

    private val singleCharStopwords = setOf(
        '的', '了', '吗', '呢', '吧', '啊', '呀', '哦', '嘛', '着', '过', '地', '得',
        '是', '在', '有', '和', '与', '及', '或', '就', '都', '也', '还', '很', '太',
        '被', '把', '对', '给', '让', '向', '往', '从', '到', '用', '以', '而', '但',
        '却', '并', '又', '更', '最', '这', '那', '我', '你', '他', '她', '它', '们',
        '个', '种', '次', '下', '上', '里', '中', '请', '问', '想', '要', '会', '能',
        '可', '么', '什', '哪', '谁', '几', '呢'
    )

    private val stopBigrams = setOf(
        "请问", "怎么", "什么", "如何", "一下", "可以", "能否", "帮我", "告诉",
        "这个", "那个", "这些", "那些", "以及", "因为", "所以", "但是", "如果",
        "需要", "应该", "关于", "我们", "你们", "他们", "是否", "多少", "哪些",
        "哪里", "哪位", "目前", "现在", "这里", "那里", "还是", "或者", "然后",
        "就是", "只是", "不是", "没有", "已经", "可能", "比较", "非常", "特别",
        "觉得", "希望", "麻烦", "谢谢", "你好", "您好", "文档", "资料", "里面",
        "提到", "的是", "是在", "是有", "的和", "吗请", "一下", "意思", "时候",
        "东西", "地方", "问题", "一下"
    )

    fun tokenizeForIndex(text: String): String {
        return extractTokens(text).joinToString(" ")
    }

    fun buildFtsMatchQuery(query: String, maxTerms: Int = 20): String? {
        val tokens = extractQueryTokens(query).distinct().take(maxTerms)
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" OR ") { token ->
            val sanitized = token.replace("\"", "").trim()
            "\"$sanitized\""
        }
    }

    fun extractQueryTokens(query: String): List<String> {
        val lower = query.lowercase(Locale.ROOT)
        val latinTokens = latinTokenRegex.findAll(lower)
            .map { it.value.trim('.', '-', '_') }
            .filter { it.length >= 2 }
            .toList()

        val strippedCjk = stripStopPhrases(lower)
        val filteredCjkTokens = mutableListOf<String>()
        for (run in extractCjkRuns(strippedCjk)) {
            val cleanedRun = run.filterNot { it in singleCharStopwords }
            if (cleanedRun.length == 1) {
                filteredCjkTokens.add(cleanedRun)
            } else if (cleanedRun.length >= 2) {
                for (i in 0 until cleanedRun.length - 1) {
                    val bg = cleanedRun.substring(i, i + 2)
                    if (bg !in stopBigrams) {
                        filteredCjkTokens.add(bg)
                    }
                }
                if (cleanedRun.length <= 3) {
                    cleanedRun.forEach { filteredCjkTokens.add(it.toString()) }
                }
            }
        }

        val combined = (latinTokens + filteredCjkTokens).distinct()
        if (combined.isNotEmpty()) return combined

        // Fallback if query contained only stopwords / very short terms
        val fallback = mutableListOf<String>()
        fallback.addAll(latinTokens)
        for (run in extractCjkRuns(lower)) {
            if (run.length == 1) {
                fallback.add(run)
            } else {
                for (i in 0 until run.length - 1) {
                    fallback.add(run.substring(i, i + 2))
                }
                if (run.length <= 3) {
                    run.forEach { fallback.add(it.toString()) }
                }
            }
        }
        return fallback.distinct()
    }

    fun extractExactPhrases(query: String): List<String> {
        val lower = query.lowercase(Locale.ROOT)
        val phrases = mutableListOf<String>()
        latinTokenRegex.findAll(lower).forEach { match ->
            val token = match.value.trim('.', '-', '_')
            if (token.length >= 2) phrases.add(token)
        }
        val stripped = stripStopPhrases(lower)
        for (part in stripped.split(cjkPhraseSplitRegex)) {
            val cleaned = part.trim { it in singleCharStopwords }
            if (cleaned.length in 2..6 && cleaned !in stopBigrams) {
                phrases.add(cleaned)
            } else if (cleaned.length > 6) {
                phrases.add(cleaned.substring(0, 4))
            }
        }
        return phrases.distinct()
    }

    fun computeQueryCoverage(queryTokens: List<String>, docTokenizedText: String): Double {
        val uniqueQuery = queryTokens.distinct()
        if (uniqueQuery.isEmpty() || docTokenizedText.isBlank()) return 0.0
        val docTokenSet = docTokenizedText.split(' ').toHashSet()
        val matched = uniqueQuery.count { it in docTokenSet }
        return matched.toDouble() / uniqueQuery.size.toDouble()
    }

    fun computeExactPhraseBonus(exactPhrases: List<String>, rawDocContent: String): Double {
        if (exactPhrases.isEmpty() || rawDocContent.isBlank()) return 0.0
        val lowerDoc = rawDocContent.lowercase(Locale.ROOT)
        var hits = 0
        for (phrase in exactPhrases) {
            if (phrase in lowerDoc) hits++
        }
        return (hits.toDouble() / exactPhrases.size.toDouble()).coerceIn(0.0, 1.0)
    }

    /**
     * Calibrated offline relevance score in [0, 0.99], avoiding the naive bm25/maxBm25
     * distortion where even a weakly matching top chunk displayed 100%.
     */
    fun computeCalibratedOfflineScore(
        bm25Raw: Double,
        coverage: Double,
        exactBonus: Double
    ): Double {
        if (bm25Raw <= 0.0) return 0.0
        val bm25Sat = bm25Raw / (bm25Raw + 2.2)
        return (0.62 * bm25Sat + 0.26 * coverage + 0.12 * exactBonus).coerceIn(0.0, 0.99)
    }

    fun passesOfflineGate(
        bm25Raw: Double,
        coverage: Double,
        exactBonus: Double
    ): Boolean {
        return bm25Raw >= 0.55 && (coverage >= 0.20 || exactBonus > 0.0)
    }

    fun extractTokens(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val lower = text.lowercase(Locale.ROOT)
        val tokens = mutableListOf<String>()
        latinTokenRegex.findAll(lower).forEach {
            val cleaned = it.value.trim('.', '-', '_')
            if (cleaned.length >= 2) tokens.add(cleaned)
        }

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

    private fun stripStopPhrases(input: String): String {
        var result = input
        for (phrase in chineseStopPhrases) {
            if (result.contains(phrase)) {
                result = result.replace(phrase, " ")
            }
        }
        return result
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
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B ||
            block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
    }
}
