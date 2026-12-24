package com.deepseekchat.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deepseekchat.data.remote.DeepSeekApi
import com.deepseekchat.util.ApiProviderProfile
import com.deepseekchat.util.SettingsManager
import com.deepseekchat.util.agent.AgentToolContext
import com.deepseekchat.util.agent.WebSearchConfig
import com.deepseekchat.util.agent.WebSearchTool
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsState(
    val profiles: List<ApiProviderProfile> = emptyList(),
    val activeProviderId: String = SettingsManager.DEFAULT_PROVIDER_ID,
    val connectedModelCount: Int = 0,
    val apiKey: String = "",
    val siliconFlowApiKey: String = "",
    val baseUrl: String = SettingsManager.DEFAULT_BASE_URL,
    val cachedModels: List<String> = emptyList(),
    val availableModelOptions: List<Pair<String, String>> = emptyList(),
    val isFetchingModels: Boolean = false,
    val modelsFetchMessage: String? = null,
    val selectedModel: String = SettingsManager.DEFAULT_MODEL,
    val temperature: Double? = null,
    val topP: Double? = null,
    val maxOutputTokens: Int? = null,
    val reasoningEffort: String = "off",
    val themeMode: String = SettingsManager.THEME_SYSTEM,
    val autoCompress: Boolean = true,
    val compressThreshold: Int = SettingsManager.DEFAULT_THRESHOLD,
    val autoMemoryExtract: Boolean = true,
    val ragStrictMode: Boolean = false,
    val agentMaxSteps: Int = SettingsManager.DEFAULT_AGENT_MAX_STEPS,
    val webSearchProvider: String = SettingsManager.SEARCH_PROVIDER_AUTO,
    val webSearchApiKey: String = "",
    val isTestingWebSearch: Boolean = false,
    val webSearchTestMessage: String? = null,
    val webSearchTestSuccess: Boolean = false
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsManager: SettingsManager,
    private val api: DeepSeekApi
) : ViewModel() {

    private val _state = MutableStateFlow(
        SettingsState(
            profiles = settingsManager.getProviderProfiles(),
            activeProviderId = settingsManager.getActiveProviderId(),
            connectedModelCount = settingsManager.getAllConnectedModelOptions().size,
            apiKey = settingsManager.getApiKey() ?: "",
            siliconFlowApiKey = settingsManager.getSiliconFlowApiKey() ?: "",
            baseUrl = settingsManager.getBaseUrl(),
            cachedModels = settingsManager.getCachedModels(),
            availableModelOptions = settingsManager.getAvailableModelOptions(),
            selectedModel = settingsManager.getModel(),
            temperature = settingsManager.getTemperature(),
            topP = settingsManager.getTopP(),
            maxOutputTokens = settingsManager.getMaxOutputTokens(),
            reasoningEffort = settingsManager.getReasoningEffort() ?: "off",
            themeMode = settingsManager.getThemeMode(),
            autoCompress = settingsManager.isAutoCompressEnabled(),
            compressThreshold = settingsManager.getAutoCompressThreshold(),
            autoMemoryExtract = settingsManager.isAutoMemoryExtractEnabled(),
            ragStrictMode = settingsManager.isRagStrictMode(),
            agentMaxSteps = settingsManager.getAgentMaxSteps(),
            webSearchProvider = settingsManager.getWebSearchProvider(),
            webSearchApiKey = settingsManager.getWebSearchApiKey().orEmpty()
        )
    )
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    fun updateApiKey(key: String) {
        settingsManager.setApiKey(key)
        _state.update {
            it.copy(
                apiKey = key,
                connectedModelCount = settingsManager.getAllConnectedModelOptions().size
            )
        }
    }

    fun updateSiliconFlowApiKey(key: String) {
        settingsManager.setSiliconFlowApiKey(key)
        _state.update { it.copy(siliconFlowApiKey = key) }
    }

    fun updateBaseUrl(url: String) {
        settingsManager.setBaseUrl(url)
        _state.update {
            it.copy(
                profiles = settingsManager.getProviderProfiles(),
                baseUrl = url,
                availableModelOptions = settingsManager.getAvailableModelOptions(),
                connectedModelCount = settingsManager.getAllConnectedModelOptions().size,
                modelsFetchMessage = null
            )
        }
    }

    fun selectProvider(providerId: String) {
        settingsManager.selectProvider(providerId)
        refreshProviderState(message = "已切换当前对话通道")
    }

    fun saveProviderProfile(
        existingId: String?,
        name: String,
        baseUrl: String,
        apiKey: String,
        initialModel: String,
        setActive: Boolean = true
    ) {
        val existing = existingId?.let { id -> settingsManager.getProviderProfiles().firstOrNull { it.id == id } }
        val trimmedModel = initialModel.trim()
        val nextModels = buildList {
            existing?.cachedModels?.let { addAll(it) }
            if (trimmedModel.isNotBlank()) add(trimmedModel)
        }.distinct()
        val profile = ApiProviderProfile(
            id = existingId.orEmpty(),
            name = name.trim().ifBlank { "自定义中转站" },
            baseUrl = baseUrl.trim().ifBlank { SettingsManager.DEFAULT_BASE_URL },
            cachedModels = nextModels,
            selectedModel = trimmedModel.ifBlank { existing?.selectedModel.orEmpty() }
        )
        val keyToSave = if (apiKey.isBlank() && existing != null) null else apiKey
        settingsManager.upsertProviderProfile(profile, apiKey = keyToSave, setActive = setActive)
        refreshProviderState(
            message = if (existing == null) "已添加服务商「${profile.name}」" else "已更新服务商「${profile.name}」"
        )
    }

    fun deleteProviderProfile(providerId: String) {
        val ok = settingsManager.deleteProviderProfile(providerId)
        if (ok) {
            refreshProviderState(message = "已删除服务商档案")
        }
    }

    fun getProviderApiKey(providerId: String): String =
        settingsManager.getProviderApiKey(providerId).orEmpty()

    private fun refreshProviderState(message: String? = null) {
        val active = settingsManager.getActiveProviderProfile()
        _state.update {
            it.copy(
                profiles = settingsManager.getProviderProfiles(),
                activeProviderId = active.id,
                baseUrl = active.baseUrl,
                apiKey = settingsManager.getProviderApiKey(active.id).orEmpty(),
                cachedModels = active.cachedModels,
                selectedModel = settingsManager.getModel(),
                availableModelOptions = settingsManager.getAvailableModelOptions(),
                connectedModelCount = settingsManager.getAllConnectedModelOptions().size,
                modelsFetchMessage = message
            )
        }
    }

    fun fetchModels() {
        val currentUrl = _state.value.baseUrl.trim().ifEmpty { SettingsManager.DEFAULT_BASE_URL }
        val currentKey = _state.value.apiKey.trim()
        if (_state.value.isFetchingModels) return
        _state.update { it.copy(isFetchingModels = true, modelsFetchMessage = "正在拉取模型列表...") }
        viewModelScope.launch {
            api.fetchModels(apiKey = currentKey, baseUrl = currentUrl)
                .onSuccess { models ->
                    if (models.isEmpty()) {
                        _state.update {
                            it.copy(
                                isFetchingModels = false,
                                modelsFetchMessage = "接口未返回可用模型，可手动输入模型 ID"
                            )
                        }
                    } else {
                        settingsManager.setCachedModels(models)
                        val selected = if (itMatchesCurrent(models, _state.value.selectedModel)) {
                            _state.value.selectedModel
                        } else {
                            models.first().also { m -> settingsManager.setModel(m) }
                        }
                        _state.update {
                            it.copy(
                                profiles = settingsManager.getProviderProfiles(),
                                cachedModels = models,
                                selectedModel = selected,
                                availableModelOptions = settingsManager.getAvailableModelOptions(),
                                connectedModelCount = settingsManager.getAllConnectedModelOptions().size,
                                isFetchingModels = false,
                                modelsFetchMessage = "已识别 ${models.size} 个可用模型"
                            )
                        }
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            isFetchingModels = false,
                            modelsFetchMessage = "拉取失败：${err.message ?: "未知错误"}"
                        )
                    }
                }
        }
    }

    private fun itMatchesCurrent(models: List<String>, current: String): Boolean =
        models.any { it.equals(current, ignoreCase = true) }

    fun updateModel(model: String) {
        val normalized = SettingsManager.normalizeModelId(model)
        settingsManager.setModel(normalized)
        _state.update {
            it.copy(
                profiles = settingsManager.getProviderProfiles(),
                selectedModel = normalized,
                availableModelOptions = settingsManager.getAvailableModelOptions(),
                connectedModelCount = settingsManager.getAllConnectedModelOptions().size
            )
        }
    }

    fun updateTemperature(value: Double?) {
        settingsManager.setTemperature(value)
        _state.update { it.copy(temperature = settingsManager.getTemperature()) }
    }

    fun updateTopP(value: Double?) {
        settingsManager.setTopP(value)
        _state.update { it.copy(topP = settingsManager.getTopP()) }
    }

    fun updateMaxOutputTokens(tokens: Int?) {
        settingsManager.setMaxOutputTokens(tokens)
        _state.update { it.copy(maxOutputTokens = settingsManager.getMaxOutputTokens()) }
    }

    fun updateReasoningEffort(effort: String) {
        settingsManager.setReasoningEffort(effort)
        _state.update { it.copy(reasoningEffort = effort) }
    }

    fun updateThemeMode(mode: String) {
        settingsManager.setThemeMode(mode)
        _state.update { it.copy(themeMode = mode) }
    }

    fun updateAutoCompress(enabled: Boolean) {
        settingsManager.setAutoCompressEnabled(enabled)
        _state.update { it.copy(autoCompress = enabled) }
    }

    fun updateCompressThreshold(threshold: Int) {
        settingsManager.setAutoCompressThreshold(threshold)
        _state.update { it.copy(compressThreshold = threshold) }
    }

    fun updateAutoMemoryExtract(enabled: Boolean) {
        settingsManager.setAutoMemoryExtractEnabled(enabled)
        _state.update { it.copy(autoMemoryExtract = enabled) }
    }

    fun updateRagStrictMode(enabled: Boolean) {
        settingsManager.setRagStrictMode(enabled)
        _state.update { it.copy(ragStrictMode = enabled) }
    }

    fun updateAgentMaxSteps(steps: Int) {
        val clamped = steps.coerceIn(2, 10)
        settingsManager.setAgentMaxSteps(clamped)
        _state.update { it.copy(agentMaxSteps = clamped) }
    }

    fun updateWebSearchProvider(provider: String) {
        settingsManager.setWebSearchProvider(provider)
        _state.update {
            it.copy(
                webSearchProvider = settingsManager.getWebSearchProvider(),
                webSearchTestMessage = null,
                webSearchTestSuccess = false
            )
        }
    }

    fun updateWebSearchApiKey(key: String) {
        settingsManager.setWebSearchApiKey(key)
        _state.update {
            it.copy(
                webSearchApiKey = key,
                webSearchTestMessage = null,
                webSearchTestSuccess = false
            )
        }
    }

    fun testWebSearch() {
        if (_state.value.isTestingWebSearch) return
        _state.update {
            it.copy(
                isTestingWebSearch = true,
                webSearchTestMessage = "正在测试联网搜索...",
                webSearchTestSuccess = false
            )
        }
        viewModelScope.launch {
            val tool = WebSearchTool(
                configProvider = {
                    WebSearchConfig(
                        provider = settingsManager.getWebSearchProvider(),
                        apiKey = settingsManager.getWebSearchApiKey().orEmpty()
                    )
                }
            )
            val result = runCatching {
                tool.execute(
                    argsJson = """{"query":"DeepSeek"}""",
                    context = AgentToolContext(
                        conversationId = "settings_test",
                        selectedKbIds = emptyList(),
                        isCharacterConversation = false
                    )
                )
            }.getOrElse { err ->
                _state.update {
                    it.copy(
                        isTestingWebSearch = false,
                        webSearchTestMessage = "测试异常：${err.message ?: "未知错误"}",
                        webSearchTestSuccess = false
                    )
                }
                return@launch
            }
            _state.update {
                it.copy(
                    isTestingWebSearch = false,
                    webSearchTestMessage = if (!result.isError) result.summaryTitle else result.outputText,
                    webSearchTestSuccess = !result.isError
                )
            }
        }
    }

    fun getSettingsManager(): SettingsManager = settingsManager
}
