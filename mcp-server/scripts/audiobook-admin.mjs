#!/usr/bin/env node
import http from "node:http";

const SOCKET_PATH = process.env.ADMIN_SOCKET_PATH || "/opt/ai-audiobook/data/admin.sock";

function adminRequest(method, reqPath, body) {
  return new Promise((resolve, reject) => {
    const payload = body ? JSON.stringify(body) : undefined;
    const req = http.request(
      {
        socketPath: SOCKET_PATH,
        path: reqPath,
        method,
        headers: payload
          ? { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(payload) }
          : {},
      },
      (res) => {
        let data = "";
        res.on("data", (chunk) => (data += chunk));
        res.on("end", () => {
          try {
            resolve({ status: res.statusCode || 500, json: JSON.parse(data) });
          } catch {
            resolve({ status: res.statusCode || 500, json: { ok: false, raw: data } });
          }
        });
      }
    );
    req.on("error", (err) => {
      reject(new Error(`无法连接本机管理套接字 (${SOCKET_PATH})，请确认 ai-audiobook-mcp.service 正在运行：${err.message}`));
    });
    if (payload) req.write(payload);
    req.end();
  });
}

function fmtTime(ts) {
  if (!ts) return "-";
  return new Date(ts).toISOString().replace("T", " ").slice(0, 19) + "Z";
}

function printDevices(devices) {
  if (!devices || devices.length === 0) {
    console.log("暂无设备记录。");
    return;
  }
  console.log("状态       | 核对码  | 设备名称 / 型号              | 设备 ID 前缀 | 最近 IP         | 申请时间");
  console.log("-".repeat(100));
  for (const d of devices) {
    const statusLabel = {
      pending: "待审批  ",
      approved: "已同意  ",
      rejected: "已拒绝  ",
      revoked: "已吊销  ",
    }[d.status] || d.status.padEnd(8);
    const name = `${d.deviceName} (${d.model})`.slice(0, 28).padEnd(28);
    console.log(
      `${statusLabel} | ${String(d.pairingCode || "-").padEnd(7)} | ${name} | ${d.deviceId.slice(0, 12)} | ${String(d.lastIp || "-").padEnd(15)} | ${fmtTime(d.requestedAt)}`
    );
  }
}

function usage() {
  console.log(`AI 自由听书 - 本机 SSH 管理员工具 (仅限本机 Unix Socket 访问)

用法:
  audiobook-admin list                       查看所有手机设备及授权状态
  audiobook-admin pending                    仅查看待审批的新手机
  audiobook-admin approve <核对码|设备ID>    同意指定手机使用云端书库功能
  audiobook-admin reject <核对码|设备ID>     拒绝待审批申请
  audiobook-admin revoke <核对码|设备ID>     吊销已授权手机的云端权限（立即生效）
  audiobook-admin storage                    查看 Google Drive 云盘状态与本地缓存占用
  audiobook-admin migrate-gdrive             将本地已有小说全部迁移上传至 Google Drive
  audiobook-admin prune-cache                手动触发本地热缓存 LRU 清理
  audiobook-admin check-update               检查 GitHub 最新 Release 版本
  audiobook-admin push-update [更新说明]     向所有在线手机立即推送应用更新弹窗`);
}

(async () => {
  const [cmd, arg] = process.argv.slice(2);
  if (!cmd || cmd === "-h" || cmd === "--help") {
    usage();
    process.exit(0);
  }

  switch (cmd) {
    case "list": {
      const { json } = await adminRequest("GET", "/devices?status=all");
      printDevices(json.devices);
      break;
    }
    case "pending": {
      const { json } = await adminRequest("GET", "/devices?status=pending");
      printDevices(json.devices);
      break;
    }
    case "approve": {
      if (!arg) {
        console.error("请提供 6 位核对码或设备 ID，例如: audiobook-admin approve 123456");
        process.exit(1);
      }
      const { json } = await adminRequest("POST", "/devices/approve", { id: arg });
      if (!json.ok) {
        console.error("审批失败:", json.error);
        process.exit(1);
      }
      console.log(`✅ 已同意设备接入云端书库: ${json.device.deviceName} (${json.device.deviceId})`);
      break;
    }
    case "reject": {
      if (!arg) {
        console.error("请提供 6 位核对码或设备 ID");
        process.exit(1);
      }
      const { json } = await adminRequest("POST", "/devices/reject", { id: arg });
      if (!json.ok) {
        console.error("操作失败:", json.error);
        process.exit(1);
      }
      console.log(`⛔ 已拒绝设备申请: ${json.device.deviceName} (${json.device.deviceId})`);
      break;
    }
    case "revoke": {
      if (!arg) {
        console.error("请提供 6 位核对码或设备 ID");
        process.exit(1);
      }
      const { json } = await adminRequest("POST", "/devices/revoke", { id: arg });
      if (!json.ok) {
        console.error("吊销失败:", json.error);
        process.exit(1);
      }
      console.log(`🔒 已立即吊销设备云端权限: ${json.device.deviceName} (${json.device.deviceId})`);
      break;
    }
    case "storage": {
      const { json } = await adminRequest("GET", "/storage");
      const s = json.storage;
      console.log("=== 云端存储与本地缓存状态 ===");
      console.log(`Google Drive 远程目录 : ${s.remote || "(未配置)"}`);
      console.log(`rclone 授权状态       : ${s.configured ? "✅ 已连接可用" : "⚠️ 尚未完成 rclone 授权"}`);
      console.log(`书架总书籍            : ${s.totalBooks} 本`);
      console.log(`已存 Google Drive     : ${s.cloudBackedBooks} 本（其中本地热缓存 ${s.localCachedCloudBooks} 本）`);
      console.log(`仅存本地磁盘          : ${s.localOnlyBooks} 本`);
      console.log(
        `本地热缓存占用        : ${(s.localCacheBytes / 1024 / 1024).toFixed(2)} MB / ${(s.localCacheMaxBytes / 1024 / 1024).toFixed(0)} MB`
      );
      break;
    }
    case "migrate-gdrive": {
      console.log("正在将本地书籍迁移上传至 Google Drive…");
      const { json } = await adminRequest("POST", "/storage/migrate");
      if (!json.ok) {
        console.error("迁移失败:", json.error);
        process.exit(1);
      }
      console.log(`✅ 迁移完成：上传 ${json.uploaded} 本，跳过 ${json.skipped} 本，失败 ${json.failed} 本，清理本地缓存 ${json.prunedCount} 本`);
      break;
    }
    case "prune-cache": {
      const { json } = await adminRequest("POST", "/storage/prune");
      console.log(
        `✅ 缓存清理完成：释放 ${json.evictedCount} 本本地副本，当前占用 ${(json.currentBytes / 1024 / 1024).toFixed(2)} MB / ${(json.maxBytes / 1024 / 1024).toFixed(0)} MB`
      );
      break;
    }
    case "check-update": {
      const { json } = await adminRequest("GET", "/update/latest");
      if (!json.ok) {
        console.error("检查失败:", json.error);
        process.exit(1);
      }
      if (!json.release) {
        console.log("GitHub 仓库尚未发布任何 Release。");
      } else {
        const r = json.release;
        console.log(`最新版本: ${r.tagName} (versionCode=${r.versionCode})`);
        console.log(`APK 文件: ${r.apkName || "(未附带 APK)"} (${(r.apkSizeBytes / 1024 / 1024).toFixed(2)} MB)`);
        console.log(`发布时间: ${r.publishedAt}`);
      }
      break;
    }
    case "push-update": {
      const notes = process.argv.slice(3).join(" ").trim() || undefined;
      const { json } = await adminRequest("POST", "/update/push", { notes });
      if (!json.ok) {
        console.error("推送更新失败:", json.error);
        process.exit(1);
      }
      console.log(
        `🚀 已向 ${json.onlineDevices} 台在线设备推送版本 ${json.release.tagName} (code=${json.release.versionCode}) 更新通知！`
      );
      break;
    }
    default:
      usage();
      process.exit(1);
  }
})().catch((err) => {
  console.error("错误:", err.message);
  process.exit(1);
});
