# 四档动态费率调度升级完成报告（2026-12-21 实测闭环）

## 实测对比结果（真实 Colab 账户基准）

| 档位 | 实测费率 | 实测稳态 RTF | 实测显存 | 每小时音频 CU 成本 | 说明 |
| --- | --- | --- | --- | --- | --- |
| **`t4_vllm`** (`py3.11 + torch 2.7.0 + vllm==0.9.0`) | **`1.32 CU/hr`** | **`0.422`** | **`4,721 / 15,360 MiB`** | **`0.557 CU/hr`** | **最优冠军档**（58.9 tok/s；比 `t4_2x` 快近 2×，比 `l4_4x` 便宜 2.43×） |
| `t4_2x` (`2× FP16`) | `1.32 CU/hr` | `~0.82`（先验） | `~6.5 / 15 GB` | `~1.08 CU/hr` | 零依赖风险稳健备胎 |
| **`l4_4x`** (`4× BF16`) | **`2.73 CU/hr`** | **`0.495`** | **`17,330 / 23,034 MiB`** | **`1.352 CU/hr`** | 到卡 32s（错峰），但当前费率高于 T4 2.07×，自动路由将优先选 `t4_vllm` |
| `t4_1x` (`1× FP16`) | `1.32 CU/hr` | `~1.35`（先验） | `~3.5 / 15 GB` | `~1.78 CU/hr` | 极短单（`< 800` 字或 `≤ 4` 切片）秒启 |

> 关键发现：`l4_4x` 稳态成本（`1.352 CU/audio hr`）是 `t4_vllm`（`0.557 CU/audio hr`）的 **2.43 倍**。因此动态 CU 调度 + 开机 5s 高价熔断会在平时自动优先使用 `t4_vllm`，避免被 L4 高费率背刺。

## Google Drive 双快照（已校验）
- `gdrive:ai-audiobook/cache/cosyvoice2_model_code.tar.zst`：`4,341,269,519 bytes`（公共模型底座）
- `gdrive:ai-audiobook/cache/cosyvoice2_vllm_py311_bundle.tar.zst`：`4,267,957,538 bytes`（`uv` Python 3.11 + `torch 2.7.0+cu126` + `vllm==0.9.0` + `pyarrow==18.1.0` + `setuptools<80` + `CosyVoice2` 依赖；纯 Python Drive v3 续传上传 129.5s）

## 关键排障与根治
1. **`rclone` 二进制触发 Colab 断连**：对照实验确认在 Colab 内运行 `rclone` 会在 15–30s 内触发断连 / `404/401` 清理；已彻底替换为 **HuggingFace 直拉**（T4 36s / L4 17s）+ **纯 Python Google Drive v3 API**（零 `rclone` 二进制）。
2. **`colab exec` ~95s WebSocket 断连**：切换为持久 **`colab ssh`** 通道（`runColabSsh`），实测稳跑 **9m50s 零掉线**。
3. **`vllm==0.9.0` 三个上游坑点已修复**：
   - `pyarrow==18.1.0`（适配 `numpy<2`）
   - `setuptools<80`（提供 `pkg_resources`）
   - `ModelRegistry.register_model("CosyVoice2ForCausalLM", CosyVoice2ForCausalLM)`（在 `synth_one_chapter.py` `_vllm_worker.py` 内注册）
   - HuggingFace 下载 `ignore_patterns` 不得排除 `*.txt`（需保留 `merges.txt`）。

## 当前部署与算力状态
- VPS `ai-audiobook-mcp.service`：`active`，已部署 `colab ssh` 调度器与纯 Python Drive Worker。
- 遥测表 `/opt/ai-audiobook/data/colab-telemetry.json`：已写入上述实测费率、RTF 与 `vllmCacheReady: true`。
- Android 客户端：核心逻辑与接口已合并推送 GitHub `origin/main`（`v20104.0` 已发布），最新兜底值同步提交。
- Colab 余额：**`196.62 CU`**，费率 **`0.00/hr`**，活跃会话 **`0`**（全流程总计仅耗 `0.74 CU`）。
