package com.deepseekchat.ui.tree

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.deepseekchat.ui.components.MarkdownMessage
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.toReadableAiText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BranchCompareDialog(
    compareState: BranchCompareState,
    onDismiss: () -> Unit,
    onSwitchPair: (leftId: String, rightId: String) -> Unit,
    onActivateBranch: (nodeId: String) -> Unit,
    onPruneBranch: (nodeId: String) -> Unit
) {
    var pruneConfirmTarget by remember { mutableStateOf<CompareNodeDetail?>(null) }

    if (pruneConfirmTarget != null) {
        val target = pruneConfirmTarget!!
        AlertDialog(
            onDismissRequest = { pruneConfirmTarget = null },
            title = { Text("修剪分支") },
            text = { Text("确定要删除「${target.versionLabel}」及其后续所有子节点吗？该操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pruneConfirmTarget = null
                        onPruneBranch(target.id)
                    }
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pruneConfirmTarget = null }) { Text("取消") }
            }
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("双分支 A/B 对比", style = MaterialTheme.typography.titleMedium) },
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
                if (compareState.candidateIds.size > 2) {
                    CompareSelectorBar(
                        compareState = compareState,
                        onSwitchPair = onSwitchPair
                    )
                    HorizontalDivider()
                }

                if (compareState.isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    Row(modifier = Modifier.fillMaxSize()) {
                        CompareColumn(
                            label = "A",
                            node = compareState.left,
                            onActivate = { onActivateBranch(compareState.left.id) },
                            onPrune = { pruneConfirmTarget = compareState.left },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                        VerticalDivider()
                        CompareColumn(
                            label = "B",
                            node = compareState.right,
                            onActivate = { onActivateBranch(compareState.right.id) },
                            onPrune = { pruneConfirmTarget = compareState.right },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompareSelectorBar(
    compareState: BranchCompareState,
    onSwitchPair: (leftId: String, rightId: String) -> Unit
) {
    val candidates = compareState.candidateIds
    val candidateInfos = compareState.candidates
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        VersionPickerChip(
            prefix = "A",
            selectedId = compareState.left.id,
            candidateIds = candidates,
            candidateInfos = candidateInfos,
            onPick = { picked ->
                val right = if (picked == compareState.right.id) compareState.left.id else compareState.right.id
                onSwitchPair(picked, right)
            },
            modifier = Modifier.weight(1f)
        )
        VersionPickerChip(
            prefix = "B",
            selectedId = compareState.right.id,
            candidateIds = candidates,
            candidateInfos = candidateInfos,
            onPick = { picked ->
                val left = if (picked == compareState.left.id) compareState.right.id else compareState.left.id
                onSwitchPair(left, picked)
            },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun VersionPickerChip(
    prefix: String,
    selectedId: String,
    candidateIds: List<String>,
    candidateInfos: List<CompareCandidateInfo>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedIndex = candidateIds.indexOf(selectedId).coerceAtLeast(0)
    val selectedInfo = candidateInfos.firstOrNull { it.id == selectedId }
    val selectedModelTag = selectedInfo?.model?.takeIf { it.isNotBlank() }?.let { " · ${SettingsManager.modelDisplayName(it)}" }.orEmpty()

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
                    "$prefix: 分支 ${selectedIndex + 1}/${candidateIds.size}$selectedModelTag",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            candidateIds.forEachIndexed { index, id ->
                val info = candidateInfos.firstOrNull { it.id == id }
                val modelTag = info?.model?.takeIf { it.isNotBlank() }?.let { " · ${SettingsManager.modelDisplayName(it)}" }.orEmpty()
                val activeTag = if (info?.isActive == true) " ✓" else ""
                val preview = info?.preview?.takeIf { it.isNotBlank() }
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                "分支 ${index + 1}/${candidateIds.size}$modelTag$activeTag",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (id == selectedId) FontWeight.Bold else FontWeight.Normal
                            )
                            if (preview != null) {
                                Text(
                                    preview,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onPick(id)
                    }
                )
            }
        }
    }
}

@Composable
private fun CompareColumn(
    label: String,
    node: CompareNodeDetail,
    onActivate: () -> Unit,
    onPrune: () -> Unit,
    modifier: Modifier = Modifier
) {
    val timeFormat = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }
    var reasoningExpanded by remember(node.id) { mutableStateOf(false) }

    Column(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (node.isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                )
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (node.isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (node.isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    node.versionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                buildString {
                    append(if (node.role == "user") "用户" else "AI")
                    if (node.role == "assistant" && !node.model.isNullOrBlank()) {
                        append(" (${SettingsManager.modelDisplayName(node.model)})")
                    }
                    append(" · ")
                    append(timeFormat.format(Date(node.timestamp)))
                    if (node.isActive) append(" · 当前主线")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        HorizontalDivider()

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(10.dp)
        ) {
            if (!node.reasoning.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { reasoningExpanded = !reasoningExpanded },
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "思考过程 (${"%.1f".format(node.thinkingDurationMs / 1000f)}s)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                if (reasoningExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        if (reasoningExpanded) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = node.reasoning.toReadableAiText(),
                                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (node.role == "user") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(
                            "用户提问",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = node.content,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (!node.replyContent.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    val replyLabel = if (!node.replyModel.isNullOrBlank()) {
                        "对应 AI 回复 · ${SettingsManager.modelDisplayName(node.replyModel)}"
                    } else {
                        "对应 AI 回复"
                    }
                    Text(
                        replyLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    MarkdownMessage(
                        content = node.replyContent.toReadableAiText(),
                        isStreaming = false,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                MarkdownMessage(
                    content = node.content.toReadableAiText(),
                    isStreaming = false,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!node.isActive) {
                Button(
                    onClick = onActivate,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CheckCircle, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("切到此分支", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            } else {
                OutlinedButton(
                    onClick = onActivate,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("回到此节点", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
            IconButton(onClick = onPrune) {
                Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = "修剪此分支",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
