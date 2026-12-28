import { z } from "zod";
import { canonicalIsbn, type BookMetadataSource } from "../bookMetadataSearch.js";

const text = z.string().trim().min(1).max(200).refine(value => /[\p{L}\p{N}]/u.test(value));
const isbn = z.string().max(32).transform(value => value.toUpperCase().replace(/[\s-]/g, ""))
  .refine(value => canonicalIsbn(value) !== undefined, "Invalid ISBN");

export const intentSchema = z.object({
  title: text.optional(),
  author: text.optional(),
  isbn: isbn.optional(),
  aliases: z.array(text).max(4).default([]),
  mode: z.enum(["lookup", "discover"]).default("lookup"),
  tags: z.array(text).max(4).default([]),
  constraints: z.object({
    languages: z.array(z.string().trim().toLowerCase().regex(/^[a-z]{2,3}$/)).max(8).default([]),
    firstPublishedFrom: z.number().int().optional(),
    firstPublishedThrough: z.number().int().optional(),
  }).strict().default({}).refine(value => value.firstPublishedFrom === undefined ||
    value.firstPublishedThrough === undefined || value.firstPublishedFrom <= value.firstPublishedThrough,
  "Invalid publication year range"),
}).strict().refine(value => value.title || value.author || value.isbn || value.aliases.length ||
  (value.mode === "discover" && value.tags.length), "Enter a title, author, ISBN, alias, or discovery tag");

export type SearchIntent = z.infer<typeof intentSchema>;
export const commandIdSchema = z.string().min(8).max(80).regex(/^[a-zA-Z0-9_-]+$/);
export const startShape = { commandId: commandIdSchema, intent: intentSchema };
export const actionShape = {
  commandId: commandIdSchema,
  expectedRevision: z.number().int().positive().max(Number.MAX_SAFE_INTEGER),
  action: z.enum(["pause", "resume", "cancel"]),
};
export type ResearchAction = z.infer<z.ZodObject<typeof actionShape>>;
export const jobIdSchema = z.string().regex(/^[0-9a-f]{64}$/);

export type ResearchStatus = "QUEUED" | "RUNNING" | "PAUSING" | "PAUSED" | "CANCELLING" |
  "CANCELLED" | "COMPLETED" | "FAILED";
export type StopReason = "PLAN_EXHAUSTED" | "NO_NEW_EVIDENCE" | "REQUEST_LIMIT" |
  "TIME_LIMIT" | "CANCELLED_BY_OWNER" | "ALL_PROVIDERS_FAILED";
export type ResearchOwner = `device:${string}` | "mcp:shared";
export type SearchQuery = { title?: string; author?: string; isbn?: string; tag?: string };
export type ResearchStep = {
  id: string;
  provider: string;
  round: number;
  query: SearchQuery;
  strategy?: "variant" | "model";
  status: "PENDING" | "RUNNING" | "DONE" | "ERROR" | "SKIPPED";
  attempts: number;
  newEvidence: number;
  outcome?: "ok" | "empty" | "error" | "timeout" | "interrupted";
};

export type CatalogueRecord = Omit<BookMetadataSource, "provider"> & { provider: string };
type VerifiedField = "title" | "author" | "isbn" | "language" | "firstPublishedYear";
export type ResearchEvidence = {
  sourceId: string;
  record: CatalogueRecord;
  verifiedFields: VerifiedField[];
  verifiedBy: Partial<Record<VerifiedField, string>>;
  level: "CATALOGUE_RECORD" | "TITLE_AND_AUTHOR" | "ISBN_MATCH";
  stepId: string;
};
export type ResearchResult = {
  seq: number;
  workId: string;
  editionId?: string;
  evidence: ResearchEvidence;
};
export type ResearchEvent = {
  seq: number;
  at: number;
  revision: number;
  type: "status" | "step_started" | "step_finished" | "step_interrupted";
  status: ResearchStatus;
  stepId?: string;
  resultCount?: number;
  outcome?: ResearchStep["outcome"];
  stopReason?: StopReason;
};
export type ResearchPlanning =
  | { status: "PENDING" }
  | { status: "RUNNING"; round: number }
  | { status: "DONE"; round: number; outcome: "applied" | "empty" | "invalid" | "error" | "timeout" | "interrupted"; addedSteps: number };
export type ResearchJob = {
  formatVersion: 1;
  id: string;
  owner: ResearchOwner;
  intent: SearchIntent;
  status: ResearchStatus;
  stopReason?: StopReason;
  createdAt: number;
  updatedAt: number;
  revision: number;
  requests: number;
  activeMs: number;
  attemptStartedAt?: number;
  planning?: ResearchPlanning;
  steps: ResearchStep[];
  results: ResearchResult[];
  events: ResearchEvent[];
  commands: Record<string, { request: ResearchAction; appliedRevision: number }>;
};
export type ProviderOutcome = {
  status: "ok" | "empty" | "error" | "timeout";
  records: CatalogueRecord[];
};
export interface ResearchProvider {
  id: string;
  supports(query: SearchQuery): boolean;
  search(query: SearchQuery, timeoutMs: number, signal: AbortSignal): Promise<ProviderOutcome>;
}
export type ResearchBudget = {
  maxRequests: number;
  maxRounds: number;
  maxActiveMs: number;
  maxRequestsPerSource: number;
  maxEmptyRounds: number;
};
export const defaultBudget: ResearchBudget = {
  maxRequests: 60,
  maxRounds: 3,
  maxActiveMs: 600_000,
  maxRequestsPerSource: 20,
  maxEmptyRounds: 2,
};
