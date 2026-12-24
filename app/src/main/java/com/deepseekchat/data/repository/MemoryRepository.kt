package com.deepseekchat.data.repository

import com.deepseekchat.data.local.dao.MemoryDao
import com.deepseekchat.data.local.entity.MemoryCardEntity
import com.deepseekchat.data.remote.ChatRequest
import com.deepseekchat.data.remote.DeepSeekApi
import com.deepseekchat.data.remote.MessageDto
import com.deepseekchat.data.remote.StreamEvent
import com.deepseekchat.data.remote.ThinkingConfig
import com.deepseekchat.util.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class ExtractedMemoryDto(
    val keep: Boolean = false,
    val category: String = "偏好",
    val content: String = ""
)

@Singleton
class MemoryRepository @Inject constructor(
    private val memoryDao: MemoryDao,
    private val settingsManager: SettingsManager,
    private val api: DeepSeekApi
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun observeAllMemories(): Flow<List<MemoryCardEntity>> = memoryDao.observeAllMemories()

    suspend fun getAllMemoriesOnce(): List<MemoryCardEntity> =
        withContext(Dispatchers.IO) { memoryDao.getAllMemoriesOnce() }

    suspend fun addOrUpdateMemory(
        category: String,
        content: String,
        sourceConversationId: String? = null,
        existingId: String? = null
    ): MemoryCardEntity? = withContext(Dispatchers.IO) {
        val cleaned = content.trim()
        if (cleaned.isBlank()) return@withContext null
        val now = System.currentTimeMillis()
        val existingList = memoryDao.getAllMemoriesOnce()
        if (existingId == null) {
            val dup = existingList.firstOrNull {
                it.content.equals(cleaned, ignoreCase = true)
            }
            if (dup != null) return@withContext dup
        }
        val current = existingId?.let { id -> existingList.firstOrNull { it.id == id } }
        val entity = MemoryCardEntity(
            id = existingId ?: UUID.randomUUID().toString(),
            category = category.trim().ifBlank { "偏好" },
            content = cleaned,
            enabled = current?.enabled ?: true,
            sourceConversationId = sourceConversationId ?: current?.sourceConversationId,
            createdAt = current?.createdAt ?: now,
            updatedAt = now
        )
        memoryDao.upsertMemory(entity)
        entity
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        memoryDao.setMemoryEnabled(id, enabled, System.currentTimeMillis())
    }

    suspend fun deleteMemory(id: String) = withContext(Dispatchers.IO) {
        memoryDao.deleteMemoryById(id)
    }

    suspend fun getPromptMemoryBlock(
        isCharacterConversation: Boolean,
        conversationId: String
    ): String? = withContext(Dispatchers.IO) {
        if (isCharacterConversation && !settingsManager.isCharacterMemoryEnabled(conversationId)) {
            return@withContext null
        }
        val memories = memoryDao.getEnabledMemories(MAX_INJECTED_CARDS)
        if (memories.isEmpty()) return@withContext null
        val lines = memories.joinToString("\n") { card ->
            "- [${card.category}] ${card.content}"
        }
        "[用户长期记忆（跨会话有效，请在回答时自然遵守，无需刻意复述）]\n$lines"
    }

    suspend fun extractMemoryFromTurnIfNeeded(
        conversationId: String,
        isCharacterConversation: Boolean,
        userMessage: String,
        assistantMessage: String
    ) {
        if (!settingsManager.isAutoMemoryExtractEnabled()) return
        if (isCharacterConversation && !settingsManager.isCharacterMemoryEnabled(conversationId)) return
        if (userMessage.trim().length < 8) return
        val apiKey = settingsManager.getApiKey() ?: return

        withContext(Dispatchers.IO) {
            val existing = memoryDao.getAllMemoriesOnce()
            val existingSummary = existing.take(15).joinToString("\n") { "- ${it.content}" }
            val prompt = """
                分析下面这轮用户提问，判断是否包含值得跨会话长期记住的用户个人事实、技术栈、语言/输出偏好或长期约束。
                不要记录一次性任务细节、临时报错或寒暄；只有明确长期有效的信息才保留。
                已有记忆（请勿重复提取）：
                ${existingSummary.ifBlank { "(暂无)" }}

                用户输入：${userMessage.take(600)}
                助手回复摘要：${assistantMessage.take(300)}

                请严格只输出一行 JSON：
                {"keep": true/false, "category": "偏好|身份|技术栈|约束", "content": "一句话描述"}
            """.trimIndent()

            val raw = withTimeoutOrNull(8_000L) {
                val sb = StringBuilder()
                val baseUrl = settingsManager.getBaseUrl()
                val isOfficial = DeepSeekApi.isOfficialDeepSeekUrl(baseUrl)
                val req = ChatRequest(
                    model = settingsManager.getAuxiliaryModel(),
                    messages = listOf(MessageDto("user", prompt)),
                    stream = true,
                    thinking = if (isOfficial) ThinkingConfig("disabled") else null
                )
                runCatching {
                    api.streamChat(apiKey, req, baseUrl).collect { ev ->
                        if (ev is StreamEvent.Content) sb.append(ev.token)
                    }
                }
                sb.toString().trim()
            } ?: return@withContext

            val jsonSlice = extractJsonObject(raw) ?: return@withContext
            val extracted = runCatching { json.decodeFromString<ExtractedMemoryDto>(jsonSlice) }
                .getOrNull() ?: return@withContext
            if (!extracted.keep || extracted.content.isBlank()) return@withContext

            val normalizedNew = extracted.content.trim()
            val tooSimilar = existing.any {
                it.content.contains(normalizedNew, ignoreCase = true) ||
                    normalizedNew.contains(it.content, ignoreCase = true)
            }
            if (!tooSimilar) {
                addOrUpdateMemory(
                    category = extracted.category,
                    content = normalizedNew,
                    sourceConversationId = conversationId
                )
            }
        }
    }

    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return raw.substring(start, end + 1)
    }

    companion object {
        private const val MAX_INJECTED_CARDS = 20
    }
}
