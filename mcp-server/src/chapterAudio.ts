import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import {
  ChapterAudioAlignmentMode,
  ChapterAudioCue,
  ChapterAudioRecord,
} from "./types.js";
import { JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import { CloudStorageManager } from "./cloudStorage.js";
import { inferChapterTtsModel } from "./audioJobs.js";

const MAX_AUDIO_FILE_BYTES = 120 * 1024 * 1024; // 120 MB per chapter max

export interface AttachChapterAudioInput {
  bookId: string;
  chapterIndex: number;
  chapterTitle?: string;
  audioUrl?: string;
  headers?: Record<string, string>;
  downloadToServer?: boolean;
  audioBase64?: string;
  serverFilePath?: string;
  cloudAudioPath?: string;
  fileSizeBytes?: number;
  mimeType?: string;
  durationMs?: number;
  voiceLabel?: string;
  ttsModel?: string;
  ttsModelLabel?: string;
  ttsEngine?: string;
  cues?: Array<{ startMs: number; endMs: number; text: string }>;
  subtitleText?: string;
  subtitleFormat?: "srt" | "vtt" | "lrc";
}

export interface AttachChapterAudioResult {
  record: ChapterAudioRecord;
  cloudUploaded: boolean;
  cuesCount: number;
  bodyCoverageRatio: number;
  warnings: string[];
}

function normalizeForMatch(text: string): string {
  return text
    .replace(/[\s\u3000\r\n]+/g, "")
    .replace(/[，。！？、；：“”‘’「」『』（）()【】\[\]《》〈〉—…\-,.!?;:'"`~·•]/g, "")
    .toLowerCase();
}

function splitParagraphsLikeAndroid(content: string): string[] {
  return content
    .replace(/\r\n/g, "\n")
    .split("\n")
    .map((line) => line.trim())
    .filter((line) => line.length > 0);
}

function parseTimestampToMs(raw: string): number {
  const clean = raw.trim().replace(",", ".");
  const parts = clean.split(":");
  if (parts.length === 3) {
    const h = Number(parts[0]) || 0;
    const m = Number(parts[1]) || 0;
    const s = Number(parts[2]) || 0;
    return Math.round((h * 3600 + m * 60 + s) * 1000);
  }
  if (parts.length === 2) {
    const m = Number(parts[0]) || 0;
    const s = Number(parts[1]) || 0;
    return Math.round((m * 60 + s) * 1000);
  }
  return Math.round((Number(clean) || 0) * 1000);
}

export function parseSubtitleToCues(
  subtitleText: string,
  hint?: "srt" | "vtt" | "lrc"
): ChapterAudioCue[] {
  const raw = subtitleText.replace(/^\uFEFF/, "").trim();
  if (!raw) return [];

  const isLrc = hint === "lrc" || (!raw.includes("-->") && /\[\d{1,2}:\d{2}(?:\.\d{1,3})?\]/.test(raw));
  if (isLrc) {
    const entries: Array<{ startMs: number; text: string }> = [];
    for (const line of raw.split(/\r?\n/)) {
      const m = line.match(/^\[(\d{1,2}:\d{2}(?:\.\d{1,3})?)\]\s*(.+)$/);
      if (m) {
        const text = m[2].trim();
        if (text) {
          entries.push({ startMs: parseTimestampToMs(m[1]), text });
        }
      }
    }
    entries.sort((a, b) => a.startMs - b.startMs);
    return entries.map((e, idx) => ({
      startMs: e.startMs,
      endMs: idx + 1 < entries.length ? Math.max(e.startMs + 200, entries[idx + 1].startMs) : e.startMs + 4000,
      text: e.text,
    }));
  }

  // SRT / WebVTT
  const blocks = raw.replace(/^WEBVTT[^\n]*\n*/i, "").split(/\r?\n\s*\r?\n/);
  const cues: ChapterAudioCue[] = [];
  for (const block of blocks) {
    const lines = block
      .split(/\r?\n/)
      .map((l) => l.trim())
      .filter(Boolean);
    if (lines.length < 2) continue;
    const timeIdx = lines.findIndex((l) => l.includes("-->"));
    if (timeIdx < 0) continue;
    const timeLine = lines[timeIdx];
    const [startRaw, endRawPart] = timeLine.split("-->");
    if (!startRaw || !endRawPart) continue;
    const endRaw = endRawPart.trim().split(/\s+/)[0];
    const startMs = parseTimestampToMs(startRaw);
    const endMs = Math.max(startMs + 50, parseTimestampToMs(endRaw));
    const text = lines
      .slice(timeIdx + 1)
      .join(" ")
      .replace(/<[^>]+>/g, "")
      .trim();
    if (text) {
      cues.push({ startMs, endMs, text });
    }
  }
  return cues.sort((a, b) => a.startMs - b.startMs);
}

/**
 * Aligns timestamp cues sequentially onto the chapter's actual body text so that
 * each cue carries exact (paragraphIndex, charStart, charEnd) coordinates for zero-drift highlighting.
 */
export function alignCuesToChapterBody(
  cues: ChapterAudioCue[],
  chapterContent: string
): { aligned: ChapterAudioCue[]; coverageRatio: number } {
  const paragraphs = splitParagraphsLikeAndroid(chapterContent);
  if (cues.length === 0 || paragraphs.length === 0) {
    return { aligned: cues, coverageRatio: 0 };
  }

  // Build flat normalized character table mapping back to (paragraphIndex, rawCharIndex)
  interface NormChar {
    ch: string;
    paragraphIndex: number;
    charInPara: number;
  }
  const bodyMap: NormChar[] = [];
  paragraphs.forEach((para, pIdx) => {
    for (let i = 0; i < para.length; i++) {
      const n = normalizeForMatch(para[i]);
      if (n.length === 1) {
        bodyMap.push({ ch: n, paragraphIndex: pIdx, charInPara: i });
      }
    }
  });
  const flatBody = bodyMap.map((m) => m.ch).join("");
  if (!flatBody) {
    return { aligned: cues, coverageRatio: 0 };
  }

  let cursor = 0;
  let matchedChars = 0;
  const aligned: ChapterAudioCue[] = [];

  for (const cue of cues) {
    const needle = normalizeForMatch(cue.text);
    if (!needle) {
      aligned.push(cue);
      continue;
    }

    // Search forward from cursor within a reasonable window first, then fallback slightly behind
    const windowEnd = Math.min(flatBody.length, cursor + Math.max(240, needle.length * 6));
    let foundIdx = flatBody.indexOf(needle, cursor);
    if (foundIdx < 0 || foundIdx > windowEnd) {
      // Try partial prefix anchor (first 4-8 chars) in case of minor punctuation/typo diff
      const anchorLen = Math.min(needle.length, 6);
      if (anchorLen >= 2) {
        const anchor = needle.slice(0, anchorLen);
        const anchorIdx = flatBody.indexOf(anchor, cursor);
        if (anchorIdx >= 0 && anchorIdx <= windowEnd) {
          foundIdx = anchorIdx;
        }
      }
    }

    if (foundIdx >= 0 && foundIdx < bodyMap.length) {
      const endPos = Math.min(bodyMap.length - 1, foundIdx + needle.length - 1);
      const startInfo = bodyMap[foundIdx];
      const endInfo = bodyMap[endPos];
      cursor = Math.min(bodyMap.length, foundIdx + needle.length);
      matchedChars += needle.length;

      aligned.push({
        startMs: Math.max(0, Math.round(cue.startMs)),
        endMs: Math.max(Math.round(cue.startMs) + 40, Math.round(cue.endMs)),
        text: cue.text,
        paragraphIndex: startInfo.paragraphIndex,
        charStart: startInfo.charInPara,
        charEnd:
          endInfo.paragraphIndex === startInfo.paragraphIndex
            ? endInfo.charInPara + 1
            : paragraphs[startInfo.paragraphIndex].length,
      });
    } else {
      const fallbackPara = cursor < bodyMap.length ? bodyMap[cursor].paragraphIndex : paragraphs.length - 1;
      aligned.push({
        ...cue,
        paragraphIndex: cue.paragraphIndex ?? fallbackPara,
      });
    }
  }

  const coverageRatio = Math.min(1, Number((matchedChars / flatBody.length).toFixed(3)));
  return { aligned, coverageRatio };
}

function guessAudioExt(mimeType?: string, urlOrPath?: string): { ext: string; mime: string } {
  const m = (mimeType ?? "").toLowerCase();
  const src = (urlOrPath ?? "").toLowerCase().split("?")[0];
  if (m.includes("mpeg") || m.includes("mp3") || src.endsWith(".mp3")) return { ext: ".mp3", mime: "audio/mpeg" };
  if (m.includes("mp4") || m.includes("m4a") || m.includes("aac") || src.endsWith(".m4a"))
    return { ext: ".m4a", mime: "audio/mp4" };
  if (m.includes("ogg") || m.includes("opus") || src.endsWith(".ogg") || src.endsWith(".opus"))
    return { ext: ".ogg", mime: "audio/ogg" };
  if (m.includes("wav") || src.endsWith(".wav")) return { ext: ".wav", mime: "audio/wav" };
  if (m.includes("flac") || src.endsWith(".flac")) return { ext: ".flac", mime: "audio/flac" };
  return { ext: ".mp3", mime: mimeType || "audio/mpeg" };
}

function safeDirSegment(bookId: string): string {
  return bookId.replace(/[^a-zA-Z0-9._-]/g, "_").slice(0, 64) || "book";
}

export async function attachChapterAudio(
  store: JsonStore,
  scanner: LocalLibraryScanner,
  cloudStorage: CloudStorageManager,
  booksDir: string,
  input: AttachChapterAudioInput
): Promise<AttachChapterAudioResult> {
  const book = store.getBook(input.bookId);
  if (!book) {
    throw new Error(`书架中未找到书籍 bookId=${input.bookId}`);
  }
  if (!Number.isInteger(input.chapterIndex) || input.chapterIndex < 0) {
    throw new Error(`无效的章节序号 chapterIndex=${input.chapterIndex}`);
  }

  const warnings: string[] = [];

  // Load chapter text so we can enforce & compute exact body alignment
  await cloudStorage.ensureBookLocal(book, store);
  const chapter = scanner.getLocalChapterContent(book, input.chapterIndex);
  const resolvedTitle = input.chapterTitle?.trim() || chapter?.title || `第 ${input.chapterIndex + 1} 章`;
  const chapterBody = chapter?.content ?? "";
  if (!chapterBody) {
    warnings.push("服务端暂未读取到该章节正文，已保存音频但未能进行逐字覆盖率校验。");
  }

  const audioDir = path.join(path.resolve(booksDir), "audio", safeDirSegment(book.id));
  fs.mkdirSync(audioDir, { recursive: true });

  let localAudioPath: string | undefined;
  let audioUrl: string | null = input.audioUrl?.trim() || null;
  let mimeType = input.mimeType?.trim() || "audio/mpeg";
  let fileSizeBytes: number | undefined;
  let cloudAudioPath: string | undefined;
  let cloudUploaded = false;

  if (input.audioBase64 && input.audioBase64.trim()) {
    const cleaned = input.audioBase64.replace(/^data:[^;]+;base64,/i, "").trim();
    const buf = Buffer.from(cleaned, "base64");
    if (buf.length < 128) throw new Error("上传的 Base64 音频内容过小或无效");
    if (buf.length > MAX_AUDIO_FILE_BYTES) throw new Error("单章音频超过 120MB 限制");
    const guessed = guessAudioExt(mimeType);
    mimeType = guessed.mime;
    localAudioPath = path.join(audioDir, `ch_${String(input.chapterIndex).padStart(5, "0")}${guessed.ext}`);
    fs.writeFileSync(localAudioPath, buf);
    fileSizeBytes = buf.length;
  } else if (input.serverFilePath && input.serverFilePath.trim()) {
    const srcPath = path.resolve(input.serverFilePath.trim());
    if (!fs.existsSync(srcPath)) {
      throw new Error(`服务器本地音频文件不存在: ${srcPath}`);
    }
    const stat = fs.statSync(srcPath);
    if (stat.size < 128) throw new Error(`音频文件过小: ${srcPath}`);
    const guessed = guessAudioExt(mimeType, srcPath);
    mimeType = guessed.mime;
    localAudioPath = path.join(audioDir, `ch_${String(input.chapterIndex).padStart(5, "0")}${guessed.ext}`);
    if (path.resolve(srcPath) !== path.resolve(localAudioPath)) {
      fs.copyFileSync(srcPath, localAudioPath);
    }
    fileSizeBytes = stat.size;
  } else if (audioUrl) {
    const shouldDownload = input.downloadToServer !== false;
    if (shouldDownload) {
      const resp = await fetch(audioUrl, {
        redirect: "follow",
        headers: {
          "User-Agent": "ai-free-audiobook-mcp-server/2.2",
          ...(input.headers ?? {}),
        },
        signal: AbortSignal.timeout(120_000),
      });
      if (!resp.ok) {
        throw new Error(`下载音频链接失败 (HTTP ${resp.status}): ${audioUrl}`);
      }
      const respMime = resp.headers.get("content-type")?.split(";")[0]?.trim();
      const buf = Buffer.from(await resp.arrayBuffer());
      if (buf.length < 128) throw new Error("下载到的音频内容为空或无效");
      if (buf.length > MAX_AUDIO_FILE_BYTES) throw new Error("单章音频超过 120MB 限制");
      const guessed = guessAudioExt(respMime || mimeType, audioUrl);
      mimeType = guessed.mime;
      localAudioPath = path.join(audioDir, `ch_${String(input.chapterIndex).padStart(5, "0")}${guessed.ext}`);
      fs.writeFileSync(localAudioPath, buf);
      fileSizeBytes = buf.length;
    } else {
      const guessed = guessAudioExt(mimeType, audioUrl);
      mimeType = guessed.mime;
    }
  } else if (input.cloudAudioPath && input.cloudAudioPath.trim()) {
    // Zero-download direct binding for audio already synthesized into Google Drive (e.g. by Colab)
    const cleanCloud = input.cloudAudioPath.trim().replace(/^\/+/, "");
    const guessed = guessAudioExt(mimeType, cleanCloud);
    mimeType = guessed.mime;
    cloudAudioPath = cleanCloud;
    localAudioPath = path.join(audioDir, path.basename(cleanCloud));
    fileSizeBytes = input.fileSizeBytes;
    cloudUploaded = true;
  } else {
    throw new Error("必须提供 audioUrl、audioBase64、serverFilePath 或 cloudAudioPath 之一");
  }

  // Mirror to Google Drive if configured (skip if already bound directly from Drive)
  if (localAudioPath && !cloudUploaded) {
    const up = await cloudStorage.uploadRelativeFile(localAudioPath);
    if (up.uploaded && up.cloudPath) {
      cloudAudioPath = up.cloudPath;
      cloudUploaded = true;
    }
  }

  // Parse & align timeline cues
  let rawCues: ChapterAudioCue[] = [];
  let alignmentMode: ChapterAudioAlignmentMode = "auto_weighted";
  if (input.cues && input.cues.length > 0) {
    rawCues = input.cues
      .filter((c) => c.text && c.text.trim())
      .map((c) => ({
        startMs: Math.max(0, Math.round(c.startMs)),
        endMs: Math.max(Math.round(c.startMs) + 40, Math.round(c.endMs)),
        text: c.text.trim(),
      }))
      .sort((a, b) => a.startMs - b.startMs);
    alignmentMode = "exact_cues";
  } else if (input.subtitleText && input.subtitleText.trim()) {
    rawCues = parseSubtitleToCues(input.subtitleText, input.subtitleFormat);
    if (rawCues.length > 0) {
      alignmentMode = "subtitle_parsed";
    }
  }

  let alignedCues: ChapterAudioCue[] | undefined;
  let bodyCoverageRatio = 0;
  if (rawCues.length > 0) {
    if (chapterBody) {
      const res = alignCuesToChapterBody(rawCues, chapterBody);
      alignedCues = res.aligned;
      bodyCoverageRatio = res.coverageRatio;
      if (bodyCoverageRatio < 0.75) {
        warnings.push(
          `注意：时间戳文本与本章正文的逐字匹配度为 ${Math.round(bodyCoverageRatio * 100)}%，建议核对是否漏读/错章以确保零错位高亮。`
        );
      }
    } else {
      alignedCues = rawCues;
    }
  }

  const inferredDurationMs =
    input.durationMs && input.durationMs > 0
      ? Math.round(input.durationMs)
      : alignedCues && alignedCues.length > 0
        ? alignedCues[alignedCues.length - 1].endMs
        : undefined;

  const spokenTextHash = chapterBody
    ? crypto.createHash("sha256").update(normalizeForMatch(chapterBody)).digest("hex").slice(0, 16)
    : undefined;

  const resolvedModelInfo = inferChapterTtsModel({
    ttsModel: input.ttsModel,
    ttsModelLabel: input.ttsModelLabel,
    ttsEngine: input.ttsEngine,
    voiceLabel: input.voiceLabel,
  });

  const record: ChapterAudioRecord = {
    bookId: book.id,
    chapterIndex: input.chapterIndex,
    chapterTitle: resolvedTitle,
    audioUrl,
    headers: input.headers,
    localAudioPath,
    cloudAudioPath,
    mimeType,
    fileSizeBytes,
    durationMs: inferredDurationMs,
    voiceLabel: input.voiceLabel?.trim() || "云端精制音轨",
    ttsModel: resolvedModelInfo.ttsModel,
    ttsModelLabel: resolvedModelInfo.ttsModelLabel,
    ttsEngine: input.ttsEngine?.trim() || undefined,
    spokenTextHash,
    alignmentCues: alignedCues,
    alignmentMode,
    bodyCoverageRatio,
    updatedAt: Date.now(),
  };

  store.upsertChapterAudio(record);

  return {
    record,
    cloudUploaded,
    cuesCount: alignedCues?.length ?? 0,
    bodyCoverageRatio,
    warnings,
  };
}

export interface SyncDriveAudioResult {
  scannedFiles: number;
  boundChapters: number;
  skippedChapters: number;
  unmatchedFiles: number;
  errors: string[];
}

/**
 * Scans Google Drive `audio/<safeBookId>/ch_00000.ogg` (+ optional `ch_00000.cues.json`)
 * written by Colab batch workers and registers them into store.json without downloading audio bytes.
 */
export async function syncDriveAudioForBooks(
  store: JsonStore,
  scanner: LocalLibraryScanner,
  cloudStorage: CloudStorageManager,
  booksDir: string,
  bookIdFilter?: string
): Promise<SyncDriveAudioResult> {
  const remoteFiles = await cloudStorage.listRemoteFiles("audio");
  const fileSet = new Set(remoteFiles);
  const bookBySafeId = new Map<string, string>();
  for (const b of store.getAllBooks()) {
    bookBySafeId.set(safeDirSegment(b.id), b.id);
    bookBySafeId.set(b.id, b.id);
  }

  let scannedFiles = 0;
  let boundChapters = 0;
  let skippedChapters = 0;
  let unmatchedFiles = 0;
  const errors: string[] = [];

  const audioPattern = /^audio\/([^/]+)\/ch_(\d+)\.(ogg|opus|mp3|m4a|wav)$/i;

  for (const relPath of remoteFiles) {
    const m = relPath.match(audioPattern);
    if (!m) continue;
    scannedFiles++;

    const dirSegment = m[1];
    const chapterIndex = parseInt(m[2], 10);
    const bookId = bookBySafeId.get(dirSegment);
    if (!bookId) {
      unmatchedFiles++;
      continue;
    }
    if (bookIdFilter && bookId !== bookIdFilter) {
      continue;
    }

    const baseNoExt = relPath.replace(/\.[^.]+$/, "");
    const cuesPath = `${baseNoExt}.cues.json`;
    const existing = store.getChapterAudio(bookId, chapterIndex);

    let cuesMeta: any = null;
    if (fileSet.has(cuesPath)) {
      cuesMeta = await cloudStorage.readRemoteJson(cuesPath);
    }

    if (
      existing &&
      existing.cloudAudioPath === relPath &&
      (!cuesMeta?.spokenTextHash || existing.spokenTextHash === cuesMeta.spokenTextHash) &&
      (!cuesMeta?.cues?.length || (existing.alignmentCues?.length ?? 0) > 0)
    ) {
      skippedChapters++;
      continue;
    }

    try {
      await attachChapterAudio(store, scanner, cloudStorage, booksDir, {
        bookId,
        chapterIndex,
        chapterTitle: typeof cuesMeta?.chapterTitle === "string" ? cuesMeta.chapterTitle : undefined,
        cloudAudioPath: relPath,
        mimeType: typeof cuesMeta?.mimeType === "string" ? cuesMeta.mimeType : "audio/ogg",
        durationMs: typeof cuesMeta?.durationMs === "number" ? cuesMeta.durationMs : undefined,
        fileSizeBytes: typeof cuesMeta?.fileSizeBytes === "number" ? cuesMeta.fileSizeBytes : undefined,
        voiceLabel: typeof cuesMeta?.voiceLabel === "string" ? cuesMeta.voiceLabel : "云端精制音轨(Colab)",
        ttsModel: typeof cuesMeta?.ttsModel === "string" ? cuesMeta.ttsModel : undefined,
        ttsModelLabel: typeof cuesMeta?.ttsModelLabel === "string" ? cuesMeta.ttsModelLabel : undefined,
        ttsEngine: typeof cuesMeta?.engine === "string" ? cuesMeta.engine : undefined,
        cues: Array.isArray(cuesMeta?.cues) ? cuesMeta.cues : undefined,
      });
      boundChapters++;
    } catch (err: any) {
      errors.push(`${relPath}: ${err?.message ?? String(err)}`);
    }
  }

  return { scannedFiles, boundChapters, skippedChapters, unmatchedFiles, errors };
}
