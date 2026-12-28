import { setTimeout as delay } from "node:timers/promises";
import { searchBookMetadataProvider, type MetadataProvider } from "../bookMetadataSearch.js";
import type { ResearchProvider } from "./model.js";

const minimumIntervalMs = 1_000;

export function publicCatalogueProviders(fetcher?: typeof fetch): ResearchProvider[] {
  const ids: MetadataProvider[] = ["open_library", "gutendex"];
  return ids.map(id => {
    let lastStarted = -Infinity;
    return {
      id,
      supports: query => !query.isbn || id === "open_library",
      async search(query, _timeoutMs, signal) {
        const wait = Math.ceil(lastStarted + minimumIntervalMs - performance.now());
        if (wait > 0) await delay(wait, undefined, { signal });
        signal.throwIfAborted();
        lastStarted = performance.now();
        const { hits, diagnostic } = await searchBookMetadataProvider(id, query, { fetch: fetcher, signal });
        return { status: diagnostic.status, records: hits };
      },
    };
  });
}
