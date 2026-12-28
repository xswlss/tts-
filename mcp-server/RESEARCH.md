# Persistent book catalogue research

The Node server runs bounded background searches over Open Library and Project Gutenberg through Gutendex. It returns catalogue metadata and links to catalogue pages. The rule planner starts with ISBN, title and author. It then tries supplied title aliases, explicit Chinese/Latin-script title and author variants, base titles without recognized edition labels, and discovery tags. The public catalogue registry is in `src/research/catalogues.ts`. A configured planner can extend the rule plan through the `ResearchModelGateway` interface.

## Android REST contract

Base path `/api/research`. Use the approved device's `X-Device-Id` and `Authorization: Bearer <device-token>` on every request. A job belongs to the approved device ID used at creation. An unknown job and a job owned by another device both return `404 JOB_NOT_FOUND`. Use HTTPS on deployed servers.

| Method | Path | Success response |
| --- | --- | --- |
| POST | `/jobs` | `201 {ok, job, replayed}` on creation or `200` on replay |
| GET | `/jobs/{id}` | `{ok, job}` with status, revision, counts and step summaries |
| GET | `/jobs/{id}/results?afterSeq=0&limit=50` | `{ok, revision, items, nextAfterSeq, hasMore}` with result entries |
| GET | `/jobs/{id}/events?afterSeq=0&limit=50` | Same page format with checkpoint events |
| POST | `/jobs/{id}/actions` | `{ok, job, appliedRevision, replayed}` |

### Start and poll

```sh
curl -sS -X POST "$BASE/api/research/jobs" \
  -H "Authorization: Bearer $DEVICE_TOKEN" -H "X-Device-Id: $DEVICE_ID" \
  -H 'Content-Type: application/json' \
  -d '{"commandId":"research-start-001","intent":{"title":"Emma","author":"Jane Austen","mode":"lookup","constraints":{"languages":["en"]}}}'

curl -sS "$BASE/api/research/jobs/$JOB_ID/events?afterSeq=0&limit=50" \
  -H "Authorization: Bearer $DEVICE_TOKEN" -H "X-Device-Id: $DEVICE_ID"

curl -sS "$BASE/api/research/jobs/$JOB_ID/results?afterSeq=0&limit=50" \
  -H "Authorization: Bearer $DEVICE_TOKEN" -H "X-Device-Id: $DEVICE_ID"
```

`intent` accepts `title`, `author`, `isbn` (ISBN-10 or ISBN-13 with a valid checksum), up to four title `aliases`, `mode` (`lookup` by default or `discover`), and up to four `tags`. Each tag is a separate subject or topic query in discover mode. Supply at least one searchable identifier, title, author, alias, or discovery tag. `constraints` can include up to eight acceptable `languages` and inclusive `firstPublishedFrom` and `firstPublishedThrough` years. Records with missing data are excluded when the corresponding constraint is set. Language matching accepts source codes and maps common two- and three-letter equivalents. Year constraints apply to reported work first-publication years.

Store the start `commandId` and returned job ID locally so the app can recover after process death or a dropped response. Generate a unique stable command ID per new search. Retry a lost response with the same `commandId` and input. Changing the input under an existing ID returns `409 COMMAND_CONFLICT`. Separate devices can reuse command IDs independently. Command IDs accept 8–80 ASCII letters, digits, underscores, or hyphens.

Maintain a separate cursor for each page stream. Both sequences begin at 1 and increase within the job. Send `afterSeq=0` initially, advance to `nextAfterSeq` after processing each page, and keep fetching while `hasMore` is true. `limit` ranges from 1 to 100. Page results also include the current job revision. Check status for terminal states, and drain both streams after observing a terminal checkpoint. Clients can display `counts.sources` and `counts.works` as distinct totals. `counts.resultSeq` counts log entries, which include stronger evidence for an existing source. Upsert by `evidence.sourceId` when showing catalogue records, and group by `workId` when showing work candidates. `verifiedBy` points to the step that first established each verified field.

### Control jobs

```sh
curl -sS "$BASE/api/research/jobs/$JOB_ID" \
  -H "Authorization: Bearer $DEVICE_TOKEN" -H "X-Device-Id: $DEVICE_ID"

curl -sS -X POST "$BASE/api/research/jobs/$JOB_ID/actions" \
  -H "Authorization: Bearer $DEVICE_TOKEN" -H "X-Device-Id: $DEVICE_ID" \
  -H 'Content-Type: application/json' \
  -d "{\"commandId\":\"research-pause-001\",\"expectedRevision\":$REVISION,\"action\":\"pause\"}"
```

Controls are `pause`, `resume`, and `cancel`. Submit the latest observed `expectedRevision`. A stale revision returns `409 REVISION_CONFLICT` with the current revision. Fetch status before issuing a fresh command. For an uncertain outcome, replay the exact old command including its original revision. Replay returns the current snapshot and the original `appliedRevision` before checking revision freshness. An already-used command ID with different action input returns `409 COMMAND_CONFLICT`. Inapplicable actions return `409 INVALID_TRANSITION`. After 256 accepted pause/resume actions, further pause/resume actions return `409 COMMAND_LIMIT` and cancellation remains available.

| Status | Meaning |
| --- | --- |
| `QUEUED` | Ready to run. A queued job can pause or cancel immediately. |
| `RUNNING` | The worker is advancing its persisted plan. |
| `PAUSING` | The current catalogue or model request may finish and checkpoint its results. Afterwards the job becomes `PAUSED`. |
| `PAUSED` | The checkpoint is saved and ready for an explicit resume or cancel. |
| `CANCELLING` | The current catalogue or model request may finish and checkpoint its results. Afterwards the job becomes `CANCELLED`. |
| `CANCELLED` | Terminal owner cancellation. Previously collected evidence remains readable. |
| `COMPLETED` | Terminal plan, budget or evidence stop. Can include partial source failures and zero results. |
| `FAILED` | Terminal failure when every settled step failed. Step outcomes distinguish error, timeout, and interruption. |

Terminal `stopReason` values are `PLAN_EXHAUSTED`, `NO_NEW_EVIDENCE`, `REQUEST_LIMIT`, `TIME_LIMIT`, `CANCELLED_BY_OWNER`, and `ALL_PROVIDERS_FAILED`. `requests` counts durable dispatch reservations, including a reservation interrupted before a response. `roundsStarted` counts rounds with a reservation. Step terminal states are `DONE`, `ERROR`, and `SKIPPED`. The MVP has no input-wait or retry-wait states and performs no periodic polling when a job is paused.

## MCP tools

Set `MCP_RESEARCH_ENABLED=1` and configure `MCP_AUTH_TOKEN` to expose the research tools. Send `Authorization: Bearer <MCP_AUTH_TOKEN>` on each `/mcp` request. All clients holding that token share the MCP research principal. This principal uses a separate job namespace from approved devices. Share the token only with clients intended to share MCP jobs.

| Tool | Arguments |
| --- | --- |
| `research_books_start` | `commandId`, `intent` using the REST shape |
| `research_books_status` | `id`, optional `afterSeq`, optional `limit`. Returns status and one results page. |
| `research_books_control` | `id`, `commandId`, `expectedRevision`, `action` |

For example, call `research_books_start` with `{"commandId":"mcp-research-001","intent":{"isbn":"9780141439587"}}`, then use `job.id` from its response in `research_books_status`. Existing MCP tools require no changes to their clients.

## Optional model planner

The administrator can opt in to one model call per new job using `RESEARCH_MODEL_ENABLED=1`. Set `RESEARCH_MODEL_ENDPOINT` to the full Chat Completions-compatible URL ending in `/chat/completions` and set `RESEARCH_MODEL_NAME` to the endpoint's model ID. Use HTTPS or HTTP on `localhost`, `127.0.0.1` or `[::1]`. An installation that requires a bearer credential can set `RESEARCH_MODEL_API_KEY` in the server environment. An incomplete or invalid configuration leaves the rule planner active.

The endpoint receives search intent, attempted queries and aggregate source counts. Catalogue text, record URLs, job or device IDs and device credentials stay local. The adapter sends `model`, `messages` and `max_tokens`. It expects one choice whose `message.content` contains JSON and caps the reply at 32 KiB. The worker accepts up to four strictly validated suggestions from the registered catalogue allowlist. Suggestions supply literal title and optional author, an author if the intent already included one, or a subject tag in discover mode. They cannot supply URLs, ISBNs or additional fields. Each field is capped at 160 characters, and title and author together at 240. Similar queries are deduplicated per source. Derived and model-generated queries can lead to catalogue records, while title and author verification uses the original intent.

The model can propose follow-ups when deterministic rounds have weak identity evidence, at least one catalogue step completed successfully and a round is available. The call reserves one of the 60 total requests, charges active time and has a three-second upper limit. The worker reserves room for pending rule queries before enabling that call. Errors, timeouts and invalid output leave the persisted rule plan usable.

Existing REST and MCP request formats are supported. The status snapshot can add `job.planning` with `{status:"PENDING"}`, `{status:"RUNNING",round}`, or `{status:"DONE",round,outcome,addedSteps}`. Outcomes are `applied`, `empty`, `invalid`, `error`, `timeout` and `interrupted`. An unused pending state is omitted from terminal snapshots. Planning uses existing `status` checkpoint events. `job.activeMs` includes the model call. `counts.requests` and `counts.roundsStarted` remain catalogue-only counters. Steps from the model or from deterministic variants can carry the optional `strategy` field (`"model"` or `"variant"`).

## Budgets, persistence and evidence

- Each job has ceilings of 60 total dispatch reservations, 20 per catalogue source, three catalogue rounds, and ten minutes charged to active requests. The deterministic plan can stop well before these ceilings. Each catalogue request is capped at five seconds or the remaining active allowance. Two consecutive rounds that yield no new evidence end a job before it attempts a further round.
- Each research dispatch targets one fixed catalogue endpoint with redirects disabled, a 2 MiB JSON body cap and at most 12 accepted records. The research adapters space requests at least one second apart per source within the worker. The implementation follows a single page per search, and access, licensing and text availability may vary independently of catalogue metadata. It performs no content fetches. Live catalogue behaviour was outside test scope. [Open Library API usage guidelines](https://openlibrary.org/developers/api), [Gutendex usage documentation](https://gutendex.com/).
- `workId` is a provisional grouping based on normalized title and known authors, or the source record identity when author information is insufficient. `evidence.sourceId` is the provider's record identity. Gutenberg ebooks retain separate `editionId`s. Open Library title and ISBN queries also inspect nested edition records. An edition can have `recordType: "edition"`, its own `editionId` and catalogue URL, and `record.parentWorkId` for the linked Open Library work. The authors and first-publication year come from that work. Edition titles and languages come from the edition itself. An edition's `ISBN_MATCH` requires the ISBN on that edition's record. A work-level match reports the ISBN on the work. [Open Library Search API](https://openlibrary.org/dev/docs/api/search#getting-edition-information).
- Evidence levels are `CATALOGUE_RECORD`, `TITLE_AND_AUTHOR` for an exact normalized title-and-author match in one query, and `ISBN_MATCH` for an ISBN present in the catalogue response. These are metadata observations. They do not attest to permissions, legal status, ownership or access in any jurisdiction.
- The worker runs one catalogue or model request at a time. Each job is a versioned JSON checkpoint under `DATA_DIR/research`. The worker writes and syncs a temporary sibling, atomically renames it and syncs the directory. Use a durable local filesystem with one Node server process per research directory. The store has no replication, multi-writer coordination, retention job or job-list endpoint. Keep the job ID and cursors locally for the Android integration.
- On restart, the worker resumes queued and running jobs from saved steps and resolves pending pauses and cancellations. Completed steps are never dispatched again. Model-generated steps survive restart. An interrupted model reservation is charged and settles to `interrupted` without a second model call. An interrupted request may be retried if its budgets allow and is counted as a new request. Interrupted time from reservation through recovery is charged conservatively. Queue and confirmed pause time do not use the active-request allowance.

Run the TypeScript build and all server tests with `npm test` from `mcp-server`. Tests use synthetic records and fake providers, including a real worker-process crash between a reservation and a result checkpoint.
