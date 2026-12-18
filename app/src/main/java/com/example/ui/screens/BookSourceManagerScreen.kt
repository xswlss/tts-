package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.BookSourceEntity
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookSourceManagerScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var editingSource by remember { mutableStateOf<BookSourceEntity?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importJsonText by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("书源管理 (${sources.size})") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("source_manager_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showImportDialog = true },
                        modifier = Modifier.testTag("import_sources_json_button")
                    ) {
                        Icon(Icons.Filled.FileDownload, contentDescription = "导入书源 JSON")
                    }
                    IconButton(
                        onClick = {
                            viewModel.exportBookSourcesJson { json ->
                                clipboard.setText(AnnotatedString(json))
                                viewModel.showMessage("已复制全部书源 JSON 到剪贴板")
                            }
                        },
                        modifier = Modifier.testTag("export_sources_json_button")
                    ) {
                        Icon(Icons.Filled.FileUpload, contentDescription = "导出书源 JSON")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = TomatoRed,
                contentColor = Color.White,
                modifier = Modifier.testTag("add_book_source_fab")
            ) {
                Icon(Icons.Filled.Add, contentDescription = "新增书源")
            }
        }
    ) { innerPadding ->
        if (sources.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "尚未添加本地书源",
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "您可以点击右下角新建通用 CSS 规则书源，或点击右上角一键导入标准 / 兼容阅读 (Legado) 基础书源 JSON，也可在「MCP 互联」中一键同步服务端书源。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = { showCreateDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                    ) {
                        Text("新建书源")
                    }
                    OutlinedButton(onClick = { showImportDialog = true }) {
                        Text("导入 JSON")
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                items(sources, key = { it.id }) { source ->
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = source.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Text(
                                            text = source.groupName.ifBlank { "默认" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TomatoRed,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = source.baseUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Switch(
                                checked = source.enabled,
                                onCheckedChange = { viewModel.toggleBookSource(source.id, it) },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
                            )
                            IconButton(onClick = { editingSource = source }) {
                                Icon(Icons.Filled.Edit, contentDescription = "编辑书源", modifier = Modifier.size(20.dp))
                            }
                            IconButton(onClick = { viewModel.deleteBookSource(source.id) }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "删除书源",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog || editingSource != null) {
        BookSourceEditorDialog(
            initial = editingSource,
            onDismiss = {
                showCreateDialog = false
                editingSource = null
            },
            onSave = { saved ->
                viewModel.upsertBookSource(saved)
                showCreateDialog = false
                editingSource = null
            }
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("导入书源 JSON") },
            text = {
                Column {
                    Text(
                        text = "支持本应用标准 JSON 数组或兼容阅读 (Legado) 基础字段（bookSourceName / bookSourceUrl / ruleSearch / ruleToc / ruleContent）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = importJsonText,
                        onValueChange = { importJsonText = it },
                        label = { Text("粘贴 JSON 内容") },
                        minLines = 5,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        onClick = {
                            importJsonText = clipboard.getText()?.text.orEmpty()
                        }
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("从剪贴板粘贴")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.importBookSourcesJson(importJsonText)
                        showImportDialog = false
                        importJsonText = ""
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                ) {
                    Text("确认导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun BookSourceEditorDialog(
    initial: BookSourceEntity?,
    onDismiss: () -> Unit,
    onSave: (BookSourceEntity) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var groupName by remember { mutableStateOf(initial?.groupName ?: "自定义") }
    var baseUrl by remember { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var searchUrl by remember { mutableStateOf(initial?.searchUrl ?: "/search?q={{key}}") }
    var searchListRule by remember { mutableStateOf(initial?.searchListRule ?: ".book-item") }
    var searchTitleRule by remember { mutableStateOf(initial?.searchTitleRule ?: ".title@text") }
    var searchAuthorRule by remember { mutableStateOf(initial?.searchAuthorRule ?: ".author@text") }
    var searchBookUrlRule by remember { mutableStateOf(initial?.searchBookUrlRule ?: "a@href") }
    var tocListRule by remember { mutableStateOf(initial?.tocListRule ?: ".chapter-list a") }
    var tocTitleRule by remember { mutableStateOf(initial?.tocTitleRule ?: "self@text") }
    var tocUrlRule by remember { mutableStateOf(initial?.tocUrlRule ?: "self@href") }
    var contentRule by remember { mutableStateOf(initial?.contentRule ?: "#chapter-content") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新建 CSS 规则书源" else "编辑书源") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("书源名称 *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = groupName, onValueChange = { groupName = it }, label = { Text("分组标签") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("站点 Base URL *") }, placeholder = { Text("https://example.com") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = searchUrl, onValueChange = { searchUrl = it }, label = { Text("搜索地址模板（含 {{key}}）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = searchListRule, onValueChange = { searchListRule = it }, label = { Text("搜索列表 CSS 选择器") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = searchTitleRule, onValueChange = { searchTitleRule = it }, label = { Text("书名规则 (selector@text)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = searchAuthorRule, onValueChange = { searchAuthorRule = it }, label = { Text("作者规则") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = searchBookUrlRule, onValueChange = { searchBookUrlRule = it }, label = { Text("书籍链接规则 (a@href)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = tocListRule, onValueChange = { tocListRule = it }, label = { Text("目录列表选择器") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = tocTitleRule, onValueChange = { tocTitleRule = it }, label = { Text("章节名规则") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = tocUrlRule, onValueChange = { tocUrlRule = it }, label = { Text("章节链接规则") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = contentRule, onValueChange = { contentRule = it }, label = { Text("正文容器 CSS 选择器") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isNotBlank() && baseUrl.isNotBlank()) {
                        onSave(
                            BookSourceEntity(
                                id = initial?.id ?: "src_${UUID.randomUUID().toString().take(8)}",
                                name = name.trim(),
                                groupName = groupName.trim().ifBlank { "自定义" },
                                baseUrl = baseUrl.trim(),
                                enabled = initial?.enabled ?: true,
                                searchUrl = searchUrl.trim(),
                                searchListRule = searchListRule.trim(),
                                searchTitleRule = searchTitleRule.trim(),
                                searchAuthorRule = searchAuthorRule.trim(),
                                searchBookUrlRule = searchBookUrlRule.trim(),
                                tocListRule = tocListRule.trim(),
                                tocTitleRule = tocTitleRule.trim(),
                                tocUrlRule = tocUrlRule.trim(),
                                contentRule = contentRule.trim(),
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                },
                enabled = name.isNotBlank() && baseUrl.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
