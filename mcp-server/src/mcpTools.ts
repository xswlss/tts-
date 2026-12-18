import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import { JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import { CloudStorageManager } from "./cloudStorage.js";
import { importBookFromUrl, pushBookText } from "./downloader.js";

export function createAudiobookMcpServer(
  store: JsonStore,
  scanner: LocalLibraryScanner,
  cloudStorage: CloudStorageManager
): McpServer {
  const server = new McpServer({
    name: "ai-free-audiobook-mcp",
    version: "2.1.0",
  });

  // 1. Primary AI Delivery Tool: Import full novel from URL (dual-mode with optional phone fallback)
  server.tool(
    "import_book_from_url",
    "【核心投喂】通过小说全文下载链接（支持 .txt / .epub / 内含 txt 或 epub 的 .zip）直接下载、解析章节并加入用户书架（手机端自动同步）。默认由服务端立即下载校验；若下载失败，可设 fallbackToClient=true 转交手机端二次尝试，或改用 push_book_text 直接发送正文。",
    {
      url: z.string().url().describe("外部 AI 检索到的小说全文下载直链（http/https）"),
      title: z.string().optional().describe("书名（可选，不填则从文件名或 EPUB 元数据自动提取）"),
      author: z.string().optional().describe("作者名（可选）"),
      description: z.string().optional().describe("书籍简介（可选）"),
      category: z.string().optional().describe("分类名称，如 玄幻、科幻、都市（可选）"),
      coverUrl: z.string().optional().describe("封面图片 URL（可选）"),
      headers: z
        .record(z.string())
        .optional()
        .describe("下载所需的自定义 HTTP 请求头，如 Referer、Cookie（可选）"),
      chapterRegex: z.string().optional().describe("自定义 TXT 分章正则表达式（可选）"),
      aiTags: z.array(z.string()).optional().describe("AI 标签数组，如 ['无女主', '完本']"),
      aiReviewSummary: z.string().optional().describe("AI 简评摘要"),
      aiWarningNotes: z.string().optional().describe("AI 排雷/毒点提示"),
      aiRating: z.number().min(0).max(10).optional().describe("AI 推荐评分 0-10"),
      bookId: z.string().optional().describe("若需覆盖/更新书架上已有书籍，可传入其 bookId"),
      fallbackToClient: z
        .boolean()
        .default(false)
        .describe("若服务端下载失败，是否自动下发下载任务给手机端 App 二次尝试（默认 false，直接返回失败原因供 AI 决策）"),
    },
    async (args) => {
      try {
        const { book, detectedFormat, fileSize, cloudUploaded } = await importBookFromUrl(
          store,
          scanner,
          {
            url: args.url,
            bookId: args.bookId,
            title: args.title,
            author: args.author,
            description: args.description,
            category: args.category,
            coverUrl: args.coverUrl,
            headers: args.headers,
            chapterRegex: args.chapterRegex,
            aiTags: args.aiTags,
            aiReviewSummary: args.aiReviewSummary,
            aiWarningNotes: args.aiWarningNotes,
            aiRating: args.aiRating,
          },
          cloudStorage
        );

        return {
          content: [
            {
              type: "text",
              text: JSON.stringify(
                {
                  ok: true,
                  mode: "server_downloaded",
                  storage: cloudUploaded ? "google_drive" : "local_disk",
                  message: `《${book.title}》已下载完成${cloudUploaded ? "并存入 Google Drive 云端书库" : ""}，已直接加入书架，已授权手机将自动同步。`,
                  bookId: book.id,
                  title: book.title,
                  author: book.author,
                  format: detectedFormat,
                  fileSizeBytes: fileSize,
                  totalChapters: book.totalChapters,
                  totalWordCount: book.totalWordCount,
                },
                null,
                2
              ),
            },
          ],
        };
      } catch (err: any) {
        const reason = err?.message ?? String(err);
        if (args.fallbackToClient) {
          const task = store.createDownloadTask({
            url: args.url,
            headers: args.headers,
            title: args.title,
            author: args.author,
            description: args.description,
            category: args.category,
            coverUrl: args.coverUrl,
            aiTags: args.aiTags,
            aiReviewSummary: args.aiReviewSummary,
            aiWarningNotes: args.aiWarningNotes,
            aiRating: args.aiRating,
            serverError: reason,
          });
          return {
            content: [
              {
                type: "text",
                text: JSON.stringify(
                  {
                    ok: false,
                    mode: "queued_for_client_fallback",
                    serverError: reason,
                    taskId: task.id,
                    message:
                      "服务端下载失败，已自动将下载任务推送给手机端 App 二次尝试。可通过 get_download_tasks 查询执行结果，若手机端也失败请改用 push_book_text 直接发送正文。",
                  },
                  null,
                  2
                ),
              },
            ],
          };
        }

        return {
          isError: true,
          content: [
            {
              type: "text",
              text: JSON.stringify(
                {
                  ok: false,
                  error: reason,
                  suggestions: [
                    "1. 换一个可用的 TXT/EPUB/ZIP 直链重新调用 import_book_from_url",
                    "2. 如果该链接受服务器 IP/地域限制，可设 fallbackToClient=true 或调用 queue_client_download 交给手机端尝试下载",
                    "3. 如果没有可用下载直链，可直接调用 push_book_text 发送小说正文内容（支持分批追加），软件会自动解析章节并加入书架",
                  ],
                },
                null,
                2
              ),
            },
          ],
        };
      }
    }
  );

  // 2. Explicit Client Download Delegation Tool
  server.tool(
    "queue_client_download",
    "直接将小说下载链接下发给手机端 Android App 执行下载、分章并加入书架（适合仅手机本地网络/国内 IP 可访问的下载链接）。",
    {
      url: z.string().url().describe("小说下载直链（TXT / EPUB / ZIP）"),
      title: z.string().optional().describe("书名"),
      author: z.string().optional().describe("作者"),
      description: z.string().optional().describe("简介"),
      category: z.string().optional().describe("分类"),
      coverUrl: z.string().optional().describe("封面 URL"),
      headers: z.record(z.string()).optional().describe("可选请求头"),
      aiTags: z.array(z.string()).optional().describe("AI 标签"),
      aiReviewSummary: z.string().optional().describe("AI 简评"),
      aiWarningNotes: z.string().optional().describe("排雷说明"),
      aiRating: z.number().min(0).max(10).optional().describe("评分 0-10"),
    },
    async (args) => {
      const task = store.createDownloadTask({
        url: args.url,
        headers: args.headers,
        title: args.title,
        author: args.author,
        description: args.description,
        category: args.category,
        coverUrl: args.coverUrl,
        aiTags: args.aiTags,
        aiReviewSummary: args.aiReviewSummary,
        aiWarningNotes: args.aiWarningNotes,
        aiRating: args.aiRating,
      });
      return {
        content: [
          {
            type: "text",
            text: JSON.stringify(
              {
                ok: true,
                taskId: task.id,
                status: task.status,
                message: "已推送下载任务至手机端队列，App 在线时将自动下载、解析章节并加入书架。可调用 get_download_tasks 跟踪状态。",
              },
              null,
              2
            ),
          },
        ],
      };
    }
  );

  // 3. Fallback Direct Text Delivery Tool (Create / Append / Replace, Auto Chapter Parsing)
  server.tool(
    "push_book_text",
    "【正文直传兜底】当下载链接不可用时，AI 直接发送小说正文文本或结构化章节列表，服务端自动按正则解析章节并直接加入用户书架（手机端自动同步）。长篇小说可先 create 创建，再携带返回的 bookId 以 mode='append' 多次分批追加章节。",
    {
      bookId: z.string().optional().describe("已有书籍 ID（新建时留空；追加或替换时传入）"),
      mode: z
        .enum(["create", "append", "replace"])
        .optional()
        .describe("写入模式：create 新建，append 追加到末尾（默认：若传已有 bookId 则为 append），replace 覆盖正文"),
      title: z.string().optional().describe("书名（新建时强烈建议填写）"),
      author: z.string().optional().describe("作者名"),
      description: z.string().optional().describe("简介"),
      category: z.string().optional().describe("分类"),
      coverUrl: z.string().optional().describe("封面 URL"),
      content: z
        .string()
        .optional()
        .describe("原始小说纯文本正文（含“第一章 xxx”等标题时自动切分章节，无标题时按字数自动分节）"),
      chapters: z
        .array(
          z.object({
            title: z.string().describe("章节标题"),
            content: z.string().describe("该章正文内容"),
          })
        )
        .optional()
        .describe("结构化章节数组（与 content 二选一，适合精确控制每一章标题与边界）"),
      chapterRegex: z.string().optional().describe("可选自定义分章正则（仅 content 模式生效）"),
      aiTags: z.array(z.string()).optional().describe("AI 自定义标签"),
      aiReviewSummary: z.string().optional().describe("AI 简评摘要"),
      aiWarningNotes: z.string().optional().describe("AI 排雷说明"),
      aiRating: z.number().min(0).max(10).optional().describe("推荐评分 0-10"),
    },
    async (args) => {
      try {
        const { book, recentChapters, cloudUploaded } = await pushBookText(
          store,
          scanner,
          args,
          cloudStorage
        );
        return {
          content: [
            {
              type: "text",
              text: JSON.stringify(
                {
                  ok: true,
                  storage: cloudUploaded ? "google_drive" : "local_disk",
                  message: `《${book.title}》正文已写入并自动解析章节${cloudUploaded ? "（已备份至 Google Drive）" : ""}，已加入书架等待已授权手机自动同步。`,
                  bookId: book.id,
                  title: book.title,
                  author: book.author,
                  totalChapters: book.totalChapters,
                  totalWordCount: book.totalWordCount,
                  recentChapters,
                },
                null,
                2
              ),
            },
          ],
        };
      } catch (err: any) {
        return {
          isError: true,
          content: [{ type: "text", text: `正文写入失败：${err?.message ?? String(err)}` }],
        };
      }
    }
  );

  // 4. Inspect Client Download Tasks
  server.tool(
    "get_download_tasks",
    "查看下发给手机端 App 的下载任务状态（pending / downloading / completed / failed），若手机端也下载失败，AI 可改用 push_book_text 兜底。",
    {
      status: z
        .enum(["all", "pending", "downloading", "completed", "failed"])
        .default("all")
        .describe("按任务状态筛选"),
    },
    async ({ status }) => ({
      content: [{ type: "text", text: JSON.stringify(store.getAllDownloadTasks(status), null, 2) }],
    })
  );

  // 5. List Bookshelf
  server.tool(
    "list_bookshelf",
    "列出当前用户书架中的所有书籍（含 bookId、阅读进度、章节数、字数、来源类型、AI 标签与排雷简评）",
    {
      keyword: z.string().optional().describe("按书名、作者、分类或 AI 标签过滤"),
      minWords: z.number().optional().describe("最低字数过滤"),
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
          b.category.toLowerCase().includes(q) ||
          b.aiTags.some((t) => t.toLowerCase().includes(q))
        );
      });
      return {
        content: [{ type: "text", text: JSON.stringify(books, null, 2) }],
      };
    }
  );

  // 6. Get Book Chapters (with pagination for long novels)
  server.tool(
    "get_book_chapters",
    "获取书架中指定书籍的章节目录列表（支持分页避免长篇小说目录撑爆上下文）",
    {
      bookId: z.string().describe("书籍 ID"),
      offset: z.number().int().min(0).default(0).describe("起始章节偏移（从 0 开始）"),
      limit: z.number().int().min(1).max(500).default(100).describe("每次最多返回章节数，默认 100"),
    },
    async ({ bookId, offset, limit }) => {
      const book = store.getBook(bookId);
      if (!book) {
        return { content: [{ type: "text", text: `书籍 ${bookId} 不存在` }], isError: true };
      }
      await cloudStorage.ensureBookLocal(book, store);
      const all = scanner.getLocalChapters(book);
      const slice = all.slice(offset, offset + limit);
      return {
        content: [
          {
            type: "text",
            text: JSON.stringify(
              {
                bookId,
                title: book.title,
                totalChapters: all.length,
                offset,
                returned: slice.length,
                chapters: slice,
              },
              null,
              2
            ),
          },
        ],
      };
    }
  );

  // 7. Read Chapter Content
  server.tool(
    "read_chapter_content",
    "读取指定书籍某一章的正文文本，供 AI 审读、续写校验、剧情总结或毒点排雷",
    {
      bookId: z.string().describe("书籍 ID"),
      chapterIndex: z.number().int().min(0).describe("章节序号（从 0 开始）"),
    },
    async ({ bookId, chapterIndex }) => {
      const book = store.getBook(bookId);
      if (!book) {
        return { content: [{ type: "text", text: `书籍 ${bookId} 不存在` }], isError: true };
      }
      await cloudStorage.ensureBookLocal(book, store);
      const ch = scanner.getLocalChapterContent(book, chapterIndex);
      if (!ch) {
        return { content: [{ type: "text", text: `第 ${chapterIndex} 章不存在或正文尚未保存在服务端` }], isError: true };
      }
      return {
        content: [{ type: "text", text: `# ${ch.title}\n\n${ch.content}` }],
      };
    }
  );

  // 8. High-Permission Metadata & AI Review Update
  server.tool(
    "update_book_metadata",
    "【高权限书架管理】修改书籍的书名、作者、简介、分类、封面 URL，以及 AI 自定义标签、排雷简评、毒点说明与推荐评分。",
    {
      bookId: z.string().describe("书籍 ID"),
      title: z.string().optional().describe("新书名"),
      author: z.string().optional().describe("新作者名"),
      description: z.string().optional().describe("新简介"),
      category: z.string().optional().describe("新分类"),
      coverUrl: z.string().optional().describe("新封面图片 URL（传空字符串清除封面）"),
      aiTags: z.array(z.string()).optional().describe("AI 标签数组"),
      aiReviewSummary: z.string().optional().describe("AI 简评摘要"),
      aiWarningNotes: z.string().optional().describe("AI 排雷/毒点说明"),
      aiRating: z.number().min(0).max(10).optional().describe("AI 评分 0-10"),
    },
    async ({ bookId, coverUrl, ...patch }) => {
      const updated = store.updateBookMetadata(bookId, {
        ...patch,
        ...(coverUrl !== undefined ? { coverUrl: coverUrl.trim() || null } : {}),
      });
      if (!updated) {
        return { content: [{ type: "text", text: `书籍 ${bookId} 不存在` }], isError: true };
      }
      return {
        content: [{ type: "text", text: JSON.stringify({ ok: true, book: updated }, null, 2) }],
      };
    }
  );

  // 9. Backward-compatible AI Review Tool Alias
  server.tool(
    "save_ai_book_review",
    "向指定书籍写回 AI 自定义标签、推荐评分、排雷简评与毒点提示",
    {
      bookId: z.string().describe("书籍 ID"),
      aiTags: z.array(z.string()).describe("自定义标签数组"),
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
            text: JSON.stringify(
              { ok: true, bookId: updated.id, title: updated.title, aiTags, aiRating },
              null,
              2
            ),
          },
        ],
      };
    }
  );

  // 10. High-Permission Delete Book (with tombstone sync to Android App)
  server.tool(
    "delete_book",
    "【高权限书架管理】直接从书架删除指定书籍（并同步从手机端书架移除），可选是否同时删除服务端磁盘文件。",
    {
      bookId: z.string().describe("要删除的书籍 ID"),
      deleteFile: z.boolean().default(true).describe("是否同时删除服务端保存的小说文件（默认 true）"),
    },
    async ({ bookId, deleteFile }) => {
      const existing = store.getBook(bookId);
      if (!existing) {
        return { content: [{ type: "text", text: `书籍 ${bookId} 不存在` }], isError: true };
      }
      if (existing.localFilePath) {
        scanner.invalidateCache(existing.localFilePath);
      }
      if (existing.chaptersJsonPath) {
        scanner.invalidateCache(existing.chaptersJsonPath);
      }
      if (deleteFile) {
        await cloudStorage.deleteCloudFiles(existing);
      }
      store.deleteBook(bookId, { deleteLocalFiles: deleteFile, emitReason: "book_deleted" });
      return {
        content: [
          {
            type: "text",
            text: JSON.stringify(
              {
                ok: true,
                deletedBookId: bookId,
                title: existing.title,
                message: `《${existing.title}》已从书架移除，手机端下次自动同步时将同步删除。`,
              },
              null,
              2
            ),
          },
        ],
      };
    }
  );

  // 11. Sync Reading Progress
  server.tool(
    "sync_reading_progress",
    "更新某本书的阅读/听书断点进度，供手机端自动同步恢复",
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
      return {
        content: [{ type: "text", text: JSON.stringify({ ok: true, book: updated }, null, 2) }],
      };
    }
  );

  // 12. Scan Local Library
  server.tool(
    "scan_local_library",
    "重新扫描服务端 BOOKS_DIR 下手动上传的 TXT / EPUB 目录并清理已删除文件的残留索引",
    {},
    async () => {
      const books = scanner.scanDirectory(store);
      return {
        content: [
          {
            type: "text",
            text: JSON.stringify({ ok: true, booksCount: books.length }, null, 2),
          },
        ],
      };
    }
  );

  return server;
}
