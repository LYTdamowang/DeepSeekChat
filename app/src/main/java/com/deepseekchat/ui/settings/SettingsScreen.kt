package com.deepseekchat.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deepseekchat.util.ApiProviderProfile
import com.deepseekchat.util.SettingsManager
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    showBack: Boolean = true,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showAdvancedParams by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<ApiProviderProfile?>(null) }
    var showAddProfileDialog by remember { mutableStateOf(false) }
    var deleteConfirmProfile by remember { mutableStateOf<ApiProviderProfile?>(null) }

    androidx.activity.compose.BackHandler { onBack() }

    if (showAddProfileDialog || editingProfile != null) {
        ProviderProfileDialog(
            existing = editingProfile,
            existingApiKey = editingProfile?.let { viewModel.getProviderApiKey(it.id) }.orEmpty(),
            onDismiss = {
                showAddProfileDialog = false
                editingProfile = null
            },
            onSave = { name, url, key, modelId ->
                val existingId = editingProfile?.id
                showAddProfileDialog = false
                editingProfile = null
                viewModel.saveProviderProfile(
                    existingId = existingId,
                    name = name,
                    baseUrl = url,
                    apiKey = key,
                    initialModel = modelId,
                    setActive = existingId == null || existingId == state.activeProviderId
                )
            }
        )
    }

    deleteConfirmProfile?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteConfirmProfile = null },
            title = { Text("删除服务商档案") },
            text = { Text("确定要删除「${target.name}」及其保存的加密 API 密钥吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmProfile = null
                        viewModel.deleteProviderProfile(target.id)
                    }
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmProfile = null }) { Text("取消") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    if (showBack) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // Multi-Provider API Profiles
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "API 服务商档案",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { showAddProfileDialog = true }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("添加中转站")
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "可同时保存多套服务商/中转站（彼此独立加密存储，互不覆盖）；多步工作流「换模型重跑」支持跨平台选模型。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.profiles.forEach { profile ->
                            val isSelected = profile.id == state.activeProviderId
                            val hasKey = viewModel.getProviderApiKey(profile.id).isNotBlank()
                            val modelCount = if (profile.cachedModels.isNotEmpty()) {
                                profile.cachedModels.size
                            } else if (profile.baseUrl.contains("api.deepseek.com", ignoreCase = true)) 2 else if (profile.selectedModel.isNotBlank()) 1 else 0
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { viewModel.selectProvider(profile.id) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                else MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = { viewModel.selectProvider(profile.id) }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = profile.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = profile.baseUrl,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${if (hasKey) "已配置密钥" else "未填密钥"} · $modelCount 个模型",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (hasKey) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.error
                                        )
                                    }
                                    IconButton(
                                        onClick = { editingProfile = profile },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "编辑", modifier = Modifier.size(17.dp))
                                    }
                                    if (state.profiles.size > 1) {
                                        IconButton(
                                            onClick = { deleteConfirmProfile = profile },
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.DeleteOutline,
                                                contentDescription = "删除",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Text(
                        "当前激活通道快捷编辑",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = state.baseUrl,
                        onValueChange = { viewModel.updateBaseUrl(it) },
                        label = { Text("接口地址 (Base URL)") },
                        placeholder = { Text(SettingsManager.DEFAULT_BASE_URL) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = state.apiKey,
                        onValueChange = { viewModel.updateApiKey(it) },
                        label = { Text("API 密钥") },
                        placeholder = { Text("sk-...") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "已通过 Android Keystore（AES-256-GCM）加密存储于本机（已接入 ${state.connectedModelCount} 个可选模型）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Model & Sampling Parameters
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "模型与参数",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = { viewModel.fetchModels() },
                            enabled = !state.isFetchingModels
                        ) {
                            if (state.isFetchingModels) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Text("拉取模型")
                        }
                    }
                    if (!state.modelsFetchMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            state.modelsFetchMessage!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val modelOptions = state.availableModelOptions.ifEmpty {
                        listOf(
                            SettingsManager.MODEL_FLASH to "V4.1 Flash",
                            SettingsManager.MODEL_PRO to "V4 Pro"
                        )
                    }
                    ModelSelectorRow(
                        currentValue = state.selectedModel,
                        options = modelOptions,
                        onSelect = { viewModel.updateModel(it) }
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.selectedModel,
                        onValueChange = { if (it.isNotBlank()) viewModel.updateModel(it) },
                        label = { Text("自定义模型 ID（可手动填写）") },
                        placeholder = { Text("deepseek-flash / gpt-4o / qwen2.5:7b") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showAdvancedParams = !showAdvancedParams }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "高级采样参数（Temperature / Top-P / 最大输出）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            if (showAdvancedParams) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (showAdvancedParams) {
                        Spacer(Modifier.height(6.dp))
                        val tempText = state.temperature?.let {
                            String.format(Locale.US, "%.2f", it)
                        } ?: "默认"
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Temperature：$tempText", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            if (state.temperature != null) {
                                TextButton(onClick = { viewModel.updateTemperature(null) }) { Text("重置默认") }
                            }
                        }
                        Slider(
                            value = (state.temperature ?: 0.7).toFloat(),
                            onValueChange = { v ->
                                val rounded = (v * 20).roundToInt() / 20.0
                                viewModel.updateTemperature(rounded)
                            },
                            valueRange = 0f..2f
                        )

                        val topPText = state.topP?.let {
                            String.format(Locale.US, "%.2f", it)
                        } ?: "默认"
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Top-P：$topPText", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            if (state.topP != null) {
                                TextButton(onClick = { viewModel.updateTopP(null) }) { Text("重置默认") }
                            }
                        }
                        Slider(
                            value = (state.topP ?: 0.95).toFloat(),
                            onValueChange = { v ->
                                val rounded = (v * 20).roundToInt() / 20.0
                                viewModel.updateTopP(rounded)
                            },
                            valueRange = 0.05f..1f
                        )

                        Spacer(Modifier.height(6.dp))
                        val maxOutOptions = listOf(
                            "0" to "不限制（默认）",
                            "2048" to "2K tokens",
                            "4096" to "4K tokens",
                            "8192" to "8K tokens",
                            "16384" to "16K tokens",
                            "32768" to "32K tokens"
                        )
                        DropdownSetting(
                            label = "最大输出 Token",
                            currentValue = (state.maxOutputTokens ?: 0).toString(),
                            options = maxOutOptions,
                            onSelect = { raw ->
                                val parsed = raw.toIntOrNull() ?: 0
                                viewModel.updateMaxOutputTokens(if (parsed <= 0) null else parsed)
                            }
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "注：DeepSeek 官方开启深度思考模式时会自动忽略 Temperature / Top-P。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Context & Memory
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("上下文与记忆", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    SwitchSetting(
                        label = "自动压缩",
                        description = "接近模型上下文上限时自动压缩旧消息。压缩失败时会保留原消息，并提示手动压缩。",
                        checked = state.autoCompress,
                        onCheckedChange = { viewModel.updateAutoCompress(it) }
                    )
                    Spacer(Modifier.height(8.dp))
                    SwitchSetting(
                        label = "自动提炼长期记忆",
                        description = "每轮普通对话后自动识别个人偏好与背景存入跨会话记忆卡片（角色模式默认隔离）。",
                        checked = state.autoMemoryExtract,
                        onCheckedChange = { viewModel.updateAutoMemoryExtract(it) }
                    )
                    Spacer(Modifier.height(8.dp))
                    SwitchSetting(
                        label = "知识库严格模式",
                        description = "开启后，若当前知识库未命中相关片段则直接提示无依据，避免模型编造。",
                        checked = state.ragStrictMode,
                        onCheckedChange = { viewModel.updateRagStrictMode(it) }
                    )
                    Spacer(Modifier.height(8.dp))
                    DropdownSetting(
                        label = "多步工作流最大步数",
                        currentValue = state.agentMaxSteps.toString(),
                        options = listOf(
                            "2" to "2 步（极速）",
                            "4" to "4 步（轻量）",
                            "6" to "6 步（默认推荐）",
                            "8" to "8 步（深入）",
                            "10" to "10 步（复杂任务）"
                        ),
                        onSelect = { it.toIntOrNull()?.let { steps -> viewModel.updateAgentMaxSteps(steps) } }
                    )
                    Text(
                        "开启聊天页「⚡ 多步」开关后，模型将动态执行 1..N 步（不固定步数），遇重复调用自动拦截防死循环。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Optional Web Search API Enhancement
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("联网搜索增强（多步工具 · 可选）", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "免配置内置搜索可直接使用（Bing 网页 / RSS / 兜底）；填写免费 Tavily（月1000次）、博查或 Serper API Key 后，国内网络搜索更快更稳定。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    DropdownSetting(
                        label = "搜索源",
                        currentValue = state.webSearchProvider,
                        options = listOf(
                            SettingsManager.SEARCH_PROVIDER_AUTO to "免配置内置搜索（Bing / 兜底）",
                            SettingsManager.SEARCH_PROVIDER_TAVILY to "Tavily（推荐 · 免费1000次/月）",
                            SettingsManager.SEARCH_PROVIDER_BOCHA to "博查 Bocha（国内直连）",
                            SettingsManager.SEARCH_PROVIDER_SERPER to "Serper（Google 搜索）"
                        ),
                        onSelect = { viewModel.updateWebSearchProvider(it) }
                    )
                    if (state.webSearchProvider != SettingsManager.SEARCH_PROVIDER_AUTO) {
                        Spacer(Modifier.height(8.dp))
                        val keyPlaceholder = when (state.webSearchProvider) {
                            SettingsManager.SEARCH_PROVIDER_TAVILY -> "tvly-..."
                            SettingsManager.SEARCH_PROVIDER_BOCHA -> "sk-..."
                            else -> "Serper API Key"
                        }
                        OutlinedTextField(
                            value = state.webSearchApiKey,
                            onValueChange = { viewModel.updateWebSearchApiKey(it) },
                            label = { Text("搜索 API 密钥（Keystore 加密）") },
                            placeholder = { Text(keyPlaceholder) },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            enabled = !state.isTestingWebSearch,
                            onClick = { viewModel.testWebSearch() }
                        ) {
                            if (state.isTestingWebSearch) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(if (state.isTestingWebSearch) "测试中..." else "测试联网搜索")
                        }
                    }
                    state.webSearchTestMessage?.let { msg ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.webSearchTestSuccess) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Optional SiliconFlow Embedding
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("知识库语义向量增强（可选）", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "不填写也可免费使用内置离线中文全文检索；填写硅基流动 API Key 后可开启 BAAI/bge-m3 语义混合精排。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.siliconFlowApiKey,
                        onValueChange = { viewModel.updateSiliconFlowApiKey(it) },
                        label = { Text("硅基流动 API 密钥（可选）") },
                        placeholder = { Text("sk-...") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Theme
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("主题", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    DropdownSetting(
                        label = "主题模式",
                        currentValue = state.themeMode,
                        options = listOf("light" to "浅色", "dark" to "深色", "system" to "跟随系统"),
                        onSelect = { viewModel.updateThemeMode(it) }
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Text(
                "卸载软件前请导出需要保留的会话与知识库",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
            )
        }
    }
}

@Composable
private fun ProviderProfileDialog(
    existing: ApiProviderProfile?,
    existingApiKey: String,
    onDismiss: () -> Unit,
    onSave: (name: String, baseUrl: String, apiKey: String, initialModel: String) -> Unit
) {
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var baseUrl by remember(existing?.id) { mutableStateOf(existing?.baseUrl.orEmpty()) }
    var apiKey by remember(existing?.id) { mutableStateOf(existingApiKey) }
    var initialModel by remember(existing?.id) { mutableStateOf(existing?.selectedModel.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "添加服务商 / 中转站" else "编辑服务商档案") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (existing == null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = baseUrl.contains("siliconflow", ignoreCase = true),
                            onClick = {
                                name = "硅基流动"
                                baseUrl = SettingsManager.PRESET_SILICONFLOW_BASE_URL
                            },
                            label = { Text("硅基流动") }
                        )
                        FilterChip(
                            selected = baseUrl.isNotBlank() && !baseUrl.contains("siliconflow", ignoreCase = true),
                            onClick = {
                                if (name.isBlank() || name == "硅基流动") name = "自定义中转站"
                                if (baseUrl.contains("siliconflow", ignoreCase = true)) baseUrl = "https://"
                            },
                            label = { Text("自定义 / 中转站") }
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("档案名称") },
                    placeholder = { Text("如：我的中转站 / OpenAI") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("接口地址 (Base URL)") },
                    placeholder = { Text("https://api.example.com/v1") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API 密钥（Keystore 加密）") },
                    placeholder = { Text("sk-...") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = initialModel,
                    onValueChange = { initialModel = it },
                    label = { Text("默认模型 ID（可选，保存后可拉取）") },
                    placeholder = { Text("gpt-4o-mini / claude-sonnet-4") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = baseUrl.trim().isNotEmpty(),
                onClick = { onSave(name, baseUrl, apiKey, initialModel) }
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun SwitchSetting(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun ModelSelectorRow(
    currentValue: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit
) {
    var showPicker by remember { mutableStateOf(false) }
    val currentLabel = options.find { it.first == currentValue }?.second ?: currentValue

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable { showPicker = true }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("当前模型", style = MaterialTheme.typography.bodyMedium)
            Text(
                "共 ${options.size} 个可选 · 点此搜索选择",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = currentLabel,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
                .padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }

    if (showPicker) {
        ModelPickerDialog(
            currentValue = currentValue,
            options = options,
            onDismiss = { showPicker = false },
            onSelect = { chosen ->
                showPicker = false
                onSelect(chosen)
            }
        )
    }
}

@Composable
private fun ModelPickerDialog(
    currentValue: String,
    options: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(options, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) options
        else options.filter { (id, label) ->
            id.lowercase().contains(q) || label.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择模型") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("搜索模型，如 claude / gpt / deepseek / qwen") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "清空", modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Text(
                    "共 ${options.size} 个模型（匹配 ${filtered.size} 个）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (filtered.isEmpty()) {
                    Text(
                        "未找到匹配的模型，可在下方「自定义模型 ID」手动填写。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filtered, key = { it.first }) { (id, label) ->
                            val isSelected = id == currentValue
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                    )
                                    .clickable { onSelect(id) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { onSelect(id) }
                                )
                                Spacer(Modifier.width(4.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (label != id) {
                                        Text(
                                            text = id,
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
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun DropdownSetting(
    label: String,
    currentValue: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = options.find { it.first == currentValue }?.second ?: currentValue

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable { expanded = true }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Text(
            currentLabel,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
                .padding(horizontal = 10.dp, vertical = 4.dp)
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (value, optionLabel) ->
                DropdownMenuItem(
                    text = { Text(optionLabel) },
                    onClick = {
                        onSelect(value)
                        expanded = false
                    }
                )
            }
        }
    }
}
