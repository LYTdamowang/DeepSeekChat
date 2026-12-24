package com.deepseekchat

import com.deepseekchat.data.remote.DeepSeekApi
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.toReadableAiText
import com.deepseekchat.util.rag.ChineseTokenizer
import com.deepseekchat.util.rag.EmbeddingClient
import com.deepseekchat.util.rag.TextCleaner
import com.deepseekchat.util.rag.TextSplitter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RagAlgorithmsTest {

    @Test
    fun textCleanerStripsDynamicPageHeadersAcrossChunks() {
        val chunks = listOf(
            "公司机密文档 第 1 页\n这是第一章关于鉴权的内容。",
            "公司机密文档 第 2 页\n这是第二章关于向量检索的内容。",
            "公司机密文档 第 3 页\n这是第三章关于对话树的内容。",
            "公司机密文档 第 4 页\n这是第四章关于压缩记忆的内容。"
        )
        val patterns = TextCleaner.detectBoilerplate(chunks)
        assertTrue(patterns.contains("公司机密文档 第 # 页"))

        val (cleaned, removed) = TextCleaner.stripBoilerplate(chunks, patterns)
        assertEquals(4, removed)
        cleaned.forEach { text ->
            assertFalse(text.contains("公司机密文档"))
        }
        assertTrue(cleaned[1].contains("向量检索"))
    }

    @Test
    fun textSplitterSupportsHeadingAndSlidingWindow() {
        val md = """
            前言内容
            ## 第一节 架构
            这是架构说明。
            ## 第二节 部署
            这是部署说明。
        """.trimIndent()
        val structured = TextSplitter.splitStructuredText(md, chunkSize = 100, overlap = 20)
        assertEquals(3, structured.size)
        assertTrue(structured[1].startsWith("第一节 架构"))
        assertTrue(structured[2].startsWith("第二节 部署"))

        val linear = TextSplitter.splitText("0123456789abcdefghij", chunkSize = 10, overlap = 3)
        assertEquals(3, linear.size)
        assertEquals("0123456789", linear[0])
        assertEquals("789abcdefg", linear[1])
        assertTrue(linear[1].startsWith("789"))
    }

    @Test
    fun chineseTokenizerAndBm25RankRelevantChunkHighest() {
        val docs = listOf(
            "如何配置 Android 签名证书和 Gradle 镜像源",
            "个人知识库支持 SQLite FTS4 中文分词检索与硅基流动向量精排",
            "今天天气不错适合出门散步"
        ).map { ChineseTokenizer.tokenizeForIndex(it) }

        val queryTokens = ChineseTokenizer.extractQueryTokens("知识库怎么检索中文文档")
        val ftsQuery = ChineseTokenizer.buildFtsMatchQuery("知识库怎么检索中文文档")
        assertNotNull(ftsQuery)
        assertTrue(ftsQuery!!.contains("\"知识\""))

        val scores = ChineseTokenizer.scoreBm25(queryTokens, docs)
        assertTrue(scores[1] > scores[0])
        assertTrue(scores[1] > scores[2])
    }

    @Test
    fun embeddingSerializationAndCosineWorkAccurately() {
        val raw = floatArrayOf(3f, 4f, 0f, -2.5f)
        val norm = EmbeddingClient.normalizeL2(raw)
        val dotSelf = EmbeddingClient.dotProduct(norm, norm)
        assertTrue(abs(dotSelf - 1.0) < 1e-5)

        val bytes = EmbeddingClient.toByteArray(norm)
        val restored = EmbeddingClient.fromByteArray(bytes)
        assertArrayEquals(norm, restored, 1e-6f)

        val diversePool = (0 until 12).map { idx ->
            FloatArray(16) { dim ->
                when {
                    dim == idx -> 1.0f
                    dim == (idx / 2) -> 0.55f
                    else -> 0.02f * ((idx + dim) % 4)
                }
            }.let { EmbeddingClient.normalizeL2(it) }
        }
        assertFalse(EmbeddingClient.passesZScoreGate(topScore = 0.01, allVectors = diversePool, minZ = 1.5))
        assertTrue(EmbeddingClient.passesZScoreGate(topScore = 0.85, allVectors = diversePool, minZ = 1.5))
    }

    @Test
    fun legacyFlashModelNormalizesToV41Flash() {
        assertEquals(SettingsManager.MODEL_FLASH, SettingsManager.normalizeModelId("deepseek-v4-flash"))
        assertEquals(SettingsManager.MODEL_FLASH, SettingsManager.normalizeModelId(null))
        assertEquals("V4.1 Flash", SettingsManager.modelDisplayName("deepseek-v4-flash"))
        assertEquals("V4.1 Flash", SettingsManager.modelDisplayName("deepseek-flash"))
        assertEquals("V4 Pro", SettingsManager.modelDisplayName("deepseek-v4-pro"))
        assertEquals("gpt-4o", SettingsManager.normalizeModelId("gpt-4o"))
    }

    @Test
    fun stopwordFilteringAndLongQueryRetainCoreTerms() {
        val longQuery = "请问一下你能不能帮我查一下文档里面关于星辰网关默认熔断阈值和端口18090的具体配置是什么"
        val tokens = ChineseTokenizer.extractQueryTokens(longQuery)
        assertTrue(tokens.contains("18090"))
        assertTrue(tokens.contains("星辰"))
        assertTrue(tokens.contains("熔断"))
        assertFalse(tokens.contains("请问"))
        assertFalse(tokens.contains("一下"))

        val fts = ChineseTokenizer.buildFtsMatchQuery(longQuery)
        assertNotNull(fts)
        assertTrue(fts!!.contains("\"18090\""))
        assertTrue(fts.contains("\"熔断\""))
    }

    @Test
    fun calibratedOfflineScoreAndGateSuppressWeakMatches() {
        val strongScore = ChineseTokenizer.computeCalibratedOfflineScore(bm25Raw = 3.5, coverage = 0.75, exactBonus = 0.8)
        assertTrue(strongScore > 0.5 && strongScore < 0.99)
        assertTrue(ChineseTokenizer.passesOfflineGate(bm25Raw = 3.5, coverage = 0.75, exactBonus = 0.8))

        val weakScore = ChineseTokenizer.computeCalibratedOfflineScore(bm25Raw = 0.25, coverage = 0.1, exactBonus = 0.0)
        assertTrue(weakScore < 0.2)
        assertFalse(ChineseTokenizer.passesOfflineGate(bm25Raw = 0.25, coverage = 0.1, exactBonus = 0.0))
    }

    @Test
    fun semanticBoundarySplitterPrefersSentenceBreak() {
        val text = "第一段介绍网关鉴权方案与令牌过期时间规则。第二段详细介绍熔断器状态机转换逻辑与备用节点切换策略。" +
            "第三段补充压测数据与延迟分位指标。"
        val chunks = TextSplitter.splitText(text, chunkSize = 36, overlap = 8)
        assertTrue(chunks.size >= 2)
        assertTrue("Expected first chunk to end cleanly at sentence break, got: ${chunks[0]}", chunks[0].endsWith("。"))
    }

    @Test
    fun apiUrlNormalizationSupportsOfficialRelayAndLocalOllama() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            DeepSeekApi.normalizeChatCompletionsUrl("https://api.deepseek.com")
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            DeepSeekApi.normalizeChatCompletionsUrl("https://api.deepseek.com/v1/")
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            DeepSeekApi.normalizeModelsUrl("https://api.deepseek.com/v1/chat/completions")
        )
        assertEquals(
            "https://relay.example.com/api/v3/chat/completions",
            DeepSeekApi.normalizeChatCompletionsUrl("https://relay.example.com/api/v3")
        )
        assertEquals(
            "http://192.168.1.20:11434/v1/models",
            DeepSeekApi.normalizeModelsUrl("http://192.168.1.20:11434")
        )
        assertTrue(DeepSeekApi.isOfficialDeepSeekUrl("https://api.deepseek.com/v1"))
        assertFalse(DeepSeekApi.isOfficialDeepSeekUrl("http://127.0.0.1:11434/v1"))
    }

    @Test
    fun displayTextFormatterConvertsLatexFractionsRootsAndScripts() {
        val formatted = "\\frac{a+b}{c} + \\sqrt{x} + x^2 + x_2 + H_{2}O + \\mathbb{R} + \\left(a\\right) \\rightarrow b".toReadableAiText()
        assertTrue("Got: $formatted", formatted.contains("(a+b)/c"))
        assertTrue("Got: $formatted", formatted.contains("√x"))
        assertTrue("Got: $formatted", formatted.contains("x²"))
        assertTrue("Got: $formatted", formatted.contains("x₂"))
        assertTrue("Got: $formatted", formatted.contains("H₂O"))
        assertTrue("Got: $formatted", formatted.contains("ℝ"))
        assertTrue("Got: $formatted", formatted.contains("→ b"))
    }
}
