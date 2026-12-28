import fs from "node:fs";
import path from "node:path";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import { CloudStorageManager } from "./cloudStorage.js";
import { attachChapterAudio } from "./chapterAudio.js";
import {
  AudioEnginePreference,
  AudioJobManager,
  TTS_MODEL_CATALOG,
  TtsModelId,
  TtsModelMeta,
  normalizeTtsModel,
} from "./audioJobs.js";

const execFileAsync = promisify(execFile);

const SESSION_NAME = "audiobook-tts";
const COLAB_BIN = process.env.COLAB_CLI_BIN || "/usr/local/bin/colab";
const WORKER_DIR = process.env.COLAB_WORKER_DIR || "/opt/ai-audiobook/colab-worker";
// Anti-CU-burn guard is strictly based on NO-OUTPUT STALL (never kills productive long jobs like 50-300 chapters!)
const NO_OUTPUT_STALL_MS = Math.max(5, Number(process.env.COLAB_NO_OUTPUT_STALL_MINUTES ?? 15)) * 60 * 1000;
const MAX_CONSECUTIVE_CHAPTER_FAILURES = Math.max(1, Number(process.env.COLAB_MAX_CONSECUTIVE_FAILURES ?? 2));
const IDLE_SHUTDOWN_MS = Math.max(30, Number(process.env.COLAB_IDLE_SHUTDOWN_SECONDS ?? 180)) * 1000;
const FAST2X_CHAR_THRESHOLD = Math.max(300, Number(process.env.COLAB_FAST2X_CHAR_THRESHOLD ?? 800));
const VLLM_CHAR_THRESHOLD = Math.max(2000, Number(process.env.COLAB_VLLM_CHAR_THRESHOLD ?? 8000));
const L4_GRAB_TIMEOUT_MS = Math.max(15, Number(process.env.COLAB_L4_GRAB_TIMEOUT_SECONDS ?? 60)) * 1000;
const L4_STOCK_COOLDOWN_MS = Math.max(5, Number(process.env.COLAB_L4_STOCK_COOLDOWN_MINUTES ?? 30)) * 60_000;
const L4_PRICE_COOLDOWN_MS = Math.max(10, Number(process.env.COLAB_L4_PRICE_COOLDOWN_MINUTES ?? 120)) * 60_000;
const CHARS_PER_AUDIO_MIN = Number(process.env.COLAB_CHARS_PER_AUDIO_MIN ?? 290);
const RTF_EMA_ALPHA = 0.35;
const BOOT_EMA_ALPHA = 0.3;

const BASE_CACHE_REMOTE = "gdrive:ai-audiobook/cache/cosyvoice2_model_code.tar.zst";
const VLLM_CACHE_REMOTE = "gdrive:ai-audiobook/cache/cosyvoice2_vllm_py311_bundle.tar.zst";
const CACHE_CHECK_TTL_MS = 10 * 60_000;

export type EngineTier = "qwen3_t4" | "t4_1x" | "t4_2x" | "t4_vllm" | "l4_4x";
export type GpuType = "T4" | "L4";

const ALL_TIERS: EngineTier[] = ["qwen3_t4", "t4_1x", "t4_2x", "t4_vllm", "l4_4x"];

const TIER_RANK: Record<EngineTier, number> = {
  qwen3_t4: 10,
  t4_1x: 1,
  t4_2x: 2,
  t4_vllm: 3,
  l4_4x: 4,
};

const TIER_GPU: Record<EngineTier, GpuType> = {
  qwen3_t4: "T4",
  t4_1x: "T4",
  t4_2x: "T4",
  t4_vllm: "T4",
  l4_4x: "L4",
};

const TIER_MODEL: Record<EngineTier, TtsModelId> = {
  qwen3_t4: "qwen3_tts",
  t4_1x: "cosyvoice2",
  t4_2x: "cosyvoice2",
  t4_vllm: "cosyvoice2",
  l4_4x: "cosyvoice2",
};

const TIER_LABEL: Record<EngineTier, string> = {
  qwen3_t4: "Qwen3 1.7B · T4 Batch16",
  t4_1x: "T4 单进程 FP16",
  t4_2x: "T4 双进程 FP16",
  t4_vllm: "T4 vLLM(py3.11)",
  l4_4x: "L4 四进程 BF16",
};

interface TierPrior {
  ratePerHr: number;
  rtf: number;
  bootMin: number;
}

const DEFAULT_PRIORS: Record<EngineTier, TierPrior> = {
  qwen3_t4: { ratePerHr: 1.32, rtf: 0.21, bootMin: 0.85 },
  t4_1x: { ratePerHr: 1.32, rtf: 1.35, bootMin: 0.6 },
  t4_2x: { ratePerHr: 1.32, rtf: 0.82, bootMin: 0.9 },
  t4_vllm: { ratePerHr: 1.32, rtf: 0.422, bootMin: 2.2 },
  l4_4x: { ratePerHr: 2.73, rtf: 0.495, bootMin: 1.8 },
};

interface RateSample {
  gpuType: GpuType;
  ratePerHr: number;
  timestamp: number;
}

interface TierTelemetry {
  rtf: number;
  bootMin: number;
  samples: number;
  lastUpdatedAt: number;
}

interface TelemetryState {
  version: number;
  lastT4Rate: number;
  lastT4RateAt: number;
  lastL4Rate: number;
  lastL4RateAt: number;
  l4CooldownUntil: number | null;
  l4CooldownReason: string | null;
  vllmCacheReady: boolean;
  vllmCacheCheckedAt: number;
  tiers: Record<EngineTier, TierTelemetry>;
  rateHistory: RateSample[];
}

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
  activeTtsModel: TtsModelId | null;
  defaultTtsModel: TtsModelId;
  activeGpuType: GpuType | null;
  fast2xCharThreshold: number;
  vllmCharThreshold: number;
  lastT4Rate: number;
  lastL4Rate: number;
  l4CooldownUntil: number | null;
  l4CooldownReason: string | null;
  vllmCacheReady: boolean;
  estimatedHoursQwen3T4: number | null;
  estimatedHoursT4Fast: number | null;
  estimatedHoursT4Vllm: number | null;
  estimatedHoursL4: number | null;
  // Backward-compatible aliases for older App builds
  estimatedHoursFast: number | null;
  estimatedHoursVllm: number | null;
  availableModels: TtsModelMeta[];
  telemetry: Record<EngineTier, { ratePerHr: number; rtf: number; bootMin: number; samples: number }>;
  rawOutput?: string;
  error?: string;
}

export function normalizeEnginePreference(raw?: string | null): "auto" | EngineTier {
  const v = (raw ?? "auto").trim().toLowerCase();
  if (v === "qwen3_t4" || v === "qwen3" || v === "qwen3_tts") return "qwen3_t4";
  if (v === "t4_1x" || v === "fast_1x") return "t4_1x";
  if (v === "t4_2x" || v === "fast_2x" || v === "fast") return "t4_2x";
  if (v === "t4_vllm" || v === "vllm") return "t4_vllm";
  if (v === "l4_4x" || v === "l4") return "l4_4x";
  return "auto";
}

function estimateChunkCount(texts: string[], maxChars = 80): number {
  let chunks = 0;
  const pat = /[^。！？!?；;…]+[。！？!?；;…]*[”」』"']?/g;
  for (const body of texts) {
    if (!body.trim()) continue;
    const norm = body.replace(/\r\n/g, "\n").replace(/\r/g, "\n").replace(/……/g, "…").replace(/\.\.\./g, "…");
    const paragraphs = norm.split("\n").map((p) => p.trim()).filter(Boolean);
    for (const para of paragraphs) {
      const sents = (para.match(pat) ?? [para]).map((s) => s.trim()).filter(Boolean);
      let buf = "";
      for (const s of sents) {
        if (s.length > maxChars) {
          if (buf) {
            chunks++;
            buf = "";
          }
          chunks += Math.ceil(s.length / maxChars);
        } else if (buf.length + s.length <= maxChars) {
          buf += s;
        } else {
          if (buf) chunks++;
          buf = s;
        }
      }
      if (buf) chunks++;
    }
  }
  return chunks;
}

function clamp(v: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, v));
}

function createDefaultTelemetry(): TelemetryState {
  const now = 0;
  return {
    version: 1,
    lastT4Rate: DEFAULT_PRIORS.t4_2x.ratePerHr,
    lastT4RateAt: now,
    lastL4Rate: DEFAULT_PRIORS.l4_4x.ratePerHr,
    lastL4RateAt: now,
    l4CooldownUntil: null,
    l4CooldownReason: null,
    vllmCacheReady: false,
    vllmCacheCheckedAt: 0,
    tiers: {
      qwen3_t4: { rtf: DEFAULT_PRIORS.qwen3_t4.rtf, bootMin: DEFAULT_PRIORS.qwen3_t4.bootMin, samples: 0, lastUpdatedAt: now },
      t4_1x: { rtf: DEFAULT_PRIORS.t4_1x.rtf, bootMin: DEFAULT_PRIORS.t4_1x.bootMin, samples: 0, lastUpdatedAt: now },
      t4_2x: { rtf: DEFAULT_PRIORS.t4_2x.rtf, bootMin: DEFAULT_PRIORS.t4_2x.bootMin, samples: 0, lastUpdatedAt: now },
      t4_vllm: { rtf: DEFAULT_PRIORS.t4_vllm.rtf, bootMin: DEFAULT_PRIORS.t4_vllm.bootMin, samples: 0, lastUpdatedAt: now },
      l4_4x: { rtf: DEFAULT_PRIORS.l4_4x.rtf, bootMin: DEFAULT_PRIORS.l4_4x.bootMin, samples: 0, lastUpdatedAt: now },
    },
    rateHistory: [],
  };
}

export class ColabHeadlessDispatcher {
  private readonly store: JsonStore;
  private readonly scanner: LocalLibraryScanner;
  private readonly cloudStorage: CloudStorageManager;
  private readonly audioJobs: AudioJobManager;
  private readonly booksDir: string;
  private readonly telemetryPath: string;
  private telemetry: TelemetryState;
  private busy = false;
  private activeJobId: string | null = null;
  private stopRequested = false;

  // Hot-reuse state (keeps GPU warm for IDLE_SHUTDOWN_MS after a batch completes)
  private warmSessionActive = false;
  private warmSessionEngine: EngineTier | null = null;
  private idleShutdownAt: number | null = null;
  private idleTimer: NodeJS.Timeout | null = null;

  private readonly sshKeyPath: string;

  constructor(
    store: JsonStore,
    scanner: LocalLibraryScanner,
    cloudStorage: CloudStorageManager,
    audioJobs: AudioJobManager,
    booksDir: string,
    dataDir = "/opt/ai-audiobook/data"
  ) {
    this.store = store;
    this.scanner = scanner;
    this.cloudStorage = cloudStorage;
    this.audioJobs = audioJobs;
    this.booksDir = booksDir;
    this.sshKeyPath = path.join(path.resolve(dataDir), "colab_ssh_key");
    this.telemetryPath = process.env.COLAB_TELEMETRY_PATH
      ? path.resolve(process.env.COLAB_TELEMETRY_PATH)
      : path.join(path.resolve(dataDir), "colab-telemetry.json");
    this.telemetry = this.loadTelemetry();
  }

  private async ensureSshKey(): Promise<string> {
    if (!fs.existsSync(this.sshKeyPath)) {
      fs.mkdirSync(path.dirname(this.sshKeyPath), { recursive: true });
      await execFileAsync("ssh-keygen", ["-q", "-t", "ed25519", "-N", "", "-f", this.sshKeyPath], {
        timeout: 15_000,
      });
    }
    return this.sshKeyPath;
  }

  /**
   * Executes a Python script on the active Colab runtime over persistent `colab ssh`.
   * Immune to Jupyter WebSocket drops and 404/401 pruning seen with `colab exec`.
   */
  private async runColabSsh(
    localScriptPath: string,
    env: Record<string, string>,
    tag: string,
    timeoutMs = 900_000
  ): Promise<string> {
    const keyPath = await this.ensureSshKey();
    const remoteScript = `/content/_job_${tag}.py`;
    await this.runColab(["upload", "-s", SESSION_NAME, localScriptPath, remoteScript], 60_000);

    const envPrefix = Object.entries(env)
      .map(([k, v]) => `${k}='${String(v).replace(/'/g, "'\\''")}'`)
      .join(" ");
    const remoteCmd = `${envPrefix ? `${envPrefix} ` : ""}python3 -u ${remoteScript}`;
    return await this.runColab(
      ["ssh", "-s", SESSION_NAME, "-i", keyPath, "--", remoteCmd],
      timeoutMs
    );
  }

  private loadTelemetry(): TelemetryState {
    const def = createDefaultTelemetry();
    try {
      if (!fs.existsSync(this.telemetryPath)) return def;
      const raw = JSON.parse(fs.readFileSync(this.telemetryPath, "utf8"));
      if (!raw || typeof raw !== "object") return def;
      const tiers = { ...def.tiers };
      for (const k of ALL_TIERS) {
        const src = raw.tiers?.[k];
        if (src && typeof src === "object") {
          tiers[k] = {
            rtf: typeof src.rtf === "number" && Number.isFinite(src.rtf) ? clamp(src.rtf, 0.05, 5.0) : def.tiers[k].rtf,
            bootMin:
              typeof src.bootMin === "number" && Number.isFinite(src.bootMin)
                ? clamp(src.bootMin, 0.2, 6.0)
                : def.tiers[k].bootMin,
            samples: typeof src.samples === "number" ? Math.max(0, Math.floor(src.samples)) : 0,
            lastUpdatedAt: typeof src.lastUpdatedAt === "number" ? src.lastUpdatedAt : 0,
          };
        }
      }
      return {
        version: 1,
        lastT4Rate: typeof raw.lastT4Rate === "number" && raw.lastT4Rate > 0 ? raw.lastT4Rate : def.lastT4Rate,
        lastT4RateAt: typeof raw.lastT4RateAt === "number" ? raw.lastT4RateAt : 0,
        lastL4Rate: typeof raw.lastL4Rate === "number" && raw.lastL4Rate > 0 ? raw.lastL4Rate : def.lastL4Rate,
        lastL4RateAt: typeof raw.lastL4RateAt === "number" ? raw.lastL4RateAt : 0,
        l4CooldownUntil: typeof raw.l4CooldownUntil === "number" ? raw.l4CooldownUntil : null,
        l4CooldownReason: typeof raw.l4CooldownReason === "string" ? raw.l4CooldownReason : null,
        vllmCacheReady: raw.vllmCacheReady === true,
        vllmCacheCheckedAt: typeof raw.vllmCacheCheckedAt === "number" ? raw.vllmCacheCheckedAt : 0,
        tiers,
        rateHistory: Array.isArray(raw.rateHistory) ? raw.rateHistory.slice(-100) : [],
      };
    } catch (err) {
      console.error("[ColabTelemetry] Failed to load telemetry, using priors:", err);
      return def;
    }
  }

  private saveTelemetry(): void {
    try {
      fs.mkdirSync(path.dirname(this.telemetryPath), { recursive: true });
      const tmp = `${this.telemetryPath}.tmp`;
      fs.writeFileSync(tmp, JSON.stringify(this.telemetry, null, 2), "utf8");
      fs.renameSync(tmp, this.telemetryPath);
    } catch (err) {
      console.error("[ColabTelemetry] Failed to save telemetry:", err);
    }
  }

  private getTierRate(tier: EngineTier): number {
    return TIER_GPU[tier] === "L4" ? this.telemetry.lastL4Rate : this.telemetry.lastT4Rate;
  }

  private estimateCu(tier: EngineTier, totalChars: number, rateOverride?: number): number {
    const rate = rateOverride ?? this.getTierRate(tier);
    const t = this.telemetry.tiers[tier];
    const idleMin = IDLE_SHUTDOWN_MS / 60_000;
    const audioMin = Math.max(0.1, totalChars / Math.max(60, CHARS_PER_AUDIO_MIN));
    return (rate / 60) * (t.bootMin + t.rtf * audioMin + idleMin);
  }

  private recordRateSample(gpuType: GpuType, ratePerHr: number): void {
    if (!Number.isFinite(ratePerHr) || ratePerHr <= 0) return;
    const now = Date.now();
    if (gpuType === "L4") {
      this.telemetry.lastL4Rate = ratePerHr;
      this.telemetry.lastL4RateAt = now;
    } else {
      this.telemetry.lastT4Rate = ratePerHr;
      this.telemetry.lastT4RateAt = now;
    }
    this.telemetry.rateHistory.push({ gpuType, ratePerHr, timestamp: now });
    if (this.telemetry.rateHistory.length > 100) {
      this.telemetry.rateHistory = this.telemetry.rateHistory.slice(-100);
    }
    this.saveTelemetry();
  }

  private recordTierRtf(tier: EngineTier, elapsedSec: number, durationMs: number): void {
    if (!Number.isFinite(elapsedSec) || !Number.isFinite(durationMs) || durationMs < 2000 || elapsedSec < 1) {
      return;
    }
    const measuredRtf = clamp(elapsedSec / (durationMs / 1000), 0.05, 5.0);
    const cur = this.telemetry.tiers[tier];
    const alpha = cur.samples === 0 ? 0.6 : RTF_EMA_ALPHA;
    cur.rtf = Number((cur.rtf * (1 - alpha) + measuredRtf * alpha).toFixed(4));
    cur.samples += 1;
    cur.lastUpdatedAt = Date.now();
    this.saveTelemetry();
    console.log(
      `[ColabTelemetry] Updated ${tier} RTF: measured=${measuredRtf.toFixed(3)}, ema=${cur.rtf.toFixed(3)} (samples=${cur.samples})`
    );
  }

  private recordTierBootMin(tier: EngineTier, bootSec: number): void {
    if (!Number.isFinite(bootSec) || bootSec < 5 || bootSec > 600) return;
    const measuredMin = clamp(bootSec / 60, 0.2, 6.0);
    const cur = this.telemetry.tiers[tier];
    cur.bootMin = Number((cur.bootMin * (1 - BOOT_EMA_ALPHA) + measuredMin * BOOT_EMA_ALPHA).toFixed(3));
    cur.lastUpdatedAt = Date.now();
    this.saveTelemetry();
  }

  private setL4Cooldown(durationMs: number, reason: string): void {
    this.telemetry.l4CooldownUntil = Date.now() + durationMs;
    this.telemetry.l4CooldownReason = reason;
    this.saveTelemetry();
    console.warn(`[ColabDispatcher] L4 cooldown set until ${new Date(this.telemetry.l4CooldownUntil).toISOString()}: ${reason}`);
  }

  private isL4InCooldown(): boolean {
    if (!this.telemetry.l4CooldownUntil) return false;
    if (Date.now() >= this.telemetry.l4CooldownUntil) {
      this.telemetry.l4CooldownUntil = null;
      this.telemetry.l4CooldownReason = null;
      this.saveTelemetry();
      return false;
    }
    return true;
  }

  private async refreshVllmCacheAvailability(force = false): Promise<boolean> {
    if (!force && Date.now() - this.telemetry.vllmCacheCheckedAt < CACHE_CHECK_TTL_MS) {
      return this.telemetry.vllmCacheReady;
    }
    try {
      const { stdout } = await execFileAsync("rclone", ["lsf", VLLM_CACHE_REMOTE], { timeout: 20_000 });
      const exists = stdout.trim().length > 0;
      this.telemetry.vllmCacheReady = exists;
      this.telemetry.vllmCacheCheckedAt = Date.now();
      this.saveTelemetry();
      return exists;
    } catch {
      this.telemetry.vllmCacheCheckedAt = Date.now();
      this.saveTelemetry();
      return this.telemetry.vllmCacheReady;
    }
  }

  private selectBestFromPool(pool: EngineTier[], totalChars: number): { tier: EngineTier; estCu: number } {
    let best = pool[0];
    let bestCu = this.estimateCu(best, totalChars);
    for (let i = 1; i < pool.length; i++) {
      const t = pool[i];
      const cu = this.estimateCu(t, totalChars);
      if (cu < bestCu) {
        best = t;
        bestCu = cu;
      }
    }
    return { tier: best, estCu: bestCu };
  }

  private getT4Pool(vllmCacheReady: boolean): EngineTier[] {
    return vllmCacheReady ? ["t4_1x", "t4_2x", "t4_vllm"] : ["t4_1x", "t4_2x"];
  }

  private async chooseOptimalTier(
    prefRaw: AudioEnginePreference | undefined,
    totalChars: number,
    chunkCount: number,
    ttsModel?: TtsModelId
  ): Promise<{ tier: EngineTier; estCu: number; fallbackReason?: string }> {
    const resolvedModel = normalizeTtsModel(ttsModel, prefRaw);
    const pref = normalizeEnginePreference(prefRaw);

    // Qwen3-TTS 1.7B always runs on always-available standard T4 with Length-Bucketed Batch=16 (never grabs L4!)
    if (resolvedModel === "qwen3_tts" || pref === "qwen3_t4") {
      return { tier: "qwen3_t4", estCu: this.estimateCu("qwen3_t4", totalChars) };
    }

    const vllmReady = await this.refreshVllmCacheAvailability(false);
    const t4Pool = this.getT4Pool(vllmReady);

    if (pref !== "auto") {
      if (pref === "t4_vllm" && !vllmReady) {
        const est = this.estimateCu("t4_2x", totalChars);
        return {
          tier: "t4_2x",
          estCu: est,
          fallbackReason: "Drive 尚无 Python 3.11 vLLM 快照，已自动回落 T4 双进程",
        };
      }
      return { tier: pref, estCu: this.estimateCu(pref, totalChars) };
    }

    // Ultra-short jobs go directly to t4_1x (fastest cold start, lowest idle cost)
    if (totalChars < FAST2X_CHAR_THRESHOLD || chunkCount <= 4) {
      return { tier: "t4_1x", estCu: this.estimateCu("t4_1x", totalChars) };
    }

    const candidates: EngineTier[] = [...t4Pool];
    let cooldownNote: string | undefined;
    if (!this.isL4InCooldown()) {
      candidates.push("l4_4x");
    } else if (this.telemetry.l4CooldownReason) {
      cooldownNote = this.telemetry.l4CooldownReason;
    }

    const best = this.selectBestFromPool(candidates, totalChars);
    return {
      tier: best.tier,
      estCu: best.estCu,
      fallbackReason: best.tier !== "l4_4x" && cooldownNote ? cooldownNote : undefined,
    };
  }

  private buildTelemetrySummary() {
    return {
      qwen3_t4: {
        ratePerHr: this.telemetry.lastT4Rate,
        rtf: this.telemetry.tiers.qwen3_t4.rtf,
        bootMin: this.telemetry.tiers.qwen3_t4.bootMin,
        samples: this.telemetry.tiers.qwen3_t4.samples,
      },
      t4_1x: {
        ratePerHr: this.telemetry.lastT4Rate,
        rtf: this.telemetry.tiers.t4_1x.rtf,
        bootMin: this.telemetry.tiers.t4_1x.bootMin,
        samples: this.telemetry.tiers.t4_1x.samples,
      },
      t4_2x: {
        ratePerHr: this.telemetry.lastT4Rate,
        rtf: this.telemetry.tiers.t4_2x.rtf,
        bootMin: this.telemetry.tiers.t4_2x.bootMin,
        samples: this.telemetry.tiers.t4_2x.samples,
      },
      t4_vllm: {
        ratePerHr: this.telemetry.lastT4Rate,
        rtf: this.telemetry.tiers.t4_vllm.rtf,
        bootMin: this.telemetry.tiers.t4_vllm.bootMin,
        samples: this.telemetry.tiers.t4_vllm.samples,
      },
      l4_4x: {
        ratePerHr: this.telemetry.lastL4Rate,
        rtf: this.telemetry.tiers.l4_4x.rtf,
        bootMin: this.telemetry.tiers.l4_4x.bootMin,
        samples: this.telemetry.tiers.l4_4x.samples,
      },
    };
  }

  private computeEstimatedHours(balanceUnits: number | null) {
    if (balanceUnits === null) {
      return {
        estimatedHoursQwen3T4: null,
        estimatedHoursT4Fast: null,
        estimatedHoursT4Vllm: null,
        estimatedHoursL4: null,
      };
    }
    const t4Rate = this.telemetry.lastT4Rate;
    const l4Rate = this.telemetry.lastL4Rate;
    const cuPerHrQwen3 = Math.max(0.05, t4Rate * this.telemetry.tiers.qwen3_t4.rtf);
    const cuPerHrT4Fast = Math.max(0.05, t4Rate * this.telemetry.tiers.t4_2x.rtf);
    const cuPerHrT4Vllm = Math.max(0.05, t4Rate * this.telemetry.tiers.t4_vllm.rtf);
    const cuPerHrL4 = Math.max(0.05, l4Rate * this.telemetry.tiers.l4_4x.rtf);
    return {
      estimatedHoursQwen3T4: Number((balanceUnits / cuPerHrQwen3).toFixed(1)),
      estimatedHoursT4Fast: Number((balanceUnits / cuPerHrT4Fast).toFixed(1)),
      estimatedHoursT4Vllm: Number((balanceUnits / cuPerHrT4Vllm).toFixed(1)),
      estimatedHoursL4: Number((balanceUnits / cuPerHrL4).toFixed(1)),
    };
  }

  private async runColab(args: string[], timeoutMs = 600_000): Promise<string> {
    const { stdout, stderr } = await execFileAsync(COLAB_BIN, args, {
      timeout: timeoutMs,
      maxBuffer: 16 * 1024 * 1024,
      env: { ...process.env, HOME: process.env.HOME || "/root" },
    });
    return `${stdout || ""}\n${stderr || ""}`.trim();
  }

  private parseUsageOutput(out: string): {
    balanceUnits: number | null;
    usageRatePerHr: number | null;
    activeAssignments: number;
  } {
    const balMatch = out.match(/Current balance:\s*([0-9.]+)/i);
    const rateMatch = out.match(/Usage rate:\s*([0-9.]+)/i);
    const activeMatch = out.match(/Active assignments:\s*(\d+)/i);
    return {
      balanceUnits: balMatch ? Number(balMatch[1]) : null,
      usageRatePerHr: rateMatch ? Number(rateMatch[1]) : null,
      activeAssignments: activeMatch ? Number(activeMatch[1]) : 0,
    };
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
    const gpuLabel = this.warmSessionEngine ? TIER_GPU[this.warmSessionEngine] : "GPU";
    console.log(
      `[ColabDispatcher] Hot-standby enabled: keeping ${gpuLabel} (${this.warmSessionEngine}) warm for ${Math.round(
        IDLE_SHUTDOWN_MS / 1000
      )}s for instant reuse...`
    );
    this.idleTimer = setTimeout(() => {
      this.idleTimer = null;
      this.idleShutdownAt = null;
      if (this.busy) return;
      console.log("[ColabDispatcher] Hot-standby expired with no new jobs; releasing Colab GPU...");
      this.warmSessionActive = false;
      this.warmSessionEngine = null;
      this.runColab(["stop", "-s", SESSION_NAME], 45_000).catch(() =>
        this.runColab(["stop", "--all"], 45_000).catch(() => {})
      );
    }, IDLE_SHUTDOWN_MS);
    this.idleTimer.unref();
  }

  async getUsageStatus(): Promise<ColabUsageStatus> {
    // Keep vLLM cache flag fresh in background without delaying API when stale
    this.refreshVllmCacheAvailability(false).catch(() => {});
    const cooldownActive = this.isL4InCooldown();
    try {
      const out = await this.runColab(["usage"], 30_000);
      const parsed = this.parseUsageOutput(out);
      if (parsed.activeAssignments === 0 && !this.busy) {
        this.warmSessionActive = false;
        this.warmSessionEngine = null;
        this.clearIdleTimer();
      }
      const hours = this.computeEstimatedHours(parsed.balanceUnits);
      return {
        available: true,
        balanceUnits: parsed.balanceUnits,
        usageRatePerHr: parsed.usageRatePerHr,
        activeAssignments: parsed.activeAssignments,
        dispatcherBusy: this.busy,
        activeJobId: this.activeJobId,
        warmSessionActive: this.warmSessionActive,
        idleShutdownAt: this.idleShutdownAt,
        activeEngineMode: this.warmSessionEngine,
        activeTtsModel: this.warmSessionEngine ? TIER_MODEL[this.warmSessionEngine] : null,
        defaultTtsModel: this.audioJobs.getDefaultTtsModel(),
        activeGpuType: this.warmSessionEngine ? TIER_GPU[this.warmSessionEngine] : null,
        fast2xCharThreshold: FAST2X_CHAR_THRESHOLD,
        vllmCharThreshold: VLLM_CHAR_THRESHOLD,
        lastT4Rate: this.telemetry.lastT4Rate,
        lastL4Rate: this.telemetry.lastL4Rate,
        l4CooldownUntil: cooldownActive ? this.telemetry.l4CooldownUntil : null,
        l4CooldownReason: cooldownActive ? this.telemetry.l4CooldownReason : null,
        vllmCacheReady: this.telemetry.vllmCacheReady,
        estimatedHoursQwen3T4: hours.estimatedHoursQwen3T4,
        estimatedHoursT4Fast: hours.estimatedHoursT4Fast,
        estimatedHoursT4Vllm: hours.estimatedHoursT4Vllm,
        estimatedHoursL4: hours.estimatedHoursL4,
        estimatedHoursFast: hours.estimatedHoursT4Fast,
        estimatedHoursVllm: hours.estimatedHoursT4Vllm,
        availableModels: Object.values(TTS_MODEL_CATALOG),
        telemetry: this.buildTelemetrySummary(),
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
        activeTtsModel: this.warmSessionEngine ? TIER_MODEL[this.warmSessionEngine] : null,
        defaultTtsModel: this.audioJobs.getDefaultTtsModel(),
        activeGpuType: this.warmSessionEngine ? TIER_GPU[this.warmSessionEngine] : null,
        fast2xCharThreshold: FAST2X_CHAR_THRESHOLD,
        vllmCharThreshold: VLLM_CHAR_THRESHOLD,
        lastT4Rate: this.telemetry.lastT4Rate,
        lastL4Rate: this.telemetry.lastL4Rate,
        l4CooldownUntil: cooldownActive ? this.telemetry.l4CooldownUntil : null,
        l4CooldownReason: cooldownActive ? this.telemetry.l4CooldownReason : null,
        vllmCacheReady: this.telemetry.vllmCacheReady,
        estimatedHoursQwen3T4: null,
        estimatedHoursT4Fast: null,
        estimatedHoursT4Vllm: null,
        estimatedHoursL4: null,
        estimatedHoursFast: null,
        estimatedHoursVllm: null,
        availableModels: Object.values(TTS_MODEL_CATALOG),
        telemetry: this.buildTelemetrySummary(),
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
    const maintLock = "/tmp/colab-maintenance.lock";
    try {
      if (fs.existsSync(maintLock)) {
        const ageMs = Date.now() - fs.statSync(maintLock).mtimeMs;
        if (ageMs < 30 * 60_000) {
          console.log(`[ColabWatchdog] Skipping check during active maintenance lock (age=${Math.round(ageMs / 1000)}s).`);
          return;
        }
      }
    } catch {
      // ignore lock stat errors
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

  private resolveTaoziPromptPath(): string | null {
    const candidates = [
      path.join(WORKER_DIR, "assets", "taozi_prompt.pt"),
      "/opt/ai-audiobook/tts-/colab-worker/assets/taozi_prompt.pt",
      "/opt/ai-audiobook/data/bench_qwen3_coldstart/taozi_prompt.pt",
    ];
    for (const p of candidates) {
      if (fs.existsSync(p)) return p;
    }
    return null;
  }

  private resolveWorkerScript(filename: string): string {
    const primary = path.join(WORKER_DIR, filename);
    if (fs.existsSync(primary)) return primary;
    const alt = path.join("/opt/ai-audiobook/tts-/colab-worker", filename);
    if (fs.existsSync(alt)) return alt;
    return primary;
  }

  private async ensureWarmSession(
    desiredEngine: EngineTier,
    totalChars: number,
    isAutoMode: boolean
  ): Promise<{ engine: EngineTier; fallbackReason?: string }> {
    const desiredModel = TIER_MODEL[desiredEngine];
    let canReuseSameVmAcrossModel = false;

    // 1) Hot-reuse rule:
    //    - Same model & rank >= desired: reuse immediately with 0s cold boot!
    //    - Different model on same GPU type (T4 <-> T4): keep VM alive and hot-swap daemon without re-allocating!
    if (this.warmSessionActive && this.warmSessionEngine) {
      const sameModel = TIER_MODEL[this.warmSessionEngine] === desiredModel;
      const sameGpu = TIER_GPU[this.warmSessionEngine] === TIER_GPU[desiredEngine];
      if (sameModel && TIER_RANK[this.warmSessionEngine] >= TIER_RANK[desiredEngine]) {
        try {
          const keyPath = await this.ensureSshKey();
          await this.runColab(["ssh", "-s", SESSION_NAME, "-i", keyPath, "--", "echo OK"], 20_000);
          console.log(
            `[ColabDispatcher] Reusing warm Colab ${TIER_GPU[this.warmSessionEngine]} session (${this.warmSessionEngine} >= ${desiredEngine}) — 0s cold boot!`
          );
          return { engine: this.warmSessionEngine };
        } catch {
          console.log("[ColabDispatcher] Warm session unreachable, reprovisioning...");
          this.warmSessionActive = false;
          this.warmSessionEngine = null;
        }
      } else if (!sameModel && sameGpu) {
        try {
          const keyPath = await this.ensureSshKey();
          await this.runColab(["ssh", "-s", SESSION_NAME, "-i", keyPath, "--", "echo OK"], 20_000);
          canReuseSameVmAcrossModel = true;
          console.log(
            `[ColabDispatcher] Switching model on live warm ${TIER_GPU[desiredEngine]} VM (${this.warmSessionEngine} -> ${desiredEngine}) without reallocating GPU!`
          );
        } catch {
          this.warmSessionActive = false;
          this.warmSessionEngine = null;
        }
      }
    }

    if (this.stopRequested) throw new Error("用户已手动停止");
    if (!canReuseSameVmAcrossModel) {
      await this.runColab(["stop", "--all"], 30_000).catch(() => {});
    }

    let targetEngine: EngineTier = desiredEngine;
    let fallbackReason: string | undefined;
    const vllmReady = targetEngine === "qwen3_t4" ? false : await this.refreshVllmCacheAvailability(false);
    let bootT0 = Date.now();

    // 2) Provision GPU with L4 60s hard grab timeout + 5s high-rate circuit breaker
    if (!canReuseSameVmAcrossModel && targetEngine === "l4_4x") {
      console.log(
        `[ColabDispatcher] Requesting L4 session '${SESSION_NAME}' (hard timeout ${Math.round(
          L4_GRAB_TIMEOUT_MS / 1000
        )}s)...`
      );
      try {
        await this.runColab(["new", "--gpu", "L4", "-s", SESSION_NAME], L4_GRAB_TIMEOUT_MS);
      } catch (grabErr: any) {
        await this.runColab(["stop", "--all"], 30_000).catch(() => {});
        const msg = String(grabErr?.message ?? grabErr);
        const reason = `L4 抢卡超时/无库存或配额不足 (${msg.slice(0, 80)})，已冷却 30 分钟并切回 T4 最优档`;
        this.setL4Cooldown(L4_STOCK_COOLDOWN_MS, reason);
        const t4Pick = this.selectBestFromPool(this.getT4Pool(vllmReady), totalChars);
        targetEngine = t4Pick.tier;
        fallbackReason = reason;
      }

      if (targetEngine === "l4_4x") {
        // Wait 5s for Colab billing rate telemetry to populate
        await new Promise((r) => setTimeout(r, 5_000));
        try {
          const usageOut = await this.runColab(["usage"], 20_000);
          const parsed = this.parseUsageOutput(usageOut);
          if (parsed.usageRatePerHr && parsed.usageRatePerHr > 0) {
            this.recordRateSample("L4", parsed.usageRatePerHr);
            const t4Pick = this.selectBestFromPool(this.getT4Pool(vllmReady), totalChars);
            const l4Cu = this.estimateCu("l4_4x", totalChars, parsed.usageRatePerHr);
            console.log(
              `[ColabDispatcher] L4 5s billing check: rate=${parsed.usageRatePerHr.toFixed(
                2
              )}/hr, estCU(l4_4x)=${l4Cu.toFixed(3)} vs estCU(${t4Pick.tier})=${t4Pick.estCu.toFixed(3)}`
            );
            if (isAutoMode && l4Cu > t4Pick.estCu) {
              // High-price fuse: abort BEFORE installing env (~0.005 CU total!)
              await this.runColab(["stop", "-s", SESSION_NAME], 30_000).catch(() =>
                this.runColab(["stop", "--all"], 30_000).catch(() => {})
              );
              const reason = `L4 实时费率 ${parsed.usageRatePerHr.toFixed(2)} CU/hr 偏高 (预计 ${l4Cu.toFixed(
                2
              )} CU > ${TIER_LABEL[t4Pick.tier]} ${t4Pick.estCu.toFixed(2)} CU)，已秒退并冷却 2 小时`;
              this.setL4Cooldown(L4_PRICE_COOLDOWN_MS, reason);
              targetEngine = t4Pick.tier;
              fallbackReason = reason;
            }
          }
        } catch (uErr: any) {
          console.warn("[ColabDispatcher] L4 post-boot usage check failed (continuing):", uErr?.message ?? uErr);
        }
      }
    }

    // 3) Boot T4 if selected directly or after L4 fallback
    if (this.stopRequested) throw new Error("用户已手动停止");
    if (!canReuseSameVmAcrossModel && TIER_GPU[targetEngine] === "T4") {
      bootT0 = Date.now();
      console.log(`[ColabDispatcher] Booting ephemeral Colab T4 session '${SESSION_NAME}' (engine=${targetEngine})...`);
      await this.runColab(["new", "--gpu", "T4", "-s", SESSION_NAME], 180_000);
      if (targetEngine !== "qwen3_t4") {
        await new Promise((r) => setTimeout(r, 5_000));
      }
      try {
        const usageOut = await this.runColab(["usage"], 20_000);
        const parsed = this.parseUsageOutput(usageOut);
        if (parsed.usageRatePerHr && parsed.usageRatePerHr > 0) {
          this.recordRateSample("T4", parsed.usageRatePerHr);
        }
      } catch (uErr: any) {
        console.warn("[ColabDispatcher] T4 post-boot usage check failed:", uErr?.message ?? uErr);
      }
    }

    if (this.stopRequested) throw new Error("用户已手动停止");

    // 4) Bootstrap target TTS model runtime on Colab
    if (targetEngine === "qwen3_t4") {
      const promptPath = this.resolveTaoziPromptPath();
      if (!promptPath) {
        throw new Error("服务端缺少预烘焙甜美桃子音色文件 taozi_prompt.pt");
      }
      const daemonPath = this.resolveWorkerScript("qwen3_daemon.py");
      const setupPath = this.resolveWorkerScript("qwen3_setup_env.py");
      console.log(`[ColabDispatcher] Bootstrapping Qwen3-TTS 1.7B (~44s ultra-fast cold boot) over colab ssh...`);
      await this.runColab(["upload", "-s", SESSION_NAME, promptPath, "/content/taozi_prompt.pt"], 60_000);
      await this.runColab(["upload", "-s", SESSION_NAME, daemonPath, "/content/_qwen3_daemon.py"], 60_000);
      await this.runColabSsh(
        setupPath,
        { COLAB_ENGINE_MODE: "qwen3_t4", QWEN3_BATCH_SIZE: "16" },
        `qwen3_setup_${Date.now()}`,
        420_000
      );
    } else {
      // Upload rclone.conf ephemerally so Colab pulls Drive snapshots at Google internal speed (never drive.mount!)
      const rcloneConf = path.join(process.env.HOME || "/root", ".config", "rclone", "rclone.conf");
      if (fs.existsSync(rcloneConf)) {
        await this.runColab(["upload", "-s", SESSION_NAME, rcloneConf, "/tmp/rclone.conf"], 30_000).catch(() => {});
      }

      console.log(`[ColabDispatcher] Bootstrapping CosyVoice 2 environment (mode=${targetEngine}) over colab ssh...`);
      const setupOut = await this.runColabSsh(
        this.resolveWorkerScript("setup_env.py"),
        {
          COLAB_ENGINE_MODE: targetEngine,
          COLAB_BASE_CACHE: BASE_CACHE_REMOTE,
          COLAB_VLLM_CACHE: VLLM_CACHE_REMOTE,
        },
        `setup_${Date.now()}`,
        900_000
      );

      // Check if setup_env reported vLLM snapshot fallback
      const modeMatch = setupOut.match(/\[ColabSetupMetric\]\s*(\{[^\n]+\})/);
      if (modeMatch) {
        try {
          const meta = JSON.parse(modeMatch[1]);
          if (meta.effectiveMode && ["t4_1x", "t4_2x", "t4_vllm", "l4_4x"].includes(meta.effectiveMode)) {
            if (meta.effectiveMode !== targetEngine) {
              fallbackReason = fallbackReason
                ? `${fallbackReason}; ${meta.fallbackReason || "vLLM 快照不可用已降级"}`
                : meta.fallbackReason || "vLLM 快照不可用，已自动回落 T4 双进程";
              targetEngine = meta.effectiveMode as EngineTier;
            }
          }
        } catch {
          // ignore parse failure
        }
      }

      const localRef = path.join(this.booksDir, "voices", "sweet_girl_v1", "ref.wav");
      if (fs.existsSync(localRef)) {
        await this.runColab(["upload", "-s", SESSION_NAME, localRef, "/content/ref_16k.wav"], 60_000);
      }
    }

    const bootSec = (Date.now() - bootT0) / 1000;
    this.recordTierBootMin(targetEngine, bootSec);

    this.warmSessionActive = true;
    this.warmSessionEngine = targetEngine;
    return { engine: targetEngine, fallbackReason };
  }

  private async processPendingJobs(): Promise<void> {
    if (this.busy) return;
    this.busy = true;
    this.stopRequested = false;
    let shouldForceStopGpu = false;

    try {
      while (!this.stopRequested) {
        const job = this.audioJobs.getNextPendingJob();
        if (!job) break;
        this.activeJobId = job.jobId;
        try {
          const book = this.store.getBook(job.bookId);
          if (!book) throw new Error(`未找到书籍 ${job.bookId}`);
          await this.cloudStorage.ensureBookLocal(book, this.store);

          // Build exact chapter list (honoring server-deduped targetChapterIndices when provided)
          const targetIndices: number[] =
            Array.isArray(job.targetChapterIndices) && job.targetChapterIndices.length > 0
              ? job.targetChapterIndices
              : Array.from(
                  { length: Math.max(0, job.chapterEnd - job.chapterStart + 1) },
                  (_, k) => job.chapterStart + k
                );

          if (this.stopRequested) throw new Error("用户已手动停止");
          if (targetIndices.length === 0) throw new Error("任务没有待合成章节");

          // Validate chapter text before provisioning a GPU.
          let totalChars = 0;
          const chapterTexts: string[] = [];
          for (const i of targetIndices) {
            const ch = this.scanner.getLocalChapterContent(book, i);
            if (!ch) throw new Error(`第 ${i + 1} 章正文缺失`);
            if (!ch.content.trim()) throw new Error(`第 ${i + 1} 章正文为空`);
            totalChars += ch.content.length;
            chapterTexts.push(`${ch.title ?? ""}\n${ch.content}`);
          }
          const chunkCount = estimateChunkCount(chapterTexts);
          const pref = normalizeEnginePreference(job.enginePreference);
          const jobTtsModel = normalizeTtsModel(job.ttsModel, job.enginePreference);
          const modelMeta = TTS_MODEL_CATALOG[jobTtsModel];
          const isAutoMode = pref === "auto";
          const route = await this.chooseOptimalTier(pref, totalChars, chunkCount, jobTtsModel);

          console.log(
            `[ColabDispatcher] Routing job ${job.jobId}: model=${jobTtsModel}, pref=${pref}, chars=${totalChars}, chunks=${chunkCount} -> ${route.tier} (estCU=${route.estCu.toFixed(
              3
            )})${route.fallbackReason ? ` [note: ${route.fallbackReason}]` : ""}`
          );

          if (this.stopRequested) throw new Error("用户已手动停止");
          const sessionRes = await this.ensureWarmSession(route.tier, totalChars, isAutoMode);
          if (this.stopRequested) throw new Error("用户已手动停止");
          let resolvedEngine: EngineTier = sessionRes.engine;
          const fallbackReason = sessionRes.fallbackReason || route.fallbackReason;

          this.audioJobs.updateFromHeartbeat(job.jobId, {
            status: "running",
            completedChapters: 0,
            resolvedEngine,
            fallbackReason,
            estimatedChars: totalChars,
            estimatedCu: this.estimateCu(resolvedEngine, totalChars),
            currentChapterTitle: `已就绪 (${TIER_LABEL[resolvedEngine]})...`,
          });

          let completed = 0;
          let lastProductiveAt = Date.now();
          let consecutiveFailures = 0;
          for (const chIdx of targetIndices) {
            if (this.stopRequested) {
              throw new Error("用户已手动停止");
            }
            if (Date.now() - lastProductiveAt > NO_OUTPUT_STALL_MS) {
              shouldForceStopGpu = true;
              throw new Error(
                `超过 ${Math.round(NO_OUTPUT_STALL_MS / 60_000)} 分钟无新章节音频产出，触发防空烧保护并释放显卡`
              );
            }

            const ch = this.scanner.getLocalChapterContent(book, chIdx);
            if (!ch) throw new Error(`第 ${chIdx + 1} 章正文缺失`);
            if (!ch.content.trim()) throw new Error(`第 ${chIdx + 1} 章正文为空`);

            const existing = this.store.getChapterAudio(book.id, chIdx);
            if (existing && existing.cloudAudioPath) {
              completed++;
              lastProductiveAt = Date.now();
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

            let chapterDone = false;
            for (let attempt = 0; attempt < 2 && !chapterDone; attempt++) {
              if (this.stopRequested) throw new Error("用户已手动停止");
              const chapterKeepAlive = setInterval(() => {
                if (!this.stopRequested) {
                  this.audioJobs.updateFromHeartbeat(job.jobId, {
                    status: "running",
                    completedChapters: completed,
                    currentChapterIndex: chIdx,
                    currentChapterTitle: `压制中: ${ch.title}`,
                  });
                }
              }, 60_000);
              try {
                chapterKeepAlive.unref();
                const isQwen3 = resolvedEngine === "qwen3_t4";
                const synthScript = this.resolveWorkerScript(isQwen3 ? "synth_qwen3_chapter.py" : "synth_one_chapter.py");

                fs.writeFileSync(
                  tmpIn,
                  JSON.stringify({
                    bookId: book.id,
                    chapterIndex: chIdx,
                    chapterTitle: ch.title,
                    content: ch.content,
                    voiceLabel: job.voiceLabel || modelMeta.defaultVoiceLabel,
                    ttsModel: isQwen3 ? "qwen3_tts" : "cosyvoice2",
                    ttsModelLabel: isQwen3 ? TTS_MODEL_CATALOG.qwen3_tts.label : TTS_MODEL_CATALOG.cosyvoice2.label,
                    engineMode: resolvedEngine,
                  }),
                  "utf8"
                );

                const chStartTs = Date.now();
                await this.runColab(["upload", "-s", SESSION_NAME, tmpIn, "/content/ch_in.json"], 60_000);
                if (this.stopRequested) throw new Error("用户已手动停止");
                const execOut = await this.runColabSsh(
                  synthScript,
                  { COLAB_ENGINE_MODE: resolvedEngine },
                  `synth_${chIdx}`,
                  NO_OUTPUT_STALL_MS
                );
                console.log(`[ColabDispatcher] ch[${chIdx}] (${resolvedEngine}) output:`, execOut.slice(-360));

                if (this.stopRequested) throw new Error("用户已手动停止");

                // Parse synthesis telemetry & runtime fallback (e.g. t4_vllm -> t4_2x)
                let synthElapsedSec = (Date.now() - chStartTs) / 1000;
                let effectiveTier: EngineTier = resolvedEngine;
                let runtimeFallbackReason: string | undefined;
                const metricMatch = execOut.match(/\[ColabSynthMetric\]\s*(\{[^\n]+\})/);
                if (metricMatch) {
                  try {
                    const m = JSON.parse(metricMatch[1]);
                    if (typeof m.synthSec === "number" && m.synthSec > 0) {
                      synthElapsedSec = m.synthSec;
                    } else if (typeof m.elapsedSec === "number" && m.elapsedSec > 0) {
                      synthElapsedSec = m.elapsedSec;
                    }
                    if (m.engine && ALL_TIERS.includes(m.engine as EngineTier)) {
                      effectiveTier = m.engine as EngineTier;
                      if (effectiveTier !== resolvedEngine) {
                        runtimeFallbackReason = m.fallbackReason || `${resolvedEngine} 加载异常，已无感回落 ${effectiveTier}`;
                        resolvedEngine = effectiveTier;
                        this.warmSessionEngine = effectiveTier;
                      }
                    }
                  } catch {
                    // ignore
                  }
                }

                await this.runColab(["download", "-s", SESSION_NAME, "/content/ch_out.ogg", tmpOgg], 120_000);
                await this.runColab(["download", "-s", SESSION_NAME, "/content/ch_out.cues.json", tmpCues], 60_000);

                if (this.stopRequested) throw new Error("用户已手动停止");
                const cuesMeta = JSON.parse(fs.readFileSync(tmpCues, "utf8"));
                const durationMs = typeof cuesMeta?.durationMs === "number" ? cuesMeta.durationMs : undefined;
                if (!durationMs || durationMs < 200) {
                  throw new Error(`第 ${chIdx + 1} 章产出音频为空或时长异常`);
                }
                this.recordTierRtf(effectiveTier, synthElapsedSec, durationMs);

                const effectiveModel = TIER_MODEL[effectiveTier];
                const effectiveModelMeta = TTS_MODEL_CATALOG[effectiveModel];
                await attachChapterAudio(this.store, this.scanner, this.cloudStorage, this.booksDir, {
                  bookId: book.id,
                  chapterIndex: chIdx,
                  chapterTitle: ch.title,
                  serverFilePath: tmpOgg,
                  mimeType: "audio/ogg",
                  durationMs,
                  voiceLabel: job.voiceLabel || effectiveModelMeta.defaultVoiceLabel,
                  ttsModel: typeof cuesMeta?.ttsModel === "string" ? cuesMeta.ttsModel : effectiveModel,
                  ttsModelLabel:
                    typeof cuesMeta?.ttsModelLabel === "string" ? cuesMeta.ttsModelLabel : effectiveModelMeta.label,
                  ttsEngine: effectiveTier,
                  cues: Array.isArray(cuesMeta?.cues) ? cuesMeta.cues : undefined,
                });

                if (this.stopRequested) throw new Error("用户已手动停止");

                // Valid chapter audio produced & synced -> reset anti-burn stall clock!
                completed++;
                consecutiveFailures = 0;
                lastProductiveAt = Date.now();
                chapterDone = true;
                this.audioJobs.updateFromHeartbeat(job.jobId, {
                  status: "running",
                  completedChapters: completed,
                  resolvedEngine,
                  fallbackReason: runtimeFallbackReason ?? fallbackReason,
                  currentChapterIndex: chIdx,
                  currentChapterTitle: ch.title,
                });
              } catch (chErr: any) {
                consecutiveFailures++;
                console.error(
                  `[ColabDispatcher] Chapter ${chIdx} synthesis error (attempt=${attempt + 1}, consecutive=${consecutiveFailures}/${MAX_CONSECUTIVE_CHAPTER_FAILURES}):`,
                  chErr?.message ?? chErr
                );
                if (this.stopRequested || attempt >= 1 || consecutiveFailures >= MAX_CONSECUTIVE_CHAPTER_FAILURES) {
                  shouldForceStopGpu = true;
                  throw chErr;
                }
                // Single transient glitch (e.g. Colab runtime timeout after hours): reprovision once and retry this chapter
                console.warn(`[ColabDispatcher] Reprovisioning Colab runtime once and retrying chapter ${chIdx}...`);
                this.warmSessionActive = false;
                this.warmSessionEngine = null;
                const rec = await this.ensureWarmSession(resolvedEngine, Math.max(2000, ch.content.length), false);
                resolvedEngine = rec.engine;
                lastProductiveAt = Date.now();
              } finally {
                clearInterval(chapterKeepAlive);
                for (const f of [tmpIn, tmpOgg, tmpCues]) {
                  try {
                    if (fs.existsSync(f)) fs.unlinkSync(f);
                  } catch {
                    /* ignore */
                  }
                }
              }
            }
          }

          if (this.stopRequested) throw new Error("用户已手动停止");
          this.audioJobs.updateFromHeartbeat(job.jobId, {
            status: "completed",
            completedChapters: completed,
            resolvedEngine,
          });
          console.log(`[ColabDispatcher] Job ${job.jobId} completed (${completed} chapters, engine=${resolvedEngine})!`);
        } catch (jobErr: any) {
          console.error(`[ColabDispatcher] Job ${job.jobId} failed:`, jobErr?.message ?? jobErr);
          const existingJob = this.audioJobs.getJob(job.jobId);
          if (!(this.stopRequested && existingJob?.status === "failed")) {
            this.audioJobs.updateFromHeartbeat(job.jobId, {
              status: "failed",
              error: this.stopRequested ? "用户已手动紧急断开并释放 Colab 显卡" : (jobErr?.message ?? String(jobErr)),
            });
          }
        }
      }
    } finally {
      this.activeJobId = null;
      this.busy = false;
      if (this.stopRequested || shouldForceStopGpu) {
        this.warmSessionActive = false;
        this.warmSessionEngine = null;
        await this.runColab(["stop", "--all"], 45_000).catch(() => {});
      } else if (this.warmSessionActive) {
        // Keep GPU warm for 3 minutes for 0s cold-start reuse, then auto-stop!
        this.scheduleIdleShutdown();
      }
    }
  }
}
