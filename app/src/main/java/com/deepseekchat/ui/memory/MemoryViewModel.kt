package com.deepseekchat.ui.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deepseekchat.data.local.entity.MemoryCardEntity
import com.deepseekchat.data.repository.MemoryRepository
import com.deepseekchat.util.SettingsManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MemoryUiState(
    val cards: List<MemoryCardEntity> = emptyList(),
    val autoExtractEnabled: Boolean = true,
    val notice: String? = null
)

@HiltViewModel
class MemoryViewModel @Inject constructor(
    private val memoryRepository: MemoryRepository,
    private val settingsManager: SettingsManager
) : ViewModel() {

    private val _state = MutableStateFlow(
        MemoryUiState(autoExtractEnabled = settingsManager.isAutoMemoryExtractEnabled())
    )
    val state: StateFlow<MemoryUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            memoryRepository.observeAllMemories().collect { list ->
                _state.update { it.copy(cards = list) }
            }
        }
    }

    fun toggleAutoExtract(enabled: Boolean) {
        settingsManager.setAutoMemoryExtractEnabled(enabled)
        _state.update { it.copy(autoExtractEnabled = enabled) }
    }

    fun saveMemory(category: String, content: String, existingId: String? = null) {
        viewModelScope.launch {
            memoryRepository.addOrUpdateMemory(category, content, existingId = existingId)
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        viewModelScope.launch {
            memoryRepository.setEnabled(id, enabled)
        }
    }

    fun deleteMemory(id: String) {
        viewModelScope.launch {
            memoryRepository.deleteMemory(id)
        }
    }

    fun clearNotice() {
        _state.update { it.copy(notice = null) }
    }
}
