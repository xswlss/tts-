# Android 冷启动动画性能评分协议与冻结公式 (`v5-cold-anim-frozen-v1`)

本工具用于将 Android V4 基线与迭代候选版本在真实冷启动动画场景下进行可复现、确定性的 0–100 分对比评估，遵循「更流畅、资源占用更低则得分更高」原则。

## 1. 采样协议与硬性约束（Scorer `1.1.0` 预实测校验冻结）

> **公式冻结声明**：`scorer.py` 从 `1.0.0` 升级至 `1.1.0` **仅加固输入校验与门禁标记**（在任何真实硬件实测前冻结），数学评分公式 `FORMULA_ID = "v5-cold-anim-frozen-v1"`、权重、子分、CI95 与护栏阈值 **100% 保持原样未改**；同时向后兼容 `schema_version = "1.0"` 与 `"1.1"`。

- **真实数据源**：仅接受 `android_framemetrics`、`android_perfetto`、`android_emulator_framemetrics`、`android_emulator_perfetto`。严禁在正常评审中使用 `synthetic_fixture` 或 `is_synthetic=true`（仅单元测试可通过 `--fixture` 开启，且输出明确标记 `valid_for_production_decision: false`）。
- **环境严格对齐**：基线与候选必须完全匹配 `build_profile`、`environment_tier`（严禁混用 `production` 与 `proxy`）、`device_fingerprint`、`refresh_rate_hz`、`fixture_id`、`launch_mode` 与 `measurement_source`。
- **生产决策资格（`valid_for_production_decision`）**：仅当非 `--fixture` 模式、且 `environment_tier == "production"`、且 `build_profile` 不含 `debug` / `preview`（例如非调试 R8 `benchmark-release`）时才为 `true`；`proxy` 模拟器与 `debug` 预览数据一律标记 `false`。
- **真冷启动与全链路覆盖**：`launch_mode` 必须为 `cold`，且每次试验必须满足 `force_stopped=true` 与 `measured_launch_through_gesture=true`（覆盖从冷启动到动画手势完成全过程）。
- **必测场景与配对样本**：必须包含全部 5 个必测场景（`book_detail`、`read_3d`、`listen_swipe`、`search_back`、`player_expand`），每个场景至少 `10` 次有效重复配对试验（`trial_id` 在场景内唯一且基线/候选集合一致），每轮帧样本数须在 `[5, 10000]` 合理区间内。
- **输入合法性与反作弊校验**：严格拒绝 `NaN`、`Infinity`、负数、`process_cpu_ms <= 0`、缺失字段、非法/未知数据源与重复 `trial_id`。若试验提供 `transition_completed` 则必须为 `true`；若提供 `actual_animation_duration_ms` 则必须在 `[0.65x, 4.0x] * expected_animation_duration_ms` 合理区间内。
- **功能与质量门禁**：候选版本不得修改动画时长（`expected_animation_duration_ms` 须与基线一致，`animation_duration_scale == 1.0`），不得关闭动效或丢失转场（`motion_enabled=true`、`transitions_intact=true`），且必须通过 `unit_tests_passed >= 257`、`unit_tests_failed == 0`、`visual_semantic_gates_passed=true` 与 `quality_gates_verified=true`。

## 2. 输入 JSON 数据结构

```json
{
  "schema_version": "1.1",
  "run_id": "v4-baseline",
  "build_profile": "benchmark-release",
  "environment_tier": "production",
  "device_fingerprint": "google/husky/husky:14/...",
  "refresh_rate_hz": 60.0,
  "fixture_id": "v5-cold-anim-fixture-v1",
  "launch_mode": "cold",
  "measurement_source": "android_framemetrics",
  "is_synthetic": false,
  "quality_gates": {
    "animation_duration_scale": 1.0,
    "motion_enabled": true,
    "transitions_intact": true,
    "unit_tests_passed": 260,
    "unit_tests_failed": 0,
    "visual_semantic_gates_passed": true,
    "quality_gates_verified": true
  },
  "scenarios": {
    "book_detail": {
      "expected_animation_duration_ms": 350.0,
      "trials": [
        {
          "trial_id": "book_detail_t00",
          "force_stopped": true,
          "measured_launch_through_gesture": true,
          "frame_durations_ms": [11.2, 12.4, 13.1, 12.8, 14.0],
          "total_frames_displayed": 5,
          "dropped_deadline_frames": 0,
          "first_presented_response_ms": 120.0,
          "launch_readiness_ms": 420.0,
          "process_cpu_ms": 180.0,
          "peak_pss_mb": 160.0
        }
      ]
    }
  }
}
```

注：`total_frames_displayed` 与 `dropped_deadline_frames` 为平台提供的真实显示/超时掉帧证据（可选但须成对提供）；若提供，掉帧率取 `max(计算掉帧率, 平台报告掉帧率)`。

## 3. 冻结评分公式（0–100，确定性单调有界）

设刷新周期 $T = 1000 / \text{refresh\_rate\_hz}$ (ms)。对每个必测场景取配对试验均值计算四项子分（0–100）：

1. **帧流畅度 `S_smooth`（权重 50%）**：
   - 掉帧率分：$S_{\text{miss}} = 100 \cdot e^{-4.0 \cdot \text{miss\_rate}}$
   - 归一化帧耗时（$r = d / T$）：
     - $S_{p95} = 100 \cdot e^{-(1.5 \cdot \max(0, r_{p95}-1) + 0.10 \cdot r_{p95})}$
     - $S_{p99} = 100 \cdot e^{-(1.0 \cdot \max(0, r_{p99}-1) + 0.08 \cdot r_{p99})}$
     - $S_{\text{worst}} = 100 \cdot e^{-(0.6 \cdot \max(0, r_{\text{worst}}-1) + 0.05 \cdot r_{\text{worst}})}$
   - $S_{\text{smooth}} = 0.40 S_{\text{miss}} + 0.25 S_{p95} + 0.20 S_{p99} + 0.15 S_{\text{worst}}$
2. **首帧响应与启动就绪 `S_lat`（权重 25%）**：
   - $S_{\text{lat}} = 0.55 \cdot 100 e^{-t_{\text{resp}}/300} + 0.45 \cdot 100 e^{-t_{\text{launch}}/800}$
3. **相对基线 CPU `S_cpu`（权重 15%）** 与 **相对基线峰值内存 `S_mem`（权重 10%）**：
   - $S_{\text{rel}}(\rho) = \frac{100}{1 + \frac{1}{3}\rho^2}$，其中 $\rho = \text{candidate} / \text{baseline}$（基线处 $\rho=1 \Rightarrow 75.0$ 分，越低越高，严格有界于 $(0, 100]$）。
4. **反作弊护栏（严禁以省资源抵消卡顿退化）**：
   - 若某场景候选 `S_smooth < 基线 S_smooth`，则该场景 `S_cpu` 与 `S_mem` 封顶不超过基线分（`resource_bonus_blocked=true`），确保降低 CPU/内存绝不会抵消帧率退化。
   - 若任一场景或总体流畅度下降超过 `2.0` 分、掉帧率上升超过 `1.5%`、p99 周期比上升超过 `0.15x` 或最差帧周期比上升超过 `0.30x`，触发 `rejected_jank_regression`。
5. **总分与保守判定**：
   - 5 个必测场景等权平均（各 20%）。基于配对试验差值计算 95% 置信区间半宽 `ci95_half_width`。
   - `improved`：无卡顿护栏触发、总分提升 $\ge \max(1.5, \text{CI}_{95})$ 且无单场景退化超过 `-1.0` 分；
   - `regressed`：总分下降 $\ge \max(1.0, \text{CI}_{95})$；否则为 `neutral_within_noise`。

## 4. CLI 用法与退出码

```bash
python3 scorer.py baseline.json candidate.json
python3 scorer.py fixture_base.json fixture_cand.json --fixture  # 仅限单元测试
```

- 退出码 `0`：校验通过并输出结构化评分 JSON。
- 退出码 `2`：数据校验、环境匹配或质量门禁失败（输出结构化错误 JSON）。
- 退出码 `1`：命令行参数、文件读写或 JSON 语法错误（输出结构化错误 JSON）。
