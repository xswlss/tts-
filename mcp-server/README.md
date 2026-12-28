# AI 自由听书 — AI 驱动型 MCP 服务端 (`mcp-server` v2.0)

基于 **Node.js + TypeScript + Express + Streamable HTTP MCP** 构建。提供公开图书目录检索、按标签发现和书架管理。已有授权文本可通过以下方式导入并同步：

1. **外部 AI 投喂下载链接 (`import_book_from_url`)**：支持 `.txt` / `.epub` 以及内含 TXT/EPUB 的 `.zip` 压缩包，默认由服务端立即下载、校验（防 HTML 错误页与 SSRF）、自动分章并直接加入书架；若服务端下载失败，可选择 `fallbackToClient: true` 或 `queue_client_download` 转交手机端二次尝试下载。
2. **正文直传兜底 (`push_book_text`)**：若下载链接不可用，AI 可直接发送原始全文（自动按章节正则切分）或结构化章节数组，并支持长篇分批追加（`mode: "append"`）。
3. **手机端自动实时同步 (`GET /api/events` SSE + `/api/sync`)**：AI 新增、追加或删除书架书籍后，Android App 在前台自动实时同步、支持整本离线批量缓存，并自动执行下发给手机端的回退下载任务。

## 快速启动

```bash
cd mcp-server
npm install
cp .env.example .env
# 编辑 .env 设置 MCP_AUTH_TOKEN、BOOKS_DIR、DATA_DIR
npm run build
npm run start
```

## 已注册高权限 MCP 工具清单

- `import_book_from_url`：通过全文下载直链（TXT/EPUB/ZIP）下载、解析章节并直接加入书架（失败可选 `fallbackToClient: true` 转交手机端）
- `queue_client_download`：直接把下载链接下发给手机端 Android App 下载入架
- `push_book_text`：链接不可用时的正文直传兜底接口（支持原始文本自动分章或结构化章节，支持 `create`/`append`/`replace`）
- `get_download_tasks`：查询手机端回退下载任务状态（pending / downloading / completed / failed）
- `list_bookshelf`：列出书架中的所有书籍（含进度、字数、AI 标签与简评）
- `get_book_chapters`：分页获取指定书籍的章节目录
- `read_chapter_content`：读取指定章节正文
- `update_book_metadata` / `save_ai_book_review`：修改书名/作者/分类/封面与 AI 标签/排雷简评/评分
- `delete_book`：从书架直接删除书籍（同步删除手机端）
- `sync_reading_progress`：同步阅读与听书进度
- `scan_local_library`：重扫 `BOOKS_DIR` 中手动上传的 TXT / EPUB 并清理已删除残留


## 公开图书目录检索

- `search_books_by_title_author`：传 `title`、`author` 中任意一项或两项，例如 `{"title":"Emma","author":"Jane Austen","limit":10}`。查询 Open Library 与 Project Gutenberg（Gutendex），精确匹配优先。按书名和已知作者归并作品卡片，但各目录记录、电子书版本与语言仍单独保留在 `books[].sources` 中，不推断不同记录属于同一版本。
- `discover_books_by_tags`：沿用现有题材/分类检索，与书名及作者检索分开。
- 新工具仅返回书目元数据与目录页链接，不下载正文、不写入书架。两路独立超时，`sourceDiagnostics` 区分命中、空结果、错误和超时；有一路正常响应，仍会返回另一路可用的结果。Android 导入的自定义书源留在本机，不会上传至 MCP 服务端。
- 本地验证：`npm test`。测试使用模拟目录响应，不访问外部书源。

## Persistent catalogue research

See [the research protocol and integration guide](RESEARCH.md) for the device-authenticated research endpoints, opt-in MCP tools, and Android polling contract.
