import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { EventEmitter } from "node:events";
import {
  BookRecord,
  ChapterAudioRecord,
  ClientDownloadTask,
  ClientDownloadTaskStatus,
  DeviceApprovalStatus,
  DeviceRecord,
  PersistedStoreData,
  StoreChangeEvent,
} from "./types.js";

function sha256(value: string): string {
  return crypto.createHash("sha256").update(value).digest("hex");
}

function generatePairingCode(): string {
  // 6-digit numeric code (easy to type over SSH)
  const num = crypto.randomInt(100000, 1000000);
  return String(num);
}

function generateDeviceToken(): string {
  return `dev_${crypto.randomBytes(24).toString("base64url")}`;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function readStoreTable<T>(data: Record<string, unknown>, name: string): Record<string, T> {
  const value = data[name];
  if (value == null) return {};
  if (!isRecord(value)) throw new Error("Invalid store table: " + name);
  return value as Record<string, T>;
}

export function deviceBookId(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  const id = value.trim();
  return id && !Object.hasOwn(Object.prototype, id) ? id : undefined;
}

function deviceText(value: unknown, fallback = ""): string {
  return typeof value === "string" ? value : fallback;
}

function deviceNumber(value: unknown, fallback = 0): number {
  return typeof value === "number" && Number.isFinite(value) ? value : fallback;
}

function deviceNullableText(value: unknown, fallback: string | null = null): string | null {
  return typeof value === "string" || value === null ? value : fallback;
}

export class JsonStore {
  private readonly storePath: string;
  private data: PersistedStoreData;
  private writeBlocked: Error | undefined;
  private readonly events = new EventEmitter();

  constructor(dataDir: string) {
    fs.mkdirSync(dataDir, { recursive: true });
    this.storePath = path.join(dataDir, "store.json");
    this.events.setMaxListeners(100);
    this.data = this.load();
  }

  private load(): PersistedStoreData {
    let raw: string;
    try {
      raw = fs.readFileSync(this.storePath, "utf8");
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code === "ENOENT") {
        return { revision: 1, books: {}, deletedBookIds: {}, downloadTasks: {}, devices: {}, chapterAudio: {} };
      }
      throw new Error(`Cannot read store at ${this.storePath}`, { cause: err });
    }

    try {
      const parsed = JSON.parse(raw) as unknown;
      if (!isRecord(parsed)) throw new Error("Expected an object");
      const books = readStoreTable<BookRecord>(parsed, "books");
      const chapterAudio = readStoreTable<Record<number, ChapterAudioRecord>>(parsed, "chapterAudio");
      for (const b of Object.values(books)) {
        if (!isRecord(b)) throw new Error("Invalid book record");
        this.normalizeBookIntegers(b);
        const audioMap = chapterAudio[b.id];
        b.audioChaptersCount = audioMap ? Object.keys(audioMap).length : (b.audioChaptersCount ?? 0);
      }
      return {
        revision: Number(parsed.revision) || 1,
        books,
        deletedBookIds: readStoreTable<number>(parsed, "deletedBookIds"),
        downloadTasks: readStoreTable<ClientDownloadTask>(parsed, "downloadTasks"),
        devices: readStoreTable<DeviceRecord>(parsed, "devices"),
        chapterAudio,
      };
    } catch (err) {
      throw new Error(`Cannot load store at ${this.storePath}. Existing data preserved.`, { cause: err });
    }
  }

  private normalizeBookIntegers(b: BookRecord): BookRecord {
    b.totalWordCount = Math.round(Number(b.totalWordCount) || 0);
    b.totalChapters = Math.round(Number(b.totalChapters) || 0);
    b.currentChapterIndex = Math.round(Number(b.currentChapterIndex) || 0);
    b.currentParagraphIndex = Math.round(Number(b.currentParagraphIndex) || 0);
    b.scrollOffset = Math.round(Number(b.scrollOffset) || 0);
    b.lastReadTime = Math.round(Number(b.lastReadTime) || Date.now());
    b.updatedAt = Math.round(Number(b.updatedAt) || b.lastReadTime || Date.now());
    b.aiUpdatedAt = Math.round(Number(b.aiUpdatedAt) || 0);
    if (b.audioChaptersCount !== undefined) {
      b.audioChaptersCount = Math.round(Number(b.audioChaptersCount) || 0);
    }
    return b;
  }

  private save(reason?: string, meta?: { bookId?: string; taskId?: string; deviceId?: string }): void {
    if (this.writeBlocked) throw this.writeBlocked;
    const revision = this.data.revision + 1;
    const tmp = `${this.storePath}.${process.pid}.${crypto.randomUUID()}.tmp`;
    let tempCreated = false;
    try {
      const fd = fs.openSync(tmp, "wx", 0o600);
      tempCreated = true;
      try {
        fs.writeFileSync(fd, JSON.stringify({ ...this.data, revision }, null, 2), "utf8");
        fs.fsyncSync(fd);
      } finally {
        fs.closeSync(fd);
      }
      fs.renameSync(tmp, this.storePath);
    } catch (err) {
      if (tempCreated) {
        try {
          fs.rmSync(tmp, { force: true });
        } catch (cleanupError) {
          console.error("[Store] Failed to remove temporary store file:", cleanupError);
        }
      }
      try {
        this.data = this.load();
      } catch (reloadError) {
        this.writeBlocked = new Error("Store writes disabled until restart because the last committed data could not be loaded", {
          cause: reloadError,
        });
      }
      throw err;
    }
    this.data.revision = revision;

    if (reason) {
      const evt: StoreChangeEvent = {
        revision: this.data.revision,
        reason,
        bookId: meta?.bookId,
        taskId: meta?.taskId,
        deviceId: meta?.deviceId,
        timestamp: Date.now(),
      };
      this.events.emit("change", evt);
    }
  }

  onChange(listener: (evt: StoreChangeEvent) => void): () => void {
    this.events.on("change", listener);
    return () => {
      this.events.off("change", listener);
    };
  }

  onDeviceRevoked(listener: (deviceId: string) => void): () => void {
    this.events.on("device_revoked", listener);
    return () => {
      this.events.off("device_revoked", listener);
    };
  }

  getRevision(): number {
    return this.data.revision;
  }

  getDeletedBookIds(): Record<string, number> {
    return { ...this.data.deletedBookIds };
  }

  isDeleted(bookId: string): boolean {
    return Boolean(this.data.deletedBookIds[bookId]);
  }

  getAllBooks(): BookRecord[] {
    return Object.values(this.data.books).sort(
      (a, b) => (b.lastReadTime || b.updatedAt) - (a.lastReadTime || a.updatedAt)
    );
  }

  getBook(id: string): BookRecord | undefined {
    return this.data.books[id];
  }

  readDeviceBook(input: unknown): BookRecord | undefined {
    if (!isRecord(input)) return undefined;
    const id = deviceBookId(input.id) ?? "";
    const existing = id ? this.getBook(id) : undefined;
    const cover = deviceText(input.coverUrl).trim();
    const incomingTags = input.aiTags;
    // Devices send metadata and progress. The server assigns its own storage paths and audio counts.
    return {
      id,
      title: deviceText(input.title),
      author: deviceText(input.author, existing?.author),
      description: deviceText(input.description, existing?.description),
      category: deviceText(input.category, existing?.category),
      sourceType: deviceText(input.sourceType, existing?.sourceType ?? "LOCAL_TXT"),
      sourceId: deviceNullableText(input.sourceId, existing?.sourceId),
      remoteBookUrl: deviceNullableText(input.remoteBookUrl, existing?.remoteBookUrl),
      coverUrl: /^(https?:\/\/|\/api\/)/i.test(cover) ? cover : null,
      totalWordCount: deviceNumber(input.totalWordCount, existing?.totalWordCount),
      totalChapters: deviceNumber(input.totalChapters, existing?.totalChapters),
      currentChapterIndex: deviceNumber(input.currentChapterIndex, existing?.currentChapterIndex),
      currentParagraphIndex: deviceNumber(input.currentParagraphIndex, existing?.currentParagraphIndex),
      scrollOffset: deviceNumber(input.scrollOffset, existing?.scrollOffset),
      lastReadTime: deviceNumber(input.lastReadTime),
      updatedAt: deviceNumber(input.updatedAt),
      aiTags: Array.isArray(incomingTags)
        ? incomingTags.filter((tag): tag is string => typeof tag === "string")
        : existing?.aiTags ?? [],
      aiReviewSummary: deviceText(input.aiReviewSummary, existing?.aiReviewSummary),
      aiWarningNotes: deviceText(input.aiWarningNotes, existing?.aiWarningNotes),
      aiRating: deviceNumber(input.aiRating, existing?.aiRating),
      aiUpdatedAt: deviceNumber(input.aiUpdatedAt),
    };
  }

  setBookCloudPaths(bookId: string, cloudFilePath?: string, cloudChaptersJsonPath?: string): void {
    const book = this.data.books[bookId];
    if (!book) return;
    if (cloudFilePath !== undefined) book.cloudFilePath = cloudFilePath;
    if (cloudChaptersJsonPath !== undefined) book.cloudChaptersJsonPath = cloudChaptersJsonPath;
    if (
      (book.cloudFilePath || book.cloudChaptersJsonPath) &&
      (book.sourceType === "LOCAL_TXT" || book.sourceType === "LOCAL_EPUB")
    ) {
      book.sourceType = "REMOTE_LOCAL";
    }
    book.updatedAt = Date.now();
    this.save();
  }

  upsertBook(
    book: BookRecord,
    options?: {
      forceOverwriteMeta?: boolean;
      emitReason?: string;
      allowResurrect?: boolean;
    }
  ): BookRecord | undefined {
    const deletedAt = this.data.deletedBookIds[book.id];
    if (deletedAt && !options?.allowResurrect) {
      if ((book.updatedAt || book.lastReadTime || 0) <= deletedAt) {
        return undefined;
      }
    }
    if (deletedAt) {
      delete this.data.deletedBookIds[book.id];
    }

    const now = Date.now();
    const existing = this.data.books[book.id];
    if (!existing) {
      this.data.books[book.id] = {
        ...book,
        updatedAt: book.updatedAt || now,
      };
    } else if (options?.forceOverwriteMeta) {
      this.data.books[book.id] = {
        ...existing,
        ...book,
        localFilePath: book.localFilePath ?? existing.localFilePath,
        chaptersJsonPath: book.chaptersJsonPath ?? existing.chaptersJsonPath,
        cloudFilePath: book.cloudFilePath ?? existing.cloudFilePath,
        cloudChaptersJsonPath: book.cloudChaptersJsonPath ?? existing.cloudChaptersJsonPath,
        currentChapterIndex: existing.currentChapterIndex,
        currentParagraphIndex: existing.currentParagraphIndex,
        scrollOffset: existing.scrollOffset,
        lastReadTime: Math.max(book.lastReadTime || 0, existing.lastReadTime || 0) || now,
        updatedAt: now,
      };
    } else {
      const useIncomingProgress = (book.lastReadTime || 0) >= (existing.lastReadTime || 0);
      const useIncomingAi =
        (book.aiUpdatedAt || 0) >= (existing.aiUpdatedAt || 0) &&
        ((book.aiTags?.length ?? 0) > 0 ||
          (book.aiReviewSummary?.length ?? 0) > 0 ||
          (book.aiWarningNotes?.length ?? 0) > 0);
      const mergedLocalFile = book.localFilePath ?? existing.localFilePath;
      const mergedChaptersJson = book.chaptersJsonPath ?? existing.chaptersJsonPath;
      const mergedCloudFile = book.cloudFilePath ?? existing.cloudFilePath;
      const mergedCloudChapters = book.cloudChaptersJsonPath ?? existing.cloudChaptersJsonPath;
      const serverOwnsContent = Boolean(mergedLocalFile || mergedChaptersJson || mergedCloudFile || mergedCloudChapters);
      const rawSourceType = serverOwnsContent ? existing.sourceType : book.sourceType;
      const normalizedSourceType =
        serverOwnsContent && (rawSourceType === "LOCAL_TXT" || rawSourceType === "LOCAL_EPUB")
          ? "REMOTE_LOCAL"
          : rawSourceType;

      const serverHasHostedCover = Boolean(
        existing.localCoverPath ||
          existing.cloudCoverPath ||
          (existing.coverUrl && existing.coverUrl.startsWith("/api/books/"))
      );
      const incomingCoverIsRemote =
        typeof book.coverUrl === "string" &&
        (/^(https?:\/\/|\/api\/)/i.test(book.coverUrl.trim()));
      const resolvedCoverUrl = serverHasHostedCover
        ? existing.coverUrl
        : incomingCoverIsRemote
          ? book.coverUrl!.trim()
          : existing.coverUrl ?? null;

      this.data.books[book.id] = {
        ...existing,
        ...book,
        coverUrl: resolvedCoverUrl,
        localCoverPath: book.localCoverPath ?? existing.localCoverPath,
        cloudCoverPath: book.cloudCoverPath ?? existing.cloudCoverPath,
        coverMimeType: book.coverMimeType ?? existing.coverMimeType,
        localFilePath: mergedLocalFile,
        chaptersJsonPath: mergedChaptersJson,
        cloudFilePath: mergedCloudFile,
        cloudChaptersJsonPath: mergedCloudChapters,
        sourceType: normalizedSourceType,
        totalChapters: Math.max(book.totalChapters || 0, existing.totalChapters || 0),
        totalWordCount: Math.max(book.totalWordCount || 0, existing.totalWordCount || 0),
        currentChapterIndex: useIncomingProgress ? book.currentChapterIndex : existing.currentChapterIndex,
        currentParagraphIndex: useIncomingProgress ? book.currentParagraphIndex : existing.currentParagraphIndex,
        scrollOffset: useIncomingProgress ? book.scrollOffset : existing.scrollOffset,
        lastReadTime: Math.max(book.lastReadTime || 0, existing.lastReadTime || 0),
        updatedAt: Math.max(book.updatedAt || 0, existing.updatedAt || 0, now),
        aiTags: useIncomingAi ? book.aiTags : existing.aiTags,
        aiReviewSummary: useIncomingAi ? book.aiReviewSummary : existing.aiReviewSummary,
        aiWarningNotes: useIncomingAi ? book.aiWarningNotes : existing.aiWarningNotes,
        aiRating: useIncomingAi && book.aiRating > 0 ? book.aiRating : existing.aiRating,
        aiUpdatedAt: Math.max(book.aiUpdatedAt || 0, existing.aiUpdatedAt || 0),
        audioChaptersCount: this.getChapterAudioCount(book.id),
      };
    }

    this.normalizeBookIntegers(this.data.books[book.id]);
    this.save(options?.emitReason, { bookId: book.id });
    return this.data.books[book.id];
  }

  updateBookMetadata(
    bookId: string,
    patch: Partial<{
      title: string;
      author: string;
      description: string;
      category: string;
      coverUrl: string | null;
      aiTags: string[];
      aiReviewSummary: string;
      aiWarningNotes: string;
      aiRating: number;
    }>
  ): BookRecord | undefined {
    const book = this.data.books[bookId];
    if (!book) return undefined;
    const now = Date.now();
    if (patch.title !== undefined && patch.title.trim()) book.title = patch.title.trim();
    if (patch.author !== undefined && patch.author.trim()) book.author = patch.author.trim();
    if (patch.description !== undefined) book.description = patch.description;
    if (patch.category !== undefined && patch.category.trim()) book.category = patch.category.trim();
    if (patch.coverUrl !== undefined) book.coverUrl = patch.coverUrl;
    if (patch.aiTags !== undefined) {
      book.aiTags = patch.aiTags;
      book.aiUpdatedAt = now;
    }
    if (patch.aiReviewSummary !== undefined) {
      book.aiReviewSummary = patch.aiReviewSummary;
      book.aiUpdatedAt = now;
    }
    if (patch.aiWarningNotes !== undefined) {
      book.aiWarningNotes = patch.aiWarningNotes;
      book.aiUpdatedAt = now;
    }
    if (patch.aiRating !== undefined) {
      book.aiRating = patch.aiRating;
      book.aiUpdatedAt = now;
    }
    book.updatedAt = now;
    this.save("book_updated", { bookId });
    return book;
  }

  updateProgress(
    bookId: string,
    chapterIndex: number,
    paragraphIndex: number,
    scrollOffset: number,
    lastReadTime: number
  ): BookRecord | undefined {
    const book = this.data.books[bookId];
    if (!book) return undefined;
    book.currentChapterIndex = chapterIndex;
    book.currentParagraphIndex = paragraphIndex;
    book.scrollOffset = scrollOffset;
    book.lastReadTime = Math.max(lastReadTime, book.lastReadTime);
    book.updatedAt = Date.now();
    this.save("progress_updated", { bookId });
    return book;
  }

  updateAiReview(
    bookId: string,
    payload: { aiTags: string[]; aiReviewSummary: string; aiWarningNotes: string; aiRating: number }
  ): BookRecord | undefined {
    return this.updateBookMetadata(bookId, payload);
  }

  deleteBook(bookId: string, options?: { deleteLocalFiles?: boolean; emitReason?: string }): BookRecord | undefined {
    const existing = this.data.books[bookId];
    const now = Date.now();
    if (existing && options?.deleteLocalFiles) {
      for (const p of [existing.localFilePath, existing.chaptersJsonPath]) {
        if (p && fs.existsSync(p)) {
          try {
            fs.unlinkSync(p);
          } catch {
            // ignore
          }
        }
      }
      const audioMap = this.data.chapterAudio?.[bookId];
      if (audioMap) {
        for (const rec of Object.values(audioMap)) {
          if (rec.localAudioPath && fs.existsSync(rec.localAudioPath)) {
            try {
              fs.unlinkSync(rec.localAudioPath);
            } catch {
              // ignore
            }
          }
        }
      }
    }
    if (this.data.chapterAudio) {
      delete this.data.chapterAudio[bookId];
    }
    delete this.data.books[bookId];
    this.data.deletedBookIds[bookId] = now;
    const entries = Object.entries(this.data.deletedBookIds);
    if (entries.length > 500) {
      const cutoff = now - 90 * 24 * 60 * 60 * 1000;
      for (const [id, ts] of entries) {
        if (ts < cutoff) delete this.data.deletedBookIds[id];
      }
    }
    this.save(options?.emitReason ?? "book_deleted", { bookId });
    return existing;
  }

  // ==================== Chapter TTS Audio & Timeline Metadata ====================
  private ensureChapterAudioMap(): Record<string, Record<number, ChapterAudioRecord>> {
    if (!this.data.chapterAudio) {
      this.data.chapterAudio = {};
    }
    return this.data.chapterAudio;
  }

  getChapterAudioCount(bookId: string): number {
    const map = this.data.chapterAudio?.[bookId];
    return map ? Object.keys(map).length : 0;
  }

  upsertChapterAudio(record: ChapterAudioRecord): ChapterAudioRecord {
    const root = this.ensureChapterAudioMap();
    if (!root[record.bookId]) {
      root[record.bookId] = {};
    }
    root[record.bookId][record.chapterIndex] = record;
    const book = this.data.books[record.bookId];
    if (book) {
      book.audioChaptersCount = Object.keys(root[record.bookId]).length;
      book.updatedAt = Date.now();
    }
    this.save("audio_updated", { bookId: record.bookId });
    return record;
  }

  getChapterAudio(bookId: string, chapterIndex: number): ChapterAudioRecord | undefined {
    return this.data.chapterAudio?.[bookId]?.[chapterIndex];
  }

  listChapterAudioForBook(bookId: string): ChapterAudioRecord[] {
    const map = this.data.chapterAudio?.[bookId];
    if (!map) return [];
    return Object.values(map).sort((a, b) => a.chapterIndex - b.chapterIndex);
  }

  deleteChapterAudio(bookId: string, chapterIndex?: number): ChapterAudioRecord[] {
    const root = this.ensureChapterAudioMap();
    const map = root[bookId];
    if (!map) return [];
    const removed: ChapterAudioRecord[] = [];
    if (chapterIndex !== undefined) {
      const rec = map[chapterIndex];
      if (rec) {
        removed.push(rec);
        delete map[chapterIndex];
      }
    } else {
      removed.push(...Object.values(map));
      delete root[bookId];
    }
    for (const rec of removed) {
      if (rec.localAudioPath && fs.existsSync(rec.localAudioPath)) {
        try {
          fs.unlinkSync(rec.localAudioPath);
        } catch {
          // ignore
        }
      }
    }
    const book = this.data.books[bookId];
    if (book) {
      book.audioChaptersCount = this.getChapterAudioCount(bookId);
      book.updatedAt = Date.now();
    }
    if (removed.length > 0) {
      this.save("audio_updated", { bookId });
    }
    return removed;
  }

  // ==================== Client Download Tasks ====================
  createDownloadTask(input: {
    url: string;
    headers?: Record<string, string>;
    title?: string;
    author?: string;
    description?: string;
    category?: string;
    coverUrl?: string | null;
    aiTags?: string[];
    aiReviewSummary?: string;
    aiWarningNotes?: string;
    aiRating?: number;
    serverError?: string;
  }): ClientDownloadTask {
    const now = Date.now();
    const id = `task_${crypto.randomBytes(6).toString("hex")}`;
    const task: ClientDownloadTask = {
      id,
      url: input.url.trim(),
      headers: input.headers ?? {},
      title: (input.title ?? "").trim(),
      author: (input.author ?? "").trim() || "佚名",
      description: (input.description ?? "").trim(),
      category: (input.category ?? "").trim() || "AI 投喂",
      coverUrl: input.coverUrl ?? null,
      aiTags: input.aiTags ?? [],
      aiReviewSummary: input.aiReviewSummary ?? "",
      aiWarningNotes: input.aiWarningNotes ?? "",
      aiRating: input.aiRating ?? 0,
      status: "pending",
      serverError: input.serverError,
      createdAt: now,
      updatedAt: now,
    };
    this.data.downloadTasks[id] = task;
    this.save("task_queued", { taskId: id });
    return task;
  }

  getDownloadTask(taskId: string): ClientDownloadTask | undefined {
    return this.data.downloadTasks[taskId];
  }

  getAllDownloadTasks(status?: ClientDownloadTaskStatus | "all"): ClientDownloadTask[] {
    return Object.values(this.data.downloadTasks)
      .filter((t) => !status || status === "all" || t.status === status)
      .sort((a, b) => b.createdAt - a.createdAt);
  }

  getPendingDownloadTasks(): ClientDownloadTask[] {
    return this.getAllDownloadTasks("pending");
  }

  updateDownloadTask(
    taskId: string,
    patch: Partial<{
      status: ClientDownloadTaskStatus;
      bookId: string;
      error: string;
    }>
  ): ClientDownloadTask | undefined {
    const task = this.data.downloadTasks[taskId];
    if (!task) return undefined;
    if (patch.status) task.status = patch.status;
    if (patch.bookId !== undefined) task.bookId = patch.bookId;
    if (patch.error !== undefined) task.error = patch.error;
    task.updatedAt = Date.now();
    this.save("task_updated", { taskId, bookId: task.bookId });
    return task;
  }

  // ==================== Device Approval & Access Control ====================
  requestDeviceAccess(input: {
    deviceId: string;
    deviceName: string;
    model: string;
    appVersion: string;
    claimSecret: string;
    hardwareFingerprint?: string;
    ip: string;
  }): {
    status: DeviceApprovalStatus;
    pairingCode: string;
    alreadyApproved: boolean;
    autoRebound: boolean;
    deviceToken?: string;
  } {
    const now = Date.now();
    const deviceId = input.deviceId.trim();
    const claimSecretHash = sha256(input.claimSecret.trim());
    const fpRaw = (input.hardwareFingerprint ?? "").trim();
    const fpHash = fpRaw.length >= 16 ? sha256(fpRaw) : undefined;
    const existing = this.data.devices[deviceId];

    // 1. Already approved and same install (matching claimSecret)
    if (existing && existing.status === "approved" && existing.claimSecretHash === claimSecretHash) {
      existing.deviceName = input.deviceName.trim() || existing.deviceName;
      existing.model = input.model.trim() || existing.model;
      existing.appVersion = input.appVersion.trim() || existing.appVersion;
      if (fpHash && !existing.hardwareFingerprintHash) {
        existing.hardwareFingerprintHash = fpHash;
      }
      existing.lastIp = input.ip;
      existing.lastSeenAt = now;
      this.save();
      return {
        status: "approved",
        pairingCode: existing.pairingCode,
        alreadyApproved: true,
        autoRebound: false,
        deviceToken: existing.claimableToken,
      };
    }

    // 2. Already approved physical device after uninstall/reinstall (matching ANDROID_ID hardware fingerprint)
    if (
      existing &&
      existing.status === "approved" &&
      fpHash &&
      existing.hardwareFingerprintHash &&
      existing.hardwareFingerprintHash === fpHash
    ) {
      const freshToken = generateDeviceToken();
      existing.deviceName = input.deviceName.trim() || existing.deviceName;
      existing.model = input.model.trim() || existing.model;
      existing.appVersion = input.appVersion.trim() || existing.appVersion;
      existing.claimSecretHash = claimSecretHash;
      existing.deviceTokenHash = sha256(freshToken);
      existing.claimableToken = freshToken;
      existing.lastIp = input.ip;
      existing.lastSeenAt = now;
      this.save("device_approved", { deviceId });
      console.log(
        `[DeviceAuth] 识别为已授权同设备重装，已自动重新签发令牌免审批: "${existing.deviceName}" (${deviceId})`
      );
      return {
        status: "approved",
        pairingCode: existing.pairingCode,
        alreadyApproved: true,
        autoRebound: true,
        deviceToken: freshToken,
      };
    }

    // 3. Pending with matching claimSecret or matching hardware fingerprint -> keep same pairing code
    if (
      existing &&
      existing.status === "pending" &&
      (existing.claimSecretHash === claimSecretHash ||
        (fpHash && existing.hardwareFingerprintHash && existing.hardwareFingerprintHash === fpHash))
    ) {
      existing.deviceName = input.deviceName.trim() || existing.deviceName;
      existing.model = input.model.trim() || existing.model;
      existing.appVersion = input.appVersion.trim() || existing.appVersion;
      existing.claimSecretHash = claimSecretHash;
      if (fpHash) existing.hardwareFingerprintHash = fpHash;
      existing.lastIp = input.ip;
      existing.lastSeenAt = now;
      this.save();
      return {
        status: "pending",
        pairingCode: existing.pairingCode,
        alreadyApproved: false,
        autoRebound: false,
      };
    }

    // 4. New device, or rejected/revoked device re-applying -> requires SSH approval
    const pairingCode = generatePairingCode();
    const record: DeviceRecord = {
      deviceId,
      deviceName: input.deviceName.trim() || input.model.trim() || "Android 设备",
      model: input.model.trim() || "Unknown",
      appVersion: input.appVersion.trim() || "1.0",
      status: "pending",
      pairingCode,
      claimSecretHash,
      hardwareFingerprintHash: fpHash,
      deviceTokenHash: undefined,
      claimableToken: undefined,
      lastIp: input.ip,
      requestedAt: now,
      lastSeenAt: now,
    };
    this.data.devices[deviceId] = record;
    this.save();
    console.log(
      `[DeviceAuth] 新设备申请接入云端书库: "${record.deviceName}" (${record.model}) | 核对码: ${pairingCode} | deviceId: ${deviceId} | IP: ${input.ip}`
    );
    console.log(`[DeviceAuth] 如需同意，请在本服务器 SSH 执行: audiobook-admin approve ${pairingCode}`);
    return { status: "pending", pairingCode, alreadyApproved: false, autoRebound: false };
  }

  checkDeviceStatus(
    deviceId: string,
    claimSecret: string
  ): {
    status: DeviceApprovalStatus | "unregistered";
    pairingCode?: string;
    deviceToken?: string;
  } {
    const dev = this.data.devices[deviceId.trim()];
    if (!dev) {
      return { status: "unregistered" };
    }
    const secretOk = dev.claimSecretHash === sha256(claimSecret.trim());
    if (!secretOk) {
      return { status: "unregistered" };
    }
    dev.lastSeenAt = Date.now();
    if (dev.status === "approved") {
      return {
        status: "approved",
        pairingCode: dev.pairingCode,
        deviceToken: dev.claimableToken,
      };
    }
    return {
      status: dev.status,
      pairingCode: dev.pairingCode,
    };
  }

  verifyApprovedDevice(deviceId: string, rawToken: string, ip?: string): {
    ok: boolean;
    status: DeviceApprovalStatus | "unregistered";
    device?: DeviceRecord;
  } {
    const dev = this.data.devices[deviceId.trim()];
    if (!dev) {
      return { ok: false, status: "unregistered" };
    }
    if (dev.status !== "approved" || !dev.deviceTokenHash) {
      return { ok: false, status: dev.status };
    }
    if (sha256(rawToken.trim()) !== dev.deviceTokenHash) {
      return { ok: false, status: "revoked" };
    }
    const now = Date.now();
    let changed = false;
    // Clear one-time claimableToken once the phone proves it saved the token
    if (dev.claimableToken) {
      dev.claimableToken = undefined;
      changed = true;
    }
    if (ip && dev.lastIp !== ip) {
      dev.lastIp = ip;
      changed = true;
    }
    if (now - dev.lastSeenAt > 60_000) {
      dev.lastSeenAt = now;
      changed = true;
    }
    if (changed) this.save();
    return { ok: true, status: "approved", device: dev };
  }

  listDevices(statusFilter?: DeviceApprovalStatus | "all"): DeviceRecord[] {
    return Object.values(this.data.devices)
      .filter((d) => !statusFilter || statusFilter === "all" || d.status === statusFilter)
      .sort((a, b) => b.requestedAt - a.requestedAt);
  }

  private findDeviceByIdentifier(identifier: string): DeviceRecord | undefined {
    const q = identifier.trim();
    if (!q) return undefined;
    if (this.data.devices[q]) return this.data.devices[q];
    const byCode = Object.values(this.data.devices).find((d) => d.pairingCode === q);
    if (byCode) return byCode;
    const prefixMatches = Object.values(this.data.devices).filter((d) =>
      d.deviceId.toLowerCase().startsWith(q.toLowerCase())
    );
    return prefixMatches.length === 1 ? prefixMatches[0] : undefined;
  }

  approveDevice(identifier: string): DeviceRecord | undefined {
    const dev = this.findDeviceByIdentifier(identifier);
    if (!dev) return undefined;
    const token = generateDeviceToken();
    dev.status = "approved";
    dev.deviceTokenHash = sha256(token);
    dev.claimableToken = token;
    dev.approvedAt = Date.now();
    dev.revokedAt = undefined;
    this.save("device_approved", { deviceId: dev.deviceId });
    console.log(`[DeviceAuth] 管理员已同意设备接入: "${dev.deviceName}" (${dev.deviceId})`);
    return dev;
  }

  rejectDevice(identifier: string): DeviceRecord | undefined {
    const dev = this.findDeviceByIdentifier(identifier);
    if (!dev) return undefined;
    dev.status = "rejected";
    dev.deviceTokenHash = undefined;
    dev.claimableToken = undefined;
    dev.revokedAt = Date.now();
    this.save("device_rejected", { deviceId: dev.deviceId });
    this.events.emit("device_revoked", dev.deviceId);
    console.log(`[DeviceAuth] 管理员已拒绝设备: "${dev.deviceName}" (${dev.deviceId})`);
    return dev;
  }

  revokeDevice(identifier: string): DeviceRecord | undefined {
    const dev = this.findDeviceByIdentifier(identifier);
    if (!dev) return undefined;
    dev.status = "revoked";
    dev.deviceTokenHash = undefined;
    dev.claimableToken = undefined;
    dev.revokedAt = Date.now();
    this.save("device_revoked", { deviceId: dev.deviceId });
    this.events.emit("device_revoked", dev.deviceId);
    console.log(`[DeviceAuth] 管理员已吊销设备云端权限: "${dev.deviceName}" (${dev.deviceId})`);
    return dev;
  }
}
