package com.deepseekchat.ui.tree

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deepseekchat.ui.components.AgentStepInspectorSheet
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.normalizeForDisplay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationTreeScreen(
    conversationId: String,
    onBack: () -> Unit,
    onBranchActivated: (conversationId: String, targetMessageId: String) -> Unit,
    onEditAndBranch: (conversationId: String, targetUserMessageId: String, newContent: String) -> Unit = { _, _, _ -> },
    viewModel: ConversationTreeViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pruneTarget by remember { mutableStateOf<TreeNodeLayout?>(null) }

    BackHandler { onBack() }

    LaunchedEffect(conversationId) {
        viewModel.load(conversationId)
    }

    LaunchedEffect(state.notice) {
        val msg = state.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearNotice()
    }

    if (pruneTarget != null) {
        val target = pruneTarget!!
        AlertDialog(
            onDismissRequest = { pruneTarget = null },
            title = { Text("修剪分支") },
            text = {
                Text("确定要删除该节点及其后面的所有分支消息吗？该操作不可撤销。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pruneTarget = null
                        viewModel.pruneBranch(target.id)
                    }
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pruneTarget = null }) { Text("取消") }
            }
        )
    }

    if (state.editBranchState != null) {
        val editState = state.editBranchState!!
        var editText by remember(editState.targetUserNodeId, editState.isLoading) {
            mutableStateOf(editState.initialContent)
        }
        AlertDialog(
            onDismissRequest = { viewModel.closeEditBranch() },
            title = { Text("编辑消息并创建新分支") },
            text = {
                if (editState.isLoading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Text("正在加载原文...", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "保留原提问与原回复，修改或补充后将在此节点创建新分支并生成新回复。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = editText,
                            onValueChange = { editText = it },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !editState.isLoading && editText.isNotBlank(),
                    onClick = {
                        val targetId = editState.targetUserNodeId
                        val finalContent = editText
                        viewModel.closeEditBranch()
                        onEditAndBranch(conversationId, targetId, finalContent)
                    }
                ) {
                    Text("创建分支并回复")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.closeEditBranch() }) { Text("取消") }
            }
        )
    }

    if (state.compareState != null) {
        BranchCompareDialog(
            compareState = state.compareState!!,
            onDismiss = { viewModel.closeCompare() },
            onSwitchPair = { leftId, rightId ->
                viewModel.openCompare(leftId, rightId, state.compareState!!.candidateIds)
            },
            onActivateBranch = { nodeId ->
                viewModel.closeCompare()
                viewModel.activateNode(nodeId, stayInTree = true)
            },
            onPruneBranch = { nodeId ->
                viewModel.pruneBranch(nodeId)
            }
        )
    }

    state.inspectingAgentMessageId?.let { inspectingId ->
        val inspectedSteps = state.agentStepsByMessage[inspectingId].orEmpty()
        AgentStepInspectorSheet(
            steps = inspectedSteps,
            availableModels = viewModel.getConnectedModels(),
            currentDefaultModel = viewModel.getDefaultModel(),
            currentProviderId = viewModel.getActiveProviderId(),
            isRerunning = state.isRerunningAgentStep,
            rerunStatusText = state.agentRerunStatus,
            onDismiss = { viewModel.closeAgentInspector() },
            onSwitchBranch = { targetStepId ->
                viewModel.switchAgentStepBranch(inspectingId, targetStepId)
            },
            onRerun = { req ->
                viewModel.rerunAgentStep(inspectingId, req)
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "对话树图谱",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val graph = state.graph
                        Text(
                            "${state.conversationTitle} · ${graph.nodes.size} 节点 · ${graph.branchCount} 分支",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                state.isLoading -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
                state.graph.nodes.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Default.AccountTree,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(44.dp)
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "当前会话暂无消息节点",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                else -> {
                    TreeLegendBar(modifier = Modifier.fillMaxWidth())
                    HorizontalDivider()
                    TreeGraphCanvas(
                        graph = state.graph,
                        selectedNodeId = state.selectedNodeId,
                        onSelectNode = { viewModel.selectNode(it) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )

                    val selectedNode = state.graph.nodes.firstOrNull { it.id == state.selectedNodeId }
                    if (selectedNode != null) {
                        val canEditBranch = selectedNode.role == "user" ||
                            (selectedNode.parentId != null &&
                                state.graph.nodes.any { it.id == selectedNode.parentId && it.role == "user" })
                        HorizontalDivider()
                        SelectedNodeInspector(
                            node = selectedNode,
                            isWorking = state.isWorking,
                            canEditBranch = canEditBranch,
                            onEditBranch = { viewModel.openEditBranch(selectedNode.id) },
                            onActivate = {
                                if (selectedNode.isActive) {
                                    onBranchActivated(conversationId, selectedNode.id)
                                } else {
                                    viewModel.activateNode(selectedNode.id, stayInTree = true)
                                }
                            },
                            onCompare = { viewModel.openSiblingCompare(selectedNode.id) },
                            onOpenAgentSteps = if (selectedNode.role == "assistant" && selectedNode.agentStepCount > 0) {
                                { viewModel.openAgentInspector(selectedNode.id) }
                            } else null,
                            onPrune = { pruneTarget = selectedNode }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TreeLegendBar(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LegendDot(color = MaterialTheme.colorScheme.primary, label = "当前主线")
        LegendDot(color = MaterialTheme.colorScheme.outline, label = "历史分支")
        Text(
            "点击节点查看操作",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun LegendDot(color: androidx.compose.ui.graphics.Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TreeGraphCanvas(
    graph: ConversationTreeGraph,
    selectedNodeId: String?,
    onSelectNode: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val nodeWidth = 172.dp
    val nodeHeight = 76.dp
    val horizontalGap = 24.dp
    val verticalGap = 32.dp
    val padding = 20.dp

    val stepX = nodeWidth + horizontalGap
    val stepY = nodeHeight + verticalGap

    val canvasWidth = padding * 2 + stepX * (graph.maxLane + 1) - horizontalGap
    val canvasHeight = padding * 2 + stepY * (graph.maxDepth + 1) - verticalGap

    val nodeById = remember(graph.nodes) { graph.nodes.associateBy { it.id } }
    val density = LocalDensity.current
    val activeEdgeColor = MaterialTheme.colorScheme.primary
    val inactiveEdgeColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)

    Box(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .verticalScroll(rememberScrollState())
    ) {
        Box(
            modifier = Modifier
                .width(canvasWidth)
                .height(canvasHeight)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val padPx = with(density) { padding.toPx() }
                val nodeWPx = with(density) { nodeWidth.toPx() }
                val nodeHPx = with(density) { nodeHeight.toPx() }
                val stepXPx = with(density) { stepX.toPx() }
                val stepYPx = with(density) { stepY.toPx() }
                val activeStroke = with(density) { 2.5.dp.toPx() }
                val inactiveStroke = with(density) { 1.5.dp.toPx() }

                // Draw inactive edges first so active edges render cleanly on top
                val sortedEdges = graph.edges.sortedBy { it.isActive }
                sortedEdges.forEach { edge ->
                    val from = nodeById[edge.fromId] ?: return@forEach
                    val to = nodeById[edge.toId] ?: return@forEach
                    val start = Offset(
                        x = padPx + from.lane * stepXPx + nodeWPx / 2f,
                        y = padPx + from.depth * stepYPx + nodeHPx
                    )
                    val end = Offset(
                        x = padPx + to.lane * stepXPx + nodeWPx / 2f,
                        y = padPx + to.depth * stepYPx
                    )
                    val midY = (start.y + end.y) / 2f
                    val path = Path().apply {
                        moveTo(start.x, start.y)
                        cubicTo(start.x, midY, end.x, midY, end.x, end.y)
                    }
                    drawPath(
                        path = path,
                        color = if (edge.isActive) activeEdgeColor else inactiveEdgeColor,
                        style = Stroke(
                            width = if (edge.isActive) activeStroke else inactiveStroke,
                            cap = StrokeCap.Round
                        )
                    )
                }
            }

            graph.nodes.forEach { node ->
                val x = padding + stepX * node.lane
                val y = padding + stepY * node.depth
                TreeNodeCard(
                    node = node,
                    selected = node.id == selectedNodeId,
                    onClick = { onSelectNode(node.id) },
                    modifier = Modifier
                        .offset(x = x, y = y)
                        .width(nodeWidth)
                        .height(nodeHeight)
                )
            }
        }
    }
}

@Composable
private fun TreeNodeCard(
    node: TreeNodeLayout,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isUser = node.role == "user"
    val siblingIndex = node.siblingIds.indexOf(node.id).coerceAtLeast(0)
    val siblingTotal = node.siblingIds.size

    val containerColor = when {
        selected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
        node.isActive -> MaterialTheme.colorScheme.surface
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    }
    val borderColor = when {
        selected -> MaterialTheme.colorScheme.primary
        node.isActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(if (selected) 2.dp else 1.dp, borderColor),
        tonalElevation = if (node.isActive) 2.dp else 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (isUser) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Text(
                        text = if (isUser) "我" else "AI",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (isUser) MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
                if (siblingTotal > 1) {
                    Text(
                        text = "${siblingIndex + 1}/$siblingTotal",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                val modelLabel = if (!isUser && !node.model.isNullOrBlank()) {
                    SettingsManager.modelDisplayName(node.model)
                } else null
                if (!modelLabel.isNullOrBlank()) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!isUser && node.agentStepCount > 0) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (node.agentBranchCount > 1) "⚡${node.agentStepCount}步·${node.agentBranchCount}版" else "⚡${node.agentStepCount}步",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
                Spacer(Modifier.weight(1f))
                if (node.isActive) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }

            Text(
                text = node.preview.normalizeForDisplay().ifBlank { "(空消息)" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SelectedNodeInspector(
    node: TreeNodeLayout,
    isWorking: Boolean,
    canEditBranch: Boolean,
    onEditBranch: () -> Unit,
    onActivate: () -> Unit,
    onCompare: () -> Unit,
    onOpenAgentSteps: (() -> Unit)? = null,
    onPrune: () -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }
    val hasSiblings = node.siblingIds.size >= 2

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val modelSuffix = if (node.role == "assistant" && !node.model.isNullOrBlank()) {
                    " · ${SettingsManager.modelDisplayName(node.model)}"
                } else ""
                Text(
                    text = buildString {
                        append(if (node.role == "user") "用户消息" else "AI 回复")
                        append(modelSuffix)
                        append(" · ")
                        append(timeFormat.format(Date(node.timestamp)))
                        if (node.isActive) append(" · 当前主线")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (node.isActive) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = node.preview.normalizeForDisplay().ifBlank { "(空消息)" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (node.isActive) {
                    Button(
                        onClick = onEditBranch,
                        enabled = !isWorking && canEditBranch,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Edit, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (node.role == "user") "编辑分叉" else "改提问分叉",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }

                    OutlinedButton(
                        onClick = onActivate,
                        enabled = !isWorking,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.CheckCircle, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "定位到聊天",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }
                } else {
                    Button(
                        onClick = onActivate,
                        enabled = !isWorking,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.CheckCircle, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "切到此分支",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }

                    OutlinedButton(
                        onClick = onEditBranch,
                        enabled = !isWorking && canEditBranch,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Edit, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (node.role == "user") "编辑分叉" else "改提问分叉",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCompare,
                    enabled = !isWorking && hasSiblings,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.AutoMirrored.Filled.CompareArrows, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("A/B 对比", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }

                if (onOpenAgentSteps != null) {
                    OutlinedButton(
                        onClick = onOpenAgentSteps,
                        enabled = !isWorking,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                    ) {
                        Icon(
                            Icons.Default.Bolt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            "${node.agentStepCount}步",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                    }
                }

                OutlinedButton(
                    onClick = onPrune,
                    enabled = !isWorking,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f))
                ) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = "修剪分支",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
