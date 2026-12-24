package com.deepseekchat.util.agent

import com.deepseekchat.data.repository.KnowledgeRepository
import com.deepseekchat.data.repository.MemoryRepository
import com.deepseekchat.util.SettingsManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AgentToolRegistry @Inject constructor(
    private val knowledgeRepository: KnowledgeRepository,
    private val memoryRepository: MemoryRepository,
    private val settingsManager: SettingsManager
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val tools: List<AgentTool> = listOf(
        WebSearchTool(
            configProvider = {
                WebSearchConfig(
                    provider = settingsManager.getWebSearchProvider(),
                    apiKey = settingsManager.getWebSearchApiKey().orEmpty()
                )
            }
        ),
        FetchWebpageTool(),
        SearchKnowledgeBaseTool(knowledgeRepository, json),
        QueryLongTermMemoryTool(memoryRepository, settingsManager, json),
        CalculateAndTimeTool(json),
        ReadAttachmentSectionTool(json)
    )

    private val toolMap: Map<String, AgentTool> = tools.associateBy { it.name }

    fun getTools(): List<AgentTool> = tools

    fun buildToolsCatalogPrompt(context: AgentToolContext): String {
        val kbHint = if (context.selectedKbIds.isNotEmpty()) {
            "（当前已选 ${context.selectedKbIds.size} 个知识库）"
        } else {
            "（若未手动勾选，将检索全部知识库）"
        }
        val attachHint = if (!context.attachmentContent.isNullOrBlank() || !context.hiddenAttachmentFallback.isNullOrBlank()) {
            "（当前会话有可用附件）"
        } else {
            "（当前会话暂无附件）"
        }
        return tools.joinToString("\n") { tool ->
            val extra = when (tool.name) {
                "search_knowledge_base" -> " $kbHint"
                "read_attachment_section" -> " $attachHint"
                else -> ""
            }
            "- ${tool.name}（${tool.displayName}）：${tool.description}$extra 参数：${tool.argsHint}"
        }
    }

    suspend fun execute(
        toolName: String,
        argsJson: String,
        context: AgentToolContext
    ): AgentToolResult {
        val tool = toolMap[toolName.trim().lowercase()]
            ?: return AgentToolResult(
                summaryTitle = "未知工具：$toolName",
                outputText = "工具「$toolName」不存在，可用工具：${tools.joinToString { it.name }}",
                isError = true
            )
        return runCatching { tool.execute(argsJson, context) }.getOrElse { err ->
            AgentToolResult(
                summaryTitle = "${tool.displayName}执行异常",
                outputText = "执行失败：${err.message ?: err.javaClass.simpleName}",
                isError = true
            )
        }
    }
}

private class SearchKnowledgeBaseTool(
    private val knowledgeRepository: KnowledgeRepository,
    private val json: Json
) : AgentTool {
    override val name: String = "search_knowledge_base"
    override val displayName: String = "检索个人知识库"
    override val description: String = "在用户本地专题知识库中做离线 FTS4+BM25（或混合向量）检索，返回带页码与来源的片段。"
    override val argsHint: String = """{"query":"检索关键词"}"""

    override suspend fun execute(argsJson: String, context: AgentToolContext): AgentToolResult {
        val query = parseArgString(argsJson, "query", json)
        if (query.isBlank()) {
            return AgentToolResult("知识库检索失败", "缺少必填参数 query", isError = true)
        }
        val targetKbIds = if (context.selectedKbIds.isNotEmpty()) {
            context.selectedKbIds
        } else {
            knowledgeRepository.getAllKnowledgeBases().map { it.id }
        }
        if (targetKbIds.isEmpty()) {
            return AgentToolResult(
                summaryTitle = "暂无可用知识库",
                outputText = "用户尚未创建个人知识库，无法检索本地文档。可改用联网搜索或通用知识回答。"
            )
        }
        val outcome = knowledgeRepository.search(query, targetKbIds)
        if (outcome.hits.isEmpty()) {
            return AgentToolResult(
                summaryTitle = "知识库未命中：$query",
                outputText = outcome.notice ?: "当前知识库中未检索到与「$query」高相关的片段。"
            )
        }
        val items = outcome.hits.map { hit ->
            val page = hit.pageNumber?.let { "第${it}页" } ?: "块#${hit.chunkIndex}"
            AgentCheckItem(
                id = "rag_${hit.sourceName.hashCode()}_${hit.chunkIndex}",
                label = "${hit.sourceName} · $page",
                detail = hit.promptContext?.takeIf { it.isNotBlank() } ?: hit.excerpt,
                enabled = true,
                meta = String.format(java.util.Locale.US, "相关度 %.2f", hit.score)
            )
        }
        val text = knowledgeRepository.formatPromptContext(outcome.hits)
        return AgentToolResult(
            summaryTitle = "知识库检索：${outcome.hits.size} 条命中",
            outputText = text,
            items = items,
            ragCitations = outcome.hits
        )
    }
}

private class QueryLongTermMemoryTool(
    private val memoryRepository: MemoryRepository,
    private val settingsManager: SettingsManager,
    private val json: Json
) : AgentTool {
    override val name: String = "query_long_term_memory"
    override val displayName: String = "查询长期记忆"
    override val description: String = "读取用户跨会话长期记忆卡片（偏好、身份、技术栈、约束）。"
    override val argsHint: String = """{"keyword":"可选关键词"}"""

    override suspend fun execute(argsJson: String, context: AgentToolContext): AgentToolResult {
        if (context.isCharacterConversation && !settingsManager.isCharacterMemoryEnabled(context.conversationId)) {
            return AgentToolResult(
                summaryTitle = "角色模式已隔离记忆",
                outputText = "当前为角色扮演会话且未开启全局长期记忆注入。"
            )
        }
        val keyword = parseArgString(argsJson, "keyword", json).lowercase()
        val all = memoryRepository.getAllMemoriesOnce().filter { it.enabled }
        val filtered = if (keyword.isBlank()) all else all.filter {
            it.content.lowercase().contains(keyword) || it.category.lowercase().contains(keyword)
        }
        if (filtered.isEmpty()) {
            return AgentToolResult(
                summaryTitle = "未找到匹配记忆卡片",
                outputText = if (keyword.isBlank()) "当前没有启用的长期记忆卡片。" else "未找到包含「$keyword」的长期记忆。"
            )
        }
        val items = filtered.take(12).map { card ->
            AgentCheckItem(
                id = "mem_${card.id}",
                label = card.category,
                detail = card.content,
                enabled = true,
                meta = "记忆卡片"
            )
        }
        val text = items.mapIndexed { idx, item -> "[#${idx + 1}] [${item.label}] ${item.detail}" }
            .joinToString("\n")
        return AgentToolResult(
            summaryTitle = "长期记忆：读取 ${items.size} 条",
            outputText = text,
            items = items
        )
    }
}

private class CalculateAndTimeTool(
    private val json: Json
) : AgentTool {
    override val name: String = "calculate_and_time"
    override val displayName: String = "精确计算与日期"
    override val description: String = "执行精确数学表达式计算（+ - * / % ^ 括号 百分比 sqrt abs 等）或日期计算（now / days_between / add_days）。"
    override val argsHint: String = """{"expression":"(120*1.15)/3"} 或 {"timeOp":"days_between","arg1":"2026-01-01","arg2":"2026-12-22"}"""

    override suspend fun execute(argsJson: String, context: AgentToolContext): AgentToolResult {
        val obj = runCatching { json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()
        val expr = obj?.get("expression")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val timeOp = obj?.get("timeOp")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        if (expr.isNotBlank()) {
            return MathAndTimeEvaluator.evaluateExpression(expr).fold(
                onSuccess = { value ->
                    AgentToolResult(
                        summaryTitle = "计算：$expr = $value",
                        outputText = "$expr = $value"
                    )
                },
                onFailure = { err ->
                    AgentToolResult("计算失败", "表达式「$expr」计算错误：${err.message}", isError = true)
                }
            )
        }
        if (timeOp.isNotBlank()) {
            val arg1 = obj?.get("arg1")?.jsonPrimitive?.contentOrNull.orEmpty()
            val arg2 = obj?.get("arg2")?.jsonPrimitive?.contentOrNull.orEmpty()
            return MathAndTimeEvaluator.evaluateTimeOp(timeOp, arg1, arg2).fold(
                onSuccess = { text -> AgentToolResult("日期时间计算", text) },
                onFailure = { err -> AgentToolResult("日期计算失败", err.message ?: "参数错误", isError = true) }
            )
        }
        return AgentToolResult("参数缺失", "请提供 expression 或 timeOp 参数。", isError = true)
    }
}

private class ReadAttachmentSectionTool(
    private val json: Json
) : AgentTool {
    override val name: String = "read_attachment_section"
    override val displayName: String = "精读会话附件"
    override val description: String = "按关键词定位或按分段索引读取当前会话上传的长文档附件（避免一次塞爆上下文）。"
    override val argsHint: String = """{"keyword":"可选关键词","section":0}"""

    override suspend fun execute(argsJson: String, context: AgentToolContext): AgentToolResult {
        val source = context.attachmentContent?.takeIf { it.isNotBlank() }
            ?: context.hiddenAttachmentFallback?.takeIf { it.isNotBlank() }
            ?: return AgentToolResult("无可用附件", "当前会话未检测到上传的文档附件。")
        val obj = runCatching { json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()
        val keyword = obj?.get("keyword")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val section = (obj?.get("section")?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
        val chunkSize = 3_000
        val fileName = context.attachmentFileName ?: "会话附件"

        if (keyword.isNotBlank()) {
            val idx = source.indexOf(keyword, ignoreCase = true)
            if (idx >= 0) {
                val start = (idx - 400).coerceAtLeast(0)
                val end = (idx + 2_600).coerceAtMost(source.length)
                val snippet = source.substring(start, end)
                return AgentToolResult(
                    summaryTitle = "附件精读：$fileName（命中「$keyword」）",
                    outputText = "来源：$fileName（字符区间 $start..$end / 总长 ${source.length}）\n\n$snippet"
                )
            }
        }
        val totalSections = ((source.length + chunkSize - 1) / chunkSize).coerceAtLeast(1)
        val safeSection = section.coerceAtMost(totalSections - 1)
        val start = safeSection * chunkSize
        val end = (start + chunkSize).coerceAtMost(source.length)
        return AgentToolResult(
            summaryTitle = "附件分段：$fileName（${safeSection + 1}/$totalSections）",
            outputText = "来源：$fileName（第 ${safeSection + 1}/$totalSections 段，总长 ${source.length} 字）\n\n${source.substring(start, end)}"
        )
    }
}
