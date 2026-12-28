import assert from "node:assert/strict";
import { test } from "node:test";
import { searchBookMetadata } from "../dist/bookMetadataSearch.js";

const ol = (key, title, author_name = [], others = {}) => ({ key, title, author_name, ...others });
const ebook = (id, title, author, others = {}) => ({ id, title, authors: author ? [{ name: author }] : [], ...others });
const mockProviders = (docs, results, calls = []) => async (url, init) => {
  calls.push(new URL(url));
  assert.ok(init.signal);
  return new URL(url).hostname === "openlibrary.org" ? Response.json({ docs }) : Response.json({ results });
};

test("title-only search ranks exact matches and preserves editions and alternate providers before limit", async () => {
  const calls = [];
  const result = await searchBookMetadata({ title: "  Ｅｍｍａ  ", limit: 1 }, {
    fetch: mockProviders(
      [ol("/works/OL1W", "Emma: The Sequel", ["Joan Aiken"]), ol("OL2W", "Emma", ["Jane Austen"], { edition_count: 8 })],
      [ebook(1, "Emma", "Austen, Jane", { languages: ["en"] }),
        ebook(2, "Emma", "Austen, Jane", { languages: ["fr"], translators: [{ name: "Test, Marie" }] })],
      calls
    ),
  });
  assert.equal(calls.find(url => url.hostname === "openlibrary.org").searchParams.get("title"), "Ｅｍｍａ");
  assert.equal(calls.find(url => url.hostname === "openlibrary.org").searchParams.has("author"), false);
  assert.equal(result.count, 1);
  assert.equal(result.books[0].title, "Emma");
  const [work, english, french] = result.books[0].sources;
  assert.equal(work.recordType, "work");
  assert.equal(work.editionCount, 8);
  assert.equal(english.recordType, "ebook");
  assert.deepEqual(english.languages, ["en"]);
  assert.deepEqual(french.languages, ["fr"]);
  assert.deepEqual(french.translators, ["Marie Test"]);
  assert.equal(french.catalogueUrl, "https://www.gutenberg.org/ebooks/2");
});

test("author-only and combined queries filter on the appropriate fields", async () => {
  const calls = [];
  const fetch = mockProviders(
    [ol("OL1W", "Emma", ["Jane Austen"]), ol("OL2W", "Persuasion", ["Jane Austen"]), ol("OL3W", "Jane Austen", ["Other Person"])],
    [ebook(1, "Emma", "Austen, Jane"), ebook(2, "Emma", "Other Person")],
    calls
  );
  const authorOnly = await searchBookMetadata({ author: "Jane Austen" }, { fetch });
  assert.deepEqual(authorOnly.books.map(book => book.title), ["Emma", "Persuasion"]);
  assert.equal(calls[0].searchParams.get("author"), "Jane Austen");
  assert.equal(calls[0].searchParams.has("title"), false);
  calls.length = 0;
  const combined = await searchBookMetadata({ author: "Jane Austen", title: "Emma" }, { fetch });
  assert.equal(combined.books.length, 1);
  assert.equal(combined.books[0].sources.length, 2);
  assert.equal(calls[0].searchParams.get("title"), "Emma");
  assert.equal(calls[0].searchParams.get("author"), "Jane Austen");
  assert.deepEqual(combined.sourceDiagnostics.map(d => d.count), [1, 1]);
});

test("same title with different or missing authors is not conflated; repeated IDs deduplicate", async () => {
  const result = await searchBookMetadata({ title: "The Island" }, {
    fetch: mockProviders(
      [ol("OL1W", "The Island", ["Alice Author"]), ol("OL2W", "The Island", ["Bob Author"]), ol("OL3W", "The Island")],
      [ebook(1, "The Island", "Author, Alice"), ebook(1, "The Island", "Author, Alice"), ebook(2, "The Island")]
    ),
  });
  assert.equal(result.count, 4);
  assert.deepEqual(result.books.map(book => book.sources.length), [2, 1, 1, 1]);
});

test("failed, timed-out, and empty providers are distinguished", async () => {
  const partial = await searchBookMetadata({ title: "Emma" }, {
    fetch: async url => new URL(url).hostname === "openlibrary.org"
      ? new Response("", { status: 503 })
      : Response.json({ results: [ebook(1, "Emma", "Austen, Jane")] }),
  });
  assert.equal(partial.ok, true);
  assert.equal(partial.count, 1);
  assert.deepEqual(partial.sourceDiagnostics.map(({ status, httpStatus }) => [status, httpStatus]), [["error", 503], ["ok", 200]]);

  const timeout = await searchBookMetadata({ title: "Emma" }, {
    timeoutMs: 10,
    fetch: async (url, init) => {
      if (new URL(url).hostname !== "openlibrary.org") return Response.json({ results: [] });
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => resolve(Response.json({ docs: [] })), 1000);
        init.signal.addEventListener("abort", () => { clearTimeout(timer); reject(init.signal.reason); }, { once: true });
      });
    },
  });
  assert.equal(timeout.ok, true);
  assert.deepEqual(timeout.sourceDiagnostics.map(d => d.status), ["timeout", "empty"]);
  const failed = await searchBookMetadata({ title: "Emma" }, {
    fetch: async () => Response.json({ unexpected: [] }),
  });
  assert.equal(failed.ok, false);
  assert.deepEqual(failed.sourceDiagnostics.map(d => d.status), ["error", "error"]);
});

test("blank query is rejected before invoking sources", async () => {
  let called = false;
  await assert.rejects(searchBookMetadata({ title: "  " }, { fetch: async () => { called = true; } }), /至少/);
  assert.equal(called, false);
});

test("MCP exposes separate title/author and tag tools, and serves metadata via the new tool", async () => {
  const [{ Client }, { InMemoryTransport }, { createAudiobookMcpServer }] = await Promise.all([
    import("@modelcontextprotocol/sdk/client/index.js"),
    import("@modelcontextprotocol/sdk/inMemory.js"),
    import("../dist/mcpTools.js"),
  ]);
  const originalFetch = globalThis.fetch;
  globalThis.fetch = mockProviders([ol("OL1W", "Emma", ["Jane Austen"])], []);
  const server = createAudiobookMcpServer({}, {}, {}, "/unused");
  const client = new Client({ name: "test", version: "1" });
  const [clientTransport, serverTransport] = InMemoryTransport.createLinkedPair();
  try {
    await server.connect(serverTransport);
    await client.connect(clientTransport);
    const { tools } = await client.listTools();
    assert.ok(tools.some(tool => tool.name === "discover_books_by_tags"));
    assert.ok(tools.some(tool => tool.name === "search_books_by_title_author"));
    const result = await client.callTool({ name: "search_books_by_title_author", arguments: { title: "Emma" } });
    assert.equal(result.isError, false);
    assert.equal(JSON.parse(result.content[0].text).books[0].title, "Emma");
  } finally {
    globalThis.fetch = originalFetch;
    await client.close();
    await server.close();
  }
});
