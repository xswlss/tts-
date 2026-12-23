package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.data.local.TtsEngineType
import com.example.data.local.TtsVoicePresets
import com.example.ui.components.pressScaleFeedback
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import java.util.Locale

@Composable
fun MeScreen(
    viewModel: MainViewModel,
    onOpenAgentChat: () -> Unit = {},
    onOpenAgentSettings: () -> Unit = {},
    onOpenAudioStudio: () -> Unit = {},
    onOpenTtsSettings: () -> Unit,
    onOpenImportSettings: () -> Unit,
    onOpenAnalytics: (originBounds: Rect?) -> Unit = {},
    bottomContentPadding: Dp = 0.dp
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val bookCount by viewModel.bookCount.collectAsStateWithLifecycle()
    val cacheBytes by viewModel.cacheSizeBytes.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    var heroCardBounds by remember { mutableStateOf<Rect?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshCacheSize()
    }

    val engineLabel = when (prefs.ttsEngineType) {
        TtsEngineType.SYSTEM_TTS -> "系统语音 · 开箱即用"
        TtsEngineType.EDGE_TTS_PROXY -> {
            val voice = TtsVoicePresets.neuralVoices.firstOrNull { it.id == prefs.neuralVoiceId }?.name ?: "晓晓"
            "Edge 代理 · $voice"
        }
        TtsEngineType.AZURE_SPEECH -> {
            val voice = TtsVoicePresets.neuralVoices.firstOrNull { it.id == prefs.neuralVoiceId }?.name ?: "晓晓"
            "Azure 官方 · $voice"
        }
        TtsEngineType.CUSTOM_HTTP -> {
            val name = prefs.customTtsName.ifBlank { "自定义接口" }
            val voice = prefs.customTtsVoice.ifBlank { "默认音色" }
            "$name · $voice"
        }
    }
    val currentTtsSummary = if (prefs.preferCloudChapterAudio) {
        "云端音轨优先 · $engineLabel"
    } else {
        engineLabel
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
        // 1. Tomato-style Reading & Listening Stats Hero Card (Tap to expand into full analytics with mask animation)
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScaleFeedback(pressedScale = 0.97f)
                    .onGloballyPositioned { coords ->
                        heroCardBounds = coords.boundsInRoot()
                    }
                    .clip(RoundedCornerShape(16.dp))
                    .background(TomatoGradientBrush)
                    .clickable { onOpenAnalytics(heroCardBounds) }
                    .padding(18.dp)
                    .testTag("me_stats_hero_card")
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.22f),
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.Headphones,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "喵CP听读档案",
                                style = MaterialTheme.typography.titleLarge,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "书架与听读记录乖乖存在本机，私密又安心喵~",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.88f)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White.copy(alpha = 0.20f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "详情",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "展开听读时长档案",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        StatMetricBox(
                            value = formatMinutes(stats.totalReadingSeconds),
                            label = "累计阅读"
                        )
                        StatMetricBox(
                            value = formatMinutes(stats.totalListeningSeconds),
                            label = "累计听书"
                        )
                        StatMetricBox(
                            value = "$bookCount 本",
                            label = "书架藏书"
                        )
                    }
                }
            }
        }

        // 2. Core Preferences Group (Clean, scannable secondary menus — no bloated inline forms!)
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    // Dark mode toggle (Zero color hex codes!)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.setDarkMode(!prefs.darkMode) }
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("me_dark_mode_row"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsLeadingIcon(
                            icon = Icons.Filled.DarkMode,
                            tint = TomatoRed
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("深色模式", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "开启柔和护眼的暗色界面",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = prefs.darkMode,
                            onCheckedChange = { viewModel.setDarkMode(it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed),
                            modifier = Modifier.testTag("dark_mode_switch")
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    // Secondary Menu: Built-in DeepSeek Catgirl Book-Hunting Agent Chat
                    SettingsNavigationRow(
                        icon = Icons.Filled.Forum,
                        title = "找书猫娘 AI 对话",
                        subtitle = "内置 DeepSeek Agent · 联网爬书 · 本地/服务器书库管理",
                        onClick = onOpenAgentChat,
                        testTag = "me_open_agent_chat"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    // Secondary Menu: DeepSeek API & Prompt Management System
                    SettingsNavigationRow(
                        icon = Icons.Filled.Psychology,
                        title = "Agent API 与提示词管理",
                        subtitle = "配置 DeepSeek 密钥 · 自由编辑猫娘人设与全部系统提示词",
                        onClick = onOpenAgentSettings,
                        testTag = "me_open_agent_settings"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    // Secondary Menu: Standalone Audio Synth Studio Dashboard
                    SettingsNavigationRow(
                        icon = Icons.Filled.AutoAwesome,
                        title = "语音压制合成台",
                        subtitle = if (prefs.isCloudApproved) {
                            "Colab T4 算力仪表盘 · 实时进度 · 剩余点数与急停"
                        } else {
                            "需先在云端连接通过服务端审批后解锁"
                        },
                        onClick = onOpenAudioStudio,
                        testTag = "me_open_audio_studio"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    // Secondary Menu: TTS Engine & Voice
                    SettingsNavigationRow(
                        icon = Icons.Filled.RecordVoiceOver,
                        title = "听书引擎与音色",
                        subtitle = currentTtsSummary,
                        onClick = onOpenTtsSettings,
                        testTag = "me_open_tts_settings"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    // Secondary Menu: Import & Pre-cache Preferences
                    SettingsNavigationRow(
                        icon = Icons.Filled.Tune,
                        title = "导入分章与预缓存",
                        subtitle = "智能分章规则 · 后台预缓存 ${prefs.preCacheChapterCount} 章",
                        onClick = onOpenImportSettings,
                        testTag = "me_open_import_settings"
                    )
                }
            }
        }

        // 3. Tools & Help Group
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    SettingsNavigationRow(
                        icon = Icons.AutoMirrored.Filled.MenuBook,
                        title = "使用手册与试听范本",
                        subtitle = "把《喵CP阅读 · 快速上手手册》放回书架，随时体验喵~",
                        onClick = { viewModel.restoreDefaultGuideBook() },
                        testTag = "me_restore_guide_book"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsLeadingIcon(
                            icon = Icons.Filled.CleaningServices,
                            tint = TomatoRed
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("本地缓存清理", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "当前已占用 ${formatBytes(cacheBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = { viewModel.clearLocalCaches() },
                            modifier = Modifier
                                .pressScaleFeedback(pressedScale = 0.92f)
                                .testTag("clear_cache_button")
                        ) {
                            Text("一键清理", color = TomatoRed, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // 4. App Version & In-App Update Card
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsLeadingIcon(
                        icon = Icons.Filled.SystemUpdate,
                        tint = TomatoRed
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("应用版本与更新", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "当前版本 v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (updateState.availableRelease != null &&
                            updateState.availableRelease!!.versionCode > BuildConfig.VERSION_CODE
                        ) {
                            Text(
                                text = "发现新版本 v${updateState.availableRelease!!.versionName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = TomatoRed,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    TextButton(
                        onClick = { viewModel.checkAppUpdate(manual = true) },
                        enabled = !updateState.isChecking,
                        modifier = Modifier
                            .pressScaleFeedback(enabled = !updateState.isChecking, pressedScale = 0.92f)
                            .testTag("check_app_update_button")
                    ) {
                        if (updateState.isChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = TomatoRed
                            )
                        } else {
                            Text("检查更新", color = TomatoRed, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsLeadingIcon(
    icon: ImageVector,
    tint: Color
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = tint.copy(alpha = 0.12f),
        modifier = Modifier.size(38.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SettingsNavigationRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScaleFeedback(pressedScale = 0.98f)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsLeadingIcon(icon = icon, tint = TomatoRed)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = title,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StatMetricBox(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            fontWeight = FontWeight.ExtraBold
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.85f)
        )
    }
}

private fun formatMinutes(seconds: Long): String {
    val mins = seconds / 60
    return when {
        mins >= 60 -> String.format(Locale.US, "%.1f 小时", mins / 60f)
        else -> "$mins 分钟"
    }
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.2f MB", bytes / (1024f * 1024f))
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
}
