package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.TomatoRed
import com.example.ui.theme.WarmGold
import com.example.ui.viewmodel.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun McpConnectScreen(
    viewModel: MainViewModel,
    bottomContentPadding: Dp = 0.dp,
    onBack: (() -> Unit)? = null
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val mcpState by viewModel.mcpState.collectAsStateWithLifecycle()
    val downloadTasks by viewModel.downloadTasks.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var serverUrl by remember { mutableStateOf(prefs.mcpServerUrl) }
    var deviceName by remember { mutableStateOf(prefs.deviceName) }
    var showHelpDialog by remember { mutableStateOf(false) }
    val entrance = rememberSecondaryEntranceDriver()

    LaunchedEffect(prefs.mcpServerUrl, prefs.deviceName) {
        if (serverUrl.isBlank() && prefs.mcpServerUrl.isNotBlank()) serverUrl = prefs.mcpServerUrl
        if (deviceName.isBlank() && prefs.deviceName.isNotBlank()) deviceName = prefs.deviceName
    }

    val isApproved = prefs.isCloudApproved
    val isPending = prefs.deviceApprovalStatus == "pending" && prefs.pairingCode.isNotBlank()
    val isRevokedOrRejected = prefs.deviceApprovalStatus == "revoked" || prefs.deviceApprovalStatus == "rejected"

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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredMenuEntrance(entrance, index = 0),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                    Text(
                        text = if (onBack != null) "MCP 云端配置" else "MewCP 书阁",
                        style = MaterialTheme.typography.headlineMedium
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val badgeColor = when {
                        isApproved && mcpState.isLiveConnected -> EmeraldOnline
                        isApproved -> TomatoRed
                        isPending -> WarmGold
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val badgeText = when {
                        isApproved && mcpState.isLiveConnected -> "实时在线"
                        isApproved -> "已连接"
                        isPending -> "待审批"
                        else -> "本地模式"
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = badgeColor.copy(alpha = 0.14f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(badgeColor)
                            )
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeColor
                            )
                        }
                    }
                    IconButton(
                        onClick = { showHelpDialog = true },
                        modifier = Modifier
                            .size(34.dp)
                            .pressScaleFeedback(pressedScale = 0.88f)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.HelpOutline,
                            contentDescription = "协议与安全说明",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // Device Access & Approval Control Card
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredMenuEntrance(entrance, index = 1)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isApproved) Icons.Filled.VerifiedUser else Icons.Filled.Lock,
                            contentDescription = null,
                            tint = if (isApproved) EmeraldOnline else TomatoRed,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (isApproved) "已授权云端书库设备" else "申请接入云端书库",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("服务器地址") },
                        placeholder = { Text("https://example.ts.net") },
                        enabled = !isApproved,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mcp_server_url_input")
                    )

                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text("设备备注名") },
                        placeholder = { Text("我的主力手机") },
                        enabled = !isApproved,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("device_name_input")
                    )

                    if (prefs.deviceId.isNotBlank()) {
                        Text(
                            text = "设备 ID：${prefs.deviceId}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Pending Approval Pairing Code Box
                    AnimatedVisibility(
                        visible = isPending,
                        enter = expandVertically(tween(220, easing = AppMotionSpec.EMPHASIZED_DECEL)) + fadeIn(),
                        exit = shrinkVertically(tween(180)) + fadeOut()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = WarmGold.copy(alpha = 0.14f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.HourglassTop,
                                        contentDescription = null,
                                        tint = WarmGold,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "等待服务端审批",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = prefs.pairingCode,
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = TomatoRed
                                )
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFF181A20),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "audiobook-admin approve ${prefs.pairingCode}",
                                            color = Color(0xFFE5E7EB),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = {
                                                clipboard.setText(
                                                    AnnotatedString("audiobook-admin approve ${prefs.pairingCode}")
                                                )
                                                viewModel.showMessage("已复制审批命令")
                                            },
                                            modifier = Modifier.pressScaleFeedback(pressedScale = 0.9f)
                                        ) {
                                            Icon(
                                                Icons.Filled.ContentCopy,
                                                contentDescription = "复制",
                                                tint = Color.White,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Revoked / Rejected notice
                    AnimatedVisibility(
                        visible = isRevokedOrRejected,
                        enter = expandVertically(tween(200)) + fadeIn(),
                        exit = shrinkVertically(tween(160)) + fadeOut()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "权限已吊销或未获批准，当前仅限本地使用。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }

                    // Status feedback chip
                    AnimatedVisibility(
                        visible = mcpState.statusMessage != null,
                        enter = expandVertically(tween(200)) + fadeIn(),
                        exit = shrinkVertically(tween(160)) + fadeOut()
                    ) {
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
                    }

                    if (isApproved && prefs.lastMcpSyncTime > 0L) {
                        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                        Text(
                            text = "上次同步：${fmt.format(Date(prefs.lastMcpSyncTime))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Action Buttons by Approval State
                    if (!isApproved) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.requestCloudAccess(serverUrl, deviceName) },
                                enabled = !mcpState.isRequestingAccess,
                                shape = RoundedCornerShape(22.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                modifier = Modifier
                                    .weight(1.3f)
                                    .height(48.dp)
                                    .pressScaleFeedback(enabled = !mcpState.isRequestingAccess, pressedScale = 0.96f)
                                    .testTag("request_cloud_access_button")
                            ) {
                                if (mcpState.isRequestingAccess) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                } else {
                                    Icon(Icons.Filled.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (isPending) "重新申请" else "申请接入云端书库")
                                }
                            }

                            if (isPending) {
                                OutlinedButton(
                                    onClick = { viewModel.checkApprovalNow() },
                                    enabled = !mcpState.isTesting,
                                    shape = RoundedCornerShape(22.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .pressScaleFeedback(enabled = !mcpState.isTesting, pressedScale = 0.96f)
                                ) {
                                    if (mcpState.isTesting) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("检查状态")
                                    }
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.testMcpConnection() },
                                enabled = !mcpState.isTesting,
                                shape = RoundedCornerShape(22.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .pressScaleFeedback(enabled = !mcpState.isTesting, pressedScale = 0.96f)
                                    .testTag("mcp_test_connection_button")
                            ) {
                                if (mcpState.isTesting) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("检查状态")
                                }
                            }

                            Button(
                                onClick = { viewModel.syncWithMcp() },
                                enabled = !mcpState.isSyncing,
                                shape = RoundedCornerShape(22.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                modifier = Modifier
                                    .weight(1.3f)
                                    .height(48.dp)
                                    .pressScaleFeedback(enabled = !mcpState.isSyncing, pressedScale = 0.96f)
                                    .testTag("mcp_sync_now_button")
                            ) {
                                if (mcpState.isSyncing) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                } else {
                                    Icon(Icons.Filled.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("同步云端书架")
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.rescanMcpLibrary() },
                                enabled = !mcpState.isScanning,
                                shape = RoundedCornerShape(22.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .pressScaleFeedback(enabled = !mcpState.isScanning, pressedScale = 0.96f)
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("重扫书库")
                            }
                            OutlinedButton(
                                onClick = { viewModel.disconnectCloud() },
                                shape = RoundedCornerShape(22.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .pressScaleFeedback(pressedScale = 0.96f)
                            ) {
                                Icon(Icons.Filled.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("退回本地")
                            }
                        }
                    }
                }
            }
        }

        // Google Drive Cloud Storage Summary Card (visible when approved & health loaded)
        item {
            AnimatedVisibility(
                visible = isApproved && mcpState.health?.storage != null,
                enter = expandVertically(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) + fadeIn(),
                exit = shrinkVertically(tween(180)) + fadeOut()
            ) {
                mcpState.health?.storage?.let { st ->
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .staggeredMenuEntrance(entrance, index = 2)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Google Drive 云端存储", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (st.configured) "已连接 · ${st.remote}" else "未完成 rclone 授权",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (st.configured) EmeraldOnline else WarmGold
                            )
                            Text(
                                text = "共 ${st.totalBooks} 本 · 云端备份 ${st.cloudBackedBooks} 本",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Client Fallback Download Tasks Queue Card (only when approved)
        item {
            AnimatedVisibility(
                visible = isApproved && downloadTasks.isNotEmpty(),
                enter = expandVertically(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) + fadeIn(),
                exit = shrinkVertically(tween(180)) + fadeOut()
            ) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 3)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CloudDownload, contentDescription = null, tint = TomatoRed, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("手机端下载队列", style = MaterialTheme.typography.titleMedium)
                        }
                        downloadTasks.take(10).forEach { task ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = task.title.ifBlank { task.url },
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = when (task.status) {
                                                "pending" -> "等待下载"
                                                "downloading" -> "下载分章中"
                                                "completed" -> "已入书架"
                                                else -> "失败：${task.error ?: "链接不可用"}"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = when (task.status) {
                                                "completed" -> EmeraldOnline
                                                "failed" -> MaterialTheme.colorScheme.error
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (task.status == "failed" || task.status == "pending") {
                                        TextButton(
                                            onClick = { viewModel.retryDownloadTask(task) },
                                            modifier = Modifier.pressScaleFeedback(pressedScale = 0.9f)
                                        ) {
                                            Text("重试", color = TomatoRed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("MewCP 协议与安全说明", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Meow Context Protocol 用于连接个人云端书库与外部 AI 工具。\n\n" +
                        "• 新设备默认处于本地模式，仅可使用本地导入、阅读与听书。\n" +
                        "• 管理员在服务端执行 audiobook-admin approve 放行后，设备获得独立令牌。\n" +
                        "• 可随时使用 audiobook-admin revoke 单独吊销任意设备权限。\n" +
                        "• 外部 AI 使用独立 MCP_AUTH_TOKEN，无法审批新设备。",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("知道了")
                }
            }
        )
    }
}
