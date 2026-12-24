package com.deepseekchat.util.agent

import com.deepseekchat.data.local.entity.AgentStepEntity
import com.deepseekchat.data.repository.RagCitationItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class AgentCheckItem(
    val id: String,
    val label: String,
    val detail: String,
    val enabled: Boolean = true,
    val meta: String = ""
)

data class AgentToolContext(
    val conversationId: String,
    val selectedKbIds: List<String>,
    val isCharacterConversation: Boolean,
    val attachmentFileName: String? = null,
    val attachmentContent: String? = null,
    val hiddenAttachmentFallback: String? = null
)

data class AgentToolResult(
    val summaryTitle: String,
    val outputText: String,
    val items: List<AgentCheckItem> = emptyList(),
    val ragCitations: List<RagCitationItem> = emptyList(),
    val isError: Boolean = false
)

interface AgentTool {
    val name: String
    val displayName: String
    val description: String
    val argsHint: String
    suspend fun execute(argsJson: String, context: AgentToolContext): AgentToolResult
}

sealed class AgentAction {
    data class CallTool(
        val toolName: String,
        val argsJson: String,
        val thought: String = ""
    ) : AgentAction()

    data class Analysis(
        val title: String,
        val content: String,
        val thought: String = ""
    ) : AgentAction()

    data class FinalAnswer(
        val content: String,
        val thought: String = ""
    ) : AgentAction()
}

object AgentProtocolParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val fencedJsonRegex = Regex("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```", RegexOption.IGNORE_CASE)

    fun parse(rawOutput: String): AgentAction {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) {
            return AgentAction.FinalAnswer("")
        }
        val candidate = extractJsonCandidate(trimmed) ?: return AgentAction.FinalAnswer(trimmed)
        val obj = runCatching { json.parseToJsonElement(candidate) as? JsonObject }.getOrNull()
            ?: return AgentAction.FinalAnswer(trimmed)

        val action = obj["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
            ?: return AgentAction.FinalAnswer(trimmed)
        val thought = obj["thought"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()

        return when (action) {
            "tool" -> {
                val toolName = obj["tool"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (toolName.isEmpty()) {
                    AgentAction.FinalAnswer(trimmed)
                } else {
                    val argsElement = obj["args"]
                    val argsJson = when {
                        argsElement == null -> "{}"
                        argsElement is JsonObject -> argsElement.toString()
                        else -> {
                            val str = runCatching { argsElement.jsonPrimitive.contentOrNull }.getOrNull()
                            if (!str.isNullOrBlank()) str else "{}"
                        }
                    }
                    AgentAction.CallTool(
                        toolName = toolName,
                        argsJson = argsJson,
                        thought = thought
                    )
                }
            }
            "analysis" -> {
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "阶段分析" }
                val content = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (content.isBlank()) {
                    AgentAction.FinalAnswer(trimmed)
                } else {
                    AgentAction.Analysis(title = title, content = content, thought = thought)
                }
            }
            "final" -> {
                val answer = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                AgentAction.FinalAnswer(content = answer.ifBlank { trimmed }, thought = thought)
            }
            else -> AgentAction.FinalAnswer(trimmed)
        }
    }

    private fun extractJsonCandidate(text: String): String? {
        if (text.startsWith("{") && text.endsWith("}")) return text
        fencedJsonRegex.find(text)?.groupValues?.getOrNull(1)?.let { return it }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start >= 0 && end > start && text.substring(start, end + 1).contains("\"action\"")) {
            return text.substring(start, end + 1)
        }
        return null
    }
}

data class AgentMessageSummary(
    val activeStepCount: Int,
    val totalStepCount: Int,
    val branchVersionCount: Int,
    val models: List<String>
)

object AgentStepTreeHelper {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    fun getActiveChain(steps: List<AgentStepEntity>): List<AgentStepEntity> {
        if (steps.isEmpty()) return emptyList()
        val active = steps.filter { it.isActive }
        val source = if (active.isNotEmpty()) active else steps
        return source.sortedWith(compareBy<AgentStepEntity> { it.stepIndex }.thenBy { it.createdAt })
    }

    fun getSiblings(steps: List<AgentStepEntity>, stepId: String): List<AgentStepEntity> {
        val target = steps.firstOrNull { it.id == stepId } ?: return emptyList()
        return steps
            .filter { it.parentStepId == target.parentStepId }
            .sortedWith(compareBy<AgentStepEntity> { it.branchIndex }.thenBy { it.createdAt })
    }

    fun getAncestorsBefore(steps: List<AgentStepEntity>, stepId: String): List<AgentStepEntity> {
        val byId = steps.associateBy { it.id }
        val target = byId[stepId] ?: return emptyList()
        val result = mutableListOf<AgentStepEntity>()
        val visited = mutableSetOf<String>()
        var cursor = target.parentStepId?.let { byId[it] }
        while (cursor != null && visited.add(cursor.id)) {
            result.add(cursor)
            cursor = cursor.parentStepId?.let { byId[it] }
        }
        return result.asReversed()
    }

    fun getBranchChainThrough(steps: List<AgentStepEntity>, targetStepId: String): List<AgentStepEntity> {
        val byId = steps.associateBy { it.id }
        val target = byId[targetStepId] ?: return emptyList()
        val ancestors = getAncestorsBefore(steps, targetStepId)
        val childrenByParent = steps.groupBy { it.parentStepId }
        val descendants = mutableListOf<AgentStepEntity>()
        val visited = mutableSetOf(target.id)
        var current = target
        while (true) {
            val kids = childrenByParent[current.id]
                .orEmpty()
                .filter { it.id !in visited }
                .sortedWith(compareByDescending<AgentStepEntity> { it.isActive }.thenByDescending { it.createdAt })
            val next = kids.firstOrNull() ?: break
            visited.add(next.id)
            descendants.add(next)
            current = next
        }
        return ancestors + target + descendants
    }

    fun summarize(steps: List<AgentStepEntity>): AgentMessageSummary {
        if (steps.isEmpty()) {
            return AgentMessageSummary(0, 0, 0, emptyList())
        }
        val activeChain = getActiveChain(steps)
        val parentCounts = steps.groupBy { it.parentStepId }.values.maxOfOrNull { it.size } ?: 1
        val leafCount = steps.count { step -> steps.none { it.parentStepId == step.id } }.coerceAtLeast(1)
        val models = activeChain.map { it.model }.filter { it.isNotBlank() }.distinct()
        return AgentMessageSummary(
            activeStepCount = activeChain.size,
            totalStepCount = steps.size,
            branchVersionCount = maxOf(parentCounts, leafCount),
            models = models
        )
    }

    fun encodeItems(items: List<AgentCheckItem>): String = json.encodeToString(items)

    fun decodeItems(raw: String?): List<AgentCheckItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<AgentCheckItem>>(raw) }.getOrElse { emptyList() }
    }

    fun buildEffectiveCheckpointText(
        step: AgentStepEntity,
        itemsOverride: List<AgentCheckItem>? = null
    ): String {
        val items = itemsOverride ?: decodeItems(step.structuredItemsJson)
        if (items.isEmpty()) {
            return step.outputText
        }
        val enabled = items.filter { it.enabled }
        if (enabled.isEmpty()) {
            return "（用户已取消勾选本步骤的全部 ${items.size} 条候选内容）"
        }
        return enabled.mapIndexed { idx, item ->
            val metaSuffix = if (item.meta.isNotBlank()) " [${item.meta}]" else ""
            "[#${idx + 1}] ${item.label}$metaSuffix\n${item.detail}"
        }.joinToString("\n\n")
    }

    fun normalizeToolSignature(toolName: String, argsJson: String): String {
        val normTool = toolName.trim().lowercase()
        val normArgs = argsJson
            .lowercase()
            .replace(Regex("\\s+"), "")
            .trim()
        return "$normTool|$normArgs"
    }

    /**
     * Smart default pair for 2 or 3+ sibling branches:
     * A = current selected branch; B = adjacent previous sibling (or next if current is first).
     */
    fun <T> pickSmartComparePair(
        siblings: List<T>,
        currentId: String,
        idOf: (T) -> String
    ): Pair<T, T>? {
        if (siblings.size < 2) return null
        val currentIdx = siblings.indexOfFirst { idOf(it) == currentId }.takeIf { it >= 0 } ?: siblings.lastIndex
        val otherIdx = if (currentIdx > 0) currentIdx - 1 else 1
        return siblings[currentIdx] to siblings[otherIdx]
    }
}
