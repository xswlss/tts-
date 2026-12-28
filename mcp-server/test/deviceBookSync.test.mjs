import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import express from "express";
import { AppUpdateManager } from "../dist/appUpdate.js";
import { JsonStore } from "../dist/store.js";

const token = "offline-test-token";
const headers = { authorization: "Bearer " + token, "x-device-id": "approved-device" };
const ip = "127.0.0.1";
const injected = {
  localFilePath: "/unowned/book.txt",
  chaptersJsonPath: "/unowned/book.json",
  cloudFilePath: "unowned/book.txt",
  cloudChaptersJsonPath: "unowned/book.json",
  localCoverPath: "/unowned/cover.jpg",
  cloudCoverPath: "unowned/cover.jpg",
  coverMimeType: "text/plain",
  audioChaptersCount: 300,
  cloudBacked: true,
  extraPrivatePath: "/unowned/private.txt",
};

async function fixture(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "device-books-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const dataDir = path.join(dir, "data");
  const booksDir = path.join(dir, "books");
  fs.mkdirSync(dataDir);
  fs.mkdirSync(booksDir);
  const file = path.join(dataDir, "store.json");
  fs.writeFileSync(file, JSON.stringify({
    revision: 1,
    devices: {
      "approved-device": {
        deviceId: "approved-device",
        status: "approved",
        lastSeenAt: Date.now(),
        lastIp: ip,
        deviceTokenHash: createHash("sha256").update(token).digest("hex"),
      },
    },
  }));
  const seed = new JsonStore(dataDir);
  const owned = {
    localFilePath: path.join(booksDir, "hosted.txt"),
    chaptersJsonPath: path.join(booksDir, "hosted.chapters.json"),
    cloudFilePath: "hosted.txt",
    cloudChaptersJsonPath: "hosted.chapters.json",
    localCoverPath: path.join(booksDir, "cover.jpg"),
    cloudCoverPath: "covers/cover.jpg",
    coverMimeType: "image/jpeg",
  };
  const hostedCover = "/api/books/hosted/cover";
  seed.upsertBook({
    ...owned, id: "hosted", title: "服务端原书", sourceType: "AI_TEXT", coverUrl: hostedCover,
    totalChapters: 2, totalWordCount: 15,
  });
  seed.upsertChapterAudio({ bookId: "hosted", chapterIndex: 0, cloudAudioPath: "audio/hosted/ch0.ogg" });
  const metadataTask = seed.createDownloadTask({ url: "https://example.invalid/metadata", title: "手机导入" });
  const chapterTask = seed.createDownloadTask({ url: "https://example.invalid/chapters", title: "含正文导入" });

  for (const [name, value] of Object.entries({
    DATA_DIR: dataDir, BOOKS_DIR: booksDir, GDRIVE_RCLONE_REMOTE: "",
  })) {
    const previous = process.env[name];
    process.env[name] = value;
    t.after(() => {
      if (previous === undefined) delete process.env[name];
      else process.env[name] = previous;
    });
  }

  // Capture the route registrations. The server, timers and release watcher never start.
  let app;
  t.mock.method(express.application, "listen", function () { app = this; });
  t.mock.method(AppUpdateManager.prototype, "startBackgroundWatcher", () => {});
  t.mock.method(globalThis, "setInterval", () => ({ unref() {} }));
  await import("../dist/index.js");
  assert.ok(app);
  const reopen = () => new JsonStore(dataDir);

  async function post(routePath, body, taskId, requestHeaders = headers) {
    const route = app._router.stack.find(({ route }) => route?.path === routePath && route.methods.post).route;
    const [auth, handler] = route.stack;
    const req = { body, params: { taskId }, headers: requestHeaders, query: {}, socket: { remoteAddress: ip } };
    const result = { statusCode: 200, body: undefined };
    const res = {
      status(code) { result.statusCode = code; return this; },
      json(payload) { result.body = payload; return this; },
    };
    let authorized = false;
    auth.handle(req, res, () => { authorized = true; });
    if (authorized) await handler.handle(req, res);
    return result;
  }

  return { owned, hostedCover, booksDir, reopen, metadataTask, chapterTask, post };
}

test("approved device sync and task callbacks ingest metadata without assigning storage paths", async (t) => {
  const { post, owned, hostedCover, reopen, metadataTask, chapterTask, booksDir } = await fixture(t);
  const sync = "/api/sync";
  const complete = "/api/tasks/:taskId/complete";

  await t.test("both routes preserve approved-device authorization", async () => {
    const body = { books: [{ id: "unauthorized-book", title: "测试" }] };
    assert.equal((await post(sync, body, undefined, {})).statusCode, 403);
    assert.equal((await post(complete, { book: body.books[0] }, metadataTask.id, {
      ...headers, authorization: "Bearer incorrect-token",
    })).statusCode, 403);
    assert.equal(reopen().getBook("unauthorized-book"), undefined);
    assert.equal(reopen().getDownloadTask(metadataTask.id).status, "pending");
  });

  await t.test("sync preserves existing hosted ownership and accepts legacy device metadata", async () => {
    const now = Date.now() + 1000;
    const result = await post(sync, {
      books: [
        { ...injected, id: "hosted", title: "同步标题", coverUrl: "https://example.invalid/client.jpg",
          sourceType: "LOCAL_EPUB", currentChapterIndex: 1, currentParagraphIndex: 4, scrollOffset: 20,
          lastReadTime: now, aiTags: ["科幻"], aiRating: 4, aiUpdatedAt: now },
        { ...injected, id: "mobile", title: "手机藏书", author: "作者", description: "介绍", category: "手机",
          coverUrl: "/api/books/other/cover", sourceId: "legacy-source", sourceType: "LOCAL_EPUB",
          remoteBookUrl: "https://example.invalid/book", totalChapters: 4 },
        { id: "private-cover", title: "设备封面", coverUrl: "/unowned/private.jpg" },
      ],
    });
    assert.equal(result.statusCode, 200);
    const store = reopen();
    const hosted = store.getBook("hosted");
    for (const [key, value] of Object.entries(owned)) assert.equal(hosted[key], value);
    assert.equal(hosted.coverUrl, hostedCover);
    assert.equal(hosted.sourceType, "AI_TEXT");
    assert.equal(hosted.title, "同步标题");
    assert.equal(hosted.currentChapterIndex, 1);
    assert.equal(hosted.currentParagraphIndex, 4);
    assert.equal(hosted.scrollOffset, 20);
    assert.deepEqual(hosted.aiTags, ["科幻"]);
    assert.equal(hosted.aiRating, 4);
    assert.equal(hosted.audioChaptersCount, 1);

    const mobile = store.getBook("mobile");
    for (const key of Object.keys(injected).filter((key) => key !== "audioChaptersCount")) {
      assert.equal(Object.hasOwn(mobile, key), false);
    }
    assert.equal(mobile.audioChaptersCount, 0);
    assert.equal(mobile.coverUrl, "/api/books/other/cover");
    assert.equal(mobile.sourceId, "legacy-source");
    assert.equal(mobile.sourceType, "LOCAL_EPUB");
    assert.equal(mobile.remoteBookUrl, "https://example.invalid/book");
    assert.equal(mobile.totalChapters, 4);
    assert.equal(store.getBook("private-cover").coverUrl, null);
  });

  await t.test("metadata-only completion strips storage fields while preserving public covers and tags", async () => {
    const result = await post(complete, {
      book: { ...injected, id: "mobile-task", title: "手机导入", coverUrl: "https://example.invalid/cover.jpg",
        currentChapterIndex: 2, aiTags: ["历史"], aiUpdatedAt: Date.now() },
    }, metadataTask.id);
    assert.equal(result.statusCode, 200);
    assert.equal(result.body.bookId, "mobile-task");
    const book = reopen().getBook("mobile-task");
    assert.equal(book.localFilePath, undefined);
    assert.equal(book.cloudFilePath, undefined);
    assert.equal(book.chaptersJsonPath, undefined);
    assert.equal(book.localCoverPath, undefined);
    assert.equal(book.currentChapterIndex, 2);
    assert.equal(book.coverUrl, "https://example.invalid/cover.jpg");
    assert.deepEqual(book.aiTags, ["历史"]);
    assert.equal(reopen().getDownloadTask(metadataTask.id).status, "completed");
  });

  await t.test("chapter completion still creates server-managed TXT and JSON through the internal writer", async () => {
    const id = "ai_client_" + chapterTask.id.slice("task_".length);
    const result = await post(complete, {
      book: { ...injected, id, title: "正文导入" },
      chapters: [{ title: "第一章", content: "设备完成下载后的合法正文。" }],
    }, chapterTask.id);
    assert.equal(result.statusCode, 200);
    assert.equal(result.body.bookId, id);
    const book = reopen().getBook(id);
    assert.equal(book.localFilePath, path.join(booksDir, "ai-texts", id + ".txt"));
    assert.equal(book.chaptersJsonPath, path.join(booksDir, "ai-texts", id + ".chapters.json"));
    assert.equal(book.cloudFilePath, undefined);
    assert.equal(book.localCoverPath, undefined);
    assert.match(fs.readFileSync(book.localFilePath, "utf8"), /设备完成下载后的合法正文/);
    assert.equal(reopen().getDownloadTask(chapterTask.id).status, "completed");
  });
});
