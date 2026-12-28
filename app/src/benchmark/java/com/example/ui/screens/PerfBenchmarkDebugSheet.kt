package com.example.ui.screens

import androidx.compose.runtime.Composable

@Composable
internal fun PerfBenchmarkDebugDialog(
    onDismiss: () -> Unit,
    onRunLocalScenario: (scenario: String) -> Unit,
) {
    // No-op in benchmark buildType (formal benchmarks run exclusively via external ADB harness).
}
