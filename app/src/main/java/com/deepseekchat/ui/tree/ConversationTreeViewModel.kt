package com.deepseekchat.ui.tree

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deepseekchat.data.repository.SessionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val model: String? = null
)

data class BranchCompareState(
    val left: CompareNodeDetail,
    val right: CompareNodeDetail,
    val candidateIds: List<String> = emptyList(),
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
    val compareState: BranchCompareState? = null
)

@HiltViewModel
class ConversationTreeViewModel @Inject constructor(
    private val sessionRepository: SessionRepository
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

            sessionRepository.observeReachableRows(conversationId).collect { rows ->
                val activeIds = sessionRepository.getActivePathNodeIds(conversationId)
                val inputs = rows.map { row ->
                    TreeNodeInput(
                        id = row.id,
                        parentId = row.parentId,
                        role = row.role,
                        preview = row.preview,
                        timestamp = row.timestamp,
                        isHidden = row.isHidden,
                        isArchived = row.isArchived,
                        branchIndex = row.branchIndex,
                        model = row.model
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

    fun activateNode(nodeId: String, onActivated: () -> Unit) {
        val conversationId = _state.value.conversationId ?: return
        viewModelScope.launch {
            _state.update { it.copy(isWorking = true) }
            val ok = sessionRepository.activatePathToMessage(conversationId, nodeId)
            _state.update {
                it.copy(
                    isWorking = false,
                    notice = if (ok) null else "无法切换到该节点，可能已被归档或删除"
                )
            }
            if (ok) onActivated()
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
        val otherId = siblings.firstOrNull { it != nodeId } ?: return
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

        viewModelScope.launch {
            _state.update {
                it.copy(
                    compareState = BranchCompareState(
                        left = leftLayout.toPlaceholderDetail(),
                        right = rightLayout.toPlaceholderDetail(),
                        candidateIds = candidates,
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
                        isLoading = false
                    )
                )
            }
        }
    }

    fun closeCompare() {
        _state.update { it.copy(compareState = null) }
    }

    fun clearNotice() {
        _state.update { it.copy(notice = null) }
    }

    private suspend fun loadNodeDetail(
        conversationId: String,
        layout: TreeNodeLayout
    ): CompareNodeDetail {
        val fullContent = sessionRepository.loadFullContent(conversationId, layout.id) ?: layout.preview
        val reasoningEntry = sessionRepository.loadReasoningEntry(conversationId, layout.id)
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
            model = layout.model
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
