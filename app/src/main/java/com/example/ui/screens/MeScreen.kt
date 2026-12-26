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
import androidx.compose.foundation.layout.widthIn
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
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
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
    onOpenOfflineAudio: () -> Unit = {},
    onOpenMultiVoice: () -> Unit = {},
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
    val entrance = rememberSecondaryEntranceDriver()

    LaunchedEffect(Unit) {
        viewModel.refreshCacheSize()
    }

    val engineLabel = when (prefs.ttsEngineType) {
        TtsEngineType.SYSTEM_TTS -> "系统语音"
        TtsEngineType.EDGE_TTS_PROXY -> {
            val voice = TtsVoicePresets.neuralVoices.firstOrNull { it.id == prefs.neuralVoiceId }?.name ?: "晓晓"
            "Edge · $voice"
        }
        TtsEngineType.AZURE_SPEECH -> {
            val voice = TtsVoicePresets.neuralVoices.firstOrNull { it.id == prefs.neuralVoiceId }?.name ?: "晓晓"
            "Azure · $voice"
        }
        TtsEngineType.CUSTOM_HTTP -> {
            prefs.customTtsName.ifBlank { "自定义接口" }
        }
    }
    val currentTtsSummary = if (prefs.preferCloudChapterAudio) {
        "云端优先"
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
        // 1. Reading & Listening Stats Hero Card (Tap to expand into full analytics)
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredMenuEntrance(entrance, index = 0)
                    .pressScaleFeedback(pressedScale = 0.97f)
                    .onGloballyPositioned { coords ->
                        heroCardBounds = coords.boundsInRoot()
                    }
                    .clip(RoundedCornerShape(16.dp))
                    .background(TomatoGradientBrush)
                    .clickable { onOpenAnalytics(heroCardBounds) }
                    .padding(20.dp)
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
                        Text(
                            text = "喵CP听读档案",
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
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

                    Spacer(Modifier.height(20.dp))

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

        // 2. Core Preferences Group (Clean Apple HIG single-line rows)
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredMenuEntrance(entrance, index = 1)
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressScaleFeedback(pressedScale = 0.98f)
                            .clickable { viewModel.setDarkMode(!prefs.darkMode) }
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .testTag("me_dark_mode_row"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsLeadingIcon(
                            icon = Icons.Filled.DarkMode,
                            tint = TomatoRed
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "深色模式",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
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

                    SettingsNavigationRow(
                        icon = Icons.Filled.Forum,
                        title = "找书猫娘 AI",
                        onClick = onOpenAgentChat,
                        testTag = "me_open_agent_chat"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    SettingsNavigationRow(
                        icon = Icons.Filled.Psychology,
                        title = "Agent 与提示词",
                        onClick = onOpenAgentSettings,
                        testTag = "me_open_agent_settings"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    SettingsNavigationRow(
                        icon = Icons.Filled.AutoAwesome,
                        title = "语音合成台",
                        trailingValue = if (prefs.isCloudApproved) "已就绪" else "未授权",
                        onClick = onOpenAudioStudio,
                        testTag = "me_open_audio_studio"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    SettingsNavigationRow(
                        icon = Icons.Filled.RecordVoiceOver,
                        title = "听书引擎与音色",
                        trailingValue = currentTtsSummary,
                        onClick = onOpenTtsSettings,
                        testTag = "me_open_tts_settings"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    SettingsNavigationRow(
                        icon = Icons.Filled.Tune,
                        title = "导入与预缓存",
                        trailingValue = "预缓存 ${prefs.preCacheChapterCount} 章",
                        onClick = onOpenImportSettings,
                        testTag = "me_open_import_settings"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    SettingsNavigationRow(
                        icon = Icons.Filled.CleaningServices,
                        title = "离线听书与缓存",
                        onClick = onOpenOfflineAudio,
                        testTag = "me_open_offline_audio"
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    SettingsNavigationRow(
                        icon = Icons.Filled.Tune,
                        title = "AI 多角色有声书",
                        trailingValue = if (prefs.multiVoiceConfig.enabled) "已启用" else "已关闭",
                        onClick = onOpenMultiVoice,
                        testTag = "me_open_multi_voice"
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
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredMenuEntrance(entrance, index = 2)
            ) {
                Column {
                    SettingsNavigationRow(
                        icon = Icons.AutoMirrored.Filled.MenuBook,
                        title = "使用手册",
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
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsLeadingIcon(
                            icon = Icons.Filled.CleaningServices,
                            tint = TomatoRed
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "本地缓存清理",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = formatBytes(cacheBytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        TextButton(
                            onClick = { viewModel.clearLocalCaches() },
                            modifier = Modifier
                                .pressScaleFeedback(pressedScale = 0.92f)
                                .testTag("clear_cache_button")
                        ) {
                            Text("清理", color = TomatoRed, fontWeight = FontWeight.SemiBold)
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
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredMenuEntrance(entrance, index = 3)
            ) {
                val hasUpdate = updateState.availableRelease != null &&
                    updateState.availableRelease!!.versionCode > BuildConfig.VERSION_CODE
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsLeadingIcon(
                        icon = Icons.Filled.SystemUpdate,
                        tint = TomatoRed
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "应用版本",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (hasUpdate) "新版本" else "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasUpdate) TomatoRed else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (hasUpdate) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1
                    )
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
                            Text("检查", color = TomatoRed, fontWeight = FontWeight.SemiBold)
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
    trailingValue: String? = null,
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
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f)
        )
        if (!trailingValue.isNullOrBlank()) {
            Text(
                text = trailingValue,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .widthIn(max = 140.dp)
                    .padding(end = 6.dp)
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
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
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
