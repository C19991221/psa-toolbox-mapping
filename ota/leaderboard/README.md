# 总里程排行榜服务端（可选）

工具箱里「诊断 → 实际总里程 → 总里程排行榜」用的后端。

**不部署也完全没问题**：APK 里 `LB_BASE` 是空串时，这一整块界面不显示，其余功能不受影响。

目录里有两个等价实现，**逻辑与规则完全一致**，选一个：

| 文件 | 跑在哪 | 什么时候选它 |
|---|---|---|
| `server.js` | 任意国内 VPS / 家里小主机 / 树莓派（Node ≥ 18，零依赖） | **推荐** —— 见下方「为什么默认不是 Cloudflare」 |
| `worker.js` | Cloudflare Workers + KV（免费额度） | 有海外出口、或就想用 Cloudflare 时 |

## ★ 为什么默认不是 Cloudflare（2026-12-11 实测）★

```
curl --noproxy '*' https://workers.dev                                  → 000（超时 12s）
curl        https://workers.dev                                          → 000（走 127.0.0.1:7897 代理，超时 15s）
curl --noproxy '*' https://example.vercel.app                            → 000（超时 12s）
curl --noproxy '*' https://raw.githubusercontent.com/…/lasted_version    → 200（3.4s）
curl        https://raw.githubusercontent.com/…/lasted_version           → 200（0.86s，走代理）
```

`*.workers.dev` 是本机**直连与代理都不通**的域名，车机走国内 4G 只会更差
⇒ 用 Cloudflare 部署等于功能摆设。所以 **`server.js` 是默认方案**。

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

# 方案 A（推荐）：`server.js`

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

# 方案 B：Cloudflare Workers（`worker.js`）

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
如果要真防，可以加 Cloudflare Turnstile 或者在 Worker 里接一个需要登录的校验 —— 但那样就得收集账号，跟现在"不传任何身份信息"的取舍冲突，所以先不做。

## 改数据

```powershell
# 看当前库
wrangler kv key get board --namespace-id <id> --remote
```

删某个刷榜的：

```powershell
# 直接在 Cloudflare 控制台 KV 里编辑这个 JSON，删掉对应 device id
```
