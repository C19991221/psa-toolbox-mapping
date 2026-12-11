# 总里程排行榜服务端（可选）

工具箱里「诊断 → 实际总里程 → 总里程排行榜」用的后端。

**不部署也完全没问题**：APK 里 `LB_BASE` 是空串时，这一整块界面不显示，其余功能不受影响。

目录里有三个等价实现，**接口与规则完全一致**（`/submit` `/top` `/health`，同样的限流与跳变判定），选一个：

| 文件 | 跑在哪 | 什么时候选它 |
|---|---|---|
| `edgeone/functions/[[default]].js` | 腾讯云 EdgeOne Pages Functions + KV（免费额度） | **★ 推荐 ★** —— 免服务器、免备案，国内直连可达 |
| `server.js` | 任意国内 VPS / 家里小主机 / 树莓派（Node ≥ 18，零依赖） | 手里已经有服务器时；或想完全自控数据 |
| `worker.js` | Cloudflare Workers + KV | 仅当你的网络能通 `*.workers.dev`（我们的实测是不能） |

## ★ 后端连通性实测（2026-12-11）★

```
curl --noproxy '*' https://workers.dev                                  → 000（超时 12s）
curl        https://workers.dev                                          → 000（走 127.0.0.1:7897 代理，超时 15s）
curl --noproxy '*' https://example.vercel.app                            → 000（超时 12s）
curl --noproxy '*' https://functions-kv.edgeone.app                      → 404（1.96s，域名通、只是路径不存在）
curl --noproxy '*' https://raw.githubusercontent.com/…/lasted_version    → 200（3.4s）
curl        https://raw.githubusercontent.com/…/lasted_version           → 200（0.86s，走代理）
```

`*.workers.dev` 与 `*.vercel.app` 在本机**直连与代理都不通**，车机走国内 4G 只会更差；
`*.edgeone.app` 直连 1.9 秒可达 ⇒ **默认方案定为 EdgeOne Pages**。

## 它存什么

每条记录只有四个字段，都跟车本身无关：

| 字段 | 含义 |
|---|---|
| `d` | 本机随机编号（APK 装机时生成的 UUID，重装就换，不是车架号也不是 ANDROID_ID） |
| `n` | 用户自己填的昵称（最多 12 字） |
| `k` | 总里程（KM，整数） |
| `at` | 最后上传时间 |

不上传车架号、位置、账号、账号绑定信息。

---

# 方案 A（推荐）：EdgeOne Pages Functions

目录：`edgeone/`。**不用服务器、不用备案、不用信用卡**，免费额度（2026-12-11 查自 `pages.edgeone.ai/pricing`）：
Edge Functions 300 万次调用/月、CPU 300 万 ms/月、KV 存储 1 GB、Blob 简单操作 100 万次/月。

## A-1 建项目

1. 打开 <https://edgeone.ai/register> 注册（腾讯云账号可直接登录），进 **Makers / Pages** 控制台。
2. **KV Storage** → 新建命名空间，名字随意（例如 `psa-lb`）。
3. 建 **Pages 项目** → 选「直接上传」或「导入 Git 仓库」（`10_工具箱源码` 这个仓库就行，构建输出目录填 `ota/leaderboard/edgeone`）。
   - 「直接上传」可以直接传 `05_产物\_排行榜服务端\leaderboard-edgeone.zip`（就是 `edgeone/` 目录打成的包，里面只有
     `functions/[[default]].js` 与 `test-local.mjs`，后者不会被当函数）。
4. 项目设置 → **KV 绑定**：把第 2 步的命名空间绑进来，**变量名填 `LB`**。
   代码按 `env.LB` → `env.lb` → `env.KV` → `env.MY_KV` → `globalThis.LB` → `globalThis.lb` → `globalThis.my_kv`
   顺序找第一个带 `get`/`put` 的对象，所以绑成这七个名字里的任何一个都能用。
   > EdgeOne 的 Edge Functions 文档说 KV 是**绑定时自己起名的全局变量**（官方模板叫 `my_kv`），
   > 不在 `context.env` 上；Pages Functions 则常见挂在 `env` 上。两种都试，实测哪个生效会由 `/health` 报出来。
5. 部署。项目域名形如 `https://<项目名>.edgeone.app`。

> 目录结构必须是 `functions/[[default]].js` —— `[[default]]` 是 EdgeOne 的**多级通配路由**
> （官方文档 `makers-edge-functions` 原文：*Catches all unmatched routes*），
> 这样 `/submit`、`/top`、`/health` 才都进同一个函数。路由大小写敏感，路径末尾斜杠可有可无。

## A-2 自检

```powershell
curl.exe --noproxy '*' https://<项目名>.edgeone.app/health
# {"ok":true,"service":"psa-mileage-leaderboard","runtime":"edgeone-pages","kv":"env.LB"}
# 末尾 kv 是实际命中的绑定名，部署后第一眼看这个就知道 KV 认没认上。

curl.exe --noproxy '*' -X POST -H "content-type: application/json" `
  -d '{\"d\":\"testdevice0001\",\"n\":\"测试\",\"k\":123}' `
  https://<项目名>.edgeone.app/submit
# {"ok":true,"rank":1,"total":1}

curl.exe --noproxy '*' "https://<项目名>.edgeone.app/top?n=20&d=testdevice0001"
# {"top":[{"n":"测试","k":123}],"total":1,"myRank":1,"updated":...}
```

如果 `/health` 回了 HTTP 500 且 `reason` 是「服务端没有绑定 KV 命名空间（变量名应为 LB）」，
就是第 4 步没做或变量名不在这七个里；响应里的 `found` 会列出**运行时实际存在**的候选名，
`hint` 给出下一步操作。

## A-3 本地先跑一遍（不联网也能验）

```bash
cd ota/leaderboard/edgeone
node test-local.mjs      # 内存 KV 下跑 19 条用例
# 结果：PASS 19 / FAIL 0
```

## A-4 换成自有域名（可选）

Pages 项目设置 → 域名管理 → 添加自定义域名 → 按提示加 CNAME。免费版带托管证书。
换域名后 APK 里的 `psa.lbBase` 要跟着改并**重新出包**（地址是编译期常量）。

---

# 方案 B：自己的服务器（`server.js`）

```bash
# 1. 把 server.js 拷到服务器
scp server.js root@your-vps:/opt/psa-lb/

# 2. 跑起来（零依赖，Node 18+ 即可；数据存成单个 JSON）
node /opt/psa-lb/server.js --port 8080 --data /opt/psa-lb/board.json

# 3. 自检
curl http://127.0.0.1:8080/health
# {"ok":true,"service":"psa-mileage-leaderboard","entries":0}
```

**必须套 HTTPS**（Android 9 起默认禁止明文 HTTP）。nginx 反向代理示例：

```nginx
server {
    listen 443 ssl http2;
    server_name lb.example.com;
    ssl_certificate     /etc/letsencrypt/live/lb.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/lb.example.com/privkey.pem;

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
    }
}
```

要开机自启就写个 systemd unit：

```ini
[Unit]
Description=PSA mileage leaderboard
After=network.target

[Service]
ExecStart=/usr/bin/node /opt/psa-lb/server.js --port 8080 --data /opt/psa-lb/board.json
Restart=always

[Install]
WantedBy=multi-user.target
```

**备份**就是拷走 `board.json` 一个文件；**删刷榜的**就是编辑它（键是设备编号）。

> `board.json` 从 corpus 里看不出是谁 —— 里面只有随机编号、昵称、里程。

---

# 方案 C：Cloudflare Workers（`worker.js`）

> 仅在本机/车机能通 `*.workers.dev` 时有意义，见上文实测。

```powershell
npm i -g wrangler
wrangler login
wrangler kv namespace create LB     # 记下返回的 id

@'
name = "psa-mileage-leaderboard"
main = "worker.js"
compatibility_date = "2025-01-01"

[[kv_namespaces]]
binding = "LB"
id = "<上一步返回的 id>"
'@ | Set-Content -Encoding utf8 wrangler.toml

wrangler deploy
curl.exe --noproxy '*' https://psa-mileage-leaderboard.<子域>.workers.dev/health
```

---

在 `10_工具箱源码\local.properties` 里加一行（**不要提交**，已在 `.gitignore`）：

```properties
psa.lbBase=https://psa-mileage-leaderboard.<子域>.workers.dev
```

也可以构建时传：`-Ppsa.lbBase=...`，或环境变量 `PSA_LB_BASE`。
然后 `gradlew :app:assembleRelease` 重新出包 —— 这个地址是**编译期常量**，换地址必须重新出包。

## 接口

### `POST /submit`

```json
{"d":"a1b2c3d4e5f6...","n":"车主1","k":12345,"t":1765500000}
```

成功：`{"ok":true,"rank":3,"total":128}`

失败一律 `{"ok":false,"reason":"中文原因"}`，客户端把 reason 直接显示出来。

### `GET /top?n=20&d=<设备ID>`

```json
{"top":[{"n":"车主1","k":123456}],"total":128,"myRank":3,"updated":1765500000000}
```

`d` 可以不带，那就没有 `myRank`（返回 0）。

### `GET /health`

存活检查。

## 服务端防作弊（改这里不用发新版 APK）

| 规则 | 值 | 行为 |
|---|---|---|
| 里程只增不减 | — | 传了更小的里程，榜上那条**不动**，返回 `note:"keep-larger"` |
| 单次跳变上限 | `MAX_JUMP_KM = 3000` | 一次涨超过 3000 KM 当脏数据丢弃（跑长途一天也到不了） |
| 同设备频率 | `WRITE_PER_HOUR = 6` | 1 小时内第 7 次直接 429 |
| 昵称 | `MAX_NICK = 12` | 按码点截断（不劈 emoji），控制字符换成空格 |
| 榜单容量 | `MAX_ENTRIES = 5000` | 只保留前 5000 名，防止 KV 值无限膨胀 |

**这些是"防手滑"级别的，不是防恶意**：设备编号是客户端生成的，改 APK 就能伪造。
如果要真防，可以加人机校验或在服务端加一个需要登录的校验 —— 但那样就得收集账号，跟现在"不传任何身份信息"的取舍冲突，所以先不做。

## 改数据

**EdgeOne**：控制台 → KV Storage → 命名空间 → 键 `board` → 直接编辑 JSON，删掉对应 device id 那一条。

**Cloudflare**：

```powershell
wrangler kv key get board --namespace-id <id> --remote
```

**自备服务器**：直接编辑 `board.json` 再重启进程（或不管，下次 `saveBoard` 会覆盖成内存里的版本）。
