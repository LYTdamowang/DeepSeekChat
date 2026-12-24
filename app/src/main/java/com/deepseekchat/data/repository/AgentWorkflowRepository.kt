package com.deepseekchat.data.repository

import androidx.room.withTransaction
import com.deepseekchat.data.local.AppDatabase
import com.deepseekchat.data.local.dao.AgentStepDao
import com.deepseekchat.data.local.entity.AgentStepEntity
import com.deepseekchat.data.local.entity.ConversationEntity
import com.deepseekchat.data.local.entity.MessageEntity
import com.deepseekchat.data.remote.ChatRequest
import com.deepseekchat.data.remote.DeepSeekApi
import com.deepseekchat.data.remote.MessageDto
import com.deepseekchat.data.remote.StreamEvent
import com.deepseekchat.data.remote.ThinkingConfig
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.agent.AgentAction
import com.deepseekchat.util.agent.AgentCheckItem
import com.deepseekchat.util.agent.AgentProtocolParser
import com.deepseekchat.util.agent.AgentStepTreeHelper
import com.deepseekchat.util.agent.AgentToolContext
import com.deepseekchat.util.agent.AgentToolRegistry
import com.deepseekchat.util.withoutImportedSearchResults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class AgentLiveProgress(
    val completedSteps: List<AgentStepEntity>,
    val runningLabel: String? = null,
    val streamingFinalText: String = ""
)

@Singleton
class AgentWorkflowRepository @Inject constructor(
    private val db: AppDatabase,
    private val api: DeepSeekApi,
    private val sessionRepository: SessionRepository,
    private val agentStepDao: AgentStepDao,
    private val toolRegistry: AgentToolRegistry,
    private val knowledgeRepository: KnowledgeRepository,
    private val memoryRepository: MemoryRepository,
    private val settingsManager: SettingsManager
) {
    private val backgroundScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile
    private var userCancelled = false

    fun observeConversationSteps(conversationId: String): Flow<List<AgentStepEntity>> =
        agentStepDao.observeStepsForConversation(conversationId)

    fun observeMessageSteps(messageId: String): Flow<List<AgentStepEntity>> =
        agentStepDao.observeStepsForMessage(messageId)

    fun cancelCurrentRun() {
        userCancelled = true
        api.cancelStreaming()
    }

    suspend fun runMultiStepTurn(
        conversationId: String,
        userMessage: String,
        assistantMessageId: String,
        skipSaveUser: Boolean,
        selectedKbIds: List<String>,
        attachmentFileName: String? = null,
        attachmentContent: String? = null,
        onProgress: suspend (AgentLiveProgress) -> Unit,
        onNotice: suspend (String) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        val collectedSteps = mutableListOf<AgentStepEntity>()
        val collectedCitations = mutableListOf<RagCitationItem>()
        try {
            userCancelled = false
            if (!skipSaveUser) {
                sessionRepository.saveMessage(conversationId, "user", userMessage)
            }
            val apiKey = settingsManager.getApiKey()
                ?: return@withContext Result.failure(IllegalStateException("请先在设置中配置 API Key"))
            val conversation = sessionRepository.getConversation(conversationId)
            val effectiveModel = SettingsManager.normalizeModelId(settingsManager.getModel())
            val isCharacter = conversation?.type == "character" || !conversation?.characterPrompt.isNullOrBlank()
            val activeMessages = sessionRepository.getActiveMessagesFull(conversationId)
            val effectiveQuestion = if (!skipSaveUser && userMessage.isNotBlank()) {
                userMessage
            } else {
                activeMessages.lastOrNull { it.role == "user" && !it.isHidden }?.content.orEmpty()
            }
            val hiddenAttachment = findLatestHiddenAttachment(activeMessages)
            val toolContext = AgentToolContext(
                conversationId = conversationId,
                selectedKbIds = selectedKbIds,
                isCharacterConversation = isCharacter,
                attachmentFileName = attachmentFileName ?: hiddenAttachment?.first,
                attachmentContent = attachmentContent,
                hiddenAttachmentFallback = hiddenAttachment?.second
            )

            val historySummary = buildRecentHistoryBlock(activeMessages.dropLast(1))
            val execution = executeDynamicLoop(
                apiKey = apiKey,
                baseUrl = settingsManager.getBaseUrl(),
                conversation = conversation,
                conversationId = conversationId,
                messageId = assistantMessageId,
                userQuestion = effectiveQuestion,
                historyBlock = historySummary,
                toolContext = toolContext,
                initialModel = effectiveModel,
                startStepIndex = 1,
                initialParentStepId = null,
                initialBranchIndex = 0,
                seedAncestors = emptyList(),
                correctionNote = null,
                collectedCitations = collectedCitations,
                onProgress = { steps, running, streaming ->
                    collectedSteps.clear()
                    collectedSteps.addAll(steps)
                    onProgress(AgentLiveProgress(steps, running, streaming))
                }
            )

            val finalAnswer = execution.finalText.trim().ifBlank {
                if (userCancelled) "[已停止]" else "已完成 ${execution.newSteps.size} 步执行，但未生成最终回答。"
            }

            db.withTransaction {
                sessionRepository.saveMessage(
                    conversationId = conversationId,
                    role = "assistant",
                    content = finalAnswer,
                    messageId = assistantMessageId,
                    model = effectiveModel
                )
                if (execution.newSteps.isNotEmpty()) {
                    agentStepDao.upsertSteps(execution.newSteps)
                }
            }

            if (collectedCitations.isNotEmpty()) {
                val deduped = collectedCitations
                    .distinctBy { "${it.sourceName}|${it.chunkIndex}" }
                    .mapIndexed { idx, item -> item.copy(refIndex = idx + 1) }
                runCatching {
                    sessionRepository.saveRagCitationArtifact(
                        conversationId = conversationId,
                        messageId = assistantMessageId,
                        serializedJson = knowledgeRepository.serializeCitations(deduped)
                    )
                }
            }

            if (!skipSaveUser && conversation?.characterPrompt == null) {
                val count = sessionRepository.getActiveMessageCount(conversationId)
                if (count <= 2 && userMessage.isNotBlank()) {
                    sessionRepository.updateConversationTitle(
                        conversationId,
                        if (userMessage.length > 30) userMessage.take(30) + "..." else userMessage
                    )
                }
            }

            if (!skipSaveUser && userMessage.isNotBlank() && !userCancelled) {
                backgroundScope.launch {
                    memoryRepository.extractMemoryFromTurnIfNeeded(
                        conversationId = conversationId,
                        isCharacterConversation = isCharacter,
                        userMessage = userMessage,
                        assistantMessage = finalAnswer
                    )
                }
            }

            if (execution.loopBrokenNotice != null) {
                onNotice(execution.loopBrokenNotice)
            }
            Result.success(finalAnswer)
        } catch (e: Exception) {
            if (e is CancellationException) {
                // Save partial completed steps if stopped mid-flight
                if (userCancelled && collectedSteps.isNotEmpty()) {
                    runCatching {
                        val partialSummary = buildStoppedSummary(collectedSteps)
                        db.withTransaction {
                            sessionRepository.saveMessage(
                                conversationId = conversationId,
                                role = "assistant",
                                content = partialSummary,
                                messageId = assistantMessageId,
                                model = SettingsManager.normalizeModelId(settingsManager.getModel())
                            )
                            agentStepDao.upsertSteps(collectedSteps)
                        }
                    }
                }
                throw e
            }
            if (e is IOException) {
                if (userCancelled) return@withContext Result.success("")
                return@withContext Result.failure(Exception("网络连接中断，请检查网络后重试"))
            }
            Result.failure(e)
        }
    }

    suspend fun rerunFromStep(
        conversationId: String,
        messageId: String,
        targetStepId: String,
        modelOverride: String,
        providerIdOverride: String? = null,
        correctionNote: String? = null,
        editedOutput: String? = null,
        updatedItems: List<AgentCheckItem>? = null,
        resumeAfterTargetStep: Boolean = false,
        selectedKbIds: List<String> = emptyList(),
        onProgress: suspend (AgentLiveProgress) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            userCancelled = false
            val resolved = settingsManager.resolveProviderConfig(providerIdOverride, modelOverride)
            val apiKey = resolved.apiKey
                ?: return@withContext Result.failure(
                    IllegalStateException("请先在设置中为「${resolved.providerName}」配置 API Key")
                )
            val allSteps = agentStepDao.getStepsForMessageOnce(messageId)
            val targetStep = allSteps.firstOrNull { it.id == targetStepId }
                ?: return@withContext Result.failure(IllegalArgumentException("找不到要重跑的步骤检查点"))
            val conversation = sessionRepository.getConversation(conversationId)
            val isCharacter = conversation?.type == "character" || !conversation?.characterPrompt.isNullOrBlank()
            val normalizedModel = resolved.modelId

            val pathToMessage = sessionRepository.getMessagesUpToNode(conversationId, messageId)
            val userQuestion = pathToMessage.dropLast(1)
                .lastOrNull { it.role == "user" && !it.isHidden }
                ?.content.orEmpty()
            val historyBlock = buildRecentHistoryBlock(pathToMessage.dropLast(2))
            val hiddenAttachment = findLatestHiddenAttachment(pathToMessage)

            val toolContext = AgentToolContext(
                conversationId = conversationId,
                selectedKbIds = selectedKbIds.ifEmpty { settingsManager.getSelectedKbIds().toList() },
                isCharacterConversation = isCharacter,
                attachmentFileName = hiddenAttachment?.first,
                attachmentContent = null,
                hiddenAttachmentFallback = hiddenAttachment?.second
            )

            val ancestorsBefore = AgentStepTreeHelper.getAncestorsBefore(allSteps, targetStepId)
            val siblingCount = AgentStepTreeHelper.getSiblings(allSteps, targetStepId).size
            val nextBranchIndex = siblingCount

            val seedSteps: List<AgentStepEntity>
            val createdCheckpoint: AgentStepEntity?
            val startStepIndex: Int
            val startParentId: String?

            if (resumeAfterTargetStep) {
                val effectiveText = editedOutput?.takeIf { it.isNotBlank() }
                    ?: AgentStepTreeHelper.buildEffectiveCheckpointText(targetStep, updatedItems)
                val cp = AgentStepEntity(
                    id = UUID.randomUUID().toString(),
                    messageId = messageId,
                    conversationId = conversationId,
                    parentStepId = targetStep.parentStepId,
                    branchIndex = nextBranchIndex,
                    stepIndex = targetStep.stepIndex,
                    stepType = targetStep.stepType,
                    title = "${targetStep.title.removeSuffix(" (已调整)")} (已调整)",
                    toolName = targetStep.toolName,
                    model = targetStep.model,
                    inputSummary = targetStep.inputSummary,
                    outputText = effectiveText,
                    structuredItemsJson = updatedItems?.let { AgentStepTreeHelper.encodeItems(it) }
                        ?: targetStep.structuredItemsJson,
                    status = "completed",
                    durationMs = 0L,
                    isActive = true,
                    createdAt = System.currentTimeMillis()
                )
                createdCheckpoint = cp
                seedSteps = ancestorsBefore + cp
                startStepIndex = targetStep.stepIndex + 1
                startParentId = cp.id
            } else {
                createdCheckpoint = null
                seedSteps = ancestorsBefore
                startStepIndex = targetStep.stepIndex
                startParentId = targetStep.parentStepId
            }

            val collectedCitations = mutableListOf<RagCitationItem>()
            val execution = executeDynamicLoop(
                apiKey = apiKey,
                baseUrl = resolved.baseUrl,
                conversation = conversation,
                conversationId = conversationId,
                messageId = messageId,
                userQuestion = userQuestion,
                historyBlock = historyBlock,
                toolContext = toolContext,
                initialModel = normalizedModel,
                startStepIndex = startStepIndex,
                initialParentStepId = startParentId,
                initialBranchIndex = if (resumeAfterTargetStep) 0 else nextBranchIndex,
                seedAncestors = seedSteps,
                correctionNote = correctionNote,
                collectedCitations = collectedCitations,
                onProgress = { steps, running, streaming ->
                    onProgress(AgentLiveProgress(steps, running, streaming))
                }
            )

            val allNewSteps = listOfNotNull(createdCheckpoint) + execution.newSteps
            val reusedIds = ancestorsBefore.map { it.id }
            val finalText = execution.finalText.trim().ifBlank {
                allNewSteps.lastOrNull()?.outputText.orEmpty().ifBlank { "[已完成重跑]" }
            }

            db.withTransaction {
                agentStepDao.clearActiveForMessage(messageId)
                if (reusedIds.isNotEmpty()) {
                    agentStepDao.markStepsActive(reusedIds)
                }
                if (allNewSteps.isNotEmpty()) {
                    agentStepDao.upsertSteps(allNewSteps)
                }
                sessionRepository.updateAssistantMessageContent(
                    conversationId = conversationId,
                    messageId = messageId,
                    newContent = finalText,
                    model = normalizedModel
                )
            }

            Result.success(finalText)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is IOException) {
                if (userCancelled) return@withContext Result.success("")
                return@withContext Result.failure(Exception("网络连接中断，请检查网络后重试"))
            }
            Result.failure(e)
        }
    }

    suspend fun switchActiveStepBranch(
        conversationId: String,
        messageId: String,
        targetStepId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val allSteps = agentStepDao.getStepsForMessageOnce(messageId)
            val chain = AgentStepTreeHelper.getBranchChainThrough(allSteps, targetStepId)
            require(chain.isNotEmpty()) { "未找到对应的步骤分支" }
            val finalStep = chain.lastOrNull { it.stepType == "final" } ?: chain.last()
            db.withTransaction {
                agentStepDao.clearActiveForMessage(messageId)
                agentStepDao.markStepsActive(chain.map { it.id })
                if (finalStep.outputText.isNotBlank()) {
                    sessionRepository.updateAssistantMessageContent(
                        conversationId = conversationId,
                        messageId = messageId,
                        newContent = finalStep.outputText,
                        model = finalStep.model
                    )
                }
            }
        }
    }

    private data class LoopExecutionResult(
        val newSteps: List<AgentStepEntity>,
        val finalText: String,
        val loopBrokenNotice: String? = null
    )

    private suspend fun executeDynamicLoop(
        apiKey: String,
        baseUrl: String,
        conversation: ConversationEntity?,
        conversationId: String,
        messageId: String,
        userQuestion: String,
        historyBlock: String,
        toolContext: AgentToolContext,
        initialModel: String,
        startStepIndex: Int,
        initialParentStepId: String?,
        initialBranchIndex: Int,
        seedAncestors: List<AgentStepEntity>,
        correctionNote: String?,
        collectedCitations: MutableList<RagCitationItem>,
        onProgress: suspend (List<AgentStepEntity>, String?, String) -> Unit
    ): LoopExecutionResult {
        val isOfficial = DeepSeekApi.isOfficialDeepSeekUrl(baseUrl)
        val maxStepsAllowed = maxOf(settingsManager.getAgentMaxSteps(), startStepIndex)
        val toolsCatalog = toolRegistry.buildToolsCatalogPrompt(toolContext)
        val memoryBlock = memoryRepository.getPromptMemoryBlock(
            isCharacterConversation = toolContext.isCharacterConversation,
            conversationId = conversationId
        )

        val accumulatedSteps = seedAncestors.toMutableList()
        val newSteps = mutableListOf<AgentStepEntity>()
        val usedSignatures = seedAncestors
            .filter { !it.toolName.isNullOrBlank() }
            .map { AgentStepTreeHelper.normalizeToolSignature(it.toolName!!, it.inputSummary) }
            .toMutableSet()

        var currentParentId = initialParentStepId
        var currentStepIndex = startStepIndex
        var isFirstNewStep = true
        var loopNotice: String? = null
        var finalText = ""

        while (currentStepIndex <= maxStepsAllowed) {
            if (userCancelled) break
            val isFinalForced = currentStepIndex == maxStepsAllowed

            if (isFinalForced) {
                onProgress(accumulatedSteps.toList(), "Step $currentStepIndex · 正在综合生成最终回答...", "")
                val synthesized = streamFinalSynthesis(
                    apiKey = apiKey,
                    baseUrl = baseUrl,
                    isOfficial = isOfficial,
                    model = initialModel,
                    conversation = conversation,
                    userQuestion = userQuestion,
                    historyBlock = historyBlock,
                    memoryBlock = memoryBlock,
                    priorSteps = accumulatedSteps,
                    correctionNote = correctionNote,
                    onToken = { partial ->
                        onProgress(accumulatedSteps.toList(), "Step $currentStepIndex · 正在生成最终回答...", partial)
                    }
                )
                val step = AgentStepEntity(
                    id = UUID.randomUUID().toString(),
                    messageId = messageId,
                    conversationId = conversationId,
                    parentStepId = currentParentId,
                    branchIndex = if (isFirstNewStep) initialBranchIndex else 0,
                    stepIndex = currentStepIndex,
                    stepType = "final",
                    title = "综合生成最终回答",
                    model = initialModel,
                    inputSummary = if (!correctionNote.isNullOrBlank()) "纠偏：$correctionNote" else "基于前 ${accumulatedSteps.size} 步检查点",
                    outputText = synthesized.first,
                    status = if (userCancelled) "stopped" else "completed",
                    durationMs = synthesized.second,
                    isActive = true,
                    createdAt = System.currentTimeMillis()
                )
                newSteps.add(step)
                accumulatedSteps.add(step)
                finalText = synthesized.first
                onProgress(accumulatedSteps.toList(), null, finalText)
                break
            }

            onProgress(accumulatedSteps.toList(), "Step $currentStepIndex · 模型正在决策下一步...", "")
            val stepStart = System.currentTimeMillis()
            val plannerMessages = buildPlannerMessages(
                model = initialModel,
                toolsCatalog = toolsCatalog,
                userQuestion = userQuestion,
                historyBlock = historyBlock,
                memoryBlock = memoryBlock,
                priorSteps = accumulatedSteps,
                correctionNote = if (isFirstNewStep) correctionNote else null,
                remainingSteps = maxStepsAllowed - currentStepIndex + 1
            )
            val rawDecision = collectDecisionResponse(
                apiKey = apiKey,
                baseUrl = baseUrl,
                isOfficial = isOfficial,
                model = initialModel,
                messages = plannerMessages
            )
            val action = AgentProtocolParser.parse(rawDecision)

            when (action) {
                is AgentAction.CallTool -> {
                    val sig = AgentStepTreeHelper.normalizeToolSignature(action.toolName, action.argsJson)
                    if (!usedSignatures.add(sig)) {
                        // Loop protection: stop repeating the same tool call and synthesize
                        loopNotice = "检测到重复调用 ${action.toolName}，已自动基于已有检查点收尾"
                        onProgress(accumulatedSteps.toList(), "检测到重复调用，正在综合收尾...", "")
                        val synthesized = streamFinalSynthesis(
                            apiKey = apiKey,
                            baseUrl = baseUrl,
                            isOfficial = isOfficial,
                            model = initialModel,
                            conversation = conversation,
                            userQuestion = userQuestion,
                            historyBlock = historyBlock,
                            memoryBlock = memoryBlock,
                            priorSteps = accumulatedSteps,
                            correctionNote = correctionNote,
                            onToken = { partial ->
                                onProgress(accumulatedSteps.toList(), "正在综合收尾...", partial)
                            }
                        )
                        val finalStep = AgentStepEntity(
                            id = UUID.randomUUID().toString(),
                            messageId = messageId,
                            conversationId = conversationId,
                            parentStepId = currentParentId,
                            branchIndex = if (isFirstNewStep) initialBranchIndex else 0,
                            stepIndex = currentStepIndex,
                            stepType = "final",
                            title = "防死循环自动收尾",
                            model = initialModel,
                            inputSummary = "拦截重复工具调用：${action.toolName}",
                            outputText = synthesized.first,
                            status = if (userCancelled) "stopped" else "completed",
                            durationMs = synthesized.second,
                            isActive = true,
                            createdAt = System.currentTimeMillis()
                        )
                        newSteps.add(finalStep)
                        accumulatedSteps.add(finalStep)
                        finalText = synthesized.first
                        onProgress(accumulatedSteps.toList(), null, finalText)
                        break
                    }

                    onProgress(accumulatedSteps.toList(), "Step $currentStepIndex · 正在调用 ${action.toolName}...", "")
                    val toolStart = System.currentTimeMillis()
                    val result = toolRegistry.execute(action.toolName, action.argsJson, toolContext)
                    val toolDuration = System.currentTimeMillis() - toolStart
                    if (result.ragCitations.isNotEmpty()) {
                        collectedCitations.addAll(result.ragCitations)
                    }
                    val step = AgentStepEntity(
                        id = UUID.randomUUID().toString(),
                        messageId = messageId,
                        conversationId = conversationId,
                        parentStepId = currentParentId,
                        branchIndex = if (isFirstNewStep) initialBranchIndex else 0,
                        stepIndex = currentStepIndex,
                        stepType = "tool",
                        title = result.summaryTitle,
                        toolName = action.toolName,
                        model = initialModel,
                        inputSummary = action.argsJson.take(220),
                        outputText = result.outputText,
                        structuredItemsJson = result.items.takeIf { it.isNotEmpty() }
                            ?.let { AgentStepTreeHelper.encodeItems(it) },
                        status = if (result.isError) "error" else "completed",
                        durationMs = toolDuration,
                        isActive = true,
                        createdAt = System.currentTimeMillis()
                    )
                    newSteps.add(step)
                    accumulatedSteps.add(step)
                    currentParentId = step.id
                    isFirstNewStep = false
                    currentStepIndex++
                    onProgress(accumulatedSteps.toList(), null, "")
                }

                is AgentAction.Analysis -> {
                    val step = AgentStepEntity(
                        id = UUID.randomUUID().toString(),
                        messageId = messageId,
                        conversationId = conversationId,
                        parentStepId = currentParentId,
                        branchIndex = if (isFirstNewStep) initialBranchIndex else 0,
                        stepIndex = currentStepIndex,
                        stepType = "analysis",
                        title = action.title,
                        model = initialModel,
                        inputSummary = action.thought.take(180),
                        outputText = action.content,
                        status = "completed",
                        durationMs = System.currentTimeMillis() - stepStart,
                        isActive = true,
                        createdAt = System.currentTimeMillis()
                    )
                    newSteps.add(step)
                    accumulatedSteps.add(step)
                    currentParentId = step.id
                    isFirstNewStep = false
                    currentStepIndex++
                    onProgress(accumulatedSteps.toList(), null, "")
                }

                is AgentAction.FinalAnswer -> {
                    val step = AgentStepEntity(
                        id = UUID.randomUUID().toString(),
                        messageId = messageId,
                        conversationId = conversationId,
                        parentStepId = currentParentId,
                        branchIndex = if (isFirstNewStep) initialBranchIndex else 0,
                        stepIndex = currentStepIndex,
                        stepType = "final",
                        title = "最终回答",
                        model = initialModel,
                        inputSummary = action.thought.take(180),
                        outputText = action.content,
                        status = if (userCancelled) "stopped" else "completed",
                        durationMs = System.currentTimeMillis() - stepStart,
                        isActive = true,
                        createdAt = System.currentTimeMillis()
                    )
                    newSteps.add(step)
                    accumulatedSteps.add(step)
                    finalText = action.content
                    onProgress(accumulatedSteps.toList(), null, finalText)
                    break
                }
            }
        }

        return LoopExecutionResult(newSteps = newSteps, finalText = finalText, loopBrokenNotice = loopNotice)
    }

    private suspend fun collectDecisionResponse(
        apiKey: String,
        baseUrl: String,
        isOfficial: Boolean,
        model: String,
        messages: List<MessageDto>
    ): String {
        val sb = StringBuilder()
        val req = ChatRequest(
            model = model,
            messages = messages,
            stream = true,
            thinking = if (isOfficial) ThinkingConfig("disabled") else null,
            temperature = if (isOfficial) 0.2 else settingsManager.getTemperature(),
            topP = settingsManager.getTopP(),
            maxTokens = minOf(settingsManager.getMaxOutputTokens() ?: 2048, 2048)
        )
        api.streamChat(apiKey, req, baseUrl).collect { ev ->
            if (ev is StreamEvent.Content) sb.append(ev.token)
        }
        return sb.toString()
    }

    private suspend fun streamFinalSynthesis(
        apiKey: String,
        baseUrl: String,
        isOfficial: Boolean,
        model: String,
        conversation: ConversationEntity?,
        userQuestion: String,
        historyBlock: String,
        memoryBlock: String?,
        priorSteps: List<AgentStepEntity>,
        correctionNote: String?,
        onToken: suspend (String) -> Unit
    ): Pair<String, Long> {
        val start = System.currentTimeMillis()
        val sb = StringBuilder()
        val today = SimpleDateFormat("yyyy-MM-dd EEEE", Locale.getDefault()).format(Date())
        val basePersona = conversation?.characterPrompt?.takeIf { it.isNotBlank() }
            ?: "你是 $model。今天是 $today。请基于已完成的执行检查点内容，给出准确、条理清晰、直击重点的最终回答；若有来源片段请用 [#序号] 标注，不要编造。"
        val systemPrompt = buildString {
            append(basePersona)
            if (!memoryBlock.isNullOrBlank()) {
                append("\n\n").append(memoryBlock)
            }
        }
        val checkpointText = buildCheckpointsBlock(priorSteps)
        val userPrompt = buildString {
            if (historyBlock.isNotBlank()) {
                append("【近期对话背景】\n").append(historyBlock).append("\n\n")
            }
            append("【用户问题】\n").append(userQuestion).append("\n\n")
            if (checkpointText.isNotBlank()) {
                append("【已完成步骤检查点结果】\n").append(checkpointText).append("\n\n")
            }
            if (!correctionNote.isNullOrBlank()) {
                append("【用户额外纠偏要求（请优先遵守）】\n").append(correctionNote).append("\n\n")
            }
            append("请直接输出最终回答正文（不要输出 JSON）。")
        }
        val req = ChatRequest(
            model = model,
            messages = listOf(
                MessageDto("system", systemPrompt),
                MessageDto("user", userPrompt)
            ),
            stream = true,
            thinking = if (isOfficial) ThinkingConfig("disabled") else null,
            temperature = settingsManager.getTemperature(),
            topP = settingsManager.getTopP(),
            maxTokens = settingsManager.getMaxOutputTokens()
        )
        api.streamChat(apiKey, req, baseUrl).collect { ev ->
            if (ev is StreamEvent.Content) {
                sb.append(ev.token)
                onToken(sb.toString())
            }
        }
        return sb.toString() to (System.currentTimeMillis() - start)
    }

    private fun buildPlannerMessages(
        model: String,
        toolsCatalog: String,
        userQuestion: String,
        historyBlock: String,
        memoryBlock: String?,
        priorSteps: List<AgentStepEntity>,
        correctionNote: String?,
        remainingSteps: Int
    ): List<MessageDto> {
        val today = SimpleDateFormat("yyyy-MM-dd EEEE", Locale.getDefault()).format(Date())
        val systemPrompt = """
            你是支持动态多步工具调用与检查点回溯的 AI 助手（模型：$model，今天是 $today）。
            可用工具列表：
            $toolsCatalog

            执行规则：
            1. 根据问题复杂度动态决定步数（剩余可用步数：$remainingSteps）。简单问题可直接输出 final，不要为了凑步数乱调工具。
            2. 不要重复调用已经执行过且参数相同的工具。
            3. 每一步必须严格只输出一个 JSON 对象，不要包含额外解释文字：
               - 调用工具：{"action":"tool","thought":"简短理由","tool":"工具名","args":{...}}
               - 产出中间规划/提纲/分析检查点（方便用户审阅修改后继续）：{"action":"analysis","thought":"简短理由","title":"步骤标题","content":"中间分析结果"}
               - 给出最终回答：{"action":"final","thought":"简短理由","content":"完整的最终回答（Markdown 格式）"}
        """.trimIndent() + (if (!memoryBlock.isNullOrBlank()) "\n\n$memoryBlock" else "")

        val checkpointBlock = buildCheckpointsBlock(priorSteps)
        val userContent = buildString {
            if (historyBlock.isNotBlank()) {
                append("【近期对话背景】\n").append(historyBlock).append("\n\n")
            }
            append("【用户问题】\n").append(userQuestion).append("\n\n")
            if (checkpointBlock.isNotBlank()) {
                append("【已完成步骤检查点（请在此基础上继续推进或输出 final）】\n")
                append(checkpointBlock).append("\n\n")
            }
            if (!correctionNote.isNullOrBlank()) {
                append("【用户本步纠偏要求（务必优先遵守）】\n").append(correctionNote).append("\n\n")
            }
            append("请输出下一步 JSON 动作：")
        }
        return listOf(
            MessageDto("system", systemPrompt),
            MessageDto("user", userContent)
        )
    }

    private fun buildCheckpointsBlock(steps: List<AgentStepEntity>): String {
        if (steps.isEmpty()) return ""
        return steps.joinToString("\n\n") { step ->
            val effective = AgentStepTreeHelper.buildEffectiveCheckpointText(step).take(2_800)
            val toolTag = step.toolName?.let { " (工具: $it)" }.orEmpty()
            "--- Step ${step.stepIndex} [${step.title}]$toolTag ---\n$effective"
        }
    }

    private fun buildRecentHistoryBlock(messages: List<MessageEntity>): String {
        return messages
            .filter { !it.isArchived && !it.isHidden }
            .takeLast(6)
            .joinToString("\n") { msg ->
                val role = if (msg.role == "user") "用户" else "助手"
                "$role: ${msg.content.withoutImportedSearchResults().take(400)}"
            }
    }

    private fun findLatestHiddenAttachment(messages: List<MessageEntity>): Pair<String, String>? {
        val docMsg = messages.lastOrNull {
            it.role == "user" && it.isHidden && it.content.trimStart().startsWith("📎 ")
        } ?: return null
        val lines = docMsg.content.lines()
        val fileName = lines.firstOrNull()?.removePrefix("📎 ")?.trim().orEmpty().ifBlank { "会话附件" }
        val body = docMsg.content.substringAfter("---\n", missingDelimiterValue = docMsg.content)
            .substringBeforeLast("\n---")
        return fileName to body
    }

    private fun buildStoppedSummary(steps: List<AgentStepEntity>): String {
        val last = steps.lastOrNull()
        return buildString {
            append("已停止执行，保留已完成的前 ${steps.size} 步检查点（点击下方「⚡ ${steps.size}步」可继续或换模型重跑）。")
            if (last != null && last.outputText.isNotBlank()) {
                append("\n\n最近一步（Step ${last.stepIndex} · ${last.title}）摘要：\n")
                append(last.outputText.take(400))
            }
        }
    }
}
