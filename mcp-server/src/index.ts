import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import { Readable } from "node:stream";
import express, { Request, Response, NextFunction } from "express";
import cors from "cors";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { deviceBookId, JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import { CloudStorageManager } from "./cloudStorage.js";
import { AppUpdateManager } from "./appUpdate.js";
import { createAudiobookMcpServer } from "./mcpTools.js";
import { createResearchRouter } from "./research/api.js";
import { publicCatalogueProviders } from "./research/catalogues.js";
import { configuredResearchModel } from "./research/modelGateway.js";
import { ResearchService } from "./research/service.js";
import { ResearchStore } from "./research/store.js";
import { fetchWebPageSafe, importBookFromUrl, pushBookText } from "./downloader.js";
import {
  crawlFanqieBookToServer,
  discoverBooksByTags,
  fetchFanqieBookDetail,
  fetchFanqieChaptersMobile,
} from "./bookSearchEngine.js";
import { attachChapterAudio, syncDriveAudioForBooks } from "./chapterAudio.js";
import { packTimedEdgeBinaryFrame, synthesizeEdgeTtsTimed } from "./edgeTts.js";
import { resolveHostedCoverFile, setBookCover } from "./bookCover.js";
import {
  AudioJobManager,
  TTS_MODEL_CATALOG,
  inferChapterTtsModel,
  normalizeTtsModel,
} from "./audioJobs.js";
import { ColabHeadlessDispatcher, normalizeEnginePreference } from "./colabDispatcher.js";
import { BookRecord, ClientDownloadTaskStatus, DeviceApprovalStatus } from "./types.js";

const PORT = Number(process.env.PORT ?? 3456);
const AUTH_TOKEN = (process.env.MCP_AUTH_TOKEN ?? "").trim();
const BOOKS_DIR = path.resolve(process.env.BOOKS_DIR ?? "./books");
const DATA_DIR = path.resolve(process.env.DATA_DIR ?? "./data");
const CHAPTER_REGEX = process.env.TXT_CHAPTER_REGEX;
const GDRIVE_RCLONE_REMOTE = (process.env.GDRIVE_RCLONE_REMOTE ?? "").trim();
const LOCAL_CACHE_MAX_MB = Number(process.env.LOCAL_CACHE_MAX_MB ?? 200);
const ADMIN_SOCKET_PATH = path.resolve(process.env.ADMIN_SOCKET_PATH ?? path.join(DATA_DIR, "admin.sock"));
const GITHUB_UPDATE_REPO = (process.env.GITHUB_UPDATE_REPO ?? "xswlss/tts-").trim();
const GITHUB_TOKEN = (process.env.GITHUB_TOKEN ?? "").trim();

const store = new JsonStore(DATA_DIR);
const research = new ResearchService(new ResearchStore(path.join(DATA_DIR, "research")), publicCatalogueProviders(),
  { model: configuredResearchModel(process.env) });
const mcpResearchEnabled = Boolean(AUTH_TOKEN) && process.env.MCP_RESEARCH_ENABLED === "1";
const scanner = new LocalLibraryScanner(BOOKS_DIR, CHAPTER_REGEX);
const cloudStorage = new CloudStorageManager(BOOKS_DIR, GDRIVE_RCLONE_REMOTE, LOCAL_CACHE_MAX_MB);
const audioJobs = new AudioJobManager(DATA_DIR, cloudStorage, process.env.COLAB_NOTEBOOK_URL ?? "");
const colabDispatcher = new ColabHeadlessDispatcher(store, scanner, cloudStorage, audioJobs, BOOKS_DIR, DATA_DIR);
const appUpdate = new AppUpdateManager(GITHUB_UPDATE_REPO, GITHUB_TOKEN);
scanner.scanDirectory(store);
appUpdate.startBackgroundWatcher();

const app = express();
app.set("trust proxy", true);
app.use(cors());
app.use(express.json({ limit: "50mb" }));

// Track active SSE responses per approved deviceId so revocation kills streams immediately
const activeSseByDevice = new Map<string, Set<Response>>();

store.onDeviceRevoked((deviceId) => {
  const streams = activeSseByDevice.get(deviceId);
  if (!streams) return;
  for (const res of streams) {
    try {
      res.write(`event: revoked\ndata: ${JSON.stringify({ reason: "device_revoked" })}\n\n`);
      res.end();
    } catch {
      // ignore
    }
  }
  activeSseByDevice.delete(deviceId);
});

function extractClientIp(req: Request): string {
  const fwd = req.headers["x-forwarded-for"];
  if (typeof fwd === "string" && fwd.trim()) {
    return fwd.split(",")[0].trim();
  }
  return req.socket.remoteAddress ?? "unknown";
}

function extractBearerOrQueryToken(req: Request): string {
  const authHeader = req.headers.authorization ?? "";
  if (authHeader.startsWith("Bearer ")) {
    return authHeader.slice(7).trim();
  }
  return typeof req.query.token === "string" ? req.query.token.trim() : "";
}

function extractDeviceId(req: Request): string {
  const hdr = req.headers["x-device-id"];
  if (typeof hdr === "string" && hdr.trim()) return hdr.trim();
  return typeof req.query.deviceId === "string" ? req.query.deviceId.trim() : "";
}

// ==================== Auth Middlewares ====================
// 1. External AI MCP Auth (MCP_AUTH_TOKEN via Bearer / query / path /mcp/<TOKEN>)
function mcpAuthMiddleware(req: Request, res: Response, next: NextFunction): void {
  if (!AUTH_TOKEN) {
    next();
    return;
  }
  const headerOrQuery = extractBearerOrQueryToken(req);
  const pathMatch = req.path.match(/^\/mcp\/([^/]+)\/?$/);
  const pathToken = pathMatch ? decodeURIComponent(pathMatch[1]).trim() : "";
  const token = headerOrQuery || pathToken;
  if (token !== AUTH_TOKEN) {
    res.status(401).json({ ok: false, error: "Unauthorized: invalid MCP token" });
    return;
  }
  next();
}

// 2. Strict Mobile Device Gate (ONLY server-approved devices can access /api/* cloud book features)
function deviceAuthMiddleware(req: Request, res: Response, next: NextFunction): void {
  const deviceId = extractDeviceId(req);
  const token = extractBearerOrQueryToken(req);
  const ip = extractClientIp(req);

  if (!deviceId || !token) {
    res.status(403).json({
      ok: false,
      code: "DEVICE_NOT_APPROVED",
      deviceStatus: "unregistered",
      error: "当前设备尚未获服务器管理员同意，仅可使用本地功能",
    });
    return;
  }

  const check = store.verifyApprovedDevice(deviceId, token, ip);
  if (!check.ok) {
    res.status(403).json({
      ok: false,
      code: "DEVICE_NOT_APPROVED",
      deviceStatus: check.status,
      error:
        check.status === "pending"
          ? "接入申请等待服务器管理员审批，审批前仅可使用本地功能"
          : "当前设备未获授权或已被吊销云端权限，仅可使用本地功能",
    });
    return;
  }

  (req as any).approvedDeviceId = deviceId;
  next();
}

app.use("/api/research", createResearchRouter(research, deviceAuthMiddleware));

// 3. Health Auth (allows either approved mobile device OR MCP_AUTH_TOKEN for server monitoring)
function healthAuthMiddleware(req: Request, res: Response, next: NextFunction): void {
  const token = extractBearerOrQueryToken(req);
  if (AUTH_TOKEN && token === AUTH_TOKEN) {
    next();
    return;
  }
  deviceAuthMiddleware(req, res, next);
}

// ==================== Streamable HTTP MCP Endpoint (External AI) ====================
async function handleMcpPost(req: Request, res: Response): Promise<void> {
  try {
    const rpcMethod = typeof req.body?.method === "string" ? req.body.method : "unknown";
    const toolName = typeof req.body?.params?.name === "string" ? ` (${req.body.params.name})` : "";
    console.log(`[MCP] POST /mcp -> ${rpcMethod}${toolName}`);
    const server = createAudiobookMcpServer(store, scanner, cloudStorage, BOOKS_DIR,
      mcpResearchEnabled && req.headers.authorization === `Bearer ${AUTH_TOKEN}` ? research : undefined);
    const transport = new StreamableHTTPServerTransport({
      sessionIdGenerator: undefined,
    });
    res.on("close", () => {
      transport.close().catch(() => {});
      server.close().catch(() => {});
    });
    await server.connect(transport);
    await transport.handleRequest(req, res, req.body);
  } catch (err: any) {
    console.error("[MCP] Error handling /mcp request:", err);
    if (!res.headersSent) {
      res.status(500).json({ error: err?.message ?? "Internal MCP error" });
    }
  }
}

function handleMcpGet(_req: Request, res: Response): void {
  res.status(200).json({
    ok: true,
    protocol: "MCP Streamable HTTP",
    version: "2.1.0",
    mode: "ai-driven-cloud-bookshelf",
    endpoint: "/mcp",
    hint: "Send JSON-RPC POST requests to /mcp with Authorization: Bearer <TOKEN> or to /mcp/<TOKEN>",
  });
}

app.post(["/mcp", "/mcp/:token"], mcpAuthMiddleware, handleMcpPost);
app.get(["/mcp", "/mcp/:token"], mcpAuthMiddleware, handleMcpGet);
app.delete(["/mcp", "/mcp/:token"], mcpAuthMiddleware, (_req: Request, res: Response) => {
  res.status(204).end();
});

// ==================== Public Static Info Pages (for Google OAuth Branding) ====================
app.get("/", (_req: Request, res: Response) => {
  res
    .status(200)
    .type("text/html; charset=utf-8")
    .send(
      `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>AI 自由听书 - Personal Cloud Reader</title></head><body style="font-family:sans-serif;max-width:640px;margin:40px auto;padding:0 16px;"><h1>AI 自由听书</h1><p>个人自托管小说阅读与听书同步服务（仅限管理员授权设备访问）。</p><p><a href="/privacy">隐私权政策 / Privacy Policy</a></p></body></html>`
    );
});

app.get("/privacy", (_req: Request, res: Response) => {
  res
    .status(200)
    .type("text/html; charset=utf-8")
    .send(
      `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>Privacy Policy - AI 自由听书</title></head><body style="font-family:sans-serif;max-width:640px;margin:40px auto;padding:0 16px;"><h1>Privacy Policy / 隐私权政策</h1><p>本服务为个人自建私有应用，仅用于将用户本人的小说文档备份至其个人 Google Drive，并在管理员明确批准的个人设备间同步阅读进度。不会向任何第三方出售、共享或公开用户数据。</p></body></html>`
    );
});

// ==================== Public App Update Check & Accelerated APK Proxy ====================
app.get("/api/app/latest", async (req: Request, res: Response) => {
  try {
    const force = String(req.query.refresh ?? "") === "1";
    const release = await appUpdate.fetchLatestRelease(force);
    if (!release) {
      res.json({ ok: true, hasRelease: false, release: null });
      return;
    }
    res.json({ ok: true, hasRelease: true, release });
  } catch (err: any) {
    res.status(502).json({ ok: false, error: err?.message ?? "检查最新版本失败" });
  }
});

app.get("/api/app/download", async (_req: Request, res: Response) => {
  try {
    const release = await appUpdate.fetchLatestRelease(false);
    if (!release || !release.apkUrl) {
      res.status(404).json({ ok: false, error: "当前 Release 暂无可下载的 APK 文件" });
      return;
    }
    const upstream = await fetch(release.apkUrl, {
      redirect: "follow",
      headers: { "User-Agent": "ai-free-audiobook-mcp-server/2.1" },
      signal: AbortSignal.timeout(120_000),
    });
    if (!upstream.ok || !upstream.body) {
      res.status(502).json({ ok: false, error: `拉取 GitHub APK 失败 (HTTP ${upstream.status})` });
      return;
    }
    res.setHeader("Content-Type", "application/vnd.android.package-archive");
    res.setHeader(
      "Content-Disposition",
      `attachment; filename="${release.apkName || `ai-free-audiobook-${release.tagName}.apk`}"`
    );
    const len = upstream.headers.get("content-length");
    if (len) res.setHeader("Content-Length", len);
    Readable.fromWeb(upstream.body as any).pipe(res);
  } catch (err: any) {
    if (!res.headersSent) {
      res.status(502).json({ ok: false, error: err?.message ?? "代理下载 APK 失败" });
    }
  }
});

// ==================== Public Device Pairing Endpoints (No Cloud Data Exposed) ====================
app.post("/api/devices/request", (req: Request, res: Response) => {
  const deviceId = String(req.body?.deviceId ?? "").trim();
  const claimSecret = String(req.body?.claimSecret ?? "").trim();
  const deviceName = String(req.body?.deviceName ?? "").trim();
  const model = String(req.body?.model ?? "").trim();
  const appVersion = String(req.body?.appVersion ?? "").trim();
  const hardwareFingerprint = String(req.body?.hardwareFingerprint ?? "").trim();

  if (deviceId.length < 8 || claimSecret.length < 16) {
    res.status(400).json({ ok: false, error: "Invalid deviceId or claimSecret" });
    return;
  }

  const result = store.requestDeviceAccess({
    deviceId,
    deviceName,
    model,
    appVersion,
    claimSecret,
    hardwareFingerprint: hardwareFingerprint || undefined,
    ip: extractClientIp(req),
  });

  res.json({
    ok: true,
    status: result.status,
    pairingCode: result.pairingCode,
    deviceToken: result.deviceToken ?? null,
    autoRebound: result.autoRebound,
    message:
      result.status === "approved"
        ? result.autoRebound
          ? "已识别为此前已同意的同一台手机，自动重新连接成功！"
          : "该设备已获授权"
        : `已提交接入申请（核对码 ${result.pairingCode}），请等待服务器管理员在终端同意`,
  });
});

app.post("/api/devices/status", (req: Request, res: Response) => {
  const deviceId = String(req.body?.deviceId ?? "").trim();
  const claimSecret = String(req.body?.claimSecret ?? "").trim();
  if (!deviceId || !claimSecret) {
    res.status(400).json({ ok: false, error: "Missing deviceId or claimSecret" });
    return;
  }
  const result = store.checkDeviceStatus(deviceId, claimSecret);
  res.json({
    ok: true,
    status: result.status,
    pairingCode: result.pairingCode ?? "",
    deviceToken: result.deviceToken ?? null,
  });
});

// ==================== Health Endpoint ====================
app.get("/api/health", healthAuthMiddleware, async (_req: Request, res: Response) => {
  const allBooks = store.getAllBooks();
  const storage = await cloudStorage.getStats(store);
  res.json({
    ok: true,
    serverName: "ai-free-audiobook-mcp-server",
    version: "2.1.0",
    localBooksCount: allBooks.length,
    pendingTasksCount: store.getPendingDownloadTasks().length,
    revision: store.getRevision(),
    mcpEndpoint: "/mcp",
    storage,
  });
});

// ==================== Protected Mobile Cloud Endpoints (Approved Devices Only) ====================
app.get("/api/events", deviceAuthMiddleware, (req: Request, res: Response) => {
  const deviceId = String((req as any).approvedDeviceId ?? "");
  res.setHeader("Content-Type", "text/event-stream; charset=utf-8");
  res.setHeader("Cache-Control", "no-cache, no-transform");
  res.setHeader("Connection", "keep-alive");
  res.setHeader("X-Accel-Buffering", "no");
  res.flushHeaders();

  let set = activeSseByDevice.get(deviceId);
  if (!set) {
    set = new Set();
    activeSseByDevice.set(deviceId, set);
  }
  set.add(res);

  const sendEvent = (event: string, data: unknown) => {
    res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
  };

  sendEvent("connected", {
    revision: store.getRevision(),
    booksCount: store.getAllBooks().length,
    pendingTasksCount: store.getPendingDownloadTasks().length,
  });

  const unsubscribe = store.onChange((evt) => {
    if (evt.reason.startsWith("device_")) return;
    sendEvent("update", evt);
  });

  const unsubscribeAppUpdate = appUpdate.onUpdateAvailable((release) => {
    sendEvent("app_update", release);
  });

  const heartbeat = setInterval(() => {
    res.write(": ping\n\n");
  }, 25_000);

  req.on("close", () => {
    clearInterval(heartbeat);
    unsubscribe();
    unsubscribeAppUpdate();
    activeSseByDevice.get(deviceId)?.delete(res);
  });
});

app.post("/api/scan", deviceAuthMiddleware, (_req: Request, res: Response) => {
  const scanned = scanner.scanDirectory(store);
  res.json({
    ok: true,
    localBooksCount: scanned.length,
    revision: store.getRevision(),
  });
});

app.post("/api/sync", deviceAuthMiddleware, async (req: Request, res: Response) => {
  const incomingBooks: unknown[] = Array.isArray(req.body?.books) ? req.body.books : [];
  const incomingDeleted: unknown[] = Array.isArray(req.body?.deletedBookIds) ? req.body.deletedBookIds : [];

  for (const deletedId of incomingDeleted) {
    const bookId = deviceBookId(deletedId);
    if (!bookId) continue;
    const existing = store.getBook(bookId);
    if (existing) await cloudStorage.deleteCloudFiles(existing);
    store.deleteBook(bookId, { deleteLocalFiles: true, emitReason: "book_deleted" });
  }

  for (const input of incomingBooks) {
    const book = store.readDeviceBook(input);
    if (book?.id && book.title) store.upsertBook(book);
  }

  const mergedBooks = store.getAllBooks().map((b) => {
    const cloudBacked = Boolean(b.cloudFilePath || b.cloudChaptersJsonPath || b.localFilePath);
    const normalizedSourceType =
      cloudBacked && (b.sourceType === "LOCAL_TXT" || b.sourceType === "LOCAL_EPUB")
        ? "REMOTE_LOCAL"
        : b.sourceType;
    return {
      ...b,
      sourceType: normalizedSourceType,
      cloudBacked,
    };
  });
  const pendingTasks = store.getPendingDownloadTasks();
  const deletedBookIds = Object.keys(store.getDeletedBookIds());

  res.json({
    ok: true,
    revision: store.getRevision(),
    syncedBooks: mergedBooks.length,
    books: mergedBooks,
    deletedBookIds,
    pendingTasks,
  });
});

app.get("/api/books/:id/chapters", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const book = store.getBook(bookId);
    if (!book) {
      res.status(404).json({ ok: false, error: "Book not found" });
      return;
    }
    await cloudStorage.ensureBookLocal(book, store);
    const audioByChapter = new Map(store.listChapterAudioForBook(bookId).map((a) => [a.chapterIndex, a]));
    const chapters = scanner.getLocalChapters(book).map((ch) => {
      const a = audioByChapter.get(ch.index);
      if (!a) return ch;
      const modelInfo = inferChapterTtsModel({
        ttsModel: a.ttsModel,
        ttsModelLabel: a.ttsModelLabel,
        ttsEngine: a.ttsEngine,
        voiceLabel: a.voiceLabel,
      });
      return {
        ...ch,
        hasAudio: true,
        audioDurationMs: a.durationMs ?? 0,
        audioVoiceLabel: a.voiceLabel ?? "云端精制音轨",
        audioTtsModel: modelInfo.ttsModel,
        audioTtsModelLabel: modelInfo.ttsModelLabel,
        alignmentMode: a.alignmentMode,
      };
    });
    res.json({ ok: true, chapters });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? "Failed to load chapters" });
  }
});

// ==================== Book Cover Hosting & External REST Cover Endpoint ====================
app.get("/api/books/:id/cover", async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const book = store.getBook(bookId);
    if (!book) {
      res.status(404).json({ ok: false, error: "Book not found" });
      return;
    }
    const resolved = await resolveHostedCoverFile(book, cloudStorage, BOOKS_DIR);
    if (resolved && fs.existsSync(resolved.filePath)) {
      res.setHeader("Content-Type", resolved.mimeType);
      res.setHeader("Cache-Control", "public, max-age=86400");
      fs.createReadStream(resolved.filePath).pipe(res);
      return;
    }
    if (book.coverUrl && /^https?:\/\//i.test(book.coverUrl)) {
      res.redirect(302, book.coverUrl);
      return;
    }
    res.status(404).json({ ok: false, error: "Book cover not found" });
  } catch (err: any) {
    if (!res.headersSent) {
      res.status(500).json({ ok: false, error: err?.message ?? "Failed to serve book cover" });
    }
  }
});

app.post("/api/books/:id/cover", mcpAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const headers =
      req.body?.headers && typeof req.body.headers === "object"
        ? (req.body.headers as Record<string, string>)
        : undefined;
    const result = await setBookCover(store, cloudStorage, BOOKS_DIR, {
      bookId,
      imageUrl: typeof req.body?.imageUrl === "string" ? req.body.imageUrl : undefined,
      headers,
      downloadToServer: typeof req.body?.downloadToServer === "boolean" ? req.body.downloadToServer : true,
      imageBase64: typeof req.body?.imageBase64 === "string" ? req.body.imageBase64 : undefined,
      mimeType: typeof req.body?.mimeType === "string" ? req.body.mimeType : undefined,
      serverFilePath: typeof req.body?.serverFilePath === "string" ? req.body.serverFilePath : undefined,
      clear: Boolean(req.body?.clear),
    });
    res.json({
      ok: true,
      bookId: result.book.id,
      title: result.book.title,
      coverUrl: result.coverUrl,
      hostedOnServer: result.hostedOnServer,
      cloudUploaded: result.cloudUploaded,
      mimeType: result.mimeType ?? null,
      fileSizeBytes: result.fileSizeBytes ?? null,
      revision: store.getRevision(),
    });
  } catch (err: any) {
    const msg = err?.message ?? String(err);
    const status = msg.includes("不存在") ? 404 : 400;
    res.status(status).json({ ok: false, error: msg });
  }
});

// ==================== Chapter TTS Audio Manifest, Timeline Meta & Range Streaming ====================
app.get("/api/books/:id/audio", deviceAuthMiddleware, (req: Request, res: Response) => {
  const bookId = decodeURIComponent(String(req.params.id));
  const book = store.getBook(bookId);
  if (!book) {
    res.status(404).json({ ok: false, error: "Book not found" });
    return;
  }
  const list = store.listChapterAudioForBook(bookId).map((a) => {
    const modelInfo = inferChapterTtsModel({
      ttsModel: a.ttsModel,
      ttsModelLabel: a.ttsModelLabel,
      ttsEngine: a.ttsEngine,
      voiceLabel: a.voiceLabel,
    });
    return {
      chapterIndex: a.chapterIndex,
      chapterTitle: a.chapterTitle,
      durationMs: a.durationMs ?? 0,
      voiceLabel: a.voiceLabel ?? "云端精制音轨",
      ttsModel: modelInfo.ttsModel,
      ttsModelLabel: modelInfo.ttsModelLabel,
      ttsEngine: a.ttsEngine ?? null,
      alignmentMode: a.alignmentMode,
      cuesCount: a.alignmentCues?.length ?? 0,
      mimeType: a.mimeType,
      fileSizeBytes: a.fileSizeBytes ?? 0,
      updatedAt: a.updatedAt,
    };
  });
  const cloudBacked = Boolean(book.cloudFilePath || book.cloudChaptersJsonPath || book.localFilePath);
  res.json({ ok: true, bookId, cloudBacked, audioChaptersCount: list.length, chapters: list });
});

app.get("/api/books/:id/chapter/:index/audio/meta", deviceAuthMiddleware, (req: Request, res: Response) => {
  const bookId = decodeURIComponent(String(req.params.id));
  const chapterIndex = Number(req.params.index);
  const rec = store.getChapterAudio(bookId, chapterIndex);
  if (!rec) {
    res.status(404).json({ ok: false, hasAudio: false, error: "Chapter audio not available" });
    return;
  }
  const modelInfo = inferChapterTtsModel({
    ttsModel: rec.ttsModel,
    ttsModelLabel: rec.ttsModelLabel,
    ttsEngine: rec.ttsEngine,
    voiceLabel: rec.voiceLabel,
  });
  res.json({
    ok: true,
    hasAudio: true,
    audio: {
      bookId: rec.bookId,
      chapterIndex: rec.chapterIndex,
      chapterTitle: rec.chapterTitle,
      mimeType: rec.mimeType,
      durationMs: rec.durationMs ?? 0,
      fileSizeBytes: rec.fileSizeBytes ?? 0,
      voiceLabel: rec.voiceLabel ?? "云端精制音轨",
      ttsModel: modelInfo.ttsModel,
      ttsModelLabel: modelInfo.ttsModelLabel,
      ttsEngine: rec.ttsEngine ?? null,
      alignmentMode: rec.alignmentMode,
      bodyCoverageRatio: rec.bodyCoverageRatio ?? 0,
      streamPath: `/api/books/${encodeURIComponent(bookId)}/chapter/${chapterIndex}/audio/stream`,
      externalUrl: rec.audioUrl ?? null,
      cues: rec.alignmentCues ?? [],
      updatedAt: rec.updatedAt,
    },
  });
});

app.get("/api/books/:id/chapter/:index/audio/stream", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const chapterIndex = Number(req.params.index);
    const rec = store.getChapterAudio(bookId, chapterIndex);
    if (!rec) {
      res.status(404).json({ ok: false, error: "Chapter audio not found" });
      return;
    }

    const localFile = await cloudStorage.ensureRelativeFileLocal(rec.localAudioPath, rec.cloudAudioPath);
    if (localFile && fs.existsSync(localFile)) {
      cloudStorage.touchLocalFileAccess(localFile);
      setImmediate(() => {
        try { cloudStorage.pruneAudioCache(store); } catch { /* ignore */ }
      });
      const stat = fs.statSync(localFile);
      const total = stat.size;
      res.setHeader("Content-Type", rec.mimeType || "audio/mpeg");
      res.setHeader("Accept-Ranges", "bytes");
      res.setHeader("Cache-Control", "private, max-age=86400");

      const range = req.headers.range;
      if (range && range.startsWith("bytes=")) {
        const [startStr, endStr] = range.replace(/^bytes=/, "").split("-");
        const start = parseInt(startStr, 10);
        const end = endStr ? parseInt(endStr, 10) : total - 1;
        if (!Number.isFinite(start) || start < 0 || start >= total || end >= total || end < start) {
          res.status(416).setHeader("Content-Range", `bytes */${total}`).end();
          return;
        }
        res.status(206);
        res.setHeader("Content-Range", `bytes ${start}-${end}/${total}`);
        res.setHeader("Content-Length", String(end - start + 1));
        fs.createReadStream(localFile, { start, end }).pipe(res);
      } else {
        res.status(200);
        res.setHeader("Content-Length", String(total));
        fs.createReadStream(localFile).pipe(res);
      }
      return;
    }

    if (rec.audioUrl) {
      const upstream = await fetch(rec.audioUrl, {
        redirect: "follow",
        headers: {
          ...(rec.headers ?? {}),
          ...(req.headers.range ? { Range: String(req.headers.range) } : {}),
        },
        signal: AbortSignal.timeout(120_000),
      });
      if (!upstream.ok || !upstream.body) {
        res.status(502).json({ ok: false, error: `上游音频拉取失败 (HTTP ${upstream.status})` });
        return;
      }
      res.status(upstream.status);
      res.setHeader("Content-Type", upstream.headers.get("content-type") || rec.mimeType || "audio/mpeg");
      const contentLen = upstream.headers.get("content-length");
      if (contentLen) res.setHeader("Content-Length", contentLen);
      const contentRange = upstream.headers.get("content-range");
      if (contentRange) res.setHeader("Content-Range", contentRange);
      res.setHeader("Accept-Ranges", "bytes");
      Readable.fromWeb(upstream.body as any).pipe(res);
      return;
    }

    res.status(404).json({ ok: false, error: "Audio file missing on server and cloud" });
  } catch (err: any) {
    if (!res.headersSent) {
      res.status(500).json({ ok: false, error: err?.message ?? "Failed to stream chapter audio" });
    }
  }
});

// Direct Cloud Auto-TTS Worker Push Endpoint (authenticated via MCP_AUTH_TOKEN)
app.post("/api/books/:id/chapter/:index/audio", mcpAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const chapterIndex = Number(req.params.index);
    const result = await attachChapterAudio(store, scanner, cloudStorage, BOOKS_DIR, {
      bookId,
      chapterIndex,
      chapterTitle: typeof req.body?.chapterTitle === "string" ? req.body.chapterTitle : undefined,
      audioUrl: typeof req.body?.audioUrl === "string" ? req.body.audioUrl : undefined,
      headers: req.body?.headers && typeof req.body.headers === "object" ? req.body.headers : undefined,
      downloadToServer: req.body?.downloadToServer !== false,
      audioBase64: typeof req.body?.audioBase64 === "string" ? req.body.audioBase64 : undefined,
      serverFilePath: typeof req.body?.serverFilePath === "string" ? req.body.serverFilePath : undefined,
      cloudAudioPath: typeof req.body?.cloudAudioPath === "string" ? req.body.cloudAudioPath : undefined,
      fileSizeBytes: typeof req.body?.fileSizeBytes === "number" ? req.body.fileSizeBytes : undefined,
      mimeType: typeof req.body?.mimeType === "string" ? req.body.mimeType : undefined,
      durationMs: typeof req.body?.durationMs === "number" ? req.body.durationMs : undefined,
      voiceLabel: typeof req.body?.voiceLabel === "string" ? req.body.voiceLabel : undefined,
      cues: Array.isArray(req.body?.cues) ? req.body.cues : undefined,
      subtitleText: typeof req.body?.subtitleText === "string" ? req.body.subtitleText : undefined,
      subtitleFormat: req.body?.subtitleFormat,
    });
    res.json({ ok: true, ...result });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.get("/api/books/:id/chapters/batch", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const from = Number(req.query.from ?? 0) || 0;
    const limit = Number(req.query.limit ?? 50) || 50;
    const book = store.getBook(bookId);
    if (!book) {
      res.status(404).json({ ok: false, error: "Book not found" });
      return;
    }
    await cloudStorage.ensureBookLocal(book, store);
    const chapters = scanner.getLocalChaptersBatch(book, from, limit);
    res.json({
      ok: true,
      bookId,
      from,
      totalChapters: book.totalChapters,
      chapters,
    });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? "Failed to load chapters batch" });
  }
});

app.get("/api/books/:id/chapter/:index", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const chapterIndex = Number(req.params.index) || 0;
    const book = store.getBook(bookId);
    if (!book) {
      res.status(404).json({ ok: false, error: "Book not found" });
      return;
    }
    await cloudStorage.ensureBookLocal(book, store);
    const ch = scanner.getLocalChapterContent(book, chapterIndex);
    if (!ch) {
      res.status(404).json({ ok: false, error: "Chapter not found" });
      return;
    }
    res.json(ch);
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? "Failed to load chapter content" });
  }
});

app.post("/api/books/:id/progress", deviceAuthMiddleware, (req: Request, res: Response) => {
  const bookId = decodeURIComponent(String(req.params.id));
  const chapterIndex = Number(req.body?.chapterIndex ?? 0) || 0;
  const paragraphIndex = Number(req.body?.paragraphIndex ?? 0) || 0;
  const scrollOffset = Number(req.body?.scrollOffset ?? 0) || 0;
  const lastReadTime = Number(req.body?.lastReadTime ?? Date.now()) || Date.now();
  const updated = store.updateProgress(bookId, chapterIndex, paragraphIndex, scrollOffset, lastReadTime);
  res.json({ ok: Boolean(updated) });
});

app.post("/api/books/:id/ai-review", deviceAuthMiddleware, (req: Request, res: Response) => {
  const bookId = decodeURIComponent(String(req.params.id));
  const updated = store.updateAiReview(bookId, {
    aiTags: Array.isArray(req.body?.aiTags) ? req.body.aiTags : [],
    aiReviewSummary: String(req.body?.aiReviewSummary ?? ""),
    aiWarningNotes: String(req.body?.aiWarningNotes ?? ""),
    aiRating: Number(req.body?.aiRating ?? 0) || 0,
  });
  if (!updated) {
    res.status(404).json({ ok: false, error: "Book not found" });
    return;
  }
  res.json({ ok: true, book: updated });
});

app.delete("/api/books/:id", deviceAuthMiddleware, async (req: Request, res: Response) => {
  const bookId = decodeURIComponent(String(req.params.id));
  const existing = store.getBook(bookId);
  if (existing?.localFilePath) scanner.invalidateCache(existing.localFilePath);
  if (existing?.chaptersJsonPath) scanner.invalidateCache(existing.chaptersJsonPath);
  if (existing) await cloudStorage.deleteCloudFiles(existing);
  store.deleteBook(bookId, { deleteLocalFiles: true, emitReason: "book_deleted" });
  res.json({ ok: true, deletedBookId: bookId, revision: store.getRevision() });
});

// ==================== Client Download Task Callback API (Approved Devices Only) ====================
app.get("/api/tasks", deviceAuthMiddleware, (req: Request, res: Response) => {
  const status = String(req.query.status ?? "all") as ClientDownloadTaskStatus | "all";
  res.json({ ok: true, tasks: store.getAllDownloadTasks(status) });
});

app.post("/api/tasks/:taskId/status", deviceAuthMiddleware, (req: Request, res: Response) => {
  const taskId = decodeURIComponent(String(req.params.taskId));
  const status = req.body?.status as ClientDownloadTaskStatus | undefined;
  const error = typeof req.body?.error === "string" ? req.body.error : undefined;
  const bookId = typeof req.body?.bookId === "string" ? req.body.bookId : undefined;
  const updated = store.updateDownloadTask(taskId, { status, error, bookId });
  if (!updated) {
    res.status(404).json({ ok: false, error: "Task not found" });
    return;
  }
  res.json({ ok: true, task: updated });
});

app.post("/api/tasks/:taskId/complete", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const taskId = decodeURIComponent(String(req.params.taskId));
    const task = store.getDownloadTask(taskId);
    if (!task) {
      res.status(404).json({ ok: false, error: "Task not found" });
      return;
    }

    const incomingBook = store.readDeviceBook(req.body?.book);
    const incomingChapters = req.body?.chapters as Array<{ title: string; content: string }> | undefined;

    let finalBookId = incomingBook?.id || deviceBookId(task.bookId);

    if (incomingChapters && incomingChapters.length > 0) {
      const { book } = await pushBookText(
        store,
        scanner,
        {
          bookId: finalBookId,
          mode: "replace",
          title: incomingBook?.title || task.title,
          author: incomingBook?.author || task.author,
          description: incomingBook?.description || task.description,
          category: incomingBook?.category || task.category,
          coverUrl: incomingBook?.coverUrl ?? task.coverUrl,
          chapters: incomingChapters,
          aiTags: task.aiTags,
          aiReviewSummary: task.aiReviewSummary,
          aiWarningNotes: task.aiWarningNotes,
          aiRating: task.aiRating,
        },
        cloudStorage
      );
      finalBookId = book.id;
    } else if (incomingBook?.id && incomingBook?.title) {
      store.upsertBook(incomingBook, { allowResurrect: true, emitReason: "book_added" });
      finalBookId = incomingBook.id;
    }

    const updated = store.updateDownloadTask(taskId, {
      status: "completed",
      bookId: finalBookId,
      error: "",
    });
    res.json({ ok: true, task: updated, bookId: finalBookId });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? "Failed to complete task" });
  }
});

// ==================== Local-Only Admin Unix Domain Socket (SSH CLI Only, Zero Network Exposure) ====================
const adminApp = express();
adminApp.use(express.json());

adminApp.get("/devices", (req: Request, res: Response) => {
  const status = String(req.query.status ?? "all") as DeviceApprovalStatus | "all";
  const devices = store.listDevices(status).map((d) => ({
    deviceId: d.deviceId,
    deviceName: d.deviceName,
    model: d.model,
    appVersion: d.appVersion,
    status: d.status,
    pairingCode: d.pairingCode,
    lastIp: d.lastIp,
    requestedAt: d.requestedAt,
    approvedAt: d.approvedAt,
    revokedAt: d.revokedAt,
    lastSeenAt: d.lastSeenAt,
  }));
  res.json({ ok: true, devices });
});

adminApp.post("/devices/approve", (req: Request, res: Response) => {
  const id = String(req.body?.id ?? "").trim();
  const dev = store.approveDevice(id);
  if (!dev) {
    res.status(404).json({ ok: false, error: `未找到设备或核对码: ${id}` });
    return;
  }
  res.json({
    ok: true,
    device: {
      deviceId: dev.deviceId,
      deviceName: dev.deviceName,
      model: dev.model,
      status: dev.status,
      pairingCode: dev.pairingCode,
    },
  });
});

adminApp.post("/devices/reject", (req: Request, res: Response) => {
  const id = String(req.body?.id ?? "").trim();
  const dev = store.rejectDevice(id);
  if (!dev) {
    res.status(404).json({ ok: false, error: `未找到设备或核对码: ${id}` });
    return;
  }
  res.json({ ok: true, device: { deviceId: dev.deviceId, deviceName: dev.deviceName, status: dev.status } });
});

adminApp.post("/devices/revoke", (req: Request, res: Response) => {
  const id = String(req.body?.id ?? "").trim();
  const dev = store.revokeDevice(id);
  if (!dev) {
    res.status(404).json({ ok: false, error: `未找到设备或核对码: ${id}` });
    return;
  }
  res.json({ ok: true, device: { deviceId: dev.deviceId, deviceName: dev.deviceName, status: dev.status } });
});

adminApp.get("/storage", async (_req: Request, res: Response) => {
  res.json({ ok: true, storage: await cloudStorage.getStats(store) });
});

adminApp.post("/storage/migrate", async (_req: Request, res: Response) => {
  try {
    const result = await cloudStorage.migrateAllLocalToCloud(store);
    res.json({ ok: true, ...result });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

adminApp.post("/storage/prune", (_req: Request, res: Response) => {
  const result = cloudStorage.pruneLocalCache(store);
  res.json({ ok: true, ...result });
});

let driveAudioSyncInFlight = false;
async function runDriveAudioSync(bookId?: string) {
  if (driveAudioSyncInFlight) {
    return { skipped: true, reason: "sync already in progress" };
  }
  driveAudioSyncInFlight = true;
  try {
    return await syncDriveAudioForBooks(store, scanner, cloudStorage, BOOKS_DIR, bookId);
  } finally {
    driveAudioSyncInFlight = false;
  }
}

// ==================== Audio Synthesis Job Queue & Colab Launcher APIs ====================
app.get("/api/audio/colab-config", deviceAuthMiddleware, (_req: Request, res: Response) => {
  res.json({
    ok: true,
    colabNotebookUrl: audioJobs.getColabNotebookUrl(),
    defaultTtsModel: audioJobs.getDefaultTtsModel(),
    availableModels: Object.values(TTS_MODEL_CATALOG),
  });
});

app.put("/api/audio/colab-config", deviceAuthMiddleware, (req: Request, res: Response) => {
  const url =
    typeof req.body?.colabNotebookUrl === "string"
      ? audioJobs.setColabNotebookUrl(req.body.colabNotebookUrl.trim())
      : audioJobs.getColabNotebookUrl();
  const defaultTtsModel =
    typeof req.body?.defaultTtsModel === "string" && req.body.defaultTtsModel.trim()
      ? audioJobs.setDefaultTtsModel(req.body.defaultTtsModel)
      : audioJobs.getDefaultTtsModel();
  res.json({
    ok: true,
    colabNotebookUrl: url,
    defaultTtsModel,
    availableModels: Object.values(TTS_MODEL_CATALOG),
  });
});

app.get("/api/audio/jobs", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    if (String(req.query.refresh ?? "") === "1") {
      await audioJobs.refreshJobsFromDrive();
    }
    res.json({
      ok: true,
      colabNotebookUrl: audioJobs.getColabNotebookUrl(),
      jobs: audioJobs.listJobs(30),
    });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.post("/api/audio/jobs", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = typeof req.body?.bookId === "string" ? req.body.bookId.trim() : "";
    const book = store.getBook(bookId);
    if (!book) {
      res.status(404).json({ ok: false, error: `未找到书籍 bookId=${bookId}` });
      return;
    }
    // Ensure book text is uploaded to Google Drive before Colab runs
    if (!book.cloudFilePath && book.localFilePath && fs.existsSync(book.localFilePath)) {
      await cloudStorage.uploadBookFiles(book, store);
    }
    const latestBook = store.getBook(bookId) ?? book;
    const maxIdx = Math.max(0, (latestBook.totalChapters || 1) - 1);
    const rawTargets = Array.isArray(req.body?.targetChapterIndices)
      ? (req.body.targetChapterIndices as unknown[])
          .map((v) => Math.floor(Number(v)))
          .filter((n) => Number.isFinite(n) && n >= 0 && n <= maxIdx)
      : null;

    const requestedIndices: number[] =
      rawTargets && rawTargets.length > 0
        ? Array.from(new Set(rawTargets)).sort((a, b) => a - b)
        : (() => {
            const chapterStart = Math.max(0, Math.min(maxIdx, Math.floor(Number(req.body?.chapterStart ?? 0))));
            const defaultEnd = Math.min(maxIdx, chapterStart + 9);
            const chapterEnd = Math.max(chapterStart, Math.min(maxIdx, Math.floor(Number(req.body?.chapterEnd ?? defaultEnd))));
            return Array.from({ length: chapterEnd - chapterStart + 1 }, (_, i) => chapterStart + i);
          })();

    // Anti-duplicate routing layer 2: skip chapters that already have audio OR are actively queued
    const existingSet = new Set(store.listChapterAudioForBook(latestBook.id).map((a) => a.chapterIndex));
    const activeQueuedSet = audioJobs.getActiveQueuedChapters(latestBook.id);
    const filteredIndices = requestedIndices.filter((idx) => !existingSet.has(idx) && !activeQueuedSet.has(idx));
    const skippedExistingCount = requestedIndices.length - filteredIndices.length;

    if (filteredIndices.length === 0) {
      res.json({
        ok: true,
        skippedAll: true,
        skippedExistingCount,
        autoDispatched: false,
        message: "所选章节均已压制或正在队列中，已自动拦截避免重复消耗算力喵~",
      });
      return;
    }

    const rawEngine = typeof req.body?.enginePreference === "string" ? req.body.enginePreference : undefined;
    const rawTtsModel = typeof req.body?.ttsModel === "string" && req.body.ttsModel.trim() ? req.body.ttsModel : undefined;
    const ttsModel = rawTtsModel
      ? normalizeTtsModel(rawTtsModel, rawEngine)
      : rawEngine && rawEngine !== "auto"
        ? normalizeTtsModel(undefined, rawEngine)
        : audioJobs.getDefaultTtsModel();
    const modelMeta = TTS_MODEL_CATALOG[ttsModel];
    const enginePreference =
      ttsModel === "qwen3_tts" ? "qwen3_t4" : normalizeEnginePreference(rawEngine ?? "auto");

    const result = await audioJobs.createJob({
      bookId: latestBook.id,
      bookTitle: latestBook.title,
      cloudFilePath: latestBook.cloudFilePath,
      cloudChaptersJsonPath: latestBook.cloudChaptersJsonPath,
      chapterStart: filteredIndices[0],
      chapterEnd: filteredIndices[filteredIndices.length - 1],
      targetChapterIndices: filteredIndices,
      skippedExistingCount,
      ttsModel,
      ttsModelLabel: modelMeta.label,
      voiceId: typeof req.body?.voiceId === "string" && req.body.voiceId.trim() ? req.body.voiceId : modelMeta.defaultVoiceId,
      voiceLabel:
        typeof req.body?.voiceLabel === "string" && req.body.voiceLabel.trim()
          ? req.body.voiceLabel
          : modelMeta.defaultVoiceLabel,
      enginePreference,
    });
    // Automatically boot Colab GPU headlessly in background on VPS!
    colabDispatcher.triggerQueueProcessing();
    res.json({
      ok: true,
      autoDispatched: true,
      skippedAll: false,
      skippedExistingCount,
      ...result,
    });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

// Delete a single non-running audio synthesis order record
app.delete("/api/audio/jobs/:jobId", deviceAuthMiddleware, (req: Request, res: Response) => {
  const jobId = String(req.params.jobId ?? "").trim();
  const result = audioJobs.deleteJob(jobId);
  if (!result.ok) {
    res.status(400).json(result);
    return;
  }
  res.json({ ok: true, deletedJobId: jobId });
});

// Bulk-clear audio synthesis order records by status (e.g. completed / failed / stalled)
app.post("/api/audio/jobs/clear", deviceAuthMiddleware, (req: Request, res: Response) => {
  const rawStatuses = Array.isArray(req.body?.statuses)
    ? (req.body.statuses as unknown[]).map((s) => String(s))
    : ["completed", "failed", "stalled"];
  const valid = rawStatuses.filter(
    (s): s is "pending" | "completed" | "failed" | "stalled" =>
      s === "pending" || s === "completed" || s === "failed" || s === "stalled"
  );
  const removedCount = audioJobs.clearJobsByStatus(valid);
  res.json({ ok: true, removedCount });
});

// Delete selected (or all) synthesized cloud chapter audios for a book so users can manage storage or re-synthesize
app.delete("/api/books/:id/audio", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = String(req.params.id ?? "").trim();
    const book = store.getBook(bookId);
    if (!book) {
      res.status(404).json({ ok: false, error: `未找到书籍 ${bookId}` });
      return;
    }
    const clearAll = Boolean(req.body?.clearAll) || String(req.query.clearAll ?? "") === "1";
    const bodyIndices = Array.isArray(req.body?.chapterIndices)
      ? (req.body.chapterIndices as unknown[])
          .map((n) => Math.floor(Number(n)))
          .filter((n) => Number.isFinite(n) && n >= 0)
      : [];
    const queryIdxRaw = req.query.chapterIndex;
    const queryIdx =
      typeof queryIdxRaw === "string" && queryIdxRaw.trim() !== ""
        ? Math.floor(Number(queryIdxRaw))
        : null;

    const removedRecords: ReturnType<typeof store.deleteChapterAudio> = [];
    if (clearAll) {
      removedRecords.push(...store.deleteChapterAudio(bookId));
    } else if (bodyIndices.length > 0) {
      for (const idx of Array.from(new Set(bodyIndices))) {
        removedRecords.push(...store.deleteChapterAudio(bookId, idx));
      }
    } else if (queryIdx !== null && Number.isFinite(queryIdx) && queryIdx >= 0) {
      removedRecords.push(...store.deleteChapterAudio(bookId, queryIdx));
    } else {
      res.status(400).json({ ok: false, error: "请指定要删除的 chapterIndices 或设置 clearAll=true" });
      return;
    }

    for (const rec of removedRecords) {
      if (rec.cloudAudioPath) {
        await cloudStorage.deleteRelativeFile(rec.cloudAudioPath).catch(() => {});
      }
    }

    res.json({
      ok: true,
      bookId,
      deletedCount: removedRecords.length,
      remainingAudioCount: store.getChapterAudioCount(bookId),
    });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? String(err) });
  }
});

// Live Colab CU balance & active GPU status + emergency stop switch
app.get("/api/audio/colab-status", deviceAuthMiddleware, async (_req: Request, res: Response) => {
  const status = await colabDispatcher.getUsageStatus();
  res.json({ ok: status.available, ...status });
});

app.post("/api/audio/colab-stop", deviceAuthMiddleware, async (_req: Request, res: Response) => {
  const result = await colabDispatcher.forceStopAll();
  res.json(result);
});

// ==================== Built-in App Agent Restricted Server APIs (Download & Book Directory Only) ====================
// Strictly sandboxed: NO arbitrary shell commands. Only SSRF-checked book downloads, webpage fetch,
// book uploads, and server book directory management for approved mobile devices.
app.get("/api/agent/books", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const q = String(req.query.q ?? "").trim().toLowerCase();
    const all = store.getAllBooks();
    const filtered = q
      ? all.filter(
          (b) =>
            b.title.toLowerCase().includes(q) ||
            b.author.toLowerCase().includes(q) ||
            (b.category ?? "").toLowerCase().includes(q) ||
            (b.aiTags ?? []).some((t) => t.toLowerCase().includes(q))
        )
      : all;

    const books = filtered.map((b) => ({
      id: b.id,
      title: b.title,
      author: b.author,
      category: b.category ?? "",
      description: (b.description ?? "").slice(0, 160),
      coverUrl: b.coverUrl ?? null,
      hasCover: Boolean(b.coverUrl && b.coverUrl.trim()),
      sourceType: b.sourceType,
      totalChapters: b.totalChapters,
      totalWordCount: b.totalWordCount,
      audioChaptersCount: store.listChapterAudioForBook(b.id).length,
      cloudBacked: Boolean(b.cloudFilePath),
      aiTags: b.aiTags ?? [],
      aiRating: b.aiRating ?? 0,
      updatedAt: b.updatedAt ?? b.lastReadTime,
    }));

    const storage = await cloudStorage.getStats(store);
    res.json({
      ok: true,
      totalCount: all.length,
      matchedCount: books.length,
      books,
      storage,
    });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.post("/api/agent/download", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const url = typeof req.body?.url === "string" ? req.body.url.trim() : "";
    if (!url) {
      res.status(400).json({ ok: false, error: "缺少下载链接 url" });
      return;
    }
    const mode = typeof req.body?.mode === "string" ? req.body.mode.trim().toLowerCase() : "book";
    const headers =
      req.body?.headers && typeof req.body.headers === "object"
        ? (req.body.headers as Record<string, string>)
        : undefined;

    if (mode === "fetch_web") {
      const page = await fetchWebPageSafe(
        scanner,
        url,
        headers,
        Number(req.body?.maxTextChars ?? 8000) || 8000,
        Number(req.body?.maxLinks ?? 60) || 60
      );
      res.json({ ok: true, mode: "fetch_web", ...page });
      return;
    }

    const result = await importBookFromUrl(
      store,
      scanner,
      {
        url,
        title: typeof req.body?.title === "string" ? req.body.title : undefined,
        author: typeof req.body?.author === "string" ? req.body.author : undefined,
        description: typeof req.body?.description === "string" ? req.body.description : undefined,
        category: typeof req.body?.category === "string" ? req.body.category : "AI 下载",
        coverUrl: typeof req.body?.coverUrl === "string" ? req.body.coverUrl : undefined,
        headers,
        aiTags: Array.isArray(req.body?.aiTags) ? req.body.aiTags.map(String) : undefined,
        aiReviewSummary: typeof req.body?.aiReviewSummary === "string" ? req.body.aiReviewSummary : undefined,
        aiWarningNotes: typeof req.body?.aiWarningNotes === "string" ? req.body.aiWarningNotes : undefined,
        aiRating: typeof req.body?.aiRating === "number" ? req.body.aiRating : undefined,
      },
      cloudStorage
    );
    res.json({
      ok: true,
      mode: "book",
      bookId: result.book.id,
      title: result.book.title,
      author: result.book.author,
      totalChapters: result.book.totalChapters,
      totalWordCount: result.book.totalWordCount,
      detectedFormat: result.detectedFormat,
      fileSize: result.fileSize,
      cloudUploaded: result.cloudUploaded,
      revision: store.getRevision(),
    });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.post("/api/agent/upload-book", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const result = await pushBookText(
      store,
      scanner,
      {
        bookId: typeof req.body?.bookId === "string" ? req.body.bookId : undefined,
        mode:
          req.body?.mode === "append" || req.body?.mode === "replace" || req.body?.mode === "create"
            ? req.body.mode
            : "replace",
        title: typeof req.body?.title === "string" ? req.body.title : undefined,
        author: typeof req.body?.author === "string" ? req.body.author : undefined,
        description: typeof req.body?.description === "string" ? req.body.description : undefined,
        category: typeof req.body?.category === "string" ? req.body.category : "手机上传",
        coverUrl: typeof req.body?.coverUrl === "string" ? req.body.coverUrl : undefined,
        content: typeof req.body?.content === "string" ? req.body.content : undefined,
        chapters: Array.isArray(req.body?.chapters) ? req.body.chapters : undefined,
        aiTags: Array.isArray(req.body?.aiTags) ? req.body.aiTags.map(String) : undefined,
        aiReviewSummary: typeof req.body?.aiReviewSummary === "string" ? req.body.aiReviewSummary : undefined,
        aiWarningNotes: typeof req.body?.aiWarningNotes === "string" ? req.body.aiWarningNotes : undefined,
        aiRating: typeof req.body?.aiRating === "number" ? req.body.aiRating : undefined,
      },
      cloudStorage
    );
    res.json({
      ok: true,
      bookId: result.book.id,
      title: result.book.title,
      author: result.book.author,
      totalChapters: result.book.totalChapters,
      totalWordCount: result.book.totalWordCount,
      cloudUploaded: result.cloudUploaded,
      revision: store.getRevision(),
    });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.patch("/api/agent/books/:id", deviceAuthMiddleware, (req: Request, res: Response) => {
  const bookId = decodeURIComponent(String(req.params.id));
  const existing = store.getBook(bookId);
  if (!existing) {
    res.status(404).json({ ok: false, error: `未找到书籍: ${bookId}` });
    return;
  }
  const now = Date.now();
  const updatedRecord: BookRecord = {
    ...existing,
    title: typeof req.body?.title === "string" && req.body.title.trim() ? req.body.title.trim() : existing.title,
    author: typeof req.body?.author === "string" && req.body.author.trim() ? req.body.author.trim() : existing.author,
    category: typeof req.body?.category === "string" ? req.body.category.trim() : existing.category,
    description: typeof req.body?.description === "string" ? req.body.description.trim() : existing.description,
    coverUrl:
      typeof req.body?.coverUrl === "string"
        ? req.body.coverUrl.trim() || null
        : existing.coverUrl,
    aiTags: Array.isArray(req.body?.aiTags) ? req.body.aiTags.map(String) : existing.aiTags,
    aiReviewSummary:
      typeof req.body?.aiReviewSummary === "string" ? req.body.aiReviewSummary : existing.aiReviewSummary,
    aiWarningNotes:
      typeof req.body?.aiWarningNotes === "string" ? req.body.aiWarningNotes : existing.aiWarningNotes,
    aiRating: typeof req.body?.aiRating === "number" ? req.body.aiRating : existing.aiRating,
    aiUpdatedAt:
      req.body?.aiTags || req.body?.aiReviewSummary || req.body?.aiWarningNotes || req.body?.aiRating !== undefined
        ? now
        : existing.aiUpdatedAt,
    updatedAt: now,
  };
  const saved = store.upsertBook(updatedRecord, { forceOverwriteMeta: true, emitReason: "book_updated" });
  res.json({ ok: Boolean(saved), book: saved, revision: store.getRevision() });
});

app.post("/api/agent/search-engine/discover", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const tags = Array.isArray(req.body?.tags) ? req.body.tags.map(String) : [];
    const result = await discoverBooksByTags({
      tags,
      mediaType: req.body?.mediaType,
      status: req.body?.status,
      sort: req.body?.sort,
      page: Number(req.body?.page ?? 1) || 1,
      limit: Number(req.body?.limit ?? 15) || 15,
    });
    res.json(result);
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.post("/api/agent/search-engine/fanqie/chapters", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = typeof req.body?.bookId === "string" ? req.body.bookId.trim() : "0";
    const rawItems = Array.isArray(req.body?.items) ? req.body.items : [];
    const items = rawItems
      .map((x: any) => ({
        itemId: String(x?.itemId ?? x?.item_id ?? "").trim(),
        title: typeof x?.title === "string" ? x.title : undefined,
      }))
      .filter((x: { itemId: string }) => x.itemId.length > 0)
      .slice(0, 30);
    if (!items.length) {
      res.status(400).json({ ok: false, error: "缺少 chapters items 列表" });
      return;
    }
    const result = await fetchFanqieChaptersMobile(bookId, items, DATA_DIR);
    res.json({ ok: true, ...result });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.post("/api/agent/search-engine/fanqie/crawl", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = typeof req.body?.bookId === "string" ? req.body.bookId.trim() : "";
    if (!bookId) {
      res.status(400).json({ ok: false, error: "缺少番茄 bookId" });
      return;
    }
    if (req.body?.inspectOnly) {
      const detail = await fetchFanqieBookDetail(bookId);
      res.json({ ok: true, ...detail, totalChapters: detail.chapters.length });
      return;
    }
    const result = await crawlFanqieBookToServer(store, scanner, cloudStorage, {
      bookId,
      startChapter: Number(req.body?.startChapter ?? 0) || 0,
      maxChapters: Number(req.body?.maxChapters ?? 50) || 50,
      category: typeof req.body?.category === "string" ? req.body.category : undefined,
      dataDir: DATA_DIR,
    });
    res.json({ ...result, revision: store.getRevision() });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.post("/api/agent/books/:id/cover", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const headers =
      req.body?.headers && typeof req.body.headers === "object"
        ? (req.body.headers as Record<string, string>)
        : undefined;
    const result = await setBookCover(store, cloudStorage, BOOKS_DIR, {
      bookId,
      imageUrl: typeof req.body?.imageUrl === "string" ? req.body.imageUrl : undefined,
      headers,
      downloadToServer: typeof req.body?.downloadToServer === "boolean" ? req.body.downloadToServer : true,
      imageBase64: typeof req.body?.imageBase64 === "string" ? req.body.imageBase64 : undefined,
      mimeType: typeof req.body?.mimeType === "string" ? req.body.mimeType : undefined,
      clear: Boolean(req.body?.clear),
    });
    res.json({
      ok: true,
      bookId: result.book.id,
      title: result.book.title,
      coverUrl: result.coverUrl,
      hostedOnServer: result.hostedOnServer,
      cloudUploaded: result.cloudUploaded,
      mimeType: result.mimeType ?? null,
      fileSizeBytes: result.fileSizeBytes ?? null,
      revision: store.getRevision(),
    });
  } catch (err: any) {
    const msg = err?.message ?? String(err);
    const status = msg.includes("不存在") ? 404 : 400;
    res.status(status).json({ ok: false, error: msg });
  }
});

adminApp.post("/audio/jobs", async (req: Request, res: Response) => {
  try {
    const bookId = typeof req.body?.bookId === "string" ? req.body.bookId.trim() : "";
    const book = store.getBook(bookId);
    if (!book) { res.status(404).json({ ok: false, error: `book not found: ${bookId}` }); return; }
    if (!book.cloudFilePath && book.localFilePath && fs.existsSync(book.localFilePath)) {
      await cloudStorage.uploadBookFiles(book, store);
    }
    const latestBook = store.getBook(bookId) ?? book;
    const chapterStart = Number(req.body?.chapterStart ?? 0);
    const chapterEnd = Number(req.body?.chapterEnd ?? chapterStart);
    const rawEngine = typeof req.body?.enginePreference === "string" ? req.body.enginePreference : undefined;
    const rawTtsModel = typeof req.body?.ttsModel === "string" && req.body.ttsModel.trim() ? req.body.ttsModel : undefined;
    const ttsModel = rawTtsModel
      ? normalizeTtsModel(rawTtsModel, rawEngine)
      : rawEngine && rawEngine !== "auto"
        ? normalizeTtsModel(undefined, rawEngine)
        : audioJobs.getDefaultTtsModel();
    const modelMeta = TTS_MODEL_CATALOG[ttsModel];
    const enginePreference =
      ttsModel === "qwen3_tts" ? "qwen3_t4" : normalizeEnginePreference(rawEngine ?? "auto");
    const result = await audioJobs.createJob({
      bookId: latestBook.id,
      bookTitle: latestBook.title,
      cloudFilePath: latestBook.cloudFilePath,
      cloudChaptersJsonPath: latestBook.cloudChaptersJsonPath,
      chapterStart,
      chapterEnd,
      ttsModel,
      ttsModelLabel: modelMeta.label,
      voiceId: modelMeta.defaultVoiceId,
      voiceLabel: modelMeta.defaultVoiceLabel,
      enginePreference,
    });
    colabDispatcher.triggerQueueProcessing();
    res.json({ ok: true, autoDispatched: true, ...result });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

adminApp.get("/audio/colab-status", async (_req: Request, res: Response) => {
  const status = await colabDispatcher.getUsageStatus();
  res.json({ ok: status.available, ...status });
});

adminApp.post("/audio/colab-stop", async (_req: Request, res: Response) => {
  const result = await colabDispatcher.forceStopAll();
  res.json(result);
});

// 5-minute anti-CU-burn watchdog: kills any orphaned Colab GPU if VPS is idle
setInterval(() => {
  colabDispatcher.runWatchdogCheck().catch(() => {});
}, 5 * 60 * 1000).unref();

app.post("/api/tts/edge", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const text = typeof req.body?.text === "string" ? req.body.text : "";
    const voice =
      typeof req.body?.voice === "string" && req.body.voice.trim()
        ? req.body.voice.trim()
        : "zh-CN-XiaoxiaoNeural";
    const rate = typeof req.body?.rate === "string" ? req.body.rate : undefined;
    const pitch = typeof req.body?.pitch === "string" ? req.body.pitch : undefined;
    const volume = typeof req.body?.volume === "string" ? req.body.volume : undefined;
    if (!text.trim()) {
      res.status(400).json({ ok: false, error: "朗读文本不能为空" });
      return;
    }
    const result = await synthesizeEdgeTtsTimed(text, voice, { rate, pitch, volume });
    res.setHeader("Content-Type", "audio/mpeg");
    res.setHeader("Content-Length", String(result.audio.length));
    res.setHeader("X-Audio-Duration-Ms", String(result.durationMs));
    res.setHeader("Cache-Control", "private, max-age=3600");
    res.send(result.audio);
  } catch (err: any) {
    res.status(502).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.post("/api/tts/edge-timed", deviceAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const text = typeof req.body?.text === "string" ? req.body.text : "";
    const voice =
      typeof req.body?.voice === "string" && req.body.voice.trim()
        ? req.body.voice.trim()
        : "zh-CN-XiaoxiaoNeural";
    const rate = typeof req.body?.rate === "string" ? req.body.rate : undefined;
    const pitch = typeof req.body?.pitch === "string" ? req.body.pitch : undefined;
    const volume = typeof req.body?.volume === "string" ? req.body.volume : undefined;
    if (!text.trim()) {
      res.status(400).json({ ok: false, error: "朗读文本不能为空" });
      return;
    }
    const result = await synthesizeEdgeTtsTimed(text, voice, { rate, pitch, volume });
    const frame = packTimedEdgeBinaryFrame(result);
    res.setHeader("Content-Type", "application/octet-stream");
    res.setHeader("Content-Length", String(frame.length));
    res.setHeader("X-Audio-Duration-Ms", String(result.durationMs));
    res.setHeader("Cache-Control", "private, max-age=3600");
    res.send(frame);
  } catch (err: any) {
    res.status(502).json({ ok: false, error: err?.message ?? String(err) });
  }
});

// Colab worker heartbeat callback (updates progress & triggers instant Drive audio sync)
app.post("/api/audio/jobs/:jobId/heartbeat", mcpAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const jobId = decodeURIComponent(String(req.params.jobId));
    const updated = audioJobs.updateFromHeartbeat(jobId, {
      status: req.body?.status,
      completedChapters: typeof req.body?.completedChapters === "number" ? req.body.completedChapters : undefined,
      currentChapterIndex: typeof req.body?.currentChapterIndex === "number" ? req.body.currentChapterIndex : undefined,
      currentChapterTitle: typeof req.body?.currentChapterTitle === "string" ? req.body.currentChapterTitle : undefined,
      error: typeof req.body?.error === "string" ? req.body.error : undefined,
    });
    if (!updated) {
      res.status(404).json({ ok: false, error: "Job not found" });
      return;
    }
    if (req.body?.triggerSync === true || updated.status === "completed") {
      runDriveAudioSync(updated.bookId).catch(() => {});
    }
    res.json({ ok: true, job: updated });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

app.post("/api/audio/sync-drive", mcpAuthMiddleware, async (req: Request, res: Response) => {
  try {
    const bookId = typeof req.body?.bookId === "string" ? req.body.bookId.trim() : undefined;
    const result = await runDriveAudioSync(bookId || undefined);
    res.json({ ok: true, ...result });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? String(err) });
  }
});

adminApp.post("/audio/sync-drive", async (req: Request, res: Response) => {
  try {
    const bookId = typeof req.body?.bookId === "string" ? req.body.bookId.trim() : undefined;
    const result = await runDriveAudioSync(bookId || undefined);
    res.json({ ok: true, ...result });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? String(err) });
  }
});

// Background auto-discovery of Colab-rendered Drive audio + audio cache LRU pruning (every 15 min)
setInterval(() => {
  audioJobs.refreshJobsFromDrive().catch(() => {});
  runDriveAudioSync().catch((err) => console.error("[DriveAudioSync] background error:", err?.message ?? err));
  try {
    cloudStorage.pruneAudioCache(store);
  } catch {
    // ignore
  }
}, 15 * 60 * 1000).unref();

adminApp.get("/update/latest", async (_req: Request, res: Response) => {
  try {
    const release = await appUpdate.fetchLatestRelease(true);
    res.json({ ok: true, release });
  } catch (err: any) {
    res.status(502).json({ ok: false, error: err?.message ?? String(err) });
  }
});

adminApp.post("/update/push", async (req: Request, res: Response) => {
  try {
    const notes = typeof req.body?.notes === "string" ? req.body.notes : undefined;
    const release = await appUpdate.pushUpdateNow(notes);
    res.json({ ok: true, release, onlineDevices: activeSseByDevice.size });
  } catch (err: any) {
    res.status(400).json({ ok: false, error: err?.message ?? String(err) });
  }
});

function startLocalAdminSocket(): void {
  fs.mkdirSync(path.dirname(ADMIN_SOCKET_PATH), { recursive: true });
  if (fs.existsSync(ADMIN_SOCKET_PATH)) {
    try {
      fs.unlinkSync(ADMIN_SOCKET_PATH);
    } catch {
      // ignore
    }
  }
  const adminServer = http.createServer(adminApp);
  adminServer.listen(ADMIN_SOCKET_PATH, () => {
    try {
      fs.chmodSync(ADMIN_SOCKET_PATH, 0o600);
    } catch {
      // ignore
    }
    console.log(`  - Local SSH-Only Admin Socket: ${ADMIN_SOCKET_PATH} (mode 0600)`);
  });
}

research.recover();
app.listen(PORT, "0.0.0.0", async () => {
  const gdriveReady = await cloudStorage.isConfigured(true);
  console.log(`[AI 自由听书 MCP Server v2.1] Listening on http://0.0.0.0:${PORT}`);
  console.log(`  - Streamable HTTP MCP Endpoint: /mcp (and /mcp/<TOKEN>)`);
  console.log(`  - Device Access Control: STRICT (SSH approval required for /api/*)`);
  console.log(
    `  - Google Drive Storage: ${
      cloudStorage.isEnabled()
        ? gdriveReady
          ? `CONNECTED (${GDRIVE_RCLONE_REMOTE}, local cache cap ${LOCAL_CACHE_MAX_MB}MB)`
          : `CONFIGURED_PENDING_RCLONE_AUTH (${GDRIVE_RCLONE_REMOTE})`
        : "DISABLED (local disk only)"
    }`
  );
  console.log(`  - Auth Token Protection: ${AUTH_TOKEN ? "ENABLED" : "DISABLED"}`);
  startLocalAdminSocket();
});
