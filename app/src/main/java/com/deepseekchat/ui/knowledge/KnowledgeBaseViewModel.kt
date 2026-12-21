package com.deepseekchat.ui.knowledge

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deepseekchat.data.local.dao.KnowledgeBaseSummaryRow
import com.deepseekchat.data.local.entity.KbDocumentEntity
import com.deepseekchat.data.repository.KnowledgeRepository
import com.deepseekchat.util.SettingsManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class KnowledgeBaseUiState(
    val knowledgeBases: List<KnowledgeBaseSummaryRow> = emptyList(),
    val activeKbId: String? = null,
    val documents: List<KbDocumentEntity> = emptyList(),
    val hasSemanticKey: Boolean = false,
    val isBusy: Boolean = false,
    val busyStatus: String = "",
    val notice: String? = null
)

@HiltViewModel
class KnowledgeBaseViewModel @Inject constructor(
    private val knowledgeRepository: KnowledgeRepository,
    private val settingsManager: SettingsManager
) : ViewModel() {

    private val _state = MutableStateFlow(
        KnowledgeBaseUiState(hasSemanticKey = settingsManager.getSiliconFlowApiKey() != null)
    )
    val state: StateFlow<KnowledgeBaseUiState> = _state.asStateFlow()

    private var docsJob: Job? = null

    init {
        viewModelScope.launch {
            knowledgeRepository.observeKnowledgeBases().collect { list ->
                _state.update { current ->
                    val validActive = current.activeKbId?.takeIf { id -> list.any { it.id == id } }
                    current.copy(
                        knowledgeBases = list,
                        activeKbId = validActive,
                        hasSemanticKey = settingsManager.getSiliconFlowApiKey() != null
                    )
                }
            }
        }
    }

    fun openKnowledgeBase(kbId: String) {
        docsJob?.cancel()
        _state.update { it.copy(activeKbId = kbId, documents = emptyList()) }
        docsJob = viewModelScope.launch {
            knowledgeRepository.observeDocuments(kbId).collect { docs ->
                _state.update { it.copy(documents = docs) }
            }
        }
    }

    fun closeKnowledgeBaseDetail() {
        docsJob?.cancel()
        _state.update { it.copy(activeKbId = null, documents = emptyList()) }
    }

    fun createKnowledgeBase(name: String, description: String) {
        viewModelScope.launch {
            val kb = knowledgeRepository.createKnowledgeBase(name, description)
            val selected = settingsManager.getSelectedKbIds().toMutableSet()
            selected.add(kb.id)
            settingsManager.setSelectedKbIds(selected)
            _state.update { it.copy(notice = "已创建知识库「${kb.name}」") }
        }
    }

    fun renameKnowledgeBase(kbId: String, name: String, description: String) {
        viewModelScope.launch {
            knowledgeRepository.renameKnowledgeBase(kbId, name, description)
        }
    }

    fun deleteKnowledgeBase(kbId: String) {
        viewModelScope.launch {
            knowledgeRepository.deleteKnowledgeBase(kbId)
            if (_state.value.activeKbId == kbId) {
                closeKnowledgeBaseDetail()
            }
            _state.update { it.copy(notice = "知识库已删除") }
        }
    }

    fun ingestDocument(kbId: String, uri: Uri, mimeType: String) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyStatus = "准备读取文档...") }
            knowledgeRepository.ingestDocument(kbId, uri, mimeType) { status ->
                _state.update { it.copy(busyStatus = status) }
            }.onSuccess { outcome ->
                val msg = outcome.warning
                    ?: "已入库「${outcome.document.fileName}」（${outcome.document.chunkCount} 个片段）"
                _state.update { it.copy(isBusy = false, busyStatus = "", notice = msg) }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isBusy = false,
                        busyStatus = "",
                        notice = "入库失败：${err.message}"
                    )
                }
            }
        }
    }

    fun deleteDocument(docId: String) {
        viewModelScope.launch {
            knowledgeRepository.deleteDocument(docId)
            _state.update { it.copy(notice = "文档已从知识库移除") }
        }
    }

    fun backfillEmbeddings(kbId: String) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyStatus = "正在检查缺失向量的片段...") }
            knowledgeRepository.backfillEmbeddings(kbId) { status ->
                _state.update { it.copy(busyStatus = status) }
            }.onSuccess { count ->
                val msg = if (count == 0) "所有文档均已具备语义向量" else "已为 $count 个片段补算语义向量"
                _state.update { it.copy(isBusy = false, busyStatus = "", notice = msg) }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isBusy = false,
                        busyStatus = "",
                        notice = "补算失败：${err.message}"
                    )
                }
            }
        }
    }

    fun exportKnowledgeBase(kbId: String, uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyStatus = "正在导出知识库...") }
            knowledgeRepository.exportKnowledgeBase(kbId, uri)
                .onSuccess {
                    _state.update { it.copy(isBusy = false, busyStatus = "", notice = "知识库导出成功") }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(isBusy = false, busyStatus = "", notice = "导出失败：${err.message}")
                    }
                }
        }
    }

    fun importKnowledgeBase(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyStatus = "正在导入知识库...") }
            knowledgeRepository.importKnowledgeBase(uri)
                .onSuccess { kb ->
                    _state.update {
                        it.copy(isBusy = false, busyStatus = "", notice = "已导入知识库「${kb.name}」")
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(isBusy = false, busyStatus = "", notice = "导入失败：${err.message}")
                    }
                }
        }
    }

    fun clearNotice() {
        _state.update { it.copy(notice = null) }
    }
}
