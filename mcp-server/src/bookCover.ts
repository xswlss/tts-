import fs from "node:fs";
import path from "node:path";
import dns from "node:dns/promises";
import net from "node:net";
import { BookRecord } from "./types.js";
import { JsonStore } from "./store.js";
import { CloudStorageManager } from "./cloudStorage.js";

const MAX_COVER_BYTES = 15 * 1024 * 1024; // 15 MB
const DOWNLOAD_TIMEOUT_MS = 25_000;
const MAX_REDIRECTS = 5;

export interface SetBookCoverInput {
  bookId: string;
  imageUrl?: string;
  headers?: Record<string, string>;
  downloadToServer?: boolean;
  imageBase64?: string;
  mimeType?: string;
  serverFilePath?: string;
  clear?: boolean;
}

export interface SetBookCoverResult {
  book: BookRecord;
  coverUrl: string | null;
  hostedOnServer: boolean;
  cloudUploaded: boolean;
  mimeType?: string;
  fileSizeBytes?: number;
}

function isPrivateIp(ip: string): boolean {
  if (net.isIPv4(ip)) {
    const parts = ip.split(".").map(Number);
    if (parts[0] === 10 || parts[0] === 127 || parts[0] === 0) return true;
    if (parts[0] === 169 && parts[1] === 254) return true;
    if (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31) return true;
    if (parts[0] === 192 && parts[1] === 168) return true;
    if (parts[0] === 100 && parts[1] >= 64 && parts[1] <= 127) return true;
    return false;
  }
  if (net.isIPv6(ip)) {
    const lower = ip.toLowerCase();
    if (lower === "::1" || lower === "::") return true;
    if (lower.startsWith("fc") || lower.startsWith("fd") || lower.startsWith("fe8") || lower.startsWith("fe9") || lower.startsWith("fea") || lower.startsWith("feb")) {
      return true;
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
    throw new Error(`无效的图片链接: ${rawUrl}`);
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error(`仅支持 http/https 图片链接，当前协议: ${parsed.protocol}`);
  }
  const hostname = parsed.hostname.replace(/^\[|\]$/g, "");
  if (!hostname || hostname.toLowerCase() === "localhost") {
    throw new Error("禁止访问本地/回环地址");
  }
  if (net.isIP(hostname)) {
    if (isPrivateIp(hostname)) throw new Error(`禁止访问内网或保留 IP 地址: ${hostname}`);
    return parsed;
  }
  const addrs = await dns.lookup(hostname, { all: true });
  if (!addrs.length) throw new Error(`无法解析域名: ${hostname}`);
  for (const a of addrs) {
    if (isPrivateIp(a.address)) {
      throw new Error(`域名 ${hostname} 解析到内网地址 (${a.address})，已拒绝访问`);
    }
  }
  return parsed;
}

export function detectImageFormat(buf: Buffer): { mimeType: string; ext: string } | null {
  if (buf.length < 12) return null;
  // JPEG: FF D8 FF
  if (buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff) {
    return { mimeType: "image/jpeg", ext: "jpg" };
  }
  // PNG: 89 50 4E 47 0D 0A 1A 0A
  if (buf[0] === 0x89 && buf[1] === 0x50 && buf[2] === 0x4e && buf[3] === 0x47) {
    return { mimeType: "image/png", ext: "png" };
  }
  // GIF: GIF87a / GIF89a
  if (buf[0] === 0x47 && buf[1] === 0x49 && buf[2] === 0x46 && buf[3] === 0x38) {
    return { mimeType: "image/gif", ext: "gif" };
  }
  // WebP: RIFF....WEBP
  if (
    buf[0] === 0x52 && buf[1] === 0x49 && buf[2] === 0x46 && buf[3] === 0x46 &&
    buf[8] === 0x57 && buf[9] === 0x45 && buf[10] === 0x42 && buf[11] === 0x50
  ) {
    return { mimeType: "image/webp", ext: "webp" };
  }
  // BMP: 42 4D
  if (buf[0] === 0x42 && buf[1] === 0x4d) {
    return { mimeType: "image/bmp", ext: "bmp" };
  }
  return null;
}

async function fetchImageSafe(rawUrl: string, headers?: Record<string, string>): Promise<Buffer> {
  let currentUrl = rawUrl;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    const parsed = await assertSafePublicUrl(currentUrl);
    const mergedHeaders: Record<string, string> = {
      "User-Agent":
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36",
      Accept: "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
      Referer: `${parsed.protocol}//${parsed.host}/`,
      ...(headers ?? {}),
    };
    const resp = await fetch(parsed.toString(), {
      method: "GET",
      headers: mergedHeaders,
      redirect: "manual",
      signal: AbortSignal.timeout(DOWNLOAD_TIMEOUT_MS),
    });

    if (resp.status >= 300 && resp.status < 400) {
      const loc = resp.headers.get("location");
      if (!loc) throw new Error(`图片链接重定向缺少 Location (HTTP ${resp.status})`);
      currentUrl = new URL(loc, parsed).toString();
      continue;
    }

    if (!resp.ok) {
      throw new Error(`下载封面图片失败 (HTTP ${resp.status})`);
    }

    const contentLen = Number(resp.headers.get("content-length") ?? "0");
    if (contentLen > MAX_COVER_BYTES) {
      throw new Error(`封面图片过大 (${(contentLen / 1024 / 1024).toFixed(1)} MB)，超过 15 MB 限制`);
    }

    const ab = await resp.arrayBuffer();
    const buf = Buffer.from(ab);
    if (buf.length > MAX_COVER_BYTES) {
      throw new Error("封面图片超过 15 MB 限制");
    }
    if (buf.length < 12) {
      throw new Error("下载到的封面内容为空或过短");
    }
    return buf;
  }
  throw new Error("图片链接重定向次数过多");
}

function sanitizeBookIdForFile(bookId: string): string {
  return bookId.replace(/[^a-zA-Z0-9._-]+/g, "_").slice(0, 80) || "book";
}

export async function setBookCover(
  store: JsonStore,
  cloudStorage: CloudStorageManager,
  booksDir: string,
  input: SetBookCoverInput
): Promise<SetBookCoverResult> {
  const existing = store.getBook(input.bookId);
  if (!existing) {
    throw new Error(`书籍不存在: ${input.bookId}`);
  }

  // Clear cover
  if (input.clear) {
    if (existing.localCoverPath && fs.existsSync(existing.localCoverPath)) {
      try { fs.unlinkSync(existing.localCoverPath); } catch { /* ignore */ }
    }
    if (existing.cloudCoverPath) {
      await cloudStorage.deleteRelativeFile(existing.cloudCoverPath);
    }
    const updated: BookRecord = {
      ...existing,
      coverUrl: null,
      localCoverPath: undefined,
      cloudCoverPath: undefined,
      coverMimeType: undefined,
      updatedAt: Date.now(),
    };
    store.upsertBook(updated, { forceOverwriteMeta: true, emitReason: "book_updated" });
    return {
      book: updated,
      coverUrl: null,
      hostedOnServer: false,
      cloudUploaded: false,
    };
  }

  const shouldHost = input.downloadToServer !== false;

  // Direct external URL mode (no server hosting)
  if (input.imageUrl && !shouldHost && !input.imageBase64 && !input.serverFilePath) {
    const parsed = await assertSafePublicUrl(input.imageUrl.trim());
    const directUrl = parsed.toString();
    const updated: BookRecord = {
      ...existing,
      coverUrl: directUrl,
      localCoverPath: undefined,
      cloudCoverPath: undefined,
      coverMimeType: undefined,
      updatedAt: Date.now(),
    };
    store.upsertBook(updated, { forceOverwriteMeta: true, emitReason: "book_updated" });
    return {
      book: updated,
      coverUrl: directUrl,
      hostedOnServer: false,
      cloudUploaded: false,
    };
  }

  let imgBuf: Buffer;
  if (input.imageBase64 && input.imageBase64.trim()) {
    const cleaned = input.imageBase64.trim().replace(/^data:image\/[a-zA-Z0-9.+-]+;base64,/i, "").replace(/\s+/g, "");
    imgBuf = Buffer.from(cleaned, "base64");
    if (imgBuf.length > MAX_COVER_BYTES) {
      throw new Error("Base64 封面图片超过 15 MB 限制");
    }
  } else if (input.serverFilePath && input.serverFilePath.trim()) {
    const absPath = path.resolve(input.serverFilePath.trim());
    if (!fs.existsSync(absPath)) {
      throw new Error(`服务器本地图片文件不存在: ${absPath}`);
    }
    const stat = fs.statSync(absPath);
    if (stat.size > MAX_COVER_BYTES) {
      throw new Error("封面图片文件超过 15 MB 限制");
    }
    imgBuf = fs.readFileSync(absPath);
  } else if (input.imageUrl && input.imageUrl.trim()) {
    imgBuf = await fetchImageSafe(input.imageUrl.trim(), input.headers);
  } else {
    throw new Error("请提供 imageUrl、imageBase64、serverFilePath 之一，或设 clear=true 清除封面");
  }

  const detected = detectImageFormat(imgBuf);
  if (!detected) {
    throw new Error("目标内容不是有效的图片格式（仅支持 JPG / PNG / WebP / GIF / BMP，请确认不是 HTML 防盗链错误页）");
  }

  const coversDir = path.join(booksDir, "covers");
  fs.mkdirSync(coversDir, { recursive: true });
  const slug = sanitizeBookIdForFile(existing.id);
  const localPath = path.join(coversDir, `${slug}.${detected.ext}`);

  // Clean up previous cover file if extension changed
  if (existing.localCoverPath && existing.localCoverPath !== localPath && fs.existsSync(existing.localCoverPath)) {
    try { fs.unlinkSync(existing.localCoverPath); } catch { /* ignore */ }
  }
  fs.writeFileSync(localPath, imgBuf);

  const cloudRes = await cloudStorage.uploadRelativeFile(localPath);
  const now = Date.now();
  const hostedUrl = `/api/books/${encodeURIComponent(existing.id)}/cover?v=${now}`;

  const updated: BookRecord = {
    ...existing,
    coverUrl: hostedUrl,
    localCoverPath: localPath,
    cloudCoverPath: cloudRes.cloudPath ?? existing.cloudCoverPath,
    coverMimeType: detected.mimeType,
    updatedAt: now,
  };
  store.upsertBook(updated, { forceOverwriteMeta: true, emitReason: "book_updated" });

  return {
    book: updated,
    coverUrl: hostedUrl,
    hostedOnServer: true,
    cloudUploaded: cloudRes.uploaded,
    mimeType: detected.mimeType,
    fileSizeBytes: imgBuf.length,
  };
}

export async function resolveHostedCoverFile(
  book: BookRecord,
  cloudStorage: CloudStorageManager,
  booksDir: string
): Promise<{ filePath: string; mimeType: string } | null> {
  const restored = await cloudStorage.ensureRelativeFileLocal(book.localCoverPath, book.cloudCoverPath);
  if (restored && fs.existsSync(restored)) {
    const ext = path.extname(restored).toLowerCase();
    const mime =
      book.coverMimeType ||
      (ext === ".png" ? "image/png" : ext === ".webp" ? "image/webp" : ext === ".gif" ? "image/gif" : "image/jpeg");
    return { filePath: restored, mimeType: mime };
  }

  // Fallback scan by book ID slug in covers directory
  const slug = sanitizeBookIdForFile(book.id);
  const coversDir = path.join(booksDir, "covers");
  for (const [ext, mime] of [
    ["jpg", "image/jpeg"],
    ["png", "image/png"],
    ["webp", "image/webp"],
    ["gif", "image/gif"],
  ] as const) {
    const candidate = path.join(coversDir, `${slug}.${ext}`);
    if (fs.existsSync(candidate)) {
      return { filePath: candidate, mimeType: mime };
    }
  }
  return null;
}
