import fs from "node:fs";
import path from "node:path";
import * as cheerio from "cheerio";
import { shared_key, type DeviceConfig, type KeyInfo } from "./config.js";
import { b64decode, b64encode, getCrypto, getSubtle } from "./crypto/index.js";
import { signRequest } from "./crypto/sign.js";
import { encrypt as encryptTT } from "./crypto/ttencrypt.js";
import { decryptChapter } from "./crypto/content.js";
import { encryptKeyinfoBody, decryptKeyinfoResponse } from "./crypto/registerkey.js";
import { deviceValue, generateRequestBody } from "./devicebody.js";
import { gzip, sleep } from "./utils.js";

const REGISTER_URL = "https://i.snssdk.com/service/2/device_register/?tt_data=a";
const READING_BASE = "https://reading.snssdk.com";
const APP_BASE = "https://reading.snssdk.com/reading";
const APP_UA = "com.dragon.read";

interface PersistedDeviceFile {
  device_id: string;
  install_id: string;
  device_type: string;
  device_brand: string;
  key_b64?: string;
  keyver?: number;
  vip_expire_time?: string;
  updated_at: number;
}

export interface MobileChapterResult {
  itemId: string;
  title: string;
  content: string;
  wordCount: number;
  source: "fanqie_mobile_api";
}

/**
 * Pure TypeScript Fanqie Native Mobile Protocol Client for Node.js.
 *
 * - Auto-provisions an anonymous virtual Android device (`device_id` + `install_id`)
 *   via TT-encrypted `/service/2/device_register/` and caches credentials on disk.
 * - Signs requests with X-Argus / X-Ladon / X-Gorgon / X-Khronos.
 * - Registers & refreshes AES-CBC content decryption key via `/reading/crypt/registerkey`.
 * - Fetches full official chapter plaintext (1..10000+ chapters, bypassing the web 15-chapter preview cap)
 *   via `/reading/reader/full/v` and `/reading/reader/batch_full/v`.
 */
export class FanqieMobileClient {
  private readonly persistFile: string;
  private device: DeviceConfig | null = null;
  private initInflight: Promise<DeviceConfig> | null = null;
  private keyRefreshInflight: Promise<void> | null = null;
  private replaceInflight: Promise<DeviceConfig> | null = null;

  constructor(dataDir?: string) {
    const dir = dataDir ? path.resolve(dataDir) : path.resolve("./data");
    this.persistFile = path.join(dir, "fanqie_mobile_device.json");
    this.loadFromDisk();
  }

  private loadFromDisk() {
    try {
      if (!fs.existsSync(this.persistFile)) return;
      const raw = JSON.parse(fs.readFileSync(this.persistFile, "utf-8")) as PersistedDeviceFile;
      if (!raw?.device_id || !raw?.install_id) return;
      this.device = {
        device_id: raw.device_id,
        install_id: raw.install_id,
        device_type: raw.device_type || "P30",
        device_brand: raw.device_brand || "realme",
        key_info:
          raw.key_b64 && raw.keyver !== undefined
            ? { key: b64decode(raw.key_b64), keyver: raw.keyver }
            : undefined,
      };
    } catch {
      this.device = null;
    }
  }

  private saveToDisk(vipExpireTime = "") {
    if (!this.device) return;
    try {
      fs.mkdirSync(path.dirname(this.persistFile), { recursive: true });
      const payload: PersistedDeviceFile = {
        device_id: this.device.device_id,
        install_id: this.device.install_id,
        device_type: this.device.device_type || "P30",
        device_brand: this.device.device_brand || "realme",
        key_b64: this.device.key_info?.key ? b64encode(this.device.key_info.key) : undefined,
        keyver: this.device.key_info?.keyver,
        vip_expire_time: vipExpireTime || undefined,
        updated_at: Date.now(),
      };
      fs.writeFileSync(this.persistFile, JSON.stringify(payload, null, 2), "utf-8");
    } catch {
      // ignore non-fatal cache write failure
    }
  }

  private buildAppQuery(dev: DeviceConfig, extra?: Record<string, string>): URLSearchParams {
    return new URLSearchParams({
      iid: dev.install_id,
      device_id: dev.device_id,
      ac: "wifi",
      channel: "43536163a",
      aid: "1967",
      app_name: "novelapp",
      version_code: "70132",
      version_name: "7.0.1.32",
      device_platform: "android",
      os: "android",
      ssmix: "a",
      os_version: "10",
      device_type: dev.device_type || "P30",
      device_brand: dev.device_brand || "realme",
      update_version_code: "70132",
      manifest_version_code: "70132",
      pv_player: "70132",
      ...(extra ?? {}),
    });
  }

  private buildRegQuery(
    dev: { device_id: string; install_id: string; device_type: string },
    versionCode: string,
    extra?: Record<string, string>
  ): URLSearchParams {
    return new URLSearchParams({
      device_id: dev.device_id,
      iid: dev.install_id,
      device_type: dev.device_type,
      aid: deviceValue.aid,
      app_name: deviceValue.appName,
      channel: deviceValue.channel,
      device_platform: deviceValue.platform,
      os_version: deviceValue.osVersion,
      version_code: versionCode,
      ...(extra ?? {}),
    });
  }

  private async registerNewDevice(): Promise<DeviceConfig> {
    const bodyObj = generateRequestBody();
    const rawBytes = new TextEncoder().encode(JSON.stringify(bodyObj));
    const encrypted = await encryptTT(rawBytes.buffer.slice(rawBytes.byteOffset, rawBytes.byteOffset + rawBytes.byteLength) as ArrayBuffer);

    const resp = await fetch(REGISTER_URL, {
      method: "POST",
      headers: {
        "User-Agent": "okhttp/4.10.0",
        "Content-Type": "application/octet-stream; tt-data=a",
      },
      body: Buffer.from(encrypted),
      signal: AbortSignal.timeout(15_000),
    });

    if (!resp.ok) {
      throw new Error(`番茄设备注册失败 HTTP ${resp.status}`);
    }
    const text = await resp.text();
    const json = JSON.parse(text) as {
      device_id?: number;
      device_id_str?: string;
      install_id_str?: string;
    };
    if (!json?.device_id || !json.device_id_str || !json.install_id_str) {
      throw new Error(`番茄设备注册返回无效: ${text.slice(0, 200)}`);
    }

    const regDev = {
      device_id: json.device_id_str,
      install_id: json.install_id_str,
      device_type: bodyObj.header.device_model,
    };

    // Best-effort privilege activation
    let vipExpire = "";
    try {
      const privUrl =
        `${READING_BASE}/reading/user/privilege/add/v?` +
        this.buildRegQuery(regDev, deviceValue.versionCode.val, {
          manifest_version_code: deviceValue.versionCode.val,
          update_version_code: deviceValue.versionCode.val,
        }).toString();
      const privBody =
        '{"add_count_daily":0,"amount":2592000,' +
        '"privilege_id":7210376203117531962,"from":8,' +
        `"unique_key":"${Date.now()}"}`;
      const sigHeaders = await signRequest(privUrl, privBody);
      const privResp = await fetch(privUrl, {
        method: "POST",
        headers: {
          ...sigHeaders,
          "User-Agent": APP_UA,
          "Content-Type": "application/json; charset=utf-8",
        },
        body: privBody,
        signal: AbortSignal.timeout(12_000),
      });
      const pj = (await privResp.json().catch(() => null)) as { code?: number; data?: { expire_time?: string } } | null;
      if (pj?.code === 0 && pj.data?.expire_time) vipExpire = pj.data.expire_time;
    } catch {
      // non-fatal
    }

    const keyInfo = await this.registerKeyWithGzip(regDev);
    const fullDev: DeviceConfig = {
      device_id: regDev.device_id,
      install_id: regDev.install_id,
      device_type: regDev.device_type,
      device_brand: "realme",
      key_info: keyInfo,
    };
    this.device = fullDev;
    this.saveToDisk(vipExpire);
    return fullDev;
  }

  private async registerKeyWithGzip(dev: {
    device_id: string;
    install_id: string;
    device_type: string;
  }): Promise<KeyInfo> {
    const url =
      `${READING_BASE}/reading/crypt/registerkey?` +
      this.buildRegQuery(dev, deviceValue.versionCode.str).toString();

    const idBytes = new Uint8Array(16);
    let id = BigInt(dev.device_id);
    for (let i = 15; i >= 0; i--) {
      idBytes[i] = Number(id & 0xffn);
      id >>= 8n;
    }
    idBytes.reverse();

    const subtle = getSubtle();
    const iv = getCrypto().getRandomValues(new Uint8Array(16));
    const key = await subtle.importKey("raw", shared_key, { name: "AES-CBC" }, false, ["encrypt"]);
    const encrypted = new Uint8Array(await subtle.encrypt({ name: "AES-CBC", iv }, key, idBytes));
    const content = new Uint8Array(iv.length + encrypted.length);
    content.set(iv);
    content.set(encrypted, iv.length);

    const plainBody = JSON.stringify({ content: b64encode(content.buffer) });
    const gzipped = await gzip(plainBody);
    const sigHeaders = await signRequest(url, gzipped);

    const resp = await fetch(url, {
      method: "POST",
      headers: {
        ...sigHeaders,
        "User-Agent": APP_UA,
        "Content-Type": "application/json; charset=utf-8",
        "Content-Encoding": "gzip",
      },
      body: Buffer.from(gzipped),
      signal: AbortSignal.timeout(15_000),
    });

    if (!resp.ok) throw new Error(`番茄密钥注册失败 HTTP ${resp.status}`);
    const text = await resp.text();
    const json = JSON.parse(text) as { data?: { key?: string; keyver?: number } };
    const ek = json?.data?.key;
    if (!ek) throw new Error(`番茄密钥注册缺少 key: ${text.slice(0, 200)}`);

    const finalKey = await decryptKeyinfoResponse(ek);
    return { key: finalKey, keyver: json.data?.keyver };
  }

  async ensureDevice(): Promise<DeviceConfig> {
    if (this.device?.device_id && this.device?.install_id) {
      if (!this.device.key_info?.key) {
        await this.refreshKey();
      }
      return this.device;
    }
    if (!this.initInflight) {
      this.initInflight = this.registerNewDevice().finally(() => {
        this.initInflight = null;
      });
    }
    return this.initInflight;
  }

  private async replaceDevice(): Promise<DeviceConfig> {
    if (!this.replaceInflight) {
      this.replaceInflight = this.registerNewDevice().finally(() => {
        this.replaceInflight = null;
      });
    }
    return this.replaceInflight;
  }

  async refreshKey(): Promise<void> {
    if (!this.keyRefreshInflight) {
      this.keyRefreshInflight = (async () => {
        const dev = this.device ?? (await this.ensureDevice());
        try {
          const body = await encryptKeyinfoBody(dev);
          const url = `${APP_BASE}/crypt/registerkey?${this.buildAppQuery(dev).toString()}`;
          const sigHeaders = await signRequest(url, body);
          const resp = await fetch(url, {
            method: "POST",
            headers: {
              ...sigHeaders,
              "User-Agent": APP_UA,
              "Content-Type": "application/json; charset=utf-8",
            },
            body,
            signal: AbortSignal.timeout(15_000),
          });
          const text = await resp.text();
          const j = text ? (JSON.parse(text) as { data?: { key?: string; keyver?: number } }) : null;
          if (j?.data?.key) {
            dev.key_info = {
              key: await decryptKeyinfoResponse(j.data.key),
              keyver: j.data.keyver,
            };
            this.saveToDisk();
            return;
          }
        } catch {
          // fallback to gzip registerkey
        }
        dev.key_info = await this.registerKeyWithGzip({
          device_id: dev.device_id,
          install_id: dev.install_id,
          device_type: dev.device_type || "P30",
        });
        this.saveToDisk();
      })().finally(() => {
        this.keyRefreshInflight = null;
      });
    }
    return this.keyRefreshInflight;
  }

  private async signedAppGet(pathSuffix: string, query: Record<string, string>): Promise<string> {
    let dev = await this.ensureDevice();
    const doOnce = async (d: DeviceConfig): Promise<string> => {
      const url = `${APP_BASE}${pathSuffix}?${this.buildAppQuery(d, query).toString()}`;
      const sigHeaders = await signRequest(url);
      const resp = await fetch(url, {
        method: "GET",
        headers: {
          ...sigHeaders,
          "User-Agent": APP_UA,
          Accept: "application/json",
        },
        signal: AbortSignal.timeout(15_000),
      });
      return await resp.text();
    };

    let text = await doOnce(dev);
    if (!text.trim()) {
      // Empty 200 response = device invalidated by Fanqie gateway; provision fresh device & retry once
      dev = await this.replaceDevice();
      text = await doOnce(dev);
    }
    return text;
  }

  /**
   * Fetches full official plaintext for a single Fanqie chapter (`itemId`),
   * bypassing the web 15-chapter preview cap.
   */
  async fetchChapter(itemId: string, titleHint = "", retry = 0): Promise<MobileChapterResult> {
    const cleanId = itemId.replace(/\D/g, "");
    if (!cleanId) throw new Error(`无效 itemId: ${itemId}`);
    if (retry > 3) throw new Error(`番茄原生协议抓取章节失败: ${cleanId}`);

    const dev = await this.ensureDevice();
    const rawText = await this.signedAppGet("/reader/full/v", { item_id: cleanId, req_type: "1" });
    if (!rawText.trim()) {
      throw new Error(`番茄网关返回空响应 (itemId=${cleanId})`);
    }
    const parsed = JSON.parse(rawText) as { data?: any };
    const data = parsed?.data;
    if (!data) {
      throw new Error(`番茄响应缺少 data: ${rawText.slice(0, 200)}`);
    }

    if (
      data.content === "Invalid" ||
      (data.key_version !== undefined && Number(data.key_version) !== dev.key_info?.keyver)
    ) {
      await this.refreshKey();
      await sleep(400);
      return this.fetchChapter(cleanId, titleHint, retry + 1);
    }

    const decrypted = await decryptChapter(data.content, data, this.device!);
    const { title, text } = extractPlainTextFromDecrypted(decrypted, data?.novel_data?.title || titleHint || `章节 ${cleanId}`);
    const wordCount = text.replace(/\s+/g, "").length;
    if (wordCount < 20) {
      throw new Error(`章节解密后正文为空或过短 (itemId=${cleanId})`);
    }

    return {
      itemId: cleanId,
      title,
      content: text,
      wordCount,
      source: "fanqie_mobile_api",
    };
  }

  /**
   * Fetches multiple chapters via `/reading/reader/batch_full/v` in chunks of 10.
   */
  async fetchChaptersBatch(
    bookId: string,
    items: Array<{ itemId: string; title?: string }>,
    retry = 0
  ): Promise<Map<string, MobileChapterResult>> {
    const out = new Map<string, MobileChapterResult>();
    if (!items.length) return out;

    const batchSize = 10;
    for (let i = 0; i < items.length; i += batchSize) {
      const slice = items.slice(i, i + batchSize);
      const ids = slice.map((x) => x.itemId.replace(/\D/g, "")).filter(Boolean);
      const titleMap = new Map(slice.map((x) => [x.itemId.replace(/\D/g, ""), x.title ?? ""]));
      if (!ids.length) continue;

      const dev = await this.ensureDevice();
      const rawText = await this.signedAppGet("/reader/batch_full/v", {
        item_ids: ids.join(","),
        book_id: bookId || "0",
        novel_text_type: "1",
        req_type: "1",
      });

      if (!rawText.trim()) continue;
      const parsed = JSON.parse(rawText) as { data?: any };
      const rawData = parsed?.data;
      const entries: Array<[string, any]> =
        rawData && typeof rawData === "object"
          ? Array.isArray(rawData)
            ? rawData.map((it: any) => [String(it?.item_id ?? it?.novel_data?.item_id ?? ""), it])
            : Object.entries(rawData)
          : [];

      const localVer = dev.key_info?.keyver;
      const hasExpired = entries.some(
        ([, it]) =>
          (it?.code === 0 || it?.code === undefined) &&
          (it?.content === "Invalid" || (it?.key_version !== undefined && Number(it.key_version) !== localVer))
      );

      if (hasExpired && retry < 2) {
        await this.refreshKey();
        await sleep(700);
        const retried = await this.fetchChaptersBatch(bookId, slice, retry + 1);
        for (const [k, v] of retried) out.set(k, v);
        continue;
      }

      for (const [id, item] of entries) {
        if (!id || !item?.content || item.content === "Invalid") continue;
        if (item.code !== undefined && item.code !== 0) continue;
        try {
          const decrypted = await decryptChapter(item.content, item, this.device!);
          const { title, text } = extractPlainTextFromDecrypted(
            decrypted,
            item?.novel_data?.title || titleMap.get(id) || `章节 ${id}`
          );
          const wc = text.replace(/\s+/g, "").length;
          if (wc >= 20) {
            out.set(id, {
              itemId: id,
              title,
              content: text,
              wordCount: wc,
              source: "fanqie_mobile_api",
            });
          }
        } catch {
          // fallback per-chapter if needed
        }
      }

      if (i + batchSize < items.length) {
        await sleep(350);
      }
    }
    return out;
  }

  getDeviceSummary() {
    return this.device
      ? {
          registered: true,
          deviceId: this.device.device_id,
          deviceType: this.device.device_type,
          hasKey: Boolean(this.device.key_info?.key),
          keyVersion: this.device.key_info?.keyver ?? null,
        }
      : { registered: false };
  }
}

export function extractPlainTextFromDecrypted(
  decrypted: unknown,
  fallbackTitle: string
): { title: string; text: string } {
  if (typeof decrypted === "string") {
    const trimmed = decrypted.trim();
    if (trimmed.startsWith("<")) {
      const $ = cheerio.load(trimmed);
      const heading = $("h1, header h1, .tt-title").first().text().trim() || fallbackTitle;
      $("script, style, header, h1").remove();
      const paragraphs: string[] = [];
      $("p").each((_, el) => {
        const line = $(el).text().replace(/\u00a0/g, " ").trim();
        if (line) paragraphs.push(line);
      });
      const text =
        paragraphs.length > 0
          ? paragraphs.join("\n\n")
          : $.root().text().replace(/\r\n/g, "\n").replace(/\n{3,}/g, "\n\n").trim();
      return { title: heading, text };
    }
    return { title: fallbackTitle, text: trimmed };
  }
  if (decrypted && typeof decrypted === "object") {
    const obj = decrypted as Record<string, any>;
    const rawStr = typeof obj.content === "string" ? obj.content : JSON.stringify(obj);
    return extractPlainTextFromDecrypted(rawStr, obj.title || fallbackTitle);
  }
  return { title: fallbackTitle, text: "" };
}
