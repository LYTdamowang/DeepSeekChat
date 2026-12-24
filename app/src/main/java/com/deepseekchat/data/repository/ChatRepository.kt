package com.deepseekchat.data.repository

import com.deepseekchat.data.local.entity.ConversationEntity
import com.deepseekchat.data.local.entity.MessageEntity
import com.deepseekchat.data.remote.ChatRequest
import com.deepseekchat.data.remote.DeepSeekApi
import com.deepseekchat.data.remote.MessageDto
import com.deepseekchat.data.remote.StreamEvent
import com.deepseekchat.data.remote.ThinkingConfig
import com.deepseekchat.util.ContextCompressor
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.TokenCounter
import com.deepseekchat.util.withoutImportedSearchResults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

enum class AutoCompressStatus {
    Started,
    Succeeded,
    Failed
}

@Singleton
class ChatRepository @Inject constructor(
    private val api: DeepSeekApi,
    private val sessionRepository: SessionRepository,
    private val knowledgeRepository: KnowledgeRepository,
    private val memoryRepository: MemoryRepository,
    private val settingsManager: SettingsManager,
    private val tokenCounter: TokenCounter,
    private val contextCompressor: ContextCompressor
) {
    private val backgroundScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile
    private var userCancelled = false

    fun cancelStreaming() {
        userCancelled = true
        api.cancelStreaming()
    }

    suspend fun sendMessage(
        conversationId: String,
        userMessage: String,
        assistantMessageId: String? = null,
        ragEnabled: Boolean = false,
        selectedKbIds: List<String> = emptyList(),
        onStreamEvent: suspend (StreamEvent) -> Unit,
        onAutoCompressStatus: suspend (AutoCompressStatus) -> Unit = {},
        onRagStatus: suspend (String?) -> Unit = {},
        onRagNotice: suspend (String) -> Unit = {}
    ): Result<String> {
        return sendInternal(
            conversationId = conversationId,
            userMessage = userMessage,
            assistantMessageId = assistantMessageId,
            onStreamEvent = onStreamEvent,
            skipSaveUser = false,
            onAutoCompressStatus = onAutoCompressStatus,
            ragEnabled = ragEnabled,
            selectedKbIds = selectedKbIds,
            onRagStatus = onRagStatus,
            onRagNotice = onRagNotice
        )
    }

    suspend fun resendAfterEdit(
        conversationId: String,
        assistantMessageId: String? = null,
        ragEnabled: Boolean = false,
        selectedKbIds: List<String> = emptyList(),
        onStreamEvent: suspend (StreamEvent) -> Unit,
        onAutoCompressStatus: suspend (AutoCompressStatus) -> Unit = {},
        onRagStatus: suspend (String?) -> Unit = {},
        onRagNotice: suspend (String) -> Unit = {}
    ): Result<String> {
        return sendInternal(
            conversationId = conversationId,
            userMessage = "",
            assistantMessageId = assistantMessageId,
            onStreamEvent = onStreamEvent,
            skipSaveUser = true,
            onAutoCompressStatus = onAutoCompressStatus,
            ragEnabled = ragEnabled,
            selectedKbIds = selectedKbIds,
            onRagStatus = onRagStatus,
            onRagNotice = onRagNotice
        )
    }

    suspend fun regenerateAssistantMessage(
        conversationId: String,
        parentNodeId: String?,
        assistantMessageId: String? = null,
        modelOverride: String? = null,
        ragEnabled: Boolean = false,
        selectedKbIds: List<String> = emptyList(),
        onStreamEvent: suspend (StreamEvent) -> Unit,
        onAutoCompressStatus: suspend (AutoCompressStatus) -> Unit = {},
        onRagStatus: suspend (String?) -> Unit = {},
        onRagNotice: suspend (String) -> Unit = {}
    ): Result<String> {
        return sendInternal(
            conversationId = conversationId,
            userMessage = "",
            assistantMessageId = assistantMessageId,
            onStreamEvent = onStreamEvent,
            skipSaveUser = true,
            onAutoCompressStatus = onAutoCompressStatus,
            useBranchParent = true,
            branchParentId = parentNodeId,
            modelOverride = modelOverride,
            ragEnabled = ragEnabled,
            selectedKbIds = selectedKbIds,
            onRagStatus = onRagStatus,
            onRagNotice = onRagNotice
        )
    }

    private suspend fun sendInternal(
        conversationId: String,
        userMessage: String,
        assistantMessageId: String?,
        onStreamEvent: suspend (StreamEvent) -> Unit,
        skipSaveUser: Boolean,
        onAutoCompressStatus: suspend (AutoCompressStatus) -> Unit,
        useBranchParent: Boolean = false,
        branchParentId: String? = null,
        modelOverride: String? = null,
        ragEnabled: Boolean = false,
        selectedKbIds: List<String> = emptyList(),
        onRagStatus: suspend (String?) -> Unit = {},
        onRagNotice: suspend (String) -> Unit = {}
    ): Result<String> {
        val contentBuilder = StringBuilder()
        return try {
            userCancelled = false
            if (!skipSaveUser) {
                sessionRepository.saveMessage(conversationId, "user", userMessage)
            }

            val apiKey = settingsManager.getApiKey() ?: return Result.failure(
                IllegalStateException("请先在设置中配置 API Key")
            )
            val conversation = sessionRepository.getConversation(conversationId)
            val effectiveModel = SettingsManager.normalizeModelId(
                modelOverride?.takeIf { it.isNotBlank() } ?: settingsManager.getModel()
            )
            val baseUrl = settingsManager.getBaseUrl()
            val isOfficial = DeepSeekApi.isOfficialDeepSeekUrl(baseUrl)
            val systemPrompt = buildSystemPrompt(conversation, effectiveModel, conversationId, isOfficial)
            val maxTokens = settingsManager.getModelMaxTokens(effectiveModel)

            var activeMessages = if (useBranchParent) {
                if (branchParentId == null) emptyList()
                else sessionRepository.getMessagesUpToNode(conversationId, branchParentId)
            } else {
                sessionRepository.getActiveMessagesFull(conversationId)
            }
            var messages = buildRequestMessages(systemPrompt, activeMessages)
            val tokenCount = tokenCounter.countMessages(messages)
            if (!useBranchParent && settingsManager.isAutoCompressEnabled() && tokenCount > (maxTokens * 0.90f).toInt()) {
                onAutoCompressStatus(AutoCompressStatus.Started)
                val compressedMessages = contextCompressor.compressToFitOrNull(
                    conversationId = conversationId,
                    activeMessages = activeMessages,
                    systemPrompt = systemPrompt,
                    maxTokens = maxTokens
                )
                if (compressedMessages == null) {
                    onAutoCompressStatus(AutoCompressStatus.Failed)
                    return Result.failure(Exception("自动压缩失败，上下文仍然过长，请手动压缩后再发送"))
                }
                activeMessages = compressedMessages
                messages = buildRequestMessages(systemPrompt, activeMessages)
                if (tokenCounter.countMessages(messages) > maxTokens) {
                    onAutoCompressStatus(AutoCompressStatus.Failed)
                    return Result.failure(Exception("自动压缩失败，上下文仍然过长，请手动压缩后再发送"))
                }
                onAutoCompressStatus(AutoCompressStatus.Succeeded)
            }

            var ragHits: List<RagCitationItem> = emptyList()
            if (ragEnabled && selectedKbIds.isNotEmpty()) {
                val rawQuestion = if (!skipSaveUser && userMessage.isNotBlank()) {
                    userMessage
                } else {
                    activeMessages.lastOrNull { it.role == "user" && !it.isHidden }?.content.orEmpty()
                }
                if (rawQuestion.isNotBlank() && !knowledgeRepository.isChitChatOrMetaQuery(rawQuestion)) {
                    onRagStatus("正在检索个人知识库...")
                    val historyBeforeQuestion = activeMessages.dropLast(1)
                    val searchQuery = knowledgeRepository.rewriteQueryIfNeeded(
                        apiKey = apiKey,
                        userQuestion = rawQuestion,
                        recentMessages = historyBeforeQuestion
                    )
                    var ragOutcome = knowledgeRepository.search(searchQuery, selectedKbIds)
                    if (ragOutcome.hits.isEmpty()) {
                        onRagStatus("未直接命中，正在扩展同义词补搜...")
                        val expandedQuery = knowledgeRepository.expandQueryForFallback(apiKey, rawQuestion)
                        if (expandedQuery != null && expandedQuery != searchQuery) {
                            ragOutcome = knowledgeRepository.search(expandedQuery, selectedKbIds)
                        }
                    }
                    ragHits = ragOutcome.hits
                    if (ragHits.isNotEmpty()) {
                        val ragPrompt = knowledgeRepository.formatPromptContext(ragHits)
                        messages = injectRagContextIntoMessages(messages, ragPrompt)
                        onRagStatus(null)
                        ragOutcome.notice?.let { onRagNotice(it) }
                    } else {
                        onRagStatus(null)
                        if (settingsManager.isRagStrictMode()) {
                            messages = injectRagContextIntoMessages(
                                messages,
                                knowledgeRepository.formatStrictMissPrompt()
                            )
                            onRagNotice("严格模式：当前知识库未命中相关片段")
                        } else {
                            val missNotice = ragOutcome.notice
                                ?: "知识库未命中高相关片段，已按通用模式回答"
                            onRagNotice(missNotice)
                        }
                    }
                }
            }

            if (tokenCounter.countMessages(messages) > maxTokens) {
                return Result.failure(Exception("上下文太长，请手动压缩后再发送"))
            }

            val effort = settingsManager.getReasoningEffort()
            val reasoningEnabled = effort != null && effort != "off"
            val temperature = if (isOfficial && reasoningEnabled) null else settingsManager.getTemperature()
            val topP = if (isOfficial && reasoningEnabled) null else settingsManager.getTopP()
            val request = ChatRequest(
                model = effectiveModel,
                messages = messages,
                stream = true,
                thinking = when {
                    isOfficial -> if (reasoningEnabled) ThinkingConfig("enabled") else ThinkingConfig("disabled")
                    reasoningEnabled -> ThinkingConfig("enabled")
                    else -> null
                },
                reasoningEffort = if (reasoningEnabled) effort else null,
                temperature = temperature,
                topP = topP,
                maxTokens = settingsManager.getMaxOutputTokens()
            )

            api.streamChat(apiKey, request, baseUrl).collect { event ->
                when (event) {
                    is StreamEvent.Content -> contentBuilder.append(event.token)
                    is StreamEvent.Reasoning -> Unit
                }
                onStreamEvent(event)
            }
            val text = contentBuilder.toString()
            if (text.isEmpty()) return Result.failure(Exception("API 返回了空响应"))

            val savedMessage = if (useBranchParent) {
                sessionRepository.saveAssistantBranch(
                    conversationId = conversationId,
                    parentId = branchParentId,
                    content = text,
                    messageId = assistantMessageId,
                    model = effectiveModel
                )
            } else {
                sessionRepository.saveMessage(
                    conversationId = conversationId,
                    role = "assistant",
                    content = text,
                    messageId = assistantMessageId,
                    model = effectiveModel
                )
            }
            if (ragHits.isNotEmpty()) {
                runCatching {
                    sessionRepository.saveRagCitationArtifact(
                        conversationId = conversationId,
                        messageId = savedMessage.id,
                        serializedJson = knowledgeRepository.serializeCitations(ragHits)
                    )
                }
            }
            if (!skipSaveUser && conversation?.characterPrompt == null) {
                val messageCount = sessionRepository.getActiveMessageCount(conversationId)
                if (messageCount <= 2) {
                    sessionRepository.updateConversationTitle(
                        conversationId,
                        if (userMessage.length > 30) userMessage.take(30) + "..." else userMessage
                    )
                }
            }
            if (!skipSaveUser && userMessage.isNotBlank()) {
                val isCharMode = conversation?.type == "character" || !conversation?.characterPrompt.isNullOrBlank()
                backgroundScope.launch {
                    memoryRepository.extractMemoryFromTurnIfNeeded(
                        conversationId = conversationId,
                        isCharacterConversation = isCharMode,
                        userMessage = userMessage,
                        assistantMessage = text
                    )
                }
            }

            Result.success(text)
        } catch (e: Exception) {
            onRagStatus(null)
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e is IOException) {
                if (userCancelled) return Result.success(contentBuilder.toString())
                return Result.failure(Exception("网络连接中断，请检查网络后重试"))
            }
            Result.failure(e)
        }
    }

    private suspend fun buildSystemPrompt(
        conversation: ConversationEntity?,
        model: String,
        conversationId: String,
        isOfficial: Boolean = true
    ): String {
        val effort = settingsManager.getReasoningEffort() ?: "off"
        val isCharacter = conversation?.type == "character" || !conversation?.characterPrompt.isNullOrBlank()
        val basePrompt = if (!conversation?.characterPrompt.isNullOrBlank()) {
            conversation!!.characterPrompt!!
        } else {
            val today = java.text.SimpleDateFormat("yyyy-MM-dd EEEE", java.util.Locale.getDefault())
                .format(java.util.Date())
            val identity = if (isOfficial) {
                "You are $model running on DeepSeek API."
            } else {
                "You are $model."
            }
            "$identity Today is $today. Reasoning mode: $effort. Answer concisely and accurately."
        }
        val memoryBlock = memoryRepository.getPromptMemoryBlock(
            isCharacterConversation = isCharacter,
            conversationId = conversationId
        )
        return if (memoryBlock.isNullOrBlank()) basePrompt else "$basePrompt\n\n$memoryBlock"
    }

    private fun injectRagContextIntoMessages(
        messages: List<MessageDto>,
        ragPrompt: String
    ): List<MessageDto> {
        if (ragPrompt.isBlank()) return messages
        val lastUserIndex = messages.indexOfLast { it.role == "user" }
        if (lastUserIndex < 0) return messages + MessageDto("system", ragPrompt)
        return messages.mapIndexed { index, dto ->
            if (index == lastUserIndex) {
                dto.copy(content = "$ragPrompt\n\n【用户问题】\n${dto.content}")
            } else {
                dto
            }
        }
    }

    private fun buildRequestMessages(systemPrompt: String, activeMessages: List<MessageEntity>): List<MessageDto> {
        return buildList {
            add(MessageDto("system", systemPrompt))
            activeMessages
                .asSequence()
                .filter { !it.isArchived }
                .filter { !it.isHidden || it.isHiddenDocumentMessage() }
                .forEach {
                    if (it.isDisplaySummaryMessage()) {
                        add(MessageDto("system", it.content.withoutImportedSearchResults()))
                    } else {
                        add(MessageDto(it.role, it.content.withoutImportedSearchResults()))
                    }
                }
        }
    }

    private fun MessageEntity.isDisplaySummaryMessage(): Boolean {
        if (role != "assistant") return false
        val text = content.trimStart()
        return text.startsWith("对话摘要：") || text.startsWith("对话摘要:")
    }

    private fun MessageEntity.isHiddenDocumentMessage(): Boolean {
        if (role != "user" || !isHidden) return false
        return content.trimStart().startsWith("📎 ") || content.trimStart().startsWith("[文件]")
    }
}
