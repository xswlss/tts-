import fs from "node:fs";
import path from "node:path";
import { randomUUID } from "node:crypto";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { BookRecord } from "./types.js";
import type { JsonStore } from "./store.js";

const execFileAsync = promisify(execFile);

export interface StorageStats {
  enabled: boolean;
  configured: boolean;
  remote: string;
  localCacheBytes: number;
  localCacheMaxBytes: number;
  totalBooks: number;
  cloudBackedBooks: number;
  localCachedCloudBooks: number;
  localOnlyBooks: number;
}

export class CloudStorageManager {
  private readonly booksDir: string;
  private readonly remoteBase: string; // e.g. "gdrive:ai-audiobook/books"
  private readonly remoteName: string; // e.g. "gdrive"
  private readonly maxCacheBytes: number;
  private readonly lastAccessMs = new Map<string, number>();
  private readonly inFlightDownloads = new Map<string, Promise<boolean>>();
  private cachedConfigured: { checkedAt: number; value: boolean } = { checkedAt: 0, value: false };

  constructor(booksDir: string, remoteBase?: string, maxCacheMb?: number) {
    this.booksDir = path.resolve(booksDir);
    this.remoteBase = (remoteBase ?? "").trim().replace(/\/+$/, "");
    this.remoteName = this.remoteBase.includes(":") ? this.remoteBase.split(":")[0].trim() : "";
    const mb = Number(maxCacheMb ?? 200);
    this.maxCacheBytes = Math.max(20, Number.isFinite(mb) ? mb : 200) * 1024 * 1024;
  }

  getRemoteBase(): string {
    return this.remoteBase;
  }

  isEnabled(): boolean {
    return Boolean(this.remoteBase && this.remoteName);
  }

  async isConfigured(forceRefresh = false): Promise<boolean> {
    if (!this.isEnabled()) return false;
    const now = Date.now();
    if (!forceRefresh && now - this.cachedConfigured.checkedAt < 30_000) {
      return this.cachedConfigured.value;
    }
    try {
      const { stdout } = await execFileAsync("rclone", ["listremotes"], { timeout: 10_000 });
      const remotes = stdout
        .split(/\r?\n/)
        .map((l) => l.trim().replace(/:$/, ""))
        .filter(Boolean);
      const ok = remotes.includes(this.remoteName);
      this.cachedConfigured = { checkedAt: now, value: ok };
      return ok;
    } catch {
      this.cachedConfigured = { checkedAt: now, value: false };
      return false;
    }
  }

  private toRelativePath(localPath: string): string {
    const abs = path.resolve(localPath);
    const rel = path.relative(this.booksDir, abs).replace(/\\/g, "/");
    if (!rel || rel.startsWith("..")) {
      return path.basename(abs);
    }
    return rel;
  }

  private remoteTarget(relPath: string): string {
    const cleanRel = relPath.replace(/^\/+/, "");
    return `${this.remoteBase}/${cleanRel}`;
  }

  private async rcloneCopyTo(src: string, dst: string): Promise<void> {
    await execFileAsync(
      "rclone",
      ["copyto", src, dst, "--retries", "3", "--low-level-retries", "5", "--timeout", "120s"],
      { timeout: 300_000 }
    );
  }

  private async downloadBookFile(cloudPath: string, dest: string): Promise<void> {
    const temp = dest + "." + randomUUID() + ".tmp";
    fs.mkdirSync(path.dirname(dest), { recursive: true });
    try {
      await this.rcloneCopyTo(this.remoteTarget(cloudPath), temp);
      fs.renameSync(temp, dest);
    } finally {
      fs.rmSync(temp, { force: true });
    }
  }

  private async rcloneDeleteFile(target: string): Promise<void> {
    try {
      await execFileAsync("rclone", ["deletefile", target], { timeout: 60_000 });
    } catch {
      // Ignore if file already missing on Google Drive
    }
  }

  touchAccess(bookId: string): void {
    this.lastAccessMs.set(bookId, Date.now());
  }

  /**
   * Uploads a book's local file(s) to Google Drive if rclone remote is configured.
   * Returns updated cloud paths so caller can persist them into store.json.
   */
  async uploadBookFiles(
    book: BookRecord,
    store: JsonStore
  ): Promise<{ uploaded: boolean; cloudFilePath?: string; cloudChaptersJsonPath?: string; error?: string }> {
    this.touchAccess(book.id);
    const configured = await this.isConfigured();
    if (!configured) {
      return { uploaded: false };
    }

    let cloudFilePath = book.cloudFilePath;
    let cloudChaptersJsonPath = book.cloudChaptersJsonPath;

    try {
      if (book.localFilePath && fs.existsSync(book.localFilePath)) {
        const rel = this.toRelativePath(book.localFilePath);
        await this.rcloneCopyTo(book.localFilePath, this.remoteTarget(rel));
        cloudFilePath = rel;
      }
      if (book.chaptersJsonPath && fs.existsSync(book.chaptersJsonPath)) {
        const rel = this.toRelativePath(book.chaptersJsonPath);
        await this.rcloneCopyTo(book.chaptersJsonPath, this.remoteTarget(rel));
        cloudChaptersJsonPath = rel;
      }

      if (cloudFilePath || cloudChaptersJsonPath) {
        store.setBookCloudPaths(book.id, cloudFilePath, cloudChaptersJsonPath);
        this.pruneLocalCache(store, book.id);
        return { uploaded: true, cloudFilePath, cloudChaptersJsonPath };
      }
      return { uploaded: false };
    } catch (err: any) {
      const msg = err?.stderr || err?.message || String(err);
      console.error(`[CloudStorage] Upload failed for ${book.id}:`, msg);
      return { uploaded: false, error: msg };
    }
  }

  /**
   * Ensures a book's local file(s) are present in VPS cache before reading chapters.
   * Transparently fetches from Google Drive on cache miss and enforces LRU cache cap.
   */
  async ensureBookLocal(book: BookRecord, store: JsonStore): Promise<boolean> {
    this.touchAccess(book.id);

    const needsMainFile = Boolean(book.cloudFilePath && (!book.localFilePath || !fs.existsSync(book.localFilePath)));
    const needsChaptersJson = Boolean(
      book.cloudChaptersJsonPath && (!book.chaptersJsonPath || !fs.existsSync(book.chaptersJsonPath))
    );

    if (!needsMainFile && !needsChaptersJson) {
      return Boolean(
        (book.localFilePath && fs.existsSync(book.localFilePath)) ||
          (book.chaptersJsonPath && fs.existsSync(book.chaptersJsonPath))
      );
    }

    const existingPromise = this.inFlightDownloads.get(book.id);
    if (existingPromise) {
      return existingPromise;
    }

    const task = (async () => {
      try {
        if (!(await this.isConfigured())) return false;
        let mainPath = book.localFilePath;
        let chaptersPath = book.chaptersJsonPath;
        if (needsMainFile && book.cloudFilePath) {
          mainPath = mainPath ? path.resolve(mainPath) : path.join(this.booksDir, book.cloudFilePath);
          await this.downloadBookFile(book.cloudFilePath, mainPath);
        }
        if (needsChaptersJson && book.cloudChaptersJsonPath) {
          chaptersPath = chaptersPath ? path.resolve(chaptersPath) : path.join(this.booksDir, book.cloudChaptersJsonPath);
          await this.downloadBookFile(book.cloudChaptersJsonPath, chaptersPath);
        }
        book.localFilePath = mainPath;
        book.chaptersJsonPath = chaptersPath;
        this.touchAccess(book.id);
        this.pruneLocalCache(store, book.id);
        return true;
      } catch (err: any) {
        console.error(`[CloudStorage] Download from Google Drive failed for ${book.id}:`, err?.message ?? err);
        return false;
      }
    })().finally(() => this.inFlightDownloads.delete(book.id));

    this.inFlightDownloads.set(book.id, task);
    return task;
  }

  async deleteCloudFiles(book: BookRecord): Promise<void> {
    if (!book.cloudFilePath && !book.cloudChaptersJsonPath) return;
    const configured = await this.isConfigured();
    if (!configured) return;
    if (book.cloudFilePath) {
      await this.rcloneDeleteFile(this.remoteTarget(book.cloudFilePath));
    }
    if (book.cloudChaptersJsonPath) {
      await this.rcloneDeleteFile(this.remoteTarget(book.cloudChaptersJsonPath));
    }
  }

  async uploadRelativeFile(localPath: string): Promise<{ uploaded: boolean; cloudPath?: string }> {
    const configured = await this.isConfigured();
    if (!configured || !fs.existsSync(localPath)) {
      return { uploaded: false };
    }
    try {
      const rel = this.toRelativePath(localPath);
      await this.rcloneCopyTo(localPath, this.remoteTarget(rel));
      return { uploaded: true, cloudPath: rel };
    } catch (err: any) {
      console.error(`[CloudStorage] Audio/file upload failed (${localPath}):`, err?.message ?? err);
      return { uploaded: false };
    }
  }

  async ensureRelativeFileLocal(localPath: string | undefined, cloudPath: string | undefined): Promise<string | null> {
    if (localPath && fs.existsSync(localPath)) {
      return localPath;
    }
    if (!cloudPath) return null;
    const configured = await this.isConfigured();
    if (!configured) return null;
    try {
      const dest = localPath ? path.resolve(localPath) : path.join(this.booksDir, cloudPath);
      fs.mkdirSync(path.dirname(dest), { recursive: true });
      await this.rcloneCopyTo(this.remoteTarget(cloudPath), dest);
      return fs.existsSync(dest) ? dest : null;
    } catch (err: any) {
      console.error(`[CloudStorage] Audio/file download failed (${cloudPath}):`, err?.message ?? err);
      return null;
    }
  }

  async listRemoteFiles(relSubdir: string): Promise<string[]> {
    const configured = await this.isConfigured();
    if (!configured) return [];
    const target = this.remoteTarget(relSubdir);
    try {
      const { stdout } = await execFileAsync(
        "rclone",
        ["lsf", "-R", "--files-only", target],
        { timeout: 60_000, maxBuffer: 16 * 1024 * 1024 }
      );
      const cleanSub = relSubdir.replace(/^\/+|\/+$/g, "");
      return stdout
        .split(/\r?\n/)
        .map((l) => l.trim())
        .filter(Boolean)
        .map((rel) => (cleanSub ? `${cleanSub}/${rel}` : rel));
    } catch {
      return [];
    }
  }

  async readRemoteJson<T = any>(relPath: string): Promise<T | null> {
    const configured = await this.isConfigured();
    if (!configured) return null;
    try {
      const { stdout } = await execFileAsync(
        "rclone",
        ["cat", this.remoteTarget(relPath)],
        { timeout: 30_000, maxBuffer: 8 * 1024 * 1024 }
      );
      return JSON.parse(stdout) as T;
    } catch {
      return null;
    }
  }

  touchLocalFileAccess(localPath: string): void {
    try {
      const now = new Date();
      fs.utimesSync(localPath, now, now);
    } catch {
      // ignore
    }
  }

  /**
   * Evicts cached local chapter audio files (.ogg/.opus/.mp3/.m4a/.wav) that are safely backed up
   * on Google Drive, enforcing both TTL (default 7d) and total cache budget (LOCAL_CACHE_MAX_MB).
   */
  pruneAudioCache(
    store: JsonStore,
    ttlDays = Number(process.env.AUDIO_CACHE_TTL_DAYS ?? 7)
  ): { evictedAudioCount: number; freedBytes: number; remainingAudioBytes: number } {
    const now = Date.now();
    const ttlMs = Math.max(1, Number.isFinite(ttlDays) ? ttlDays : 7) * 24 * 3600 * 1000;
    const entries: Array<{ filePath: string; bytes: number; lastUsed: number }> = [];
    let totalAudioBytes = 0;

    for (const book of store.getAllBooks()) {
      for (const rec of store.listChapterAudioForBook(book.id)) {
        if (!rec.cloudAudioPath || !rec.localAudioPath) continue;
        if (!fs.existsSync(rec.localAudioPath)) continue;
        try {
          const st = fs.statSync(rec.localAudioPath);
          const lastUsed = Math.max(st.atimeMs || 0, st.mtimeMs || 0);
          totalAudioBytes += st.size;
          entries.push({ filePath: rec.localAudioPath, bytes: st.size, lastUsed });
        } catch {
          // ignore
        }
      }
    }

    let evictedAudioCount = 0;
    let freedBytes = 0;

    // Pass 1: TTL expiry
    const survivors: typeof entries = [];
    for (const item of entries) {
      if (now - item.lastUsed > ttlMs) {
        try {
          fs.unlinkSync(item.filePath);
          totalAudioBytes -= item.bytes;
          freedBytes += item.bytes;
          evictedAudioCount++;
        } catch {
          survivors.push(item);
        }
      } else {
        survivors.push(item);
      }
    }

    // Pass 2: LRU size cap (keep within maxCacheBytes)
    if (totalAudioBytes > this.maxCacheBytes) {
      survivors.sort((a, b) => a.lastUsed - b.lastUsed);
      for (const item of survivors) {
        if (totalAudioBytes <= this.maxCacheBytes) break;
        try {
          fs.unlinkSync(item.filePath);
          totalAudioBytes -= item.bytes;
          freedBytes += item.bytes;
          evictedAudioCount++;
        } catch {
          // ignore
        }
      }
    }

    if (evictedAudioCount > 0) {
      console.log(
        `[CloudStorage] Pruned ${evictedAudioCount} cached audio file(s), freed ${(freedBytes / 1024 / 1024).toFixed(2)} MB`
      );
    }
    return {
      evictedAudioCount,
      freedBytes,
      remainingAudioBytes: Math.max(0, totalAudioBytes),
    };
  }

  async deleteRelativeFile(cloudPath: string | undefined): Promise<void> {
    if (!cloudPath) return;
    const configured = await this.isConfigured();
    if (!configured) return;
    await this.rcloneDeleteFile(this.remoteTarget(cloudPath));
  }

  /**
   * Evicts least-recently-used local cached files for books that are safely backed up on Google Drive.
   * Never deletes files that have NOT yet been uploaded to Google Drive.
   */
  pruneLocalCache(
    store: JsonStore,
    protectBookId?: string
  ): { evictedCount: number; currentBytes: number; maxBytes: number } {
    const cachedEntries: Array<{ book: BookRecord; bytes: number; lastUsed: number; files: string[] }> = [];
    let totalBytes = 0;

    for (const book of store.getAllBooks()) {
      const files: string[] = [];
      let bytes = 0;
      for (const p of [book.localFilePath, book.chaptersJsonPath]) {
        if (p && fs.existsSync(p)) {
          try {
            bytes += fs.statSync(p).size;
            files.push(p);
          } catch {
            // ignore
          }
        }
      }
      if (files.length === 0) continue;
      totalBytes += bytes;

      // Only eligible for eviction if backed up in Google Drive
      if (book.cloudFilePath) {
        const lastUsed = this.lastAccessMs.get(book.id) ?? book.lastReadTime ?? book.updatedAt ?? 0;
        cachedEntries.push({ book, bytes, lastUsed, files });
      }
    }

    if (totalBytes <= this.maxCacheBytes) {
      return { evictedCount: 0, currentBytes: totalBytes, maxBytes: this.maxCacheBytes };
    }

    cachedEntries.sort((a, b) => a.lastUsed - b.lastUsed);
    let evictedCount = 0;

    for (const item of cachedEntries) {
      if (totalBytes <= this.maxCacheBytes) break;
      if (protectBookId && item.book.id === protectBookId) continue;

      for (const f of item.files) {
        try {
          fs.unlinkSync(f);
        } catch {
          // ignore
        }
      }
      totalBytes -= item.bytes;
      evictedCount++;
      console.log(
        `[CloudStorage] Evicted local cache for 《${item.book.title}》 (${item.book.id}, freed ${(item.bytes / 1024 / 1024).toFixed(2)} MB; kept safely on Google Drive)`
      );
    }

    const audioPrune = this.pruneAudioCache(store);
    return {
      evictedCount: evictedCount + audioPrune.evictedAudioCount,
      currentBytes: Math.max(0, totalBytes) + audioPrune.remainingAudioBytes,
      maxBytes: this.maxCacheBytes,
    };
  }

  async migrateAllLocalToCloud(
    store: JsonStore
  ): Promise<{ uploaded: number; skipped: number; failed: number; prunedCount: number }> {
    const configured = await this.isConfigured(true);
    if (!configured) {
      throw new Error(`rclone 远程配置 "${this.remoteName}" 尚未授权，请先在服务器运行 rclone config 完成 Google Drive 授权`);
    }
    let uploaded = 0;
    let skipped = 0;
    let failed = 0;
    for (const book of store.getAllBooks()) {
      if (book.cloudFilePath) {
        skipped++;
        continue;
      }
      if (!book.localFilePath || !fs.existsSync(book.localFilePath)) {
        skipped++;
        continue;
      }
      const res = await this.uploadBookFiles(book, store);
      if (res.uploaded) uploaded++;
      else failed++;
    }
    const { evictedCount } = this.pruneLocalCache(store);
    return { uploaded, skipped, failed, prunedCount: evictedCount };
  }

  async getStats(store: JsonStore): Promise<StorageStats> {
    const books = store.getAllBooks();
    let localCacheBytes = 0;
    let cloudBackedBooks = 0;
    let localCachedCloudBooks = 0;
    let localOnlyBooks = 0;

    for (const b of books) {
      let hasLocal = false;
      for (const p of [b.localFilePath, b.chaptersJsonPath]) {
        if (p && fs.existsSync(p)) {
          hasLocal = true;
          try {
            localCacheBytes += fs.statSync(p).size;
          } catch {
            // ignore
          }
        }
      }
      if (b.cloudFilePath) {
        cloudBackedBooks++;
        if (hasLocal) localCachedCloudBooks++;
      } else if (hasLocal) {
        localOnlyBooks++;
      }
    }

    return {
      enabled: this.isEnabled(),
      configured: await this.isConfigured(),
      remote: this.remoteBase,
      localCacheBytes,
      localCacheMaxBytes: this.maxCacheBytes,
      totalBooks: books.length,
      cloudBackedBooks,
      localCachedCloudBooks,
      localOnlyBooks,
    };
  }
}
