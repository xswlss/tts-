import { z } from "zod";
import { canonicalIsbn, displayAuthor, normalizeCatalogueText } from "../bookMetadataSearch.js";
import type { ResearchProvider, ResearchStep, SearchIntent, SearchQuery } from "./model.js";

export interface ResearchPlanningInput {
  intent: SearchIntent;
  sources: { id: string; requests: number; evidence: number }[];
  tried: { source: string; query: SearchQuery }[];
}
export interface ResearchModelGateway {
  proposeQueries(input: ResearchPlanningInput, signal: AbortSignal): Promise<unknown>;
}

function normalized(value = ""): string {
  return normalizeCatalogueText(value.replace(/\p{Script=Latin}\p{M}*/gu,
    character => character.normalize("NFD").replace(/\p{M}/gu, "")))
    .replace(/(\p{Script=Han}) (?=\p{Script=Han})/gu, "$1");
}
function key(source: string, query: SearchQuery): string {
  return JSON.stringify([source, normalized(query.title), normalized(displayAuthor(query.author ?? "")),
    query.isbn ? canonicalIsbn(query.isbn) : "", normalized(query.tag)]);
}
function step(id: number, provider: string, round: number, query: SearchQuery, strategy?: ResearchStep["strategy"]): ResearchStep {
  return { id: `step-${id}`, provider, round, query, status: "PENDING", attempts: 0, newEvidence: 0,
    ...(strategy && { strategy }) };
}

const hasHan = (text: string) => /\p{Script=Han}/u.test(text);
const hasLatin = (text: string) => /\p{Script=Latin}/u.test(text);
const unbracket = (title: string) => title.trim().replace(/^《(.+)》$/u, "$1").trim();
function bilingual(text: string): string[] {
  const parts = unbracket(text).normalize("NFKC").split(/\s*[/|()]\s*|\s+[–—-]\s+/u).map(part => part.trim());
  const han = parts.find(part => hasHan(part) && !hasLatin(part));
  const latin = parts.find(part => hasLatin(part) && !hasHan(part));
  return han && latin ? [han, latin] : [];
}
function titleVariants(title: string): string[] {
  const names = bilingual(title);
  const edition = /^(.*?)\s*(?:[（(][^()（）]{0,60}(?:版|译本|譯本|\bedition\b|\btranslation\b)[^()（）]{0,30}[)）]|[:：]\s*[\p{L}\p{N} -]{0,40}\b(?:edition|translation)\b.*)$/iu.exec(title);
  if (edition?.[1]) names.push(edition[1]);
  return names.map(unbracket).filter(name => normalized(name));
}

export function planResearch(intent: SearchIntent, sources: ResearchProvider[], maxRounds: number): ResearchStep[] {
  type Candidate = { query: SearchQuery; strategy?: "variant" };
  const [exact, alternate, topics]: Candidate[][] = [[], [], []];
  const names = intent.author ? bilingual(intent.author).map(displayAuthor) : [];
  const author = intent.author && (names.length ? intent.author : displayAuthor(intent.author));
  const titles = [intent.title, ...intent.aliases].filter((title): title is string => Boolean(title));
  if (intent.isbn) exact.push({ query: { isbn: intent.isbn } });
  if (intent.title || author) exact.push({ query: { title: intent.title && unbracket(intent.title), author } });
  for (const title of intent.aliases) alternate.push({ query: { title: unbracket(title), author } });
  for (const title of titles) {
    for (const variant of titleVariants(title)) {
      const name = names.find(candidate => hasHan(candidate) === hasHan(variant));
      alternate.push({ query: { title: variant, author: name ?? author }, strategy: "variant" });
      if (author && !name && hasHan(author) !== hasHan(variant)) {
        alternate.push({ query: { title: variant }, strategy: "variant" });
      }
    }
  }
  for (const name of names) {
    for (const title of titles.length ? titles : [undefined]) {
      alternate.push({ query: { title: title && unbracket(title), author: name }, strategy: "variant" });
    }
  }
  if (intent.mode === "discover") {
    for (const tag of intent.tags) topics.push({ query: { tag } });
  }
  const result: ResearchStep[] = [];
  const seen = new Set<string>();
  let round = 1;
  for (const queries of [exact, alternate, topics]) {
    if (round > maxRounds) break;
    const start = result.length;
    for (const { query, strategy } of queries.slice(0, 8)) {
      for (const source of sources) {
        const identity = key(source.id, query);
        if (seen.has(identity) || !source.supports(query)) continue;
        seen.add(identity);
        result.push(step(result.length + 1, source.id, round, query, strategy));
      }
    }
    if (result.length > start) round++;
  }
  return result;
}

const literal = z.string().max(160).refine(raw => {
  const value = raw.normalize("NFKC");
  return value.length <= 160 && /[\p{L}\p{N}]/u.test(value) &&
    /^[\p{L}\p{M}\p{N} .,'’"“”‘()《》·&!?–—-]+$/u.test(value) &&
    !/[\p{L}\p{N}-]{2,}\.\p{L}{2,}/u.test(value);
}).transform(value => value.trim());
const outputSchema = z.object({ queries: z.array(z.object({
  source: z.string().regex(/^[a-z0-9_-]{1,40}$/),
  query: z.union([
    z.object({ title: literal, author: literal.optional() }).strict()
      .refine(q => q.title.length + (q.author?.length ?? 0) <= 240),
    z.object({ author: literal }).strict(),
    z.object({ tag: literal }).strict(),
  ]),
}).strict()).max(4) }).strict();

export function modelSteps(output: unknown, intent: SearchIntent, round: number, previous: ResearchStep[],
  sources: ReadonlyMap<string, ResearchProvider>): ResearchStep[] | undefined {
  const parsed = outputSchema.safeParse(output);
  if (!parsed.success) return undefined;
  const seen = new Set(previous.map(item => key(item.provider, item.query)));
  const result: ResearchStep[] = [];
  for (const { source, query } of parsed.data.queries) {
    if (!sources.get(source)?.supports(query) || ("tag" in query && intent.mode !== "discover") ||
        ("author" in query && !("title" in query) && !intent.author)) return undefined;
    const identity = key(source, query);
    if (seen.has(identity)) continue;
    seen.add(identity);
    result.push(step(previous.length + result.length + 1, source, round, query, "model"));
  }
  return result;
}
