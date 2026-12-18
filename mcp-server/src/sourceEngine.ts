import crypto from "node:crypto";
import * as cheerio from "cheerio";
import { BookSourceRecord, ChapterContent, ChapterSummary, DiscoverBookItem } from "./types.js";

function parseHeaders(headersJson: string): Record<string, string> {
  try {
    const parsed = JSON.parse(headersJson || "{}");
    return typeof parsed === "object" && parsed ? parsed : {};
  } catch {
    return {};
  }
}

function resolveUrl(baseUrl: string, relative: string): string {
  if (!relative) return "";
  try {
    return new URL(relative, baseUrl).toString();
  } catch {
    return relative;
  }
}

function extractByRule($: cheerio.CheerioAPI, root: cheerio.Cheerio<any>, rule: string): string {
  if (!rule) return "";
  const [rawSel, rawAttr] = rule.split("@");
  const selector = (rawSel ?? "").trim();
  const attr = (rawAttr ?? "").trim();

  const target =
    !selector || selector === "self" || selector === "text" || selector.startsWith("attr:")
      ? root
      : root.find(selector).first();

  if (!target.length) return "";
  if (selector.startsWith("attr:")) {
    return (target.attr(selector.slice(5)) ?? "").trim();
  }
  if (attr && attr.toLowerCase() !== "text") {
    return (target.attr(attr) ?? "").trim();
  }
  return target.text().trim();
}

function parseWordCount(raw: string): number {
  if (!raw) return 0;
  const match = raw.match(/[0-9]+(\.[0-9]+)?/);
  if (!match) return 0;
  const val = parseFloat(match[0]);
  return raw.includes("万") ? Math.round(val * 10000) : Math.round(val);
}

async function fetchHtml(url: string, headersJson: string): Promise<string> {
  const resp = await fetch(url, {
    headers: {
      "User-Agent":
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36",
      ...parseHeaders(headersJson),
    },
    signal: AbortSignal.timeout(15000),
  });
  if (!resp.ok) {
    throw new Error(`HTTP ${resp.status} fetching ${url}`);
  }
  return await resp.text();
}

export async function searchBookSource(
  source: BookSourceRecord,
  keyword: string
): Promise<DiscoverBookItem[]> {
  if (!source.enabled || !source.searchUrl || !source.searchListRule) return [];
  try {
    const encoded = encodeURIComponent(keyword);
    const searchPath = source.searchUrl.replace(/\{\{key\}\}|\{key\}/g, encoded);
    const fullUrl = resolveUrl(source.baseUrl, searchPath);
    const html = await fetchHtml(fullUrl, source.headersJson);
    const $ = cheerio.load(html);
    const items: DiscoverBookItem[] = [];

    $(source.searchListRule)
      .slice(0, 20)
      .each((_, el) => {
        const node = $(el);
        const title = extractByRule($, node, source.searchTitleRule);
        if (!title) return;
        const author = extractByRule($, node, source.searchAuthorRule) || "未知作者";
        const bookHref = extractByRule($, node, source.searchBookUrlRule);
        const bookUrl = bookHref ? resolveUrl(fullUrl, bookHref) : fullUrl;
        const coverHref = extractByRule($, node, source.searchCoverRule);
        const coverUrl = coverHref ? resolveUrl(fullUrl, coverHref) : null;
        const intro = extractByRule($, node, source.searchIntroRule);
        const wc = parseWordCount(extractByRule($, node, source.searchWordCountRule));

        const id = `web_${source.id}_${crypto.createHash("md5").update(bookUrl).digest("hex").slice(0, 10)}`;
        items.push({
          id,
          title,
          author,
          coverUrl,
          description: intro,
          category: source.groupName || "在线书源",
          wordCount: wc,
          sourceId: source.id,
          sourceName: source.name,
          sourceType: "REMOTE_SOURCE",
          remoteBookUrl: bookUrl,
          aiTags: [],
          aiReviewSummary: "",
          aiWarningNotes: "",
          aiRating: 0,
        });
      });

    return items;
  } catch (err) {
    console.warn(`[SourceEngine] search failed for ${source.name}:`, err);
    return [];
  }
}

export async function fetchSourceChapters(
  source: BookSourceRecord,
  bookUrl: string
): Promise<ChapterSummary[]> {
  if (!source.tocListRule) return [];
  const html = await fetchHtml(bookUrl, source.headersJson);
  const $ = cheerio.load(html);
  const chapters: ChapterSummary[] = [];

  $(source.tocListRule).each((idx, el) => {
    const node = $(el);
    const title = extractByRule($, node, source.tocTitleRule || "self@text");
    if (!title) return;
    const href = extractByRule($, node, source.tocUrlRule || "self@href");
    chapters.push({
      index: idx,
      title,
      url: href ? resolveUrl(bookUrl, href) : null,
      wordCount: 0,
    });
  });

  return chapters;
}

export async function fetchSourceChapterContent(
  source: BookSourceRecord,
  chapterUrl: string,
  chapterIndex: number
): Promise<ChapterContent> {
  const html = await fetchHtml(chapterUrl, source.headersJson);
  const $ = cheerio.load(html);
  const container = $(source.contentRule).first();
  if (!container.length) {
    throw new Error(`正文规则 ${source.contentRule} 未匹配到内容`);
  }
  container.find("script, style, ins").remove();
  const rawHtml = (container.html() ?? "")
    .replace(/<br\s*\/?>/gi, "\n")
    .replace(/<\/p>/gi, "\n");
  const cleanText = cheerio
    .load(rawHtml)
    .text()
    .split("\n")
    .map((l) => l.trim())
    .filter(Boolean)
    .join("\n");

  const title = $("h1, h2, title").first().text().trim() || `第 ${chapterIndex + 1} 章`;
  return {
    index: chapterIndex,
    title,
    url: chapterUrl,
    content: cleanText,
    wordCount: cleanText.replace(/\s+/g, "").length,
  };
}
