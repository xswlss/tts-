import { createHash } from "node:crypto";
import { canonicalIsbn, displayAuthor, normalizeCatalogueText as normalize } from "../bookMetadataSearch.js";
import type { CatalogueRecord, ResearchEvidence, ResearchJob, ResearchStep } from "./model.js";

const unknownAuthors = new Set(["", "佚名", "无名氏", "未知", "unknown", "anonymous"]);
const languageAliases: Record<string, string> = {
  en: "eng", zh: "zho", chi: "zho", ja: "jpn", ko: "kor", de: "deu", ger: "deu",
  fr: "fra", fre: "fra", es: "spa", pt: "por", ru: "rus", it: "ita", ar: "ara",
};
const language = (code: string) => languageAliases[code] ?? code;

export function appendEvidence(job: ResearchJob, step: ResearchStep, records: CatalogueRecord[]): number {
  let count = 0;
  const { languages, firstPublishedFrom, firstPublishedThrough } = job.intent.constraints;
  const latestBySource = new Map(job.results.map(result => [result.evidence.sourceId, result]));
  for (const record of records.slice(0, 12)) {
    if (record.provider !== step.provider) continue;
    const fields: ResearchEvidence["verifiedFields"] = [];
    const authors = [...new Set(record.authors.map(author => normalize(displayAuthor(author))))].sort();
    const title = normalize(record.title);
    // A model or derived query can find candidates. Verify identity against caller-supplied text.
    const titles = step.strategy ? [job.intent.title, ...job.intent.aliases] : [step.query.title];
    const author = step.strategy ? job.intent.author : step.query.author;
    if (titles.some(candidate => candidate && title === normalize(candidate))) fields.push("title");
    if (author && authors.includes(normalize(displayAuthor(author)))) fields.push("author");
    const queryIsbn = step.query.isbn && canonicalIsbn(step.query.isbn);
    if (queryIsbn && record.isbns?.some(isbn => canonicalIsbn(isbn) === queryIsbn)) fields.push("isbn");
    if (step.query.isbn && !fields.includes("isbn")) continue;

    if (languages.length) {
      const known = record.languages?.map(language) ?? [];
      if (!languages.some(code => known.includes(language(code)))) continue;
      fields.push("language");
    }
    if (firstPublishedFrom !== undefined || firstPublishedThrough !== undefined) {
      const year = record.firstPublishedYear;
      if (year === undefined || year < (firstPublishedFrom ?? -Infinity) || year > (firstPublishedThrough ?? Infinity)) continue;
      fields.push("firstPublishedYear");
    }

    const sourceId = `${record.provider}:${record.id}`;
    const previous = latestBySource.get(sourceId);
    const oldFields = previous?.evidence.verifiedFields ?? [];
    const combined = [...new Set([...oldFields, ...fields])];
    const exactTitleAndAuthor = (fields.includes("title") && fields.includes("author")) ||
      previous?.evidence.level === "TITLE_AND_AUTHOR";
    const level = combined.includes("isbn") ? "ISBN_MATCH"
      : exactTitleAndAuthor ? "TITLE_AND_AUTHOR" : "CATALOGUE_RECORD";
    if (previous && oldFields.length === combined.length && previous.evidence.level === level) continue;
    const parentId = record.parentWorkId ?? (record.recordType === "work" ? record.id : undefined);
    const related = parentId ? [...latestBySource.values()].find(({ evidence }) =>
      evidence.record.provider === record.provider &&
      (evidence.record.id === parentId || evidence.record.parentWorkId === parentId)) : undefined;
    const group = record.parentWorkId ? [`${record.provider}:${record.parentWorkId}`]
      : title && authors.length && authors.every(author => !unknownAuthors.has(author)) ? [title, authors] : [sourceId];
    const workId = `work:${createHash("sha256").update(JSON.stringify(group)).digest("hex")}`;
    const verifiedBy: ResearchEvidence["verifiedBy"] = { ...previous?.evidence.verifiedBy };
    for (const field of fields) verifiedBy[field] ??= step.id;
    const result = {
      seq: job.results.length + 1,
      workId: previous?.workId ?? related?.workId ?? workId,
      ...(record.recordType !== "work" ? { editionId: sourceId } : {}),
      evidence: { sourceId, record: { ...record, isbns: record.isbns ?? previous?.evidence.record.isbns },
        verifiedFields: combined, verifiedBy, level, stepId: step.id },
    } satisfies ResearchJob["results"][number];
    job.results.push(result);
    latestBySource.set(sourceId, result);
    count++;
  }
  return count;
}
