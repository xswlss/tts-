import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import { JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import {
  fetchSourceChapterContent,
  fetchSourceChapters,
  searchBookSource,
} from "./sourceEngine.js";

export function createAudiobookMcpServer(
  store: JsonStore,
  scanner: LocalLibraryScanner
): McpServer {
  const server = new McpServer({
    name: "ai-free-audiobook-mcp",
    version: "1.0.0",
  });

  server.tool(
    "list_bookshelf",
    "列出当前已同步书架和服务端本地书库中的所有书籍（含阅读进度、字数、AI 标签与排雷简评）",
    {
      keyword: z.string().optional().describe("按书名、作者或 AI 标签过滤"),
      minWords: z.number().optional().describe("最低字数过滤，如 300000 或 1000000"),
    },
    async ({ keyword, minWords }) => {
      const q = (keyword ?? "").trim().toLowerCase();
      const minW = minWords ?? 0;
      const books = store.getAllBooks().filter((b) => {
        if (b.totalWordCount < minW) return false;
        if (!q) return true;
        return (
          b.title.toLowerCase().includes(q) ||
          b.author.toLowerCase().includes(q) ||
          b.aiTags.some((t) => t.toLowerCase().includes(q))
        );
      });
      return {
        content: [{ type: "text", text: JSON.stringify(books, null, 2) }],
      };
    }
  );

  server.tool(
    "search_books",
    "在服务端本地书库及所有已启用的在线 CSS 书源中全源检索小说",
    {
      query: z.string().min(1).describe("搜索关键词（书名或作者）"),
      minWords: z.number().optional().describe("最低字数门槛"),
    },
    async ({ query, minWords }) => {
      const minW = minWords ?? 0;
      const qLower = query.toLowerCase();
      const localMatches = store
        .getAllBooks()
        .filter(
          (b) =>
            b.totalWordCount >= minW &&
            (b.title.toLowerCase().includes(qLower) || b.author.toLowerCase().includes(qLower))
        );

      const onlineResults = (
        await Promise.all(store.getEnabledSources().map((src) => searchBookSource(src, query)))
      )
        .flat()
        .filter((item) => item.wordCount >= minW);

      return {
        content: [
          {
            type: "text",
            text: JSON.stringify(
              { localMatches, onlineResults, total: localMatches.length + onlineResults.length },
              null,
              2
            ),
          },
        ],
      };
    }
  );

  server.tool(
    "get_book_chapters",
    "获取指定书籍的章节目录列表",
    {
      bookId: z.string().describe("书籍 ID"),
      sourceId: z.string().optional().describe("在线书源 ID（若为在线书）"),
      bookUrl: z.string().optional().describe("在线书籍目录页 URL"),
    },
    async ({ bookId, sourceId, bookUrl }) => {
      const book = store.getBook(bookId);
      if (book?.localFilePath) {
        const chapters = scanner.getLocalChapters(book);
        return { content: [{ type: "text", text: JSON.stringify(chapters, null, 2) }] };
      }
      const src = store.getSource(sourceId ?? book?.sourceId ?? "");
      const url = bookUrl ?? book?.remoteBookUrl ?? "";
      if (!src || !url) {
        return {
          content: [{ type: "text", text: `无法获取书籍 ${bookId} 的目录：未找到本地文件或有效书源 URL` }],
          isError: true,
        };
      }
      const chapters = await fetchSourceChapters(src, url);
      return { content: [{ type: "text", text: JSON.stringify(chapters, null, 2) }] };
    }
  );

  server.tool(
    "read_chapter_content",
    "读取指定书籍某一章的正文文本，供 AI 进行剧情总结、质量评估与毒点排雷分析",
    {
      bookId: z.string().describe("书籍 ID"),
      chapterIndex: z.number().int().min(0).describe("章节序号（从 0 开始）"),
      sourceId: z.string().optional().describe("在线书源 ID"),
      chapterUrl: z.string().optional().describe("在线章节 URL"),
    },
    async ({ bookId, chapterIndex, sourceId, chapterUrl }) => {
      const book = store.getBook(bookId);
      if (book?.localFilePath) {
        const ch = scanner.getLocalChapterContent(book, chapterIndex);
        if (!ch) {
          return { content: [{ type: "text", text: "章节不存在" }], isError: true };
        }
        return { content: [{ type: "text", text: `# ${ch.title}\n\n${ch.content}` }] };
      }
      const src = store.getSource(sourceId ?? book?.sourceId ?? "");
      if (!src || !chapterUrl) {
        return { content: [{ type: "text", text: "缺少在线书源或章节 URL" }], isError: true };
      }
      const ch = await fetchSourceChapterContent(src, chapterUrl, chapterIndex);
      return { content: [{ type: "text", text: `# ${ch.title}\n\n${ch.content}` }] };
    }
  );

  server.tool(
    "save_ai_book_review",
    "向指定书籍写回外部 AI 生成的自定义标签、推荐评分、排雷简评与毒点提示，Android 端同步后将展示在书籍详情卡片中",
    {
      bookId: z.string().describe("书籍 ID"),
      aiTags: z.array(z.string()).describe("自定义标签数组，如 ['无女主', '克苏鲁', '慢热神作']"),
      aiReviewSummary: z.string().describe("简评摘要"),
      aiWarningNotes: z.string().default("").describe("排雷 / 毒点说明"),
      aiRating: z.number().min(0).max(10).default(8.5).describe("推荐评分 0-10"),
    },
    async ({ bookId, aiTags, aiReviewSummary, aiWarningNotes, aiRating }) => {
      const updated = store.updateAiReview(bookId, {
        aiTags,
        aiReviewSummary,
        aiWarningNotes,
        aiRating,
      });
      if (!updated) {
        return { content: [{ type: "text", text: `书籍 ${bookId} 不存在` }], isError: true };
      }
      return {
        content: [
          {
            type: "text",
            text: JSON.stringify({ ok: true, bookId: updated.id, title: updated.title, aiTags, aiRating }, null, 2),
          },
        ],
      };
    }
  );

  server.tool(
    "sync_reading_progress",
    "更新某本书的阅读/听书断点进度，供 Android 客户端下次同步时恢复",
    {
      bookId: z.string(),
      chapterIndex: z.number().int().min(0),
      paragraphIndex: z.number().int().min(0).default(0),
    },
    async ({ bookId, chapterIndex, paragraphIndex }) => {
      const updated = store.updateProgress(bookId, chapterIndex, paragraphIndex, 0, Date.now());
      if (!updated) {
        return { content: [{ type: "text", text: `书籍 ${bookId} 不存在` }], isError: true };
      }
      return { content: [{ type: "text", text: JSON.stringify({ ok: true, book: updated }, null, 2) }] };
    }
  );

  server.tool(
    "list_book_sources",
    "列出当前服务端保存的所有在线 CSS 书源规则",
    {},
    async () => ({
      content: [{ type: "text", text: JSON.stringify(store.getAllSources(), null, 2) }],
    })
  );

  server.tool(
    "upsert_book_source",
    "新增或更新一个通用 CSS 选择器书源（也支持 Legado 基础 JSON 字段）",
    {
      sourceJson: z.string().describe("单个书源对象或书源数组的 JSON 字符串"),
    },
    async ({ sourceJson }) => {
      const parsed = JSON.parse(sourceJson);
      const imported = store.importSourcesJson(parsed);
      return {
        content: [{ type: "text", text: JSON.stringify({ ok: true, importedCount: imported.length }, null, 2) }],
      };
    }
  );

  server.tool(
    "scan_local_library",
    "重新扫描服务端本地 TXT / EPUB 目录并更新书库索引",
    {},
    async () => {
      const books = scanner.scanDirectory(store);
      return {
        content: [{ type: "text", text: JSON.stringify({ ok: true, localBooksCount: books.length }, null, 2) }],
      };
    }
  );

  return server;
}
