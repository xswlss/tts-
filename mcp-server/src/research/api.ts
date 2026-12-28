import { Router, type Request, type RequestHandler } from "express";
import type { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import { actionShape, jobIdSchema, startShape, type ResearchOwner } from "./model.js";
import { ResearchError, ResearchService, researchSnapshot } from "./service.js";

const pageShape = {
  afterSeq: z.number().int().nonnegative().max(Number.MAX_SAFE_INTEGER).default(0),
  limit: z.number().int().min(1).max(100).default(50),
};
const restPageSchema = z.object({
  afterSeq: z.string().regex(/^\d+$/).transform(Number).pipe(pageShape.afterSeq).optional(),
  limit: z.string().regex(/^\d+$/).transform(Number).pipe(pageShape.limit).optional(),
}).strict();

function page<T extends { seq: number }>(rows: T[], afterSeq = 0, limit = 50) {
  const items = rows.slice(afterSeq, afterSeq + limit);
  const nextAfterSeq = items.at(-1)?.seq ?? afterSeq;
  return { items, nextAfterSeq, hasMore: nextAfterSeq < rows.length };
}

function errorPayload(error: unknown) {
  if (error instanceof ResearchError) {
    return { status: error.httpStatus, body: { ok: false, code: error.code, error: error.message,
      ...(error.revision && { revision: error.revision }) } };
  }
  if (error instanceof z.ZodError) {
    return { status: 400, body: { ok: false, code: "INVALID_INPUT", error: "Invalid research input",
      issues: error.issues.map(issue => ({ path: issue.path, message: issue.message })) } };
  }
  console.error("[Research] API checkpoint error:", error);
  return { status: 500, body: { ok: false, code: "INTERNAL_ERROR", error: "Research operation unavailable" } };
}

export function createResearchRouter(service: ResearchService, deviceAuth: RequestHandler): Router {
  const router = Router();
  router.use(deviceAuth);

  const handler = (operation: (req: Request, owner: ResearchOwner) => { status?: number; payload: object }):
    RequestHandler => (req, res) => {
    try {
      const deviceId = (req as Request & { approvedDeviceId?: string }).approvedDeviceId;
      if (!deviceId) throw new ResearchError("DEVICE_NOT_APPROVED", 403, "Device approval required");
      const result = operation(req, `device:${deviceId}`);
      res.set("Cache-Control", "no-store").status(result.status ?? 200).json({ ok: true, ...result.payload });
    } catch (error) {
      const result = errorPayload(error);
      res.set("Cache-Control", "no-store").status(result.status).json(result.body);
    }
  };
  const jobId = (req: Request) => typeof req.params.id === "string" ? req.params.id : "";
  router.post("/jobs", handler((req, owner) => {
    const { commandId, intent } = z.object(startShape).strict().parse(req.body);
    const payload = service.start(owner, commandId, intent);
    return { status: payload.replayed ? 200 : 201, payload };
  }));
  router.get("/jobs/:id", handler((req, owner) => ({
    payload: { job: researchSnapshot(service.get(owner, jobId(req))) },
  })));
  router.get("/jobs/:id/results", handler((req, owner) => {
    const job = service.get(owner, jobId(req));
    const { afterSeq, limit } = restPageSchema.parse(req.query);
    return { payload: { revision: job.revision, ...page(job.results, afterSeq, limit) } };
  }));
  router.get("/jobs/:id/events", handler((req, owner) => {
    const job = service.get(owner, jobId(req));
    const { afterSeq, limit } = restPageSchema.parse(req.query);
    return { payload: { revision: job.revision, ...page(job.events, afterSeq, limit) } };
  }));
  router.post("/jobs/:id/actions", handler((req, owner) => ({
    payload: service.action(owner, jobId(req), z.object(actionShape).strict().parse(req.body)),
  })));
  return router;
}

export function registerResearchTools(server: McpServer, service: ResearchService): void {
  // Registration is gated by router configuration and an authenticated MCP request.
  const owner: ResearchOwner = "mcp:shared";
  function respond(run: () => object) {
    try {
      return { content: [{ type: "text" as const, text: JSON.stringify({ ok: true, ...run() }) }] };
    } catch (error) {
      return { isError: true, content: [{ type: "text" as const, text: JSON.stringify(errorPayload(error).body) }] };
    }
  }
  server.tool("research_books_start", "Start a bounded public book catalogue research job.", startShape,
    async ({ commandId, intent }) => respond(() => service.start(owner, commandId, intent)));
  server.tool("research_books_status", "Read a research job and a page of its catalogue evidence.",
    { id: jobIdSchema, ...pageShape }, async ({ id, afterSeq, limit }) => respond(() => {
      const job = service.get(owner, id);
      return { job: researchSnapshot(job), results: page(job.results, afterSeq, limit) };
    }));
  server.tool("research_books_control", "Pause, resume, or cancel a research job by revision.",
    { id: jobIdSchema, ...actionShape }, async ({ id, ...action }) =>
      respond(() => service.action(owner, id, action)));
}
