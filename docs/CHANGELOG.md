# 变更记录

本文件记录**对用户可见**或**对验收有影响**的变更。
格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循语义化版本。

---

## [1.4.3] — 2026-11-27

### 真正的根因：全局禁明文把学校登录页拦死了，与 SSL 校验无关

真机症状：登录页进度条停在 10%、整页纯白、**没有失败页**，底部只留一条「开始导航到」。
前两版反复放宽 TLS 校验（1.4.0 错误码白名单 → 1.4.1 校域白名单 → 1.4.2 全部撤掉）
**都没有效果**，因为问题根本不在证书层。

根因：本校统一身份认证与教务系统（`sfzt.ahstu.edu.cn` / `jwxt.ahstu.edu.cn` /
`sso.ahstu.edu.cn`）**实际使用 `http://`**。这一点项目自己的 `docs/eams-format.md`
就记着：「本校是 `http://`，Android 必须放行 cleartext，否则请求直接失败」。
而 1.4.0 的安全加固把全局 `cleartextTrafficPermitted` 与 `usesCleartextTraffic`
都设成 `false` —— 于是 WebView 的请求被系统网络策略直接丢弃。
**明文拦截不会回调 `onReceivedError`**，所以既看不到失败页，也拿不到任何提示，
只有那个 10%（`onPageStarted` 写死的初值）停在那里。

这同时解释了「为什么安全构建之后就登录不了」：禁明文是安全构建引入的，
而它恰好踩在本校的 http 事实上。

### 修复

- `network_security_config.xml` 增加 `<domain-config cleartextTrafficPermitted="true">`，
  只对 `ahstu.edu.cn`（`includeSubdomains="true"`）放行明文；
  `base-config` 仍为 `false`，非学校域名一律禁止明文，**没有退化成全局放行**。
- WebView `mixedContentMode` 从 `MIXED_CONTENT_COMPATIBILITY_MODE` 改为
  `MIXED_CONTENT_ALWAYS_ALLOW`：本校页面在 https 外壳里混用 http 子资源，
  兼容模式下这些请求会被静默丢弃，同样表现为白屏。
- 更新链路不受影响：`UpdatePolicy.isAllowedUrl` 仍在业务层强制 HTTPS，
  清单 RSA 验签、编码注入、五重校验、R8、v2+v3、签名自检全部保留。

### 验证

新增回归用例 `schoolDomainsMustAllowCleartextOrLoginGoesBlank`：
断言存在放行明文的 `domain-config`、覆盖 `ahstu.edu.cn` 子域、`base-config` 未放松、
`MIXED_CONTENT_ALWAYS_ALLOW` 生效；原有「默认禁明文 + 只信任系统 CA 与自签更新证书」
用例保留。全套单测、lint、release、`verify-release.sh` 通过。

---

## [1.4.2] — 2026-11-27

### 用户要求：登录模块彻底放行，不再有任何校验

连续两轮按「猜出来的学校环境」收紧登录链路（1.4.0 的 SSL 错误码白名单、
1.4.1 的校域 host 白名单）都让真机导不了课表。用户明确要求把登录模块整体回退到
1.3.1 那种**不拦任何页面**的状态。本版把登录 WebView 里所有条件分支清空：

- **TLS**：`onReceivedSslError` 无条件 `handler?.proceed()`，不判错误码、不判 host、
  不 `cancel()`、不出「已停止加载不安全的连接」失败页；`SchoolWebSecurity` 简化为
  `shouldProceed() = true` + 一行带错误码的提示，删掉 `SchoolHosts` 白名单对象与
  未被使用的 `webViewClient()` 工厂（它内部还有一份跳转白名单）。
- **跳转**：删除 `shouldOverrideUrlLoading` 覆写，CAS / 统一身份认证的跨域回跳全部
  留在 WebView 内继续，不再「交回系统浏览器」而中断流程。
- **自动填充**：删除登录页 URL 判据（scheme / host 白名单 / path）；`hostOf` 只保留给
  顶部那行域名展示，不参与任何判定；注入 JS 里的 `location.protocol` / `location.host`
  二次校验删除；
  连同「只尝试一次」的 `autoFillDone` 门控一起去掉 —— 每个主文档加载完都试着填一次，
  脚本自己找可见的账号密码框，`window.__ct_filled` 保证同页不重复覆盖用户输入。
- **Safe Browsing 关闭**：它会用整页警告替换「疑似不安全」的站点，学校内网/自签域名
  一旦被误判等同于再次把登录页拦掉。

### 保留（与登录放行不冲突）

主文档网络错误 / HTTP 4xx-5xx 的失败提示（纯诊断，不阻断加载）、Cookie 按域归集、
登录成功检测（`ticket=` / `jwxt` + `/eams`）、凭据 AES-GCM 加密与 1.4.1 的密钥无损轮换、
以及更新链路全部加固：清单 RSA 先验签再解析、端点/凭证编码注入、下载五重校验、
更新源不可查看、R8 字典、v2+v3 签名、启动签名自检。

### 风险（用户已知悉并主动选择）

登录页现在**不做任何来源校验**：任意 WiFi 下的中间人可以用一张自签证书伪造登录页，
自动填入的学号密码会被读走。这是为恢复「导入课表」这个主功能做的明确取舍，
不是「已修复」。日后若要重新收紧，必须先在真机上拿到确切的 `primaryError` 与实际
跳转 host，再按真实值加白名单；禁止离线猜。

### 验证

`SecurityHardeningTest` 的两条 WebView 契约反转成「彻底放行」回归：
源码里不得再出现 `cancel()` / `allowed` 分支 / 域名白名单 / 登录页 URL 判据 /
JS 协议与 host 校验 / Safe Browsing 开启 / 只填一次门控；凭据密钥回退用例保留。
全套 **189 单测 0 失败**，lintDebug / assembleRelease / `verify-release.sh` 7 项通过；
自动推送三项回读一致、`--verify-only` RSA 验签 OK；21 个交付条目 `sha256sum -c` 全 OK。

---

## [1.4.1] — 2026-11-26

### 修复：1.4.0 的安全收紧把教务登录拦死，课表导不进来

用户实机反馈：装 1.4.0 后无法导入课表。根因是上一轮按攻击报告做的两处收紧，
都依赖「离线猜出来的学校环境事实」，猜错就直接阻断主流程：

- **P0-1 的 SSL 错误类型白名单撤回**。`SchoolWebSecurity.shouldProceed()` 原来要求
  `primaryError == SSL_UNTRUSTED` 才 `proceed()`。本校 `sfzt.ahstu.edu.cn` /
  `jwxt.ahstu.edu.cn` 的真实证书错误可能是域名不匹配、过期、设备时间导致日期异常，
  这些一律被 `cancel()`，登录页整页加载失败 → 拿不到 Cookie → 课表/考试都导不了。
  现在**校域白名单内放行所有证书错误**（与 1.3.1 行为一致），非校域仍 `cancel()`
  并给出失败页；`explain()` 会把具体错误类型写在提示里，等真机反馈后可再按类型收紧。
  调用方另传 `view.url` 作兜底，避免部分机型 `SslError.url` 为空时误拦。
- **P0-3 的 Keystore 解锁限制撤回**。删掉 `setUnlockedDeviceRequired(true)` 与
  `setInvalidatedByBiometricEnrollment(true)`：前者让锁屏时后台静默刷新读不出已存密码，
  后者会在录入新指纹后让凭据永久失效，二者都会莫名退回手工登录。
  **只删标志不够**：1.4.0 已落盘的密钥仍带限制。新增 `Crypto.rotateCredentialsKey()`：
  `Repo.readCredentials()` 解密成功后检测旧密钥，若受限则重建并用同一份明文重加密写回，
  覆盖安装后**不需要重新登录一次**，锁屏静默刷新立即恢复。检测不到 KeyInfo 的机型保守跳过。
- **登录链路另外两处兼容性放宽**（同样是 1.4.0 引入、同样可能让自动填账号密码静默失效）：
  JS 注入的 `location.host` 二次校验从写死 `sfzt/jwxt` 改为校域后缀匹配（用 `hostname`
  避免端口干扰），`isLoginForm` 与注入脚本不再硬性要求 https，允许 SSO 回跳到 http。

### 保留（未回退）

校域 host 精确/子域白名单、默认 `cancel()` 的结构、非校域伪装域名拒绝、登录页路径判据、
凭据定长 padding 与独立 alias、AES-GCM Keystore、离线 RSA 清单签名、端点/凭证编码注入、
清单先验签再解析、下载五重校验、R8 字典、v2+v3 签名、启动签名自检、更新源不可查看、
自动推送链路。**这些都不影响导入课表。**

### 边界（如实说明）

校域内的 TLS 错误现在会继续加载，因此校园网内针对 `*.ahstu.edu.cn` 的中间人不再被
证书校验挡住 —— 这是为恢复登录做的明确取舍，不是「已修复」。
保留的防线是：域名白名单（伪装域名拒绝）+ 凭据仍加密存储 + 密码只注入校域页面。
后续若在真机失败页看到确切 `primaryError`，可把该错误码加回白名单、其余仍拒绝。

### 验证

新增/更新安全回归用例：校域 URL 真跑判定（含子域、带端口、伪装域名、空值）、
源码契约锁定「不再按错误码拦截 / 不再设置解锁限制 / 轮换钩子被读到凭据时调用」、
JS 后缀匹配、http 回跳兼容。全套 **189 单测 0 失败**，lintDebug / assembleRelease /
`verify-release.sh` 7 项通过；自动推送三项回读一致、`--verify-only` RSA 验签 OK；
20 个交付条目 `sha256sum -c` 全 OK。

---

## [1.4.0] — 2026-11-26

### 自动化推送与更新源私密化

- 新增 `tools/push-update.py`：给一个 APK 即自动完成「读版本 → 算 SHA-256/大小 → 生成清单 → 用离线 RSA 私钥做 detached 签名 → HTTPS 发布接口上传 → 清单/签名/APK 三项回读校验」。提供 `--watch <目录>` 常驻监控（出现新包自动推）、`--verify-only`、`--enable-strict/--disable-strict`。
- **发布零云凭据**：上传走服务端 `/_publish` 的 HMAC 授权（时间戳 + nonce + body 摘要），不使用 AK/SK。离线签名私钥与访问密钥只在本机 `~/.chronotable/`（600 权限），不进工程、不进 APK、不进部署包。
- 服务端新增授权发布接口（临时文件 + `os.replace` 原子替换）与「仅 App 可读」模式。**新版 App 首次带合法凭证访问会自动开启该模式**；旧客户端在升级前仍可通过应用内更新拿到 1.4.0，无需手工切换。
- 设置页**移除「更新源」的查看与编辑入口**，只留「版本 / 检查更新」；端点与凭证在构建期 XOR+Base64 编码注入，release dex 里扫不到明文 URL / AK / 私钥。检查到新版本即**自动下载并拉起系统安装器**，不再有中间按钮。
- 清单新增**第二信任根**：`update.json.sig` 由离线 RSA 私钥签名，App 内置公钥先验签再解析；更新服务器整个被拿下也推不出有效清单。安装包另校验 SHA-256 / 大小 / 包名 / 官方证书指纹。

### 按攻击报告修 P0 / P1

依据 `work5/_attack_01_ChronoTable/_attack/SECURITY_REPORT.md`：

- **P0-1** `SchoolWebSecurity.shouldProceed()` 原来恒为 `true`，`VerifyWebView` 也直接 `proceed()`。现改为默认 `cancel()`，仅「host 严格属于校域 + 错误为 `SSL_UNTRUSTED`」才继续；主机名不匹配 / 过期 / 日期异常一律拒绝并给出失败页。
- **P0-2** 登录页判据从 `contains("login")` 子串匹配改为 HTTPS + `SchoolHosts` 精确/子域白名单 + path 判断；注入 JS 开头加 `location.host` 二次校验。
- **P0-3** 凭据专用 Keystore 密钥增加 `setUnlockedDeviceRequired(true)` 与 `setInvalidatedByBiometricEnrollment(true)`（只对新建密钥生效，旧数据兼容）；`CredentialsCodec` 明文定长 padding，消除「密文 = 明文 + 28 字节」的长度旁路。
  - **保留「记住账号密码」功能**：报告建议彻底不存密码，但那会毁掉自动登录体验；改为等效加固，未删功能。
- **P1-1 / P1-2** 清单签名与更新源锁定（见上）。
- **P1-3** R8 加 `-allowaccessmodification` 与 800 词随机字典；显式 `enableV2Signing` + `enableV3Signing`（实测已签 v2/v3）；启动时官方证书指纹自检 `AppIntegrity`；下载包额外比对硬编码指纹。
- 已核实 **签名 keystore 未被 git 跟踪**，报告里最严重的「私钥泄露」不成立。

### 边界（如实说明）

- 「APK 逆向出来完全是废的」做不到：客户端必须携带端点与业务逻辑。本轮做到的是：离线私钥 / 云 AK / 用户密码等核心数据零进包、明文端点消失、验签让端点泄露也推不了恶意包、R8 抬高还原成本。报告 P2（解析引擎 native 化）、P3（解析规则远程下发）本轮未做。
- 签名自检是纯 Java 层判断，可被 smali 改 `if` 绕过，只挡自动化工具与低水平重打包。
- Android 8+ 覆盖安装仍需用户授权「安装未知应用」并确认一次系统弹窗，无法静默。

### 验证

新增 9 条安全回归用例（真实 RSA 验签 / HMAC 向量 / 定长 padding / 编解码往返 / P0 与 P1 源码契约 / 零凭据扫描），全套 **188 单测 0 失败**；lint、release、产物校验 7 项通过；自动推送实测「上传 → 回读 → 验签」全通；19 个交付条目 `sha256sum -c` 全 OK。

---

## [1.3.1] — 2026-11-26

### 新增：无域名、无购买证书也能内置更新

用户已有阿里云轻量应用服务器（宝塔面板、公网 IP `123.56.205.12`），但**没有域名**，
不想为此买域名。公开 CA 不为纯 IP 普遍签发证书，国内 80/443 还涉及备案，
因此改用「自签证书 + App 内置信任」，仍然走完整 HTTPS：

- 本机生成带 `IP:123.56.205.12` SAN 的自签证书（10 年），**公钥证书**随 APK 发布，
  **私钥只放在服务器部署包**；`res/xml/network_security_config.xml` 在系统 CA 之外
  额外信任这一张证书，`cleartextTrafficPermitted` 仍为 `false`，其它连接不受影响。
- `res/raw/keep.xml` 增加 `@raw/update_ca` 保活：该证书只被 XML 间接引用，
  `shrinkResources` 会误判为无用资源裁掉，导致更新永久失败。已核对 release 包内
  证书逐字节一致（AGP 把路径缩短为 `res/sq.pem`，资源名仍是 `raw/update_ca`）。
- 端口 8443 静态站点只提供 `update.json` 与 APK；`deploy/setup.sh` 一键摆放文件、
  写 Nginx vhost、校验并重载；清单 `Cache-Control: no-store` 保证每次读到最新。
- **更新源开箱即用**：默认地址移到 `tools/update-source.txt`，Gradle 注入
  `BuildConfig.UPDATE_MANIFEST_URL`，环境变量 `CHRONOTABLE_UPDATE_URL` 仍可覆盖；
  设置页「更新源」从「设置」改为显示「已预置」，点开可查看或改成自定义地址。
- 新增 7 个回归用例：真实解析证书 SAN / CA 标志 / 有效期、IP 字面量 HTTPS 仍被策略允许、
  明文仍全面禁止、私钥与 AK 零进 `app/src/main`、资源保活、原下载五重校验未被改动。

### 交付

`deliverables/server/chronotable-server-deploy.zip`（证书私钥、Nginx 配置、setup.sh、
指向本版的 `update.json`、本版 APK），校验值见 `SHA256SUMS.txt`。
本版清单指向 1.3.1 自身，用于验证链路：服务器配好后点「检查更新」应显示「已是最新版本」；
下一版用 `tools/publish-update.sh` 生成新清单并覆盖服务器两个文件即可。

### 未变

仍是**应用内 APK 下载 + 覆盖安装**（非代码级热更新）；versionCode 严格递增、
SHA-256 / 大小 / 包名 / 签名证书 / HTTPS 六项校验全部保留；
Android 8+ 需授权「安装未知应用」，系统仍会强制弹一次安装确认。
本轮按约定只交付 APK 与部署包，未发邮件、未向学校服务器发请求、未做 git 推送；
云账号 AK 零进包、零次调用。

---

## [1.3.0] — 2026-11-26

新增：设置页内置更新（应用内下载 + 覆盖安装）；同时精简设置页说明文字。

### 内置更新

- 设置 →「关于」下新增**版本 / 检查更新 / 更新源**一组。检查、下载、安装**全部在 App 内完成**，
  不跳转浏览器；仅手动点击触发，进页面不自动请求。
- 链路：本机发布脚本把 `APK + update.json` 传到服务器 → 客户端 GET 公开只读的
  **HTTPS** 清单 → 校验 → 下载到应用私有目录 → 校验 → 交给系统安装器覆盖安装。
- 安全约束（[UpdatePolicy] / [UpdateManager]）：
  1. 只允许 HTTPS（`usesCleartextTraffic=false`，且明文清单可被中间人替换）；
  2. `versionCode` 必须严格大于当前；清单的 `sha256` 必须是 64 位十六进制；
  3. 下载后逐字节校验 SHA-256 与文件大小，不符即删文件；
  4. 校验待装 APK 的**包名与签名证书**与当前应用一致，防投毒、保证可覆盖；
  5. **独立 HttpURLConnection，绝不复用 `SchoolHttp`** —— 后者带教务 Cookie jar，
     复用会把学校登录态发到第三方更新服务器；
  6. FileProvider 以 `content://` 暴露私有目录 APK，`exported=false`；
  7. **云账号 AK/SK 零进包**：客户端只需公开 URL。发布脚本也不读取、不保存、不打印凭据，
     上传交给 `ossutil` 自己的本地配置（建议 RAM 子账号最小权限）。
- 清单地址：发版时可用 `CHRONOTABLE_UPDATE_URL` 注入 `BuildConfig.UPDATE_MANIFEST_URL`；
  未注入时用户在设置页「更新源」填一次并本地保存（SharedPreferences）。
- 发布侧新增 `tools/publish-update.sh`：从 APK 读版本号、算 SHA-256 与大小，
  生成 `update.json` 并准备待上传文件。

### 界面精简

- 删除设置页全部说明性小字：「记住账号密码」两态说明、显示周末 / 自动定位本周说明、
  「重新登录」的上次更新提示、开学第一周三态来源说明、校区作息小字、页脚两行说明；
  `RowItem` / `SwitchItem` 的 `subtitle` 参数从组件里彻底移除。
- 保留「清除后课表和登录状态都会删除」——破坏性操作前的后果提示。
- 版本行由写死的 `安科课程表 1.0.0` 改为动态 `BuildConfig.VERSION_NAME`。

### 边界

- 这是**应用内 APK 下载 + 覆盖安装**，不是代码级热更新；Android 8+ 需用户授权
  「安装未知应用」，系统还会强制弹一次安装确认，**无法静默安装**；
- 覆盖安装要求同一签名（当前 keystore 在本机，发版流程不变即可）；
- 应用商店（Play 等）禁止应用内下载可执行代码，本项目为自用侧载分发，不涉及；
- 本版未预置更新源地址，首次使用需在设置页填一次；拿到域名后可在下次发版注入，做到开箱即用。

### 验证

- 新增 12 个用例（清单解析、HTTPS 白名单、版本比较、SHA-256 标准向量与篡改拒绝、
  凭据零进包、独立网络客户端、下载校验、权限/FileProvider、手动触发）；
  全套 **172 个单测 0 失败**，lint、release 构建、产物校验 7 项通过，16 个包 `sha256sum -c` 全 OK。

---

## [1.2.7] — 2026-11-26

交互修复：卡片弹起过程中点空白可**瞬间取消**，不再等进场动画结束。

### 根因

1.2.6 的遮罩门控是 `interactive = visible && settled`，而 `settled` 只在弹簧进场动画
`offset.animateTo(0f, ...)` 结束后才置 `true`。因此卡片弹起的约 240–300ms 内，
全屏遮罩没有挂 `clickable`，点空白不会取消，必须等动画跑完。
这是上一轮为「进场期间输入穿透」加的门控，本次按用户要求收回。

### 改动

- 删除 `settled` 状态与两处赋值，门控改为 `interactive = visible`：
  **遮罩从进场第一帧起就接管「点空白取消」**，`onDismiss()` 立即回调，
  `LaunchedEffect(visible)` 取消进场动画并从当前位移直接滑回，不排队、不重播。
- 保留 1.2.6 的全部成果：状态即时、动画可重定向、`present` 快照离场、
  **退出期间输入穿透**（取消后立刻能进行下一步操作）、拖动关闭、返回键、动画规格。
- 按用户要求，**不提供**进场期间点下层课程块连续切换卡片的能力：
  进场期间遮罩优先响应取消，不把触摸放行给下层课程块。
- 调用点 `AppRoot` / `ExamScreen` / `CourseDetail` 一行未动，`visible` 契约不变。

### 边界

- 进场动画期间点到下层控件所在位置，会被当作「取消」而不是切换卡片（取消零延迟）。
- 项目无 `compose-ui-test`，手势行为用源码契约锁定，真机手感需人工确认。

### 验证

- 更新 1 条契约断言并新增 1 条用例，全套 **160 个单测 0 失败**；
  lint、release 构建、产物校验 7 项通过。

---

## [1.2.6] — 2026-11-26

交互优化：课程 / 考试卡片从「等动画播完才能下一步」改为与底部导航一致的**并发响应**。

### 参考模型

`BottomBar` 的做法是：点击立即更新状态、`animateDpAsState` 自动追赶新状态、没有动画锁、
也没有全屏拦截层。原 `AppBottomSheet` 恰好相反，是串行三件套：`dismissing` 布尔锁、
退出动画结束才回调 `onDismiss()`、全屏遮罩 `clickable` 吞掉下层所有触摸。

### 改动

- **状态即时**：`AppBottomSheet` 改为受控 `visible`。点关闭 / 遮罩 / 返回键 / 拖动关闭
  都立即回调 `onDismiss()`，外部状态当场清空、输入通道当场恢复；
  离场动画由组件用 `present = visible || !exitingDone` 独立保留 180ms 播完。
- **动画重定向**：进场 / 退出统一由 `LaunchedEffect(visible)` 驱动。key 变化会取消旧动画
  并从**当前位移**重定向到新目标 —— 退出滑到一半又点开，直接滑回来，不排队、不重播。
- **输入穿透**：进场中与退出中不挂遮罩 `clickable`、不挂面板 `draggable`，
  Compose 命中测试直接落到下层（底部导航 / 课表网格 / 考试列表）；
  只有卡片停稳后遮罩才接管「点外部关闭」。
- **无锁**：移除 `dismissing`，快速连点、连开不同卡片都即时生效。
- **调用点**：`AppRoot` / `ExamScreen` 用 `lastSelected` / `lastDetail` 数据快照保留离场内容；
  `onTab` 同步清课程卡片，切页与卡片离场并发；考试卡片删除按钮在退出期间不再响应，避免重复删除。
- **动画规格不变**：弹簧上滑、遮罩 alpha 跟随位移、180ms 下滑、拖动跟手，与 1.2.3 完全一致。

### 边界

- 卡片**停稳后**点遮罩仍是「关闭」（标准模态语义），但关闭立即生效，不需要等动画。
- 项目未引入 `compose-ui-test`，并发行为用源码契约单测锁定；动画手感仍需真机确认。

### 验证

- 新增 9 个并发契约用例，全套 **159 个单测 0 失败**；lint、release 构建、产物校验 7 项通过。

---

## [1.2.5] — 2026-11-26

数据修复：教务考试页「考试安排」列的时间区间终于被读出来了。

### 修复

- **时间整列漏读**：真机截图确认本校考试表表头是
  `课程名称 | 考试类别 | 考试日期 | 考试安排 | …`，值为 `16:20~18:00`。
  解析器此前只把带「时间」二字的列名映射成时间列，「考试安排」被判为无字段 →
  3 场考试全部落成当天 00:00，界面显示「时间待定」。
  现在补上「考试安排 / 考试时段 / 时段」等别名，并增加**整行单元格区间兜底扫描**：
  即使学校再换列名，只要单元格里有完整 `HH:mm` 区间就能读到；扫描时只认完整区间、
  不认孤立时钟，避免把课程编号误判成开考时刻。
- **全角标点**：新增共用 `TimeFormats`，把 `～`（U+FF5E）、`〜`（U+301C）、`：`、
  `－`、`—` 等折叠为 ASCII 后再匹配；网页解析与粘贴导入共用同一套规则。
- **未排考占位行**：「时间未安排」「待定」按空值处理，不再可能混进地点 / 备注。
- **粘贴导入**：修掉日期时间在前时，区间后半段（`~18:00`）残留成科目名的问题，
  改为按匹配区间做掩码擦除。
- **刷新时的 id 稳定**：`ExamMerge` 增加「科目 + 日期 + 地点 + 座位」次级指纹。
  教务后来补上具体时刻（00:00 → 16:20）时仍认作同一场考试，不换 id，
  Toast 报「更新」而不是「新增」。

### 注意

- 手机里已有的 3 场「时间待定」是旧解析结果落盘的数据。装好新版后
  **点一次右上角「刷新」**即可用当前有效会话重新抓取并补全时间；不会重复生成。

### 验证

- 新增 8 个回归用例（按真机截图逐行复刻的表格、全角分隔符、未标注列扫描、
  无虚假时间、粘贴导入、合并 id、源码契约），全套 **150 个单测 0 失败**。

---

## [1.2.4] — 2026-11-26

界面收敛：三个页面标题统一、校区切换改用滑块、考试页去掉面向开发者的说明文字。

### 显示

- **标题字号统一**：课表页「课表」原来用 `AppType.Title`（20sp），考试 / 设置用
  `AppType.Large`（28sp）。统一为 `AppType.Large`。
- **校区切换滑块**：复刻底部导航栏的「滑动胶囊」——`BoxWithConstraints` 量出半宽，
  `animateDpAsState` + `spring(0.8f, 520f)` 让选中胶囊在「龙湖/凤阳」与「滁州」之间滑过去，
  文字颜色同步渐变；替换原来两个格子各自 `animateColorAsState` 变底色的做法。
- **考试页精简**：标题与三个按钮之间不再放摘要、批次说明、「重新抓取当前批次」、
  失败面板、「查看抓取诊断」、颜色图例等调试性文字；空状态只留一句「暂无考试安排」。
  三个功能按钮、刷新、列表与底部详情卡片全部保留，交互不变。

### 修复

- **Toast 事件从未被收集**：`AppViewModel.events` 是 `Channel` 转成的 Flow，但
  `MainActivity` 里没有收集者，用例层 `notify(...)` 发出的提示其实一直没显示。
  现在在 `ChronoApp` 用 `LaunchedEffect(vm) { vm.events.collect { vm.toast(it) } }` 接通。
  考试页删掉常驻失败文案后，失败 / 未识别到安排改由 Toast 反馈，且明确告知「已有考试未改动」。

### 验证

新增 4 个回归用例；全套 142 个单测、lint、release 构建、产物校验 7 项通过。

---

## [1.2.3] — 2026-11-26

按真机反馈统一底部卡片风格、精简考试详情字段、修正校区名称。

### 显示

- **底部卡片统一**：把课程详情 `CourseSheet` 的弹出方案抽成共用组件 `AppBottomSheet`
  （弹簧上滑进场、遮罩透明度跟随面板位移连续变化、180ms 下滑退出、下拉/点遮罩/返回键关闭、
  拖动跟手）。课程详情与考试详情现在**复用同一份实现**。移除了 1.2.2 考试卡片自带的
  固定黑色遮罩——它会在卡片上方产生闪烁感，且与课程卡片风格不一致。
- **日期与时间合并**：用户指出「日期本来就是考试时间」，详情卡片不再拆成「日期 / 时间」两行，
  改为一行「考试时间」（`12月11日 周五 · 时间待定`）；解析器生成的
  「教务系统未提供具体时间」自动备注不再重复展示；`timeLabel()` 文案精简为「时间待定」。
- 考试详情按钮与课程详情对齐：次要操作用文字按钮，底部统一为「关闭」按钮；
  删除后走完整的退出动画再收起，不再瞬间消失。

### 修正

- 校区显示名由「凤阳」改为**「龙湖/凤阳」**：`Campus.FENGYANG` 的 `label` 改为
  「龙湖/凤阳校区」，新增 `shortLabel = "龙湖/凤阳"` 供设置页分段按钮使用；
  作息副标题同步显示「龙湖/凤阳校区 · 第1节 08:00」。
  **枚举名与 `settings.json` 存储值仍为 `FENGYANG`**，旧设置不受影响。

### 验证

新增 5 个回归用例；全套 138 个单测、lint、release 构建、产物校验 7 项通过。

---

## [1.2.2] — 2026-11-26

真机反馈三连修：批次切换报 HTTP 500、考试列表显示过重、课表课程块要点击两次。

### 修复

- **批次切换 500**：1.2.1 界面上的「期末考试 / 期中考试 / 补考 / 缓考」是平台通行的
  `examType.id=1..4` **兜底猜测**，并非本校教务页面给出的选项；点击会拼出
  `?examType.id=1` 而缺失必需的 `examBatch.id`，服务端返回 HTTP 500（默认抓取用
  `examBatch.id=862` 不受影响，所以数据能抓到）。本次移除虚构选项，只展示页面真实候选；
  无候选时改为「当前批次 + 重新抓取」。数据页 URL 现在**始终携带 `examBatch.id`**，
  `examType.id` 仅在页面明确给出时作附加条件；抓取器还会忽略页面未提供的类型参数，自愈旧状态。
- **抓取诊断**：失败时输出完整过程日志（每次 GET 的 HTTP 状态码、候选批次、表格数、异常类型），
  不再只有一排「异常: 学校服务器返回错误」；每次动作清空旧诊断，避免重复堆叠。
  失败时明确提示「已有考试未改动」。
- **课表二次点击**：`tapGestureAt` 把回调 lambda 作为 `pointerInput` 的 key，按下反馈触发重组后
  手势协程被取消重启，第一下点击丢失。改用 `rememberUpdatedState` 固定 key，
  保留「位移超阈值不算点击」的防误触逻辑，单击即弹出课程详情。

### 显示优化

- 考试列表只显示**科目 + 考试时间**（保留蓝/淡黄来源发光点）；点整行从**底部弹出详情卡片**，
  展示日期、时间、地点、座位、课程代码、备注、来源，删除入口也收进卡片。
- 教务页面只给日期、不给具体时刻时，不再显示误导性的 `00:00`，改为「时间待定（以教务系统为准）」；
  这类考试当天不再被误判为「已结束」。

### 验证

新增 `ExamInteractionRegressionTest` 9 个用例；全套 133 个单测、lint、release 构建、产物校验 7 项通过。

---

## [1.2.1] — 2026-11-26

按用户真机反馈修复「教务导入识别不到考试」：改用与课表相同的两步法，并支持切换考试批次。

### 问题

真机点「教务导入」提示「没有识别到考试安排」。用户指出：**期中考试批次没有信息，只有期末考试有信息，教务页面可切换显示内容**。
上一版把 `examBatch.id=862` 写死，正好落在无数据的一档；且解析器只取日期行最多的一张表，
页面若把期中/期末分成多张表（tab 切换），会选到空表。

### 修复

- **两步法（对齐课表）**：先 GET `stdExamTable.action` 入口页，解析出可切换的考试批次/类型候选与 `semester.id`，再 GET `stdExamTable!examTable.action?...` 数据页。入口页 404 时回退默认批次，不阻塞。
- **自动优先期末**：候选里带「期末」字样的排在最前，自动选用；没有候选项时用 EAMS 公开的 `examType.id`（1 期末 / 2 期中 / 3 补考 / 4 缓考）做界面兜底，**不枚举、不扫描未知 ID**。
- **遍历全部表格**：解析页面里所有 `<table>`，各表独立识别表头并合并去重，避免期中空表遮住期末数据。
- **界面可切换**：考试页新增「切换考试批次 / 类型」列表，点「期末考试」即按该档重新抓取；选择会被记住，后续刷新沿用。
- **抓取诊断**：失败面板新增「查看抓取诊断」，展示入口页/数据页 HTTP 状态、候选批次、表格数与表头命中，便于真机一次定位页面结构，无需 USB 调试。
- **请求安全**：一次动作最多 2 次 GET（与课表一致），不重试、不并发、不遍历 ID；切换批次是用户主动操作，不受 30 秒节流但仍为单次请求。

### 验证

- `ExamEamsImportTest` 新增 6 个用例：入口页批次解析、期末优先、`examType.id` 切换、多表格（期中空表 + 期末有数据）、带学期参数拼 URL、两步法契约与安全约束。
- 全部单测、lint、release 构建、产物校验（7 项）通过。

---

## [1.2.0] — 2026-11-26

新增「教务导入」与「考试刷新」，考试数据可直接从校内教务系统读取。

### 新增（功能）

- **教务导入**：考试页最左侧新增蓝色主按钮「教务导入」，抓取后先弹预览浮层，用户确认才写盘。
- **考试刷新**：标题右侧新增「刷新」，抓取后直接合并并提示结果；**仅手动触发**，不进页面自动请求。
- **来源标注**：每条考试前有发光点区分来源——蓝色＝教务系统导入，淡黄色＝手工 / 粘贴导入；列表下方有图例。
- **登录续接**：会话失效时打开登录向导（账号密码已预填），滑块完成后自动续做本次教务导入 / 刷新，无需再点一次按钮。

### 实现要点

- 端点：`stdExamTable!examTable.action?examBatch.id=862`（用户提供的真实入口，经一次真人式 GET 确认：会话失效时 302 到统一身份认证）。
- `ExamFetcher`：单次请求、不重试、不扫描批次 ID、UA/Referer 与浏览器一致；UI 层 30 秒节流，避免给学校服务器异常流量。
- `ExamEamsParser`：HTML 表格 + JSON 双通道，中文表头别名映射，识别「第19周 星期一 14:30-16:30」时间段，跳过「考试情况尚未发布」占位行，未识别行明示不静默吞掉。
- `Exam.source`（`manual` / `EAMS`）与 `ExamCodec` v2：v1 老数据按手工兜底，仍拒绝未来版本。
- `ExamMerge`：刷新只替换教务记录，手工记录永久保留；指纹相同沿用原 id。按用户确认，**不做忽略集合**——删除的教务考试重新导入或刷新会正常回来。
- 解析 0 场或抓取失败时**不改动任何已有考试**。
- `LoginState.postLogin` + `LoginUseCase` 分派，登录后可抓课表或续做考试链路。

### 验证

- 新增 `ExamEamsImportTest`（11 用例：表格/JSON 解析、占位行、批次记录、合并覆盖、v1 兼容、端点与 UI 契约）。
- 全部单测、lint、release 构建、产物校验（7 项）通过。

### 已知限制

- `examBatch.id=862` 是当前考试批次常量，集中在 `AhstuEndpoints`；学校更换批次后需更新该常量（页面内出现的其它批次 ID 会被记录，但不会自动遍历）。
- 真实考试页 HTML 未能取样（本机抓包会话已过期，服务端只返回登录跳转），解析器按 EAMS 公开格式与合成样本编写，需真机首次导入时核对预览结果。

---

## [1.1.0] — 2026-11-26

新增「考试」模块（底部导航中间入口）。

### 新增（功能）

- **考试模块**
  - 底部导航从两格改为三格：课表 / 考试 / 设置（`Tab.Exam`，胶囊与图标同步适配）。
  - 新增 `Exam` 模型（科目、起止时间、地点、座位、课程代码、备注），与课表模型刻意分离——考试是确定日期的一次性事件，课表是周次节次的周期排课。
  - 新增 `ExamCodec`（带版本号 v1，拒绝未来版本）、`ExamDomain.derive`（即将到来/已结束分组）、`ExamTextParser`（宽松文本解析 + 预览确认）。
  - `Repo` 新增 `exams.json` 读写与清除，纳入 `Snapshot` 与 `clearAll()`。
  - `UiState.exams` + `StateStore` 增删改 + `AppViewModel` 转发（写盘 + 状态同步）。
  - `ExamScreen`：列表（即将到来/已结束）、手工录入表单、文本粘贴导入预览；全部复用现有设计系统，风格一致。
  - 数据只存本机私有目录，不联网、不上传。

### 验证

- 新增 `ExamModuleTest`（7 用例：编解码、版本拒绝、坏数据、派生分组、两种文本格式解析、未识别行保留）。
- 单测全部通过、lint、release 构建、产物校验 7 项全 OK。
- **仍需真机验证**：三格底部栏手感、录入表单与文本导入在真机的交互。

### 交付

- 版本升至 `versionCode 6` / `versionName 1.1.0`；产物
  `deliverables/ChronoTable-1.1.0-release-1e1602c.apk`。1.0.4 包移入 `deprecated/`。

---

## [1.0.4] — 2026-11-26

新增「记住账号密码」，减少更新课表时的重复输入；刷新改为会话优先。

### 新增（功能）

- **凭据加密记忆（默认开启）**
  - 新增 `SavedCredentials` 模型与 `CredentialsCodec`，落盘到应用私有目录 `credentials.enc`。
  - `KeystoreCrypto` 增加独立密钥 alias `chronotable_credentials`（与会话 `chronotable_session` 隔离），AES-GCM 加密，密钥不出 TEE。
  - `Repo` 增加凭据的加密读写与 `KeyedLock` 保护；`clearAll()` 一并清除。
  - `Settings.rememberCredentials` 默认 true；登录表单与设置页都有开关，关闭时立即删除已存凭据。
  - 打开登录页时用已存凭据自动预填账号密码；登录成功后加密保存。

- **刷新改为会话优先（静默更新）**
  - 课表页刷新入口改为 `AppViewModel.refresh()`：先用已存 Cookie 探测会话（`TimetableFetcher.probe()`）。
  - 会话有效：直接静默抓取课表（零输入、无滑块），成功自动回课表；失败面板可见。
  - 会话失效：打开登录向导，账号密码已自动填好，**只需完成滑块**（滑块是学校风控，不做绕过）。

### 安全边界

- 密码明文只在内存中短暂存在；凭据文件加密、不入库、不进日志/诊断。
- 「记住」默认开启但用户可随时撤销；清除数据一并删除凭据。
- UI 文案如实说明：会话有效期内免输入；会话过期仍需滑块。

### 验证

- 新增 `CredentialsStorageTest`（Codec 往返、坏数据回退、Repo 存取清除、默认开启）。
- 单测全部通过、lint、release 构建、产物校验 7 项全 OK。
- **仍需真机验证**：会话有效期内的静默刷新、会话失效后的自动预填 + 滑块、开关与清除行为。

### 交付

- 版本升至 `versionCode 5` / `versionName 1.0.4`；产物
  `deliverables/ChronoTable-1.0.4-release-a373af2.apk`。1.0.3 包移入 `deprecated/`。

---

## [1.0.3] — 2026-11-26

修复真机反馈的"导入完成后无法回到课表主界面"问题。

### 修复（功能）

- **导入成功后卡在"完成 / 正在打开课表…"（致命）**
  - `TimetableImportUseCase.start()` 的成功分支原来只把 `phase` 设为 `Done`，
    从未把 `login.open` 置 false。而 `AppRoot` 以 `login.open` 决定是否渲染登录向导，
    于是 `LoginPhase.Done` 的兜底界面（"完成 / 正在打开课表…"）永久停留，
    用户必须彻底退出进程再重开才能看到课表。
  - 代码注释声称"成功后由本用例直接关闭登录层"，但实现里漏了这一步 —— 设计与实现脱节。
  - 修复：成功分支在数据落盘、切到课表 Tab 之后显式调用 `store.closeLogin()`。
  - 新增回归用例 `successfulImportClosesLoginOverlay`，用源码契约断言守护
    "成功分支必须关闭登录层"，防止同类"注释说关闭、代码忘了"的缺陷复发。

### 交付

- 版本号升至 `versionCode 4` / `versionName 1.0.3`；产物
  `deliverables/ChronoTable-1.0.3-release-ab6d3ee.apk`，SHA-256 见 `SHA256SUMS.txt`。
- 1.0.2 包因本缺陷移入 `deliverables/deprecated/`。

### 验证

- `:app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleRelease` 全部通过；
  `verify-release.sh` 7 项全 OK。

---

## [1.0.2] — 2026-11-26

修复导致"无法登录学校官网"的致命功能缺陷。这些缺陷在 1.0.1 中能编译、能通过单测和
release 构建，但功能完全失效 —— 参数缺陷靠静态检查拦不住，已补源码级回归测试。

### 修复（功能）

- **WebView 从未加载登录页（致命）**
  - `VerifyWebView.configureSchoolWebView()` 新增 `startUrl` 参数，并在所有回调装配完成后
    调用 `loadUrl(startUrl)`。此前 WebView 只被构造与配置，从未发起导航，页面永远空白，
    提示一直停在"正在打开学校登录页"。
  - 缺陷自初始提交 `ccc76a9` 起就存在，非 1.0.1 引入。

- **CAS 登录成功检测与回跳链矛盾**
  - `looksLoggedIn()` 原要求"含 `/eams` 且不含 `login.action`"，但 `casLoginUrl()` 的
    service 正是 `login.action`，CAS 成功后必然先回跳到 `login.action?ticket=...`，
    自动检测因此永远不命中。
  - 改为：`ticket=` 参数出现，或 host 为 `jwxt.ahstu.edu.cn` 且路径含 `/eams`，即判定已登录。

- **自动填表选择器与学校 Vue SPA 不匹配**
  - probe 抓包证实登录页是 Vue SPA（`login.html` 无任何 input，字段由 JS 动态渲染，
    无稳定 id/name，仅中文 placeholder + v-model）。
  - 注入脚本改为优先按 placeholder 文案（`请输入账号名` / `请输入登录密码` 等）定位，
    并沿父链检查可见性（Vue v-show 隐藏的 tab 不可填），保留 id/name 与首可见文本框兜底。
  - SPA 异步渲染导致 `onPageFinished` 时 DOM 可能还没有输入框，注入重试由 1 次改为
    4 次（0.8s/1.8s/3.5s/6s），依靠脚本内 `__ct_filled` 标志保证幂等。

### 修复（构建与交付）

- `tools/verify-release.sh` 修正 Windows（Git Bash）兼容性：工具带 `.exe`/`.bat` 后缀、
  `aapt2 xmltree` 属性名与值之间有资源 ID、签名校验改用 `java -jar apksigner.jar`，
  避免含空格路径下 `cmd //c` 解析失败。此前该脚本在 Windows 下会把合规产物误判为 FAIL。
- 版本号升至 `versionCode 3` / `versionName 1.0.2`；产物
  `deliverables/ChronoTable-1.0.2-release-f053425.apk`，SHA-256 见 `SHA256SUMS.txt`。
- 1.0.1 包因上述登录缺陷移入 `deliverables/deprecated/`。

### 验证

- `:app:testDebugUnitTest`（含 6 个新增登录回归用例）、`:app:lintDebug`、
  `:app:assembleRelease` 全部通过；`verify-release.sh` 7 项全部 OK。
- **仍需真机验证**：CAS 实际回跳形态、Vue SPA 输入框定位、滑块验证后的会话采集。

---

## [1.0.1] — 2026-11-26

本轮改动来自《ChronoTable 全维度质量评审报告》，逐条对应报告编号。

### 修复（阻断性）

- **A-01 发布包应用名 / 图标 / 产物落后**
  - 新增 `app/src/main/res/raw/keep.xml`，防止 `shrinkResources` 把自适应图标依赖的
    `@mipmap/ic_launcher_full`、`ic_launcher_round` 裁掉；
  - 新增 `tools/verify-release.ps1` / `tools/verify-release.sh`，发布前强制校验
    "应用名是中文 / mipmap ≥ 3 / ABI 仅 ARM / 签名有效"；
  - 旧包（应用名英文、图标缺失、含 x86）已移入 `deliverables/deprecated/` 并标注禁止分发。

- **A-02 文档与实现分叉**
  - `README.md` 重写：删除课程清单页、CSV/文本导入、`.ics` 导出、`LazyRow` 周次胶囊等
    代码中不存在的描述；每个功能标注实现位置。
  - `docs/ARCHITECTURE.md` 重写：加上 ✅/🚧/❌ 实现状态徽标，删除
    `UiState.outgoingWeek`、`ScheduleDomain.settleWeek`；新增"尚未实现"清单。

- **A-03 无 gradle wrapper / `local.properties` 指向错误**
  - 生成并提交 `gradlew`、`gradlew.bat`、`gradle/wrapper/*`；
  - `local.properties` 的 `sdk.dir` 改指真正的 SDK；新增 `local.properties.sample`；
  - `.gitignore` 覆盖 `tools/`、`build/`、`*.log`、`*.png`，并显式保留 wrapper jar；
  - 新增 `.github/workflows/android.yml`（单测 + lint + assembleDebug；打 tag 时构建 release 并跑产物校验）。

- **B-01 WebView 对任意 TLS 错误无条件放行**
  - `onReceivedSslError` 默认 `cancel()`；只有"学校域名 + `SSL_UNTRUSTED`（证书链不完整）"
    才 `proceed()`，其余（域名不匹配 / 过期 / 设备时间错误）一律中断并提示（`ui/login/SchoolWebSecurity.kt`）；
  - 启用 `setSafeBrowsingEnabled(true)`，关闭 `javaScriptCanOpenWindowsAutomatically`；
  - 签名口令从 `app/build.gradle.kts` 移除，改由环境变量 / `local.properties` 提供；
    缺失时 release 构建明确失败，不再静默使用弱口令。

- **B-02 WebView 不可用的 ROM 上必崩**
  - 新增 `CrashGuard`（`Application.onCreate` 装全局未捕获异常处理，落盘 `filesDir/logs/crash-*.txt`，保留 3 份）；
  - `WebView(ctx)` 构造包 `runCatching`，失败时渲染可读错误页（"请在应用商店安装 Android System WebView"）；
  - Compose 侧提供 `ErrorBoundaryHost` 统一的"降级页 + 重试"宿主。

- **B-03 登录回调跨线程 / 注入失败无提示**
  - Cookie 采集在 IO 线程，结果切回主线程再提交状态；
  - 会话交付改为**幂等**：页面完成 / 轮询 / 按钮三处触发只会导入一次；
  - `injectCredentials` 读取 JS 返回值，找不到输入框时明确提示"请手动输入学号与密码"。

- **B-04 开学日期双写源且永不过期**
  - `settings.firstMondayOverride` 成为唯一权威值，`setFirstMonday` 只写 settings；
  - 新增 `Settings.firstMondayTermId`，override 只在同一学期内生效；换学期导入时自动作废并提示；
  - 设置页显示当前生效值的来源（"来自教务系统" / "你手动设置（仅本学期有效）"）。

- **B-05 `Clock.now()` ≠ `Clock.tick()`，每次状态更新都重算整张课表**
  - `Clock` 只保留一个 `now()`（截到分钟），`now() == tick()` 恒成立；
  - `ScheduleView` 缓存从 `by lazy` 改为 `StateStore` 内的显式 `derivedKey`/`derivedView`，
    缓存键只有 `timetable / settings / pinnedWeek / today`，**时钟变化不再触发重算**；
  - 时区固定 `Asia/Shanghai`，不跟随设备。

- **B-06 `retry()` 可重入导致界面卡在"正在读取课表"**
  - `TimetableImportUseCase.start()` 返回"是否真的启动了"，调用方据此回滚；
  - `retry()` 与 `onCookies()` 在已有任务时不再把 phase 置为 `Fetching`；
  - `cancel()` 递增序号，被取消的任务无法再写状态。

- **B-07 课表网格没有滚动容器，`rowHeight` 死常量**
  - 行高改为 `max(可用高度/节数, GridMetrics.rowHeight)`：放得下等分铺满，放不下进入 `verticalScroll`；
  - `floor` 取整改为按像素四舍五入，消除底部累计误差；
  - 课程块补 `semantics{ contentDescription }`，读屏可播报"课程名 / 周几第几节 / 周次 / 地点"。

### 修复（高优先级）

- **H-01** 课程名取法重写：`C++(1)`、`（实验）课程导论` 不再被截断或整条丢弃。
- **H-02** 相邻小节合并条件补上 `weeks` 与 `teacher`；`parseWeeks` 现在能识别 `1-8周` 简写
  （旧代码不认这种写法，整格退回"每周"，导致不同周次被错误合并）。
- **H-03** `SchoolHttp` 超时改为构造参数；`TimetableFetcher` 增加无网预检与
  "仅对网络类错误重试 1 次"；无网时立即报错而不是等 12 秒超时。
- **H-04** 新增 `FetchError.Offline / Forbidden / NotFound / Unknown`，
  4xx 不再被当成 HTML 继续解析成"这学期没排课"。
- **H-05** `weeksLabel()`：单双周必须带起止（`单周 1-15`）；起点非第 1/2 周时保留真实周次
  （`3,5,7,9周(单)`）；压缩逻辑统一委托 `CourseText.compressWeeks`。
- **H-06** 课程详情拖动改为直接写 `Animatable`（不再每帧 `launch` 一个协程），
  关闭动画改为固定移到全屏高度。
- **H-07** `TextAction`、`RefreshAction`、`StepButton`、Tab 项全部提升到 ≥48dp 热区。
- **H-08** 底部 Tab（`Role.Tab` + `selected` + `contentDescription`）、上一周/下一周、
  课程块补无障碍语义。
- **H-09** 深色模式：`ChronoColors` 提供浅/深两套，`AppColor` 改为 Composable 属性；
  `themes.xml` 拆 `values-night`；Manifest 不再声明 `uiMode` 配置变更。
- **H-10** `followToday` 从死开关变成真实行为：关掉后打开应用停在第 1 周。
- **H-11** 只打 ARM ABI（`abiFilters`）；`deliverables` 中旧包的 x86 库随之消失。
- **H-12** `TimetableCodec.decode` 校验 `v`，未知版本返回 null 而不是静默读错字段；
  `Settings` 增加 `schema` 版本号。

### 修复（中低优先级）

- **M-01** `pressSpec` 由无时长弹簧改为 `tween(130, FastOutSlowIn)`；动效时长集中到 `Motion` 常量。
- **M-04** 加载页加文案（"正在读取本地课表…"）；失败面板新增「复制技术细节」（自动抹 token）。
- **M-06 / M-07** `WebCookies.lastSource` 加 `@Volatile`；数据库读取失败时记录原因；
  域名规范化统一到 `SchoolHttp.normalizeHost`（`www.` 与 `.` 前缀处理一致）。
- **M-09** 删除死资源 `res/xml/file_paths.xml`、未使用的 `fraction()`；
  `DebugReceiver` 加 signature 级权限。
- **M-10** 诊断日志中的 URL 只保留 host + path（不再把 `?code=`/`ticket=` 写进面板）。
- **M-11** `lint { abortOnError = true }`；`lint.xml` 删除已无对应代码的
  `TrustAllX509TrustManager` 忽略项（与 B-01 的立场冲突）。
- **M-12** `versionCode` 2 / `versionName` 1.0.1；新增本文件。
- **M-13** 同 B-05：`scheduleView` 不再随每次 `copy()` 重算。
- **M-14** `configChanges` 只保留 `keyboardHidden`；`themes.xml` 使用 DayNight 系父主题。
- **M-15** 覆盖 `onJsAlert` / `onJsConfirm`；`mixedContentMode` 设为
  `MIXED_CONTENT_COMPATIBILITY_MODE`；UA 处理加保护；`mediaPlaybackRequiresUserGesture = true`。

### 工程

- 新增 `app/src/test/java/dev/chronotable/core/RegressionFixesTest.kt`：19 个回归用例，
  每个用例注释标注对应报告编号。
- 单元测试总数 69 → **88**，全部通过；`lint` 在 `abortOnError = true` 下通过。
- 修掉一个 lint 发现的真实缺陷：`window.isNavigationBarContrastEnforced`（API 29）
  在 minSdk 26 上会崩，已加版本判断。

---

## [1.0.0] — 2026-11-25

初版。已知问题见《ChronoTable 全维度质量评审报告》（43 条：阻断 10 / 高 12 / 中低 15 / 规划 6）。