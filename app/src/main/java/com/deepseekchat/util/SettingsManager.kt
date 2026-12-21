package com.deepseekchat.util

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs = context.getSharedPreferences("deepseek_prefs", Context.MODE_PRIVATE)

    private val _themeModeFlow = MutableStateFlow(getThemeMode())
    val themeModeFlow: StateFlow<String> = _themeModeFlow.asStateFlow()

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_THEME) _themeModeFlow.value = getThemeMode()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    fun getApiKey(): String? = prefs.getString(KEY_API_KEY, null)

    fun setApiKey(key: String) = prefs.edit().putString(KEY_API_KEY, key).apply()

    fun getSiliconFlowApiKey(): String? =
        prefs.getString(KEY_SILICONFLOW_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setSiliconFlowApiKey(key: String) =
        prefs.edit().putString(KEY_SILICONFLOW_API_KEY, key.trim()).apply()

    fun getModel(): String = normalizeModelId(prefs.getString(KEY_MODEL, DEFAULT_MODEL))

    fun setModel(model: String) = prefs.edit().putString(KEY_MODEL, normalizeModelId(model)).apply()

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

    fun isAutoMemoryExtractEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_MEMORY_EXTRACT, true)

    fun setAutoMemoryExtractEnabled(enabled: Boolean) =
        prefs.edit().putBoolean(KEY_AUTO_MEMORY_EXTRACT, enabled).apply()

    fun isRagEnabled(): Boolean = prefs.getBoolean(KEY_RAG_ENABLED, false)

    fun setRagEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_RAG_ENABLED, enabled).apply()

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
        private const val KEY_SILICONFLOW_API_KEY = "siliconflow_api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_REASONING = "reasoning_effort"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_AUTO_COMPRESS = "auto_compress"
        private const val KEY_COMPRESS_THRESHOLD = "compress_threshold"
        private const val KEY_AUTO_MEMORY_EXTRACT = "auto_memory_extract"
        private const val KEY_RAG_ENABLED = "rag_enabled"
        private const val KEY_SELECTED_KB_IDS = "selected_kb_ids"
        private const val KEY_CHARACTER_MEMORY_IDS = "character_memory_ids"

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
