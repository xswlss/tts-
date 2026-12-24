import crypto from "node:crypto";

const TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";
const CHROMIUM_FULL_VERSION = "143.0.3650.75";
const CHROMIUM_MAJOR_VERSION = "143";
const SEC_MS_GEC_VERSION = `2-${CHROMIUM_FULL_VERSION}`;
const WSS_BASE_URL = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1";
const EDGE_ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold";
const EDGE_UA = `Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${CHROMIUM_MAJOR_VERSION}.0.0.0 Safari/537.36 Edg/${CHROMIUM_MAJOR_VERSION}.0.0.0`;
const DEFAULT_FORMAT = "audio-24khz-48kbitrate-mono-mp3";
const WIN_EPOCH = 11644473600n;

const SHA256_INITIAL = [
  0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
  0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
];
const SHA256_STATE = [
  0xfd9fbea2, 0x91243ce7, 0xbe499094, 0xcd2e1e0a,
  0x6c006f49, 0x04bd35ab, 0xfeb0a7e4, 0x03effbd2,
];
const SHA256_SCHEDULE = [
  0xeb24bf9e, 0x1558691f, 0xa0c09ee2, 0x0cfa32ba,
  0xa622ee8c, 0xd1dd9491, 0xc0dd25a0, 0xf9e70ab6,
  0xf0c31573, 0x7058ce4e, 0x7188e606, 0x00e5ab33,
  0xd258b060, 0x72766564,
];
const SHA256_K = [
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];
const SHA256_ADJ = 0xc9dc06a7;
const SHA256_K_BLOCK = [...SHA256_K.slice(0, 14), SHA256_ADJ, ...SHA256_K.slice(15)];
const CS64_COEFFS: Array<[number, number]> = [
  [0xe82e91b1, 0xb32700d0], [0x44de24c6, 0x88dff51d], [0x3beb65bc, 0x29514038], [0xc89c5933, 0xb328cbdf],
  [0x8d1ec211, 0xd405b4d5], [0x314ef5d5, 0x26e55f3c], [0xe92491b1, 0x607801c6], [0xf0a5b9d5, 0x82b2c1fb],
  [0x06064cf3, 0xfa51a3da], [0xda79fa60, 0x207cc464], [0xbed20560, 0x3c3c74f3], [0x89f9c9f8, 0xd2d14b61],
  [0x35fa38c6, 0xbb04a2c1], [0xcb49e3c6, 0xc5626167],
];

const u32 = (x: number): number => x >>> 0;
const rotr = (x: number, n: number): number => u32((x >>> n) | (x << (32 - n)));
const rol16 = (x: number): number => u32((x << 16) | (x >>> 16));
const sigma0 = (x: number): number => u32(rotr(x, 7) ^ rotr(x, 18) ^ (x >>> 3));
const sigma1 = (x: number): number => u32(rotr(x, 17) ^ rotr(x, 19) ^ (x >>> 10));
const mul32 = (a: number, b: number): number => Math.imul(a, b) >>> 0;

function sha256Rounds(state: number[], words: number[], firstRound = 0): number[] {
  let [a, b, c, d, e, f, g, h] = state.map(u32);
  const K = firstRound === 14 ? SHA256_K_BLOCK : SHA256_K;
  for (let i = firstRound; i < 64; i++) {
    const t1 = u32(h + u32(rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)) + u32(g ^ (e & (f ^ g))) + K[i] + words[i]);
    const t2 = u32(u32(rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)) + u32((a & b) | (c & (a | b))));
    h = g; g = f; f = e; e = u32(d + t1);
    d = c; c = b; b = a; a = u32(t1 + t2);
  }
  return [a, b, c, d, e, f, g, h];
}

function expandSchedule(words: number[], firstWord = 16): void {
  for (let i = firstWord; i < 64; i++) {
    words[i] = u32(sigma1(words[i - 2]) + words[i - 7] + sigma0(words[i - 15]) + words[i - 16]);
  }
}

function sha256Init(d7: Uint8Array): number[] {
  const w = new Array<number>(64).fill(0);
  w[14] = u32((d7[0] << 16) | (d7[1] << 8) | d7[2]);
  w[15] = u32((d7[3] << 24) | (d7[4] << 16) | (d7[5] << 8) | d7[6]);
  for (let i = 16; i < 30; i++) {
    let v = SHA256_SCHEDULE[i - 16];
    if (i - 2 >= 14) v = u32(v + (i === 16 ? u32(sigma1(w[i - 2]) ^ 0x000b92c0) : sigma1(w[i - 2])));
    if (i - 7 >= 14) v = u32(v + w[i - 7]);
    if (i - 15 >= 14) v = u32(v + (i === 29 ? u32(sigma0(w[i - 15]) ^ 0x059c0b80) : sigma0(w[i - 15])));
    w[i] = u32(v);
  }
  w[30] = u32(sigma1(w[28]) + w[23] + sigma0(w[15]) + w[14] + SHA256_ADJ - SHA256_K[14]);
  expandSchedule(w, 31);
  const wk = sha256Rounds(SHA256_STATE, w, 14);
  return SHA256_INITIAL.map((x, i) => u32(x + wk[i]));
}

function sha256DigestV2(data: Buffer): Buffer {
  const len = 57 + data.length;
  const tail = data.subarray(7);
  const zp = ((55 - len) % 64 + 64) % 64;
  const pad = Buffer.alloc(tail.length + 1 + zp + 8);
  tail.copy(pad, 0);
  pad[tail.length] = 0x80;
  pad.writeBigUInt64BE(BigInt(len) * 8n, pad.length - 8);

  let st = sha256Init(data.subarray(0, 7));
  for (let o = 0; o < pad.length; o += 64) {
    const w = new Array<number>(64).fill(0);
    for (let i = 0; i < 16; i++) w[i] = pad.readUInt32BE(o + i * 4);
    expandSchedule(w, 16);
    const wk = sha256Rounds(st, w, 0);
    st = st.map((x, i) => u32(x + wk[i]));
  }
  const out = Buffer.alloc(32);
  for (let i = 0; i < 8; i++) out.writeUInt32BE(st[i], i * 4);
  return out;
}

function cs64Digest(data: Buffer, dg: Buffer): Buffer {
  const kA = u32(dg.readUInt32LE(0) | 1);
  const kB = u32(dg.readUInt32LE(4) | 1);
  const f = [mul32(kA, 0x82893933), mul32(kB, 0x82893933)];
  const terms = CS64_COEFFS.map(([c], i) => mul32(c, f[i % 2]));
  const offs = CS64_COEFFS.map(([, o]) => u32(o));

  const pre = Buffer.concat([Buffer.from([0]), data]);
  const p4 = (4 - (pre.length % 4)) % 4;
  const buf = p4 ? Buffer.concat([pre, Buffer.alloc(p4)]) : pre;
  const ws: number[] = [];
  for (let i = 0; i < buf.length; i += 4) ws.push(buf.readUInt32LE(i));
  if (ws.length % 2 === 1) ws.push(0);

  for (let i = 0; i < ws.length; i++) {
    let t = mul32(ws[i], i % 2 === 0 ? kA : kB);
    let o = mul32(rol16(ws[i]), i % 2 === 0 ? 0xef0569fb : 0xc31713db);
    if (i === 0) {
      t = u32(t + mul32(0xf2f90b1a, f[0]));
      o = u32(o + 0x0b1a0000);
    }
    terms.push(t);
    offs.push(o);
  }

  let sa = 0, sl = 0, st = 0, acc = 0;
  for (let i = 0; i < terms.length; i += 2) {
    const x = terms[i], y = terms[i + 1];
    let t = rol16(u32(offs[i] + x));
    let q = mul32(t, 0x76f50f34);
    sa = u32(sa + u32(mul32(rol16(q), 0xc3efea97) + q));
    t = rol16(u32(offs[i + 1] + y));
    q = mul32(t, 0x1881ce3c);
    sl = u32(mul32(rol16(q), 0x35bd1ec9) + q);
    sa = u32(sa + sl);

    st = u32(mul32(st, kA) + x);
    st = mul32(rol16(st), 0xcf98b111);
    st = mul32(rol16(st), 0x87085b9f);
    st = mul32(rol16(st), 0x12ceb96d);
    st = mul32(rol16(st), 0x257e1d83);
    acc = u32(acc + st);

    t = u32(mul32(st, kB) + y);
    t = mul32(rol16(t), 0xa27416f5);
    t = mul32(rol16(t), 0xd38396ff);
    st = mul32(rol16(mul32(rol16(t), 0x7c932b89)), 0xbfa49f69);
    acc = u32(acc + st);
  }
  const out = Buffer.alloc(8);
  out.writeUInt32LE(u32(sl ^ st), 0);
  out.writeUInt32LE(u32(sa ^ acc), 4);
  return out;
}

export function generateSecMsGecV2(unixSec = Date.now() / 1000): string {
  let ticks = BigInt(Math.floor(unixSec)) + WIN_EPOCH;
  ticks -= ticks % 300n;
  ticks *= 10000000n;
  const d = Buffer.from(`${ticks}${TRUSTED_CLIENT_TOKEN}`, "ascii");
  const dg = sha256DigestV2(d);
  return `${cs64Digest(d, dg).toString("hex").toUpperCase()}-${dg.toString("hex").toUpperCase()}`;
}

function edgeDateStr(): string {
  const DAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
  const MONS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
  const d = new Date();
  const p = (n: number) => String(n).padStart(2, "0");
  return `${DAYS[d.getUTCDay()]} ${MONS[d.getUTCMonth()]} ${p(d.getUTCDate())} ${d.getUTCFullYear()} ${p(d.getUTCHours())}:${p(d.getUTCMinutes())}:${p(d.getUTCSeconds())} GMT+0000 (Coordinated Universal Time)`;
}

function formatVoiceName(rawVoice: string): string {
  const v = (rawVoice || "zh-CN-XiaoxiaoNeural").trim();
  if (v.startsWith("Microsoft Server Speech Text to Speech Voice")) return v;
  const idx = v.lastIndexOf("-");
  if (idx <= 0 || idx >= v.length - 1) {
    return "Microsoft Server Speech Text to Speech Voice (zh-CN, XiaoxiaoNeural)";
  }
  return `Microsoft Server Speech Text to Speech Voice (${v.slice(0, idx)}, ${v.slice(idx + 1)})`;
}

function escapeXml(s: string): string {
  return s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&apos;");
}

function splitChunks(text: string, maxChars = 750): string[] {
  const cleaned = text.replace(/[\x00-\x08\x0B\x0C\x0E-\x1F]/g, " ").trim();
  if (!cleaned) return [];
  if (cleaned.length <= maxChars) return [cleaned];
  const out: string[] = [];
  let cur = 0;
  while (cur < cleaned.length) {
    const end = Math.min(cur + maxChars, cleaned.length);
    if (end === cleaned.length) {
      const tail = cleaned.slice(cur).trim();
      if (tail) out.push(tail);
      break;
    }
    let split = -1;
    for (let i = end; i >= cur + Math.floor(maxChars / 2); i--) {
      if ("。！？；.!?\n".includes(cleaned[i - 1])) {
        split = i;
        break;
      }
    }
    if (split <= cur) split = end;
    const part = cleaned.slice(cur, split).trim();
    if (part) out.push(part);
    cur = split;
  }
  return out;
}

export interface EdgeTtsProsodyOptions {
  rate?: string;
  pitch?: string;
  volume?: string;
}

export interface EdgeSentenceCue {
  startMs: number;
  endMs: number;
  text: string;
}

export interface EdgeTtsTimedResult {
  audio: Buffer;
  durationMs: number;
  cues: EdgeSentenceCue[];
}

// Memory-bounded LRU cache (<= 24 MB & <= 32 entries) so 961MB VPS stays OOM-safe
const audioCache = new Map<string, EdgeTtsTimedResult>();
const inFlightRequests = new Map<string, Promise<EdgeTtsTimedResult>>();
const MAX_CACHE_ENTRIES = 32;
const MAX_CACHE_BYTES = 24 * 1024 * 1024;
let cachedTotalBytes = 0;

// Concurrency gate (max 4 simultaneous upstream Microsoft WS sessions) to prevent rate-limit jitter
const MAX_UPSTREAM_CONCURRENCY = 4;
let activeUpstream = 0;
const upstreamWaiters: Array<() => void> = [];

async function withUpstreamSlot<T>(fn: () => Promise<T>): Promise<T> {
  if (activeUpstream >= MAX_UPSTREAM_CONCURRENCY) {
    await new Promise<void>((resolve) => upstreamWaiters.push(resolve));
  }
  activeUpstream++;
  try {
    return await fn();
  } finally {
    activeUpstream--;
    const next = upstreamWaiters.shift();
    if (next) next();
  }
}

function sanitizeProsodyAttr(raw: string | undefined, unit: "%" | "Hz", min: number, max: number): string {
  const def = `+0${unit}`;
  if (!raw || typeof raw !== "string") return def;
  const m = raw.trim().match(/^([+-]?\d{1,3})(?:%|Hz)?$/i);
  if (!m) return def;
  const num = Math.max(min, Math.min(max, Number(m[1])));
  if (!Number.isFinite(num)) return def;
  return `${num >= 0 ? "+" : ""}${Math.round(num)}${unit}`;
}

function computeCbr48kDurationMs(byteLen: number, cues: EdgeSentenceCue[]): number {
  const cbrMs = Math.round((byteLen * 8) / 48);
  const lastCueEnd = cues.length > 0 ? cues[cues.length - 1].endMs : 0;
  return Math.max(cbrMs, lastCueEnd, 100);
}

function synthChunkOnce(
  text: string,
  voiceId: string,
  prosody: { rate: string; pitch: string; volume: string },
  format = DEFAULT_FORMAT
): Promise<EdgeTtsTimedResult> {
  const connId = crypto.randomUUID().replace(/-/g, "");
  const reqId = crypto.randomUUID().replace(/-/g, "");
  const gec = generateSecMsGecV2();
  const url = `${WSS_BASE_URL}?TrustedClientToken=${TRUSTED_CLIENT_TOKEN}&Sec-MS-GEC=${gec}&Sec-MS-GEC-Version=${SEC_MS_GEC_VERSION}&ConnectionId=${connId}`;

  return new Promise<EdgeTtsTimedResult>((resolve, reject) => {
    let settled = false;
    const chunks: Buffer[] = [];
    const cues: EdgeSentenceCue[] = [];
    const ws = new WebSocket(url, {
      headers: {
        Pragma: "no-cache",
        "Cache-Control": "no-cache",
        Origin: EDGE_ORIGIN,
        "User-Agent": EDGE_UA,
        "Accept-Language": "en-US,en;q=0.9",
        Cookie: `muid=${crypto.randomBytes(16).toString("hex").toUpperCase()};`,
      },
    } as any);

    const finish = (err?: Error) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      try { ws.close(); } catch { /* ignore */ }
      if (err) {
        reject(err);
      } else {
        const merged = Buffer.concat(chunks);
        if (merged.length <= 128) {
          reject(new Error("微软 Edge 语音未返回有效音频"));
        } else {
          const durationMs = computeCbr48kDurationMs(merged.length, cues);
          resolve({ audio: merged, durationMs, cues });
        }
      }
    };

    const timer = setTimeout(() => finish(new Error("微软 Edge 语音合成超时")), 22_000);

    ws.addEventListener("open", () => {
      const ts = edgeDateStr();
      ws.send(
        `X-Timestamp:${ts}\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n` +
          `{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"true","wordBoundaryEnabled":"false"},"outputFormat":"${format}"}}}}\r\n`
      );
      ws.send(
        `X-RequestId:${reqId}\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:${ts}Z\r\nPath:ssml\r\n\r\n` +
          `<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>` +
          `<voice name='${formatVoiceName(voiceId)}'>` +
          `<prosody pitch='${prosody.pitch}' rate='${prosody.rate}' volume='${prosody.volume}'>${escapeXml(text)}</prosody>` +
          `</voice></speak>`
      );
    });

    ws.addEventListener("message", async (ev: any) => {
      if (typeof ev.data === "string") {
        if (ev.data.includes("Path:audio.metadata")) {
          const bodyIdx = ev.data.indexOf("\r\n\r\n");
          if (bodyIdx > 0) {
            try {
              const obj = JSON.parse(ev.data.slice(bodyIdx + 4));
              const items = Array.isArray(obj?.Metadata) ? obj.Metadata : [];
              for (const m of items) {
                if (m?.Type === "SentenceBoundary" && m?.Data) {
                  const startMs = Math.max(0, Math.round(Number(m.Data.Offset ?? 0) / 10_000));
                  const durMs = Math.max(40, Math.round(Number(m.Data.Duration ?? 0) / 10_000));
                  const cueText = String(m.Data?.text?.Text ?? "").trim();
                  if (cueText) {
                    cues.push({ startMs, endMs: startMs + durMs, text: cueText });
                  }
                }
              }
            } catch {
              // ignore malformed metadata frame
            }
          }
        } else if (ev.data.includes("Path:turn.end")) {
          finish();
        }
      } else {
        const ab = ev.data instanceof Blob ? await ev.data.arrayBuffer() : ev.data;
        const buf = Buffer.from(ab);
        if (buf.length < 2) return;
        const hLen = buf.readUInt16BE(0);
        const start = 2 + hLen;
        if (start < buf.length && buf.subarray(2, start).toString("utf8").includes("Path:audio")) {
          chunks.push(Buffer.from(buf.subarray(start)));
        }
      }
    });

    ws.addEventListener("error", () => finish(new Error("微软 Edge 语音 WebSocket 连接异常")));
    ws.addEventListener("close", () => {
      if (!settled) {
        const merged = Buffer.concat(chunks);
        if (merged.length > 128) finish();
        else finish(new Error("微软 Edge 语音连接提前关闭"));
      }
    });
  });
}

async function synthChunkWithRetry(
  text: string,
  voiceId: string,
  prosody: { rate: string; pitch: string; volume: string }
): Promise<EdgeTtsTimedResult> {
  let lastErr: Error | null = null;
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      return await withUpstreamSlot(() => synthChunkOnce(text, voiceId, prosody));
    } catch (err: any) {
      lastErr = err instanceof Error ? err : new Error(String(err));
      if (attempt < 2) {
        await new Promise((r) => setTimeout(r, 220 * (attempt + 1)));
      }
    }
  }
  throw lastErr ?? new Error("微软 Edge 语音合成失败");
}

function storeInCache(key: string, value: EdgeTtsTimedResult): void {
  const existing = audioCache.get(key);
  if (existing) {
    cachedTotalBytes -= existing.audio.length;
    audioCache.delete(key);
  }
  audioCache.set(key, value);
  cachedTotalBytes += value.audio.length;

  while (audioCache.size > MAX_CACHE_ENTRIES || cachedTotalBytes > MAX_CACHE_BYTES) {
    const oldestKey = audioCache.keys().next().value;
    if (!oldestKey) break;
    const oldestVal = audioCache.get(oldestKey);
    if (oldestVal) cachedTotalBytes -= oldestVal.audio.length;
    audioCache.delete(oldestKey);
  }
}

export async function synthesizeEdgeTtsTimed(
  rawText: string,
  voiceId = "zh-CN-XiaoxiaoNeural",
  options?: EdgeTtsProsodyOptions
): Promise<EdgeTtsTimedResult> {
  const text = (rawText ?? "").trim();
  if (!text) throw new Error("朗读文本不能为空");
  if (text.length > 5000) throw new Error("单次朗读文本过长（上限 5000 字）");

  const prosody = {
    rate: sanitizeProsodyAttr(options?.rate, "%", -60, 100),
    pitch: sanitizeProsodyAttr(options?.pitch, "Hz", -50, 50),
    volume: sanitizeProsodyAttr(options?.volume, "%", -60, 60),
  };

  const cacheKey = crypto
    .createHash("md5")
    .update(`${voiceId}|${prosody.rate}|${prosody.pitch}|${prosody.volume}|${text}`)
    .digest("hex");

  const cached = audioCache.get(cacheKey);
  if (cached) {
    // Refresh LRU recency
    audioCache.delete(cacheKey);
    audioCache.set(cacheKey, cached);
    return cached;
  }

  const running = inFlightRequests.get(cacheKey);
  if (running) return running;

  const task = (async () => {
    const parts = splitChunks(text, 750);
    const buffers: Buffer[] = [];
    const mergedCues: EdgeSentenceCue[] = [];
    let timeOffsetMs = 0;

    for (const p of parts) {
      const partRes = await synthChunkWithRetry(p, voiceId, prosody);
      buffers.push(partRes.audio);
      for (const c of partRes.cues) {
        mergedCues.push({
          startMs: timeOffsetMs + c.startMs,
          endMs: timeOffsetMs + c.endMs,
          text: c.text,
        });
      }
      timeOffsetMs += partRes.durationMs;
    }

    const mergedAudio = Buffer.concat(buffers);
    const totalDurationMs = Math.max(timeOffsetMs, computeCbr48kDurationMs(mergedAudio.length, mergedCues));
    const result: EdgeTtsTimedResult = {
      audio: mergedAudio,
      durationMs: totalDurationMs,
      cues: mergedCues,
    };
    storeInCache(cacheKey, result);
    return result;
  })();

  inFlightRequests.set(cacheKey, task);
  try {
    return await task;
  } finally {
    inFlightRequests.delete(cacheKey);
  }
}

export async function synthesizeEdgeTts(
  rawText: string,
  voiceId = "zh-CN-XiaoxiaoNeural",
  options?: EdgeTtsProsodyOptions
): Promise<Buffer> {
  const res = await synthesizeEdgeTtsTimed(rawText, voiceId, options);
  return res.audio;
}

export function packTimedEdgeBinaryFrame(res: EdgeTtsTimedResult): Buffer {
  const metaJson = Buffer.from(
    JSON.stringify({
      durationMs: res.durationMs,
      cues: res.cues,
    }),
    "utf8"
  );
  const header = Buffer.alloc(8);
  header.write("ETTS", 0, 4, "ascii");
  header.writeUInt32BE(metaJson.length, 4);
  return Buffer.concat([header, metaJson, res.audio]);
}
