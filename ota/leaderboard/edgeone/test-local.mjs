/**
 * 本地自测：用内存版 KV 跑 EdgeOne Pages Functions 那份实现。
 *
 * 跑法（在 ota/leaderboard/edgeone 目录）：
 *   node test-local.mjs
 *
 * 它把 functions/[[default]].js 改名为 .mjs 临时副本后 import，
 * 然后把 server.js / worker.js 的同一批用例跑一遍，确认三份实现行为一致。
 */
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import { pathToFileURL } from "node:url";

const here = path.dirname(
  decodeURIComponent(new URL(import.meta.url).pathname).replace(/^\/([A-Za-z]:)/, "$1")
);
const srcFile = path.join(here, "functions", "[[default]].js");
const tmpFile = path.join(os.tmpdir(), "eo-fn-" + process.pid + ".mjs");
fs.copyFileSync(srcFile, tmpFile);
const mod = await import(pathToFileURL(tmpFile).href);

/** 内存版命名空间，行为与 EdgeOne KV 的 get/put 子集一致 */
function memKv() {
  const m = new Map();
  return {
    async get(k) {
      return m.has(k) ? m.get(k) : null;
    },
    async put(k, v) {
      m.set(k, String(v));
    },
    _dump() {
      return m;
    },
  };
}

let pass = 0;
let fail = 0;
function ok(name, cond, extra) {
  if (cond) {
    pass++;
    console.log("  PASS  " + name);
  } else {
    fail++;
    console.log("  FAIL  " + name + (extra ? "  -> " + JSON.stringify(extra) : ""));
  }
}

/** 造一个 onRequest 的 context */
function ctx(kv, method, pathWithQuery, body) {
  const url = "https://demo.edgeone.app" + pathWithQuery;
  const init = { method };
  if (body !== undefined) {
    init.body = typeof body === "string" ? body : JSON.stringify(body);
    init.headers = { "content-type": "application/json" };
  }
  return { request: new Request(url, init), env: { LB: kv }, params: {} };
}

async function call(kv, method, p, body) {
  const res = await mod.onRequest(ctx(kv, method, p, body));
  const text = await res.text();
  let parsed = null;
  try {
    parsed = JSON.parse(text);
  } catch (_) {}
  return { status: res.status, body: parsed, raw: text };
}

console.log("== EdgeOne Pages Functions / 排行榜自测 ==");

const kv = memKv();

let r = await call(kv, "GET", "/health");
ok("health 200 且 ok=true", r.status === 200 && r.body && r.body.ok === true, r);

r = await call(kv, "POST", "/submit", { d: "aaaa1111bbbb2222", n: "老王", k: 12345 });
ok("首次提交 rank=1", r.status === 200 && r.body.ok === true && r.body.rank === 1, r);

r = await call(kv, "POST", "/submit", { d: "cccc3333dddd4444", n: "小李", k: 999 });
ok("第二人 rank=2", r.body && r.body.rank === 2 && r.body.total === 2, r);

r = await call(kv, "GET", "/top?n=20&d=aaaa1111bbbb2222");
ok(
  "榜单按里程降序",
  r.body && r.body.top && r.body.top[0].n === "老王" && r.body.top[1].n === "小李",
  r.body
);
ok("myRank=1", r.body && r.body.myRank === 1, r.body);

r = await call(kv, "POST", "/submit", { d: "aaaa1111bbbb2222", n: "老王", k: 100 });
ok("传更小的里程 → keep-larger", r.body && r.body.ok === true && r.body.note === "keep-larger", r);

r = await call(kv, "GET", "/top?n=5");
ok("榜上仍是 12345", r.body && r.body.top[0].k === 12345, r.body);

r = await call(kv, "POST", "/submit", { d: "aaaa1111bbbb2222", n: "老王", k: 999999 });
ok("跳变过大被拒", r.body && r.body.ok === false && /跳变/.test(r.body.reason), r);

r = await call(kv, "POST", "/submit", { d: "x", n: "a", k: 1 });
ok("设备编号太短被拒", r.status === 400 && r.body.reason === "设备编号不合法", r);

r = await call(kv, "POST", "/submit", "not-json");
ok("坏 JSON 被拒", r.status === 400 && r.body.reason === "报文不是合法 JSON", r);

r = await call(kv, "POST", "/submit", { d: "bbbb2222cccc3333", n: "   ", k: 5 });
ok("空昵称回落匿名车主", r.body && r.body.ok === true, r);

r = await call(kv, "GET", "/top?n=50");
const anon = r.body.top.find((x) => x.k === 5);
ok("匿名车主在榜上", !!anon && anon.n === "匿名车主", anon);

// 频率限制：同一设备第 7 次应被拒
for (let i = 0; i < 6; i++) {
  await call(kv, "POST", "/submit", { d: "eeee5555ffff6666", n: "频率", k: 100 + i });
}
r = await call(kv, "POST", "/submit", { d: "eeee5555ffff6666", n: "频率", k: 200 });
ok("第 7 次上传被限流", r.status === 429 && /频繁/.test(r.body.reason), r);

r = await call(kv, "GET", "/nope");
ok("未知路径 404", r.status === 404 && r.body.reason === "not found", r);

// 官方文档说 KV 是「绑定时起的全局变量名」（模板里叫 my_kv），不在 context.env 上。
// 这里把内存 KV 挂到 globalThis 上，确认那条注入方式也能拿到，且 /health 会报出来。
const gKv = memKv();
globalThis.my_kv = gKv;
const resGlobal = await mod.onRequest({
  request: new Request("https://demo.edgeone.app/health"),
  env: {},
  params: {},
});
const globalBody = JSON.parse(await resGlobal.text());
ok(
  "KV 挂全局变量（my_kv）也能认",
  resGlobal.status === 200 && globalBody.ok === true && globalBody.kv === "globalThis.my_kv",
  globalBody
);
delete globalThis.my_kv;

// 未绑定 KV 时的报错
const resNoKv = await mod.onRequest({
  request: new Request("https://demo.edgeone.app/health"),
  env: {},
  params: {},
});
const noKvBody = JSON.parse(await resNoKv.text());
ok("未绑 KV 时 500 且提示变量名", resNoKv.status === 500 && /LB/.test(noKvBody.reason), noKvBody);
ok("未绑 KV 时回 hint", typeof noKvBody.hint === "string" && /KV Storage/.test(noKvBody.hint), noKvBody);

// 落盘内容形状与 node 版一致
const board = JSON.parse(kv._dump().get("board"));
const keys = Object.keys(board.rows);
ok("board 有 rows/updated", !!board.rows && typeof board.updated === "number", Object.keys(board));
ok("每条只有 n/k/at/writes", keys.every((id) => {
  const v = board.rows[id];
  return Object.keys(v).sort().join(",") === "at,k,n,writes";
}), board.rows[keys[0]]);

fs.unlinkSync(tmpFile);

console.log("");
console.log(`结果：PASS ${pass} / FAIL ${fail}`);
process.exit(fail === 0 ? 0 : 1);
