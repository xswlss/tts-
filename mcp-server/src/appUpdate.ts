import { EventEmitter } from "node:events";

export interface AppReleaseInfo {
  repo: string;
  tagName: string;
  versionName: string;
  versionCode: number;
  releaseNotes: string;
  publishedAt: string;
  htmlUrl: string;
  apkName: string;
  apkUrl: string;
  apkSizeBytes: number;
  proxyDownloadPath: string;
}

export function parseVersionCode(versionName: string, body?: string): number {
  if (body) {
    const m = body.match(/versionCode\s*[:=]\s*(\d+)/i);
    if (m?.[1]) {
      const n = Number(m[1]);
      if (Number.isFinite(n) && n > 0) return n;
    }
  }
  const clean = versionName.trim().replace(/^v/i, "");
  const parts = clean.split(".").map((p) => Number(p.replace(/[^0-9].*$/, "")) || 0);
  const major = parts[0] ?? 0;
  const minor = parts[1] ?? 0;
  const patch = parts[2] ?? 0;
  return major * 10000 + minor * 100 + patch;
}

export class AppUpdateManager {
  private readonly repo: string;
  private readonly githubToken: string;
  private readonly events = new EventEmitter();
  private cachedRelease: { fetchedAt: number; data: AppReleaseInfo | null } = {
    fetchedAt: 0,
    data: null,
  };
  private lastBroadcastVersionCode = 0;
  private pollTimer?: NodeJS.Timeout;

  constructor(repo?: string, githubToken?: string) {
    this.repo = (repo ?? "xswlss/tts-").trim();
    this.githubToken = (githubToken ?? "").trim();
    this.events.setMaxListeners(100);
  }

  onUpdateAvailable(listener: (release: AppReleaseInfo) => void): () => void {
    this.events.on("app_update", listener);
    return () => {
      this.events.off("app_update", listener);
    };
  }

  startBackgroundWatcher(intervalMs = 15 * 60 * 1000): void {
    if (this.pollTimer) return;
    // Initial check 10s after boot (does not broadcast on cold boot)
    setTimeout(() => {
      this.fetchLatestRelease(true)
        .then((rel) => {
          if (rel) this.lastBroadcastVersionCode = rel.versionCode;
        })
        .catch(() => {});
    }, 10_000);

    this.pollTimer = setInterval(async () => {
      try {
        const rel = await this.fetchLatestRelease(true);
        if (rel && rel.versionCode > this.lastBroadcastVersionCode) {
          this.lastBroadcastVersionCode = rel.versionCode;
          console.log(`[AppUpdate] Detected new GitHub Release ${rel.tagName} (code=${rel.versionCode}), pushing SSE update!`);
          this.events.emit("app_update", rel);
        }
      } catch {
        // ignore transient GitHub API errors
      }
    }, intervalMs);
  }

  async fetchLatestRelease(forceRefresh = false): Promise<AppReleaseInfo | null> {
    const now = Date.now();
    if (!forceRefresh && now - this.cachedRelease.fetchedAt < 5 * 60 * 1000) {
      return this.cachedRelease.data;
    }

    const headers: Record<string, string> = {
      Accept: "application/vnd.github+json",
      "User-Agent": "ai-free-audiobook-mcp-server/2.1",
    };
    if (this.githubToken) {
      headers.Authorization = `Bearer ${this.githubToken}`;
    }

    const resp = await fetch(`https://api.github.com/repos/${this.repo}/releases/latest`, {
      headers,
      signal: AbortSignal.timeout(15_000),
    });

    if (resp.status === 404) {
      this.cachedRelease = { fetchedAt: now, data: null };
      return null;
    }
    if (!resp.ok) {
      throw new Error(`GitHub Releases API HTTP ${resp.status}`);
    }

    const json = (await resp.json()) as any;
    const tagName = String(json.tag_name ?? "").trim();
    const versionName = tagName.replace(/^v/i, "") || String(json.name ?? "").replace(/^v/i, "").trim();
    const releaseNotes = String(json.body ?? "").trim();
    const versionCode = parseVersionCode(versionName, releaseNotes);
    const assets = Array.isArray(json.assets) ? json.assets : [];
    const apkAsset =
      assets.find((a: any) => typeof a?.name === "string" && a.name.toLowerCase().endsWith(".apk")) ?? null;

    const info: AppReleaseInfo = {
      repo: this.repo,
      tagName: tagName || `v${versionName}`,
      versionName,
      versionCode,
      releaseNotes: releaseNotes || "修复已知问题并优化阅读与云端同步体验",
      publishedAt: String(json.published_at ?? ""),
      htmlUrl: String(json.html_url ?? `https://github.com/${this.repo}/releases`),
      apkName: apkAsset ? String(apkAsset.name) : "",
      apkUrl: apkAsset ? String(apkAsset.browser_download_url) : "",
      apkSizeBytes: apkAsset ? Number(apkAsset.size) || 0 : 0,
      proxyDownloadPath: "/api/app/download",
    };

    this.cachedRelease = { fetchedAt: now, data: info };
    return info;
  }

  async pushUpdateNow(customNotes?: string): Promise<AppReleaseInfo> {
    const rel = await this.fetchLatestRelease(true);
    if (!rel) {
      throw new Error(`GitHub 仓库 ${this.repo} 尚未发布任何 Release，请先推送代码等待 Actions 自动生成 Release`);
    }
    const pushed: AppReleaseInfo = customNotes?.trim()
      ? { ...rel, releaseNotes: customNotes.trim() }
      : rel;
    this.cachedRelease = { fetchedAt: Date.now(), data: pushed };
    this.lastBroadcastVersionCode = pushed.versionCode;
    this.events.emit("app_update", pushed);
    return pushed;
  }
}
