# ChronoTable（安科课程表）项目长期约定

## 教务抓取：不要把「平台通行格式」当成本校接口事实

本机会话常过期，拿不到真实页面 HTML，解析器只能按金智 EAMS 公开格式写。已经因此踩过两次：

- 1.2.1 按平台通行规则猜出 `examType.id=1..4` 的批次切换项 → 本校只认 `examBatch.id`，点击必 HTTP 500。
- 1.2.4 及以前把时间列表头猜成「考试时间」 → 本校真实表头是**「考试安排」**（值 `16:20~18:00`），整列被丢弃，考试全显示「时间待定」。

**约定**：
1. 请求参数、批次 ID 只能来自页面真实给出的候选，不枚举、不猜测、不遍历。
2. 表格解析必须留**内容级兜底**：除表头别名映射外，扫描整行单元格里的完整 `HH:mm` 区间；别名白名单只是加速，不是唯一入口。
3. 中文页面标点先归一化（`～ 〜 ∼` → `~`，`－ — –` → `-`，`：` → `:`）再匹配，网页解析与粘贴导入共用 `core/parse/TimeFormats.kt`。
4. 「时间未安排 / 待定 / 未发布」是占位文字，按空值处理，不落盘。

## 发版流程（每轮固定）

**统一入口 `tools/ct.sh`**（不要手敲 gradle）：`status` / `test` / `build` / `release` / `push` / `sums` / `strict on|off` / `verify-only`。工程手册见 `docs/ENGINEERING.md`。

1. `app/build.gradle.kts` 升 versionCode/Name（必须递增，否则客户端不更新）
2. `./tools/ct.sh release --notes "一句话"`（= 单测 + lint + release + 产物校验 + 拷交付 + 推送）
3. 旧版移入 `deliverables/deprecated/` 并在其 README 写废弃原因
4. `./tools/ct.sh sums`（**增量模式，会保留已有废弃原因注释**，别改成全量重写）
5. 同步 CHANGELOG / README / `reports/教务导入与考试刷新-实现方案.md` → 追加当日工作日志

**交付约定（1.2.6 起）**：只交付 APK，不生成 .zip、不发邮件；若附带服务器部署包，放 `deliverables/server/` 并单独列入校验清单。

**禁止**：向学校服务器发非必要的请求、git 推送、删除 `.workbuddy` 目录、**把阿里云 AK/SK（或任何长期云凭据）写进 `app/src/main`、`build.gradle.kts`、发布脚本或任何会被打包的文件**。

## 工程化约定（2026-11-27 治理）

- **`.gitignore` 禁止用目录级排除 `tools/`**：曾因此把所有发布脚本和 `proguard-dictionary.txt` 排除，导致 clone 后连 release 都构建不了（`proguard-rules.pro` 引用 `../tools/proguard-dictionary.txt`）。只排除工具链子目录（sdk/gradle/keystore/_aar/_archive/ref/frames/domtest），脚本与构建输入显式放行。
- **`.gitattributes` 必须保留**：仓库 `core.autocrlf=true`，没有它 Git 会把 `.sh` 的 LF 转成 CRLF 入库，Linux/CI 报 `bad interpreter: ...^M` 脚本直接跑不了。现为全局 `eol=lf`，二进制不转换，仅 `*.bat`/`*.ps1` 用 CRLF。
- **`deploy/*.apk`、`deploy/update.json{,.sig}` 不入库**（与 deliverables 重复且易失同步）；`app/tools/last_script.js`（debug 落盘的真实课表脚本）必须忽略。
- **CI 真实分支是 `ahstu-course-app`**（原来只监听 main/master，等于从未跑过）。CI 含两道断言：工程文件必须入库、仓库不得出现 keystore/LTAI。
- `tools/_archive/obsolete/` 存已废弃脚本（publish-update.sh、deploy.ps1、verify-release.ps1），只读保留。
- **仓库体积排障**：clone 后体积异常大（曾 1.4GB 而工作区仅 1.6MB）→ `git count-objects -vH` 看 garbage，用 `git gc --prune=now` 清理中断遗留的松散对象（清理后 774KB）。提交前用 `git add --renormalize .` 统一行尾。

## 云凭据与内置更新

- AccessKey 是**发布端**的云 API 凭据，能调 OpenAPI 但不能 SSH 登录 ECS；客户端更新只需公开只读 HTTPS 地址，零凭据。
- **1.4.0 起日常发布零 AK**：`tools/push-update.py <APK>` 生成清单 + 离线 RSA detached 签名，经服务端 `/_publish`（HMAC `publish|ts|nonce|body-sha256`）上传并三项回读校验；`--watch` 常驻自动推、`--verify-only` 验签。密钥在**项目外** `~/.chronotable/`（600）：`update-rsa.key`（私钥绝不出本机）、`update-rsa.pub`、`access.secret`；部署 zip 不含 access.secret。
- 端点/凭证由 Gradle **编码**注入 `BuildConfig.CT_ENDPOINT_ENC / CT_SIGNATURE_ENC / CT_ACCESS_ENC`（`tools/update-source.txt` 或 `CHRONOTABLE_UPDATE_URL` 提供），明文 URL 不再进 APK；设置页不再显示/编辑更新源，检查到新版本自动下载安装。`CT_UPDATE_PUBKEY` / `CT_SIGNER_SHA256` 是公开值。
- 更新链路：HTTPS → **先验 RSA 清单签名再解析** → versionCode 递增 → SHA-256/大小/包名/官方证书指纹 → FileProvider → 系统安装器。服务端 `strict` 模式要求 `X-CT-Access`，新版 App 首次合法访问自动开启；发布端回读带 `X-CT-Publisher: 1` 不触发，旧客户端升级前仍可读。
- **strict 路径缺陷（2026-11-27 已修）**：`_publish` 原先把 `strict` 当普通静态文件写进 `ROOT`（`/www/wwwroot/chronotable`），而 `strict_enabled()` 读的是 `STRICT_FILE`（`/etc/chronotable/strict`）。两处路径不一致 → `--disable-strict` 接口回 200 但**从未生效**，旧客户端（1.3.x，不带 `X-CT-Access`）永远 403 拿不到清单，表现为「检查更新失败」。修复：`_publish` 里 `name == "strict"` 时直接写 `STRICT_FILE`。**排查口诀：接口成功但行为没变 → 先查「写入路径」和「读取路径」是不是同一个文件。**
- **没有域名也能用**：服务器只有公网 IP 时，用 openssl 自签带该 IP SAN 的证书（公钥随 APK 发布、私钥只在服务器），`res/xml/network_security_config.xml` 在 system CA 之外额外信任它，明文仍全面禁止；端口用 8443 避开宝塔默认站点与国内 80/443 备案策略。`res/raw/keep.xml` 必须保活 `@raw/update_ca`，否则 `shrinkResources` 会裁掉只被 XML 间接引用的证书；release 包里 AGP 会把路径缩短成 `res/sq.pem`，按文件名 grep 会误判「未进包」。
- 服务器端部署包内含私钥，属敏感交付物，勿外传。AK 不能登录服务器 shell，但**轻量应用服务器「命令助手」云 API（`CreateCommand` / `InvokeCommand`）能在实例内以 root 执行脚本**，所以服务器落盘可以远程代劳；命令内容上限约 16KB，大文件用 `EnableParameter=true` 参数化命令分块 + POST 传参。
- **服务器现状（2026-11-27）**：`123.56.205.12:8443` 由 systemd 服务 `chronotable-update` 提供（Python 3.6 + 自签证书），站点根目录 `/www/wwwroot/chronotable`，证书/密钥/访问密钥 `/etc/chronotable/`，云防火墙放行 TCP 8443。**没装 Nginx，别再按 Nginx 方案部署**。服务端支持授权 `POST /_publish` 与任意 `.apk` 白名单。
- **故障特征（2026-11-27 踩过）**：`systemctl` 显示 active、端口在监听、线程数 1、FD 正常，但**本机连自己 `127.0.0.1:8443` 也 TCP 超时** —— 进程卡死。现象是「TCP 能连但 TLS 握手超时」，推送脚本报 `_ssl.c:1015 handshake operation timed out`。**处理：`systemctl restart chronotable-update`**，恢复后 `curl -k https://127.0.0.1:8443/update.json` 返回 403（缺凭证，正常）。
- **AK 与命令助手（SWAS OpenAPI）**：AK 在 **`C:\Users\林殊樊\OneDrive\桌面\千问apikey.txt`**（真实桌面在 OneDrive 下，不是 `~/Desktop`）。端点 `swas.cn-beijing.aliyuncs.com`、RPC HMAC-SHA1；列实例 `ListInstances`（非 DescribeInstances）；`InvokeCommand` 用 `InstanceIds` JSON 数组；查结果 `DescribeInvocationResult`（需 `InstanceId` + `InvokeId`）；**`CommandContent` 传明文脚本**（API 自行编码，再 base64 会 command not found）；`Output` 常为空，用 `base64 -w0 < file` 回吐。用完立即 `rm` 临时凭据文件并 grep `LTAI` 复查。用户已声明轮换 AK，勿再使用。
- 更新链路必须：HTTPS → versionCode 严格递增 → 下载后校验 SHA-256/大小/包名/签名 → FileProvider `content://` → 系统安装器。**绝不复用 `SchoolHttp`**（带教务 Cookie，会外泄登录态）。
- Android 8+ 需 `REQUEST_INSTALL_PACKAGES` + 用户授权，系统会强制弹安装确认，无法静默；覆盖安装要求同一签名。

## 安全约定（1.4.0 加固 → 1.4.1/1.4.2 回退 → 1.4.3 误判禁明文 → **1.4.4 真根因：学校服务器不可达**）

- **登录白屏的真根因（1.4.4 确认）：学校教务系统对外不可达**，不是证书、不是明文。用户实测校园网 + 移动流量都打不开 `jwxt` / `sfzt` / `sso` / `www.ahstu.edu.cn`；我方直连三个域名的 443 全部 TCP 超时（DNS 能解析到 `211.70.48.10`，80 可连但 301 跳 https）。**先测端口再改代码**。
- **诊断口诀**：进度条停在 10%（`onPageStarted` 写死的初值）且**无失败页** = 请求发出但 TCP 层卡住，`onPageStarted` / `onReceivedError` 同时丢失 —— 此时应查「目标端口通不通」，而不是改 SSL / 明文策略。WebView 在 TCP 握手阶段不回调任何错误。
- **1.4.4 的做法**：登录前用 `SchoolReachability`（5 秒 TCP connect，不发应用层请求）预检，连不上直接告知「连不上学校服务器，学校侧问题，换版本无用」。**失败时必须说清楚，不能白屏。**
- 1.4.3 的「禁明文是根因」结论**是错的**：1.3.0/1.3.1 清单同样有 `usesCleartextTraffic=false` 却能登录；1.3.1 原包重签后仍登不上。`domain-config` 放行 `ahstu.edu.cn` 明文可以保留（无害），但不要当作修复。
- 登录 WebView 现在不做任何校验（1.4.2 起）：`onReceivedSslError` 无条件 `proceed()`；已删 `SchoolHosts`、`shouldOverrideUrlLoading`、登录页 URL 判据、JS 的 `location.protocol`/`location.host` 校验、`autoFillDone` 门控；Safe Browsing 关闭。**不要再给登录模块加域名/协议/证书白名单**。代价（用户已接受）：中间人可伪造登录页。
- **不会判断时必须承认**：沙箱走代理，`time_connect=0.001s`、`ping` 0ms 这类数值是本地拦截的假象，不能作为「IP 被封」的证据。
- 凭据保留独立 alias + 定长 padding，但**不得**再加 `setUnlockedDeviceRequired` / `setInvalidatedByBiometricEnrollment`：前者让锁屏静默刷新读不出密码，后者录入新指纹后凭据永久失效。若旧密钥已带限制，升级要用 `Crypto.rotateCredentialsKey(plain)` 无损轮换（读到明文 → 删旧 alias → 重建 → 重加密写回）；`KeyInfo` getter 用反射读，lint 曾把它标成 API 36.1。
- **保留「记住账号密码」**：报告建议彻底不存密码，但会毁掉用户依赖的自动登录；改为等效加固，不要删功能。
- **通用教训（与「不要把平台通行格式当成本校接口事实」同源）**：安全策略同样不能依赖猜出来的本校环境事实（证书错误类型、页面 host、回跳协议）。本机拿不到真实页面时，默认放行 + 保留可诊断提示，等真机反馈再按实际值收紧；功能可用性优先于纸面加固。
- 「逆向出来完全是废的」做不到（客户端必然带端点与业务逻辑）。能做的是离线私钥/AK/用户密码零进包、明文端点消失、清单签名让端点泄露也推不了恶意包、R8 抬高成本；P2 native 化、P3 远程解析规则未做。签名自检是纯 Java 层，可被 smali 绕过。
- 签名 keystore 未入库。R8 字典路径相对 `app/`，必须写 `../tools/proguard-dictionary.txt`；不要加 `-repackageclasses ''`（Compose 兼容性无法真机验证）。v2+v3 签名已在 `build.gradle.kts` 显式开启。

## 用户偏好

- 考试页不要暴露调试性文字（批次说明、诊断入口、摘要、图例）；错误走 Toast，产品界面只留功能与流畅交互。
- 课程详情与考试详情的弹出动画必须复用同一份 `AppBottomSheet`，保持风格统一。
- 校区显示名为「龙湖/凤阳」，内部存储值仍是 `FENGYANG`（兼容旧设置）。
- **交互必须并发响应**：点击后不等动画播完就能进行下一步，参照 `BottomBar` 的模型（状态即时 + 动画声明式追赶 + 无锁）。新增浮层一律复用 `AppBottomSheet` 的受控 `visible` 写法，禁止再写「动画结束后才回调改状态」的命令式串行逻辑。
  - 卡片**进场第一帧起遮罩就必须接管「点空白取消」**，不能用 `settled` 之类的动画完成标志推迟挂载；**退出期间**才不挂手势、放行下层输入。
  - 用户明确不要「进场期间连续切换课程卡片」的并发能力，遮罩优先响应取消即可；不要为此引入 `PointerEventPass.Initial` 观察式 tap。
