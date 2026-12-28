import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import dns from "node:dns/promises";
import net from "node:net";
import AdmZip from "adm-zip";
import { BookRecord } from "./types.js";
import { JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import { CloudStorageManager } from "./cloudStorage.js";

const MAX_DOWNLOAD_BYTES = 100 * 1024 * 1024; // 100 MB
const DOWNLOAD_TIMEOUT_MS = 60_000;
const MAX_REDIRECTS = 5;

function isPrivateIp(ip: string): boolean {
  if (net.isIPv4(ip)) {
    const parts = ip.split(".").map(Number);
    if (parts[0] === 10) return true; // 10.0.0.0/8
    if (parts[0] === 127) return true; // 127.0.0.0/8
    if (parts[0] === 0) return true; // 0.0.0.0/8
    if (parts[0] === 169 && parts[1] === 254) return true; // link-local / cloud metadata
    if (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31) return true; // 172.16.0.0/12
    if (parts[0] === 192 && parts[1] === 168) return true; // 192.168.0.0/16
    if (parts[0] === 100 && parts[1] >= 64 && parts[1] <= 127) return true; // CGNAT
    return false;
  }
  if (net.isIPv6(ip)) {
    const lower = ip.toLowerCase();
    if (lower === "::1" || lower === "::") return true;
    if (lower.startsWith("fc") || lower.startsWith("fd")) return true; // ULA
    if (lower.startsWith("fe8") || lower.startsWith("fe9") || lower.startsWith("fea") || lower.startsWith("feb")) {
      return true; // link-local
    }
    if (lower.startsWith("::ffff:")) {
      const mapped = lower.slice(7);
      if (net.isIPv4(mapped)) return isPrivateIp(mapped);
    }
    return false;
  }
  return true;
}

async function assertSafePublicUrl(rawUrl: string): Promise<URL> {
  let parsed: URL;
  try {
    parsed = new URL(rawUrl);
  } catch {
    throw new Error(`无效的下载链接: ${rawUrl}`);
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error(`仅支持 http/https 下载链接，当前协议: ${parsed.protocol}`);
  }
  const hostname = parsed.hostname.replace(/^\[|\]$/g, "");
  if (!hostname || hostname.toLowerCase() === "localhost") {
    throw new Error("禁止访问本地/回环地址");
  }
  if (net.isIP(hostname)) {
    if (isPrivateIp(hostname)) {
      throw new Error(`禁止访问内网或保留 IP 地址: ${hostname}`);
    }
    return parsed;
  }
  const addrs = await dns.lookup(hostname, { all: true });
  if (!addrs.length) {
    throw new Error(`无法解析域名: ${hostname}`);
  }
  for (const a of addrs) {
    if (isPrivateIp(a.address)) {
      throw new Error(`域名 ${hostname} 解析到内网地址 (${a.address})，已拒绝访问`);
    }
  }
  return parsed;
}

function isZipBuffer(buf: Buffer): boolean {
  return buf.length >= 4 && buf[0] === 0x50 && buf[1] === 0x4b && (buf[2] === 0x03 || buf[2] === 0x05);
}

function looksLikeHtmlPage(text: string): boolean {
  const head = text.slice(0, 2048).trim().toLowerCase();
  if (
    head.startsWith("<!doctype html") ||
    head.startsWith("<html") ||
    head.includes("<head>") ||
    (head.includes("<title>") && head.includes("<body"))
  ) {
    return true;
  }
  if (head.includes("cloudflare") && head.includes("challenge")) return true;
  return false;
}

function extractFilenameFromHeader(contentDisposition: string | null, urlObj: URL): string {
  if (contentDisposition) {
    const utf8Match = contentDisposition.match(/filename\*=UTF-8''([^;\r\n]+)/i);
    if (utf8Match?.[1]) {
      try {
        return decodeURIComponent(utf8Match[1].replace(/["']/g, "")).trim();
      } catch {
        // fallback
      }
    }
    const plainMatch = contentDisposition.match(/filename="?([^";\r\n]+)"?/i);
    if (plainMatch?.[1]) {
      return plainMatch[1].trim();
    }
  }
  const lastSeg = urlObj.pathname.split("/").filter(Boolean).pop() ?? "";
  try {
    return decodeURIComponent(lastSeg);
  } catch {
    return lastSeg;
  }
}

function sanitizeFileSlug(name: string): string {
  const cleaned = name.replace(/[\\/:*?"<>|\r\n]+/g, "_").trim();
  return cleaned.slice(0, 60) || "novel";
}

async function fetchBinaryWithRedirects(
  rawUrl: string,
  customHeaders?: Record<string, string>
): Promise<{ buffer: Buffer; finalUrl: URL; contentType: string; contentDisposition: string | null }> {
  let currentUrl = rawUrl;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    const urlObj = await assertSafePublicUrl(currentUrl);
    const resp = await fetch(urlObj.toString(), {
      method: "GET",
      redirect: "manual",
      headers: {
        "User-Agent":
          "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        Accept: "*/*",
        ...(customHeaders ?? {}),
      },
      signal: AbortSignal.timeout(DOWNLOAD_TIMEOUT_MS),
    });

    if (resp.status >= 300 && resp.status < 400) {
      const loc = resp.headers.get("location");
      if (!loc) {
        throw new Error(`HTTP ${resp.status} 重定向缺少 Location 头`);
      }
      currentUrl = new URL(loc, urlObj).toString();
      continue;
    }

    if (!resp.ok) {
      throw new Error(`下载失败: HTTP ${resp.status} ${resp.statusText}`);
    }

    const contentLength = Number(resp.headers.get("content-length") ?? 0);
    if (contentLength > MAX_DOWNLOAD_BYTES) {
      throw new Error(`文件过大 (${Math.round(contentLength / 1024 / 1024)}MB)，超过上限 100MB`);
    }

    const chunks: Buffer[] = [];
    let total = 0;
    const reader = resp.body?.getReader();
    if (!reader) {
      throw new Error("响应体为空");
    }
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value) {
        total += value.byteLength;
        if (total > MAX_DOWNLOAD_BYTES) {
          await reader.cancel().catch(() => {});
          throw new Error("下载体积超过上限 100MB");
        }
        chunks.push(Buffer.from(value));
      }
    }

    const buffer = Buffer.concat(chunks, total);
    if (buffer.length === 0) {
      throw new Error("下载内容为空 (0 bytes)");
    }

    return {
      buffer,
      finalUrl: urlObj,
      contentType: (resp.headers.get("content-type") ?? "").toLowerCase(),
      contentDisposition: resp.headers.get("content-disposition"),
    };
  }
  throw new Error(`重定向次数超过上限 (${MAX_REDIRECTS})`);
}

export interface ImportUrlParams {
  url: string;
  bookId?: string;
  title?: string;
  author?: string;
  description?: string;
  category?: string;
  coverUrl?: string | null;
  headers?: Record<string, string>;
  aiTags?: string[];
  aiReviewSummary?: string;
  aiWarningNotes?: string;
  aiRating?: number;
  chapterRegex?: string;
}

export async function importBookFromUrl(
  store: JsonStore,
  scanner: LocalLibraryScanner,
  params: ImportUrlParams,
  cloudStorage?: CloudStorageManager
): Promise<{
  book: BookRecord;
  detectedFormat: "txt" | "epub";
  fileSize: number;
  cloudUploaded: boolean;
}> {
  const { buffer, finalUrl, contentType, contentDisposition } = await fetchBinaryWithRedirects(
    params.url,
    params.headers
  );

  const downloadsDir = path.join(scanner.getBooksDir(), "ai-downloads");
  fs.mkdirSync(downloadsDir, { recursive: true });

  const headerFilename = extractFilenameFromHeader(contentDisposition, finalUrl);
  const guessedBaseTitle =
    params.title?.trim() ||
    (headerFilename ? path.basename(headerFilename, path.extname(headerFilename)) : "") ||
    `AI下载小说_${Date.now()}`;

  const bookId =
    params.bookId?.trim() ||
    `ai_url_${crypto.createHash("md5").update(params.url.trim()).digest("hex").slice(0, 12)}`;

  let finalExt: "txt" | "epub" = "txt";
  let payloadBuffer = buffer;

  if (isZipBuffer(buffer)) {
    const zip = new AdmZip(buffer);
    const entries = zip.getEntries().filter((e) => !e.isDirectory);
    const isEpub = entries.some(
      (e) =>
        e.entryName.replace(/\\/g, "/").toLowerCase() === "meta-inf/container.xml" ||
        e.entryName.toLowerCase().endsWith(".opf")
    );
    if (isEpub) {
      finalExt = "epub";
    } else {
      // ZIP archive containing TXT or EPUB novel file — pick largest valid entry
      const candidateEpub = entries
        .filter((e) => e.entryName.toLowerCase().endsWith(".epub"))
        .sort((a, b) => b.header.size - a.header.size)[0];
      const candidateTxt = entries
        .filter((e) => e.entryName.toLowerCase().endsWith(".txt"))
        .sort((a, b) => b.header.size - a.header.size)[0];
      if (candidateEpub) {
        finalExt = "epub";
        payloadBuffer = candidateEpub.getData();
      } else if (candidateTxt) {
        finalExt = "txt";
        payloadBuffer = candidateTxt.getData();
      } else {
        throw new Error("下载的是 ZIP 压缩包，但内部未找到 .txt 或 .epub 小说文件");
      }
    }
  } else {
    const decodedSample = scanner.decodeBufferAuto(buffer.subarray(0, Math.min(buffer.length, 4096)));
    if (contentType.includes("text/html") || looksLikeHtmlPage(decodedSample)) {
      throw new Error(
        "下载链接返回的是 HTML 网页（可能是防盗链、404 页面、网盘跳转页或人机验证），而非小说 TXT/EPUB 直链"
      );
    }
    if (
      contentType.includes("application/pdf") ||
      contentType.includes("image/") ||
      contentType.includes("video/")
    ) {
      throw new Error(`不支持的文件类型: ${contentType}`);
    }
    finalExt = "txt";
  }

  const fileSlug = sanitizeFileSlug(`${bookId}_${guessedBaseTitle}`);
  const savedFilePath = path.join(downloadsDir, `${fileSlug}.${finalExt}`);

  if (finalExt === "txt") {
    // Normalize to clean UTF-8 on disk
    const decodedText = scanner.decodeBufferAuto(payloadBuffer);
    if (decodedText.replace(/\s+/g, "").length < 20) {
      throw new Error("下载的 TXT 文件有效正文字数过少（不足 20 字），疑似无效链接");
    }
    fs.writeFileSync(savedFilePath, decodedText, "utf-8");
  } else {
    fs.writeFileSync(savedFilePath, payloadBuffer);
  }

  scanner.invalidateCache(savedFilePath);
  const parsed = scanner.parseBookFile(savedFilePath, undefined, params.chapterRegex);
  if (parsed.chapters.length === 0 || parsed.totalWordCount === 0) {
    try {
      fs.unlinkSync(savedFilePath);
    } catch {
      // ignore
    }
    throw new Error("文件下载成功但未能解析出有效章节正文");
  }

  const existing = store.getBook(bookId);
  const now = Date.now();
  const record: BookRecord = {
    id: bookId,
    title: params.title?.trim() || parsed.title || guessedBaseTitle,
    author:
      params.author?.trim() ||
      (parsed.author && !parsed.author.startsWith("服务端本地") ? parsed.author : "佚名"),
    coverUrl: params.coverUrl !== undefined ? params.coverUrl : (existing?.coverUrl ?? null),
    description: params.description?.trim() || parsed.description,
    sourceType: "AI_URL",
    sourceId: "ai_mcp",
    remoteBookUrl: params.url.trim(),
    localFilePath: savedFilePath,
    chaptersJsonPath: undefined,
    totalWordCount: parsed.totalWordCount,
    totalChapters: parsed.chapters.length,
    currentChapterIndex: existing?.currentChapterIndex ?? 0,
    currentParagraphIndex: existing?.currentParagraphIndex ?? 0,
    scrollOffset: existing?.scrollOffset ?? 0,
    lastReadTime: existing?.lastReadTime ?? now,
    updatedAt: now,
    aiTags: params.aiTags ?? existing?.aiTags ?? [],
    aiReviewSummary: params.aiReviewSummary ?? existing?.aiReviewSummary ?? "",
    aiWarningNotes: params.aiWarningNotes ?? existing?.aiWarningNotes ?? "",
    aiRating: params.aiRating ?? existing?.aiRating ?? 0,
    aiUpdatedAt:
      params.aiTags || params.aiReviewSummary || params.aiWarningNotes || params.aiRating
        ? now
        : (existing?.aiUpdatedAt ?? 0),
    category: params.category?.trim() || existing?.category || "AI 下载",
  };

  const saved = store.upsertBook(record, {
    forceOverwriteMeta: true,
    allowResurrect: true,
    emitReason: existing ? "book_updated" : "book_added",
  })!;

  let cloudUploaded = false;
  if (cloudStorage) {
    const up = await cloudStorage.uploadBookFiles(saved, store);
    cloudUploaded = up.uploaded;
  }

  return {
    book: store.getBook(saved.id) ?? saved,
    detectedFormat: finalExt,
    fileSize: payloadBuffer.length,
    cloudUploaded,
  };
}

export interface PushBookTextParams {
  bookId?: string;
  mode?: "create" | "append" | "replace";
  title?: string;
  author?: string;
  description?: string;
  category?: string;
  coverUrl?: string | null;
  content?: string;
  chapters?: Array<{ title: string; content: string }>;
  chapterRegex?: string;
  aiTags?: string[];
  aiReviewSummary?: string;
  aiWarningNotes?: string;
  aiRating?: number;
}

function writePushedBookFiles(
  scanner: LocalLibraryScanner,
  txtPath: string,
  text: string,
  jsonPath: string | undefined,
  json: string | undefined,
  chapterRegex: string | undefined,
  minimumChapters: number
) {
  const suffix = `.${crypto.randomBytes(6).toString("hex")}`;
  const files = [{ dest: txtPath, content: text }];
  if (jsonPath && json !== undefined) files.push({ dest: jsonPath, content: json });
  const staged = files.map(({ dest, content }) => ({
    dest, content, temp: `${dest}${suffix}.tmp`, backup: `${dest}${suffix}.bak`,
    backedUp: false, published: false,
  }));

  try {
    for (const file of staged) {
      fs.writeFileSync(file.temp, file.content, { encoding: "utf8", flag: "wx" });
    }
    const parsed = scanner.parseBookFile(staged[0].temp, staged[1]?.temp, chapterRegex);
    if (parsed.totalWordCount === 0 || parsed.chapters.length < minimumChapters) {
      throw new Error("推送后的正文为空或章节不完整");
    }
    for (const file of staged) {
      if (fs.existsSync(file.dest)) {
        fs.linkSync(file.dest, file.backup);
        file.backedUp = true;
      }
    }
    for (const file of staged) {
      fs.renameSync(file.temp, file.dest);
      file.published = true;
      scanner.invalidateCache(file.dest);
    }
    return parsed;
  } catch (err) {
    for (const file of staged) {
      if (!file.published) continue;
      try {
        if (file.backedUp) fs.renameSync(file.backup, file.dest);
        else fs.rmSync(file.dest);
      } catch (rollbackError) {
        // Retain the backup if the filesystem also refuses the rollback.
        file.backedUp = false;
        console.error("[Downloader] Failed to roll back " + file.dest, rollbackError);
      }
    }
    throw err;
  } finally {
    for (const file of staged) {
      scanner.invalidateCache(file.temp);
      fs.rmSync(file.temp, { force: true });
      if (file.backedUp) fs.rmSync(file.backup, { force: true });
    }
  }
}

const bookTextWrites = new WeakMap<JsonStore, Map<string, Promise<unknown>>>();

export async function pushBookText(
  store: JsonStore,
  scanner: LocalLibraryScanner,
  params: PushBookTextParams,
  cloudStorage?: CloudStorageManager
) {
  const bookId = params.bookId?.trim();
  if (!bookId) return writeBookText(store, scanner, params, cloudStorage);

  // Serialize a book's local publish and upload so an older append cannot finish uploading last.
  let writes = bookTextWrites.get(store);
  if (!writes) {
    writes = new Map();
    bookTextWrites.set(store, writes);
  }
  const previous = writes.get(bookId);
  const task = (previous ?? Promise.resolve())
    .catch(() => {})
    .then(() => writeBookText(store, scanner, params, cloudStorage));
  writes.set(bookId, task);
  try {
    return await task;
  } finally {
    if (writes.get(bookId) === task) writes.delete(bookId);
  }
}

async function writeBookText(
  store: JsonStore,
  scanner: LocalLibraryScanner,
  params: PushBookTextParams,
  cloudStorage?: CloudStorageManager
): Promise<{
  book: BookRecord;
  recentChapters: Array<{ index: number; title: string; wordCount: number }>;
  cloudUploaded: boolean;
}> {
  const hasRawContent = typeof params.content === "string" && params.content.trim().length > 0;
  const hasStructuredChapters = Array.isArray(params.chapters) && params.chapters.length > 0;
  if (!hasRawContent && !hasStructuredChapters) {
    throw new Error("请至少提供 content（纯文本正文）或 chapters（结构化章节数组）");
  }

  const textsDir = path.join(scanner.getBooksDir(), "ai-texts");
  fs.mkdirSync(textsDir, { recursive: true });

  const requestedBookId = params.bookId?.trim();
  const existing = requestedBookId ? store.getBook(requestedBookId) : undefined;
  const effectiveMode = params.mode ?? (existing ? "append" : "create");
  const appending = existing && effectiveMode === "append" ? existing : undefined;
  const bookId = requestedBookId || `ai_txt_${crypto.randomBytes(6).toString("hex")}`;
  const bookTitle = params.title?.trim() || existing?.title || "AI 投喂小说";
  const bookAuthor = params.author?.trim() || existing?.author || "佚名";
  const regex = params.chapterRegex ? scanner.compileRegex(params.chapterRegex) : undefined;

  let previous: ReturnType<LocalLibraryScanner["parseBookFile"]> | undefined;
  let oldChapters: Array<{ title: string; content: string }> = [];
  let previousIsTxt = false;
  if (appending) {
    const usesStructured = Boolean(appending.chaptersJsonPath || appending.cloudChaptersJsonPath);
    let sourcePath = usesStructured ? appending.chaptersJsonPath : appending.localFilePath;
    if ((!sourcePath || !fs.existsSync(sourcePath)) && cloudStorage) {
      const restored = await cloudStorage.ensureBookLocal(appending, store);
      if (!restored) throw new Error("无法恢复原书正文，取消追加");
      if (store.getBook(bookId) !== appending) throw new Error("原书在恢复期间发生变更，请重试追加");
      sourcePath = usesStructured ? appending.chaptersJsonPath : appending.localFilePath;
    }
    if (!sourcePath || !fs.existsSync(sourcePath)) throw new Error("原书正文缺失，取消追加");
    previousIsTxt = !usesStructured && path.extname(sourcePath).toLowerCase() === ".txt";
    try {
      previous = scanner.parseBookFile(sourcePath, usesStructured ? sourcePath : undefined, params.chapterRegex);
      oldChapters = usesStructured
        ? JSON.parse(fs.readFileSync(sourcePath, "utf8")).chapters
        : previous.chapters.map(({ title, content }) => ({ title, content }));
    } catch (err) {
      throw new Error("原书正文无法读取，取消追加", { cause: err });
    }
    if (previous.totalWordCount === 0 || previous.chapters.length < appending.totalChapters) {
      throw new Error("原书正文为空或章节不完整，取消追加");
    }
  }

  const txtFilePath = existing?.localFilePath?.toLowerCase().endsWith(".txt")
    ? existing.localFilePath
    : path.join(textsDir, `${sanitizeFileSlug(bookId)}.txt`);
  const cleanIncoming = hasRawContent ? params.content!.replace(/\r\n?/g, "\n").trim() : "";
  const useStructured = hasStructuredChapters || (appending && !previousIsTxt);
  const chaptersJsonPath = useStructured
    ? existing?.chaptersJsonPath ?? path.join(textsDir, `${sanitizeFileSlug(bookId)}.chapters.json`)
    : undefined;

  let txt = cleanIncoming;
  let chaptersJson: string | undefined;
  if (chaptersJsonPath) {
    const newChapters = hasStructuredChapters
      ? params.chapters!.map((ch, index) => ({
          title: String(ch.title || `第 ${oldChapters.length + index + 1} 章`).trim(),
          content: String(ch.content ?? "").replace(/\r\n?/g, "\n").trim(),
        })).filter((ch) => ch.content.length > 0)
      : scanner.parseTxtText(cleanIncoming, bookTitle, regex).chapters;
    if (newChapters.length === 0) throw new Error("追加或推送的章节没有有效正文内容");
    const chapters = [...oldChapters, ...newChapters.map(({ title, content }) => ({ title, content }))];
    chaptersJson = JSON.stringify({
      title: bookTitle,
      author: bookAuthor,
      description: params.description?.trim() || previous?.description || existing?.description || "",
      chapters,
    }, null, 2);
    txt = chapters.map(({ title, content }) => `${title}\n\n${content}`).join("\n\n");
  } else if (appending) {
    const original = scanner.decodeBufferAuto(fs.readFileSync(txtFilePath));
    txt = `${original}\n\n${cleanIncoming}`;
  }

  const parsed = writePushedBookFiles(
    scanner, txtFilePath, txt, chaptersJsonPath, chaptersJson, params.chapterRegex, previous?.chapters.length ?? 0
  );
  if (effectiveMode === "replace" && !chaptersJsonPath && existing?.chaptersJsonPath) {
    try {
      fs.rmSync(existing.chaptersJsonPath, { force: true });
      scanner.invalidateCache(existing.chaptersJsonPath);
    } catch {
      // Match the existing best-effort cleanup of the superseded chapter file.
    }
  }

  const now = Date.now();
  const record: BookRecord = {
    id: bookId,
    title: bookTitle,
    author: bookAuthor,
    coverUrl: params.coverUrl !== undefined ? params.coverUrl : (existing?.coverUrl ?? null),
    description:
      params.description?.trim() ||
      existing?.description ||
      `AI 直传文本，共 ${parsed.chapters.length} 章，约 ${parsed.totalWordCount} 字`,
    sourceType: "AI_TEXT",
    sourceId: "ai_mcp",
    remoteBookUrl: existing?.remoteBookUrl ?? null,
    localFilePath: txtFilePath,
    chaptersJsonPath,
    totalWordCount: parsed.totalWordCount,
    totalChapters: parsed.chapters.length,
    currentChapterIndex: existing?.currentChapterIndex ?? 0,
    currentParagraphIndex: existing?.currentParagraphIndex ?? 0,
    scrollOffset: existing?.scrollOffset ?? 0,
    lastReadTime: existing?.lastReadTime ?? now,
    updatedAt: now,
    aiTags: params.aiTags ?? existing?.aiTags ?? [],
    aiReviewSummary: params.aiReviewSummary ?? existing?.aiReviewSummary ?? "",
    aiWarningNotes: params.aiWarningNotes ?? existing?.aiWarningNotes ?? "",
    aiRating: params.aiRating ?? existing?.aiRating ?? 0,
    aiUpdatedAt:
      params.aiTags || params.aiReviewSummary || params.aiWarningNotes || params.aiRating
        ? now
        : (existing?.aiUpdatedAt ?? 0),
    category: params.category?.trim() || existing?.category || "AI 投喂",
  };

  const saved = store.upsertBook(record, {
    forceOverwriteMeta: true,
    allowResurrect: true,
    emitReason: existing ? "book_updated" : "book_added",
  })!;

  let cloudUploaded = false;
  if (cloudStorage) {
    const up = await cloudStorage.uploadBookFiles(saved, store);
    cloudUploaded = up.uploaded;
  }

  const recentChapters = parsed.chapters.slice(-5).map((c) => ({
    index: c.index,
    title: c.title,
    wordCount: c.wordCount,
  }));

  return { book: store.getBook(saved.id) ?? saved, recentChapters, cloudUploaded };
}

const MAX_WEBPAGE_BYTES = 2 * 1024 * 1024; // 2 MB cap for safe HTML inspection

export interface SafeWebPageResult {
  finalUrl: string;
  contentType: string;
  title: string;
  textSnippet: string;
  links: Array<{ text: string; url: string }>;
}

/**
 * Strictly sandboxed HTTP GET webpage fetcher for the built-in book-hunting agent.
 * Reuses SSRF protection (`assertSafePublicUrl`), strict size/timeout caps, and returns
 * sanitized text + resolved links (zero shell execution, zero disk write).
 */
export async function fetchWebPageSafe(
  scanner: LocalLibraryScanner,
  rawUrl: string,
  customHeaders?: Record<string, string>,
  maxTextChars = 8000,
  maxLinks = 60
): Promise<SafeWebPageResult> {
  let currentUrl = rawUrl;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    const urlObj = await assertSafePublicUrl(currentUrl);
    const resp = await fetch(urlObj.toString(), {
      method: "GET",
      redirect: "manual",
      headers: {
        "User-Agent":
          "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        Accept: "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.8",
        "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
        ...(customHeaders ?? {}),
      },
      signal: AbortSignal.timeout(25_000),
    });

    if (resp.status >= 300 && resp.status < 400) {
      const loc = resp.headers.get("location");
      if (!loc) throw new Error(`HTTP ${resp.status} 重定向缺少 Location`);
      currentUrl = new URL(loc, urlObj).toString();
      continue;
    }

    if (!resp.ok) {
      throw new Error(`网页抓取失败: HTTP ${resp.status} ${resp.statusText}`);
    }

    const reader = resp.body?.getReader();
    if (!reader) throw new Error("响应体为空");
    const chunks: Buffer[] = [];
    let total = 0;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value) {
        total += value.byteLength;
        if (total > MAX_WEBPAGE_BYTES) {
          chunks.push(Buffer.from(value).subarray(0, Math.max(0, value.byteLength - (total - MAX_WEBPAGE_BYTES))));
          await reader.cancel().catch(() => {});
          break;
        }
        chunks.push(Buffer.from(value));
      }
    }

    const buf = Buffer.concat(chunks);
    const html = scanner.decodeBufferAuto(buf);
    const contentType = (resp.headers.get("content-type") ?? "").toLowerCase();

    const titleMatch = html.match(/<title[^>]*>([\s\S]*?)<\/title>/i);
    const title = (titleMatch?.[1] ?? "").replace(/<[^>]+>/g, "").replace(/\s+/g, " ").trim();

    const links: Array<{ text: string; url: string }> = [];
    const seen = new Set<string>();
    const linkRe = /<a\s+[^>]*href\s*=\s*["']([^"'#]+)["'][^>]*>([\s\S]*?)<\/a>/gi;
    let m: RegExpExecArray | null;
    while ((m = linkRe.exec(html)) !== null && links.length < maxLinks) {
      const href = m[1].trim();
      const anchorText = m[2].replace(/<[^>]+>/g, "").replace(/\s+/g, " ").trim();
      if (!href || href.toLowerCase().startsWith("javascript:") || !anchorText) continue;
      try {
        const resolved = new URL(href, urlObj).toString();
        if (!resolved.startsWith("http://") && !resolved.startsWith("https://")) continue;
        if (seen.has(resolved)) continue;
        seen.add(resolved);
        links.push({ text: anchorText.slice(0, 80), url: resolved });
      } catch {
        // ignore invalid href
      }
    }

    const stripped = html
      .replace(/<script[\s\S]*?<\/script>/gi, " ")
      .replace(/<style[\s\S]*?<\/style>/gi, " ")
      .replace(/<noscript[\s\S]*?<\/noscript>/gi, " ")
      .replace(/<(br|p|div|li|h[1-6]|tr)\b[^>]*>/gi, "\n")
      .replace(/<[^>]+>/g, "")
      .replace(/&nbsp;/gi, " ")
      .replace(/&lt;/gi, "<")
      .replace(/&gt;/gi, ">")
      .replace(/&amp;/gi, "&")
      .replace(/&quot;/gi, '"')
      .replace(/[ \t]+/g, " ")
      .replace(/\n{3,}/g, "\n\n")
      .trim();

    return {
      finalUrl: urlObj.toString(),
      contentType,
      title,
      textSnippet: stripped.slice(0, Math.min(Math.max(500, maxTextChars), 16000)),
      links,
    };
  }
  throw new Error(`重定向次数超过上限 (${MAX_REDIRECTS})`);
}
