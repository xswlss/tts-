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

export interface ColabUsageStatus {
  available: boolean;
  balanceUnits: number | null;
  usageRatePerHr: number | null;
  activeAssignments: number;
  dispatcherBusy: boolean;
  activeJobId: string | null;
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

  async getUsageStatus(): Promise<ColabUsageStatus> {
    try {
      const out = await this.runColab(["usage"], 30_000);
      const balMatch = out.match(/Current balance:\s*([0-9.]+)/i);
      const rateMatch = out.match(/Usage rate:\s*([0-9.]+)/i);
      const activeMatch = out.match(/Active assignments:\s*(\d+)/i);
      return {
        available: true,
        balanceUnits: balMatch ? Number(balMatch[1]) : null,
        usageRatePerHr: rateMatch ? Number(rateMatch[1]) : null,
        activeAssignments: activeMatch ? Number(activeMatch[1]) : 0,
        dispatcherBusy: this.busy,
        activeJobId: this.activeJobId,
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
        error: err?.message ?? String(err),
      };
    }
  }

  async forceStopAll(): Promise<{ ok: boolean; output: string }> {
    this.stopRequested = true;
    try {
      const out = await this.runColab(["stop", "--all"], 45_000);
      console.log("[ColabDispatcher] forceStopAll:", out);
      return { ok: true, output: out };
    } catch (err: any) {
      return { ok: false, output: err?.message ?? String(err) };
    }
  }

  /**
   * Anti-CU-burn watchdog: if VPS has no active synthesis job running,
   * verify Colab has 0 active GPU assignments; if any orphaned VM exists, stop it immediately.
   */
  async runWatchdogCheck(): Promise<void> {
    if (this.busy) return;
    const st = await this.getUsageStatus();
    if (st.available && st.activeAssignments > 0) {
      console.warn(
        `[ColabWatchdog] Detected ${st.activeAssignments} orphaned Colab assignment(s) while idle! Auto-stopping to prevent CU burn...`
      );
      await this.forceStopAll();
    }
  }

  triggerQueueProcessing(): void {
    if (this.busy) return;
    setImmediate(() => {
      this.processPendingJobs().catch((err) => {
        console.error("[ColabDispatcher] Queue error:", err?.message ?? err);
      });
    });
  }

  private async processPendingJobs(): Promise<void> {
    if (this.busy) return;
    const pending = this.audioJobs
      .listJobs(50)
      .filter((j) => j.status === "pending")
      .sort((a, b) => a.createdAt - b.createdAt);
    if (pending.length === 0) return;

    this.busy = true;
    this.stopRequested = false;
    const startTs = Date.now();
    let sessionCreated = false;

    try {
      // Ensure clean slate before booting GPU
      await this.runColab(["stop", "--all"], 30_000).catch(() => {});

      console.log(`[ColabDispatcher] Booting ephemeral Colab T4 session '${SESSION_NAME}' for ${pending.length} pending job(s)...`);
      await this.runColab(["new", "--gpu", "T4", "-s", SESSION_NAME], 180_000);
      sessionCreated = true;

      // Bootstrap CosyVoice 2 environment once per session
      console.log("[ColabDispatcher] Installing CosyVoice 2 & downloading weights on T4...");
      await this.runColab(["exec", "-s", SESSION_NAME, "--timeout", "600", "-f", path.join(WORKER_DIR, "setup_env.py")], 660_000);
      // Restart kernel so freshly installed transformers==4.51.3 is cleanly loaded
      await this.runColab(["restart-kernel", "-s", SESSION_NAME], 60_000);

      // Optional custom reference audio if present on VPS
      const localRef = path.join(this.booksDir, "voices", "sweet_girl_v1", "ref.wav");
      if (fs.existsSync(localRef)) {
        await this.runColab(["upload", "-s", SESSION_NAME, localRef, "/content/ref_16k.wav"], 60_000);
      }

      for (const job of pending) {
        if (this.stopRequested || Date.now() - startTs > MAX_JOB_MS) {
          this.audioJobs.updateFromHeartbeat(job.jobId, {
            status: "failed",
            error: this.stopRequested ? "用户已手动停止 Colab 显卡" : "已达到单次任务预算时长上限，已自动关机防空烧",
          });
          break;
        }

        this.activeJobId = job.jobId;
        this.audioJobs.updateFromHeartbeat(job.jobId, {
          status: "running",
          completedChapters: 0,
        });

        try {
          const book = this.store.getBook(job.bookId);
          if (!book) throw new Error(`未找到书籍 ${job.bookId}`);
          await this.cloudStorage.ensureBookLocal(book, this.store);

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
                }),
                "utf8"
              );

              await this.runColab(["upload", "-s", SESSION_NAME, tmpIn, "/content/ch_in.json"], 60_000);
              const execOut = await this.runColab(
                ["exec", "-s", SESSION_NAME, "--timeout", "900", "-f", path.join(WORKER_DIR, "synth_one_chapter.py")],
                1800_000
              );
              console.log(`[ColabDispatcher] ch[${chIdx}] output:`, execOut.slice(-400));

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
    } catch (outerErr: any) {
      console.error("[ColabDispatcher] Session error:", outerErr?.message ?? outerErr);
      for (const job of pending) {
        const cur = this.audioJobs.getJob(job.jobId);
        if (cur && (cur.status === "pending" || cur.status === "running")) {
          this.audioJobs.updateFromHeartbeat(job.jobId, {
            status: "failed",
            error: outerErr?.message ?? String(outerErr),
          });
        }
      }
    } finally {
      this.activeJobId = null;
      if (sessionCreated) {
        console.log(`[ColabDispatcher] Releasing Colab T4 session '${SESSION_NAME}'...`);
        await this.runColab(["stop", "-s", SESSION_NAME], 45_000).catch(async () => {
          await this.runColab(["stop", "--all"], 45_000).catch(() => {});
        });
      }
      this.busy = false;
    }
  }
}
