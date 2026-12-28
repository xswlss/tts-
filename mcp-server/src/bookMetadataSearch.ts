/** Public catalogue search. The returned URLs are catalogue records, not full-text downloads. */
export interface BookMetadataQuery {
  title?: string;
  author?: string;
  limit?: number;
}

export type MetadataProvider = "open_library" | "gutendex";

export interface BookMetadataSource {
  provider: MetadataProvider;
  id: string;
  title: string;
  authors: string[];
  catalogueUrl: string;
  recordType: "work" | "ebook" | "edition";
  parentWorkId?: string;
  languages?: string[];
  translators?: string[];
  firstPublishedYear?: number;
  editionCount?: number;
  isbns?: string[];
}

export interface BookMetadataMatch {
  title: string;
  authors: string[];
  /** Separate records (including editions) are retained, even when grouped under a work. */
  sources: BookMetadataSource[];
}

export interface MetadataDiagnostic {
  provider: MetadataProvider;
  status: "ok" | "empty" | "error" | "timeout";
  count: number;
  elapsedMs: number;
  httpStatus?: number;
}

export interface BookMetadataSearchResult {
  ok: boolean;
  query: { title: string; author: string };
  count: number;
  books: BookMetadataMatch[];
  sourceDiagnostics: MetadataDiagnostic[];
}

interface ProviderRequest {
  provider: MetadataProvider;
  url: URL;
  parse: (payload: unknown) => BookMetadataSource[];
}

type JsonRecord = Record<string, unknown>;

function record(value: unknown): JsonRecord {
  return value !== null && typeof value === "object" && !Array.isArray(value) ? value as JsonRecord : {};
}

function string(value: unknown): string {
  return typeof value === "string" ? value.trim().slice(0, 500) : "";
}

function strings(value: unknown): string[] {
  return Array.isArray(value) ? value.slice(0, 30).map(string).filter(Boolean) : [];
}

function rows(payload: unknown, field: string): JsonRecord[] {
  const list = record(payload)[field];
  if (!Array.isArray(list)) throw new Error("Unexpected catalogue response");
  return list.slice(0, 50).map(record);
}

function integer(value: unknown): number | undefined {
  return typeof value === "number" && Number.isSafeInteger(value) ? value : undefined;
}

export function displayAuthor(name: string): string {
  const comma = name.indexOf(",");
  if (comma <= 0 || name.indexOf(",", comma + 1) !== -1) return name;
  const surname = name.slice(0, comma).trim();
  const names = name.slice(comma + 1).trim();
  return surname && names ? `${names} ${surname}` : name;
}

export function normalizeCatalogueText(value: string): string {
  return value.normalize("NFKC").toLowerCase()
    .replace(/[^\p{L}\p{N}\p{M}]+/gu, " ").trim().replace(/\s+/g, " ");
}

const unknownAuthors = new Set(["", "佚名", "无名氏", "未知", "unknown", "anonymous"]);

function isKnownAuthor(author: string): boolean {
  return !unknownAuthors.has(author);
}

function matchesField(actual: string, requested: string): boolean {
  return !requested || requested.split(" ").every(term => actual.includes(term));
}

function matchesQuery(source: BookMetadataSource, title: string, author: string): boolean {
  return matchesField(normalizeCatalogueText(source.title), title)
    && (!author || source.authors.some(a => matchesField(normalizeCatalogueText(displayAuthor(a)), author)));
}

function relevance(source: BookMetadataSource, title: string, author: string): number {
  const name = normalizeCatalogueText(source.title);
  const authors = source.authors.map(a => normalizeCatalogueText(displayAuthor(a)));
  return (title && name === title ? 100 : title && name.startsWith(title) ? 25 : 0)
    + (author && authors.includes(author) ? 75 : author && authors.some(a => a.startsWith(author)) ? 20 : 0);
}

function merge(
  hits: BookMetadataSource[],
  title: string,
  author: string,
  limit: number
): BookMetadataMatch[] {
  const groups = new Map<string, BookMetadataMatch>();
  const seen = new Set<string>();
  const sorted = hits.slice().sort((a, b) => relevance(b, title, author) - relevance(a, title, author));
  for (const hit of sorted) {
    const sourceKey = `${hit.provider}:${hit.id}`;
    if (seen.has(sourceKey)) continue;
    seen.add(sourceKey);
    const name = normalizeCatalogueText(hit.title);
    const authors = [...new Set(hit.authors.map(a => normalizeCatalogueText(displayAuthor(a))))].sort();
    const key = name && authors.length && authors.every(isKnownAuthor)
      ? JSON.stringify([name, authors]) : sourceKey;
    const group = groups.get(key);
    if (group) group.sources.push(hit);
    else groups.set(key, { title: hit.title, authors: hit.authors, sources: [hit] });
  }
  return [...groups.values()].slice(0, limit);
}

type ScopedMetadataQuery = Omit<BookMetadataQuery, "limit"> & { isbn?: string; tag?: string };

function providers(title: string, author: string, pageSize: number, extra?: ScopedMetadataQuery): ProviderRequest[] {
  const ol = new URL("https://openlibrary.org/search.json");
  if (title) ol.searchParams.set("title", title);
  if (author) ol.searchParams.set("author", author);
  if (extra?.isbn) ol.searchParams.set("isbn", extra?.isbn);
  if (extra?.tag) ol.searchParams.set("subject", extra?.tag);
  const fields = ["key", "title", "author_name", "language", "first_publish_year", "edition_count"];
  const editions = Boolean(extra && (title || extra.isbn));
  if (editions) fields.push("editions", "editions.key", "editions.title", "editions.language");
  if (extra?.isbn) fields.push("isbn", "editions.isbn");
  ol.searchParams.set("fields", fields.join(","));
  ol.searchParams.set("limit", String(pageSize));

  const gutenberg = new URL("https://gutendex.com/books/");
  if (extra?.tag) gutenberg.searchParams.set("topic", extra?.tag);
  else gutenberg.searchParams.set("search", [title, author].filter(Boolean).join(" "));

  return [
    {
      provider: "open_library",
      url: ol,
      parse: payload => rows(payload, "docs").flatMap(row => {
        const key = string(row.key);
        const match = /^(?:\/works\/)?(OL\d+W)$/.exec(key);
        const title = string(row.title);
        if (!match || !title) return [];
        const work: BookMetadataSource = {
          provider: "open_library",
          recordType: "work",
          id: match[1],
          title,
          authors: strings(row.author_name),
          catalogueUrl: `https://openlibrary.org/works/${match[1]}`,
          languages: strings(row.language),
          firstPublishedYear: integer(row.first_publish_year),
          editionCount: integer(row.edition_count),
          ...(extra?.isbn ? { isbns: strings(row.isbn) } : {}),
        };
        const nested = record(row.editions).docs;
        if (!editions || !Array.isArray(nested)) return [work];
        return [work, ...nested.slice(0, 3).flatMap((item: unknown): BookMetadataSource[] => {
          const edition = record(item);
          const id = /^(?:\/books\/)?(OL\d+M)$/.exec(string(edition.key))?.[1];
          const title = string(edition.title);
          if (!id || !title) return [];
          return [{
            provider: "open_library", id, title, recordType: "edition",
            parentWorkId: work.id, catalogueUrl: `https://openlibrary.org/books/${id}`,
            authors: work.authors, firstPublishedYear: work.firstPublishedYear,
            languages: strings(edition.language),
            ...(extra?.isbn ? { isbns: strings(edition.isbn) } : {}),
          }];
        })];
      }),
    },
    {
      provider: "gutendex",
      url: gutenberg,
      parse: payload => rows(payload, "results").flatMap(row => {
        const id = integer(row.id);
        const title = string(row.title);
        const names = (value: unknown) => Array.isArray(value)
          ? value.slice(0, 30).map(person => displayAuthor(string(record(person).name))).filter(Boolean) : [];
        return !id || id < 0 || !title ? [] : [{
          provider: "gutendex",
          recordType: "ebook",
          id: String(id),
          title,
          authors: names(row.authors),
          catalogueUrl: `https://www.gutenberg.org/ebooks/${id}`,
          languages: strings(row.languages),
          translators: names(row.translators),
        }];
      }),
    },
  ];
}

async function queryProvider(
  request: ProviderRequest,
  fetcher: typeof fetch,
  timeoutMs: number,
  title: string,
  author: string,
  scope?: { signal: AbortSignal; isbn?: string; limit: number },
): Promise<{ hits: BookMetadataSource[]; diagnostic: MetadataDiagnostic }> {
  const signal = scope?.signal ?? AbortSignal.timeout(timeoutMs);
  const started = Date.now();
  let httpStatus: number | undefined;
  let hits: BookMetadataSource[] = [];
  let status: MetadataDiagnostic["status"];
  try {
    const res = await fetcher(request.url, {
      signal,
      ...(scope ? { redirect: "error" } : {}),
      headers: { Accept: "application/json", "User-Agent": "AI-Free-Audiobook-MCP/2.2" },
    });
    httpStatus = res.status;
    if (!res.ok) status = "error";
    else {
      const payload = scope ? await readBoundedJson(res) : await res.json();
      hits = request.parse(payload).filter(hit => matchesQuery(hit, title, author));
      if (scope?.isbn) {
        const requestedIsbn = canonicalIsbn(scope.isbn);
        hits = hits.filter(hit => requestedIsbn && hit.isbns?.some(candidate => canonicalIsbn(candidate) === requestedIsbn));
      }
      if (scope) hits = hits.sort((a, b) => relevance(b, title, author) - relevance(a, title, author))
        .slice(0, scope.limit);
      status = hits.length ? "ok" : "empty";
    }
  } catch {
    status = signal.aborted ? "timeout" : "error";
  }
  return {
    hits,
    diagnostic: { provider: request.provider, status, count: hits.length, elapsedMs: Date.now() - started, httpStatus },
  };
}

export async function searchBookMetadata(
  input: BookMetadataQuery,
  options: { fetch?: typeof fetch; timeoutMs?: number } = {}
): Promise<BookMetadataSearchResult> {
  const query = { title: input.title?.trim() ?? "", author: input.author?.trim() ?? "" };
  const title = normalizeCatalogueText(query.title);
  const author = normalizeCatalogueText(query.author);
  if (!title && !author) throw new Error("请至少填写书名或作者");
  if (query.title.length > 200 || query.author.length > 200) throw new Error("书名或作者超过 200 字符");
  const limit = Math.min(25, Math.max(1, Math.trunc(input.limit ?? 15) || 15));
  const fetcher = options.fetch ?? fetch;
  const results = await Promise.all(providers(query.title, query.author, Math.min(50, limit * 3))
    .map(request => queryProvider(request, fetcher, options.timeoutMs ?? 5_000, title, author)));
  const sourceDiagnostics = results.map(result => result.diagnostic);
  const books = merge(results.flatMap(result => result.hits), title, author, limit);
  return {
    ok: sourceDiagnostics.some(d => d.status === "ok" || d.status === "empty"),
    query,
    count: books.length,
    books,
    sourceDiagnostics,
  };
}

/** Convert ISBN-10 to the equivalent ISBN-13 for identity comparison. */
export function canonicalIsbn(value: string): string | undefined {
  const cleaned = value.toUpperCase().replace(/[\s-]/g, "");
  const isbn10 = /^\d{9}[\dX]$/.test(cleaned);
  if (!isbn10 && !/^97[89]\d{10}$/.test(cleaned)) return undefined;
  if (isbn10) {
    const total = [...cleaned].reduce((sum, digit, i) => sum + (digit === "X" ? 10 : Number(digit)) * (10 - i), 0);
    if (total % 11) return undefined;
  }
  const digits = isbn10 ? `978${cleaned.slice(0, 9)}` : cleaned.slice(0, 12);
  const total = [...digits].reduce((sum, digit, i) => sum + Number(digit) * (i % 2 ? 3 : 1), 0);
  const isbn13 = `${digits}${(10 - total % 10) % 10}`;
  return isbn10 || isbn13 === cleaned ? isbn13 : undefined;
}

export async function readBoundedJson(response: Response, maxBytes = 2 * 1024 * 1024): Promise<unknown> {
  if (!response.body) throw new Error("Missing catalogue response body");
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let size = 0;
  let payload = "";
  try {
    for (;;) {
      const next = await reader.read();
      if (next.done) break;
      size += next.value.byteLength;
      if (size > maxBytes) {
        await reader.cancel();
        throw new Error("JSON response exceeded size limit");
      }
      payload += decoder.decode(next.value, { stream: true });
    }
    return JSON.parse(payload + decoder.decode());
  } finally {
    reader.releaseLock();
  }
}

/** One scoped research step equals one request to a fixed public catalogue endpoint. */
export async function searchBookMetadataProvider(
  provider: MetadataProvider,
  query: ScopedMetadataQuery,
  options: { signal: AbortSignal; fetch?: typeof fetch },
): Promise<{ hits: BookMetadataSource[]; diagnostic: MetadataDiagnostic }> {
  const title = query.title ?? "";
  const author = query.author ?? "";
  const limit = 12;
  const request = providers(title, author, limit, query).find(item => item.provider === provider);
  if (!request || (query.isbn && provider !== "open_library")) throw new Error("Unsupported catalogue query");
  return queryProvider(request, options.fetch ?? fetch, 0, normalizeCatalogueText(title),
    normalizeCatalogueText(author), { signal: options.signal, isbn: query.isbn, limit });
}
