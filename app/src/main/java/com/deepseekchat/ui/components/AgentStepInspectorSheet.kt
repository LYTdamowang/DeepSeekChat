package com.deepseekchat.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.deepseekchat.data.local.entity.AgentStepEntity
import com.deepseekchat.util.ConnectedModelOption
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.agent.AgentCheckItem
import com.deepseekchat.util.agent.AgentStepTreeHelper
import com.deepseekchat.util.toReadableAiText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

data class AgentRerunRequest(
    val targetStepId: String,
    val modelOverride: String,
    val providerIdOverride: String? = null,
    val correctionNote: String?,
    val editedOutput: String? = null,
    val updatedItems: List<AgentCheckItem>? = null,
    val resumeAfterTargetStep: Boolean = false
)

private val stepInputJson = Json { ignoreUnknownKeys = true; isLenient = true }

private fun friendlyStepTypeLabel(step: AgentStepEntity): String {
    return when (step.toolName?.lowercase()) {
        "web_search" -> "联网搜索"
        "fetch_webpage" -> "抓取网页"
        "search_knowledge_base" -> "知识库检索"
        "query_long_term_memory" -> "长期记忆"
        "calculate_and_time" -> "精确计算"
        "read_attachment_section" -> "读取附件"
        else -> when (step.stepType) {
            "analysis" -> "阶段分析"
            "final" -> "最终回答"
            "tool" -> "工具调用"
            else -> step.stepType
        }
    }
}

private fun formatFriendlyStepInput(step: AgentStepEntity): String {
    val raw = step.inputSummary.trim()
    if (raw.isBlank()) return ""
    if (!raw.startsWith("{")) return raw
    val obj = runCatching { stepInputJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        ?: return raw
    val parts = buildList {
        obj["query"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { add("关键词：$it") }
        obj["keyword"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { add("关键词：$it") }
        obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { add("网址：$it") }
        obj["expression"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { add("表达式：$it") }
        obj["timeOp"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { add("日期计算：$it") }
        obj["section"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { add("分段：#$it") }
    }
    return if (parts.isNotEmpty()) parts.joinToString(" · ") else raw
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentStepInspectorSheet(
    steps: List<AgentStepEntity>,
    availableModels: List<ConnectedModelOption>,
    currentDefaultModel: String,
    currentProviderId: String = SettingsManager.DEFAULT_PROVIDER_ID,
    isRerunning: Boolean,
    rerunStatusText: String?,
    onDismiss: () -> Unit,
    onSwitchBranch: (targetStepId: String) -> Unit,
    onRerun: (AgentRerunRequest) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val activeChain = remember(steps) { AgentStepTreeHelper.getActiveChain(steps) }
    val expandedIds = remember { mutableStateMapOf<String, Boolean>() }
    val editedItemsByStep = remember(steps) { mutableStateMapOf<String, List<AgentCheckItem>>() }

    var modelRerunTarget by remember { mutableStateOf<AgentStepEntity?>(null) }
    var editResumeTarget by remember { mutableStateOf<AgentStepEntity?>(null) }
    var compareTargetStep by remember { mutableStateOf<AgentStepEntity?>(null) }

    ModalBottomSheet(
        onDismissRequest = { if (!isRerunning) onDismiss() },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Bolt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "多步执行过程（共 ${activeChain.size} 步）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "点击步骤可展开详情；可从任意一步换模型重跑，原版本会保留",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onDismiss, enabled = !isRerunning) {
                    Text("关闭")
                }
            }

            if (isRerunning || !rerunStatusText.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (isRerunning) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                        Text(
                            text = rerunStatusText ?: "正在从所选步骤重跑...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            if (activeChain.isEmpty()) {
                Text(
                    "暂无执行步骤记录",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    activeChain.forEach { step ->
                        val siblings = AgentStepTreeHelper.getSiblings(steps, step.id)
                        val decodedItems = remember(step.id, step.structuredItemsJson) {
                            AgentStepTreeHelper.decodeItems(step.structuredItemsJson)
                        }
                        val currentItems = editedItemsByStep[step.id] ?: decodedItems
                        // All cards start collapsed for a clean overview timeline
                        val isExpanded = expandedIds[step.id] ?: false

                        AgentStepCard(
                            step = step,
                            siblings = siblings,
                            items = currentItems,
                            isExpanded = isExpanded,
                            isBusy = isRerunning,
                            onToggleExpand = { expandedIds[step.id] = !isExpanded },
                            onSelectSibling = { targetId ->
                                if (targetId != step.id) onSwitchBranch(targetId)
                            },
                            onCompareBranches = { compareTargetStep = step },
                            onToggleItem = { itemId ->
                                val updated = currentItems.map { item ->
                                    if (item.id == itemId) item.copy(enabled = !item.enabled) else item
                                }
                                editedItemsByStep[step.id] = updated
                            },
                            onRerunWithModel = { modelRerunTarget = step },
                            onEditAndResume = { editResumeTarget = step }
                        )
                    }
                }
            }
        }
    }

    // Dialog 1: Cross-provider connected model rerun
    modelRerunTarget?.let { target ->
        StepModelRerunDialog(
            step = target,
            availableModels = availableModels,
            initialProviderId = currentProviderId,
            initialModel = target.model.ifBlank { currentDefaultModel },
            onDismiss = { modelRerunTarget = null },
            onConfirm = { chosen, note ->
                modelRerunTarget = null
                onRerun(
                    AgentRerunRequest(
                        targetStepId = target.id,
                        modelOverride = chosen.modelId,
                        providerIdOverride = chosen.providerId,
                        correctionNote = note.trim().takeIf { it.isNotEmpty() },
                        resumeAfterTargetStep = false
                    )
                )
            }
        )
    }

    // Dialog 2: Edit checkpoint output / filtered items & resume from next step
    editResumeTarget?.let { target ->
        val itemsForStep = editedItemsByStep[target.id] ?: AgentStepTreeHelper.decodeItems(target.structuredItemsJson)
        val initialEffectiveText = AgentStepTreeHelper.buildEffectiveCheckpointText(target, itemsForStep)
        StepEditResumeDialog(
            step = target,
            initialText = initialEffectiveText,
            availableModels = availableModels,
            initialProviderId = currentProviderId,
            initialModel = target.model.ifBlank { currentDefaultModel },
            hasCheckItems = itemsForStep.isNotEmpty(),
            onDismiss = { editResumeTarget = null },
            onConfirm = { editedText, chosen, note ->
                editResumeTarget = null
                onRerun(
                    AgentRerunRequest(
                        targetStepId = target.id,
                        modelOverride = chosen.modelId,
                        providerIdOverride = chosen.providerId,
                        correctionNote = note.trim().takeIf { it.isNotEmpty() },
                        editedOutput = editedText,
                        updatedItems = itemsForStep.takeIf { it.isNotEmpty() },
                        resumeAfterTargetStep = true
                    )
                )
            }
        )
    }

    // Dialog 3: Full-screen step-level version compare with smart default & 3+ branch pickers
    compareTargetStep?.let { target ->
        val siblings = AgentStepTreeHelper.getSiblings(steps, target.id)
        if (siblings.size >= 2) {
            AgentStepCompareDialog(
                allSteps = steps,
                siblings = siblings,
                initialTargetId = target.id,
                onDismiss = { compareTargetStep = null },
                onSelectBranch = { chosenStepId ->
                    compareTargetStep = null
                    onSwitchBranch(chosenStepId)
                }
            )
        } else {
            compareTargetStep = null
        }
    }
}

@Composable
private fun AgentStepCard(
    step: AgentStepEntity,
    siblings: List<AgentStepEntity>,
    items: List<AgentCheckItem>,
    isExpanded: Boolean,
    isBusy: Boolean,
    onToggleExpand: () -> Unit,
    onSelectSibling: (String) -> Unit,
    onCompareBranches: () -> Unit,
    onToggleItem: (String) -> Unit,
    onRerunWithModel: () -> Unit,
    onEditAndResume: () -> Unit
) {
    val typeLabel = friendlyStepTypeLabel(step)
    val statusColor = when (step.status) {
        "error" -> MaterialTheme.colorScheme.error
        "stopped" -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    val durationText = if (step.durationMs > 0) {
        String.format(Locale.US, "%.1fs", step.durationMs / 1000.0)
    } else ""
    val friendlyInput = remember(step.inputSummary) { formatFriendlyStepInput(step) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        border = BorderStroke(
            width = 1.dp,
            color = if (step.status == "error") {
                MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.38f)
            }
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // Compact header row (always visible)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = step.stepIndex.toString(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = statusColor
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = buildString {
                                append(typeLabel)
                                append(" · ${SettingsManager.modelDisplayName(step.model)}")
                                if (durationText.isNotEmpty()) append(" · $durationText")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (items.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                            ) {
                                Text(
                                    text = "${items.size} 条结果",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }
                        if (step.status == "error") {
                            Icon(
                                Icons.Default.ErrorOutline,
                                contentDescription = "失败",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (isExpanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Intuitive inline version chips (always visible when this step has multiple versions)
            if (siblings.size > 1) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    siblings.forEachIndexed { idx, sib ->
                        val isCurrent = sib.id == step.id
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .clickable(enabled = !isBusy && !isCurrent) { onSelectSibling(sib.id) },
                            shape = RoundedCornerShape(18.dp),
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                if (isCurrent) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                                Text(
                                    text = "版本${idx + 1} · ${SettingsManager.modelDisplayName(sib.model)}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                                    ),
                                    color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(enabled = !isBusy, onClick = onCompareBranches),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.CompareArrows,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                "对比",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "点版本可立即切换（聊天页回复会同步更新）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                )
            }

            // Expandable detail section
            AnimatedVisibility(visible = isExpanded) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    if (friendlyInput.isNotBlank()) {
                        Text(
                            text = friendlyInput,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(6.dp))
                    }

                    if (items.isNotEmpty()) {
                        Text(
                            text = "取消勾选不需要的条目后，点「按勾选继续」",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        items.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
                                    .clickable(enabled = !isBusy) { onToggleItem(item.id) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Checkbox(
                                    checked = item.enabled,
                                    onCheckedChange = { if (!isBusy) onToggleItem(item.id) },
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = item.label,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (item.meta.isNotBlank()) {
                                            Text(
                                                text = item.meta,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Text(
                                        text = item.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                    } else {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)
                        ) {
                            Text(
                                text = step.outputText.ifBlank { "(无输出内容)" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onRerunWithModel,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.SwapHoriz, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("从这步重跑", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        if (step.stepType != "final") {
                            OutlinedButton(
                                onClick = onEditAndResume,
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    if (items.isNotEmpty()) Icons.Default.PlayArrow else Icons.Default.Edit,
                                    null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (items.isNotEmpty()) "按勾选继续" else "修改并继续",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepModelRerunDialog(
    step: AgentStepEntity,
    availableModels: List<ConnectedModelOption>,
    initialProviderId: String,
    initialModel: String,
    onDismiss: () -> Unit,
    onConfirm: (chosen: ConnectedModelOption, correctionNote: String) -> Unit
) {
    val models = remember(availableModels, initialProviderId, initialModel) {
        if (availableModels.isNotEmpty()) availableModels else listOf(
            ConnectedModelOption(
                providerId = initialProviderId,
                providerName = "当前服务商",
                modelId = initialModel,
                displayName = SettingsManager.modelDisplayName(initialModel)
            )
        )
    }
    val providerNames = remember(models) { models.map { it.providerName }.distinct() }
    var selectedProvider by remember { mutableStateOf<String?>(null) } // null = 全部
    var searchQuery by remember { mutableStateOf("") }
    var selectedOption by remember {
        mutableStateOf(
            models.firstOrNull { it.providerId == initialProviderId && it.modelId == initialModel }
                ?: models.firstOrNull { it.modelId == initialModel }
                ?: models.first()
        )
    }
    var note by remember { mutableStateOf("") }

    val filteredModels = remember(models, selectedProvider, searchQuery) {
        val q = searchQuery.trim().lowercase()
        models.filter { opt ->
            val matchProvider = selectedProvider == null || opt.providerName == selectedProvider
            val matchQuery = q.isEmpty() ||
                opt.modelId.lowercase().contains(q) ||
                opt.displayName.lowercase().contains(q) ||
                opt.providerName.lowercase().contains(q)
            matchProvider && matchQuery
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("从第 ${step.stepIndex} 步换模型重跑") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "保留前 ${step.stepIndex - 1} 步结果，换模型或补充要求生成新版本（原版本会保留）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (models.size > 5) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索模型，如 claude / gpt / deepseek") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "清空", modifier = Modifier.size(18.dp))
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }

                if (providerNames.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = selectedProvider == null,
                            onClick = { selectedProvider = null },
                            label = { Text("全部") }
                        )
                        providerNames.forEach { pName ->
                            FilterChip(
                                selected = selectedProvider == pName,
                                onClick = { selectedProvider = pName },
                                label = { Text(pName, maxLines = 1) }
                            )
                        }
                    }
                }

                if (filteredModels.isEmpty()) {
                    Text(
                        "未找到匹配的模型，请调整关键词或切换渠道。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filteredModels, key = { "${it.providerId}|${it.modelId}" }) { opt ->
                            val isSelected = opt.providerId == selectedOption.providerId && opt.modelId == selectedOption.modelId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                    )
                                    .clickable { selectedOption = opt }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { selectedOption = opt }
                                )
                                Spacer(Modifier.width(4.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        opt.displayName,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sub = buildList {
                                        if (opt.displayName != opt.modelId) add(opt.modelId)
                                        if (selectedProvider == null && providerNames.size > 1) add(opt.providerName)
                                    }.joinToString(" · ")
                                    if (sub.isNotBlank()) {
                                        Text(
                                            sub,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("补充要求（可选）") },
                    placeholder = { Text("例如：重点对比性能数据，控制在 300 字内") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 3
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selectedOption, note) }) {
                Text("开始重跑")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun StepEditResumeDialog(
    step: AgentStepEntity,
    initialText: String,
    availableModels: List<ConnectedModelOption>,
    initialProviderId: String,
    initialModel: String,
    hasCheckItems: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (editedText: String, chosen: ConnectedModelOption, note: String) -> Unit
) {
    val models = remember(availableModels, initialProviderId, initialModel) {
        if (availableModels.isNotEmpty()) availableModels else listOf(
            ConnectedModelOption(
                providerId = initialProviderId,
                providerName = "当前服务商",
                modelId = initialModel,
                displayName = SettingsManager.modelDisplayName(initialModel)
            )
        )
    }
    var editedText by remember { mutableStateOf(initialText) }
    var selectedOption by remember {
        mutableStateOf(
            models.firstOrNull { it.providerId == initialProviderId && it.modelId == initialModel }
                ?: models.firstOrNull { it.modelId == initialModel }
                ?: models.first()
        )
    }
    var note by remember { mutableStateOf("") }
    var showModelPicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (hasCheckItems) "确认勾选内容并继续" else "修改第 ${step.stepIndex} 步并继续")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "保留修改后的内容作为本步结果，直接从第 ${step.stepIndex + 1} 步继续生成。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = editedText,
                    onValueChange = { editedText = it },
                    label = { Text("本步结果内容") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    maxLines = 8
                )
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showModelPicker = true },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "后续使用模型：${selectedOption.displayName}",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${selectedOption.providerName}（点此切换）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Icon(
                            Icons.Default.ExpandMore,
                            contentDescription = "切换模型",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("补充要求（可选）") },
                    placeholder = { Text("例如：直接生成 Markdown 对比表") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = editedText.isNotBlank(),
                onClick = { onConfirm(editedText, selectedOption, note) }
            ) {
                Text("继续生成")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )

    if (showModelPicker) {
        ConnectedModelPickerDialog(
            models = models,
            selected = selectedOption,
            onDismiss = { showModelPicker = false },
            onSelect = { chosen ->
                selectedOption = chosen
                showModelPicker = false
            }
        )
    }
}

@Composable
private fun ConnectedModelPickerDialog(
    models: List<ConnectedModelOption>,
    selected: ConnectedModelOption,
    onDismiss: () -> Unit,
    onSelect: (ConnectedModelOption) -> Unit
) {
    val providerNames = remember(models) { models.map { it.providerName }.distinct() }
    var selectedProvider by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, selectedProvider, query) {
        val q = query.trim().lowercase()
        models.filter { opt ->
            val matchProvider = selectedProvider == null || opt.providerName == selectedProvider
            val matchQuery = q.isEmpty() ||
                opt.modelId.lowercase().contains(q) ||
                opt.displayName.lowercase().contains(q) ||
                opt.providerName.lowercase().contains(q)
            matchProvider && matchQuery
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("切换后续使用模型") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("搜索模型或渠道") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                if (providerNames.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = selectedProvider == null,
                            onClick = { selectedProvider = null },
                            label = { Text("全部") }
                        )
                        providerNames.forEach { pName ->
                            FilterChip(
                                selected = selectedProvider == pName,
                                onClick = { selectedProvider = pName },
                                label = { Text(pName, maxLines = 1) }
                            )
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filtered, key = { "${it.providerId}|${it.modelId}" }) { opt ->
                        val isSelected = opt.providerId == selected.providerId && opt.modelId == selected.modelId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                )
                                .clickable { onSelect(opt) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { onSelect(opt) }
                            )
                            Spacer(Modifier.width(4.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    opt.displayName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    opt.providerName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgentStepCompareDialog(
    allSteps: List<AgentStepEntity>,
    siblings: List<AgentStepEntity>,
    initialTargetId: String,
    onDismiss: () -> Unit,
    onSelectBranch: (String) -> Unit
) {
    val defaultPair = remember(siblings, initialTargetId) {
        AgentStepTreeHelper.pickSmartComparePair(siblings, initialTargetId) { it.id }
            ?: (siblings.first() to siblings.last())
    }
    var leftId by remember(siblings, initialTargetId) { mutableStateOf(defaultPair.first.id) }
    var rightId by remember(siblings, initialTargetId) { mutableStateOf(defaultPair.second.id) }

    val leftStep = siblings.firstOrNull { it.id == leftId } ?: defaultPair.first
    val rightStep = siblings.firstOrNull { it.id == rightId } ?: defaultPair.second
    val leftChain = remember(allSteps, leftStep.id) { AgentStepTreeHelper.getBranchChainThrough(allSteps, leftStep.id) }
    val rightChain = remember(allSteps, rightStep.id) { AgentStepTreeHelper.getBranchChainThrough(allSteps, rightStep.id) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("版本对比（第 ${leftStep.stepIndex} 步）", style = MaterialTheme.typography.titleMedium) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (siblings.size > 2) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StepVersionPickerChip(
                            selectedId = leftStep.id,
                            siblings = siblings,
                            onPick = { picked ->
                                if (picked == rightStep.id) {
                                    rightId = leftStep.id
                                }
                                leftId = picked
                            },
                            modifier = Modifier.weight(1f)
                        )
                        StepVersionPickerChip(
                            selectedId = rightStep.id,
                            siblings = siblings,
                            onPick = { picked ->
                                if (picked == leftStep.id) {
                                    leftId = rightStep.id
                                }
                                rightId = picked
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    HorizontalDivider()
                }

                Row(modifier = Modifier.fillMaxSize()) {
                    CompareBranchColumn(
                        label = "版本 ${siblings.indexOfFirst { it.id == leftStep.id } + 1}",
                        step = leftStep,
                        finalPreview = leftChain.lastOrNull()?.outputText.orEmpty(),
                        onSwitch = { onSelectBranch(leftStep.id) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    VerticalDivider()
                    CompareBranchColumn(
                        label = "版本 ${siblings.indexOfFirst { it.id == rightStep.id } + 1}",
                        step = rightStep,
                        finalPreview = rightChain.lastOrNull()?.outputText.orEmpty(),
                        onSwitch = { onSelectBranch(rightStep.id) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
        }
    }
}

@Composable
private fun StepVersionPickerChip(
    selectedId: String,
    siblings: List<AgentStepEntity>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedIdx = siblings.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    val selectedStep = siblings[selectedIdx]

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { expanded = true },
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "版本 ${selectedIdx + 1} · ${SettingsManager.modelDisplayName(selectedStep.model)}",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            siblings.forEachIndexed { idx, s ->
                val activeTag = if (s.isActive) " ✓" else ""
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                "版本 ${idx + 1}/${siblings.size} · ${SettingsManager.modelDisplayName(s.model)}$activeTag",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (s.id == selectedId) FontWeight.Bold else FontWeight.Normal
                            )
                            Text(
                                s.outputText.replace('\n', ' ').take(24).ifBlank { "(空)" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onPick(s.id)
                    }
                )
            }
        }
    }
}

@Composable
private fun CompareBranchColumn(
    label: String,
    step: AgentStepEntity,
    finalPreview: String,
    onSwitch: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        // Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (step.isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                if (step.isActive) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                }
            }
            Text(
                SettingsManager.modelDisplayName(step.model),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        HorizontalDivider()

        // Scrollable formatted Markdown content
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MarkdownMessage(
                content = step.outputText.ifBlank { "(空)" }.toReadableAiText(),
                isStreaming = false
            )
            if (finalPreview.isNotBlank() && finalPreview != step.outputText) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Text(
                    "该版本最终回复：",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                MarkdownMessage(
                    content = finalPreview.toReadableAiText(),
                    isStreaming = false
                )
            }
        }

        // Pinned bottom action bar — ALWAYS visible
        HorizontalDivider()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            if (step.isActive) {
                OutlinedButton(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("当前主线版本", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Button(
                    onClick = onSwitch,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("采用此版本", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
