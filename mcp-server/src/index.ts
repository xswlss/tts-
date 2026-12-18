import path from "node:path";
import express, { Request, Response, NextFunction } from "express";
import cors from "cors";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import { createAudiobookMcpServer } from "./mcpTools.js";
import {
  fetchSourceChapterContent,
  fetchSourceChapters,
  searchBookSource,
} from "./sourceEngine.js";
import { BookRecord, BookSourceRecord, DiscoverBookItem } from "./types.js";

const PORT = Number(process.env.PORT ?? 3456);
const AUTH_TOKEN = (process.env.MCP_AUTH_TOKEN ?? "").trim();
const BOOKS_DIR = path.resolve(process.env.BOOKS_DIR ?? "./books");
const DATA_DIR = path.resolve(process.env.DATA_DIR ?? "./data");
const CHAPTER_REGEX = process.env.TXT_CHAPTER_REGEX;

const store = new JsonStore(DATA_DIR);
const scanner = new LocalLibraryScanner(BOOKS_DIR, CHAPTER_REGEX);
scanner.scanDirectory(store);

const app = express();
app.use(cors());
app.use(express.json({ limit: "20mb" }));

// Bearer Token Authentication Middleware
function authMiddleware(req: Request, res: Response, next: NextFunction): void {
  if (!AUTH_TOKEN) {
    next();
    return;
  }
  const authHeader = req.headers.authorization ?? "";
  const token = authHeader.startsWith("Bearer ") ? authHeader.slice(7).trim() : "";
  if (token !== AUTH_TOKEN) {
    res.status(401).json({ ok: false, error: "Unauthorized: invalid Bearer token" });
    return;
  }
  next();
}

app.use(authMiddleware);

// ==================== Streamable HTTP MCP Endpoint ====================
app.post("/mcp", async (req: Request, res: Response) => {
  try {
    const server = createAudiobookMcpServer(store, scanner);
    const transport = new StreamableHTTPServerTransport({
      sessionIdGenerator: undefined, // Stateless Streamable HTTP for reliable mobile & Cursor/Claude connections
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
});

app.get("/mcp", (_req: Request, res: Response) => {
  res.status(200).json({
    ok: true,
    protocol: "MCP Streamable HTTP",
    endpoint: "/mcp",
    hint: "Send JSON-RPC POST requests to /mcp with Authorization: Bearer <TOKEN>",
  });
});

// ==================== Android Client REST Sync & Book Source API ====================
app.get("/api/health", (_req: Request, res: Response) => {
  const localBooks = store.getAllBooks().filter((b) => b.sourceType === "REMOTE_LOCAL");
  res.json({
    ok: true,
    serverName: "ai-free-audiobook-mcp-server",
    version: "1.0.0",
    localBooksCount: localBooks.length,
    sourcesCount: store.getAllSources().length,
    mcpEndpoint: "/mcp",
  });
});

app.post("/api/scan", (_req: Request, res: Response) => {
  const scanned = scanner.scanDirectory(store);
  res.json({
    ok: true,
    localBooksCount: scanned.length,
  });
});

app.post("/api/sync", (req: Request, res: Response) => {
  const incomingBooks = (req.body?.books ?? []) as BookRecord[];
  const incomingSources = (req.body?.sources ?? []) as BookSourceRecord[];

  for (const book of incomingBooks) {
    if (book?.id && book?.title) {
      store.upsertBook(book);
    }
  }
  for (const src of incomingSources) {
    if (src?.id && src?.name && src?.baseUrl) {
      store.upsertSource(src);
    }
  }

  const mergedBooks = store.getAllBooks();
  const mergedSources = store.getAllSources();
  res.json({
    ok: true,
    syncedBooks: mergedBooks.length,
    syncedSources: mergedSources.length,
    books: mergedBooks,
    sources: mergedSources,
  });
});

app.get("/api/discover", (req: Request, res: Response) => {
  const minWords = Number(req.query.minWords ?? 0) || 0;
  const tag = String(req.query.tag ?? "").trim().toLowerCase();

  const books: DiscoverBookItem[] = store
    .getAllBooks()
    .filter((b) => {
      if (b.totalWordCount < minWords) return false;
      if (!tag) return true;
      return (
        b.category.toLowerCase().includes(tag) ||
        b.aiTags.some((t) => t.toLowerCase().includes(tag))
      );
    })
    .map((b) => ({
      id: b.id,
      title: b.title,
      author: b.author,
      coverUrl: b.coverUrl,
      description: b.description,
      category: b.category,
      wordCount: b.totalWordCount,
      sourceId: b.sourceId ?? "mcp_local",
      sourceName: b.sourceType === "REMOTE_LOCAL" ? "服务端书库" : "同步书架",
      sourceType: b.sourceType,
      remoteBookUrl: b.remoteBookUrl,
      aiTags: b.aiTags,
      aiReviewSummary: b.aiReviewSummary,
      aiWarningNotes: b.aiWarningNotes,
      aiRating: b.aiRating,
    }));

  res.json({ ok: true, books });
});

app.get("/api/search", async (req: Request, res: Response) => {
  const query = String(req.query.q ?? "").trim();
  const minWords = Number(req.query.minWords ?? 0) || 0;
  const tag = String(req.query.tag ?? "").trim().toLowerCase();
  const qLower = query.toLowerCase();

  const localItems: DiscoverBookItem[] = store
    .getAllBooks()
    .filter(
      (b) =>
        b.totalWordCount >= minWords &&
        (b.title.toLowerCase().includes(qLower) ||
          b.author.toLowerCase().includes(qLower) ||
          b.aiTags.some((t) => t.toLowerCase().includes(qLower))) &&
        (!tag ||
          b.category.toLowerCase().includes(tag) ||
          b.aiTags.some((t) => t.toLowerCase().includes(tag)))
    )
    .map((b) => ({
      id: b.id,
      title: b.title,
      author: b.author,
      coverUrl: b.coverUrl,
      description: b.description,
      category: b.category,
      wordCount: b.totalWordCount,
      sourceId: b.sourceId ?? "mcp_local",
      sourceName: "服务端书库",
      sourceType: b.sourceType,
      remoteBookUrl: b.remoteBookUrl,
      aiTags: b.aiTags,
      aiReviewSummary: b.aiReviewSummary,
      aiWarningNotes: b.aiWarningNotes,
      aiRating: b.aiRating,
    }));

  const enabledSources = store.getEnabledSources();
  const onlineItems = query
    ? (await Promise.all(enabledSources.map((src) => searchBookSource(src, query))))
        .flat()
        .filter(
          (item) =>
            item.wordCount >= minWords &&
            (!tag || item.category.toLowerCase().includes(tag))
        )
    : [];

  res.json({ ok: true, books: [...localItems, ...onlineItems] });
});

app.get("/api/books/:id/chapters", async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const sourceId = String(req.query.sourceId ?? "");
    const bookUrl = String(req.query.bookUrl ?? "");
    const book = store.getBook(bookId);

    if (book?.localFilePath) {
      res.json({ ok: true, chapters: scanner.getLocalChapters(book) });
      return;
    }

    const src = store.getSource(sourceId || book?.sourceId || "");
    const url = bookUrl || book?.remoteBookUrl || "";
    if (!src || !url) {
      res.status(404).json({ ok: false, error: "Book chapters not found" });
      return;
    }
    const chapters = await fetchSourceChapters(src, url);
    res.json({ ok: true, chapters });
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? "Failed to load chapters" });
  }
});

app.get("/api/books/:id/chapter/:index", async (req: Request, res: Response) => {
  try {
    const bookId = decodeURIComponent(String(req.params.id));
    const chapterIndex = Number(req.params.index) || 0;
    const sourceId = String(req.query.sourceId ?? "");
    const chapterUrl = String(req.query.chapterUrl ?? "");
    const book = store.getBook(bookId);

    if (book?.localFilePath) {
      const ch = scanner.getLocalChapterContent(book, chapterIndex);
      if (!ch) {
        res.status(404).json({ ok: false, error: "Chapter not found" });
        return;
      }
      res.json(ch);
      return;
    }

    const src = store.getSource(sourceId || book?.sourceId || "");
    if (!src || !chapterUrl) {
      res.status(404).json({ ok: false, error: "Missing source or chapterUrl" });
      return;
    }
    const ch = await fetchSourceChapterContent(src, chapterUrl, chapterIndex);
    res.json(ch);
  } catch (err: any) {
    res.status(500).json({ ok: false, error: err?.message ?? "Failed to load chapter content" });
  }
});

app.post("/api/books/:id/progress", (req: Request, res: Response) => {
  const bookId = decodeURIComponent(String(req.params.id));
  const chapterIndex = Number(req.body?.chapterIndex ?? 0) || 0;
  const paragraphIndex = Number(req.body?.paragraphIndex ?? 0) || 0;
  const scrollOffset = Number(req.body?.scrollOffset ?? 0) || 0;
  const lastReadTime = Number(req.body?.lastReadTime ?? Date.now()) || Date.now();
  const updated = store.updateProgress(bookId, chapterIndex, paragraphIndex, scrollOffset, lastReadTime);
  res.json({ ok: Boolean(updated) });
});

app.post("/api/books/:id/ai-review", (req: Request, res: Response) => {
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

app.get("/api/sources", (_req: Request, res: Response) => {
  res.json({ ok: true, sources: store.getAllSources() });
});

app.post("/api/sources/import", (req: Request, res: Response) => {
  const imported = store.importSourcesJson(req.body);
  res.json({ ok: true, importedCount: imported.length, sources: imported });
});

app.listen(PORT, "0.0.0.0", () => {
  console.log(`[AI 自由听书 MCP Server] Listening on http://0.0.0.0:${PORT}`);
  console.log(`  - Streamable HTTP MCP Endpoint: http://localhost:${PORT}/mcp`);
  console.log(`  - Local Books Directory: ${BOOKS_DIR}`);
  console.log(`  - Auth Token Protection: ${AUTH_TOKEN ? "ENABLED" : "DISABLED (set MCP_AUTH_TOKEN to secure)"}`);
});
