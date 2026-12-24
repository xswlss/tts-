import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { CloudStorageManager } from "./cloudStorage.js";

const execFileAsync = promisify(execFile);

export type AudioJobStatus = "pending" | "running" | "completed" | "failed" | "stalled";
export type AudioEnginePreference =
  | "auto"
  | "t4_1x"
  | "t4_2x"
  | "t4_vllm"
  | "l4_4x"
  | "fast_1x"
  | "fast_2x"
  | "vllm";
export type ResolvedAudioEngine = "t4_1x" | "t4_2x" | "t4_vllm" | "l4_4x" | "fast_1x" | "fast_2x" | "vllm";

export interface AudioSynthJob {
  jobId: string;
  bookId: string;
  bookTitle: string;
  cloudFilePath?: string;
  cloudChaptersJsonPath?: string;
  chapterStart: number;
  chapterEnd: number;
  targetChapterIndices?: number[];
  skippedExistingCount?: number;
  voiceId: string;
  voiceLabel: string;
  enginePreference?: AudioEnginePreference;
  resolvedEngine?: ResolvedAudioEngine;
  fallbackReason?: string;
  estimatedChars?: number;
  estimatedCu?: number;
  status: AudioJobStatus;
  totalChapters: number;
  completedChapters: number;
  currentChapterIndex?: number;
  currentChapterTitle?: string;
  lastHeartbeatAt?: number;
  createdAt: number;
  updatedAt: number;
  error?: string;
}

interface PersistedAudioJobsState {
  colabNotebookUrl: string;
  jobs: Record<string, AudioSynthJob>;
}

const STALLED_THRESHOLD_MS = 10 * 60 * 1000; // 10 minutes without heartbeat -> warn user to prevent CU burn

export class AudioJobManager {
  private readonly statePath: string;
  private readonly cloudStorage: CloudStorageManager;
  private state: PersistedAudioJobsState;

  constructor(dataDir: string, cloudStorage: CloudStorageManager, defaultColabUrl = "") {
    this.statePath = path.join(path.resolve(dataDir), "audio-jobs.json");
    this.cloudStorage = cloudStorage;
    this.state = {
      colabNotebookUrl: defaultColabUrl.trim(),
      jobs: {},
    };
    this.load();
  }

  private load(): void {
    try {
      if (fs.existsSync(this.statePath)) {
        const raw = JSON.parse(fs.readFileSync(this.statePath, "utf8"));
        if (raw && typeof raw === "object") {
          this.state = {
            colabNotebookUrl: typeof raw.colabNotebookUrl === "string" ? raw.colabNotebookUrl : this.state.colabNotebookUrl,
            jobs: raw.jobs && typeof raw.jobs === "object" ? raw.jobs : {},
          };
        }
      }
    } catch (err) {
      console.error("[AudioJobs] Failed to load state:", err);
    }
  }

  private save(): void {
    fs.mkdirSync(path.dirname(this.statePath), { recursive: true });
    const tmp = `${this.statePath}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(this.state, null, 2), "utf8");
    fs.renameSync(tmp, this.statePath);
  }

  getColabNotebookUrl(): string {
    return this.state.colabNotebookUrl || (process.env.COLAB_NOTEBOOK_URL ?? "").trim();
  }

  setColabNotebookUrl(url: string): string {
    this.state.colabNotebookUrl = url.trim();
    this.save();
    return this.state.colabNotebookUrl;
  }

  private withStalledCheck(job: AudioSynthJob): AudioSynthJob {
    if (job.status === "running") {
      const refTs = job.lastHeartbeatAt ?? job.updatedAt ?? job.createdAt;
      if (Date.now() - refTs > STALLED_THRESHOLD_MS) {
        return { ...job, status: "stalled" };
      }
    }
    return job;
  }

  listJobs(limit = 30): AudioSynthJob[] {
    return Object.values(this.state.jobs)
      .map((j) => this.withStalledCheck(j))
      .sort((a, b) => b.createdAt - a.createdAt)
      .slice(0, limit);
  }

  getJob(jobId: string): AudioSynthJob | undefined {
    const j = this.state.jobs[jobId];
    return j ? this.withStalledCheck(j) : undefined;
  }

  private async writeJobToDrive(relPath: string, payload: unknown): Promise<boolean> {
    const configured = await this.cloudStorage.isConfigured();
    if (!configured) return false;
    const remoteBase = this.cloudStorage.getRemoteBase();
    const tmpFile = path.join("/tmp", `audio_job_${crypto.randomBytes(6).toString("hex")}.json`);
    try {
      fs.writeFileSync(tmpFile, JSON.stringify(payload, null, 2), "utf8");
      await execFileAsync(
        "rclone",
        ["copyto", tmpFile, `${remoteBase}/${relPath.replace(/^\/+/, "")}`, "--retries", "3", "--timeout", "60s"],
        { timeout: 90_000 }
      );
      return true;
    } catch (err: any) {
      console.error(`[AudioJobs] Failed to upload ${relPath} to Drive:`, err?.message ?? err);
      return false;
    } finally {
      try {
        fs.unlinkSync(tmpFile);
      } catch {
        // ignore
      }
    }
  }

  getActiveQueuedChapters(bookId: string): Set<number> {
    const result = new Set<number>();
    for (const rawJob of Object.values(this.state.jobs)) {
      const job = this.withStalledCheck(rawJob);
      if (job.bookId !== bookId) continue;
      if (job.status !== "pending" && job.status !== "running") continue;
      if (Array.isArray(job.targetChapterIndices) && job.targetChapterIndices.length > 0) {
        for (const idx of job.targetChapterIndices) {
          result.add(idx);
        }
      } else {
        for (let i = job.chapterStart; i <= job.chapterEnd; i++) {
          result.add(i);
        }
      }
    }
    return result;
  }

  deleteJob(jobId: string): { ok: boolean; error?: string } {
    const existing = this.state.jobs[jobId];
    if (!existing) {
      return { ok: false, error: `未找到任务 ${jobId}` };
    }
    const checked = this.withStalledCheck(existing);
    if (checked.status === "running") {
      return { ok: false, error: "任务正在运行中，请先停止释放显卡后再删除记录" };
    }
    delete this.state.jobs[jobId];
    this.save();
    return { ok: true };
  }

  clearJobsByStatus(statuses: AudioJobStatus[]): number {
    const allowed = new Set<AudioJobStatus>(statuses.filter((s) => s !== "running"));
    if (allowed.size === 0) return 0;
    let removed = 0;
    for (const [id, rawJob] of Object.entries(this.state.jobs)) {
      const checked = this.withStalledCheck(rawJob);
      if (allowed.has(checked.status)) {
        delete this.state.jobs[id];
        removed++;
      }
    }
    if (removed > 0) this.save();
    return removed;
  }

  async createJob(input: {
    bookId: string;
    bookTitle: string;
    cloudFilePath?: string;
    cloudChaptersJsonPath?: string;
    chapterStart: number;
    chapterEnd: number;
    targetChapterIndices?: number[];
    skippedExistingCount?: number;
    voiceId?: string;
    voiceLabel?: string;
    enginePreference?: AudioEnginePreference;
  }): Promise<{ job: AudioSynthJob; uploadedToDrive: boolean; colabNotebookUrl: string }> {
    const cleanedTargets = Array.isArray(input.targetChapterIndices)
      ? Array.from(
          new Set(
            input.targetChapterIndices
              .map((n) => Math.floor(Number(n)))
              .filter((n) => Number.isFinite(n) && n >= 0)
          )
        ).sort((a, b) => a - b)
      : undefined;

    const start =
      cleanedTargets && cleanedTargets.length > 0
        ? cleanedTargets[0]
        : Math.max(0, Math.floor(input.chapterStart));
    const end =
      cleanedTargets && cleanedTargets.length > 0
        ? cleanedTargets[cleanedTargets.length - 1]
        : Math.max(start, Math.floor(input.chapterEnd));
    const totalChapters =
      cleanedTargets && cleanedTargets.length > 0 ? cleanedTargets.length : end - start + 1;
    const now = Date.now();
    const jobId = `job_${now}_${crypto.randomBytes(3).toString("hex")}`;

    const job: AudioSynthJob = {
      jobId,
      bookId: input.bookId,
      bookTitle: input.bookTitle,
      cloudFilePath: input.cloudFilePath,
      cloudChaptersJsonPath: input.cloudChaptersJsonPath,
      chapterStart: start,
      chapterEnd: end,
      targetChapterIndices: cleanedTargets && cleanedTargets.length > 0 ? cleanedTargets : undefined,
      skippedExistingCount: Math.max(0, Math.floor(input.skippedExistingCount ?? 0)),
      voiceId: (input.voiceId ?? "sweet_girl_v1").trim() || "sweet_girl_v1",
      voiceLabel: (input.voiceLabel ?? "甜美少女音(CosyVoice2)").trim() || "甜美少女音(CosyVoice2)",
      enginePreference: input.enginePreference ?? "auto",
      status: "pending",
      totalChapters,
      completedChapters: 0,
      createdAt: now,
      updatedAt: now,
    };

    this.state.jobs[jobId] = job;
    this.save();

    const uploadedToDrive = await this.writeJobToDrive(`jobs/pending/${jobId}.json`, job);
    return {
      job,
      uploadedToDrive,
      colabNotebookUrl: this.getColabNotebookUrl(),
    };
  }

  updateFromHeartbeat(
    jobId: string,
    patch: {
      status?: AudioJobStatus;
      completedChapters?: number;
      currentChapterIndex?: number;
      currentChapterTitle?: string;
      resolvedEngine?: ResolvedAudioEngine;
      fallbackReason?: string;
      estimatedChars?: number;
      estimatedCu?: number;
      error?: string;
    }
  ): AudioSynthJob | null {
    const job = this.state.jobs[jobId];
    if (!job) return null;
    const now = Date.now();
    if (patch.status) job.status = patch.status;
    if (typeof patch.completedChapters === "number") {
      job.completedChapters = Math.max(0, Math.min(job.totalChapters, Math.floor(patch.completedChapters)));
    }
    if (typeof patch.currentChapterIndex === "number") {
      job.currentChapterIndex = patch.currentChapterIndex;
    }
    if (typeof patch.currentChapterTitle === "string") {
      job.currentChapterTitle = patch.currentChapterTitle;
    }
    if (patch.resolvedEngine) {
      job.resolvedEngine = patch.resolvedEngine;
    }
    if (typeof patch.fallbackReason === "string") {
      job.fallbackReason = patch.fallbackReason || undefined;
    }
    if (typeof patch.estimatedChars === "number") {
      job.estimatedChars = patch.estimatedChars;
    }
    if (typeof patch.estimatedCu === "number") {
      job.estimatedCu = Number(patch.estimatedCu.toFixed(4));
    }
    if (typeof patch.error === "string") {
      job.error = patch.error;
    }
    job.lastHeartbeatAt = now;
    job.updatedAt = now;
    this.save();
    return this.withStalledCheck(job);
  }

  cancelActiveJobs(reason = "用户已手动紧急断开并释放显卡"): number {
    let count = 0;
    const now = Date.now();
    for (const job of Object.values(this.state.jobs)) {
      if (job.status === "pending" || job.status === "running" || job.status === "stalled") {
        job.status = "failed";
        job.error = reason;
        job.updatedAt = now;
        count++;
      }
    }
    if (count > 0) this.save();
    return count;
  }

  /**
   * Pulls latest status/heartbeat from Drive jobs/running & jobs/done & jobs/failed
   * so progress updates even when Colab cannot call back to VPS directly.
   */
  async refreshJobsFromDrive(): Promise<number> {
    let updated = 0;
    for (const folder of ["running", "done", "failed"] as const) {
      const files = await this.cloudStorage.listRemoteFiles(`jobs/${folder}`);
      for (const rel of files) {
        if (!rel.endsWith(".json")) continue;
        const remoteJob = await this.cloudStorage.readRemoteJson<Partial<AudioSynthJob>>(rel);
        if (!remoteJob?.jobId) continue;
        const local = this.state.jobs[remoteJob.jobId];
        if (!local) continue;
        const remoteUpdated = Number(remoteJob.updatedAt ?? 0);
        if (remoteUpdated >= local.updatedAt) {
          local.status =
            folder === "done"
              ? "completed"
              : folder === "failed"
                ? "failed"
                : (remoteJob.status ?? "running");
          if (typeof remoteJob.completedChapters === "number") {
            local.completedChapters = remoteJob.completedChapters;
          }
          if (typeof remoteJob.currentChapterIndex === "number") {
            local.currentChapterIndex = remoteJob.currentChapterIndex;
          }
          if (typeof remoteJob.currentChapterTitle === "string") {
            local.currentChapterTitle = remoteJob.currentChapterTitle;
          }
          if (typeof remoteJob.lastHeartbeatAt === "number") {
            local.lastHeartbeatAt = remoteJob.lastHeartbeatAt;
          }
          if (typeof remoteJob.error === "string") {
            local.error = remoteJob.error;
          }
          local.updatedAt = Math.max(local.updatedAt, remoteUpdated || Date.now());
          updated++;
        }
      }
    }
    if (updated > 0) this.save();
    return updated;
  }
}
