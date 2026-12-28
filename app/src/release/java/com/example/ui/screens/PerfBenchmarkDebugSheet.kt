package com.example.ui.screens

import androidx.compose.runtime.Composable

@Composable
internal fun PerfBenchmarkDebugDialog(
    onDismiss: () -> Unit,
    onRunLocalScenario: (scenario: String) -> Unit,
) {
    // No-op in non-debug builds.
}
