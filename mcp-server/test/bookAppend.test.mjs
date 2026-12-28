import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { CloudStorageManager } from "../dist/cloudStorage.js";
import { pushBookText } from "../dist/downloader.js";
import { LocalLibraryScanner } from "../dist/scanner.js";
import { JsonStore } from "../dist/store.js";

const bookId = "sample";
const first = { title: "第一章", content: "原书正文" };
const second = { title: "第二章", content: "新章正文" };

function fixture(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "book-append-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const books = path.join(dir, "books");
  const store = new JsonStore(dir);
  const scanner = new LocalLibraryScanner(books);
  const cloud = new CloudStorageManager(books, "fake:test");
  const push = (payload, manager) => pushBookText(store, scanner, { bookId, ...payload }, manager);
  const create = async () => (await push({ chapters: [first] })).book;
  return { dir, books, store, scanner, cloud, push, create };
}

test("unconfigured and rejected Drive checks leave cache recovery retryable and coalesced", async (t) => {
  const { books, store, cloud } = fixture(t);
  const book = { id: bookId, cloudFilePath: "sample.txt" };
  const configure = t.mock.method(cloud, "isConfigured", async () => false);
  const copy = t.mock.method(cloud, "rcloneCopyTo", async (src, dest) => {
    assert.equal(src, "fake:test/sample.txt");
    fs.writeFileSync(dest, first.content);
  });
  assert.deepEqual(await Promise.all([
    cloud.ensureBookLocal(book, store), cloud.ensureBookLocal(book, store),
  ]), [false, false]);
  assert.equal(configure.mock.callCount(), 1);
  configure.mock.mockImplementation(async () => { throw new Error("mock configuration failure"); });
  assert.equal(await cloud.ensureBookLocal(book, store), false);
  configure.mock.mockImplementation(async () => true);
  assert.deepEqual(await Promise.all([
    cloud.ensureBookLocal(book, store), cloud.ensureBookLocal(book, store),
  ]), [true, true]);
  assert.equal(configure.mock.callCount(), 3);
  assert.equal(copy.mock.callCount(), 1);
  assert.equal(book.localFilePath, path.join(books, "sample.txt"));
  assert.equal(fs.readFileSync(book.localFilePath, "utf8"), first.content);
});

test("a partial Drive copy stays out of the local cache and can be retried", async (t) => {
  const { books, cloud, store } = fixture(t);
  const book = { id: bookId, cloudFilePath: "sample.txt" };
  t.mock.method(cloud, "isConfigured", async () => true);
  const copy = t.mock.method(cloud, "rcloneCopyTo", async (_, dest) => {
    fs.writeFileSync(dest, "partial");
    throw new Error("mock transfer failure");
  });
  assert.equal(await cloud.ensureBookLocal(book, store), false);
  assert.deepEqual(fs.readdirSync(books), []);
  assert.equal(book.localFilePath, undefined);
  copy.mock.mockImplementation(async (_, dest) => fs.writeFileSync(dest, first.content));
  assert.equal(await cloud.ensureBookLocal(book, store), true);
  assert.equal(fs.readFileSync(book.localFilePath, "utf8"), first.content);
});

test("append to an evicted book fails safely while Drive is down and succeeds after recovery", async (t) => {
  const { dir, store, scanner, cloud, push, create } = fixture(t);
  const book = await create();
  const txt = fs.readFileSync(book.localFilePath, "utf8");
  const json = fs.readFileSync(book.chaptersJsonPath, "utf8");
  const txtName = "ai-texts/sample.txt";
  const jsonName = "ai-texts/sample.chapters.json";
  store.setBookCloudPaths(bookId, txtName, jsonName);
  store.updateProgress(bookId, 0, 3, 42, Date.now());
  store.upsertChapterAudio({ bookId, chapterIndex: 0, cloudAudioPath: "audio/original.ogg" });
  const bookBefore = { ...store.getBook(bookId) };
  const audioBefore = { ...store.getChapterAudio(bookId, 0) };
  const storeBefore = fs.readFileSync(path.join(dir, "store.json"), "utf8");
  fs.unlinkSync(book.localFilePath);
  fs.unlinkSync(book.chaptersJsonPath);

  const configure = t.mock.method(cloud, "isConfigured", async () => false);
  await assert.rejects(push({ chapters: [second] }, cloud), /无法恢复原书正文/);
  assert.deepEqual(store.getBook(bookId), bookBefore);
  assert.deepEqual(store.getChapterAudio(bookId, 0), audioBefore);
  assert.equal(fs.readFileSync(path.join(dir, "store.json"), "utf8"), storeBefore);
  assert.equal(fs.existsSync(book.localFilePath), false);
  assert.equal(fs.existsSync(book.chaptersJsonPath), false);

  configure.mock.mockImplementation(async () => true);
  const downloads = { ["fake:test/" + txtName]: txt, ["fake:test/" + jsonName]: json };
  t.mock.method(cloud, "rcloneCopyTo", async (src, dest) => {
    assert.ok(Object.hasOwn(downloads, src));
    fs.writeFileSync(dest, downloads[src]);
  });
  t.mock.method(cloud, "uploadBookFiles", async () => ({ uploaded: false }));
  const result = await push({ chapters: [second] }, cloud);
  assert.equal(result.book.totalChapters, 2);
  assert.equal(result.book.currentParagraphIndex, 3);
  assert.equal(result.book.scrollOffset, 42);
  assert.deepEqual(store.getChapterAudio(bookId, 0), audioBefore);
  assert.equal(scanner.getLocalChapterContent(result.book, 0).content, first.content);
  assert.equal(scanner.getLocalChapterContent(result.book, 1).content, second.content);
});

test("a readable TXT backup does not hide missing or corrupt authoritative chapter JSON", async (t) => {
  const { push, create, store } = fixture(t);
  const book = await create();
  const originalTxt = fs.readFileSync(book.localFilePath, "utf8");
  fs.unlinkSync(book.chaptersJsonPath);
  await assert.rejects(push({ content: second.content }), /原书正文缺失/);
  fs.writeFileSync(book.chaptersJsonPath, "corrupt");
  await assert.rejects(push({ chapters: [second] }), /原书正文无法读取/);
  assert.equal(fs.readFileSync(book.localFilePath, "utf8"), originalTxt);
  assert.equal(fs.readFileSync(book.chaptersJsonPath, "utf8"), "corrupt");
  assert.equal(store.getBook(bookId).totalChapters, 1);
});

test("append rejects chapter JSON with fewer chapters than the persisted book", async (t) => {
  const { push, store } = fixture(t);
  const { book } = await push({ chapters: [first, second] });
  const partial = JSON.stringify({ chapters: [first] });
  fs.writeFileSync(book.chaptersJsonPath, partial);
  await assert.rejects(push({ chapters: [{ content: "第三章" }] }), /章节不完整/);
  assert.equal(fs.readFileSync(book.chaptersJsonPath, "utf8"), partial);
  assert.equal(store.getBook(bookId).totalChapters, 2);
});

test("append rolls back the TXT backup when publishing chapter JSON fails", async (t) => {
  const { dir, push, create } = fixture(t);
  const book = await create();
  const txt = fs.readFileSync(book.localFilePath, "utf8");
  const json = fs.readFileSync(book.chaptersJsonPath, "utf8");
  const storeBefore = fs.readFileSync(path.join(dir, "store.json"), "utf8");
  const rename = fs.renameSync;
  t.mock.method(fs, "renameSync", (src, dest) => {
    if (dest === book.chaptersJsonPath) throw new Error("mock publish error");
    rename(src, dest);
  });
  await assert.rejects(push({ chapters: [second] }), /mock publish error/);
  assert.equal(fs.readFileSync(book.localFilePath, "utf8"), txt);
  assert.equal(fs.readFileSync(book.chaptersJsonPath, "utf8"), json);
  assert.equal(fs.readFileSync(path.join(dir, "store.json"), "utf8"), storeBefore);
  assert.deepEqual(fs.readdirSync(path.dirname(book.localFilePath)).sort(), ["sample.chapters.json", "sample.txt"]);
});

test("raw append preserves a legacy UTF-16 TXT book, then supports conversion to structured chapters", async (t) => {
  const { push, scanner } = fixture(t);
  const { book } = await push({ content: first.title + "\n" + first.content });
  fs.writeFileSync(book.localFilePath, Buffer.concat([
    Buffer.from([0xff, 0xfe]), Buffer.from(first.title + "\n" + first.content, "utf16le"),
  ]));
  const raw = await push({ content: second.title + "\n" + second.content });
  assert.equal(raw.book.chaptersJsonPath, undefined);
  assert.equal(raw.book.totalChapters, 2);
  assert.equal(scanner.getLocalChapterContent(raw.book, 0).content, first.content);
  const structured = await push({ chapters: [{ title: "第三章", content: "第三章正文" }] });
  assert.equal(structured.book.totalChapters, 3);
  assert.equal(scanner.getLocalChapterContent(structured.book, 0).content, first.content);
  assert.equal(scanner.getLocalChapterContent(structured.book, 1).content, second.content);
  assert.equal(scanner.getLocalChapterContent(structured.book, 2).content, "第三章正文");
});

test("a blank structured append leaves both original files untouched", async (t) => {
  const { push, create } = fixture(t);
  const book = await create();
  const txt = fs.readFileSync(book.localFilePath, "utf8");
  const json = fs.readFileSync(book.chaptersJsonPath, "utf8");
  await assert.rejects(push({ chapters: [{ title: "空章", content: " \n " }] }), /没有有效正文/);
  assert.equal(fs.readFileSync(book.localFilePath, "utf8"), txt);
  assert.equal(fs.readFileSync(book.chaptersJsonPath, "utf8"), json);
});

test("same-book appends wait for the preceding upload and preserve both changes", async (t) => {
  const { push, create, scanner } = fixture(t);
  await create();
  let finishFirst;
  let firstStarted;
  const started = new Promise((resolve) => { firstStarted = resolve; });
  const uploads = [];
  const cloud = {
    uploadBookFiles: async (book) => {
      uploads.push(book.totalChapters);
      if (uploads.length === 1) {
        await new Promise((resolve) => {
          finishFirst = resolve;
          firstStarted();
        });
      }
      return { uploaded: true };
    },
  };
  const one = push({ chapters: [second] }, cloud);
  await started;
  const two = push({ chapters: [{ title: "第三章", content: "第三章正文" }] }, cloud);
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(uploads, [2]);
  finishFirst();
  const [, last] = await Promise.all([one, two]);
  assert.deepEqual(uploads, [2, 3]);
  assert.deepEqual(scanner.getLocalChapters(last.book).map(({ title }) => title), ["第一章", "第二章", "第三章"]);
});
