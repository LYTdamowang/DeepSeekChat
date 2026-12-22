package com.deepseekchat.ui.knowledge

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deepseekchat.data.local.dao.KnowledgeBaseSummaryRow
import com.deepseekchat.data.local.entity.KbDocumentEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KnowledgeBaseScreen(
    onBack: () -> Unit,
    viewModel: KnowledgeBaseViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val activeKb = state.knowledgeBases.firstOrNull { it.id == state.activeKbId }

    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<KnowledgeBaseSummaryRow?>(null) }
    var deleteKbTarget by remember { mutableStateOf<KnowledgeBaseSummaryRow?>(null) }
    var deleteDocTarget by remember { mutableStateOf<KbDocumentEntity?>(null) }
    var exportKbTarget by remember { mutableStateOf<KnowledgeBaseSummaryRow?>(null) }

    val docMimeTypes = remember {
        arrayOf(
            "text/*",
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        )
    }

    val ingestLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val targetKbId = state.activeKbId
        if (uri != null && targetKbId != null) {
            val mimeType = context.contentResolver.getType(uri) ?: "text/plain"
            viewModel.ingestDocument(targetKbId, uri, mimeType)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val kb = exportKbTarget
        if (uri != null && kb != null) {
            viewModel.exportKnowledgeBase(kb.id, uri)
        }
        exportKbTarget = null
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importKnowledgeBase(uri)
        }
    }

    BackHandler {
        if (activeKb != null) viewModel.closeKnowledgeBaseDetail() else onBack()
    }

    LaunchedEffect(state.notice) {
        val msg = state.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearNotice()
    }

    if (showCreateDialog) {
        KbEditDialog(
            title = "新建专题知识库",
            initialName = "",
            initialDescription = "",
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, desc ->
                viewModel.createKnowledgeBase(name, desc)
                showCreateDialog = false
            }
        )
    }

    if (renameTarget != null) {
        val target = renameTarget!!
        KbEditDialog(
            title = "编辑知识库",
            initialName = target.name,
            initialDescription = target.description,
            onDismiss = { renameTarget = null },
            onConfirm = { name, desc ->
                viewModel.renameKnowledgeBase(target.id, name, desc)
                renameTarget = null
            }
        )
    }

    if (deleteKbTarget != null) {
        val target = deleteKbTarget!!
        AlertDialog(
            onDismissRequest = { deleteKbTarget = null },
            title = { Text("删除知识库") },
            text = { Text("确定要删除「${target.name}」及其中的 ${target.documentCount} 篇文档吗？该操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteKbTarget = null
                    viewModel.deleteKnowledgeBase(target.id)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteKbTarget = null }) { Text("取消") }
            }
        )
    }

    if (deleteDocTarget != null) {
        val doc = deleteDocTarget!!
        AlertDialog(
            onDismissRequest = { deleteDocTarget = null },
            title = { Text("移除文档") },
            text = { Text("确定要从知识库中移除「${doc.fileName}」吗？") },
            confirmButton = {
                TextButton(onClick = {
                    deleteDocTarget = null
                    viewModel.deleteDocument(doc.id)
                }) { Text("移除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteDocTarget = null }) { Text("取消") }
            }
        )
    }

    if (state.isBusy) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("处理中") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(state.busyStatus, style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {}
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = activeKb?.name ?: "个人知识库",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (activeKb != null) {
                                "${activeKb.documentCount} 篇文档 · ${activeKb.chunkCount} 个检索块"
                            } else if (state.hasSemanticKey) {
                                "混合模式：本地全文 + BAAI/bge-m3 语义向量"
                            } else {
                                "离线模式：本地中文全文检索（无需额外 Key）"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (activeKb != null) viewModel.closeKnowledgeBaseDetail() else onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (activeKb == null) {
                        IconButton(onClick = {
                            importLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                        }) {
                            Icon(Icons.Default.FileUpload, contentDescription = "导入备份")
                        }
                        IconButton(onClick = { showCreateDialog = true }) {
                            Icon(Icons.Default.Add, contentDescription = "新建知识库")
                        }
                    } else {
                        if (state.hasSemanticKey) {
                            IconButton(onClick = { viewModel.backfillEmbeddings(activeKb.id) }) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = "补算语义向量")
                            }
                        }
                        IconButton(onClick = {
                            exportKbTarget = activeKb
                            exportLauncher.launch("${activeKb.name}-kb.zip")
                        }) {
                            Icon(Icons.Default.FileDownload, contentDescription = "导出知识库")
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            if (activeKb != null) {
                FloatingActionButton(onClick = { ingestLauncher.launch(docMimeTypes) }) {
                    Icon(Icons.Default.Add, contentDescription = "上传文档")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (activeKb == null) {
                if (state.knowledgeBases.isEmpty()) {
                    EmptyKnowledgePlaceholder(
                        title = "还没有专题知识库",
                        subtitle = "点击右上角 + 创建一个专题知识库（如“工作文档”“技术笔记”），上传 PDF/DOCX/MD 后即可在聊天中随时检索引用。",
                        actionLabel = "新建知识库",
                        onAction = { showCreateDialog = true }
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(state.knowledgeBases, key = { it.id }) { kb ->
                            KnowledgeBaseCard(
                                kb = kb,
                                onClick = { viewModel.openKnowledgeBase(kb.id) },
                                onRename = { renameTarget = kb },
                                onExport = {
                                    exportKbTarget = kb
                                    exportLauncher.launch("${kb.name}-kb.zip")
                                },
                                onDelete = { deleteKbTarget = kb }
                            )
                        }
                    }
                }
            } else {
                if (state.documents.isEmpty()) {
                    EmptyKnowledgePlaceholder(
                        title = "该知识库暂无文档",
                        subtitle = "点击右下角 + 从手机上传 PDF / DOCX / MD / TXT，文档会永久保存在本地知识库中，删除会话也不会丢失。",
                        actionLabel = "上传文档",
                        onAction = { ingestLauncher.launch(docMimeTypes) }
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.documents, key = { it.id }) { doc ->
                            KbDocumentCard(
                                doc = doc,
                                onDelete = { deleteDocTarget = doc }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KnowledgeBaseCard(
    kb: KnowledgeBaseSummaryRow,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    kb.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (kb.description.isNotBlank()) {
                    Text(
                        kb.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "${kb.documentCount} 篇文档 · ${kb.chunkCount} 个检索块",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("重命名 / 简介") },
                        onClick = { menuExpanded = false; onRename() }
                    )
                    DropdownMenuItem(
                        text = { Text("导出备份 ZIP") },
                        onClick = { menuExpanded = false; onExport() }
                    )
                    DropdownMenuItem(
                        text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                        onClick = { menuExpanded = false; onDelete() }
                    )
                }
            }
        }
    }
}

@Composable
private fun KbDocumentCard(
    doc: KbDocumentEntity,
    onDelete: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    doc.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${doc.chunkCount} 块 · ${doc.charCount / 1000.0}".let {
                            "${doc.chunkCount} 块 · ${"%.1f".format(doc.charCount / 1000.0)}k 字"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (doc.hasEmbeddings) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    ) {
                        Text(
                            text = if (doc.hasEmbeddings) "语义+离线" else "离线全文",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (doc.hasEmbeddings) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                    Text(
                        dateFormat.format(Date(doc.createdAt)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                    )
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = "移除文档",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun EmptyKnowledgePlaceholder(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onAction) {
            Text(actionLabel)
        }
    }
}

@Composable
private fun KbEditDialog(
    title: String,
    initialName: String,
    initialDescription: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, description: String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var description by remember { mutableStateOf(initialDescription) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("知识库名称") },
                    placeholder = { Text("如：工作文档、Android 笔记") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("简介（可选）") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onConfirm(name, description) }) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
