# 工程化管理

本文档是 ChronoTable 的「运维手册」：说明各部分的职责边界、日常操作流程、故障排查方法。
面向的人是**下一个接手这个项目的人**（包括半年后的你自己）。

> 变更记录在 `docs/CHANGELOG.md`（用户可见），
> 架构说明在 `docs/ARCHITECTURE.md`（代码结构），
> 本文档只讲**怎么干活、出了问题怎么查**。

---

## 1. 职责分层

项目分成五块，边界必须清晰，否则会互相污染：

| 层级 | 位置 | 职责 | 谁可以改 |
|---|---|---|---|
| **软件主体** | `app/src/main` | App 全部功能代码 | 有业务需求时 |
| **测试** | `app/src/test` | 契约回归，锁住历史缺陷不复发 | 改行为时同步改 |
| **构建工具** | `tools/ct.sh` + `verify-release.sh` | 构建、校验、发版的统一入口 | 极少改 |
| **推送工程** | `tools/push-update.py` + `deploy/` | 更新清单生成、签名、上传、服务端 | 改协议时 |
| **交付物** | `../../../deliverables/` | 唯一对外可信来源 | 只由 `ct.sh release` 写入 |

**铁律**：
- `deliverables/` 里的包只能由 `tools/ct.sh release` 产生，禁止手工拷贝；
- `app/src/main` 里不允许出现任何密钥、端点明文、账号口令；
- 服务端脚本改动必须同时更新 `deploy/` 与服务器，两者要一致（用 md5 核对）。

---

## 2. 日常操作：一条命令

所有操作都从 `tools/ct.sh` 走，不要手敲 gradle 或 python 命令。

```bash
./tools/ct.sh status        # 先看现状：本地版本 + 交付物 + 服务器在线清单
./tools/ct.sh test          # 只跑单测（快，改完代码先跑这个）
./tools/ct.sh build         # 单测 + lint + release + 产物校验
./tools/ct.sh release       # 完整发版（构建→校验→拷交付→推送）
./tools/ct.sh push <apk>    # 只推送，不重新构建
./tools/ct.sh sums          # 重新生成 SHA256SUMS.txt 并自检
./tools/ct.sh strict off    # 关闭服务器访问控制（兼容旧客户端）
```

### 标准发版流程

1. 改 `app/build.gradle.kts` 的 `versionCode` / `versionName`（**必须递增**，否则客户端不会更新）
2. 更新 `docs/CHANGELOG.md`
3. `./tools/ct.sh release --notes "本次变更一句话"`
4. 把上一版 APK 移到 `deliverables/deprecated/`，在其 README 写明废弃原因
5. `./tools/ct.sh sums` 重新生成校验清单
6. 提交 git（人工确认后再 commit，脚本不自动提交）

---

## 3. 更新推送工程

### 链路

```
tools/push-update.py
  ├─ 读 APK 的 versionCode/versionName（aapt2）
  ├─ 生成 update.json（含 apkUrl / sha256 / size / versionCode）
  ├─ openssl 私钥做 detached RSA-SHA256 签名 → update.json.sig
  ├─ HTTPS POST /_publish（HMAC 授权，防未授权上传）
  └─ 三项回读校验（清单 / 签名 / APK 的 sha256 一致）
```

**私钥永不出本机**：`~/.chronotable/update-rsa.key`（600）。
客户端只内置公钥，所以即使服务器被拿下，也推不出能通过验签的恶意清单。

### 服务器布局

| 路径 | 内容 |
|---|---|
| `/www/wwwroot/chronotable/` | 站点根，放 `update.json` / `update.json.sig` / `*.apk` |
| `/etc/chronotable/server.py` | 服务脚本（Python 3.6，systemd 托管） |
| `/etc/chronotable/server.crt` `.key` | 自签证书（带 IP SAN）与私钥 |
| `/etc/chronotable/access.secret` | 读取凭证的 HMAC 密钥 |
| `/etc/chronotable/strict` | `1` = 仅带凭证的 App 可读；`0` = 允许任意读取 |

服务：`systemctl {status,restart} chronotable-update`

---

## 4. 故障排查手册

按「现象 → 先查什么 → 常见原因」组织。每条都是真实踩过的。

### 4.1 App 登录页白屏 / 卡住不动

**先查端口，不要先改代码。**

```bash
# 判断目标服务器是否可达（TCP 层，5 秒）
nc -zv jwxt.ahstu.edu.cn 443     # 或：curl -sv --max-time 8 https://jwxt...
```

- 端口不通 → **学校侧问题**，改代码无用。App 从 1.4.4 起会直接提示「连不上学校服务器」。
- 端口通但仍白屏 → 再查 TLS、Cookie、页面结构。

**为什么容易误判**：WebView 在 TCP 握手阶段**不会回调 `onReceivedError`**，
`onPageStarted` 也可能丢失，界面就只有一个写死的 10% 进度条和纯白页。
历史上因此连续 4 个版本都在错误方向改（SSL 错误码 → 域名白名单 → 全放行 → 禁明文），
每次都是「猜环境」，每次都错。**教训：先测量，再改代码。**

### 4.2 检查更新失败 / 旧版收不到更新

```bash
# 不带凭证读清单：应该 200
curl -k -sS -o /dev/null -w '%{http_code}\n' https://123.56.205.12:8443/update.json
```

- **403** → `strict` 是 1，旧客户端（无 `X-CT-Access`）被挡。`ct.sh strict off`。
- **收不到但接口 200** → 看清单里的 `versionCode` 是否大于手机上的版本。

**已知陷阱（2026-11-27 修复）**：`_publish` 曾把 `strict` 按普通静态文件写进站点根目录，
而 `strict_enabled()` 读的是 `/etc/chronotable/strict`。写入路径和读取路径不是同一个文件，
导致 `--disable-strict` 接口回 200 但**从未生效**。
**排查口诀：接口成功但行为没变 → 先确认「写的地方」和「读的地方」是不是同一个文件。**

### 4.3 推送时 TLS 握手超时

```
URLError(TimeoutError('_ssl.c:1015: The handshake operation timed out'))
```

分层判断：

```bash
# 1) TCP 通不通
nc -zv 123.56.205.12 8443
# 2) 本机 TLS 是否正常（对照）
curl -sS -o /dev/null -w '%{http_code}\n' https://www.baidu.com
```

**TCP 通但 TLS 握手超时 = 服务进程卡死**，不是网络也不是证书。
2026-11-27 实测：`systemctl` 显示 active、端口在监听、线程数 1、FD 正常，
但服务器连自己的 `127.0.0.1:8443` 都超时。

**处理**：`systemctl restart chronotable-update`，恢复后本机 curl 返回 403（缺凭证，正常）。

### 4.4 别人 clone 后构建不出 release 包

**已修复（2026-11-27）**：`.gitignore` 原来写的是 `tools/`，把
`proguard-dictionary.txt`、`push-update.py`、`verify-release.sh` 一起排除了。
而 `app/proguard-rules.pro` 引用 `../tools/proguard-dictionary.txt`，缺文件直接构建失败。

**规则**：工具链目录（sdk/gradle/keystore 等）可以整目录忽略，
**工程脚本和构建输入必须逐个写清楚**，不要用目录级排除。

### 4.5 服务器上远程操作（没有 SSH 时）

用阿里云轻量应用服务器的「命令助手」OpenAPI：

- 端点 `swas.cn-beijing.aliyuncs.com`，RPC 签名（HMAC-SHA1）
- 列实例 `ListInstances`（**不是** `DescribeInstances`）
- 执行 `InvokeCommand`，`InstanceIds` 传 JSON 数组
- 取结果 `DescribeInvocationResult`（需 `InstanceId` + `InvokeId`）
- **`CommandContent` 传明文脚本**，API 会自己编码；再手动 base64 会变成 `command not found`
- 输出常为空，脚本里用 `base64 -w0 < /tmp/out` 回吐

AK 用完立即从磁盘删除，并 `grep LTAI` 复查。

---

## 5. 安全边界

已做到：

- 离线签名私钥、云 AK、用户密码**零进包**；
- 更新链路：先验 RSA 清单签名再解析 → versionCode 递增 → SHA-256 / 大小 / 包名 / 证书指纹；
- 凭据 AES-GCM 由 Keystore 托管，独立 alias，定长 padding 消除长度旁路；
- R8 混淆 + 自定义字典，v2+v3 签名，启动时签名自检。

**明确放弃的**：

- 登录 WebView 不做任何来源校验（TLS 错误一律放行、无域名/协议白名单）。
  这是用户为「能正常登录」主动选择的取舍，代价是中间人可伪造登录页。
  **不要在没有真机证据的情况下把它加回来** —— 历史上加了三次，三次都拦死了登录。

---

## 6. 目录速查

```
work3/                                  工作区
├── README.md                           工作区导航
├── deliverables/                       ★ 唯一可信交付物
│   ├── ChronoTable-<ver>-release-<sha>.apk
│   ├── SHA256SUMS.txt                  校验清单（ct.sh sums 生成）
│   ├── server/                         服务器部署包
│   └── deprecated/                     废弃包 + 废弃原因
├── probe/                              抓包探针数据（含敏感信息，不入库）
├── reports/                            质量评审与方案（过程文档）
├── .workbuddy/memory/                  会话工作日志
└── .agents/worktrees/ahstu-course-app/ ★ 源码工程
    ├── app/src/{main,test}             代码与测试
    ├── docs/                           ARCHITECTURE / CHANGELOG / eams-format
    ├── deploy/                         服务端脚本（server.py 等，APK 不入库）
    └── tools/
        ├── ct.sh                       ★ 统一入口
        ├── push-update.py              推送清单 + 签名 + 上传
        ├── verify-release.sh           产物校验
        ├── proguard-dictionary.txt     混淆字典（构建必需，必须入库）
        ├── _archive/obsolete/          已废弃脚本（保留供追溯）
        └── sdk/ gradle/ keystore/      工具链与签名库（不入库）
```