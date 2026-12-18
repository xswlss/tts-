import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { BookRecord, BookSourceRecord, PersistedStoreData } from "./types.js";

export class JsonStore {
  private readonly storePath: string;
  private data: PersistedStoreData;

  constructor(dataDir: string) {
    fs.mkdirSync(dataDir, { recursive: true });
    this.storePath = path.join(dataDir, "store.json");
    this.data = this.load();
  }

  private load(): PersistedStoreData {
    if (!fs.existsSync(this.storePath)) {
      return { books: {}, sources: {} };
    }
    try {
      const raw = fs.readFileSync(this.storePath, "utf-8");
      const parsed = JSON.parse(raw) as Partial<PersistedStoreData>;
      return {
        books: parsed.books ?? {},
        sources: parsed.sources ?? {},
      };
    } catch {
      return { books: {}, sources: {} };
    }
  }

  save(): void {
    const tmp = `${this.storePath}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(this.data, null, 2), "utf-8");
    fs.renameSync(tmp, this.storePath);
  }

  getAllBooks(): BookRecord[] {
    return Object.values(this.data.books).sort((a, b) => b.lastReadTime - a.lastReadTime);
  }

  getBook(id: string): BookRecord | undefined {
    return this.data.books[id];
  }

  upsertBook(book: BookRecord): BookRecord {
    const existing = this.data.books[book.id];
    if (!existing) {
      this.data.books[book.id] = book;
    } else {
      const useIncomingProgress = book.lastReadTime >= existing.lastReadTime;
      const useIncomingAi =
        book.aiUpdatedAt >= existing.aiUpdatedAt &&
        (book.aiTags.length > 0 || book.aiReviewSummary.length > 0 || book.aiWarningNotes.length > 0);
      this.data.books[book.id] = {
        ...existing,
        ...book,
        localFilePath: book.localFilePath ?? existing.localFilePath,
        currentChapterIndex: useIncomingProgress ? book.currentChapterIndex : existing.currentChapterIndex,
        currentParagraphIndex: useIncomingProgress ? book.currentParagraphIndex : existing.currentParagraphIndex,
        scrollOffset: useIncomingProgress ? book.scrollOffset : existing.scrollOffset,
        lastReadTime: Math.max(book.lastReadTime, existing.lastReadTime),
        aiTags: useIncomingAi ? book.aiTags : existing.aiTags,
        aiReviewSummary: useIncomingAi ? book.aiReviewSummary : existing.aiReviewSummary,
        aiWarningNotes: useIncomingAi ? book.aiWarningNotes : existing.aiWarningNotes,
        aiRating: useIncomingAi && book.aiRating > 0 ? book.aiRating : existing.aiRating,
        aiUpdatedAt: Math.max(book.aiUpdatedAt, existing.aiUpdatedAt),
      };
    }
    this.save();
    return this.data.books[book.id];
  }

  updateProgress(bookId: string, chapterIndex: number, paragraphIndex: number, scrollOffset: number, lastReadTime: number): BookRecord | undefined {
    const book = this.data.books[bookId];
    if (!book) return undefined;
    book.currentChapterIndex = chapterIndex;
    book.currentParagraphIndex = paragraphIndex;
    book.scrollOffset = scrollOffset;
    book.lastReadTime = Math.max(lastReadTime, book.lastReadTime);
    this.save();
    return book;
  }

  updateAiReview(
    bookId: string,
    payload: { aiTags: string[]; aiReviewSummary: string; aiWarningNotes: string; aiRating: number }
  ): BookRecord | undefined {
    const book = this.data.books[bookId];
    if (!book) return undefined;
    book.aiTags = payload.aiTags;
    book.aiReviewSummary = payload.aiReviewSummary;
    book.aiWarningNotes = payload.aiWarningNotes;
    book.aiRating = payload.aiRating;
    book.aiUpdatedAt = Date.now();
    this.save();
    return book;
  }

  getAllSources(): BookSourceRecord[] {
    return Object.values(this.data.sources).sort((a, b) => b.weight - a.weight || b.updatedAt - a.updatedAt);
  }

  getEnabledSources(): BookSourceRecord[] {
    return this.getAllSources().filter((s) => s.enabled);
  }

  getSource(id: string): BookSourceRecord | undefined {
    return this.data.sources[id];
  }

  upsertSource(source: BookSourceRecord): BookSourceRecord {
    this.data.sources[source.id] = {
      ...source,
      updatedAt: source.updatedAt || Date.now(),
    };
    this.save();
    return this.data.sources[source.id];
  }

  deleteSource(id: string): boolean {
    if (!this.data.sources[id]) return false;
    delete this.data.sources[id];
    this.save();
    return true;
  }

  importSourcesJson(raw: unknown): BookSourceRecord[] {
    const arr = Array.isArray(raw) ? raw : [raw];
    const imported: BookSourceRecord[] = [];
    for (const item of arr) {
      if (!item || typeof item !== "object") continue;
      const obj = item as Record<string, any>;
      const name = String(obj.name ?? obj.bookSourceName ?? "").trim();
      const baseUrl = String(obj.baseUrl ?? obj.bookSourceUrl ?? "").trim();
      if (!name || !baseUrl) continue;

      const ruleSearch = (obj.ruleSearch ?? {}) as Record<string, any>;
      const ruleToc = (obj.ruleToc ?? {}) as Record<string, any>;
      const ruleContent = (obj.ruleContent ?? {}) as Record<string, any>;

      const id =
        String(obj.id ?? "").trim() ||
        `src_${crypto.createHash("md5").update(`${name}|${baseUrl}`).digest("hex").slice(0, 10)}`;

      const normalized: BookSourceRecord = {
        id,
        name,
        groupName: String(obj.groupName ?? obj.bookSourceGroup ?? "默认分组").trim(),
        baseUrl,
        enabled: obj.enabled !== false,
        searchUrl: String(obj.searchUrl ?? "").trim(),
        searchListRule: String(obj.searchListRule ?? ruleSearch.bookList ?? "").trim(),
        searchTitleRule: String(obj.searchTitleRule ?? ruleSearch.name ?? "").trim(),
        searchAuthorRule: String(obj.searchAuthorRule ?? ruleSearch.author ?? "").trim(),
        searchBookUrlRule: String(obj.searchBookUrlRule ?? ruleSearch.bookUrl ?? "").trim(),
        searchCoverRule: String(obj.searchCoverRule ?? ruleSearch.coverUrl ?? "").trim(),
        searchIntroRule: String(obj.searchIntroRule ?? ruleSearch.intro ?? "").trim(),
        searchWordCountRule: String(obj.searchWordCountRule ?? ruleSearch.wordCount ?? "").trim(),
        tocListRule: String(obj.tocListRule ?? ruleToc.chapterList ?? "").trim(),
        tocTitleRule: String(obj.tocTitleRule ?? ruleToc.chapterName ?? "").trim(),
        tocUrlRule: String(obj.tocUrlRule ?? ruleToc.chapterUrl ?? "").trim(),
        contentRule: String(obj.contentRule ?? ruleContent.content ?? "").trim(),
        headersJson:
          typeof obj.headersJson === "string"
            ? obj.headersJson
            : typeof obj.header === "string"
              ? obj.header
              : "{}",
        weight: Number(obj.weight ?? 0) || 0,
        updatedAt: Date.now(),
      };
      this.data.sources[id] = normalized;
      imported.push(normalized);
    }
    if (imported.length > 0) this.save();
    return imported;
  }
}
