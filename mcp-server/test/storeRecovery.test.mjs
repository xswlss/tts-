import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { JsonStore } from "../dist/store.js";

function fixture(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "store-recovery-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const file = path.join(dir, "store.json");
  return { dir, file };
}

test("startup rejects corrupt bytes and malformed tables without replacing the store", (t) => {
  const { dir, file } = fixture(t);
  for (const corrupt of [
    Buffer.from('{"revision":7,"books":{'),
    Buffer.from('{"revision":7,"books":[]}'),
    Buffer.from('{"revision":7,"books":{"sample":null}}'),
    Buffer.from("null"),
  ]) {
    fs.writeFileSync(file, corrupt);
    assert.throws(() => new JsonStore(dir), /Cannot load store.*Existing data preserved/);
    assert.deepEqual(fs.readFileSync(file), corrupt);
    assert.deepEqual(fs.readdirSync(dir), ["store.json"]);
  }
});

test("a legacy store and an abandoned temporary write restart from the committed revision", (t) => {
  const { dir, file } = fixture(t);
  fs.writeFileSync(file, JSON.stringify({
    revision: "7",
    books: { sample: { id: "sample", title: "旧格式", lastReadTime: 100, totalChapters: "2" } },
  }));
  const abandoned = file + ".abandoned.tmp";
  fs.writeFileSync(abandoned, '{"revision":8');
  const store = new JsonStore(dir);
  assert.equal(store.getRevision(), 7);
  assert.equal(store.getBook("sample").totalChapters, 2);
  store.updateProgress("sample", 1, 5, 40, 200);
  const restarted = new JsonStore(dir);
  assert.equal(restarted.getRevision(), 8);
  assert.equal(restarted.getBook("sample").currentParagraphIndex, 5);
  assert.equal(restarted.getBook("sample").lastReadTime, 200);
  assert.equal(fs.readFileSync(abandoned, "utf8"), '{"revision":8');
});

for (const failure of ["partial write", "rename failure"]) {
  test(failure + " preserves committed bytes and revision and allows a clean retry", (t) => {
    const { dir, file } = fixture(t);
    const store = new JsonStore(dir);
    assert.equal(store.getRevision(), 1);
    store.upsertBook({ id: "sample", title: "初始值" });
    const committed = fs.readFileSync(file);
    const changes = [];
    store.onChange((event) => changes.push(event));
    const writeFileSync = fs.writeFileSync;
    const renameSync = fs.renameSync;
    const write = t.mock.method(fs, "writeFileSync", (target, ...args) => {
      if (typeof target === "number" && failure === "partial write") {
        fs.writeSync(target, '{"revision":3');
        throw new Error(failure);
      }
      return writeFileSync(target, ...args);
    });
    const rename = t.mock.method(fs, "renameSync", (from, to) => {
      if (to === file && failure === "rename failure") throw new Error(failure);
      return renameSync(from, to);
    });

    assert.throws(() => store.updateProgress("sample", 1, 2, 30, 250), new RegExp(failure));
    assert.deepEqual(fs.readFileSync(file), committed);
    assert.deepEqual(fs.readdirSync(dir), ["store.json"]);
    assert.equal(store.getRevision(), 2);
    assert.equal(store.getBook("sample").currentChapterIndex, 0);
    assert.equal(new JsonStore(dir).getBook("sample").currentChapterIndex, 0);
    assert.deepEqual(changes, []);

    write.mock.restore();
    rename.mock.restore();
    store.updateProgress("sample", 1, 3, 31, 251);
    assert.equal(store.getRevision(), 3);
    assert.equal(changes[0].revision, 3);
    assert.equal(new JsonStore(dir).getBook("sample").currentParagraphIndex, 3);
  });
}
