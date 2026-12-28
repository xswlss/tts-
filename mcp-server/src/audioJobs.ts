import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { CloudStorageManager } from "./cloudStorage.js";

const execFileAsync = promisify(execFile);

export type AudioJobStatus = "pending" | "running" | "completed" | "failed" | "stalled";
export type TtsModelId = "qwen3_tts" | "cosyvoice2";
export type AudioEnginePreference =
  | "auto"
  | "qwen3_t4"
  | "t4_1x"
  | "t4_2x"
  | "t4_vllm"
  | "l4_4x"
  | "fast_1x"
  | "fast_2x"
  | "vllm";
export type ResolvedAudioEngine = "qwen3_t4" | "t4_1x" | "t4_2x" | "t4_vllm" | "l4_4x" | "fast_1x" | "fast_2x" | "vllm";

export interface TtsModelMeta {
  id: TtsModelId;
  label: string;
  shortLabel: string;
  defaultVoiceId: string;
  defaultVoiceLabel: string;
  recommended: boolean;
  description: string;
  gpuTierSummary: string;
}

export const TTS_MODEL_CATALOG: Record<TtsModelId, TtsModelMeta> = {
  qwen3_tts: {
    id: "qwen3_tts",
    label: "Qwen3-TTS 1.7B",
    shortLabel: "Qwen3 1.7B",
    defaultVoiceId: "volc_tianmeitaozi_2.0",
    defaultVoiceLabel: "甜美桃子 2.0 (Qwen3-TTS 1.7B)",
    recommended: true,
    description: "阿里通义 Qwen3-TTS-12Hz-1.7B 零样本克隆「火山甜美桃子 2.0」，标准 T4 秒抢必有货，44s 冷启 + Batch=16 极速压制（RTF≈0.21，约 0.27 CU/音频小时）。",
    gpuTierSummary: "标准 T4 · Batch=16（必有货）",
  },
  cosyvoice2: {
    id: "cosyvoice2",
    label: "CosyVoice2-0.5B",
    shortLabel: "CosyVoice2",
    defaultVoiceId: "sweet_girl_v1",
    defaultVoiceLabel: "甜美少女音 (CosyVoice2)",
    recommended: false,
    description: "经典 CosyVoice2-0.5B 甜美少女音，支持 T4 单/双进程、T4 vLLM 与 L4 四进程动态算力调度。",
    gpuTierSummary: "四档动态调度 (T4 / L4)",
  },
};

export function normalizeTtsModel(raw?: string | null, engineHint?: string | null): TtsModelId {
  const v = (raw ?? "").trim().toLowerCase();
  if (v === "qwen3_tts" || v === "qwen3" || v === "qwen3-tts" || v === "qwen3_1.7b") return "qwen3_tts";
  if (v === "cosyvoice2" || v === "cosyvoice" || v === "cosy") return "cosyvoice2";
  const e = (engineHint ?? "").trim().toLowerCase();
  if (e === "qwen3_t4" || e === "qwen3") return "qwen3_tts";
  if (e === "t4_1x" || e === "t4_2x" || e === "t4_vllm" || e === "l4_4x" || e === "fast_1x" || e === "fast_2x" || e === "fast" || e === "vllm" || e === "l4") {
    return "cosyvoice2";
  }
  return "qwen3_tts";
}

export function inferChapterTtsModel(input: {
  ttsModel?: string | null;
  ttsModelLabel?: string | null;
  ttsEngine?: string | null;
  voiceLabel?: string | null;
}): { ttsModel: string; ttsModelLabel: string } {
  const rawModel = (input.ttsModel ?? "").trim().toLowerCase();
  const rawLabel = (input.ttsModelLabel ?? "").trim();
  const rawEngine = (input.ttsEngine ?? "").trim().toLowerCase();
  const rawVoice = (input.voiceLabel ?? "").trim().toLowerCase();

  if (rawModel === "qwen3_tts" || rawModel.includes("qwen3") || rawEngine === "qwen3_t4" || rawVoice.includes("qwen3") || rawVoice.includes("桃子")) {
    return { ttsModel: "qwen3_tts", ttsModelLabel: rawLabel || TTS_MODEL_CATALOG.qwen3_tts.label };
  }
  if (rawModel === "cosyvoice2" || rawModel.includes("cosy") || rawVoice.includes("cosy") || ["t4_1x", "t4_2x", "t4_vllm", "l4_4x"].includes(rawEngine)) {
    return { ttsModel: "cosyvoice2", ttsModelLabel: rawLabel || TTS_MODEL_CATALOG.cosyvoice2.label };
  }
  if (rawModel) {
    return { ttsModel: rawModel, ttsModelLabel: rawLabel || rawModel };
  }
  // Legacy cloud-synthesized chapters created before Qwen3 integration were all CosyVoice2-0.5B
  return { ttsModel: "cosyvoice2", ttsModelLabel: rawLabel || TTS_MODEL_CATALOG.cosyvoice2.label };
}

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
  ttsModel?: TtsModelId;
  ttsModelLabel?: string;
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
  defaultTtsModel?: TtsModelId;
  jobs: Record<string, AudioSynthJob>;
}

const STALLED_THRESHOLD_MS = 10 * 60 * 1000; // 10 minutes without heartbeat -> warn user to prevent CU burn

function acceptsHeartbeat(
  job: AudioSynthJob,
  status: AudioJobStatus | undefined,
  completedChapters: number | undefined
): boolean {
  if (job.status === "completed" || job.status === "failed") return false;
  if (status === "pending" && job.status !== "pending") return false;
  return status === "completed" || status === "failed" ||
    completedChapters === undefined || !Number.isFinite(completedChapters) || completedChapters >= job.completedChapters;
}

function updateCompletedChapters(job: AudioSynthJob, count: number | undefined): void {
  if (typeof count === "number" && Number.isFinite(count)) {
    job.completedChapters = Math.max(job.completedChapters, Math.min(job.totalChapters, Math.floor(count)));
  }
}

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
            defaultTtsModel:
              raw.defaultTtsModel === "cosyvoice2" || raw.defaultTtsModel === "qwen3_tts"
                ? raw.defaultTtsModel
                : "qwen3_tts",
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

  getDefaultTtsModel(): TtsModelId {
    return this.state.defaultTtsModel ?? "qwen3_tts";
  }

  setDefaultTtsModel(model: string): TtsModelId {
    const normalized = normalizeTtsModel(model);
    this.state.defaultTtsModel = normalized;
    this.save();
    return normalized;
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

  getNextPendingJob(): AudioSynthJob | undefined {
    let oldest: AudioSynthJob | undefined;
    for (const job of Object.values(this.state.jobs)) {
      if (job.status === "pending" && (!oldest || job.createdAt < oldest.createdAt)) {
        oldest = job;
      }
    }
    return oldest;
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
    ttsModel?: TtsModelId;
    ttsModelLabel?: string;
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

    const resolvedModel: TtsModelId = input.ttsModel ?? normalizeTtsModel(undefined, input.enginePreference);
    const modelMeta = TTS_MODEL_CATALOG[resolvedModel];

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
      ttsModel: resolvedModel,
      ttsModelLabel: (input.ttsModelLabel ?? modelMeta.label).trim() || modelMeta.label,
      voiceId: (input.voiceId ?? modelMeta.defaultVoiceId).trim() || modelMeta.defaultVoiceId,
      voiceLabel: (input.voiceLabel ?? modelMeta.defaultVoiceLabel).trim() || modelMeta.defaultVoiceLabel,
      enginePreference: input.enginePreference ?? (resolvedModel === "qwen3_tts" ? "qwen3_t4" : "auto"),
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
    if (!acceptsHeartbeat(job, patch.status, patch.completedChapters)) return this.withStalledCheck(job);
    const now = Date.now();
    if (patch.status) job.status = patch.status;
    updateCompletedChapters(job, patch.completedChapters);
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
        const status = folder === "done" ? "completed" : folder === "failed" ? "failed" : (remoteJob.status ?? "running");
        if (remoteUpdated >= local.updatedAt && acceptsHeartbeat(local, status, remoteJob.completedChapters)) {
          local.status = status;
          updateCompletedChapters(local, remoteJob.completedChapters);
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
