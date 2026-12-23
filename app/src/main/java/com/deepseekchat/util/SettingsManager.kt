package com.deepseekchat.util

import android.content.Context
import android.content.SharedPreferences
import com.deepseekchat.data.remote.DeepSeekApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ApiProviderProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val cachedModels: List<String> = emptyList(),
    val selectedModel: String = ""
)

data class ConnectedModelOption(
    val providerId: String,
    val providerName: String,
    val modelId: String,
    val displayName: String
)

data class ResolvedProviderConfig(
    val providerId: String,
    val providerName: String,
    val baseUrl: String,
    val apiKey: String?,
    val modelId: String
)

@Singleton
class SettingsManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureKeyStore: SecureKeyStore
) {
    private val prefs = context.getSharedPreferences("deepseek_prefs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _themeModeFlow = MutableStateFlow(getThemeMode())
    val themeModeFlow: StateFlow<String> = _themeModeFlow.asStateFlow()

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_THEME) _themeModeFlow.value = getThemeMode()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    fun getApiKey(): String? = getProviderApiKey(getActiveProviderId())

    fun setApiKey(key: String) = setProviderApiKey(getActiveProviderId(), key)

    fun getProviderApiKey(providerId: String): String? =
        readSecret(providerSecretPrefKey(providerId))

    fun setProviderApiKey(providerId: String, key: String) =
        writeSecret(providerSecretPrefKey(providerId), key.trim())

    private fun providerSecretPrefKey(providerId: String): String =
        if (providerId == DEFAULT_PROVIDER_ID) KEY_API_KEY else "$KEY_PROVIDER_API_KEY_PREFIX$providerId"

    fun getProviderProfiles(): List<ApiProviderProfile> {
        val raw = prefs.getString(KEY_PROVIDER_PROFILES, null)
        if (!raw.isNullOrBlank()) {
            val decoded = runCatching { json.decodeFromString<List<ApiProviderProfile>>(raw) }
                .getOrNull()
                ?.filter { it.id.isNotBlank() && it.baseUrl.isNotBlank() }
            if (!decoded.isNullOrEmpty()) return decoded
        }
        // Auto-bootstrap from legacy single-provider settings without losing encrypted KEY_API_KEY
        val legacyUrl = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_BASE_URL
        val legacyModels = prefs.getString(KEY_CACHED_MODELS, null)
            ?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.toList()
            .orEmpty()
        val legacySelected = normalizeModelId(prefs.getString(KEY_MODEL, DEFAULT_MODEL))
        val bootstrapped = if (DeepSeekApi.isOfficialDeepSeekUrl(legacyUrl)) {
            listOf(
                ApiProviderProfile(
                    id = DEFAULT_PROVIDER_ID,
                    name = "DeepSeek 官方",
                    baseUrl = DEFAULT_BASE_URL,
                    cachedModels = legacyModels,
                    selectedModel = legacySelected
                )
            )
        } else {
            val customId = "legacy_custom"
            val existingKey = readSecret(KEY_API_KEY)
            if (!existingKey.isNullOrBlank()) {
                writeSecret(providerSecretPrefKey(customId), existingKey)
            }
            listOf(
                ApiProviderProfile(
                    id = DEFAULT_PROVIDER_ID,
                    name = "DeepSeek 官方",
                    baseUrl = DEFAULT_BASE_URL,
                    selectedModel = DEFAULT_MODEL
                ),
                ApiProviderProfile(
                    id = customId,
                    name = if (legacyUrl.contains("siliconflow", ignoreCase = true)) "硅基流动" else "自定义接口",
                    baseUrl = legacyUrl,
                    cachedModels = legacyModels,
                    selectedModel = legacySelected
                )
            ).also {
                prefs.edit().putString(KEY_ACTIVE_PROVIDER_ID, customId).apply()
            }
        }
        saveProviderProfiles(bootstrapped)
        return bootstrapped
    }

    private fun saveProviderProfiles(profiles: List<ApiProviderProfile>) {
        prefs.edit().putString(KEY_PROVIDER_PROFILES, json.encodeToString(profiles)).apply()
    }

    fun getActiveProviderId(): String {
        val profiles = getProviderProfiles()
        val stored = prefs.getString(KEY_ACTIVE_PROVIDER_ID, DEFAULT_PROVIDER_ID)
        return if (profiles.any { it.id == stored }) stored!! else profiles.first().id
    }

    fun getActiveProviderProfile(): ApiProviderProfile {
        val profiles = getProviderProfiles()
        val activeId = getActiveProviderId()
        return profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    }

    fun selectProvider(providerId: String) {
        val profiles = getProviderProfiles()
        val target = profiles.firstOrNull { it.id == providerId } ?: return
        val model = normalizeModelId(target.selectedModel.ifBlank {
            target.cachedModels.firstOrNull() ?: if (DeepSeekApi.isOfficialDeepSeekUrl(target.baseUrl)) DEFAULT_MODEL else ""
        })
        prefs.edit()
            .putString(KEY_ACTIVE_PROVIDER_ID, target.id)
            .putString(KEY_BASE_URL, target.baseUrl)
            .putString(KEY_MODEL, model)
            .putString(KEY_CACHED_MODELS, target.cachedModels.joinToString("\n"))
            .apply()
    }

    fun upsertProviderProfile(
        profile: ApiProviderProfile,
        apiKey: String?,
        setActive: Boolean = false
    ): ApiProviderProfile {
        val cleanedId = profile.id.ifBlank { "custom_${UUID.randomUUID().toString().take(8)}" }
        val cleanedUrl = profile.baseUrl.trim().ifEmpty { DEFAULT_BASE_URL }
        val cleanedName = profile.name.trim().ifEmpty {
            if (DeepSeekApi.isOfficialDeepSeekUrl(cleanedUrl)) "DeepSeek 官方" else "自定义中转站"
        }
        val cleaned = profile.copy(
            id = cleanedId,
            name = cleanedName,
            baseUrl = cleanedUrl,
            cachedModels = profile.cachedModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            selectedModel = profile.selectedModel.trim()
        )
        val current = getProviderProfiles().toMutableList()
        val existingIdx = current.indexOfFirst { it.id == cleanedId }
        if (existingIdx >= 0) {
            current[existingIdx] = cleaned
        } else {
            current.add(cleaned)
        }
        saveProviderProfiles(current)
        if (apiKey != null) {
            setProviderApiKey(cleanedId, apiKey)
        }
        if (setActive || getActiveProviderId() == cleanedId) {
            selectProvider(cleanedId)
        }
        return cleaned
    }

    fun deleteProviderProfile(providerId: String): Boolean {
        val current = getProviderProfiles()
        if (current.size <= 1) return false
        val remaining = current.filterNot { it.id == providerId }
        if (remaining.size == current.size) return false
        saveProviderProfiles(remaining)
        if (providerId != DEFAULT_PROVIDER_ID) {
            prefs.edit().remove(providerSecretPrefKey(providerId)).apply()
        }
        if (getActiveProviderId() == providerId) {
            selectProvider(remaining.first().id)
        }
        return true
    }

    fun getAllConnectedModelOptions(): List<ConnectedModelOption> {
        val profiles = getProviderProfiles()
        val activeId = getActiveProviderId()
        val result = mutableListOf<ConnectedModelOption>()
        val seen = mutableSetOf<String>()
        for (profile in profiles) {
            val key = getProviderApiKey(profile.id)
            if (key.isNullOrBlank() && profile.id != activeId) continue
            val ids = buildList {
                if (profile.cachedModels.isNotEmpty()) {
                    addAll(profile.cachedModels)
                } else if (DeepSeekApi.isOfficialDeepSeekUrl(profile.baseUrl)) {
                    add(MODEL_FLASH)
                    add(MODEL_PRO)
                }
                if (profile.selectedModel.isNotBlank()) add(profile.selectedModel)
            }.map { normalizeModelId(it) }.filter { it.isNotBlank() }.distinct()
            for (modelId in ids) {
                val dedupKey = "${profile.id}|$modelId"
                if (seen.add(dedupKey)) {
                    result.add(
                        ConnectedModelOption(
                            providerId = profile.id,
                            providerName = profile.name,
                            modelId = modelId,
                            displayName = modelDisplayName(modelId)
                        )
                    )
                }
            }
        }
        return result
    }

    fun resolveProviderConfig(providerId: String?, modelId: String): ResolvedProviderConfig {
        val profiles = getProviderProfiles()
        val target = if (!providerId.isNullOrBlank()) {
            profiles.firstOrNull { it.id == providerId }
        } else {
            null
        } ?: getActiveProviderProfile()
        val normModel = normalizeModelId(modelId.ifBlank { target.selectedModel.ifBlank { DEFAULT_MODEL } })
        return ResolvedProviderConfig(
            providerId = target.id,
            providerName = target.name,
            baseUrl = target.baseUrl,
            apiKey = getProviderApiKey(target.id),
            modelId = normModel
        )
    }

    fun getSiliconFlowApiKey(): String? = readSecret(KEY_SILICONFLOW_API_KEY)

    fun setSiliconFlowApiKey(key: String) = writeSecret(KEY_SILICONFLOW_API_KEY, key.trim())

    private fun readSecret(key: String): String? {
        val raw = prefs.getString(key, null)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!secureKeyStore.isEncrypted(raw)) {
            val encrypted = secureKeyStore.encrypt(raw)
            if (encrypted != raw) {
                prefs.edit().putString(key, encrypted).apply()
            }
            return raw
        }
        return secureKeyStore.decrypt(raw)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun writeSecret(key: String, value: String) {
        if (value.isEmpty()) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, secureKeyStore.encrypt(value)).apply()
        }
    }

    fun getBaseUrl(): String = getActiveProviderProfile().baseUrl

    fun setBaseUrl(url: String) {
        val cleaned = url.trim().ifEmpty { DEFAULT_BASE_URL }
        val active = getActiveProviderProfile()
        val updated = active.copy(baseUrl = cleaned)
        upsertProviderProfile(updated, apiKey = null, setActive = true)
    }

    fun getCachedModels(): List<String> = getActiveProviderProfile().cachedModels

    fun setCachedModels(models: List<String>) {
        val cleaned = models.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val active = getActiveProviderProfile()
        upsertProviderProfile(active.copy(cachedModels = cleaned), apiKey = null, setActive = true)
    }

    fun getTemperature(): Double? {
        val raw = prefs.getFloat(KEY_TEMPERATURE, UNSET_FLOAT)
        return if (raw < 0f) null else raw.toDouble().coerceIn(0.0, 2.0)
    }

    fun setTemperature(value: Double?) {
        val stored = value?.coerceIn(0.0, 2.0)?.toFloat() ?: UNSET_FLOAT
        prefs.edit().putFloat(KEY_TEMPERATURE, stored).apply()
    }

    fun getTopP(): Double? {
        val raw = prefs.getFloat(KEY_TOP_P, UNSET_FLOAT)
        return if (raw < 0f) null else raw.toDouble().coerceIn(0.05, 1.0)
    }

    fun setTopP(value: Double?) {
        val stored = value?.coerceIn(0.05, 1.0)?.toFloat() ?: UNSET_FLOAT
        prefs.edit().putFloat(KEY_TOP_P, stored).apply()
    }

    fun getMaxOutputTokens(): Int? {
        val raw = prefs.getInt(KEY_MAX_OUTPUT_TOKENS, 0)
        return if (raw <= 0) null else raw
    }

    fun setMaxOutputTokens(tokens: Int?) {
        prefs.edit().putInt(KEY_MAX_OUTPUT_TOKENS, tokens?.coerceAtLeast(0) ?: 0).apply()
    }

    fun getModel(): String {
        val active = getActiveProviderProfile()
        val raw = active.selectedModel.ifBlank { prefs.getString(KEY_MODEL, DEFAULT_MODEL).orEmpty() }
        return normalizeModelId(raw)
    }

    fun setModel(model: String) {
        val normalized = normalizeModelId(model)
        val active = getActiveProviderProfile()
        upsertProviderProfile(active.copy(selectedModel = normalized), apiKey = null, setActive = true)
    }

    fun getAuxiliaryModel(): String {
        return if (DeepSeekApi.isOfficialDeepSeekUrl(getBaseUrl())) {
            MODEL_FLASH
        } else {
            getModel()
        }
    }

    fun getAvailableModelOptions(): List<Pair<String, String>> {
        val cached = getCachedModels()
        val current = getModel()
        val baseIds = if (cached.isNotEmpty()) {
            cached
        } else if (DeepSeekApi.isOfficialDeepSeekUrl(getBaseUrl())) {
            listOf(MODEL_FLASH, MODEL_PRO)
        } else {
            listOf(current)
        }
        return (baseIds + current)
            .map { normalizeModelId(it) }
            .distinct()
            .map { id -> id to modelDisplayName(id) }
    }

    fun getReasoningEffort(): String? {
        val v = prefs.getString(KEY_REASONING, "off") ?: "off"
        return if (v == "off") null else v
    }

    fun setReasoningEffort(effort: String) = prefs.edit().putString(KEY_REASONING, effort).apply()

    fun getThemeMode(): String = prefs.getString(KEY_THEME, THEME_SYSTEM) ?: THEME_SYSTEM

    fun setThemeMode(mode: String) = prefs.edit().putString(KEY_THEME, mode).apply()

    fun isAutoCompressEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_COMPRESS, true)

    fun setAutoCompressEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_AUTO_COMPRESS, enabled).apply()

    fun getAutoCompressThreshold(): Int = prefs.getInt(KEY_COMPRESS_THRESHOLD, DEFAULT_THRESHOLD)

    fun setAutoCompressThreshold(tokens: Int) = prefs.edit().putInt(KEY_COMPRESS_THRESHOLD, tokens).apply()

    fun isRagStrictMode(): Boolean = prefs.getBoolean(KEY_RAG_STRICT_MODE, false)

    fun setRagStrictMode(enabled: Boolean) =
        prefs.edit().putBoolean(KEY_RAG_STRICT_MODE, enabled).apply()

    fun isAutoMemoryExtractEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_MEMORY_EXTRACT, true)

    fun setAutoMemoryExtractEnabled(enabled: Boolean) =
        prefs.edit().putBoolean(KEY_AUTO_MEMORY_EXTRACT, enabled).apply()

    fun isRagEnabled(): Boolean = prefs.getBoolean(KEY_RAG_ENABLED, false)

    fun setRagEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_RAG_ENABLED, enabled).apply()

    fun isAgentModeEnabled(): Boolean = prefs.getBoolean(KEY_AGENT_MODE_ENABLED, false)

    fun setAgentModeEnabled(enabled: Boolean) =
        prefs.edit().putBoolean(KEY_AGENT_MODE_ENABLED, enabled).apply()

    fun getAgentMaxSteps(): Int =
        prefs.getInt(KEY_AGENT_MAX_STEPS, DEFAULT_AGENT_MAX_STEPS).coerceIn(2, 10)

    fun setAgentMaxSteps(steps: Int) =
        prefs.edit().putInt(KEY_AGENT_MAX_STEPS, steps.coerceIn(2, 10)).apply()

    fun getWebSearchProvider(): String {
        val raw = prefs.getString(KEY_WEB_SEARCH_PROVIDER, SEARCH_PROVIDER_AUTO)
        return when (raw) {
            SEARCH_PROVIDER_AUTO,
            SEARCH_PROVIDER_TAVILY,
            SEARCH_PROVIDER_BOCHA,
            SEARCH_PROVIDER_SERPER -> raw
            else -> SEARCH_PROVIDER_AUTO
        }
    }

    fun setWebSearchProvider(provider: String) {
        val valid = when (provider) {
            SEARCH_PROVIDER_AUTO,
            SEARCH_PROVIDER_TAVILY,
            SEARCH_PROVIDER_BOCHA,
            SEARCH_PROVIDER_SERPER -> provider
            else -> SEARCH_PROVIDER_AUTO
        }
        prefs.edit().putString(KEY_WEB_SEARCH_PROVIDER, valid).apply()
    }

    fun getWebSearchApiKey(): String? = readSecret(KEY_WEB_SEARCH_API_KEY)

    fun setWebSearchApiKey(key: String) = writeSecret(KEY_WEB_SEARCH_API_KEY, key.trim())

    fun getSelectedKbIds(): Set<String> =
        prefs.getStringSet(KEY_SELECTED_KB_IDS, emptySet()).orEmpty().toSet()

    fun setSelectedKbIds(ids: Set<String>) =
        prefs.edit().putStringSet(KEY_SELECTED_KB_IDS, ids.toSet()).apply()

    fun isCharacterMemoryEnabled(conversationId: String): Boolean =
        conversationId in prefs.getStringSet(KEY_CHARACTER_MEMORY_IDS, emptySet()).orEmpty()

    fun setCharacterMemoryEnabled(conversationId: String, enabled: Boolean) {
        val current = prefs.getStringSet(KEY_CHARACTER_MEMORY_IDS, emptySet()).orEmpty().toMutableSet()
        if (enabled) current.add(conversationId) else current.remove(conversationId)
        prefs.edit().putStringSet(KEY_CHARACTER_MEMORY_IDS, current).apply()
    }

    fun getModelMaxTokens(model: String = getModel()): Int {
        return when (normalizeModelId(model)) {
            MODEL_FLASH -> 1_000_000
            MODEL_PRO -> 1_000_000
            else -> 1_000_000
        }
    }

    companion object {
        private const val KEY_API_KEY = "api_key"
        private const val KEY_PROVIDER_API_KEY_PREFIX = "provider_api_key_"
        private const val KEY_PROVIDER_PROFILES = "api_provider_profiles"
        private const val KEY_ACTIVE_PROVIDER_ID = "active_provider_id"
        const val DEFAULT_PROVIDER_ID = "deepseek_official"
        private const val KEY_SILICONFLOW_API_KEY = "siliconflow_api_key"
        private const val KEY_BASE_URL = "api_base_url"
        private const val KEY_CACHED_MODELS = "cached_models"
        private const val KEY_TEMPERATURE = "model_temperature"
        private const val KEY_TOP_P = "model_top_p"
        private const val KEY_MAX_OUTPUT_TOKENS = "model_max_output_tokens"
        private const val KEY_MODEL = "model"
        private const val KEY_REASONING = "reasoning_effort"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_AUTO_COMPRESS = "auto_compress"
        private const val KEY_COMPRESS_THRESHOLD = "compress_threshold"
        private const val KEY_AUTO_MEMORY_EXTRACT = "auto_memory_extract"
        private const val KEY_RAG_ENABLED = "rag_enabled"
        private const val KEY_RAG_STRICT_MODE = "rag_strict_mode"
        private const val KEY_AGENT_MODE_ENABLED = "agent_mode_enabled"
        private const val KEY_AGENT_MAX_STEPS = "agent_max_steps"
        const val DEFAULT_AGENT_MAX_STEPS = 6
        private const val KEY_WEB_SEARCH_PROVIDER = "web_search_provider"
        private const val KEY_WEB_SEARCH_API_KEY = "web_search_api_key"
        const val SEARCH_PROVIDER_AUTO = "auto"
        const val SEARCH_PROVIDER_TAVILY = "tavily"
        const val SEARCH_PROVIDER_BOCHA = "bocha"
        const val SEARCH_PROVIDER_SERPER = "serper"
        private const val KEY_SELECTED_KB_IDS = "selected_kb_ids"
        private const val KEY_CHARACTER_MEMORY_IDS = "character_memory_ids"

        const val DEFAULT_BASE_URL = "https://api.deepseek.com/v1"
        const val PRESET_SILICONFLOW_BASE_URL = "https://api.siliconflow.cn/v1"
        private const val UNSET_FLOAT = -1f

        const val MODEL_FLASH = "deepseek-flash"
        const val LEGACY_MODEL_FLASH = "deepseek-v4-flash"
        const val MODEL_PRO = "deepseek-v4-pro"
        const val DEFAULT_MODEL = MODEL_FLASH

        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val THEME_SYSTEM = "system"
        const val DEFAULT_THRESHOLD = 1_000

        fun normalizeModelId(raw: String?): String {
            return when (raw?.trim()) {
                null, "", LEGACY_MODEL_FLASH, MODEL_FLASH -> MODEL_FLASH
                else -> raw.trim()
            }
        }

        fun modelDisplayName(model: String?): String {
            return when (normalizeModelId(model)) {
                MODEL_FLASH -> "V4.1 Flash"
                MODEL_PRO -> "V4 Pro"
                else -> model.orEmpty()
            }
        }
    }
}
