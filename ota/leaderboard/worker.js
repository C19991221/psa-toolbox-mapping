/**
 * 总里程排行榜服务端（Cloudflare Worker + KV）。
 *
 * 部署见同目录 README.md。设计上只做三件事：
 *   POST /submit  { d: 设备随机ID, n: 昵称, k: 里程KM, t: 时间戳 }
 *   GET  /top?n=20&d=<设备ID>
 *   GET  /health
 *
 * 防作弊尽量放在服务端，这样改了不用发新版 APK：
 *   · 里程只增不减（同一设备上传更小的里程直接忽略，返回榜上那条）
 *   · 单次相比上次最多涨 MAX_JUMP_KM（默认 3000），更离谱的当脏数据
 *   · 同一设备每小时最多写 WRITE_PER_HOUR 次（默认 6）
 *   · 昵称限长、去控制字符；里程必须是正整数
 */

const KV_KEY = "board";
const TOP_DEFAULT = 20;
const TOP_MAX = 100;
const MAX_NICK = 12;
const MAX_JUMP_KM = 3000;
const WRITE_PER_HOUR = 6;
const MAX_ENTRIES = 5000;

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      "access-control-allow-origin": "*",
      "access-control-allow-headers": "content-type",
      "access-control-allow-methods": "GET,POST,OPTIONS",
    },
  });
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

async function loadBoard(env) {
  const raw = await env.LB.get(KV_KEY);
  if (!raw) return { rows: {}, updated: 0 };
  try {
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === "object" && parsed.rows) return parsed;
  } catch (_) {}
  return { rows: {}, updated: 0 };
}

async function saveBoard(env, board) {
  // 只保留前 MAX_ENTRIES 名，防止 KV 值无限膨胀（KV 单值上限 25MB，够用但没必要留着）。
  const entries = Object.entries(board.rows)
    .sort((a, b) => b[1].k - a[1].k)
    .slice(0, MAX_ENTRIES);
  board.rows = Object.fromEntries(entries);
  board.updated = Date.now();
  await env.LB.put(KV_KEY, JSON.stringify(board));
}

function rankOf(board, deviceId) {
  const sorted = Object.entries(board.rows).sort((a, b) => b[1].k - a[1].k);
  const idx = sorted.findIndex(([id]) => id === deviceId);
  return idx < 0 ? 0 : idx + 1;
}

async function handleSubmit(request, env) {
  let body;
  try {
    body = await request.json();
  } catch (_) {
    return json({ ok: false, reason: "报文不是合法 JSON" }, 400);
  }

  const deviceId = String(body.d ?? "").trim();
  if (!/^[A-Za-z0-9]{8,64}$/.test(deviceId)) {
    return json({ ok: false, reason: "设备编号不合法" }, 400);
  }

  const km = Number(body.k);
  if (!Number.isFinite(km) || km < 0 || km > 2_000_000) {
    return json({ ok: false, reason: "里程数值不合法" }, 400);
  }

  const nick = cleanNick(body.n);
  const board = await loadBoard(env);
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

  await saveBoard(env, board);

  return json({
    ok: true,
    rank: rankOf(board, deviceId),
    total: Object.keys(board.rows).length,
  });
}

async function handleTop(url, env) {
  const nRaw = Number(url.searchParams.get("n") ?? TOP_DEFAULT);
  const limit = Math.min(Math.max(Number.isFinite(nRaw) ? nRaw : TOP_DEFAULT, 1), TOP_MAX);
  const deviceId = String(url.searchParams.get("d") ?? "").trim();

  const board = await loadBoard(env);
  const sorted = Object.entries(board.rows).sort((a, b) => b[1].k - a[1].k);

  return json({
    top: sorted.slice(0, limit).map(([, v]) => ({ n: v.n, k: v.k })),
    total: sorted.length,
    myRank: deviceId && board.rows[deviceId] ? rankOf(board, deviceId) : 0,
    updated: board.updated || 0,
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: {
          "access-control-allow-origin": "*",
          "access-control-allow-headers": "content-type",
          "access-control-allow-methods": "GET,POST,OPTIONS",
        },
      });
    }

    try {
      if (url.pathname === "/submit" && request.method === "POST") {
        return await handleSubmit(request, env);
      }
      if (url.pathname === "/top" && request.method === "GET") {
        return await handleTop(url, env);
      }
      if (url.pathname === "/health") {
        return json({ ok: true, service: "psa-mileage-leaderboard" });
      }
      return json({ ok: false, reason: "not found" }, 404);
    } catch (e) {
      return json({ ok: false, reason: String(e && e.message ? e.message : e) }, 500);
    }
  },
};
