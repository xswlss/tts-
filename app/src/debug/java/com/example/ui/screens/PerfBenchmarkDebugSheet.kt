package com.example.ui.screens

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.perf.ColdAnimPerfCollector

/**
 * Debug-only local warm preview dialog (exists ONLY in src/debug/).
 * Strictly separated from formal ADB cold-start benchmark runs:
 * - Never marks manual runs as cold / force_stopped.
 * - Exports only warm preview JSON (`build_profile = "debug-preview-only"`, `environment_tier = "proxy"`).
 * - No network calls, no background telemetry, no book or account content.
 */
@Composable
internal fun PerfBenchmarkDebugDialog(
    onDismiss: () -> Unit,
    onRunLocalScenario: (scenario: String) -> Unit,
) {
    if (!BuildConfig.DEBUG) return
    val context = LocalContext.current
    val status by ColdAnimPerfCollector.status.collectAsStateWithLifecycle()
    var exportNotice by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        ColdAnimPerfCollector.refreshCounts(context)
    }

    val refreshHz = remember { ColdAnimPerfCollector.readRefreshRateHz(context) }
    val animScale = remember { ColdAnimPerfCollector.readAnimationDurationScale(context) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            val payload = ColdAnimPerfCollector.exportRunJson(
                context = context,
                launchMode = "warm",
                runId = "local-debug-preview-${BuildConfig.VERSION_NAME}",
                environmentTier = "proxy",
                buildProfileOverride = "debug-preview-only",
            )
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(payload.toByteArray(Charsets.UTF_8))
                }
                exportNotice = "已导出本地 Debug 暖预览 JSON（非生产评分数据，无书名/账号内容）"
            }.onFailure { err ->
                exportNotice = "导出失败：${err.message}"
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本地性能预览（仅 Debug 暖运行）") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "此面板仅用于本地 Debug 暖启动快速预览，不可作为生产冷启动评分依据。" +
                        "正式冷启动请安装非调试 R8 benchmark 包，通过 tools/performance/collect_cold_anim.py 执行外部 ADB am force-stop（不清数据）配对采集。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "设备指纹：${Build.FINGERPRINT}\n刷新率：${"%.1f".format(refreshHz)} Hz · 动画缩放：${"%.2f".format(animScale)}x\n" +
                        "应用内触发一律归类为 warm 预览（force_stopped=false）",
                    style = MaterialTheme.typography.bodySmall,
                )
                HorizontalDivider()
                for (sc in ColdAnimPerfCollector.REQUIRED_SCENARIOS) {
                    val coldN = status.coldCounts[sc] ?: 0
                    val warmN = status.warmCounts[sc] ?: 0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sc, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            Text("ADB冷 $coldN/10 · 暖预览 $warmN", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onRunLocalScenario(sc)
                            },
                            modifier = Modifier.testTag("perf_run_$sc"),
                        ) {
                            Text("暖测1次")
                        }
                    }
                }
                HorizontalDivider()
                OutlinedButton(
                    onClick = { exportLauncher.launch("warm_debug_preview_trials.json") },
                    modifier = Modifier.fillMaxWidth().testTag("perf_export_warm"),
                ) {
                    Text("导出暖预览 JSON（非生产）")
                }
                if (status.lastMessage.isNotBlank() || exportNotice.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        exportNotice.ifBlank { status.lastMessage },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    ColdAnimPerfCollector.clearAllRecordedTrials(context)
                    exportNotice = "已清空本地性能记录"
                },
                modifier = Modifier.testTag("perf_clear_records"),
            ) {
                Text("清空记录")
            }
        },
    )
}
