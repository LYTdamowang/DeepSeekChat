package com.deepseekchat.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.deepseekchat.data.local.AppDatabase
import com.deepseekchat.data.local.dao.KnowledgeBaseSummaryRow
import com.deepseekchat.data.local.dao.KnowledgeDao
import com.deepseekchat.data.local.entity.KbChunkEntity
import com.deepseekchat.data.local.entity.KbDocumentEntity
import com.deepseekchat.data.local.entity.KnowledgeBaseEntity
import com.deepseekchat.data.local.entity.MessageEntity
import com.deepseekchat.data.remote.ChatRequest
import com.deepseekchat.data.remote.DeepSeekApi
import com.deepseekchat.data.remote.MessageDto
import com.deepseekchat.data.remote.StreamEvent
import com.deepseekchat.data.remote.ThinkingConfig
import com.deepseekchat.util.DocumentParser
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.rag.ChineseTokenizer
import com.deepseekchat.util.rag.EmbeddingClient
import com.deepseekchat.util.rag.KnowledgeBackupManager
import com.deepseekchat.util.rag.TextCleaner
import com.deepseekchat.util.rag.TextSplitter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class RagCitationItem(
    val refIndex: Int,
    val sourceName: String,
    val pageNumber: Int? = null,
    val chunkIndex: Int,
    val score: Double,
    val excerpt: String,
    @Transient
    val promptContext: String? = null
)

data class RagSearchResult(
    val queryUsed: String,
    val hits: List<RagCitationItem>,
    val usedSemanticSearch: Boolean,
    val notice: String? = null
)

data class IngestOutcome(
    val document: KbDocumentEntity,
    val warning: String? = null
)

@Singleton
class KnowledgeRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val knowledgeDao: KnowledgeDao,
    private val documentParser: DocumentParser,
    private val embeddingClient: EmbeddingClient,
    private val backupManager: KnowledgeBackupManager,
    private val settingsManager: SettingsManager,
    private val api: DeepSeekApi
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun observeKnowledgeBases(): Flow<List<KnowledgeBaseSummaryRow>> =
        knowledgeDao.observeKnowledgeBases()

    fun observeDocuments(kbId: String): Flow<List<KbDocumentEntity>> =
        knowledgeDao.observeDocuments(kbId)

    suspend fun getAllKnowledgeBases(): List<KnowledgeBaseEntity> =
        withContext(Dispatchers.IO) { knowledgeDao.getAllKnowledgeBasesOnce() }

    suspend fun getKnowledgeBase(kbId: String): KnowledgeBaseEntity? =
        withContext(Dispatchers.IO) { knowledgeDao.getKnowledgeBaseById(kbId) }

    suspend fun createKnowledgeBase(name: String, description: String = ""): KnowledgeBaseEntity =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val kb = KnowledgeBaseEntity(
                id = UUID.randomUUID().toString(),
                name = name.trim().ifBlank { "未命名知识库" },
                description = description.trim(),
                createdAt = now,
                updatedAt = now
            )
            knowledgeDao.upsertKnowledgeBase(kb)
            kb
        }

    suspend fun renameKnowledgeBase(kbId: String, name: String, description: String) =
        withContext(Dispatchers.IO) {
            val existing = knowledgeDao.getKnowledgeBaseById(kbId) ?: return@withContext
            knowledgeDao.updateKnowledgeBase(
                existing.copy(
                    name = name.trim().ifBlank { existing.name },
                    description = description.trim(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

    suspend fun deleteKnowledgeBase(kbId: String) = withContext(Dispatchers.IO) {
        knowledgeDao.deleteKnowledgeBaseById(kbId)
        val selected = settingsManager.getSelectedKbIds().toMutableSet()
        if (selected.remove(kbId)) {
            settingsManager.setSelectedKbIds(selected)
        }
    }

    suspend fun deleteDocument(docId: String) = withContext(Dispatchers.IO) {
        val doc = knowledgeDao.getDocumentById(docId) ?: return@withContext
        knowledgeDao.deleteDocumentById(docId)
        knowledgeDao.touchKnowledgeBase(doc.kbId, System.currentTimeMillis())
    }

    suspend fun ingestDocument(
        kbId: String,
        uri: Uri,
        mimeType: String,
        onStatus: (String) -> Unit = {}
    ): Result<IngestOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            onStatus("正在解析文档...")
            val parsed = documentParser.readForKnowledgeBase(context, uri, mimeType).getOrThrow()

            onStatus("正在清洗并切分文档...")
            val rawChunks = mutableListOf<Pair<Int?, String>>()
            for (section in parsed.sections) {
                val pieces = if (parsed.isHeadingStructured) {
                    TextSplitter.splitStructuredText(section.text)
                } else {
                    TextSplitter.splitText(section.text)
                }
                pieces.forEach { piece ->
                    rawChunks.add(section.pageNumber to piece)
                }
            }

            val patterns = TextCleaner.detectBoilerplate(rawChunks.map { it.second })
            val (cleanedTexts, _) = TextCleaner.stripBoilerplate(rawChunks.map { it.second }, patterns)
            val filteredChunks = rawChunks.indices
                .map { idx -> rawChunks[idx].first to cleanedTexts[idx].trim() }
                .filter { (_, text) -> text.length >= MIN_CHUNK_CHARS }

            if (filteredChunks.isEmpty()) {
                throw IllegalStateException("文档切分后无有效文本片段（至少需 $MIN_CHUNK_CHARS 字）")
            }

            val sfKey = settingsManager.getSiliconFlowApiKey()
            var embeddings: List<FloatArray>? = null
            var warning: String? = null
            if (sfKey != null) {
                onStatus("正在生成语义向量 (${filteredChunks.size} 块)...")
                embeddingClient.embedBatch(
                    apiKey = sfKey,
                    texts = filteredChunks.map { it.second }
                ).onSuccess { vectors ->
                    embeddings = vectors
                }.onFailure { err ->
                    warning = "已保存文本索引，但向量生成失败（${err.message}），当前将先使用离线关键词检索，可稍后补算向量。"
                }
            }

            onStatus("正在写入本地知识库...")
            val docId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val doc = KbDocumentEntity(
                id = docId,
                kbId = kbId,
                fileName = parsed.fileName,
                mimeType = parsed.mimeType,
                chunkCount = filteredChunks.size,
                charCount = parsed.totalChars,
                hasEmbeddings = embeddings != null,
                createdAt = now
            )
            val chunkEntities = filteredChunks.mapIndexed { index, (page, text) ->
                val vec = embeddings?.getOrNull(index)
                KbChunkEntity(
                    rowid = 0,
                    kbId = kbId,
                    docId = docId,
                    chunkIndex = index,
                    sourceName = parsed.fileName,
                    pageNumber = page,
                    content = text,
                    tokenizedText = ChineseTokenizer.tokenizeForIndex(text),
                    embeddingBlob = vec?.let { EmbeddingClient.toByteArray(it) }
                )
            }
            db.withTransaction {
                knowledgeDao.upsertDocument(doc)
                knowledgeDao.insertChunks(chunkEntities)
                knowledgeDao.touchKnowledgeBase(kbId, now)
            }
            IngestOutcome(doc, warning)
        }
    }

    suspend fun backfillEmbeddings(
        kbId: String,
        onStatus: (String) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val sfKey = settingsManager.getSiliconFlowApiKey()
                ?: throw IllegalStateException("请先在设置中填写硅基流动 API Key")
            val chunks = knowledgeDao.getChunksForKnowledgeBase(kbId)
                .filter { it.embeddingBlob == null }
            if (chunks.isEmpty()) return@runCatching 0

            onStatus("正在补算 ${chunks.size} 个片段的语义向量...")
            val vectors = embeddingClient.embedBatch(
                apiKey = sfKey,
                texts = chunks.map { it.content }
            ).getOrThrow()

            val docsToUpdate = chunks.map { it.docId }.distinct()
            db.withTransaction {
                chunks.forEachIndexed { idx, chunk ->
                    val vec = vectors.getOrNull(idx) ?: return@forEachIndexed
                    knowledgeDao.updateChunkEmbedding(chunk.rowid, EmbeddingClient.toByteArray(vec))
                }
                docsToUpdate.forEach { docId ->
                    knowledgeDao.updateDocumentHasEmbeddings(docId, true)
                }
                knowledgeDao.touchKnowledgeBase(kbId, System.currentTimeMillis())
            }
            chunks.size
        }
    }

    fun isChitChatOrMetaQuery(question: String): Boolean {
        val trimmed = question.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.any { it.isDigit() } || Regex("[A-Za-z]{2,}").containsMatchIn(trimmed)) {
            return false
        }
        val normalized = trimmed.replace(Regex("[\\s，。！？、,.!?~～]+"), "")
        return normalized in CHITCHAT_PHRASES
    }

    suspend fun rewriteQueryIfNeeded(
        apiKey: String,
        userQuestion: String,
        recentMessages: List<MessageEntity>
    ): String {
        val visibleHistory = recentMessages
            .filter { !it.isHidden && !it.isArchived }
            .takeLast(4)
        if (visibleHistory.isEmpty() || userQuestion.length > 140) return userQuestion

        val contextBlock = visibleHistory.joinToString("\n") { msg ->
            val roleLabel = if (msg.role == "user") "用户" else "助手"
            "$roleLabel: ${msg.content.take(260)}"
        }
        val prompt = """
            请根据下面的最近对话，把用户最新提问改写成一句独立、明确、适合知识库检索的短句（补全“它/这个/上述方案”等指代词）。
            要求：只输出改写后的检索句本身，不要解释，不要加引号，不超过 80 字。若原问题已经清晰独立，原样输出即可。

            最近对话：
            $contextBlock

            用户最新提问：$userQuestion
        """.trimIndent()

        val baseUrl = settingsManager.getBaseUrl()
        val isOfficial = DeepSeekApi.isOfficialDeepSeekUrl(baseUrl)
        val rewritten = withTimeoutOrNull(3_500L) {
            val sb = StringBuilder()
            val req = ChatRequest(
                model = settingsManager.getAuxiliaryModel(),
                messages = listOf(MessageDto("user", prompt)),
                stream = true,
                thinking = if (isOfficial) ThinkingConfig("disabled") else null
            )
            runCatching {
                api.streamChat(apiKey, req, baseUrl).collect { event ->
                    if (event is StreamEvent.Content) sb.append(event.token)
                }
            }
            sb.toString().trim().lineSequence().firstOrNull()?.trim()
        }
        return rewritten?.takeIf { it.isNotBlank() && it.length <= 150 } ?: userQuestion
    }

    suspend fun expandQueryForFallback(
        apiKey: String,
        userQuestion: String
    ): String? {
        if (userQuestion.isBlank() || userQuestion.length > 200) return null
        val prompt = """
            用户刚才的知识库检索未命中相关片段。请围绕以下问题生成 3 到 5 个核心同义词、口语替代词或英文专业缩写，用于二次补搜。
            要求：仅输出以空格分隔的关键词短语，不要解释、不要标点、不超过 40 字。

            用户问题：$userQuestion
        """.trimIndent()

        val baseUrl = settingsManager.getBaseUrl()
        val isOfficial = DeepSeekApi.isOfficialDeepSeekUrl(baseUrl)
        val expanded = withTimeoutOrNull(3_500L) {
            val sb = StringBuilder()
            val req = ChatRequest(
                model = settingsManager.getAuxiliaryModel(),
                messages = listOf(MessageDto("user", prompt)),
                stream = true,
                thinking = if (isOfficial) ThinkingConfig("disabled") else null
            )
            runCatching {
                api.streamChat(apiKey, req, baseUrl).collect { event ->
                    if (event is StreamEvent.Content) sb.append(event.token)
                }
            }
            sb.toString().trim().lineSequence().firstOrNull()?.trim()
        }
        return expanded?.takeIf { it.isNotBlank() && it.length <= 100 }
    }

    suspend fun search(
        query: String,
        kbIds: List<String>,
        topK: Int = DEFAULT_TOP_K
    ): RagSearchResult = withContext(Dispatchers.IO) {
        if (kbIds.isEmpty() || query.isBlank()) {
            return@withContext RagSearchResult(query, emptyList(), usedSemanticSearch = false)
        }

        val queryTokens = ChineseTokenizer.extractQueryTokens(query)
        val exactPhrases = ChineseTokenizer.extractExactPhrases(query)
        val ftsQuery = ChineseTokenizer.buildFtsMatchQuery(query)
        val ftsCandidates = if (ftsQuery != null) {
            runCatching { knowledgeDao.searchChunksFts(kbIds, ftsQuery, topK * 15) }
                .getOrElse { emptyList() }
        } else {
            emptyList()
        }

        val allChunks = knowledgeDao.getChunksForKnowledgeBases(kbIds)
        if (allChunks.isEmpty()) {
            return@withContext RagSearchResult(query, emptyList(), usedSemanticSearch = false)
        }

        val bm25Base = if (ftsCandidates.isNotEmpty()) ftsCandidates else allChunks
        val bm25ScoresRaw = ChineseTokenizer.scoreBm25(queryTokens, bm25Base.map { it.tokenizedText })
        val bm25ByRowId = bm25Base.indices.associate { idx ->
            bm25Base[idx].rowid to bm25ScoresRaw[idx]
        }

        val embeddedChunks = allChunks.filter { it.embeddingBlob != null }
        val sfKey = settingsManager.getSiliconFlowApiKey()
        var semanticScoresByRowId: Map<Long, Double> = emptyMap()
        var usedSemantic = false
        var semanticGatePassed = false
        var notice: String? = null

        if (sfKey != null && embeddedChunks.isNotEmpty()) {
            embeddingClient.embedBatch(sfKey, listOf(query)).onSuccess { qVecs ->
                val qVec = qVecs.firstOrNull()
                if (qVec != null) {
                    val vectors = embeddedChunks.map { EmbeddingClient.fromByteArray(it.embeddingBlob!!) }
                    val vecScores = vectors.map { EmbeddingClient.dotProduct(qVec, it) }
                    val topVecScore = vecScores.maxOrNull() ?: 0.0
                    semanticGatePassed = EmbeddingClient.passesZScoreGate(topVecScore, vectors)
                    semanticScoresByRowId = embeddedChunks.indices.associate { idx ->
                        embeddedChunks[idx].rowid to vecScores[idx].coerceAtLeast(0.0)
                    }
                    usedSemantic = true
                    if (!semanticGatePassed) {
                        notice = "知识库语义相关度较低，已过滤弱相关片段"
                    }
                }
            }.onFailure { err ->
                notice = "语义检索不可用（${err.message}），已降级为本地关键词检索"
            }
        }

        val scoredChunks = allChunks.mapNotNull { chunk ->
            val rawBm25 = bm25ByRowId[chunk.rowid] ?: 0.0
            val coverage = ChineseTokenizer.computeQueryCoverage(queryTokens, chunk.tokenizedText)
            val exactBonus = ChineseTokenizer.computeExactPhraseBonus(exactPhrases, chunk.content)
            val offlineScore = ChineseTokenizer.computeCalibratedOfflineScore(rawBm25, coverage, exactBonus)
            val lexicalPassed = ChineseTokenizer.passesOfflineGate(rawBm25, coverage, exactBonus)
            val semScore = semanticScoresByRowId[chunk.rowid] ?: 0.0

            val finalScore = if (usedSemantic && chunk.rowid in semanticScoresByRowId) {
                0.70 * semScore + 0.30 * offlineScore
            } else {
                offlineScore
            }

            val keep = if (usedSemantic) {
                (semanticGatePassed && chunk.rowid in semanticScoresByRowId && finalScore >= MIN_HYBRID_SCORE) ||
                    (lexicalPassed && offlineScore >= MIN_OFFLINE_SCORE)
            } else {
                lexicalPassed && offlineScore >= MIN_OFFLINE_SCORE
            }
            if (!keep) null else chunk to finalScore.coerceIn(0.0, 0.99)
        }
            .sortedByDescending { it.second }
            .take(topK)

        if (scoredChunks.isEmpty() && notice == null) {
            notice = "知识库未命中高相关片段，已按通用模式回答"
        }

        val citations = scoredChunks.mapIndexed { idx, (chunk, score) ->
            val stitchedContext = buildStitchedContext(chunk)
            RagCitationItem(
                refIndex = idx + 1,
                sourceName = chunk.sourceName,
                pageNumber = chunk.pageNumber,
                chunkIndex = chunk.chunkIndex,
                score = score,
                excerpt = chunk.content,
                promptContext = stitchedContext
            )
        }
        RagSearchResult(
            queryUsed = query,
            hits = citations,
            usedSemanticSearch = usedSemantic,
            notice = if (citations.isNotEmpty() && semanticGatePassed) null else notice
        )
    }

    private suspend fun buildStitchedContext(chunk: KbChunkEntity): String {
        val neighbors = runCatching {
            knowledgeDao.getNeighborChunks(
                docId = chunk.docId,
                minIndex = (chunk.chunkIndex - 1).coerceAtLeast(0),
                maxIndex = chunk.chunkIndex + 1
            )
        }.getOrElse { emptyList() }
        if (neighbors.size <= 1) return chunk.content

        val prev = neighbors.firstOrNull { it.chunkIndex == chunk.chunkIndex - 1 }
            ?.content?.trim()?.takeLast(NEIGHBOR_SNIPPET_CHARS)
        val next = neighbors.firstOrNull { it.chunkIndex == chunk.chunkIndex + 1 }
            ?.content?.trim()?.take(NEIGHBOR_SNIPPET_CHARS)

        return buildString {
            if (!prev.isNullOrBlank()) {
                append("（前文摘录）").append(prev).append("\n")
            }
            append(chunk.content)
            if (!next.isNullOrBlank()) {
                append("\n（后文摘录）").append(next)
            }
        }
    }

    fun formatPromptContext(hits: List<RagCitationItem>): String {
        if (hits.isEmpty()) return ""
        val blocks = hits.joinToString("\n\n") { item ->
            val pageInfo = item.pageNumber?.let { " 第${it}页" }.orEmpty()
            val body = item.promptContext?.takeIf { it.isNotBlank() } ?: item.excerpt
            "[#${item.refIndex}] 来源：${item.sourceName}$pageInfo（块#${item.chunkIndex}）\n$body"
        }
        return """
            [本地个人知识库检索结果]
            以下是从用户个人知识库召回的参考片段（含邻近上下文摘录）。若内容与问题相关，请基于这些片段准确回答，并在对应句末用 [#序号] 标注引用出处（例如 [#1]）；若检索片段与当前问题无关或不足以回答，请明确说明并结合常识谨慎补充，不要编造不存在的引用编号。

            $blocks
        """.trimIndent()
    }

    fun formatStrictMissPrompt(): String {
        return """
            [知识库严格模式提示]
            当前已开启「仅基于知识库回答（严格模式）」，但用户选中的个人知识库中未检索到足够相关的内容。
            请直接、礼貌地告知用户“当前选中的知识库未检索到足够依据，暂不基于猜测作答”，并建议用户确认是否选对了专题知识库或换个关键词提问。不要编造文档中不存在的事实或引用编号。
        """.trimIndent()
    }

    fun serializeCitations(hits: List<RagCitationItem>): String =
        json.encodeToString(hits)

    fun parseCitations(raw: String): List<RagCitationItem> =
        runCatching { json.decodeFromString<List<RagCitationItem>>(raw) }.getOrElse { emptyList() }

    suspend fun exportKnowledgeBase(kbId: String, uri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            val kb = knowledgeDao.getKnowledgeBaseById(kbId)
                ?: return@withContext Result.failure(IllegalArgumentException("知识库不存在"))
            val docs = knowledgeDao.getDocumentsOnce(kbId)
            val chunks = knowledgeDao.getChunksForKnowledgeBase(kbId)
            backupManager.exportToZip(kb, docs, chunks, uri)
        }

    suspend fun importKnowledgeBase(uri: Uri): Result<KnowledgeBaseEntity> =
        withContext(Dispatchers.IO) {
            backupManager.importFromZip(uri).mapCatching { parsed ->
                db.withTransaction {
                    knowledgeDao.upsertKnowledgeBase(parsed.knowledgeBase)
                    if (parsed.documents.isNotEmpty()) {
                        knowledgeDao.upsertDocuments(parsed.documents)
                    }
                    if (parsed.chunks.isNotEmpty()) {
                        knowledgeDao.insertChunks(parsed.chunks)
                    }
                }
                parsed.knowledgeBase
            }
        }

    companion object {
        const val ARTIFACT_RAG_CITATION = "rag_citation"
        private const val MIN_CHUNK_CHARS = 20
        private const val DEFAULT_TOP_K = 4
        private const val MIN_OFFLINE_SCORE = 0.20
        private const val MIN_HYBRID_SCORE = 0.24
        private const val NEIGHBOR_SNIPPET_CHARS = 220

        private val CHITCHAT_PHRASES = setOf(
            "你好", "您好", "嗨", "哈喽", "在吗", "早上好", "下午好", "晚上好", "晚安",
            "谢谢", "感谢", "多谢", "辛苦了", "好的", "好", "嗯", "行", "收到", "明白",
            "知道了", "继续", "接着说", "再说说", "展开说说", "总结一下", "再简短一点",
            "再详细一点", "润色一下", "翻译成英文", "翻译成中文", "再试一次", "重来",
            "ok", "hi", "hello", "thanks", "thankyou", "bye", "再见"
        )
    }
}
