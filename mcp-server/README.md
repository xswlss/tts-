# AI 自由听书 — MCP 混合书源服务端 (`mcp-server`)

基于 **Node.js + TypeScript + Express + Streamable HTTP MCP** 构建，同时服务于：
1. **Android 端「AI 自由听书」**：提供书架双向同步、阅读进度同步、本地 TXT/EPUB 书库扫描、通用 CSS 在线书源抓取与搜索。
2. **外部 AI 助手（Cursor / Claude Desktop / 订阅制远程 MCP 客户端）**：暴露标准 Streamable HTTP MCP 协议，支持 AI 读章节、写回自定义标签与排雷简评（`save_ai_book_review`）、管理书源。

## 快速启动

```bash
cd mcp-server
npm install
cp .env.example .env
# 编辑 .env 设置 MCP_AUTH_TOKEN，并将本地 TXT/EPUB 小说放入 ./books 目录
npm run build
npm run start
```

开发热重载模式：
```bash
MCP_AUTH_TOKEN=my-secret-token npm run dev
```

## 外部 AI 客户端接入示例 (`mcpServers` JSON)

在 Android 客户端「MCP 互联」页填写地址与 Token 后可直接一键复制：

```json
{
  "mcpServers": {
    "ai-free-audiobook": {
      "url": "http://<你的服务器IP>:3456/mcp",
      "transport": "streamable-http",
      "headers": {
        "Authorization": "Bearer <你的MCP_AUTH_TOKEN>"
      }
    }
  }
}
```

## 已注册 MCP 工具清单

- `list_bookshelf`：列出书架与本地书库书籍（支持关键词与最低字数筛选）
- `search_books`：全源搜索服务端本地书库 + 已启用的 CSS 在线书源
- `get_book_chapters`：获取章节目录
- `read_chapter_content`：读取章节全文供 AI 审读排雷
- `save_ai_book_review`：写回 AI 自定义标签、排雷简评、毒点提示与评分
- `sync_reading_progress`：同步阅读/听书断点
- `list_book_sources` / `upsert_book_source`：查看或导入兼容书源 JSON
- `scan_local_library`：触发重新扫描 `BOOKS_DIR` 下的 TXT / EPUB 文件
