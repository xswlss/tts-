import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import AdmZip from "adm-zip";
import * as cheerio from "cheerio";
import iconv from "iconv-lite";
import { BookRecord, ChapterContent, ChapterSummary } from "./types.js";
import { JsonStore } from "./store.js";

const DEFAULT_REGEX = /^\s*第[零一二三四五六七八九十百千万0-9]+[章回节卷集部篇].*$/;

interface ParsedLocalBook {
  title: string;
  author: string;
  description: string;
  chapters: ChapterContent[];
  totalWordCount: number;
}

export class LocalLibraryScanner {
  private readonly booksDir: string;
  private readonly chapterRegex: RegExp;
  private readonly parsedCache = new Map<string, { mtimeMs: number; data: ParsedLocalBook }>();

  constructor(booksDir: string, regexStr?: string) {
    this.booksDir = booksDir;
    fs.mkdirSync(booksDir, { recursive: true });
    this.chapterRegex = this.compileRegex(regexStr);
  }

  private compileRegex(pattern?: string): RegExp {
    if (!pattern) return DEFAULT_REGEX;
    try {
      return new RegExp(pattern);
    } catch {
      return DEFAULT_REGEX;
    }
  }

  scanDirectory(store: JsonStore): BookRecord[] {
    const files = this.walkBooks(this.booksDir);
    const results: BookRecord[] = [];
    for (const filePath of files) {
      const ext = path.extname(filePath).toLowerCase();
      if (ext !== ".txt" && ext !== ".epub") continue;
      const rel = path.relative(this.booksDir, filePath).replace(/\\/g, "/");
      const id = `srv_${crypto.createHash("md5").update(rel).digest("hex").slice(0, 12)}`;
      try {
        const parsed = this.parseBookFile(filePath);
        const existing = store.getBook(id);
        const record: BookRecord = {
          id,
          title: parsed.title,
          author: parsed.author,
          coverUrl: existing?.coverUrl ?? null,
          description: parsed.description,
          sourceType: "REMOTE_LOCAL",
          sourceId: "mcp_local",
          remoteBookUrl: null,
          localFilePath: filePath,
          totalWordCount: parsed.totalWordCount,
          totalChapters: parsed.chapters.length,
          currentChapterIndex: existing?.currentChapterIndex ?? 0,
          currentParagraphIndex: existing?.currentParagraphIndex ?? 0,
          scrollOffset: existing?.scrollOffset ?? 0,
          lastReadTime: existing?.lastReadTime ?? fs.statSync(filePath).mtimeMs,
          aiTags: existing?.aiTags ?? [],
          aiReviewSummary: existing?.aiReviewSummary ?? "",
          aiWarningNotes: existing?.aiWarningNotes ?? "",
          aiRating: existing?.aiRating ?? 0,
          aiUpdatedAt: existing?.aiUpdatedAt ?? 0,
          category: existing?.category ?? "服务端本地",
        };
        results.push(store.upsertBook(record));
      } catch (err) {
        console.warn(`[Scanner] Failed to parse ${filePath}:`, err);
      }
    }
    return results;
  }

  getLocalChapters(book: BookRecord): ChapterSummary[] {
    if (!book.localFilePath || !fs.existsSync(book.localFilePath)) return [];
    const parsed = this.parseBookFile(book.localFilePath);
    return parsed.chapters.map((c) => ({
      index: c.index,
      title: c.title,
      wordCount: c.wordCount,
    }));
  }

  getLocalChapterContent(book: BookRecord, chapterIndex: number): ChapterContent | null {
    if (!book.localFilePath || !fs.existsSync(book.localFilePath)) return null;
    const parsed = this.parseBookFile(book.localFilePath);
    return parsed.chapters[chapterIndex] ?? null;
  }

  private parseBookFile(filePath: string): ParsedLocalBook {
    const stat = fs.statSync(filePath);
    const cached = this.parsedCache.get(filePath);
    if (cached && cached.mtimeMs === stat.mtimeMs) {
      return cached.data;
    }

    const ext = path.extname(filePath).toLowerCase();
    const data = ext === ".epub" ? this.parseEpub(filePath) : this.parseTxt(filePath);
    this.parsedCache.set(filePath, { mtimeMs: stat.mtimeMs, data });
    return data;
  }

  private decodeBufferAuto(buf: Buffer): string {
    if (buf.length >= 3 && buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf) {
      return buf.subarray(3).toString("utf-8");
    }
    const sample = buf.subarray(0, Math.min(buf.length, 32768));
    try {
      const decoder = new TextDecoder("utf-8", { fatal: true });
      decoder.decode(sample.subarray(0, Math.max(0, sample.length - 4)));
      return buf.toString("utf-8");
    } catch {
      return iconv.decode(buf, "gb18030");
    }
  }

  private parseTxt(filePath: string): ParsedLocalBook {
    const baseName = path.basename(filePath, path.extname(filePath));
    const buf = fs.readFileSync(filePath);
    const text = this.decodeBufferAuto(buf).replace(/\r\n/g, "\n").replace(/\r/g, "\n");
    const lines = text.split("\n");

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
      if (line.length <= 60 && this.chapterRegex.test(line)) {
        if (buffer.length > 0) flush(currentTitle);
        currentTitle = line;
        foundExplicit = true;
      } else {
        buffer.push(line);
        bufferChars += line.length;
        if (!foundExplicit && bufferChars >= 3500) {
          flush(`第 ${chapters.length + 1} 节`);
        }
      }
    }
    if (buffer.length > 0) {
      flush(foundExplicit ? currentTitle : chapters.length > 0 ? `第 ${chapters.length + 1} 节` : "正文");
    }

    return {
      title: baseName,
      author: "服务端本地 TXT",
      description: `位于服务端本地目录，共 ${chapters.length} 章`,
      chapters,
      totalWordCount,
    };
  }

  private parseEpub(filePath: string): ParsedLocalBook {
    const baseName = path.basename(filePath, path.extname(filePath));
    const zip = new AdmZip(filePath);
    const entries = new Map<string, Buffer>();
    for (const e of zip.getEntries()) {
      if (!e.isDirectory) {
        entries.set(e.entryName.replace(/\\/g, "/").replace(/^\//, ""), e.getData());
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
        const href = $opf(el).attr("href") ?? "";
        if (id && href) {
          const full = opfDir ? path.posix.normalize(`${opfDir}/${href}`) : href;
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
      $("p, h1, h2, h3, li").each((_, el) => {
        const t = $(el).text().trim();
        if (t) paras.push(t);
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
      description: description || `服务端 EPUB 电子书，共 ${chapters.length} 章`,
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
