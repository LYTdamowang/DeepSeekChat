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
    val excerpt: String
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

        val rewritten = withTimeoutOrNull(3_500L) {
            val sb = StringBuilder()
            val req = ChatRequest(
                model = SettingsManager.MODEL_FLASH,
                messages = listOf(MessageDto("user", prompt)),
                stream = true,
                thinking = ThinkingConfig("disabled")
            )
            runCatching {
                api.streamChat(apiKey, req).collect { event ->
                    if (event is StreamEvent.Content) sb.append(event.token)
                }
            }
            sb.toString().trim().lineSequence().firstOrNull()?.trim()
        }
        return rewritten?.takeIf { it.isNotBlank() && it.length <= 150 } ?: userQuestion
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
        val ftsQuery = ChineseTokenizer.buildFtsMatchQuery(query)
        val ftsCandidates = if (ftsQuery != null) {
            runCatching { knowledgeDao.searchChunksFts(kbIds, ftsQuery, topK * 12) }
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
        val maxBm25 = (bm25ByRowId.values.maxOrNull() ?: 0.0).coerceAtLeast(1e-6)

        val embeddedChunks = allChunks.filter { it.embeddingBlob != null }
        val sfKey = settingsManager.getSiliconFlowApiKey()
        var semanticScoresByRowId: Map<Long, Double> = emptyMap()
        var usedSemantic = false
        var notice: String? = null

        if (sfKey != null && embeddedChunks.isNotEmpty()) {
            embeddingClient.embedBatch(sfKey, listOf(query)).onSuccess { qVecs ->
                val qVec = qVecs.firstOrNull()
                if (qVec != null) {
                    val vectors = embeddedChunks.map { EmbeddingClient.fromByteArray(it.embeddingBlob!!) }
                    val vecScores = vectors.map { EmbeddingClient.dotProduct(qVec, it) }
                    val topVecScore = vecScores.maxOrNull() ?: 0.0
                    val gatePassed = EmbeddingClient.passesZScoreGate(topVecScore, vectors)
                    if (gatePassed || bm25ByRowId.values.any { it > 0.0 }) {
                        semanticScoresByRowId = embeddedChunks.indices.associate { idx ->
                            embeddedChunks[idx].rowid to vecScores[idx].coerceAtLeast(0.0)
                        }
                        usedSemantic = true
                    } else {
                        notice = "知识库语义相关度较低，已跳过无关片段"
                    }
                }
            }.onFailure { err ->
                notice = "语义检索不可用（${err.message}），已降级为本地关键词检索"
            }
        }

        if (!usedSemantic && notice != null && bm25ByRowId.values.none { it > 0.0 }) {
            return@withContext RagSearchResult(query, emptyList(), usedSemanticSearch = false, notice = notice)
        }

        val scoredChunks = allChunks.mapNotNull { chunk ->
            val bm25Norm = ((bm25ByRowId[chunk.rowid] ?: 0.0) / maxBm25).coerceIn(0.0, 1.0)
            val semScore = semanticScoresByRowId[chunk.rowid] ?: 0.0
            val finalScore = if (usedSemantic) {
                if (chunk.rowid in semanticScoresByRowId) {
                    0.72 * semScore + 0.28 * bm25Norm
                } else {
                    0.35 * bm25Norm
                }
            } else {
                bm25Norm
            }
            if (finalScore <= 0.01) null else chunk to finalScore
        }
            .sortedByDescending { it.second }
            .take(topK)

        val citations = scoredChunks.mapIndexed { idx, (chunk, score) ->
            RagCitationItem(
                refIndex = idx + 1,
                sourceName = chunk.sourceName,
                pageNumber = chunk.pageNumber,
                chunkIndex = chunk.chunkIndex,
                score = score,
                excerpt = chunk.content
            )
        }
        RagSearchResult(
            queryUsed = query,
            hits = citations,
            usedSemanticSearch = usedSemantic,
            notice = notice
        )
    }

    fun formatPromptContext(hits: List<RagCitationItem>): String {
        if (hits.isEmpty()) return ""
        val blocks = hits.joinToString("\n\n") { item ->
            val pageInfo = item.pageNumber?.let { " 第${it}页" }.orEmpty()
            "[#${item.refIndex}] 来源：${item.sourceName}$pageInfo（块#${item.chunkIndex}）\n${item.excerpt}"
        }
        return """
            [本地个人知识库检索结果]
            以下是从用户个人知识库召回的参考片段。若内容与问题相关，请基于这些片段准确回答，并在对应句末用 [#序号] 标注引用出处（例如 [#1]）；若检索片段与当前问题无关或不足以回答，请明确说明并结合常识谨慎补充，不要编造不存在的引用编号。

            $blocks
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
    }
}
