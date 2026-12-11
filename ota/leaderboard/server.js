#!/usr/bin/env node
/**
 * 总里程排行榜服务端 —— 纯 Node.js 版（无依赖，单文件）。
 *
 * 为什么有这个：Cloudflare 的 `*.workers.dev` 在国内**连不上**
 * （2026-12-11 实测：本机直连与走代理都是 `000` 超时，而 `raw.githubusercontent.com`
 * 走代理 855ms、直连 200）。车机走的是国内 4G，用 workers.dev 等于功能摆设。
 * 所以这里给一份能跑在**任意国内 VPS / 家里小主机 / 树莓派**上的实现，
 * 逻辑与 `worker.js` 完全一致，只是把 KV 换成磁盘上的一个 JSON 文件。
 *
 * 用法：
 *   node server.js --port 8080 --data ./board.json
 *   或  PORT=8080 DATA=./board.json node server.js
 *
 * 建议放在 nginx / caddy 后面走 HTTPS —— Android 9 起默认禁止明文 HTTP。
 */

const http = require("http");
const fs = require("fs");
const path = require("path");

// ── 参数 ────────────────────────────────────────────────────────────────
function arg(name, fallback) {
  const idx = process.argv.indexOf("--" + name);
  if (idx > 0 && process.argv[idx + 1]) return process.argv[idx + 1];
  return fallback;
}
const PORT = Number(arg("port", process.env.PORT || 8080));
const DATA_FILE = path.resolve(arg("data", process.env.DATA || "./board.json"));

// ── 与 worker.js 保持一致的规则常量 ─────────────────────────────────────
const TOP_DEFAULT = 20;
const TOP_MAX = 100;
const MAX_NICK = 12;
const MAX_JUMP_KM = 3000;
const WRITE_PER_HOUR = 6;
const MAX_ENTRIES = 5000;

// ── 存储（单文件 JSON） ────────────────────────────────────────────────
let board = { rows: {}, updated: 0 };

function loadBoard() {
  try {
    const raw = fs.readFileSync(DATA_FILE, "utf8");
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === "object" && parsed.rows) board = parsed;
  } catch (e) {
    if (e.code !== "ENOENT") console.warn("[lb] 读取失败，按空榜启动：", e.message);
  }
}

/** 先写临时文件再 rename —— 断电/崩溃不会留下半个 JSON 把榜弄坏。 */
function saveBoard() {
  const entries = Object.entries(board.rows)
    .sort((a, b) => b[1].k - a[1].k)
    .slice(0, MAX_ENTRIES);
  board.rows = Object.fromEntries(entries);
  board.updated = Date.now();
  const tmp = DATA_FILE + ".tmp";
  fs.writeFileSync(tmp, JSON.stringify(board));
  fs.renameSync(tmp, DATA_FILE);
}

// ── 工具 ───────────────────────────────────────────────────────────────
function cleanNick(raw) {
  const s = String(raw == null ? "" : raw)
    .replace(/[\u0000-\u001f\u007f]/g, " ")
    .replace(/\s+/g, " ")
    .trim();
  if (!s) return "匿名车主";
  return Array.from(s).slice(0, MAX_NICK).join("");
}

function rankOf(deviceId) {
  const sorted = Object.entries(board.rows).sort((a, b) => b[1].k - a[1].k);
  const idx = sorted.findIndex(([id]) => id === deviceId);
  return idx < 0 ? 0 : idx + 1;
}

function send(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(body),
    "cache-control": "no-store",
    "access-control-allow-origin": "*",
    "access-control-allow-headers": "content-type",
    "access-control-allow-methods": "GET,POST,OPTIONS",
  });
  res.end(body);
}

function readJson(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on("data", (c) => {
      size += c.length;
      if (size > 64 * 1024) {
        reject(new Error("报文过大"));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on("end", () => {
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString("utf8")));
      } catch (e) {
        reject(new Error("报文不是合法 JSON"));
      }
    });
    req.on("error", reject);
  });
}

// ── 业务 ───────────────────────────────────────────────────────────────
function handleSubmit(body, res) {
  const deviceId = String(body.d || "").trim();
  if (!/^[A-Za-z0-9]{8,64}$/.test(deviceId)) {
    return send(res, 400, { ok: false, reason: "设备编号不合法" });
  }

  const km = Number(body.k);
  if (!Number.isFinite(km) || km < 0 || km > 2000000) {
    return send(res, 400, { ok: false, reason: "里程数值不合法" });
  }

  const nick = cleanNick(body.n);
  const now = Date.now();
  const prev = board.rows[deviceId];

  if (prev) {
    if (km < prev.k) {
      return send(res, 200, {
        ok: true,
        rank: rankOf(deviceId),
        total: Object.keys(board.rows).length,
        note: "keep-larger",
      });
    }
    const lastAt = prev.at || 0;
    const withinHour = now - lastAt < 3600000;
    if (withinHour && (prev.writes || 0) >= WRITE_PER_HOUR) {
      return send(res, 429, { ok: false, reason: "上传太频繁，请稍后再试" });
    }
    if (km - prev.k > MAX_JUMP_KM) {
      return send(res, 400, { ok: false, reason: "里程跳变过大，已忽略" });
    }
    board.rows[deviceId] = {
      n: nick,
      k: Math.round(km),
      at: now,
      writes: withinHour ? (prev.writes || 0) + 1 : 1,
    };
  } else {
    board.rows[deviceId] = { n: nick, k: Math.round(km), at: now, writes: 1 };
  }

  saveBoard();
  send(res, 200, {
    ok: true,
    rank: rankOf(deviceId),
    total: Object.keys(board.rows).length,
  });
}

function handleTop(url, res) {
  const nRaw = Number(url.searchParams.get("n") || TOP_DEFAULT);
  const limit = Math.min(Math.max(Number.isFinite(nRaw) ? nRaw : TOP_DEFAULT, 1), TOP_MAX);
  const deviceId = String(url.searchParams.get("d") || "").trim();

  const sorted = Object.entries(board.rows).sort((a, b) => b[1].k - a[1].k);
  send(res, 200, {
    top: sorted.slice(0, limit).map(([, v]) => ({ n: v.n, k: v.k })),
    total: sorted.length,
    myRank: deviceId && board.rows[deviceId] ? rankOf(deviceId) : 0,
    updated: board.updated || 0,
  });
}

// ── 入口 ───────────────────────────────────────────────────────────────
loadBoard();

http
  .createServer(async (req, res) => {
    const url = new URL(req.url, "http://localhost");

    if (req.method === "OPTIONS") {
      res.writeHead(204, {
        "access-control-allow-origin": "*",
        "access-control-allow-headers": "content-type",
        "access-control-allow-methods": "GET,POST,OPTIONS",
      });
      return res.end();
    }

    try {
      if (url.pathname === "/submit" && req.method === "POST") {
        return handleSubmit(await readJson(req), res);
      }
      if (url.pathname === "/top" && req.method === "GET") {
        return handleTop(url, res);
      }
      if (url.pathname === "/health") {
        return send(res, 200, { ok: true, service: "psa-mileage-leaderboard", entries: Object.keys(board.rows).length });
      }
      return send(res, 404, { ok: false, reason: "not found" });
    } catch (e) {
      return send(res, 500, { ok: false, reason: String((e && e.message) || e) });
    }
  })
  .listen(PORT, () => {
    console.log(`[lb] listening on :${PORT}, data=${DATA_FILE}, entries=${Object.keys(board.rows).length}`);
  });
