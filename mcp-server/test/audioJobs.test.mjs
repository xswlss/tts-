import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { AudioJobManager } from "../dist/audioJobs.js";
import { ColabHeadlessDispatcher } from "../dist/colabDispatcher.js";

function fixture(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "audio-jobs-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const cloud = {
    isConfigured: async () => false,
    ensureBookLocal: async () => true,
    listRemoteFiles: async () => [],
  };
  const jobs = new AudioJobManager(dir, cloud);
  const book = { id: "sample", title: "示例书" };
  const create = async (end = 0) => (await jobs.createJob({
    bookId: book.id, bookTitle: book.title, chapterStart: 0, chapterEnd: end,
  })).job;
  return { dir, cloud, jobs, book, create };
}

test("terminal jobs survive stale HTTP and newer Drive updates, including after reload", async (t) => {
  const { dir, cloud, jobs, create } = fixture(t);
  const done = await create(1);
  const cancelled = await create(1);
  jobs.updateFromHeartbeat(done.jobId, { status: "completed", completedChapters: 2 });
  jobs.updateFromHeartbeat(cancelled.jobId, { status: "running", completedChapters: 1 });
  assert.equal(jobs.cancelActiveJobs("用户停止"), 1);

  const reloaded = new AudioJobManager(dir, cloud);
  const snapshots = [done, cancelled].map(({ jobId }) => ({ ...reloaded.getJob(jobId) }));
  for (const saved of snapshots) {
    assert.deepEqual(reloaded.updateFromHeartbeat(saved.jobId, {
      status: "running", completedChapters: 0, error: "旧心跳",
    }), saved);
    assert.deepEqual(reloaded.updateFromHeartbeat(saved.jobId, {
      status: "completed", completedChapters: 2,
    }), saved);
  }
  cloud.listRemoteFiles = async (folder) => folder === "jobs/done" ? [cancelled.jobId + ".json"] : [done.jobId + ".json"];
  cloud.readRemoteJson = async (file) => ({
    jobId: file.slice(0, -5), updatedAt: Date.now() + 10_000, completedChapters: 0, error: "旧文件",
  });
  assert.equal(await reloaded.refreshJobsFromDrive(), 0);
  assert.deepEqual(snapshots.map(({ jobId }) => reloaded.getJob(jobId)), snapshots);
});

test("running progress is monotonic and a stalled job can receive a fresh heartbeat", async (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: 100_000 });
  const { cloud, jobs, create } = fixture(t);
  const { jobId } = await create(2);
  jobs.updateFromHeartbeat(jobId, { status: "running", completedChapters: 1, currentChapterIndex: 1 });
  t.mock.timers.tick(11 * 60_000);
  assert.equal(jobs.getJob(jobId).status, "stalled");
  assert.equal(jobs.updateFromHeartbeat(jobId, { status: "pending" }).status, "stalled");
  assert.equal(jobs.updateFromHeartbeat(jobId, { status: "running", completedChapters: 0 }).status, "stalled");
  const resumed = jobs.updateFromHeartbeat(jobId, { status: "running", completedChapters: 1 });
  assert.equal(resumed.status, "running");
  assert.equal(resumed.currentChapterIndex, 1);
  cloud.listRemoteFiles = async (folder) => folder === "jobs/done" ? ["done.json"] : [];
  cloud.readRemoteJson = async () => ({ jobId, updatedAt: Date.now() + 1, completedChapters: 3 });
  assert.equal(await jobs.refreshJobsFromDrive(), 1);
  assert.equal(jobs.getJob(jobId).status, "completed");
  assert.equal(jobs.getJob(jobId).completedChapters, 3);
});

function dispatcherFixture(t, content) {
  const { dir, cloud, jobs, book, create } = fixture(t);
  const store = { getBook: () => book, getChapterAudio: () => null };
  const scanner = { getLocalChapterContent: (_, index) => content(index) };
  const dispatcher = new ColabHeadlessDispatcher(store, scanner, cloud, jobs, dir, dir);
  dispatcher.chooseOptimalTier = async () => ({ tier: "qwen3_t4", estCu: 0 });
  dispatcher.resolveWorkerScript = () => "mock-synth.py";
  dispatcher.runColab = async () => "";
  dispatcher.recordTierRtf = () => {};
  return { dispatcher, jobs, create };
}

for (const [label, content, error] of [
  ["missing", null, /第 2 章正文缺失/],
  ["blank", { title: "空白", content: " \n\t " }, /第 2 章正文为空/],
]) {
  test(label + " chapter body fails the job before GPU setup and preserves the completion count", async (t) => {
    const { dispatcher, jobs, create } = dispatcherFixture(t, (index) => index === 0
      ? { title: "第一章", content: "正文" } : content);
    const provision = t.mock.method(dispatcher, "ensureWarmSession", async () => ({ engine: "qwen3_t4" }));
    const { jobId } = await create(1);
    await dispatcher.processPendingJobs();
    assert.equal(provision.mock.callCount(), 0);
    assert.equal(jobs.getJob(jobId).status, "failed");
    assert.equal(jobs.getJob(jobId).completedChapters, 0);
    assert.match(jobs.getJob(jobId).error, error);
  });
}

for (const [label, reprovisionFails] of [["retry exhaustion", false], ["reprovision failure", true]]) {
  test("chapter heartbeat is cleared after " + label, async (t) => {
    const { dispatcher, jobs, create } = dispatcherFixture(t, () => ({ title: "第一章", content: "正文" }));
    const timers = new Set();
    t.mock.method(globalThis, "setInterval", (callback, delay) => {
      assert.equal(delay, 60_000);
      const handle = { callback, unref() {} };
      timers.add(handle);
      return handle;
    });
    const clear = t.mock.method(globalThis, "clearInterval", (handle) => assert.ok(timers.delete(handle)));
    let boots = 0;
    dispatcher.ensureWarmSession = async () => {
      if (++boots === 2 && reprovisionFails) throw new Error("mock reprovision failure");
      return { engine: "qwen3_t4" };
    };
    dispatcher.runColabSsh = async () => {
      assert.equal(timers.size, 1);
      for (const timer of timers) timer.callback();
      throw new Error("mock synthesis failure");
    };

    const { jobId } = await create();
    await dispatcher.processPendingJobs();
    assert.equal(boots, 2);
    assert.equal(clear.mock.callCount(), reprovisionFails ? 1 : 2);
    assert.equal(timers.size, 0);
    assert.equal(jobs.getJob(jobId).status, "failed");
    assert.equal(jobs.getJob(jobId).completedChapters, 0);
    assert.match(jobs.getJob(jobId).error, reprovisionFails ? /reprovision/ : /synthesis/);
  });
}

test("a stop during synthesis leaves the job cancelled and clears the heartbeat", async (t) => {
  const { dispatcher, jobs, create } = dispatcherFixture(t, () => ({ title: "第一章", content: "正文" }));
  const timer = { unref() {} };
  t.mock.method(globalThis, "setInterval", () => timer);
  const clear = t.mock.method(globalThis, "clearInterval", (handle) => assert.equal(handle, timer));
  dispatcher.ensureWarmSession = async () => ({ engine: "qwen3_t4" });
  dispatcher.runColabSsh = async () => {
    await dispatcher.forceStopAll();
    return "";
  };
  const { jobId } = await create();
  await dispatcher.processPendingJobs();
  assert.equal(clear.mock.callCount(), 1);
  assert.equal(jobs.getJob(jobId).status, "failed");
  assert.equal(jobs.getJob(jobId).completedChapters, 0);
  assert.match(jobs.getJob(jobId).error, /手动紧急断开/);
});

test("dispatcher takes the oldest pending jobs even beyond the newest 50 display entries", async (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: 100_000 });
  const { dispatcher, jobs, create } = dispatcherFixture(t, () => ({ title: "第一章", content: "正文" }));
  const oldest = await create();
  t.mock.timers.tick(1);
  const next = await create();
  for (let index = 0; index < 65; index++) {
    t.mock.timers.tick(1);
    const history = await create();
    jobs.updateFromHeartbeat(history.jobId, { status: index % 2 ? "completed" : "failed" });
  }
  const display = jobs.listJobs(50).map(({ jobId }) => jobId);
  assert.equal(display.length, 50);
  assert.ok(jobs.getJob(display[0]).createdAt > jobs.getJob(display[49]).createdAt);
  assert.ok(!display.includes(oldest.jobId) && !display.includes(next.jobId));
  assert.equal(jobs.getNextPendingJob().jobId, oldest.jobId);

  const dispatched = [];
  dispatcher.ensureWarmSession = async () => {
    dispatched.push(dispatcher.activeJobId);
    return { engine: "qwen3_t4" };
  };
  dispatcher.store.getChapterAudio = () => ({ cloudAudioPath: "audio/already-synced.ogg" });
  await dispatcher.processPendingJobs();
  assert.deepEqual(dispatched, [oldest.jobId, next.jobId]);
  assert.equal(jobs.getJob(oldest.jobId).status, "completed");
  assert.equal(jobs.getJob(next.jobId).status, "completed");
  assert.equal(jobs.getNextPendingJob(), undefined);
  assert.deepEqual(jobs.listJobs(50).map(({ jobId }) => jobId), display);
});
