package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun McpConnectScreen(
    viewModel: MainViewModel,
    bottomContentPadding: Dp = 0.dp
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val mcpState by viewModel.mcpState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var serverUrl by remember { mutableStateOf(prefs.mcpServerUrl) }
    var authToken by remember { mutableStateOf(prefs.mcpAuthToken) }

    LaunchedEffect(prefs.mcpServerUrl, prefs.mcpAuthToken) {
        if (serverUrl.isBlank() && prefs.mcpServerUrl.isNotBlank()) serverUrl = prefs.mcpServerUrl
        if (authToken.isBlank() && prefs.mcpAuthToken.isNotBlank()) authToken = prefs.mcpAuthToken
    }

    val effectiveBaseUrl = serverUrl.trim().trimEnd('/').ifBlank { "http://192.168.1.100:3456" }
    val effectiveToken = authToken.trim().ifBlank { "YOUR_MCP_BEARER_TOKEN" }
    val mcpEndpointUrl = "$effectiveBaseUrl/mcp"

    val mcpServersJson = remember(mcpEndpointUrl, effectiveToken) {
        """
{
  "mcpServers": {
    "ai-free-audiobook": {
      "url": "$mcpEndpointUrl",
      "transport": "streamable-http",
      "headers": {
        "Authorization": "Bearer $effectiveToken"
      }
    }
  }
}
        """.trimIndent()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = 16.dp + bottomContentPadding
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Text(
                    text = "MCP 互联中心",
                    style = MaterialTheme.typography.headlineMedium
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "直连自建 Node.js TypeScript 混合书源 MCP 服务端，同步书架进度并让外部 AI 写回标签与排雷简评",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Top Configuration & Sync Control Card
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Hub, contentDescription = null, tint = TomatoRed, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("服务端连接配置", style = MaterialTheme.typography.titleMedium)
                    }

                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("mcp-server 服务器地址") },
                        placeholder = { Text("例如 http://192.168.1.100:3456") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mcp_server_url_input")
                    )

                    OutlinedTextField(
                        value = authToken,
                        onValueChange = { authToken = it },
                        label = { Text("访问 Bearer Token") },
                        placeholder = { Text("与服务端 MCP_AUTH_TOKEN 一致") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mcp_auth_token_input")
                    )

                    // Status feedback chip
                    mcpState.statusMessage?.let { msg ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (mcpState.isError) MaterialTheme.colorScheme.errorContainer
                            else EmeraldOnline.copy(alpha = 0.14f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (mcpState.isError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = if (mcpState.isError) MaterialTheme.colorScheme.error else EmeraldOnline,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (mcpState.isError) MaterialTheme.colorScheme.onErrorContainer
                                    else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    if (prefs.lastMcpSyncTime > 0L) {
                        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                        Text(
                            text = "上次双向同步：${fmt.format(Date(prefs.lastMcpSyncTime))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.testMcpConnection(serverUrl, authToken) },
                            enabled = !mcpState.isTesting,
                            shape = RoundedCornerShape(22.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("mcp_test_connection_button")
                        ) {
                            if (mcpState.isTesting) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("测试连接")
                            }
                        }

                        Button(
                            onClick = { viewModel.syncWithMcp(serverUrl, authToken) },
                            enabled = !mcpState.isSyncing,
                            shape = RoundedCornerShape(22.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                            modifier = Modifier
                                .weight(1.3f)
                                .height(48.dp)
                                .testTag("mcp_sync_now_button")
                        ) {
                            if (mcpState.isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                            } else {
                                Icon(Icons.Filled.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("一键同步书架与书源")
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { viewModel.rescanMcpLibrary(serverUrl, authToken) },
                        enabled = !mcpState.isScanning,
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("mcp_rescan_button")
                    ) {
                        if (mcpState.isScanning) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("触发服务端重新扫描本地 TXT / EPUB 书库")
                        }
                    }
                }
            }
        }

        // Plug-and-Play Card 1: Remote Streamable HTTP MCP Endpoint & Bearer Token
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "即插即用 · 远程 Streamable HTTP MCP",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "适用于支持远程 MCP 直连的订阅制 AI 客户端，直接填入以下 Endpoint 与 Bearer 鉴权头：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Endpoint URL", style = MaterialTheme.typography.labelSmall, color = TomatoRed)
                            Text(
                                text = mcpEndpointUrl,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp
                            )
                            Spacer(Modifier.height(2.dp))
                            Text("Authorization Header", style = MaterialTheme.typography.labelSmall, color = TomatoRed)
                            Text(
                                text = "Bearer $effectiveToken",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(mcpEndpointUrl))
                                viewModel.showMessage("已复制 Streamable HTTP Endpoint URL")
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("copy_mcp_url_button")
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制 URL")
                        }
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString("Authorization: Bearer $effectiveToken"))
                                viewModel.showMessage("已复制 Bearer Token 鉴权头")
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("copy_mcp_token_button")
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制鉴权头")
                        }
                    }
                }
            }
        }

        // Plug-and-Play Card 2: Standard mcpServers JSON for Cursor / Claude Desktop
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.FolderCopy, contentDescription = null, tint = TomatoRed, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cursor / Claude mcpServers JSON", style = MaterialTheme.typography.titleMedium)
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF181A20),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = mcpServersJson,
                            color = Color(0xFFE5E7EB),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp)
                        )
                    }

                    Button(
                        onClick = {
                            clipboard.setText(AnnotatedString(mcpServersJson))
                            viewModel.showMessage("已复制标准 mcpServers JSON，可直接粘贴至 Cursor / Claude")
                        },
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("copy_mcp_json_button")
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("一键复制 mcpServers JSON")
                    }
                }
            }
        }
    }
}
