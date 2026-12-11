/**
 * 总里程排行榜服务端 —— 腾讯云 EdgeOne Pages Functions 版。
 *
 * 为什么有这一版：Cloudflare 的 *.workers.dev 在国内直连、挂代理都连不上
 * （2026-12-11 实测，见上一级 README），而 *.edgeone.app 直连可达（1.9s）。
 * 这一版不需要任何服务器、不需要备案，免费额度对我们这个量级绰绰有余。
 *
 * 端点与另外两个实现完全一致：
 *   POST /submit  { d: 设备随机ID, n: 昵称, k: 里程KM }
 *   GET  /top?n=20&d=<设备ID>
 *   GET  /health
 *
 * 规则也逐条一致（服务端防作弊，改规则不用重发 APK）：
 *   · 里程只增不减（同一设备传更小的值直接忽略，返回榜上那条）
 *   · 单次相比上次最多涨 MAX_JUMP_KM（默认 3000）
 *   · 同一设备每小时最多写 WRITE_PER_HOUR 次（默认 6）
 *   · 昵称限长、去控制字符；里程必须是 0~200 万的数
 *
 * 部署见同目录上一级的 README.md「方案 A」。
 * KV 命名空间绑定的变量名请用 LB（代码也兼容 lb / KV / MY_KV）。
 */

const KV_KEY = "board";
const TOP_DEFAULT = 20;
const TOP_MAX = 100;
const MAX_NICK = 12;
const MAX_JUMP_KM = 3000;
const WRITE_PER_HOUR = 6;
const MAX_ENTRIES = 5000;

const CORS = {
  "access-control-allow-origin": "*",
  "access-control-allow-headers": "content-type",
  "access-control-allow-methods": "GET,POST,OPTIONS",
};

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      ...CORS,
    },
  });
}

/** 拿到 KV 命名空间。EdgeOne 把它挂在 env 上，个别版本注入成全局，两处都试。 */
function kvOf(ctx) {
  const env = (ctx && ctx.env) || {};
  const cands = [
    env.LB,
    env.lb,
    env.KV,
    env.MY_KV,
    typeof globalThis !== "undefined" ? globalThis.LB : null,
    typeof globalThis !== "undefined" ? globalThis.my_kv : null,
  ];
  for (const c of cands) {
    if (c && typeof c.get === "function" && typeof c.put === "function") return c;
  }
  return null;
}

function cleanNick(raw) {
  const s = String(raw ?? "")
    .replace(/[\u0000-\u001f\u007f]/g, " ")
    .replace(/\s+/g, " ")
    .trim();
  if (!s) return "匿名车主";
  // 按码点截断，别把 emoji 劈成半个
  return Array.from(s).slice(0, MAX_NICK).join("");
}

async function loadBoard(kv) {
  const raw = await kv.get(KV_KEY);
  if (!raw) return { rows: {}, updated: 0 };
  try {
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === "object" && parsed.rows) return parsed;
  } catch (_) {}
  return { rows: {}, updated: 0 };
}

async function saveBoard(kv, board) {
  // 只保留前 MAX_ENTRIES 名，防止值无限膨胀。
  const entries = Object.entries(board.rows)
    .sort((a, b) => b[1].k - a[1].k)
    .slice(0, MAX_ENTRIES);
  board.rows = Object.fromEntries(entries);
  board.updated = Date.now();
  await kv.put(KV_KEY, JSON.stringify(board));
}

function rankOf(board, deviceId) {
  const sorted = Object.entries(board.rows).sort((a, b) => b[1].k - a[1].k);
  const idx = sorted.findIndex(([id]) => id === deviceId);
  return idx < 0 ? 0 : idx + 1;
}

async function handleSubmit(request, kv) {
  let body;
  try {
    body = await request.json();
  } catch (_) {
    return json({ ok: false, reason: "报文不是合法 JSON" }, 400);
  }

  const deviceId = String((body && body.d) ?? "").trim();
  if (!/^[A-Za-z0-9]{8,64}$/.test(deviceId)) {
    return json({ ok: false, reason: "设备编号不合法" }, 400);
  }

  const km = Number(body && body.k);
  if (!Number.isFinite(km) || km < 0 || km > 2_000_000) {
    return json({ ok: false, reason: "里程数值不合法" }, 400);
  }

  const nick = cleanNick(body && body.n);
  const board = await loadBoard(kv);
  const now = Date.now();
  const prev = board.rows[deviceId];

  if (prev) {
    // 里程只增不减：传小了的直接忽略，别把榜上那条改小。
    if (km < prev.k) {
      return json({
        ok: true,
        rank: rankOf(board, deviceId),
        total: Object.keys(board.rows).length,
        note: "keep-larger",
      });
    }
    const lastAt = prev.at || 0;
    if (now - lastAt < 3600_000 && (prev.writes || 0) >= WRITE_PER_HOUR) {
      return json({ ok: false, reason: "上传太频繁，请稍后再试" }, 429);
    }
    if (km - prev.k > MAX_JUMP_KM) {
      return json({ ok: false, reason: "里程跳变过大，已忽略" }, 400);
    }
    board.rows[deviceId] = {
      n: nick,
      k: Math.round(km),
      at: now,
      writes: now - lastAt < 3600_000 ? (prev.writes || 0) + 1 : 1,
    };
  } else {
    board.rows[deviceId] = { n: nick, k: Math.round(km), at: now, writes: 1 };
  }

  await saveBoard(kv, board);

  return json({
    ok: true,
    rank: rankOf(board, deviceId),
    total: Object.keys(board.rows).length,
  });
}

async function handleTop(url, kv) {
  const nRaw = Number(url.searchParams.get("n") ?? TOP_DEFAULT);
  const limit = Math.min(
    Math.max(Number.isFinite(nRaw) ? nRaw : TOP_DEFAULT, 1),
    TOP_MAX
  );
  const deviceId = String(url.searchParams.get("d") ?? "").trim();

  const board = await loadBoard(kv);
  const sorted = Object.entries(board.rows).sort((a, b) => b[1].k - a[1].k);

  return json({
    top: sorted.slice(0, limit).map(([, v]) => ({ n: v.n, k: v.k })),
    total: sorted.length,
    myRank: deviceId && board.rows[deviceId] ? rankOf(board, deviceId) : 0,
    updated: board.updated || 0,
  });
}

export async function onRequest(context) {
  const request = context.request;
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";

  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: CORS });
  }

  const kv = kvOf(context);
  if (!kv) {
    // 这一步最容易配错：命名空间建好了但没绑到项目，或者绑定变量名不叫 LB。
    return json(
      {
        ok: false,
        reason: "服务端没有绑定 KV 命名空间（变量名应为 LB）",
      },
      500
    );
  }

  try {
    if (path === "/submit" && request.method === "POST") {
      return await handleSubmit(request, kv);
    }
    if (path === "/top" && request.method === "GET") {
      return await handleTop(url, kv);
    }
    if (path === "/health") {
      return json({
        ok: true,
        service: "psa-mileage-leaderboard",
        runtime: "edgeone-pages",
      });
    }
    return json({ ok: false, reason: "not found" }, 404);
  } catch (e) {
    return json(
      { ok: false, reason: String(e && e.message ? e.message : e) },
      500
    );
  }
}
