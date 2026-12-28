import { createHash } from "node:crypto";
import { appendEvidence } from "./evidence.js";
import { defaultBudget, jobIdSchema, type ProviderOutcome, type ResearchAction, type ResearchBudget,
  type ResearchEvent, type ResearchJob, type ResearchOwner, type ResearchProvider, type ResearchStatus,
  type ResearchPlanning, type ResearchStep, type SearchIntent, type StopReason } from "./model.js";
import { modelSteps, planResearch, type ResearchModelGateway } from "./planner.js";
import { ResearchStore } from "./store.js";

export class ResearchError extends Error {
  constructor(readonly code: string, readonly httpStatus: number, message: string, readonly revision?: number) {
    super(message);
  }
}

const resumable = new Set<ResearchStatus>(["QUEUED", "RUNNING", "PAUSING", "CANCELLING"]);
const failedOutcome: ProviderOutcome = { status: "error", records: [] };
const maxCommands = 256;
const catalogueTimeoutMs = 5_000;
const inFlight = (job: ResearchJob) =>
  job.planning?.status === "RUNNING" || job.steps.some(step => step.status === "RUNNING");

function emptyRoundsBefore(job: ResearchJob, round: number): number {
  const evidenceByRound = new Map<number, number>();
  for (const step of job.steps) {
    if (step.round >= round || !step.attempts) continue;
    evidenceByRound.set(step.round, (evidenceByRound.get(step.round) ?? 0) + step.newEvidence);
  }
  let empty = 0;
  for (const evidence of evidenceByRound.values()) empty = evidence ? 0 : empty + 1;
  return empty;
}

function hasStrongEvidence(job: ResearchJob): boolean {
  const { isbn, title, aliases, author } = job.intent;
  return job.results.some(({ evidence }) => {
    if (isbn) return evidence.level === "ISBN_MATCH";
    if (author && (title || aliases.length)) return evidence.level === "TITLE_AND_AUTHOR";
    if (title || aliases.length) return evidence.verifiedFields.includes("title");
    return Boolean(author) && evidence.verifiedFields.includes("author");
  });
}

function chargeAttempt(job: ResearchJob, now: number): void {
  if (job.attemptStartedAt === undefined) return;
  job.activeMs += Math.max(0, now - job.attemptStartedAt);
  delete job.attemptStartedAt;
}

export function researchSnapshot(job: ResearchJob) {
  return {
    id: job.id,
    status: job.status,
    intent: job.intent,
    revision: job.revision,
    createdAt: job.createdAt,
    updatedAt: job.updatedAt,
    stopReason: job.stopReason ?? null,
    activeMs: job.activeMs,
    counts: {
      requests: job.requests,
      roundsStarted: new Set(job.steps.filter(step => step.attempts).map(step => step.round)).size,
      plannedSteps: job.steps.length,
      completedSteps: job.steps.filter(step => step.status === "DONE").length,
      failedSteps: job.steps.filter(step => step.status === "ERROR").length,
      skippedSteps: job.steps.filter(step => step.status === "SKIPPED").length,
      sources: new Set(job.results.map(result => result.evidence.sourceId)).size,
      works: new Set(job.results.map(result => result.workId)).size,
      resultSeq: job.results.length,
      eventSeq: job.events.length,
    },
    steps: job.steps,
    ...(job.planning && { planning: job.planning }),
  };
}

export class ResearchService {
  private readonly pending = new Set<string>();
  private readonly providers: Map<string, ResearchProvider>;
  private readonly budget: ResearchBudget;
  private readonly now: () => number;
  private readonly model?: ResearchModelGateway;
  private pumping = false;

  constructor(private readonly store: ResearchStore, providers: ResearchProvider[],
    options: { now?: () => number; budget?: Partial<ResearchBudget>; model?: ResearchModelGateway } = {}) {
    this.providers = new Map(providers.map(provider => [provider.id, provider]));
    this.budget = { ...defaultBudget, ...options.budget };
    this.now = options.now ?? Date.now;
    this.model = options.model;
  }

  recover(): void {
    for (const id of this.store.ids()) {
      try {
        const job = this.store.read(id);
        if (!job || !resumable.has(job.status)) continue;
        const step = job.steps.find(candidate => candidate.status === "RUNNING");
        if (step) {
          chargeAttempt(job, this.now());
          step.status = "PENDING";
          step.outcome = "interrupted";
          this.checkpoint(job, "step_interrupted", step);
        }
        if (job.planning?.status === "RUNNING") {
          chargeAttempt(job, this.now());
          job.planning = { status: "DONE", round: job.planning.round, outcome: "interrupted", addedSteps: 0 };
          this.checkpoint(job, "status");
        }
        if (job.status === "PAUSING") this.transition(job, "PAUSED");
        else if (job.status === "CANCELLING") this.finish(job, "CANCELLED", "CANCELLED_BY_OWNER");
        else this.schedule(id);
      } catch (error) {
        console.error(`[Research] Could not recover checkpoint ${id}:`, error);
      }
    }
  }

  start(owner: ResearchOwner, commandId: string, intent: SearchIntent) {
    const id = createHash("sha256").update(JSON.stringify([owner, commandId])).digest("hex");
    const existing = this.store.read(id);
    if (existing) {
      if (existing.owner !== owner || JSON.stringify(existing.intent) !== JSON.stringify(intent)) {
        throw new ResearchError("COMMAND_CONFLICT", 409, "Start commandId already used with different input");
      }
      return { job: researchSnapshot(existing), replayed: true };
    }
    const steps = planResearch(intent, [...this.providers.values()], this.budget.maxRounds);
    if (!steps.length) throw new ResearchError("NO_SUPPORTED_QUERY", 400, "No catalogue supports this search");
    const now = this.now();
    const job: ResearchJob = {
      formatVersion: 1, id, owner, intent, status: "QUEUED", createdAt: now, updatedAt: now,
      revision: 0, activeMs: 0, requests: 0, steps, results: [], events: [], commands: {},
      ...(this.model && { planning: { status: "PENDING" } }),
    };
    this.checkpoint(job, "status");
    this.schedule(id);
    return { job: researchSnapshot(job), replayed: false };
  }

  get(owner: ResearchOwner, id: string): ResearchJob {
    const job = jobIdSchema.safeParse(id).success ? this.store.read(id) : undefined;
    if (!job || job.owner !== owner) throw new ResearchError("JOB_NOT_FOUND", 404, "Research job not found");
    return job;
  }

  action(owner: ResearchOwner, id: string, request: ResearchAction) {
    const job = this.get(owner, id);
    const previous = Object.hasOwn(job.commands, request.commandId) ? job.commands[request.commandId] : undefined;
    if (previous) {
      if (previous.request.action !== request.action || previous.request.expectedRevision !== request.expectedRevision) {
        throw new ResearchError("COMMAND_CONFLICT", 409, "Action commandId already used with different input", job.revision);
      }
      return { job: researchSnapshot(job), appliedRevision: previous.appliedRevision, replayed: true };
    }
    if (job.revision !== request.expectedRevision) {
      throw new ResearchError("REVISION_CONFLICT", 409, "Research job changed", job.revision);
    }
    if (Object.keys(job.commands).length >= maxCommands && request.action !== "cancel") {
      throw new ResearchError("COMMAND_LIMIT", 409, "Research action limit reached", job.revision);
    }

    let next: ResearchStatus;
    switch (request.action) {
      case "pause":
        if (job.status !== "QUEUED" && job.status !== "RUNNING") return this.invalidAction(job);
        next = inFlight(job) ? "PAUSING" : "PAUSED";
        break;
      case "resume":
        if (job.status !== "PAUSED") return this.invalidAction(job);
        next = "QUEUED";
        break;
      case "cancel":
        if (!["QUEUED", "RUNNING", "PAUSING", "PAUSED"].includes(job.status)) return this.invalidAction(job);
        next = inFlight(job) ? "CANCELLING" : "CANCELLED";
        break;
    }
    const appliedRevision = job.revision + 1;
    Object.defineProperty(job.commands, request.commandId, {
      enumerable: true, value: { request, appliedRevision },
    });
    if (next === "CANCELLED") this.finish(job, next, "CANCELLED_BY_OWNER");
    else this.transition(job, next);
    if (next === "QUEUED") this.schedule(id);
    return { job: researchSnapshot(job), appliedRevision, replayed: false };
  }

  private invalidAction(job: ResearchJob): never {
    throw new ResearchError("INVALID_TRANSITION", 409, `Action unavailable while ${job.status}`, job.revision);
  }

  private checkpoint(job: ResearchJob, type: ResearchEvent["type"], step?: ResearchStep): void {
    job.revision++;
    job.updatedAt = this.now();
    job.events.push({ seq: job.events.length + 1, at: job.updatedAt, revision: job.revision, type,
      status: job.status, ...(step && { stepId: step.id, resultCount: step.newEvidence, outcome: step.outcome }),
      ...(job.stopReason && { stopReason: job.stopReason }),
    });
    this.store.write(job);
  }

  private transition(job: ResearchJob, status: ResearchStatus): void {
    job.status = status;
    this.checkpoint(job, "status");
  }

  private finish(job: ResearchJob, status: ResearchStatus, reason: StopReason): void {
    job.stopReason = reason;
    if (job.planning?.status === "PENDING") delete job.planning;
    for (const step of job.steps) {
      if (step.status === "PENDING") step.status = "SKIPPED";
    }
    this.transition(job, status);
  }

  private schedule(id: string): void {
    this.pending.add(id);
    if (this.pumping) return;
    this.pumping = true;
    setImmediate(() => void this.pump());
  }

  private async pump(): Promise<void> {
    try {
      for (const id of this.pending) {
        this.pending.delete(id);
        try {
          await this.runNext(id);
        } catch (error) {
          console.error(`[Research] Could not advance checkpoint ${id}:`, error);
        }
      }
    } finally {
      this.pumping = false;
    }
  }

  private remainingRequests(job: ResearchJob): number {
    const planningReservation = Number(job.planning?.status === "RUNNING" || job.planning?.status === "DONE");
    return this.budget.maxRequests - job.requests - planningReservation;
  }

  private requestsForSource(job: ResearchJob, id: string): number {
    return job.steps.reduce((sum, step) => sum + (step.provider === id ? step.attempts : 0), 0);
  }

  private nextStep(job: ResearchJob): ResearchStep | StopReason {
    const pending = job.steps.filter(step => step.status === "PENDING");
    if (!pending.length) return "PLAN_EXHAUSTED";
    if (this.remainingRequests(job) <= 0) return "REQUEST_LIMIT";
    if (job.activeMs >= this.budget.maxActiveMs) return "TIME_LIMIT";
    const available = pending.find(step => this.requestsForSource(job, step.provider) < this.budget.maxRequestsPerSource);
    if (!available) return "REQUEST_LIMIT";
    return emptyRoundsBefore(job, available.round) >= this.budget.maxEmptyRounds ? "NO_NEW_EVIDENCE" : available;
  }

  private preparePlanning(job: ResearchJob, next: ResearchStep | StopReason) {
    if (!this.model || job.planning?.status !== "PENDING" || hasStrongEvidence(job) ||
        !job.steps.some(step => step.status === "DONE")) return;
    const lastRound = Math.max(0, ...job.steps.filter(step => step.attempts).map(step => step.round));
    const round = next === "PLAN_EXHAUSTED" ? lastRound + 1 : typeof next === "string" ? 0 : next.round;
    if (round <= lastRound || round > this.budget.maxRounds ||
        (next !== "PLAN_EXHAUSTED" && round !== this.budget.maxRounds) ||
        emptyRoundsBefore(job, round) >= this.budget.maxEmptyRounds) return;
    const pending = job.steps.filter(step => step.status === "PENDING");
    const extraRequests = this.remainingRequests(job) - pending.length - 1;
    const timeoutMs = Math.min(3_000, this.budget.maxActiveMs - job.activeMs - (pending.length + 1) * catalogueTimeoutMs);
    if (extraRequests < 1 || timeoutMs <= 0) return;
    const room = new Map<string, number>();
    for (const id of this.providers.keys()) {
      const capacity = this.budget.maxRequestsPerSource - this.requestsForSource(job, id)
        - pending.filter(step => step.provider === id).length;
      if (capacity > 0) room.set(id, capacity);
    }
    if (!room.size) return;
    return { round, extraRequests, timeoutMs, room, model: this.model };
  }

  private async extendPlan(job: ResearchJob, plan: NonNullable<ReturnType<ResearchService["preparePlanning"]>>): Promise<void> {
    const { round, extraRequests, timeoutMs, room, model } = plan;
    const sources = new Map([...this.providers].filter(([id]) => room.has(id)));
    if (job.status === "QUEUED") this.transition(job, "RUNNING");
    job.attemptStartedAt = this.now();
    job.planning = { status: "RUNNING", round };
    this.checkpoint(job, "status");

    let added: ResearchStep[] = [];
    let outcome: Extract<ResearchPlanning, { status: "DONE" }>["outcome"] = "error";
    const controller = new AbortController();
    const expired = Symbol("planner timeout");
    let timer: NodeJS.Timeout | undefined;
    try {
      const deadline = new Promise<typeof expired>(resolve => {
        timer = setTimeout(() => { resolve(expired); controller.abort(); }, timeoutMs);
      });
      const output = await Promise.race([deadline, model.proposeQueries({
        intent: job.intent,
        sources: [...sources.keys()].map(id => ({
          id, requests: this.requestsForSource(job, id),
          evidence: job.steps.reduce((sum, step) => sum + (step.provider === id ? step.newEvidence : 0), 0),
        })),
        tried: job.steps.filter(step => step.attempts).map(step => ({ source: step.provider, query: step.query })),
      }, controller.signal)]);
      if (output === expired) outcome = "timeout";
      else {
        const validated = modelSteps(output, job.intent, round, job.steps, sources);
        added = (validated ?? []).filter(step => {
          const remaining = room.get(step.provider) ?? 0;
          room.set(step.provider, remaining - 1);
          return remaining > 0;
        }).slice(0, extraRequests);
        outcome = validated === undefined ? "invalid" : added.length ? "applied" : "empty";
      }
    } catch {
      outcome = "error";
    } finally {
      clearTimeout(timer);
    }

    const current = this.store.read(job.id)!;
    chargeAttempt(current, this.now());
    for (const step of added) {
      step.id = `step-${current.steps.length + 1}`;
      current.steps.push(step);
    }
    current.planning = { status: "DONE", round, outcome, addedSteps: added.length };
    this.checkpoint(current, "status");
    this.afterAttempt(current);
  }

  private afterAttempt(job: ResearchJob): void {
    if (job.status === "PAUSING") this.transition(job, "PAUSED");
    else if (job.status === "CANCELLING") this.finish(job, "CANCELLED", "CANCELLED_BY_OWNER");
    else this.schedule(job.id);
  }

  private async runNext(id: string): Promise<void> {
    let job = this.store.read(id);
    if (!job || (job.status !== "QUEUED" && job.status !== "RUNNING")) return;
    const step = this.nextStep(job);
    const modelPlan = this.preparePlanning(job, step);
    if (modelPlan) {
      await this.extendPlan(job, modelPlan);
      return;
    }
    if (typeof step === "string") {
      const settled = job.steps.filter(candidate => candidate.status === "DONE" || candidate.status === "ERROR");
      const allFailed = settled.length > 0 && settled.every(candidate => candidate.status === "ERROR");
      this.finish(job, allFailed ? "FAILED" : "COMPLETED",
        allFailed && (step === "PLAN_EXHAUSTED" || step === "NO_NEW_EVIDENCE") ? "ALL_PROVIDERS_FAILED" : step);
      return;
    }
    if (job.status === "QUEUED") this.transition(job, "RUNNING");
    const timeoutMs = Math.min(catalogueTimeoutMs, this.budget.maxActiveMs - job.activeMs);
    job.attemptStartedAt = this.now();
    job.requests++;
    step.attempts++;
    step.status = "RUNNING";
    delete step.outcome;
    this.checkpoint(job, "step_started", step);

    const outcome = await this.query(step, timeoutMs);
    job = this.store.read(id)!;
    const finished = job.steps.find(candidate => candidate.id === step.id)!;
    chargeAttempt(job, this.now());
    finished.status = outcome.status === "ok" || outcome.status === "empty" ? "DONE" : "ERROR";
    finished.outcome = outcome.status;
    finished.newEvidence = outcome.status === "ok" ? appendEvidence(job, finished, outcome.records) : 0;
    this.checkpoint(job, "step_finished", finished);

    this.afterAttempt(job);
  }

  private async query(step: ResearchStep, timeoutMs: number): Promise<ProviderOutcome> {
    const provider = this.providers.get(step.provider);
    if (!provider) return failedOutcome;
    const controller = new AbortController();
    let timer: NodeJS.Timeout | undefined;
    try {
      const deadline = new Promise<ProviderOutcome>(resolve => {
        timer = setTimeout(() => {
          resolve({ status: "timeout", records: [] });
          controller.abort();
        }, timeoutMs);
      });
      return await Promise.race([deadline, provider.search(step.query, timeoutMs, controller.signal)]);
    } catch {
      return failedOutcome;
    } finally {
      clearTimeout(timer);
    }
  }
}
