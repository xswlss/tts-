import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtempSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import test from "node:test";
import express from "express";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";
import { createResearchRouter, registerResearchTools } from "../dist/research/api.js";
import { publicCatalogueProviders } from "../dist/research/catalogues.js";
import { intentSchema } from "../dist/research/model.js";
import { ResearchService, researchSnapshot } from "../dist/research/service.js";
import { ResearchStore } from "../dist/research/store.js";

const owner = "device:a";
const empty = { status: "empty", records: [] };
const failed = { status: "error", records: [] };
const record = (provider, id = "1", extra = {}) => ({
  provider, id, title: "Emma", authors: ["Jane Austen"],
  catalogueUrl: `https://example.invalid/catalogue/${id}`, recordType: "work", ...extra,
});
const result = (provider, id, extra) => ({ status: "ok", records: [record(provider, id, extra)] });
const provider = (id, search) => ({ id, search, supports: () => true });
const intent = (extra = {}) => intentSchema.parse({ title: "Emma", author: "Jane Austen", ...extra });
const terminal = new Set(["COMPLETED", "FAILED", "CANCELLED"]);

function tempStore(t) {
  const path = mkdtempSync(join(tmpdir(), "research-test-"));
  t.after(() => rmSync(path, { recursive: true, force: true }));
  return { path, store: new ResearchStore(path) };
}

async function until(service, id, condition) {
  for (let attempt = 0; attempt < 1000; attempt++) {
    const job = service.get(owner, id);
    if (condition(job)) return job;
    await delay(2);
  }
  assert.fail("Research job did not reach expected state");
}

function action(service, job, action, commandId = `command-${action}`) {
  return service.action(owner, job.id, { action, commandId, expectedRevision: job.revision });
}

function assertMonotone(job) {
  assert.deepEqual(job.events.map(e => e.seq), job.events.map((_, i) => i + 1));
  assert.deepEqual(job.events.map(e => e.revision), job.events.map(e => e.seq));
  assert.equal(job.revision, job.events.length);
  assert.deepEqual(job.results.map(r => r.seq), job.results.map((_, i) => i + 1));
}

test("in-flight pause drains one request, resume continues, and cancel retains partial results", async t => {
  const { store } = tempStore(t);
  const pending = [];
  const service = new ResearchService(store, [provider("fixture", query => new Promise(resolve => pending.push({ query, resolve })))]);
  const { job } = service.start(owner, "start-pause", intent({ aliases: ["Other", "Third"] }));
  const running = await until(service, job.id, j => j.steps[0].status === "RUNNING");
  const pausing = action(service, running, "pause");
  assert.equal(pausing.job.status, "PAUSING");
  assert.throws(() => action(service, running, "cancel"), { code: "REVISION_CONFLICT" });
  pending[0].resolve(result("fixture", "first"));
  const paused = await until(service, job.id, j => j.status === "PAUSED");
  assert.equal(paused.results.length, 1);
  assert.equal(paused.results[0].evidence.level, "TITLE_AND_AUTHOR");
  assert.equal(pending.length, 1);
  const replay = action(service, running, "pause");
  assert.equal(replay.appliedRevision, pausing.appliedRevision);
  assert.equal(replay.replayed, true);
  assert.equal(replay.job.status, "PAUSED");
  assert.throws(() => action(service, paused, "resume", "command-pause"), { code: "COMMAND_CONFLICT" });
  assert.equal(action(service, paused, "resume").job.status, "QUEUED");
  const second = await until(service, job.id, j => j.steps[1].status === "RUNNING");
  assert.equal(pending[1].query.title, "Other");
  assert.equal(action(service, second, "cancel").job.status, "CANCELLING");
  pending[1].resolve(result("fixture", "second", { title: "Other" }));
  const cancelled = await until(service, job.id, j => terminal.has(j.status));
  assert.equal(cancelled.status, "CANCELLED");
  assert.equal(cancelled.stopReason, "CANCELLED_BY_OWNER");
  assert.equal(cancelled.results.length, 2);
  assert.equal(cancelled.steps[2].status, "SKIPPED");
  assert.equal(pending.length, 2);
  assertMonotone(cancelled);
});

test("SIGKILL recovery charges the interrupted request and preserves completed work", async t => {
  const { path, store } = tempStore(t);
  const modelUrl = new URL("../dist/research/model.js", import.meta.url).href;
  const serviceUrl = new URL("../dist/research/service.js", import.meta.url).href;
  const storeUrl = new URL("../dist/research/store.js", import.meta.url).href;
  const childCode = `
    import { intentSchema } from ${JSON.stringify(modelUrl)};
    import { ResearchService } from ${JSON.stringify(serviceUrl)};
    import { ResearchStore } from ${JSON.stringify(storeUrl)};
    const store = new ResearchStore(process.argv[1]);
    const first = ${JSON.stringify(result("fixture", "first"))};
    const service = new ResearchService(store, [{id: "fixture", supports: () => true,
      search(query) {
        if (query.title === "Emma") return Promise.resolve(first);
        process.stdout.write("reserved\\n");
        return new Promise(() => {});
      }
    }], { now: () => 100 });
    service.start("device:a", "start-crash", intentSchema.parse(${JSON.stringify(intent({ aliases: ["Other"] }))}));`;
  const child = spawn(process.execPath, ["--input-type=module", "-e", childCode, path], { stdio: ["ignore", "pipe", "inherit"] });
  t.after(() => child.kill("SIGKILL"));
  const exited = once(child, "exit");
  const ready = await Promise.race([once(child.stdout, "data"), exited]);
  assert.match(String(ready[0]), /reserved/);
  child.kill("SIGKILL");
  assert.deepEqual(await exited, [null, "SIGKILL"]);
  const [id] = store.ids();
  assert.equal(store.read(id).steps[1].status, "RUNNING");
  assert.equal(store.read(id).results.length, 1);
  const calls = [];
  const service = new ResearchService(store, [provider("fixture", async query => {
    calls.push(query.title);
    return result("fixture", "second", { title: "Other" });
  })], { now: () => 150 });
  service.recover();
  const complete = await until(service, id, j => terminal.has(j.status));
  assert.deepEqual(calls, ["Other"]);
  assert.equal(complete.requests, 3);
  assert.equal(complete.activeMs, 50);
  assert.deepEqual(complete.results.map(r => r.evidence.record.id), ["first", "second"]);
  assert.equal(complete.events.filter(e => e.type === "step_interrupted").length, 1);
  assert.equal(service.start(owner, "start-crash", intent({ aliases: ["Other"] })).replayed, true);
  assertMonotone(complete);
});

test("request, per-source, round, active-time, and no-evidence limits are enforced", async t => {
  const { store } = tempStore(t);
  const providers = [provider("a", async () => empty), provider("b", async () => empty)];
  const query = intent({ mode: "discover", aliases: ["Other"], tags: ["classics"] });
  const cases = [
    [{ maxRequests: 1 }, "REQUEST_LIMIT", 1, 1],
    [{ maxRequestsPerSource: 1 }, "REQUEST_LIMIT", 2, 1],
    [{ maxRounds: 1 }, "PLAN_EXHAUSTED", 2, 1],
    [{}, "NO_NEW_EVIDENCE", 4, 2],
  ];
  for (const [index, [budget, reason, requests, rounds]] of cases.entries()) {
    const svc = new ResearchService(store, providers, { budget });
    const id = svc.start(owner, `start-budget-${index}`, query).job.id;
    const complete = await until(svc, id, j => terminal.has(j.status));
    assert.equal(complete.stopReason, reason);
    assert.equal(complete.requests, requests);
    assert.equal(researchSnapshot(complete).counts.roundsStarted, rounds);
  }
  let elapsed = 0;
  const svc = new ResearchService(store, [provider("a", async () => { elapsed += 201; return empty; })],
    { now: () => elapsed, budget: { maxActiveMs: 200 } });
  const id = svc.start(owner, "start-active-time", query).job.id;
  const complete = await until(svc, id, j => terminal.has(j.status));
  assert.equal(complete.stopReason, "TIME_LIMIT");
  assert.equal(complete.requests, 1);
});

test("partial failure retains successful records, and total provider failure has an explicit outcome", async t => {
  const { store } = tempStore(t);
  const service = new ResearchService(store, [provider("a", async () => failed), provider("b", async () => result("b"))]);
  const id = service.start(owner, "start-partial", intent()).job.id;
  const complete = await until(service, id, j => terminal.has(j.status));
  assert.equal(complete.status, "COMPLETED");
  assert.equal(researchSnapshot(complete).counts.failedSteps, 1);
  assert.equal(complete.results.length, 1);
  const broken = new ResearchService(store, [provider("a", async () => { throw new Error("offline"); })]);
  const failedId = broken.start(owner, "start-failure", intent()).job.id;
  const failure = await until(broken, failedId, j => terminal.has(j.status));
  assert.equal(failure.status, "FAILED");
  assert.equal(failure.stopReason, "ALL_PROVIDERS_FAILED");
});

test("catalogue adapter uses fixed URLs, never follows redirects, and validates evidence fields", async t => {
  const { store } = tempStore(t);
  const seen = [];
  const starts = [];
  const fetcher = async (url, opts) => {
    seen.push(url);
    starts.push(performance.now());
    assert.equal(opts.redirect, "error");
    assert.ok(opts.signal instanceof AbortSignal);
    if (url.hostname === "openlibrary.org") {
      const docs = [{ key: "/works/OL2W", title: "Emma", author_name: ["Jane Austen"],
        isbn: ["0141439580"], language: ["eng"], first_publish_year: 1815 }];
      return Response.json({ docs });
    }
    assert.equal(url.hostname, "gutendex.com");
    return Response.json({ results: [{ id: 124, title: "Emma", authors: [{ name: "Austen, Jane" }],
      languages: ["en"], formats: { "text/plain": "https://example.invalid/text" } }] });
  };
  const service = new ResearchService(store, publicCatalogueProviders(fetcher));
  const id = service.start(owner, "start-catalogues", intent({ isbn: "9780141439587", constraints: { languages: ["en"] } })).job.id;
  const complete = await until(service, id, j => terminal.has(j.status));
  assert.equal(seen.length, 3);
  assert.ok(starts[1] - starts[0] >= 995, "consecutive requests to the same source should be paced");
  assert.equal(seen[0].searchParams.get("isbn"), "9780141439587");
  assert.equal(seen[1].searchParams.get("title"), "Emma");
  assert.equal(researchSnapshot(complete).counts.works, 1);
  assert.equal(researchSnapshot(complete).counts.sources, 2);
  assert.equal(complete.results[0].evidence.level, "ISBN_MATCH");
  assert.equal(complete.results[1].evidence.verifiedBy.isbn, "step-1");
  assert.equal(complete.results[1].evidence.verifiedBy.author, "step-2");
  assert.equal(complete.results[2].editionId, "gutendex:124");
  assert.equal(complete.results[2].evidence.record.catalogueUrl, "https://www.gutenberg.org/ebooks/124");
  assert.doesNotMatch(JSON.stringify(complete.results), /example.invalid/);
  assertMonotone(complete);
});

test("REST routes isolate approved device owners and support paged polling and revisioned commands", async t => {
  const { store } = tempStore(t);
  let resolveFirst;
  const service = new ResearchService(store, [provider("fixture", () => new Promise(resolve => { resolveFirst = resolve; }))]);
  const app = express();
  app.use(express.json());
  app.use("/api/research", createResearchRouter(service, (req, res, next) => {
    const device = req.get("X-Device-Id");
    if (!["a", "b"].includes(device) || req.get("Authorization") !== `Bearer mock-${device}`) {
      res.sendStatus(403);
      return;
    }
    req.approvedDeviceId = device;
    next();
  }));
  const server = createServer(app).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => new Promise(resolve => server.close(resolve)));
  const base = `http://127.0.0.1:${server.address().port}/api/research/jobs`;
  const request = (route = "", device = "a", body, token = `mock-${device}`) => fetch(base + route, {
    method: body ? "POST" : "GET",
    headers: { Authorization: `Bearer ${token}`, "X-Device-Id": device, "Content-Type": "application/json" },
    body: body ? JSON.stringify(body) : undefined,
  });
  const start = { commandId: "start-rest", intent: { title: "Emma", author: "Jane Austen" } };
  assert.equal((await request("", "a", start, "wrong")).status, 403);
  assert.equal((await request("", "a", { ...start, intent: { title: "Emma", url: "http://localhost" } })).status, 400);
  const created = await request("", "a", start);
  assert.equal(created.status, 201);
  const { job } = await created.json();
  assert.equal(job.status, "QUEUED");
  const replay = await request("", "a", start);
  assert.equal(replay.status, 200);
  assert.equal((await replay.json()).job.id, job.id);
  assert.equal((await request("", "a", { ...start, intent: { title: "Persuasion" } })).status, 409);
  const route = `/${job.id}`;
  assert.equal((await request(route, "b")).status, 404);
  assert.equal((await request(`${route}/results`, "b")).status, 404);
  assert.equal((await request(`${route}/events`, "b")).status, 404);
  assert.equal((await request(`${route}/actions`, "b", { expectedRevision: 1, action: "cancel", commandId: "cancel-rest" })).status, 404);
  const current = await until(service, job.id, j => j.steps[0].status === "RUNNING");
  const latest = await request(route);
  assert.equal((await latest.json()).job.revision, current.revision);
  const command = { expectedRevision: current.revision, action: "cancel", commandId: "cancel-rest" };
  assert.equal((await request(`${route}/actions`, "a", command)).status, 200);
  resolveFirst(result("fixture"));
  await until(service, job.id, j => terminal.has(j.status));
  const repeated = await request(`${route}/actions`, "a", command);
  assert.equal((await repeated.json()).replayed, true);
  const eventPage = await (await request(`${route}/events?afterSeq=1&limit=2`)).json();
  assert.equal(eventPage.hasMore, true);
  assert.deepEqual(eventPage.items.map(event => event.seq), [2, 3]);
  assert.equal(eventPage.nextAfterSeq, 3);
  const resultPage = await (await request(`${route}/results?limit=1`)).json();
  assert.equal(resultPage.items.length, 1);
  assert.equal(resultPage.nextAfterSeq, 1);
  assert.equal(resultPage.hasMore, false);
  assert.equal((await request(`${route}/results?limit=101`)).status, 400);
});

test("scoped MCP research cannot access REST device jobs", async t => {
  const { store } = tempStore(t);
  const service = new ResearchService(store, [provider("fixture", async () => empty)]);
  const deviceJob = service.start(owner, "start-device", intent()).job;
  const server = new McpServer({ name: "fixture", version: "1" });
  registerResearchTools(server, service);
  const client = new Client({ name: "test", version: "1" });
  const [clientTransport, serverTransport] = InMemoryTransport.createLinkedPair();
  await server.connect(serverTransport);
  await client.connect(clientTransport);
  t.after(async () => { await client.close(); await server.close(); });
  assert.deepEqual((await client.listTools()).tools.map(tool => tool.name),
    ["research_books_start", "research_books_status", "research_books_control"]);
  const deviceStatus = await client.callTool({ name: "research_books_status", arguments: { id: deviceJob.id } });
  assert.equal(deviceStatus.isError, true);
  assert.equal(JSON.parse(deviceStatus.content[0].text).code, "JOB_NOT_FOUND");
  const start = await client.callTool({ name: "research_books_start", arguments: { commandId: "start-device", intent: { title: "Emma" } } });
  const { job } = JSON.parse(start.content[0].text);
  assert.notEqual(job.id, deviceJob.id);
  assert.throws(() => service.get(owner, job.id), { code: "JOB_NOT_FOUND" });
  const status = await client.callTool({ name: "research_books_status", arguments: { id: job.id } });
  assert.equal(JSON.parse(status.content[0].text).job.id, job.id);
  await until(service, deviceJob.id, j => terminal.has(j.status));
});

test("a paused checkpoint survives restart and a queued cancellation dispatches nothing", async t => {
  const { store } = tempStore(t);
  const calls = [];
  const providers = [provider("fixture", async query => { calls.push(query.title); return empty; })];
  const before = new ResearchService(store, providers);
  const paused = before.start(owner, "start-paused-restart", intent()).job;
  assert.equal(action(before, paused, "pause").job.status, "PAUSED");
  const cancelled = before.start(owner, "start-cancel-queued", intent()).job;
  assert.equal(action(before, cancelled, "cancel").job.status, "CANCELLED");
  await delay(0);
  const after = new ResearchService(store, providers);
  after.recover();
  const stillPaused = after.get(owner, paused.id);
  assert.equal(stillPaused.status, "PAUSED");
  assert.deepEqual(calls, []);
  assert.equal(after.get(owner, cancelled.id).requests, 0);
  action(after, stillPaused, "resume");
  await until(after, paused.id, j => terminal.has(j.status));
  assert.deepEqual(calls, ["Emma"]);
});
