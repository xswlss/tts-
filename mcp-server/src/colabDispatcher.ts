import fs from "node:fs";
import path from "node:path";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import { CloudStorageManager } from "./cloudStorage.js";
import { attachChapterAudio } from "./chapterAudio.js";
import { AudioJobManager } from "./audioJobs.js";

const execFileAsync = promisify(execFile);

const SESSION_NAME = "audiobook-tts";
const COLAB_BIN = process.env.COLAB_CLI_BIN || "/usr/local/bin/colab";
const WORKER_DIR = "/opt/ai-audiobook/colab-worker";
const MAX_JOB_MS = Number(process.env.COLAB_MAX_JOB_MINUTES ?? 60) * 60 * 1000;
const IDLE_SHUTDOWN_MS = Math.max(30, Number(process.env.COLAB_IDLE_SHUTDOWN_SECONDS ?? 180)) * 1000;
const FAST2X_CHAR_THRESHOLD = Math.max(300, Number(process.env.COLAB_FAST2X_CHAR_THRESHOLD ?? 800));
const VLLM_CHAR_THRESHOLD = Math.max(2000, Number(process.env.COLAB_VLLM_CHAR_THRESHOLD ?? 8000));

// Empirically measured on Colab T4 (1.32 CU/hr):
// - fast_1x (single worker): ~1.78 CU/hr audio (RTF ~1.35)
// - fast_2x (dual-process parallel): ~1.08 CU/hr audio (RTF ~0.82)
// - vllm (long-batch accelerated): ~0.55 CU/hr audio (RTF ~0.40)
const CU_PER_AUDIO_HOUR_FAST = 1.08;
const CU_PER_AUDIO_HOUR_VLLM = 0.55;

type EngineTier = "fast_1x" | "fast_2x" | "vllm";
const TIER_RANK: Record<EngineTier, number> = { fast_1x: 1, fast_2x: 2, vllm: 3 };

export interface ColabUsageStatus {
  available: boolean;
  balanceUnits: number | null;
  usageRatePerHr: number | null;
  activeAssignments: number;
  dispatcherBusy: boolean;
  activeJobId: string | null;
  warmSessionActive: boolean;
  idleShutdownAt: number | null;
  activeEngineMode: EngineTier | null;
  fast2xCharThreshold: number;
  vllmCharThreshold: number;
  estimatedHoursFast: number | null;
  estimatedHoursVllm: number | null;
  rawOutput?: string;
  error?: string;
}

export class ColabHeadlessDispatcher {
  private readonly store: JsonStore;
  private readonly scanner: LocalLibraryScanner;
  private readonly cloudStorage: CloudStorageManager;
  private readonly audioJobs: AudioJobManager;
  private readonly booksDir: string;
  private busy = false;
  private activeJobId: string | null = null;
  private stopRequested = false;

  // Hot-reuse state (keeps T4 warm for IDLE_SHUTDOWN_MS after a batch completes)
  private warmSessionActive = false;
  private warmSessionEngine: EngineTier | null = null;
  private idleShutdownAt: number | null = null;
  private idleTimer: NodeJS.Timeout | null = null;

  constructor(
    store: JsonStore,
    scanner: LocalLibraryScanner,
    cloudStorage: CloudStorageManager,
    audioJobs: AudioJobManager,
    booksDir: string
  ) {
    this.store = store;
    this.scanner = scanner;
    this.cloudStorage = cloudStorage;
    this.audioJobs = audioJobs;
    this.booksDir = booksDir;
  }

  private async runColab(args: string[], timeoutMs = 600_000): Promise<string> {
    const { stdout, stderr } = await execFileAsync(COLAB_BIN, args, {
      timeout: timeoutMs,
      maxBuffer: 16 * 1024 * 1024,
      env: { ...process.env, HOME: process.env.HOME || "/root" },
    });
    return `${stdout || ""}\n${stderr || ""}`.trim();
  }

  private clearIdleTimer(): void {
    if (this.idleTimer) {
      clearTimeout(this.idleTimer);
      this.idleTimer = null;
    }
    this.idleShutdownAt = null;
  }

  private scheduleIdleShutdown(): void {
    this.clearIdleTimer();
    if (!this.warmSessionActive) return;
    this.idleShutdownAt = Date.now() + IDLE_SHUTDOWN_MS;
    console.log(
      `[ColabDispatcher] Hot-standby enabled: keeping T4 warm for ${Math.round(IDLE_SHUTDOWN_MS / 1000)}s for instant reuse...`
    );
    this.idleTimer = setTimeout(() => {
      this.idleTimer = null;
      this.idleShutdownAt = null;
      if (this.busy) return;
      console.log("[ColabDispatcher] Hot-standby expired with no new jobs; releasing Colab T4...");
      this.warmSessionActive = false;
      this.warmSessionEngine = null;
      this.runColab(["stop", "-s", SESSION_NAME], 45_000)
        .catch(() => this.runColab(["stop", "--all"], 45_000).catch(() => {}));
    }, IDLE_SHUTDOWN_MS);
    this.idleTimer.unref();
  }

  async getUsageStatus(): Promise<ColabUsageStatus> {
    try {
      const out = await this.runColab(["usage"], 30_000);
      const balMatch = out.match(/Current balance:\s*([0-9.]+)/i);
      const rateMatch = out.match(/Usage rate:\s*([0-9.]+)/i);
      const activeMatch = out.match(/Active assignments:\s*(\d+)/i);
      const balanceUnits = balMatch ? Number(balMatch[1]) : null;
      const activeAssignments = activeMatch ? Number(activeMatch[1]) : 0;
      if (activeAssignments === 0 && !this.busy) {
        this.warmSessionActive = false;
        this.warmSessionEngine = null;
        this.clearIdleTimer();
      }
      return {
        available: true,
        balanceUnits,
        usageRatePerHr: rateMatch ? Number(rateMatch[1]) : null,
        activeAssignments,
        dispatcherBusy: this.busy,
        activeJobId: this.activeJobId,
        warmSessionActive: this.warmSessionActive,
        idleShutdownAt: this.idleShutdownAt,
        activeEngineMode: this.warmSessionEngine,
        fast2xCharThreshold: FAST2X_CHAR_THRESHOLD,
        vllmCharThreshold: VLLM_CHAR_THRESHOLD,
        estimatedHoursFast:
          balanceUnits !== null ? Number((balanceUnits / CU_PER_AUDIO_HOUR_FAST).toFixed(1)) : null,
        estimatedHoursVllm:
          balanceUnits !== null ? Number((balanceUnits / CU_PER_AUDIO_HOUR_VLLM).toFixed(1)) : null,
        rawOutput: out,
      };
    } catch (err: any) {
      return {
        available: false,
        balanceUnits: null,
        usageRatePerHr: null,
        activeAssignments: 0,
        dispatcherBusy: this.busy,
        activeJobId: this.activeJobId,
        warmSessionActive: this.warmSessionActive,
        idleShutdownAt: this.idleShutdownAt,
        activeEngineMode: this.warmSessionEngine,
        fast2xCharThreshold: FAST2X_CHAR_THRESHOLD,
        vllmCharThreshold: VLLM_CHAR_THRESHOLD,
        estimatedHoursFast: null,
        estimatedHoursVllm: null,
        error: err?.message ?? String(err),
      };
    }
  }

  async forceStopAll(): Promise<{ ok: boolean; cancelledJobs: number; output: string }> {
    this.stopRequested = true;
    this.clearIdleTimer();
    this.warmSessionActive = false;
    this.warmSessionEngine = null;
    const cancelledJobs = this.audioJobs.cancelActiveJobs("用户已手动紧急断开并释放 Colab 显卡");
    try {
      const out = await this.runColab(["stop", "--all"], 45_000);
      console.log("[ColabDispatcher] forceStopAll:", out);
      return { ok: true, cancelledJobs, output: out };
    } catch (err: any) {
      return { ok: false, cancelledJobs, output: err?.message ?? String(err) };
    }
  }

  /**
   * Anti-CU-burn watchdog: if VPS has no active synthesis job and is not in a valid
   * hot-standby window, immediately kill any orphaned Colab GPU assignments.
   */
  async runWatchdogCheck(): Promise<void> {
    if (this.busy) return;
    if (this.warmSessionActive && this.idleShutdownAt && Date.now() < this.idleShutdownAt) {
      return;
    }
    const st = await this.getUsageStatus();
    if (st.available && st.activeAssignments > 0) {
      console.warn(
        `[ColabWatchdog] Detected ${st.activeAssignments} orphaned Colab assignment(s) while idle! Auto-stopping to prevent CU burn...`
      );
      await this.forceStopAll();
    }
  }

  triggerQueueProcessing(): void {
    this.clearIdleTimer();
    if (this.busy) return;
    setImmediate(() => {
      this.processPendingJobs().catch((err) => {
        console.error("[ColabDispatcher] Queue error:", err?.message ?? err);
      });
    });
  }

  private async ensureWarmSession(desiredEngine: EngineTier): Promise<EngineTier> {
    // Hot-reuse rule: if warm session rank >= desiredEngine rank, reuse with 0s cold boot!
    if (
      this.warmSessionActive &&
      this.warmSessionEngine &&
      TIER_RANK[this.warmSessionEngine] >= TIER_RANK[desiredEngine]
    ) {
      try {
        await this.runColab(["ls", "-s", SESSION_NAME], 20_000);
        console.log(
          `[ColabDispatcher] Reusing warm Colab T4 session (${this.warmSessionEngine} >= ${desiredEngine}) — 0s cold boot!`
        );
        return this.warmSessionEngine;
      } catch {
        console.log("[ColabDispatcher] Warm session unreachable, reprovisioning...");
        this.warmSessionActive = false;
        this.warmSessionEngine = null;
      }
    }

    await this.runColab(["stop", "--all"], 30_000).catch(() => {});
    console.log(`[ColabDispatcher] Booting ephemeral Colab T4 session '${SESSION_NAME}' (engine=${desiredEngine})...`);
    await this.runColab(["new", "--gpu", "T4", "-s", SESSION_NAME], 180_000);

    // Upload rclone.conf ephemerally so Colab can pull/save 5 TB Google Drive snapshot bundles at 300 MB/s
    const rcloneConf = path.join(process.env.HOME || "/root", ".config", "rclone", "rclone.conf");
    if (fs.existsSync(rcloneConf)) {
      await this.runColab(["upload", "-s", SESSION_NAME, rcloneConf, "/tmp/rclone.conf"], 30_000).catch(() => {});
    }

    console.log(`[ColabDispatcher] Bootstrapping CosyVoice 2 environment (mode=${desiredEngine})...`);
    await this.runColab(
      [
        "exec",
        "-s",
        SESSION_NAME,
        "--timeout",
        "600",
        "--env",
        `COLAB_ENGINE_MODE=${desiredEngine}`,
        "-f",
        path.join(WORKER_DIR, "setup_env.py"),
      ],
      660_000
    );
    await this.runColab(["restart-kernel", "-s", SESSION_NAME], 60_000);

    const localRef = path.join(this.booksDir, "voices", "sweet_girl_v1", "ref.wav");
    if (fs.existsSync(localRef)) {
      await this.runColab(["upload", "-s", SESSION_NAME, localRef, "/content/ref_16k.wav"], 60_000);
    }

    this.warmSessionActive = true;
    this.warmSessionEngine = desiredEngine;
    return desiredEngine;
  }

  private async processPendingJobs(): Promise<void> {
    if (this.busy) return;
    this.busy = true;
    this.stopRequested = false;
    const startTs = Date.now();

    try {
      while (!this.stopRequested) {
        const pending = this.audioJobs
          .listJobs(50)
          .filter((j) => j.status === "pending")
          .sort((a, b) => a.createdAt - b.createdAt);
        if (pending.length === 0) break;

        const job = pending[0];
        if (Date.now() - startTs > MAX_JOB_MS) {
          this.audioJobs.updateFromHeartbeat(job.jobId, {
            status: "failed",
            error: "已达到单次预算时长上限，已自动关机防空烧",
          });
          break;
        }

        this.activeJobId = job.jobId;
        try {
          const book = this.store.getBook(job.bookId);
          if (!book) throw new Error(`未找到书籍 ${job.bookId}`);
          await this.cloudStorage.ensureBookLocal(book, this.store);

          // Compute exact total character count for smart auto engine routing
          let totalChars = 0;
          for (let i = job.chapterStart; i <= job.chapterEnd; i++) {
            const ch = this.scanner.getLocalChapterContent(book, i);
            if (ch?.content) totalChars += ch.content.length;
          }
          const pref = job.enginePreference ?? "auto";
          let desiredEngine: EngineTier =
            pref === "vllm"
              ? "vllm"
              : pref === "fast_1x"
                ? "fast_1x"
                : pref === "fast_2x"
                  ? "fast_2x"
                  : totalChars >= VLLM_CHAR_THRESHOLD
                    ? "vllm"
                    : totalChars >= FAST2X_CHAR_THRESHOLD
                      ? "fast_2x"
                      : "fast_1x";

          const resolvedEngine = await this.ensureWarmSession(desiredEngine);
          const engineLabel =
            resolvedEngine === "vllm"
              ? "vLLM 长任务加速"
              : resolvedEngine === "fast_2x"
                ? "双进程并行"
                : "单进程秒启";

          this.audioJobs.updateFromHeartbeat(job.jobId, {
            status: "running",
            completedChapters: 0,
            resolvedEngine,
            estimatedChars: totalChars,
            currentChapterTitle: `已就绪 (${engineLabel})...`,
          });

          let completed = 0;
          for (let chIdx = job.chapterStart; chIdx <= job.chapterEnd; chIdx++) {
            if (this.stopRequested || Date.now() - startTs > MAX_JOB_MS) {
              throw new Error(this.stopRequested ? "用户已手动停止" : "达到单次最大时长上限，安全停止");
            }

            const ch = this.scanner.getLocalChapterContent(book, chIdx);
            if (!ch || !ch.content.trim()) {
              completed++;
              this.audioJobs.updateFromHeartbeat(job.jobId, {
                status: "running",
                completedChapters: completed,
                currentChapterIndex: chIdx,
                currentChapterTitle: ch?.title ?? `第 ${chIdx + 1} 章`,
              });
              continue;
            }

            const existing = this.store.getChapterAudio(book.id, chIdx);
            if (existing && existing.cloudAudioPath) {
              completed++;
              this.audioJobs.updateFromHeartbeat(job.jobId, {
                status: "running",
                completedChapters: completed,
                currentChapterIndex: chIdx,
                currentChapterTitle: ch.title,
              });
              continue;
            }

            this.audioJobs.updateFromHeartbeat(job.jobId, {
              status: "running",
              completedChapters: completed,
              currentChapterIndex: chIdx,
              currentChapterTitle: `压制中: ${ch.title}`,
            });

            const tmpIn = `/tmp/colab_in_${job.jobId}_${chIdx}.json`;
            const tmpOgg = `/tmp/colab_out_${job.jobId}_${chIdx}.ogg`;
            const tmpCues = `/tmp/colab_out_${job.jobId}_${chIdx}.cues.json`;

            try {
              fs.writeFileSync(
                tmpIn,
                JSON.stringify({
                  bookId: book.id,
                  chapterIndex: chIdx,
                  chapterTitle: ch.title,
                  content: ch.content,
                  voiceLabel: job.voiceLabel,
                  engineMode: resolvedEngine,
                }),
                "utf8"
              );

              await this.runColab(["upload", "-s", SESSION_NAME, tmpIn, "/content/ch_in.json"], 60_000);
              const execOut = await this.runColab(
                [
                  "exec",
                  "-s",
                  SESSION_NAME,
                  "--timeout",
                  "900",
                  "--env",
                  `COLAB_ENGINE_MODE=${resolvedEngine}`,
                  "-f",
                  path.join(WORKER_DIR, "synth_one_chapter.py"),
                ],
                1800_000
              );
              console.log(`[ColabDispatcher] ch[${chIdx}] (${resolvedEngine}) output:`, execOut.slice(-300));

              await this.runColab(["download", "-s", SESSION_NAME, "/content/ch_out.ogg", tmpOgg], 120_000);
              await this.runColab(["download", "-s", SESSION_NAME, "/content/ch_out.cues.json", tmpCues], 60_000);

              const cuesMeta = JSON.parse(fs.readFileSync(tmpCues, "utf8"));
              await attachChapterAudio(this.store, this.scanner, this.cloudStorage, this.booksDir, {
                bookId: book.id,
                chapterIndex: chIdx,
                chapterTitle: ch.title,
                serverFilePath: tmpOgg,
                mimeType: "audio/ogg",
                durationMs: typeof cuesMeta?.durationMs === "number" ? cuesMeta.durationMs : undefined,
                voiceLabel: job.voiceLabel,
                cues: Array.isArray(cuesMeta?.cues) ? cuesMeta.cues : undefined,
              });

              completed++;
              this.audioJobs.updateFromHeartbeat(job.jobId, {
                status: "running",
                completedChapters: completed,
                currentChapterIndex: chIdx,
                currentChapterTitle: ch.title,
              });
            } finally {
              for (const f of [tmpIn, tmpOgg, tmpCues]) {
                try { if (fs.existsSync(f)) fs.unlinkSync(f); } catch { /* ignore */ }
              }
            }
          }

          this.audioJobs.updateFromHeartbeat(job.jobId, {
            status: "completed",
            completedChapters: completed,
          });
          console.log(`[ColabDispatcher] Job ${job.jobId} completed (${completed} chapters)!`);
        } catch (jobErr: any) {
          console.error(`[ColabDispatcher] Job ${job.jobId} failed:`, jobErr?.message ?? jobErr);
          this.audioJobs.updateFromHeartbeat(job.jobId, {
            status: "failed",
            error: jobErr?.message ?? String(jobErr),
          });
        }
      }
    } finally {
      this.activeJobId = null;
      this.busy = false;
      if (this.stopRequested) {
        this.warmSessionActive = false;
        this.warmSessionEngine = null;
        await this.runColab(["stop", "--all"], 45_000).catch(() => {});
      } else if (this.warmSessionActive) {
        // Keep T4 warm for 3 minutes for 0s cold-start reuse, then auto-stop!
        this.scheduleIdleShutdown();
      }
    }
  }
}
