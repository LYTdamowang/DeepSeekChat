package com.deepseekchat

import com.deepseekchat.util.rag.ChineseTokenizer
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lightweight offline RAG retrieval benchmark (15 positive queries + 5 irrelevant negatives)
 * verifying Recall@4 and negative false-positive suppression for the tuned tokenizer/BM25 pipeline.
 */
class RagEvaluationTest {

    private val corpus = listOf(
        "doc-auth" to "星辰网关 StarGate v3.2 监听端口 18090，管理后台健康检查路径 /internal/healthz，采用 HMAC-SHA256 签名校验。",
        "doc-timeout" to "下游服务连接和读取默认超时 4500ms，禁止客户端硬编码超过 10000ms 的阻塞等待。",
        "doc-ratelimit" to "网关限流策略为单设备每分钟最多 120 req/min，超出阈值后返回 HTTP 429 Too Many Requests。",
        "doc-circuit" to "上游连续出现 5 次 HTTP 503 响应时，星辰网关 15 秒内触发半开熔断保护，流量切往备用节点 node-backup-02。",
        "doc-oncall" to "长时间不可用或证书校验异常时，一线值班接口人为林工，应急恢复手册编号 SOP-SG-2026。",
        "doc-rag-fts" to "个人知识库默认使用 Room SQLite FTS4 虚拟表配合中文 bigram 分词与 BM25 评分，断网零成本毫秒级检索。",
        "doc-rag-vec" to "填写硅基流动 API Key 后启用 BAAI/bge-m3 1024 维语义向量，并与离线 BM25 做混合融合精排。",
        "doc-rag-split" to "文档切分器优先在段落换行和中文句号处断开，默认块大小 500 字重叠 100 字，避免截断表格与代码。",
        "doc-memory" to "跨会话长期记忆卡片保存在 memory_cards 表中，普通对话自动注入，角色扮演模式默认隔离。",
        "doc-backup" to "每个专题知识库支持导出为标准 ZIP 压缩包，包含文档文本、分块数据与已算好的语义向量，方便换机迁移。",
        "doc-keystore" to "DeepSeek API Key 与硅基流动 Key 使用 Android Keystore AES-256-GCM 硬件级加密存储，自动无损迁移旧明文。",
        "doc-compress" to "接近模型上下文上限的 90% 时自动触发上下文压缩，调用模型生成结构性摘要压缩旧消息，压缩失败会保留原文。",
        "doc-tree" to "对话树使用 message_nodes 树结构与 CTE 递归查询激活路径，支持双分支 A/B 对比和安全剪枝。",
        "doc-release" to "Release 包开启 R8 混淆，需保留 AndroidCompositionLocals_androidKt.getLocalLifecycleOwner 避免 Compose 启动崩溃。",
        "doc-custom-api" to "支持任意 OpenAI 兼容接口地址，填 Base URL 后点击拉取模型即可通过 /v1/models 自动识别模型列表。"
    )

    private val tokenizedCorpus = corpus.map { (_, text) -> ChineseTokenizer.tokenizeForIndex(text) }

    private fun retrieveOfflineTopK(query: String, topK: Int = 4): List<Pair<String, Double>> {
        val queryTokens = ChineseTokenizer.extractQueryTokens(query)
        val exactPhrases = ChineseTokenizer.extractExactPhrases(query)
        val rawScores = ChineseTokenizer.scoreBm25(queryTokens, tokenizedCorpus)
        return corpus.indices.mapNotNull { idx ->
            val rawBm25 = rawScores[idx]
            val coverage = ChineseTokenizer.computeQueryCoverage(queryTokens, tokenizedCorpus[idx])
            val exactBonus = ChineseTokenizer.computeExactPhraseBonus(exactPhrases, corpus[idx].second)
            if (!ChineseTokenizer.passesOfflineGate(rawBm25, coverage, exactBonus)) {
                null
            } else {
                val score = ChineseTokenizer.computeCalibratedOfflineScore(rawBm25, coverage, exactBonus)
                if (score >= 0.20) corpus[idx].first to score else null
            }
        }
            .sortedByDescending { it.second }
            .take(topK)
    }

    @Test
    fun offlineBenchmarkMaintainsHighRecallAndSuppressesNegatives() {
        val positives = listOf(
            "请问星辰网关的监听端口是多少？" to "doc-auth",
            "帮我查一下下游接口默认超时时间限制" to "doc-timeout",
            "超出每分钟限流后网关会返回什么状态码？" to "doc-ratelimit",
            "连续出现503时怎么触发熔断并切换节点？" to "doc-circuit",
            "证书异常应该联系哪个值班人和手册编号？" to "doc-oncall",
            "断网情况下知识库是怎么检索中文的？" to "doc-rag-fts",
            "硅基流动 BAAI/bge-m3 向量维度是多少？" to "doc-rag-vec",
            "文档切分器怎么防止把句子和表格截断？" to "doc-rag-split",
            "角色扮演模式会不会自动注入长期记忆卡片？" to "doc-memory",
            "换手机怎么迁移已经建好的专题知识库 ZIP？" to "doc-backup",
            "API Key 是怎么通过 Keystore 加密存储的？" to "doc-keystore",
            "接近上下文上限时怎么自动压缩旧消息？" to "doc-compress",
            "对话树是怎么做双分支对比和剪枝的？" to "doc-tree",
            "Release 混淆为什么需要保留 LocalLifecycleOwner？" to "doc-release",
            "怎么接入中转站并通过 /v1/models 拉取模型？" to "doc-custom-api"
        )

        var hits = 0
        val misses = mutableListOf<String>()
        for ((query, expectedDocId) in positives) {
            val results = retrieveOfflineTopK(query, topK = 4)
            if (results.any { it.first == expectedDocId }) {
                hits++
            } else {
                misses.add("$query -> expected=$expectedDocId got=${results.map { it.first }}")
            }
        }
        val recall = hits.toDouble() / positives.size.toDouble()
        assertTrue("Recall@4=$recall below 0.90, misses=$misses", recall >= 0.90)

        val negatives = listOf(
            "今天上海明天下雨吗？",
            "红烧肉怎么炖才软烂入味",
            "推荐一部好看的科幻电影",
            "帮我写一首关于春天的七言绝句",
            "股票基金定投技巧有哪些"
        )
        var falsePositives = 0
        for (neg in negatives) {
            val results = retrieveOfflineTopK(neg, topK = 4)
            if (results.isNotEmpty()) falsePositives++
        }
        assertTrue("Too many negative false positives: $falsePositives/${negatives.size}", falsePositives <= 1)
    }
}
