import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import AdmZip from "adm-zip";
import * as cheerio from "cheerio";
import iconv from "iconv-lite";
import { BookRecord, ChapterContent, ChapterSummary } from "./types.js";
import { JsonStore } from "./store.js";

export const DEFAULT_CHAPTER_REGEX =
  /^\s*(?:第[零一二三四五六七八九十百千万两0-9]+[章回节卷集部篇].*|Chapter\s+[0-9]+.*|(?:序章|楔子|引子|前言|尾声|后记|番外)[\s：:.-]*.*)$/i;

export interface ParsedLocalBook {
  title: string;
  author: string;
  description: string;
  chapters: ChapterContent[];
  totalWordCount: number;
}

const MAX_PARSED_CACHE = 20;

export class LocalLibraryScanner {
  private readonly booksDir: string;
  private readonly chapterRegex: RegExp;
  private readonly parsedCache = new Map<string, { mtimeMs: number; data: ParsedLocalBook }>();

  constructor(booksDir: string, regexStr?: string) {
    this.booksDir = booksDir;
    fs.mkdirSync(booksDir, { recursive: true });
    this.chapterRegex = this.compileRegex(regexStr);
  }

  getBooksDir(): string {
    return this.booksDir;
  }

  compileRegex(pattern?: string): RegExp {
    if (!pattern) return DEFAULT_CHAPTER_REGEX;
    try {
      return new RegExp(pattern, "i");
    } catch {
      return DEFAULT_CHAPTER_REGEX;
    }
  }

  invalidateCache(filePath?: string): void {
    if (filePath) {
      this.parsedCache.delete(filePath);
    } else {
      this.parsedCache.clear();
    }
  }

  scanDirectory(store: JsonStore): BookRecord[] {
    const files = this.walkBooks(this.booksDir);
    const results: BookRecord[] = [];
    const seenPaths = new Set<string>();

    // Index existing books by localFilePath so AI-imported books in ai-downloads/ai-texts keep their IDs & metadata
    const byFilePath = new Map<string, BookRecord>();
    for (const existingBook of store.getAllBooks()) {
      if (existingBook.localFilePath) {
        byFilePath.set(path.resolve(existingBook.localFilePath), existingBook);
      }
    }

    for (const filePath of files) {
      const ext = path.extname(filePath).toLowerCase();
      if (ext !== ".txt" && ext !== ".epub") continue;
      const absPath = path.resolve(filePath);
      seenPaths.add(absPath);

      const matchedExisting = byFilePath.get(absPath);
      const rel = path.relative(this.booksDir, absPath).replace(/\\/g, "/");
      const id =
        matchedExisting?.id ??
        `srv_${crypto.createHash("md5").update(rel).digest("hex").slice(0, 12)}`;

      try {
        const existing = matchedExisting ?? store.getBook(id);
        const parsed = this.parseBookFile(absPath, existing?.chaptersJsonPath);
        const now = Date.now();
        const record: BookRecord = {
          id,
          title: existing?.title || parsed.title,
          author: existing?.author || parsed.author,
          coverUrl: existing?.coverUrl ?? null,
          description: existing?.description || parsed.description,
          sourceType:
            existing?.sourceType &&
            existing.sourceType !== "LOCAL_TXT" &&
            existing.sourceType !== "LOCAL_EPUB"
              ? existing.sourceType
              : "REMOTE_LOCAL",
          sourceId: existing?.sourceId ?? "mcp_local",
          remoteBookUrl: existing?.remoteBookUrl ?? null,
          localFilePath: absPath,
          chaptersJsonPath: existing?.chaptersJsonPath,
          totalWordCount: parsed.totalWordCount,
          totalChapters: parsed.chapters.length,
          currentChapterIndex: existing?.currentChapterIndex ?? 0,
          currentParagraphIndex: existing?.currentParagraphIndex ?? 0,
          scrollOffset: existing?.scrollOffset ?? 0,
          lastReadTime: Math.round(existing?.lastReadTime ?? fs.statSync(absPath).mtimeMs),
          updatedAt: Math.round(existing?.updatedAt ?? now),
          aiTags: existing?.aiTags ?? [],
          aiReviewSummary: existing?.aiReviewSummary ?? "",
          aiWarningNotes: existing?.aiWarningNotes ?? "",
          aiRating: existing?.aiRating ?? 0,
          aiUpdatedAt: existing?.aiUpdatedAt ?? 0,
          category: existing?.category ?? "服务端书库",
        };
        const saved = store.upsertBook(record, { allowResurrect: !store.isDeleted(id) });
        if (saved) results.push(saved);
      } catch (err) {
        console.warn(`[Scanner] Failed to parse ${absPath}:`, err);
      }
    }

    // Prune ghost local-only books whose files were manually deleted from BOOKS_DIR
    // IMPORTANT: Never prune books backed up in Google Drive (their local cache may be intentionally evicted by LRU)
    for (const b of store.getAllBooks()) {
      if (
        !b.cloudFilePath &&
        b.localFilePath &&
        !fs.existsSync(b.localFilePath) &&
        !seenPaths.has(path.resolve(b.localFilePath))
      ) {
        store.deleteBook(b.id, { deleteLocalFiles: false, emitReason: "book_deleted" });
      }
    }

    return results;
  }

  getLocalChapters(book: BookRecord): ChapterSummary[] {
    if (book.chaptersJsonPath && fs.existsSync(book.chaptersJsonPath)) {
      const parsed = this.parseBookFile(book.localFilePath ?? book.chaptersJsonPath, book.chaptersJsonPath);
      return parsed.chapters.map((c) => ({
        index: c.index,
        title: c.title,
        wordCount: c.wordCount,
      }));
    }
    if (!book.localFilePath || !fs.existsSync(book.localFilePath)) return [];
    const parsed = this.parseBookFile(book.localFilePath, book.chaptersJsonPath);
    return parsed.chapters.map((c) => ({
      index: c.index,
      title: c.title,
      wordCount: c.wordCount,
    }));
  }

  private resolveReadableBookPath(book: BookRecord): string | null {
    if (book.chaptersJsonPath && fs.existsSync(book.chaptersJsonPath)) {
      return book.localFilePath && fs.existsSync(book.localFilePath)
        ? book.localFilePath
        : book.chaptersJsonPath;
    }
    if (book.localFilePath && fs.existsSync(book.localFilePath)) {
      return book.localFilePath;
    }
    return null;
  }

  getLocalChapterContent(book: BookRecord, chapterIndex: number): ChapterContent | null {
    const targetPath = this.resolveReadableBookPath(book);
    if (!targetPath) return null;
    const parsed = this.parseBookFile(targetPath, book.chaptersJsonPath);
    return parsed.chapters[chapterIndex] ?? null;
  }

  getLocalChaptersBatch(book: BookRecord, fromIndex: number, limit: number): ChapterContent[] {
    const targetPath = this.resolveReadableBookPath(book);
    if (!targetPath) return [];
    const parsed = this.parseBookFile(targetPath, book.chaptersJsonPath);
    const start = Math.max(0, fromIndex);
    const count = Math.min(Math.max(1, limit), 200);
    return parsed.chapters.slice(start, start + count);
  }

  parseBookFile(filePath: string, chaptersJsonPath?: string, customRegex?: string): ParsedLocalBook {
    const cacheKey = chaptersJsonPath && fs.existsSync(chaptersJsonPath) ? chaptersJsonPath : filePath;
    const stat = fs.statSync(cacheKey);
    const cached = !customRegex ? this.parsedCache.get(cacheKey) : undefined;
    if (cached && cached.mtimeMs === stat.mtimeMs) {
      // Refresh LRU order
      this.parsedCache.delete(cacheKey);
      this.parsedCache.set(cacheKey, cached);
      return cached.data;
    }

    let data: ParsedLocalBook;
    if (chaptersJsonPath && fs.existsSync(chaptersJsonPath)) {
      data = this.parseStructuredChaptersJson(chaptersJsonPath, filePath);
    } else {
      const ext = path.extname(filePath).toLowerCase();
      data =
        ext === ".epub"
          ? this.parseEpub(filePath)
          : this.parseTxt(filePath, customRegex ? this.compileRegex(customRegex) : undefined);
    }

    if (!customRegex) {
      this.parsedCache.set(cacheKey, { mtimeMs: stat.mtimeMs, data });
      if (this.parsedCache.size > MAX_PARSED_CACHE) {
        const oldestKey = this.parsedCache.keys().next().value;
        if (oldestKey) this.parsedCache.delete(oldestKey);
      }
    }
    return data;
  }

  private parseStructuredChaptersJson(jsonPath: string, fallbackFilePath: string): ParsedLocalBook {
    const raw = fs.readFileSync(jsonPath, "utf-8");
    const parsed = JSON.parse(raw) as {
      title?: string;
      author?: string;
      description?: string;
      chapters?: Array<{ title: string; content: string }>;
    };
    const baseName = path.basename(fallbackFilePath, path.extname(fallbackFilePath));
    const chapters: ChapterContent[] = [];
    let totalWordCount = 0;

    for (const ch of parsed.chapters ?? []) {
      const content = String(ch.content ?? "").replace(/\r\n/g, "\n").replace(/\r/g, "\n").trim();
      if (!content) continue;
      const wc = content.replace(/\s+/g, "").length;
      totalWordCount += wc;
      chapters.push({
        index: chapters.length,
        title: String(ch.title || `第 ${chapters.length + 1} 章`).trim().slice(0, 80),
        content,
        wordCount: wc,
      });
    }

    return {
      title: parsed.title?.trim() || baseName,
      author: parsed.author?.trim() || "AI 投喂",
      description: parsed.description?.trim() || `AI 投喂小说，共 ${chapters.length} 章`,
      chapters,
      totalWordCount,
    };
  }

  decodeBufferAuto(buf: Buffer): string {
    if (buf.length >= 3 && buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf) {
      return buf.subarray(3).toString("utf-8");
    }
    if (buf.length >= 2 && buf[0] === 0xff && buf[1] === 0xfe) {
      return iconv.decode(buf.subarray(2), "utf-16le");
    }
    if (buf.length >= 2 && buf[0] === 0xfe && buf[1] === 0xff) {
      return iconv.decode(buf.subarray(2), "utf-16be");
    }
    const sample =
      buf.length > 32768 ? this.trimIncompleteUtf8Tail(buf.subarray(0, 32768)) : buf;
    try {
      const decoder = new TextDecoder("utf-8", { fatal: true });
      decoder.decode(sample);
      return buf.toString("utf-8");
    } catch {
      return iconv.decode(buf, "gb18030");
    }
  }

  private trimIncompleteUtf8Tail(buf: Buffer): Buffer {
    if (buf.length === 0) return buf;
    let i = buf.length - 1;
    let contCount = 0;
    while (i >= 0 && contCount < 3 && (buf[i] & 0xc0) === 0x80) {
      i--;
      contCount++;
    }
    if (i < 0) return buf;
    const lead = buf[i];
    let expectedLen = 1;
    if ((lead & 0x80) === 0x00) expectedLen = 1;
    else if ((lead & 0xe0) === 0xc0) expectedLen = 2;
    else if ((lead & 0xf0) === 0xe0) expectedLen = 3;
    else if ((lead & 0xf8) === 0xf0) expectedLen = 4;
    else return buf;
    const actualLen = buf.length - i;
    return actualLen < expectedLen ? buf.subarray(0, i) : buf;
  }

  parseTxtText(text: string, fallbackTitle: string, regexOverride?: RegExp): ParsedLocalBook {
    const regex = regexOverride ?? this.chapterRegex;
    const normalized = text.replace(/\r\n/g, "\n").replace(/\r/g, "\n");
    const lines = normalized.split("\n");

    const chapters: ChapterContent[] = [];
    let currentTitle = "序言 / 引子";
    let buffer: string[] = [];
    let bufferChars = 0;
    let foundExplicit = false;
    let totalWordCount = 0;

    const flush = (title: string) => {
      const content = buffer.join("\n").trim();
      buffer = [];
      bufferChars = 0;
      if (!content) return;
      const wc = content.replace(/\s+/g, "").length;
      totalWordCount += wc;
      chapters.push({
        index: chapters.length,
        title: title.slice(0, 80),
        content,
        wordCount: wc,
      });
    };

    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (!line) continue;
      if (line.length <= 64 && regex.test(line)) {
        if (buffer.length > 0) flush(currentTitle);
        currentTitle = line;
        foundExplicit = true;
      } else {
        buffer.push(line);
        bufferChars += line.length;
        if (!foundExplicit && bufferChars >= 3500) {
          flush(`第 ${chapters.length + 1} 节`);
        } else if (bufferChars >= 25000) {
          flush(currentTitle);
          currentTitle = `${currentTitle} (续)`;
        }
      }
    }
    if (buffer.length > 0) {
      flush(
        foundExplicit
          ? currentTitle
          : chapters.length > 0
            ? `第 ${chapters.length + 1} 节`
            : "正文"
      );
    }

    return {
      title: fallbackTitle,
      author: "服务端本地 TXT",
      description: `共 ${chapters.length} 章，约 ${totalWordCount} 字`,
      chapters,
      totalWordCount,
    };
  }

  private parseTxt(filePath: string, regexOverride?: RegExp): ParsedLocalBook {
    const baseName = path.basename(filePath, path.extname(filePath));
    const buf = fs.readFileSync(filePath);
    const text = this.decodeBufferAuto(buf);
    return this.parseTxtText(text, baseName, regexOverride);
  }

  parseEpub(filePath: string): ParsedLocalBook {
    const baseName = path.basename(filePath, path.extname(filePath));
    const zip = new AdmZip(filePath);
    const entries = new Map<string, Buffer>();
    for (const e of zip.getEntries()) {
      if (!e.isDirectory) {
        const norm = e.entryName.replace(/\\/g, "/").replace(/^\//, "");
        entries.set(norm, e.getData());
      }
    }

    let opfPath = "";
    const containerBuf = entries.get("META-INF/container.xml");
    if (containerBuf) {
      const $c = cheerio.load(containerBuf.toString("utf-8"), { xmlMode: true });
      opfPath = $c("rootfile").attr("full-path") ?? "";
    }
    if (!opfPath) {
      opfPath = [...entries.keys()].find((k) => k.toLowerCase().endsWith(".opf")) ?? "";
    }

    const opfDir = opfPath.includes("/") ? opfPath.slice(0, opfPath.lastIndexOf("/")) : "";
    let title = baseName;
    let author = "服务端本地 EPUB";
    let description = "";
    const manifest = new Map<string, string>();
    const spine: string[] = [];

    if (opfPath && entries.has(opfPath)) {
      const $opf = cheerio.load(entries.get(opfPath)!.toString("utf-8"), { xmlMode: true });
      title = $opf("dc\\:title, title").first().text().trim() || baseName;
      author = $opf("dc\\:creator, creator").first().text().trim() || author;
      description = $opf("dc\\:description, description").first().text().trim();

      $opf("manifest > item").each((_, el) => {
        const id = $opf(el).attr("id") ?? "";
        const rawHref = $opf(el).attr("href") ?? "";
        if (id && rawHref) {
          let decodedHref = rawHref.split("#")[0];
          try {
            decodedHref = decodeURIComponent(decodedHref);
          } catch {
            // keep raw if malformed percent-encoding
          }
          const full = opfDir ? path.posix.normalize(`${opfDir}/${decodedHref}`) : decodedHref;
          manifest.set(id, full.replace(/^\//, ""));
        }
      });
      $opf("spine > itemref").each((_, el) => {
        const idref = $opf(el).attr("idref");
        if (idref && manifest.has(idref)) spine.push(manifest.get(idref)!);
      });
    }

    const htmlPaths =
      spine.length > 0
        ? spine
        : [...entries.keys()].filter((k) => /\.(xhtml|html|htm)$/i.test(k)).sort();

    const chapters: ChapterContent[] = [];
    let totalWordCount = 0;

    for (const p of htmlPaths) {
      const raw = entries.get(p);
      if (!raw) continue;
      const $ = cheerio.load(raw.toString("utf-8"));
      $("script, style").remove();
      const chTitle =
        $("h1, h2, h3, title").first().text().trim().slice(0, 60) || `第 ${chapters.length + 1} 章`;
      const paras: string[] = [];
      const seen = new Set<string>();
      $("p, h1, h2, h3, li").each((_, el) => {
        // Avoid duplicate extraction when <li> contains <p>
        if ($(el).find("p, div").length > 0) return;
        const t = $(el).text().trim();
        if (t && !seen.has(t)) {
          seen.add(t);
          paras.push(t);
        }
      });
      const content = paras.length > 0 ? paras.join("\n") : $("body").text().trim();
      if (!content) continue;
      const wc = content.replace(/\s+/g, "").length;
      totalWordCount += wc;
      chapters.push({
        index: chapters.length,
        title: chTitle,
        content,
        wordCount: wc,
      });
    }

    return {
      title,
      author,
      description: description || `EPUB 电子书，共 ${chapters.length} 章`,
      chapters,
      totalWordCount,
    };
  }

  private walkBooks(dir: string): string[] {
    if (!fs.existsSync(dir)) return [];
    const out: string[] = [];
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) {
        out.push(...this.walkBooks(full));
      } else if (entry.isFile()) {
        out.push(full);
      }
    }
    return out;
  }
}
