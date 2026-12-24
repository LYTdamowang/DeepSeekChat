package com.deepseekchat.ui.tree

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deepseekchat.data.local.entity.AgentStepEntity
import com.deepseekchat.data.repository.AgentWorkflowRepository
import com.deepseekchat.data.repository.SessionRepository
import com.deepseekchat.ui.components.AgentRerunRequest
import com.deepseekchat.util.ConnectedModelOption
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.agent.AgentStepTreeHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CompareNodeDetail(
    val id: String,
    val role: String,
    val content: String,
    val reasoning: String?,
    val thinkingDurationMs: Long,
    val timestamp: Long,
    val isActive: Boolean,
    val versionLabel: String,
    val model: String? = null,
    val replyContent: String? = null,
    val replyModel: String? = null
)

data class TreeEditBranchState(
    val targetUserNodeId: String,
    val initialContent: String,
    val isLoading: Boolean = false
)

data class CompareCandidateInfo(
    val id: String,
    val label: String,
    val model: String?,
    val preview: String,
    val isActive: Boolean
)

data class BranchCompareState(
    val left: CompareNodeDetail,
    val right: CompareNodeDetail,
    val candidateIds: List<String> = emptyList(),
    val candidates: List<CompareCandidateInfo> = emptyList(),
    val isLoading: Boolean = false
)

data class ConversationTreeUiState(
    val conversationId: String? = null,
    val conversationTitle: String = "对话树图谱",
    val graph: ConversationTreeGraph = ConversationTreeGraph(emptyList(), emptyList(), 0, 0, 0),
    val selectedNodeId: String? = null,
    val isLoading: Boolean = true,
    val isWorking: Boolean = false,
    val notice: String? = null,
    val compareState: BranchCompareState? = null,
    val editBranchState: TreeEditBranchState? = null,
    val agentStepsByMessage: Map<String, List<AgentStepEntity>> = emptyMap(),
    val inspectingAgentMessageId: String? = null,
    val isRerunningAgentStep: Boolean = false,
    val agentRerunStatus: String? = null
)

@HiltViewModel
class ConversationTreeViewModel @Inject constructor(
    private val sessionRepository: SessionRepository,
    private val agentWorkflowRepository: AgentWorkflowRepository,
    private val settingsManager: SettingsManager
) : ViewModel() {

    private val _state = MutableStateFlow(ConversationTreeUiState())
    val state: StateFlow<ConversationTreeUiState> = _state.asStateFlow()

    private var observeJob: Job? = null

    fun load(conversationId: String) {
        if (_state.value.conversationId == conversationId && observeJob?.isActive == true) return
        observeJob?.cancel()
        _state.update {
            it.copy(
                conversationId = conversationId,
                isLoading = true,
                selectedNodeId = null,
                compareState = null,
                notice = null
            )
        }
        observeJob = viewModelScope.launch {
            val conv = sessionRepository.getConversation(conversationId)
            _state.update { it.copy(conversationTitle = conv?.title ?: "对话树图谱") }

            combine(
                sessionRepository.observeReachableRows(conversationId),
                agentWorkflowRepository.observeConversationSteps(conversationId)
            ) { rows, steps ->
                rows to steps.groupBy { it.messageId }
            }.collect { (rows, stepsByMessage) ->
                val activeIds = sessionRepository.getActivePathNodeIds(conversationId)
                val inputs = rows.map { row ->
                    val msgSteps = stepsByMessage[row.id].orEmpty()
                    val summary = AgentStepTreeHelper.summarize(msgSteps)
                    TreeNodeInput(
                        id = row.id,
                        parentId = row.parentId,
                        role = row.role,
                        preview = row.preview,
                        timestamp = row.timestamp,
                        isHidden = row.isHidden,
                        isArchived = row.isArchived,
                        branchIndex = row.branchIndex,
                        model = row.model,
                        agentStepCount = summary.activeStepCount,
                        agentBranchCount = summary.branchVersionCount.coerceAtLeast(1)
                    )
                }
                val graph = ConversationTreeBuilder.build(inputs, activeIds)
                val validIds = graph.nodes.map { it.id }.toSet()
                _state.update { current ->
                    val nextSelected = current.selectedNodeId?.takeIf { it in validIds }
                        ?: graph.nodes.lastOrNull { it.isActive }?.id
                        ?: graph.nodes.lastOrNull()?.id
                    current.copy(
                        graph = graph,
                        agentStepsByMessage = stepsByMessage,
                        selectedNodeId = nextSelected,
                        isLoading = false
                    )
                }
            }
        }
    }

    fun selectNode(nodeId: String) {
        _state.update { it.copy(selectedNodeId = nodeId) }
    }

    fun activateNode(
        nodeId: String,
        stayInTree: Boolean = true,
        onActivated: () -> Unit = {}
    ) {
        val conversationId = _state.value.conversationId ?: return
        viewModelScope.launch {
            _state.update { it.copy(isWorking = true) }
            val ok = sessionRepository.activatePathToMessage(conversationId, nodeId)
            if (ok) {
                val activeIds = sessionRepository.getActivePathNodeIds(conversationId)
                _state.update { current ->
                    val inputs = current.graph.nodes.map { layout ->
                        TreeNodeInput(
                            id = layout.id,
                            parentId = layout.parentId,
                            role = layout.role,
                            preview = layout.preview,
                            timestamp = layout.timestamp,
                            branchIndex = layout.siblingIds.indexOf(layout.id).coerceAtLeast(0),
                            model = layout.model,
                            agentStepCount = layout.agentStepCount,
                            agentBranchCount = layout.agentBranchCount
                        )
                    }
                    current.copy(
                        graph = ConversationTreeBuilder.build(inputs, activeIds),
                        selectedNodeId = nodeId,
                        isWorking = false,
                        notice = if (stayInTree) "已切换到该分支" else null
                    )
                }
                if (!stayInTree) onActivated()
            } else {
                _state.update {
                    it.copy(
                        isWorking = false,
                        notice = "无法切换到该节点，可能已被归档或删除"
                    )
                }
            }
        }
    }

    fun pruneBranch(nodeId: String) {
        val conversationId = _state.value.conversationId ?: return
        viewModelScope.launch {
            _state.update { it.copy(isWorking = true) }
            val result = sessionRepository.pruneBranch(conversationId, nodeId)
            result.onSuccess { count ->
                _state.update {
                    it.copy(
                        isWorking = false,
                        compareState = null,
                        notice = "已修剪 $count 个节点分支"
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        isWorking = false,
                        notice = error.message ?: "修剪分支失败"
                    )
                }
            }
        }
    }

    fun openSiblingCompare(nodeId: String) {
        val node = _state.value.graph.nodes.firstOrNull { it.id == nodeId } ?: return
        val siblings = node.siblingIds
        if (siblings.size < 2) {
            _state.update { it.copy(notice = "该节点目前只有 1 个版本，暂无可对比分支") }
            return
        }
        val idx = siblings.indexOf(nodeId).coerceAtLeast(0)
        val otherId = if (idx > 0) siblings[idx - 1] else siblings[idx + 1]
        openCompare(leftId = nodeId, rightId = otherId, candidateIds = siblings)
    }

    fun openCompare(
        leftId: String,
        rightId: String,
        candidateIds: List<String> = emptyList()
    ) {
        val conversationId = _state.value.conversationId ?: return
        val graph = _state.value.graph
        val leftLayout = graph.nodes.firstOrNull { it.id == leftId } ?: return
        val rightLayout = graph.nodes.firstOrNull { it.id == rightId } ?: return
        val candidates = if (candidateIds.isNotEmpty()) candidateIds else leftLayout.siblingIds
        val candidateInfos = candidates.mapIndexed { i, cid ->
            val l = graph.nodes.firstOrNull { it.id == cid }
            CompareCandidateInfo(
                id = cid,
                label = "分支 ${i + 1}/${candidates.size}",
                model = l?.model,
                preview = l?.preview?.replace('\n', ' ')?.take(20).orEmpty(),
                isActive = l?.isActive == true
            )
        }

        viewModelScope.launch {
            _state.update {
                it.copy(
                    compareState = BranchCompareState(
                        left = leftLayout.toPlaceholderDetail(),
                        right = rightLayout.toPlaceholderDetail(),
                        candidateIds = candidates,
                        candidates = candidateInfos,
                        isLoading = true
                    )
                )
            }
            val (leftDetail, rightDetail) = coroutineScope {
                val leftDeferred = async { loadNodeDetail(conversationId, leftLayout) }
                val rightDeferred = async { loadNodeDetail(conversationId, rightLayout) }
                leftDeferred.await() to rightDeferred.await()
            }
            _state.update {
                it.copy(
                    compareState = BranchCompareState(
                        left = leftDetail,
                        right = rightDetail,
                        candidateIds = candidates,
                        candidates = candidateInfos,
                        isLoading = false
                    )
                )
            }
        }
    }

    fun closeCompare() {
        _state.update { it.copy(compareState = null) }
    }

    fun openEditBranch(nodeId: String) {
        val conversationId = _state.value.conversationId ?: return
        val nodes = _state.value.graph.nodes
        val clicked = nodes.firstOrNull { it.id == nodeId } ?: return
        val targetUserNode = if (clicked.role == "user") {
            clicked
        } else {
            val parentId = clicked.parentId
            if (parentId == null) null else nodes.firstOrNull { it.id == parentId && it.role == "user" }
        }
        if (targetUserNode == null) {
            _state.update { it.copy(notice = "未找到对应的用户提问节点，无法二次编辑分叉") }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    editBranchState = TreeEditBranchState(
                        targetUserNodeId = targetUserNode.id,
                        initialContent = targetUserNode.preview,
                        isLoading = true
                    )
                )
            }
            val fullContent = sessionRepository.loadFullContent(conversationId, targetUserNode.id)
                ?: targetUserNode.preview
            _state.update { current ->
                if (current.editBranchState?.targetUserNodeId != targetUserNode.id) {
                    current
                } else {
                    current.copy(
                        editBranchState = TreeEditBranchState(
                            targetUserNodeId = targetUserNode.id,
                            initialContent = fullContent,
                            isLoading = false
                        )
                    )
                }
            }
        }
    }

    fun closeEditBranch() {
        _state.update { it.copy(editBranchState = null) }
    }

    fun clearNotice() {
        _state.update { it.copy(notice = null) }
    }

    fun openAgentInspector(messageId: String) {
        _state.update { it.copy(inspectingAgentMessageId = messageId) }
    }

    fun closeAgentInspector() {
        if (!_state.value.isRerunningAgentStep) {
            _state.update { it.copy(inspectingAgentMessageId = null, agentRerunStatus = null) }
        }
    }

    fun getAvailableModels(): List<Pair<String, String>> =
        settingsManager.getAvailableModelOptions()

    fun getConnectedModels(): List<ConnectedModelOption> =
        settingsManager.getAllConnectedModelOptions()

    fun getActiveProviderId(): String = settingsManager.getActiveProviderId()

    fun getDefaultModel(): String = settingsManager.getModel()

    fun switchAgentStepBranch(messageId: String, targetStepId: String) {
        val cid = _state.value.conversationId ?: return
        viewModelScope.launch {
            agentWorkflowRepository.switchActiveStepBranch(cid, messageId, targetStepId)
                .onSuccess {
                    _state.update { it.copy(notice = "已切换步骤分支并同步回答") }
                }
                .onFailure { err ->
                    _state.update { it.copy(notice = "切换分支失败：${err.message}") }
                }
        }
    }

    fun rerunAgentStep(messageId: String, request: AgentRerunRequest) {
        val cid = _state.value.conversationId ?: return
        if (_state.value.isRerunningAgentStep) return
        viewModelScope.launch {
            _state.update { it.copy(isRerunningAgentStep = true, agentRerunStatus = "正在准备从检查点回溯执行...") }
            val result = agentWorkflowRepository.rerunFromStep(
                conversationId = cid,
                messageId = messageId,
                targetStepId = request.targetStepId,
                modelOverride = request.modelOverride,
                providerIdOverride = request.providerIdOverride,
                correctionNote = request.correctionNote,
                editedOutput = request.editedOutput,
                updatedItems = request.updatedItems,
                resumeAfterTargetStep = request.resumeAfterTargetStep,
                onProgress = { progress ->
                    _state.update {
                        it.copy(
                            agentRerunStatus = progress.runningLabel
                                ?: "已完成 ${progress.completedSteps.size} 步，正在保存新分支..."
                        )
                    }
                }
            )
            result.onSuccess {
                _state.update {
                    it.copy(
                        isRerunningAgentStep = false,
                        agentRerunStatus = null,
                        notice = "已生成新的步骤分支并更新回答"
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isRerunningAgentStep = false,
                        agentRerunStatus = null,
                        notice = "重跑失败：${err.message}"
                    )
                }
            }
        }
    }

    private suspend fun loadNodeDetail(
        conversationId: String,
        layout: TreeNodeLayout
    ): CompareNodeDetail {
        val fullContent = sessionRepository.loadFullContent(conversationId, layout.id) ?: layout.preview
        val reasoningEntry = sessionRepository.loadReasoningEntry(conversationId, layout.id)
        var replyContent: String? = null
        var replyModel: String? = null
        if (layout.role == "user") {
            val childAi = _state.value.graph.nodes
                .filter { it.parentId == layout.id && it.role == "assistant" }
                .let { list -> list.firstOrNull { it.isActive } ?: list.firstOrNull() }
            if (childAi != null) {
                replyContent = sessionRepository.loadFullContent(conversationId, childAi.id) ?: childAi.preview
                replyModel = childAi.model
            }
        }
        val idx = layout.siblingIds.indexOf(layout.id).coerceAtLeast(0)
        val total = layout.siblingIds.size.coerceAtLeast(1)
        return CompareNodeDetail(
            id = layout.id,
            role = layout.role,
            content = fullContent,
            reasoning = reasoningEntry?.first,
            thinkingDurationMs = reasoningEntry?.second ?: 0L,
            timestamp = layout.timestamp,
            isActive = layout.isActive,
            versionLabel = "分支 ${idx + 1}/$total",
            model = layout.model,
            replyContent = replyContent,
            replyModel = replyModel
        )
    }

    private fun TreeNodeLayout.toPlaceholderDetail(): CompareNodeDetail {
        val idx = siblingIds.indexOf(id).coerceAtLeast(0)
        val total = siblingIds.size.coerceAtLeast(1)
        return CompareNodeDetail(
            id = id,
            role = role,
            content = preview,
            reasoning = null,
            thinkingDurationMs = 0L,
            timestamp = timestamp,
            isActive = isActive,
            versionLabel = "分支 ${idx + 1}/$total",
            model = model
        )
    }
}
