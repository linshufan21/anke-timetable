# ChronoTable（安科课程表）全维度项目质量评审报告

| 项 | 内容 |
|---|---|
| 评审对象 | `dev.chronotable` v1.0.0（versionCode 1），Android 单模块应用 |
| 代码基线 | `.agents/worktrees/ahstu-course-app` @ `ccc76a9`，主源码 37 个 `.kt` / 5 693 行，测试 8 个文件 |
| 产物基线 | `deliverables/ChronoTable-1.0.0-release.apk`、`deliverables/ChronoTable-1.0.0-debug.apk` |
| 评审方式 | 全量源码静态走查 + 构建配置与产物取证（aapt2 dump / apksigner / APK 解包）+ 既有测试用例覆盖分析 |
| 评审日期 | 2026-11-26 |
| 结论 | **不建议以当前产物对外发布**。共 43 条问题：阻断 10 条（发布包应用名/图标错误、发布 APK 落后源码、文档与实现分叉、无 gradle wrapper、签名口令硬编码、WebView 证书放行、WebView 不可用必崩、开学日期双写源、时钟缓存失效、网格无滚动容器）、高优先级 12 条、中低优先级 15 条、规划项 6 条。修复阻断项后可直接发版，其余按 §8 节奏滚动迭代 |

---

## 0. 评审范围与框架映射说明（**必须先读**）

本应用**没有服务端，也没有业务 HTTP API**。它是一台"只在手机上跑"的单机应用：用内嵌 WebView 完成学校统一身份认证，复用会话 Cookie 以浏览器方式 GET 教务系统页面，解析后存本地。因此本报告对原评审提纲做如下等价映射，后续所有结论都以本映射为准（否则会产生"评审了不存在的模块"的假阳性结论）。

| 原提纲分类 | 本项目的实际对应物 | 证据 |
|---|---|---|
| 后端服务 | `core/net`（SchoolHttp、TimetableFetcher、WebCookies）+ `core/parse`（AhstuParser、HtmlTableParser） | 无自定义服务；`SchoolHttp` 只访问 `jwxt/sfzt.ahstu.edu.cn` |
| 接口契约（DTO→api→domain→ui 三层） | 三段映射：① 学校页面 HTML / JS → `Course`/`Timetable`（**唯一契约边界**）；② `TimetableCodec` 磁盘 JSON（v=2，带版本号）；③ `ScheduleDomain` → `ScheduleView`（纯派生模型） | `core/model/Course.kt`、`core/store/TimetableCodec.kt`、`core/domain/ScheduleDomain.kt:34` |
| 数据层 / 存储 | 应用私有目录三个文件：`timetable.json`、`session.enc`（AES-GCM）、`settings.json` | `core/store/Repo.kt:32` |
| 课程增删改查 / 分类 / 学期 / 校区 / 权限 | 无 CRUD（课表只读导入）；类别维度 = 校区作息 `Campus`；学期 = `Semester` + `SchoolCalendar`；权限 = 学校 SSO 会话 Cookie 是否有效 | 全局 `/apiModel/` 业务搜索无"课程分类"实体 |
| 接口入参校验 / 幂等 | 等价物 = 抓取参数与页面结构校验（`TimetableFetcher`）、重复提交去重（`SingleFlight`、`TimetableImportUseCase`） | `core/async/Concurrency.kt:85`、`app/login/TimetableImportUseCase.kt:44` |
| 日志与告警 | 错误面板 `Diagnostics` + `FetchError` 分类 + `tools/*.log`（构建期，非运行时） | `app/state/StateStore.kt:59`、`core/net/TimetableFetcher.kt:29` |
| 前后端联调环境 | 只有"开发（ADB / DebugReceiver）"与"正式（release）"两档，**没有测试环境**；学校域名硬编码为常量 | `core/net/TimetableFetcher.kt:14`、`app/build.gradle.kts` |

> **方法学声明**：下文所有"不符 / 缺失"结论均给出可复核位置。对**未能静态取证**的项（例如 `overScrollEffect()` 在 Compose 1.9+ 是否被系统强制拉伸，见 `M-01`）明确标注"需真机验证"，不臆断。

---

## 1. 结论摘要

### 1.1 分级统计

| 等级 | 编号前缀 | 条数 | 含义 |
|---|---|---|---|
| 【阻断性缺陷 · 必须修复】 | `A-01..03` / `B-01..07` | 10 | 不修就不能发版，或会造成用户可感知的严重错误 |
| 【高优先级优化】 | `H-01..H-12` | 12 | 发版后第一个迭代内完成 |
| 【中低优先级体验优化】 | `M-01..M-15` | 15 | 两个迭代内滚动完成 |
| 【后续迭代规划项】 | `N-01..N-06` | 6 | 架构/能力演进 |

### 1.2 最关键的 5 条结论

1. **[A-01] 发布包的应用名是英文 `ChronoTable`，不是"安科课程表"，且图标依赖资源被 shrinkResources 裁掉。** 直接从 release APK 取证：`string/app_name = "ChronoTable"`；debug 包为 `"安科课程表"`；release 资源表只有 `mipmap/ic_launcher` 一个入口，而 `ic_launcher.xml` 引用的 `@mipmap/ic_launcher_full` 与 `AndroidManifest` 的 `android:roundIcon="@mipmap/ic_launcher_round"` **均不在资源表中**。发布 APK（19:21 构建）早于资源修改（20:06），仓库内也没有当前源码的成功 release 构建记录。
2. **[A-02] 两套"课表"实现并存且互相矛盾。** 根目录 `README.md` 描述的 9 门课/课程清单/课程详情/本周课程/导出 `.ics`/CSV 粘贴导入/`WeekStrip` 周次胶囊——在当前源码中**全部不存在**（`StateStore.kt:18` 注释"课程模块已按需求删除"）；反过来 `docs/ARCHITECTURE.md:89`、`ui/screens/ScheduleScreen.kt:51`、`ui/shell/AppRoot.kt:71` 描述的 `outgoingWeek`、双 Tab 常驻等机制也不存在。文档与实现已经分叉到"照着文档验收必挂"的程度。
3. **[B-04] 开学日期双写源且永不过期 → 跨学期整学期错位。** `setFirstMonday` 同时写 `settings.firstMondayOverride` 和 `timetable.semester.firstMonday`，而 `ScheduleDomain.resolveFirstMonday` **无条件优先** override，全工程**没有任何清除逻辑**。新学期导入后"第几周"仍沿用上学期日期，用户设置页也看不出异常。
4. **[B-01] 安全姿态两处硬伤。** ① release 签名口令明文硬编码（`chronotable2026`）。② `VerifyWebView.onReceivedSslError` 对**任意** TLS 错误无条件 `handler.proceed()`，且未启用 Safe Browsing —— 校园 WiFi 中间人可伪造登录页窃取学号密码。
5. **[B-07] 课表网格没有任何滚动容器。** `ScheduleGrid` 内只有 `BoxWithConstraints`+`Box`，行高 `floor(availPx / count)` 恒铺满；`GridMetrics.rowHeight`（34dp，约定"矮屏改滚动"）全工程零引用。字号放大 / 横屏 / 分屏 / `unitCount` > 12 时课程块被压扁裁切。

> 注：`A-03`（无 gradle wrapper）、`A-02`（文档与实现分叉）、`B-02`（无全局崩溃兜底）同样属阻断级，见后续章节。

---

## 2. 阻断性缺陷（必须修复）

> 编号规则：`A-` 配置/产物/架构层，`B-` 代码层。每条含 **位置 / 描述 / 风险 / 整改方案 / 验收标准**。

### A 组：构建配置与发布产物

#### A-01 发布包应用名丢失为英文，图标资源被裁剪，发布 APK 落后于源码
- **位置**：`app/src/main/res/values/strings.xml`、`app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`、`app/build.gradle.kts`（`isShrinkResources = true`）、`deliverables/ChronoTable-1.0.0-release.apk`
- **问题描述**：
  - release APK 资源表实测 `string/app_name` = `"ChronoTable"`；debug APK 为 `"安科课程表"`。同一份 `strings.xml` 不可能产出两种结果 → 发布包是在改名前构建的（APK mtime 19:21:29 < `strings.xml` mtime 20:06:54）。
  - release 资源表 `type mipmap entryCount=1`，仅 `ic_launcher`；`ic_launcher.xml` 的 `<background android:drawable="@mipmap/ic_launcher_full"/>` 与 manifest 的 `roundIcon="@mipmap/ic_launcher_round"` 均缺失。`shrinkResources` 会把"只在 XML drawable 内被引用"的资源判为无用。
  - 结论：**仓库中没有一份可复现当前源码的 release 构建**；`deliverables/` 里的正式包是旧版本。
- **风险等级**：**阻断（高）**。用户看到英文名 + 可能无图标的 App；审核（如有）会以"与实际功能/名称不符"驳回。
- **整改方案**：
  1. 从干净状态重跑：`./gradlew clean :app:assembleRelease`，记录构建日志到 `docs/build-log.txt`。
  2. `shrinkResources` 与自适应图标冲突：在 `res/raw/keep.xml` 中显式保活，或在 `mipmap-anydpi-v26/ic_launcher.xml` 里改用 `@drawable/` 引用并确保 drawable 也在资源表中：
     ```xml
     <!-- app/src/main/res/raw/keep.xml -->
     <resources xmlns:tools="http://schemas.android.com/tools"
         tools:keep="@mipmap/ic_launcher,@mipmap/ic_launcher_full,@mipmap/ic_launcher_round"/>
     ```
  3. 构建后加一道产物校验（脚本或 CI）：`aapt2 dump resources app-release.apk | grep -A1 app_name` 必须为中文，`mipmap entryCount` 必须 ≥ 3。
  4. `deliverables/` 只放"由当前 HEAD 构建并通过校验脚本"的包，文件命名带 commit 短 sha：`ChronoTable-1.0.0-release-ccc76a9.apk`。
- **验收标准**：`aapt2 dump badging` 输出 `application-label:'安科课程表'`；设备桌面图标正常显示；`deliverables` 与 `app/build/outputs` 的 APK SHA-256 一致。

#### A-02 文档与实现分叉：README / ARCHITECTURE 描述的功能大面积不存在
- **位置**：`README.md` 第 3、4、6 节；`docs/ARCHITECTURE.md` 第 89–96 行、118–128 行；`app/src/main/java/dev/chronotable/app/state/StateStore.kt:18`
- **问题描述**（逐条核对）：

| 文档声称 | 代码事实 |
|---|---|
| 三个 Tab：周视图 / 课程清单 / 课程详情 / 本周课程 | `enum class Tab { Schedule, Settings }`，仅两个 Tab |
| 「手动粘贴课表」「CSV 导入」 | 全工程无相关实现（`grep` 无匹配） |
| 「导出 `.ics`」「复制文本」 | 无实现；`res/xml/file_paths.xml` 定义了 `cache-path export/` 但无任何使用方 |
| 《周次胶囊条用 LazyRow》《按周次胶囊切周》 | `WeekStrip.kt` 只有 `‹ ›` 步进按钮，无 LazyRow |
| 「68 个单元测试」 | 测试文件 8 个；`build/test-results` 无"68 测试"证据 |
| `UiState.outgoingWeek` 冻结旧周内容 | 字段不存在（`grep outgoingWeek` 只命中注释） |
| `ScheduleDomain.settleWeek` | 函数不存在 |
| `GridMetrics.rowHeight` 矮屏改用滚动 | 常量从未被引用 |

- **风险等级**：**阻断（中高）**。文档是本次评审的输入，也是后续维护者和验收的判据；文档错 = 所有验收结论不可信。
- **整改方案**：
  1. **以代码为准**重写 `README.md` 第 3、4 节，删除不存在的功能描述。
  2. `ARCHITECTURE.md` 增加"实现状态"徽标：`✅ 已实现 / 🚧 计划中 / ❌ 已移除`，对每条"硬规矩"标注对应代码位置（文件:行）。
  3. 引入**文档-代码一致性检查**：`M-11`。
  4. 在 `docs/` 下新增 `CHANGELOG.md`，把"课程模块移除"这类重大变更显式记录。
- **验收标准**：按 README 的"三步使用流程"在真机走通，零偏差；文档中不再出现代码中不存在的符号（可用 `grep` 批量核对）。

#### A-03 仓库内无 `gradle/wrapper`，`local.properties` 的 `sdk.dir` 指向仓库自身
- **位置**：工程根（缺 `gradlew` / `gradlew.bat` / `gradle/wrapper/*`）、`local.properties:1`、`README.md:103-115`
- **问题描述**：
  - 初稿把"无 wrapper"列为 A 组，与 `A-01` 并列时编号重复；此处更正编号并归入构建阻断项。README 要求执行 `.\tools\gradle\gradle-9.9.2\bin\gradle.bat`，即**依赖仓库内 1GB+ 的 Gradle 发行包**，别人 clone 后无法直接构建。
  - `local.properties` 写成 `sdk.dir=E:\...\ahstu-course-app`，把 SDK 目录指到工程根本身（真正的 SDK 在 `tools/sdk`）。该文件本应被忽略（`.gitignore` 已含），但工程里存在且内容错误。
  - 无 CI 配置（`.github/` 不存在）。
- **风险等级**：**阻断（中）**。新环境构建 100% 失败，等于项目不可移交。
- **整改方案**：
  1. `gradle wrapper --gradle-version 9.9.2` 生成 wrapper 并提交（`gradlew`、`gradlew.bat`、`gradle/wrapper/gradle-wrapper.{jar,properties}`）。
  2. 删除 `local.properties`，改为 README 中说明 `sdk.dir=<path>/tools/sdk`，或提交 `local.properties.sample`。
  3. `.gitignore` 增加：`tools/gradle/`、`tools/sdk/`、`*.log`、`app/build/`、`build/`、`.kotlin/`。
  4. 增加最小 CI（GitHub Actions / 本地脚本均可）：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`。
- **验收标准**：在一台干净机器 `./gradlew assembleDebug` 成功；CI 绿。

### B 组：代码级致命缺陷

#### B-01 WebView 在证书错误时直接放行，且未启用安全浏览
- **位置**：`app/src/main/java/dev/chronotable/ui/login/VerifyWebView.kt:195-203`、`:148-161`
- **问题描述**：
  ```kotlin
  override fun onReceivedSslError(view, handler, error) {
      onHint("证书提示（已继续）：${error?.primaryError ?: 0}")
      handler?.proceed()          // ← 无条件放行
  }
  ```
  - 所有 TLS 错误（主机名不匹配、自签名、证书过期、中间人）都被放行，攻击者可在校园 WiFi 下伪造 `sfzt.ahstu.edu.cn` 登录页，用户输入的密码（`CredentialsScreen` 收集、`injectCredentials` 注入）会被直接窃取。
  - `settings` 中未调用 `WebSettings.setSafeBrowsingEnabled(...)`；`javaScriptCanOpenWindowsAutomatically = true` 同时 `setSupportMultipleWindows(false)`，语义自相矛盾。
  - 代码注释称"学校证书链不完整很常见"——这是**恰好该修证书/对该域名 pin 公钥**的场景，不是放行全部错误的理由。
- **风险等级**：**阻断（高）**。
- **整改方案**：
  1. 默认 `handler.cancel()`，仅在**白名单域名 + 证书链完整但缺中间证书**的特定错误码下放行，并且只对该域名：`error.primaryError in {SSL_UNTRUSTED_CA}` 且 `error.url` host ∈ `ahstu.edu.cn` 才 `proceed()`；否则 `cancel()` 并提示"学校站点证书异常，请勿在不可信网络下登录"（见 `M-01`）。
  2. `settings.setSafeBrowsingEnabled(true)`（API 26+ 可用）。
  3. 关闭 `javaScriptCanOpenWindowsAutomatically`。
  4. 对 `jwxt/sfzt` 配置 `network_security_config.xml` 的 `pin-set`（可选，后期 `N-03`）。
- **验收标准**：用 Charles/Fiddler 中间人后登录页不再可交互；正常校园网络下登录不受影响。

#### B-02 `MainActivity` 无任何错误边界；WebView 不可用的 ROM 上必崩
- **位置**：`app/src/main/java/dev/chronotable/MainActivity.kt:17-31`；`ui/login/VerifyWebView.kt:143`（`WebView(ctx)` 构造）
- **问题描述**（剔除了初稿中不成立的推断）：
  - `setContent { ChronoApp() }` 外没有 `Thread.setDefaultUncaughtExceptionHandler`，Compose 树内也没有局部错误边界。**已核对：`Repo` 的 `read/write/clear` 与 `TimetableCodec` 的编解码全部包在 `runCatching` 内（`Repo.kt:71-99`、`TimetableCodec.kt:49`），解析层 `AhstuParser`/`HtmlTableParser` 不抛受检异常——初稿"读加密文件会崩溃"的说法不成立，此处更正。**
  - **真正确定会崩的路径**：`WebView(ctx)` 在未安装/被禁用 WebView 的 ROM（Android 7+ 的 `MissingWebViewPackageException`）、或 WebView 数据目录损坏时直接抛出；`VerifyWebView` 与 `MainActivity` 均未捕获。华为鸿蒙 / 部分魔改 ROM 会禁用系统 WebView。
  - 次要：`verifyWebView` 未处理 `WebSettings` 在低内存下抛出的 `IllegalStateException`。
- **风险等级**：**阻断（中）**。在特定 ROM 上"一进登录页就闪退"，且用户无任何可用功能。
- **整改方案**：
  1. 新增 `app/CrashGuard.kt`：`Application.onCreate` 装 `Thread.setDefaultUncaughtExceptionHandler`，把异常写到 `filesDir/logs/crash-<ts>.txt`（保留 3 份）后再交给原 handler。
  2. `WebView` 构造包 `runCatching`，失败时进入专用错误页："你的系统缺少 WebView 组件，请在应用商店安装/启用 Android System WebView"。
  3. `AppRoot` 顶部包一层 `remember { mutableStateOf<Throwable?>(null) }` + `runCatching` 渲染的 `ComposeErrorBoundary`，把崩溃降级为"重试"。
- **验收标准**：在 WebView 被 `pm disable` 的模拟器上启动，显示可理解的错误页而非闪退；注入 `throw RuntimeException()` 后进入错误页。

#### B-03 登录会话采集回调跨线程、跨生命周期，注入失败无提示（首屏主流程的"点了没反应"）
- **位置**：`ui/login/VerifyWebView.kt:80-81`、`:179-183`、`:234-238`、`:243-252`、`:268-323`
- **问题描述**（已更正初稿的错误判断）：
  - **初稿不成立的说法**：`ExecutorService.shutdown()` 的语义是"拒绝新任务、执行完已排队任务"，因此"已提交任务被丢弃"是错的。特此更正。
  - **真实问题 1（跨线程写状态）**：`onLoggedIn(snap)` 在 executor 线程（`onPageFinished` 的 `:182`、按钮的 `:236`、轮询的 `:248`）被调用，它会一路 `vm.finishWebLogin` → `store.updateLogin{...}` → 触发 Compose 重组。`MutableStateFlow` 本身线程安全，但**回调时 `VerifyWebView` 可能已因 `phase` 切换而处于销毁中**，`context` 与 `webView` 已不保证有效。
  - **真实问题 2（轮询兜底脆弱）**：`LaunchedEffect` 里的 `while (true) { delay(1200); if (webView != null && looksLoggedIn(webView!!.url.orEmpty())) ... }` 用非空断言取 `url`；WebView 被销毁后再取 `url` 在部分 ROM 会抛 `IllegalStateException`。
  - **真实问题 3（注入失败静默）**：`injectCredentials` 返回 `'no-form:N'` 或 `'skip'` 时，`evaluateJavascript` 的 callback 传的是 `null`，**没有任何分支处理**。若学校页面改版导致找不到输入框，用户以为"密码已自动填好"，实际上表单是空的。
- **风险等级**：**阻断（中）**——首屏主流程，失败无感知。
- **整改方案**：
  1. 抽出 `app/login/SessionSnapshotter.kt`，由 `AppViewModel` 在 `viewModelScope.launch(Dispatchers.IO)` 中采集会话；`VerifyWebView` 改为只发 `onLoginDetected: () -> Unit` 事件，不持有 `Context`。
  2. 所有回调统一切主线程：`withContext(Dispatchers.Main)` 后再调 `vm.finishWebLogin`。
  3. 轮询改 `snapshotFlow { webView?.url }.filter { it != null && looksLoggedIn(it) }.first()`，去掉 `!!`。
  4. `injectCredentials` 的 `evaluateJavascript(js) { result -> if (result != "\"ok\"") onHint("未能自动填写，请手动输入") }`。
- **验收标准**：旋转屏幕 / 切后台 / 连点按钮 3 次，均只触发一次导入且均能完成；模拟注入失败时可见提示。

#### B-04 开学日期存在两个写源（`settings.firstMondayOverride` 与 `timetable.semester.firstMonday`），且用户手填值永不失效，跨学期会整学期错位
- **位置**：`app/AppViewModel.kt:115-123`（`setFirstMonday`）、`app/state/StateStore.kt:224-240`（`saveSettings` / `rebuildSlots`）、`core/domain/ScheduleDomain.kt:98-99`（`resolveFirstMonday`）、`app/login/TimetableImportUseCase.kt:56-67`
- **问题描述**（已逐行核对，剔除了初稿中不成立的推断）：
  - `saveSettings` 本身**不会**丢字段：`updateSettings { it.copy(...) }` 从 `store.current.settings` 取全量再写，不存在部分覆盖。**初稿的"覆盖"假设不成立，此处已更正。**
  - 真正的缺陷是**双写源 + 无失效**：
    1. `setFirstMonday` 同时写 `settings.firstMondayOverride` 与 `timetable.semester.firstMonday` 两处（`AppViewModel.kt:115-123`）；
    2. `resolveFirstMonday`（`ScheduleDomain.kt:98`）**无条件优先** `firstMondayOverride`——只要用户点过一次，此后所有学期都用这个日期，代码里**没有任何地方会清空它**（`grep firstMondayOverride` 只命中写入与读取，无清除逻辑）；
    3. 于是新学期的课表导入后（`TimetableImportUseCase` 成功分支只写 `timetable`，不动 settings），"第几周"仍在沿用上学期日期 → **整学期错位 N 周**，而 UI 上没有任何提示。
  - 次生问题：`rebuildSlots()`（`StateStore.kt:236-240`）只改 `slots` 不改 `semester`，与 `setFirstMonday` 的"同时改 timetable"风格不一致，说明 kickoff 日期 / 作息 / 学期三类数据的所有权没有定死。
- **风险等级**：**阻断（高）**。这是"业务逻辑错位"类缺陷，且一旦发生用户极难自查（表现为"周次对不上，但设了日期也没用"）。
- **整改方案**：
  1. 定义所有权：**`settings.firstMondayOverride` 是唯一权威值**，`timetable.semester.firstMonday` 降级为"服务端返回的只读快照"。`setFirstMonday` **只写 settings**，删掉对 timetable 的写入。
  2. `Settings` 增加 `firstMondayTermId: String`：写 override 时记录当时的 `timetable.semester.id`（或 `name`），`resolveFirstMonday` 仅在 `settings.firstMondayTermId == 当前学期 id` 时才采用 override，否则忽略并回退到 `semester.firstMonday`。
  3. 导入成功后（`TimetableImportUseCase`）比较新旧学期 id；不一致时 `override` 自动失效并 `notify("已检测到新学期，开学日期已按教务系统更新")`。
  4. 设置页对"开学第一周"展示当前实际生效值与来源（"来自教务 / 你手动设置"），让错位可被肉眼发现。
- **验收标准**：单元测试 `firstMondayOverrideIsIgnoredWhenTermChanges()` 通过；真机上手动改日期 → 重新抓取新学期课表 → 周次回到正确值且 toast 提示。

#### B-05 `Clock.now()` 与 `Clock.tick()` 语义不一致，导致每次状态更新都重算整张课表；周次计算依赖设备时区
- **位置**：`app/state/StateStore.kt:126-133`（`Clock.now()` / `Clock.tick()`）、`:114-122`（`scheduleView` 的 `lazy`）、`core/WeekMath.kt:19-23`
- **问题描述**：
  - `Clock.now()` = `Clock(LocalDate.now(), LocalTime.now())`（**保留秒与纳秒**）；`Clock.tick()` = `LocalDate.now()` + `LocalTime.now().withSecond(0).withNano(0)`。两者在同一分钟内**不相等**。
  - `UiState` 是 `data class`，`clock` 是其一等字段；`scheduleView` 用 `by lazy` 缓存。**`lazy` 只对同一实例有效，而每次 `copy()` 都产生新实例**——因此每一次 `toast()`、`setTab()`、`addTrace()`、每 30s 的 `refreshClock()` 都会让 `scheduleView` 整体重算（`ScheduleDomain.resolve` → `nest(courses)` 新建 List、`perDayCount` 再遍历）。
  - 这不是"少访问一次"的问题，而是**缓存设计失效**：`ARCHITECTURE.md:41-47` 声称"每个状态实例只算一次"，实践上是"每个状态实例算一次，且每秒可能造多个实例"。
  - 时区：`LocalDate.now()` 用设备默认时区。跨时区漫游或手动改时区时 `currentWeek` 会偏移；本次不改，但必须显式记录这一约束（应固定 `Asia/Shanghai`）。
- **风险等级**：**阻断（中高）**。性能（每 30s 一次全量重算 + 每次 toast 重算）与正确性（时区）双杀。
- **整改方案**：
  1. `Clock` 去掉秒/纳秒：统一 `Clock.of(date, minuteOfDay)`，`now()` 内部直接调 `tick()`；`initial` 也用 `tick()`。
  2. `scheduleView` 从 `by lazy` 改为 `StateStore` 内的**显式派生流**：
     ```kotlin
     private data class DeriveKey(val timetable: Timetable?, val s: Settings, val pinned: Int?, val today: LocalDate)
     private val derived = MutableStateFlow<ScheduleView?>(null)
     // 仅在 key 变化时才 resolve(); clock 的分钟变化不进入 key
     ```
     即 `ScheduleView` 的输入只有 `timetable / settings / pinnedWeek / today`，**时钟（当前第几节）根本不是它的输入**——`currentSlotIndex` 应拆到独立的 `HotState` 小流（正如 `StateStore` 注释里本来就规划了的 `Hot`），只喂给节次列 Canvas。
  3. `Clock` 与 `WeekMath` 显式传 `ZoneId.of("Asia/Shanghai")`（学校在中国，固定时区比跟随设备更正确）。
- **验收标准**：单测断言 `Clock.now() == Clock.tick()`；连续 `toast()` 10 次后 `resolve` 调用计数仍为 1（用计数器或 Mock 验证）；每分钟只提交一次时钟状态。

#### B-06 导入成功/失败的时序竞态：`clearAll` 与 `cancel` 之外，`retry` 可重入
- **位置**：`app/login/TimetableImportUseCase.kt:44-84`、`app/login/LoginUseCase.kt:75-78`
- **问题描述**：
  - `start()` 用 `if (running?.isActive == true) return` 拒绝重入，但 `retry()`（`LoginUseCase.kt:76`）**先**把 phase 改成 `Fetching` 再调用 `importer.start()`；如果此时已有任务在跑，`start()` 直接 return，UI 显示"Fetching"而实际无任务，卡死。
  - `seq` 递增在 `start()` 内，`cancel()` 只 `running?.cancel()` 不 `++seq`，被取消任务的 `finally` 无法感知。`onFailure` 里 `if (mine != seq) return` 逻辑正确。
  - `store.saveTimetable(r.timetable)` 是"先写状态再写盘"，而 `Repo.saveTimetable` 是"先写盘再更新 `_timetable`"；两处语义相反但各自自洽——问题在 `clearAll()` 期间落盘协程仍在写，会写出"已被清空"的旧数据。
- **风险等级**：**阻断（中高）**。
- **整改方案**：
  1. `retry()` 改为：若 `isRunning` 则 `toast("正在导入中")` 并 return；否则置 `Fetching` 再 `start()`。
  2. `cancel()` 内 `seq++`，并在 `start()` 的 `finally` 里判断 `mine == seq` 才允许退出。
  3. `StateStore.clearAll` 内先 `importer.cancel()` 再清盘（调用方 `AppViewModel.clearAll` 已先 `login.abort()`，但 `TimetableImportUseCase` 是 `viewModelScope`，`abort` 走 `importer.cancel()`，已覆盖）。补：`Repo.clearAll` 需与 `saveTimetable` 共用同一把 `KeyedLock`，目前 `clearAll` 对 `F_TIMETABLE` 用了 `locks.withLock(F_TIMETABLE)`，**已正确**。
- **验收标准**：`retry` 连点 5 次只发一次请求；`clearAll` 期间无 `timetable.json` 复活。

#### B-07 课表网格完全没有滚动容器，`rowHeight` 死常量，行高用 `floor` 取整导致底部留白/上溢
- **位置**：`ui/schedule/ScheduleGrid.kt:105-116`、`ui/schedule/ScheduleScaffold.kt:82`、`ui/screens/ScheduleScreen.kt:113`
- **问题描述**：
  - `ScheduleGrid` 内只有 `BoxWithConstraints` + `Box`，**没有 `verticalScroll` / `LazyColumn`**；`geom = rowPx = floor(availPx / count)`。因此 12 行永远铺满，不会出现"矮屏滚动"。
  - `GridMetrics.rowHeight`（34.dp）在 `ScheduleScaffold.kt:82` 定义，全工程无引用。
  - 结果：① 在 1080×2340 / 120Hz 屏上，`floor` 会产生 0–11px 的累计误差（视觉上是"最后一整行略窄"）；② 系统字体放大 / 横屏 / 分屏时，课程块内容溢出（`maxLines` 固定 5 行，无 `minHeight`），文字被裁；③ 用户无法查看第 13–14 节的课（`unitCount` 上限 20）。
- **风险等级**：**阻断（中）**（直接违反提纲四-1"文字溢出/布局挤压/网格不错乱"）。
- **整改方案**：
  1. 抽 `ScheduleGridLayout`：`rowPx = max(availPx / count, rowHeight.toPx())`；若 `rowPx * count > availPx`，外层套 `verticalScroll`。
  2. `rowHeight` 改为 `val rowHeight = 34.dp` 并在 `ScheduleGridLayout` 里消费。
  3. `floor` → `roundToInt`，或记录余数分配到各行，避免底部缝隙。
  4. 课程块加 `minLines` / `Modifier.heightIn(min = 36.dp)`，并给 `Text` 加 `TextOverflow.Ellipsis`（已有）+ `softWrap`。
- **验收标准**：iPhone SE 尺寸（320dp）与 Pixel 7（411dp）下 12 行完整显示、无裁切；字体缩放 1.3× 时进入滚动模式。

---

## 3. 高优先级优化

> 紧接阻断项，建议在 1.1 迭代内完成。编号 `H-01..H-12`。

#### H-01 `HtmlTableParser.parseCell` 用"第一个 `(` 之前的字符串"当课程名，遇到 `数据库原理(1)` 之外的格式会截断
- **位置**：`core/parse/HtmlTableParser.kt:160`
  ```kotlin
  val nameRaw = joined.substringBefore('(').substringBefore('（').trim()
  ```
- **问题**：EAMS 真实单元格形如 `数据库原理与应用(ZH28104（2021）.04) (段汉根) (13,软件实验室...)`——课程名本身可能含括号，`substringBefore('(')` 会得到 `数据库原理与应用`（恰好正确，因为编号在后面），但**英文课名** `C++(1)` 会被截成 `C++`、`（实验）课程` 会被截成空串，导致 `nameRaw.isBlank()` 时**整条课程丢弃**（`:161` 返回 null）。表格通道优先级最高，一旦丢课就是"课表少课"。
- **整改**：课程名改为"取第一个括号之前的**最长**非空片段，若为空则用原始文本的前 40 字符"；并加单元测试覆盖 `C++(1)`、`（实验）`、`体育（篮球）`。

#### H-02 `HtmlTableParser.mergeAdjacent` 会把不同课程合并成一条，且忽略周次差异
- **位置**：`core/parse/HtmlTableParser.kt:197-214`
- **问题**：`groupBy { weekday to name }` 后按 `startSlot` 排序，只要 `c.startSlot == cc.endSlot + 1 && c.location == cc.location` 就合并——**不比较 `teacher`、`weeks`**。同一门课"第 1–8 周在 A 教室，第 9–16 周在 B 教室"若恰好相邻，会被错误合并为一条，且 `weeks` 取的是 `c.weeks`（后一条），前 8 周信息丢失。
- **整改**：合并条件增加 `c.weeks == cc.weeks && c.teacher == cc.teacher`；合并时 `weeks = cc.weeks`（取首条）。

#### H-03 抓取有 3 次网络请求，无超时/重试策略、无网络状态前置检查、无退避
- **位置**：`core/net/SchoolHttp.kt:49-52`、`core/net/TimetableFetcher.kt:68-188`
- **问题**：`connectTimeout`/`readTimeout` 是实例级 `var`，任何调用方可随意改（无锁，`@Volatile` 但语义应 immutable）；`fetch()` 三个请求串行，任一超时就整体失败，没有"弱网只重试一次"的降级。`MainActivity` 未检查 `ConnectivityManager`，无网时用户要等 12s 才看到"连不上"。
- **整改**：`SchoolHttp` 的超时改为构造参数（`@Volatile` 去掉）；`TimetableFetcher` 顶层加 `retry(1) { }` 仅对 `FetchError.Network` 生效，指数退避 300ms；`AppViewModel` 在 `openLogin`/`retryFetch` 前用 `ConnectivityManager.activeNetwork` 预检，无网直接 toast"当前无网络"。

#### H-04 错误分类过粗：4xx 与 5xx 归一到同一 `Server`，无 `NoData` 区分
- **位置**：`core/net/TimetableFetcher.kt:39-40`、`:84`、`:122`
- **问题**：`entry.code >= 500` 才抛 `Server`；`entry.code in 400..499`（如 403 被 WAF 拦、404 页面结构变更）会继续往下当作 HTML 解析，最终以"未找到课表脚本"的 `NoData` 呈现——用户看到的是"这学期没排课"，实际是"被拦截"。
- **整改**：增加 `FetchError.Forbidden` / `NotFound` 两个子类；对 3xx→登录页（已有 `redirectsToLogin`）单独归类为 `NotLoggedIn`；在失败面板给出**可执行的下一步**（"请用手机浏览器打开教务系统确认能访问"）。

#### H-05 `Course.weeksLabel()` 在"单双周"标签上静默抹掉起止周
- **位置**：`core/model/Course.kt:37-56`、`core/WeekMath.kt:96-109`（`CourseText.compressWeeks`）
- **问题描述**（已重写；初稿对 `w.last() >= 5` 的批评不成立，该阈值只是保守判定）：
  - **用户可见缺陷**（`Course.kt:53-54`）：
    ```kotlin
    if (w.size >= 3 && w.all { it % 2 == 1 } && w.last() >= 5) return "单周"
    if (w.size >= 3 && w.all { it % 2 == 0 } && w.last() >= 6) return "双周"
    ```
    `[3,5,7,9]`（只有第 3、5、7、9 周）会显示"单周"，用户误以为第 1–2 周也上；`[2,4,6]` 显示"双周"同理；`[9,11,13,15]` 也显示"单周"。**起止区间被抹掉**。
  - **不可逆**：`[1,3,5,7,9]` 与 `[3,5,7,9]` 输出都是"单周"，详情页无法让用户核对真实周次。
  - **重复实现**：`weeksLabel` 与 `CourseText.compressWeeks` 是两套区间压缩——后者有单测（`CoreTest2.kt:200-204`），前者**没有独立单测**，同一语义只有一份被锁住。
- **整改方案**：
  1. "单周/双周"仅当 `w.first()` 为 1（或 2）且整个序列严格等步长 2 时启用；否则输出带起止的串（如 `第3–9周(单)`）。
  2. `weeksLabel` 委托 `CourseText.compressWeeks`，删掉 `"$dense 周".replace(" ", "")`。
  3. 补单测：`[3,5,7,9]`、`[2,4,6]`、`[1,3,5,7,9,11]`、`[16]`。

#### H-06 详情浮层的 `dragOffset` 与 `offset` 双写且未同步，拖动时松手后可能出现"跳一下"
- **位置**：`ui/shell/CourseDetail.kt:83-94`、`:128-143`
- **问题**：
  - 拖动回调里 `var dragOffset` 与 `Animatable offset` 各自维护；`rememberDraggableState` 每次 `delta` 都 `scope.launch { offset.snapTo(dragOffset) }`——**每帧起一个协程**，在 120Hz 屏上每帧一次调度。`snapTo` 是挂起函数，`launch` 排队执行，拖动快时 `offset.value` 落后于手指（视觉滞后）。
  - `onDragStopped` 用 `offset.value` 判断 `shouldClose`，而 `offset.value` 可能仍在追赶。
  - `dismiss()` 里 `offset.animateTo(offset.value + 800f)`，如果用户快速上滑到顶部后立即关闭，`offset.value` 接近 0，只移动 800px 而非 1000，可能在 180ms 内没完全移出屏幕。
- **整改**：用 `Animatable` 直接 `snapTo` 同步（`offset.snapTo(offset.value + delta)` 在拖动协程内调用），或改用 `Modifier.offset { IntOffset(0, offset.value.toInt()) }` + `Animatable` 的 `animateTo` 只在松手时调用；`dismiss()` 改为 `animateTo(screenHeight)` 用固定值。

#### H-07 触控热区不达标：多处可交互元素小于 48dp
- **位置**：`ui/design/Widgets.kt:105-128`（`TextAction` 仅 `padding 6dp/4dp`，实际高 ≈ 21 + 8 = 29dp）、`ui/schedule/WeekStrip.kt:178-199`（`RefreshAction` 高 ≈ 21 + 8 = 29dp）、`ui/screens/SettingsScreen.kt:272-311`（`RowItem` 行高取决于内容）、`ui/screens/SettingsScreen.kt:389-401`（`StepButton` 40dp 高）
- **问题**：提纲要求"高优先级操作热区满足最小触控尺寸（48dp）"。`TextAction`（"回到本周""重试""稍后再说"）与 `RefreshAction` 是**主路径操作**，热区不足 → 误触/难点。
- **整改**：统一给 `TextAction` 加 `Modifier.minimumInteractiveComponentSize()`（Compose Foundation 自带），或 `heightIn(min = 48.dp)`；`RefreshAction` 同；`StepButton` 高度改 48dp。

#### H-08 全局无无障碍语义：Canvas 图标、自绘按钮、自绘网格对 TalkBack 不可见
- **位置**：`ui/shell/BottomBar.kt:143-168`（Canvas 画图标无 `contentDescription`）、`ui/schedule/ScheduleGrid.kt:205-225`（节次列 Canvas）、`ui/schedule/ScheduleGrid.kt:329`（课程块无 `semantics`）
- **问题**：所有交互元素都没有 `contentDescription` / `semantics { role = Role.Button }`；读屏用户无法使用。`clickable` 无 `role` 时 TalkBack 不播报"按钮"。
- **整改**：`TabGlyph` 外层加 `Modifier.semantics { contentDescription = label; role = Role.Tab }`；课程块加 `Modifier.semantics { contentDescription = "${name} ${slotLabel()} ${weeksLabel()}" }`；`TextAction`/`PrimaryButton` 加 `role = Role.Button`。

#### H-09 深色模式完全未适配
- **位置**：`ui/design/AppColor.kt`（硬编码白色 `Bg = 0xFFFFFFFF`）、`res/values/themes.xml`、`MainActivity.kt:21`
- **问题**：`Theme.ChronoTable` 基于 `android:Theme.Material.NoActionBar`（**非 DayNight**），`AppColor` 是 `object` 常量，不随系统 `uiMode` 变化。系统深色模式下 App 仍是纯白，`windowLightStatusBar=false` 导致状态栏图标为白 → 白底白字不可见（因为背景被强制白）。这与 `configChanges` 里包含 `uiMode`（`Manifest:27`）配合，会让"切深色"时 Activity 不重建但颜色也不变。
- **整改**：`AppColor` 改为 `@Composable` 内由 `MaterialTheme.colorScheme` 驱动，或 `CompositionLocal` + `isSystemInDarkTheme()`；`themes.xml` 建 `values-night/`；`windowLightStatusBar` 在 `values-night` 设为 `false`；`Manifest` 的 `configChanges` 不应包含 `uiMode`（让系统重建并重新取色）。

#### H-10 设置项"自动定位本周"是死开关
- **位置**：`app/state/StateStore.kt:99`（`pinnedWeek` 注释"null = 跟随今天"）、`app/AppViewModel.kt:108`、`core/store/Settings.kt:10`
- **问题**：`settings.followToday` **只在设置页被读写，没有任何代码消费**（`ScheduleDomain.resolve` 不读它，`pinnedWeek` 的 null 语义已实现"跟随今天"）。用户关掉开关没有任何效果。
- **整改**：二选一：① 删除该设置项（推荐，因为"跟随今天"由 `pinnedWeek == null` 统一表达，删除可减少状态源）；② 在 `ScheduleDomain` 里消费 `followToday == false` 时默认落在第 1 周。若选 ② 必须在 UI 上提供"重新跟随"入口。

#### H-11 构建效率与产物：`classes.dex` 2MB，四个 ABI 的 `libandroidx.graphics.path.so` 全部打入，无 baseline profile
- **位置**：`deliverables/ChronoTable-1.0.0-release.apk`（解包：`lib/{arm64-v8a,armeabi-v7a,x86,x86_64}/libandroidx.graphics.path.so`）
- **问题**：release APK 1.29 MB，其中 native 库 4 份（合计 ~35KB）纯为不同 ABI 的同一库；对手机分发而言 `x86/x86_64` 无意义。`baselineProfiles/` 有 `app-release.dm`（7.4KB），说明已启用 profileinstaller，但**没有 `app/src/main/baseline-prof.txt`**（`grep` 无匹配），只有 debug 构建产出的 dm 文件。
- **整改**：`android { splits { abi { enable = true; reset(); include("arm64-v8a", "armeabi-v7a") } } }`，或 `ndk { abiFilters += listOf("arm64-v8a","armeabi-v7a") }`；加入 `androidx.profileinstaller` 与 `app/src/main/baseline-prof.txt`（可用 Macrobenchmark 生成）。

#### H-12 无测试环境 / 无接口版本兼容策略（N-01 前置）
- **位置**：`core/net/TimetableFetcher.kt:14-26`、`app/build.gradle.kts`（buildTypes 只有 debug/release）
- **问题**：`AhstuEndpoints` 是 `object` 常量硬编码 `https://jwxt.ahstu.edu.cn`，无法切到测试环境/镜像；`applicationId` 只有 `debug` 与 `release` 两个 `buildType`，没有 `staging`；`TimetableCodec` 有 `v: 2` 但 `decode` **不校验 `v`**，未来 v3 结构会被 v2 解码器静默读错字段。
- **整改**：① `AhstuEndpoints` 改为由 `BuildConfig` 注入（`buildConfigField("String","EAMS_BASE", ...)`）；② `TimetableCodec.decode` 读 `v` 并 `require(v <= CURRENT)`，不匹配时返回 null 并保留原文件（`.bak`）；③ 增加 `staging` buildType + `debug` 前缀 `applicationIdSuffix=".dev"`（当前 README 明确 debug 与 release 同包名，虽方便但**同机安装会互相覆盖**，不利于测试机保留正式包）。

---

## 4. 中低优先级体验优化

#### M-01 动效参数与"120–280ms 标准减速插值"的偏差（需真机验证）
- **位置**：`ui/design/Interaction.kt:37-60`、`ui/shell/BottomBar.kt:83-90`、`ui/screens/ScheduleScreen.kt:91-102`、`ui/design/Widgets.kt:195-201`
- **问题**：
  - `Motion.pressSpec = spring(stiffness = 2400f)` 是**弹簧**，没有显式时长；按 `ω = sqrt(k/m)` 估算稳定时间约 100ms，落在 120ms 下限之下 20ms，属于"过快"（用户感知为"闪一下"）。提纲要求 120–280ms 且"标准减速插值"，弹簧若用需给 `visibilityThreshold` 控制。
  - `ScheduleScreen` 的 `fadeOut(tween(120))` 与 `slideOutHorizontally(tween(160))` **低于 120ms 下限**；`Toast` 的 `fadeIn(tween(140))` OK。
  - `BottomBar` 胶囊 `spring(dampingRatio = 0.8f)` 有过冲，与"克制极简"一致，可保留。
  - **无法静态确认**：`LazyRow` / `verticalScroll` 在 Compose 1.9+ 的默认 "stretch overscroll" 效果，用户快速切周时可能出现超调拉伸。需真机高帧率抓取 `dumpsys gfxinfo` 验证。
- **整改**：`pressSpec` 改 `tween(140, easing = SpringEasing)` 或保持 spring 但加 `visibilityThreshold = 0.001f`；`ScheduleScreen` 的 `fadeOut` 改 150ms；统一把时长收敛到 `Motion` 常量，禁止内联 `tween(120)`（当前有 3 处内联）。

#### M-02 触控语义不统一：`tapGesture` 与 `clickable` 混用
- **位置**：`ui/schedule/ScheduleGrid.kt:339`（`tapGesture`）、`ui/shell/CourseDetail.kt:113`（`clickable`）、`ui/screens/SettingsScreen.kt:283`（`clickable`）、`ui/design/Interaction.kt:120-173`
- **问题**：`tapGesture` 用 `touchSlopDp = 10f` **自定义阈值**（系统 `ViewConfiguration.touchSlop` ≈ 8dp，Compose 默认 ≈ 18dp），全局没有统一；`clickable` 组件的"按下反馈"由 `indication` 负责（部分 `indication = null`），导致同一手势在不同控件上"按压有无反馈、阈值多少"不一致。
- **整改**：`tapGesture` 的 slop 改为 `LocalViewConfiguration.current.touchSlop` 派生；`clickable` 统一走 `Modifier.pressable` + `indication = null`，保证全应用的"按压=缩放 0.96"一致。

#### M-03 课程配色：同格多课只画第一门的颜色，视觉上隐藏了其余课程
- **位置**：`ui/schedule/ScheduleGrid.kt:319`（`tone = CoursePalette.of(first.name)`）、`:364-370`（`另有 N 门`）
- **问题**：同格 2–3 门课时，卡片用 `first.name` 的色系，其余课程只在详情里可见；`CoursePalette.of(String.hashCode())` 对中文名稳定但 `hashCode` 依赖 JVM 实现（Kotlin/ART 相同，无问题），但对**改名课程**会变色。
- **整改**：同格多课改为"左侧色条分段"（每条课程一段色），或卡片背景用 `first` + 右上角叠 `+N` 徽标（已有 `另有 N 门`，可改为徽标）。

#### M-04 空/加载/错误三态不完整
- **位置**：`ui/screens/ScheduleScreen.kt:106-120`（`EmptyWeek` 只在 `shownWeek == view.week && isEmptyWeek` 时渲染）、`ui/shell/AppRoot.kt:135-139`（`LoadingScreen` 只是 Spinner）
- **问题**：
  - `LoadingScreen` 无文案、无品牌、无"正在读取本地课表"提示；冷启动 `booting` 若因 IO 慢持续 >2s，用户看到白屏 spinner。
  - `EmptyWeek` 不展示"本周原本有课但被 `showWeekend=false` 隐藏"的情况（周末有课但周末列关闭时，`cardsOn(5/6)` 为空但用户不知道原因）。
  - `FailedPanel` 的 diagnostics 无"复制"按钮，用户无法把日志发给开发者。
- **整改**：`LoadingScreen` 加 `Text("正在读取课表…")`；`EmptyWeek` 判断 `weeksWithCourses` 是否包含当前周并给出不同文案；`FailedPanel` 加 `TextAction("复制技术细节")`。

#### M-05 `CourseDetail` 详情浮层无"点外部关闭"的无障碍退出、无 `semantics` 模态
- **位置**：`ui/shell/CourseDetail.kt:106-159`
- **问题**：遮罩 `clickable` 但无 `onDismissRequest` 语义；TalkBack 焦点可穿透到浮层下方（未设置 `Modifier.semantics { isTraversalGroup = true }` 或 `focusProperties`）。
- **整改**：面板根加 `semantics { isTraversalGroup = true; paneTitle = "课程详情" }`；遮罩加 `contentDescription = "关闭"`。

#### M-06 `WebCookies` 直读 WebView 的 SQLite 库属于高风险私有数据访问
- **位置**：`core/net/WebCookies.kt:63-112`
- **问题**：直接以只读方式打开 `app_webview/**/Cookies`。虽然只读、复制后读，但：
  - 各家 ROM（尤其魔改 Chromium）表结构差异会导致 `no such column: encrypted_value`；`runCatching` 会吞掉，回退 `getCookie`——**回退是好事**，但没有任何日志/诊断说明走了哪条。
  - `lastSource` 是 `object` 的 `var`（非线程安全），`snapshot()` 在 IO 线程写、`LoginUseCase` 在主线程读，存在可见性风险（`var` 非 `@Volatile`）。
- **整改**：`lastSource` 改 `@Volatile`；`readDatabase` 失败时 `lastSource = "DB失败(${e.javaClass.simpleName})"`，并在 `Diagnostics` 展示；对 `cookies` 表列做 `PRAGMA table_info` 预检。

#### M-07 会话数据有 3 种表示且域名规范化规则两处不一致
- **位置**：`core/net/WebCookies.kt:38`、`:148-149`、`core/net/SchoolHttp.kt:79`（`hostKey`）、`core/store/Repo.kt:65-69`
- **问题描述**：
  - `WebCookies.Entry.domain` 来自 SQLite 的 `host_key`（已 `removePrefix(".")`，`:80`）或 `SCHOOL_HOSTS` 原串（`fromCookieManager`，`:139`）；而 `SchoolHttp.hostKey(host)` **额外**做了 `removePrefix("www.")`（`:79`）。两边规范化规则不一致，`www.ahstu.edu.cn` 域的 Cookie 经 `byHost` → `importCookies` → `exportCookies` 往返后域信息可能漂移。
  - `Repo.readCookies()` 返回 `Map<String, Map<String,String>>`、`WebCookies` 用 `List<Entry>`、`SchoolHttp` 用 `Map<String, MutableMap<...>>`，三种表示没有统一的领域类型；"会话"跨了 `core/net`、`core/store`、`app/login` 三层，每层各转一次。
  - `lastSource` 是 `object` 的普通 `var`（`WebCookies.kt:41`），IO 线程写 / 主线程读，缺 `@Volatile`。
- **整改方案**：① 抽 `fun normalizeHost(host) = host.lowercase().removePrefix(".").removePrefix("www.")`，`byHost`/`hostKey`/`cookieHeaderFor` 全部调用；② 新增 `data class Session(val byHost: Map<String, Map<String,String>>)` 作为唯一领域类型；③ `lastSource` 加 `@Volatile`；④ 单测 `cookieFromWwwHostIsRestoredIntoSameSlot()`。

#### M-08 全工程 Hardcoded 中文文案（0 个 `stringResource`）
- **位置**：`grep` 结果：`app/src/main/java/**` 中 250+ 处中文字面量，`res/values/strings.xml` 只有 `app_name`
- **问题**：提纲要求"无硬编码字符串"。当前无法做多语言、无法做文案 A/B、`WebView` 内无法统一；`AppType.*.copy()` 让 Text 样式与文案耦合。
- **整改**：抽取 `strings.xml`（按页面分组），Compose 用 `stringResource(R.string.xxx)`；**至少把主流程**（Welcome/Credentials/Schedule/FailedPanel）抽干净，剩余标记 `TODO`。

#### M-09 资源与依赖冗余
- **位置**：`res/xml/file_paths.xml`（导出 `cache/export/` 但无任何 `FileProvider` 使用或导出实现）、`app/src/debug/.../DebugReceiver.kt`（`exported="true"`）
- **问题**：① `file_paths.xml` 无 `FileProvider` 声明，属死资源；② `DebugReceiver` 在 debug 包中 `exported=true`，任何应用可发 `adb`/广播写课表（仅 debug 包，可接受，但应在 README 注明）；③ `Widgets.kt` 中 `fraction()` 未使用。
- **整改**：删 `file_paths.xml`（若 `N-02` 要导出再恢复）；`DebugReceiver` 加 `android:permission="signature"` 或校验 `callingUid == processUid`；删 `fraction`。

#### M-10 日志与告警体系缺失
- **位置**：`app/state/StateStore.kt:59-75`（`Diagnostics` 仅在内存）、`core/net/TimetableFetcher.kt:69`（`log` 局部变量）
- **问题**：所有诊断信息只在内存里，进程退出即丢。`FetchError` 分类只有 4 类（`NotLoggedIn/Network/NoData/Server`），**业务异常 vs 系统异常未区分**：`e is FetchError` 是业务异常，其余都被当成"导入失败 + e.message"，包括 `OutOfMemoryError` 之外的一切。无任何敏感信息脱敏校验：`log += "被重定向到：${next.take(120)}"` 可能把 `?code=...` 这类 OAuth 参数写入日志/诊断面板（当前会显示给用户，无碍，但若未来上报就是泄漏）。
- **整改**：`Diagnostics` 落盘到 `filesDir/logs/fetch-<ts>.txt`（保留 5 份、单份 ≤ 32KB），`clearAll` 时清；`FetchError` 增加 `Unknown(cause)` 并在面板区分"业务失败（可重试）"与"内部错误（请反馈）"；对 `log` 中的 URL 做 `query` 参数脱敏（只留 host + path）。

#### M-11 静态检查未落地
- **位置**：`app/lint.xml`（忽略 4 条）、`app/build.gradle.kts:lint`（`abortOnError = false`）、无 detekt
- **问题**：`abortOnError = false` 意味着 lint 报错也能出包；`TrustAllX509TrustManager` 与 `CustomX509TrustManager` 被忽略（与 `B-01` 叠加）。无 detekt/ktlint，无格式化钩子，无 `CODEOWNERS`。
- **整改**：引入 `io.gitlab.arturbosch.detekt` + `ktlint`；`lint { abortOnError = true }`；在 `lint.xml` 中逐条忽略必须写理由注释（当前 `TrustAll` 的忽略注释是"兼容/降级信任"，与 `B-01` 冲突）。

#### M-12 版本与变更管理
- **位置**：`app/build.gradle.kts`（`versionCode = 1`）、无 `CHANGELOG.md`
- **问题**：`versionCode` 硬编码 1 且 `versionName = "1.0.0"`，与 `deliverables/` 文件名耦合；无 `CHANGELOG`、无 `versionCode` 自动递增。
- **整改**：`versionCode` 由 `git rev-list --count HEAD` 或 `ci` 注入；每次发版更新 `CHANGELOG.md`。

#### M-13 内存与重组：`UiState.scheduleView` 的 `lazy` 在每次 `copy` 后重新计算
- **位置**：`app/state/StateStore.kt:93-123`
- **问题**：`UiState` 是 `data class`，每次 `copy()` 都是新实例，`lazy` 只对新实例有效；因此 `refreshClock()` 每 30s 就会让 `scheduleView` 重算一次（`cards`、`perDayCount`、`index` 复用 OK，但 `nest(courses)` **每次新建 List**）。
- **整改**：同 `B-05`，改为 `StateStore` 内 `derived` 缓存；`cards` 加 `remember(timetable.hashCode(), week, dayCount)`。

#### M-14 兼容性：`configChanges` 与字体缩放
- **位置**：`app/src/main/AndroidManifest.xml:27`（`configChanges="orientation|screenSize|screenLayout|keyboardHidden|uiMode"`）、`:28`（`windowSoftInputMode="adjustResize"`）
- **问题**：声明 `uiMode` 会让深色模式切换**不重建 Activity**，而 `AppColor` 是静态值 → 深色切换无效果（叠加 `H-09`）；声明 `screenLayout` 会屏蔽大小屏切换（分屏/折叠屏）；`adjustResize` 在 Android 15+ 默认 edge-to-edge 下可能被忽略（需 `WindowCompat` 显式处理）。
- **整改**：`configChanges` 只保留 `keyboardHidden|screenSize`（或全部移除让 Compose 自动处理）；移除 `adjustResize`，改用 `WindowInsets.ime` 统一。

#### M-15 WebView 与 ROM 兼容性
- **位置**：`ui/login/VerifyWebView.kt:148-161`
- **问题**：未设置 `settings.mixedContentMode`（默认 `MIXED_CONTENT_NEVER_ALLOW`，学校页面若混用 http 资源会白屏）；`userAgentString.replace("; wv)", ")")` 对部分 ROM 的 UA 不含 `; wv)` 字符串（如华为浏览器内核）会失效；`setSupportMultipleWindows(false)` + `javaScriptCanOpenWindowsAutomatically(true)` 矛盾；未处理 `WebChromeClient.onJsAlert`（默认会让 WebView 失去窗口焦点，表现为"页面卡住"——部分 ROM 已知问题）。
- **整改**：`onJsAlert/onJsConfirm` 覆盖返回 true 并自行展示；`mixedContentMode = MIXED_CONTENT_COMPATIBILITY_MODE` 仅对 `ahstu.edu.cn`；UA 兼容处理用 `runCatching`；统一 `setSupportMultipleWindows(true)` + `onCreateWindow` 返回 false。

---

## 5. 后续迭代规划项

#### N-01 服务端能力引入（若要求"后端服务 & 接口契约"真正落地）
- 当前架构是"设备直连学校站点"，长期风险：① 学校改版需发版（当前解析器变更必须走 Play/应用市场）；② 无服务端无法做全校课表对比、选课提醒。
- **规划**：引入极薄服务端（Cloudflare Worker / 自建 Kotlin Ktor）：`GET /v1/parser-config`（解析规则热更新 JSON）、`GET /v1/school-calendar`（校历远程更新）——设备仍直连学校，服务端只下发"规则与校历"，不接触用户 Cookie 与密码（避免合规风险）。

#### N-02 课表导入/导出能力补齐
- README 承诺的 `.ics` 导出、CSV 导入、文本粘贴导入均未实现；建议在 `core/store` 下补 `IcsExporter` + `TextTimetableImporter`，复用 `AhstuParser` 的周次解析。

#### N-03 网络安全增强
- 对 `jwxt/sfzt` 增加证书 pin（`network_security_config.xml` 的 `pin-set`），并准备 pin 更新策略（双 pin + 灰度）。

#### N-04 国际化与无障碍达标
- 抽取全部 `strings.xml`，支持 `values-en`；TalkBack 全流程走查；字体缩放 200% 走查。

#### N-05 测试体系补齐
- 当前测试 8 个文件偏"解析器回归"，缺：`SchoolHttp`/`TimetableFetcher` 的 MockWebServer 测试、`Repo` 的损坏文件恢复测试、`ScheduleDomain` 的边界（周数 0、超大周数、重叠课程、空分类）测试、Compose UI 测试（`createComposeRule`）。
- **规划**：`core/net` 用 `okhttp-mockwebserver`（或 `MockWebServer`）覆盖 302/403/5xx/非法 HTML；`Repo` 用损坏 JSON/加密截断文件做恢复测试。

#### N-06 性能预算与监控
- 无任何性能门禁。建议引入 `Macrobenchmark` + baseline profile；对 `ScheduleGrid` 的 `drawText` 数量与 `TextMeasurer` 缓存做冷启动耗时断言（目标 < 300ms 首帧）。

---

## 6. 附：可落地检查清单

> 用于发版前逐项勾选。`P0` = 发布阻断，`P1` = 发布前必须，`P2` = 发布后可补。

### 6.1 构建与产物
- [ ] `P0` `./gradlew clean assembleRelease` 成功，产物 SHA-256 与 `deliverables/` 一致
- [ ] `P0` `aapt2 dump badging`：`application-label:'安科课程表'`、`native-code` 仅含 ARM（若做 ABI 拆分）
- [ ] `P0` `aapt2 dump resources`：`mipmap entryCount >= 3`（`ic_launcher`、`ic_launcher_full`、`ic_launcher_round`）
- [ ] `P0` `apksigner verify -v` 通过；`minSdk 26 / targetSdk 36` 符合预期
- [ ] `P0` 签名口令不落源码（`gradle.properties` 走环境变量或 `local.properties`）
- [ ] `P0` `gradle/wrapper` 已提交；CI 绿
- [ ] `P1` debug 包 `applicationIdSuffix = ".dev"`，可与 release 共存
- [ ] `P1` `tools/` 下 1GB+ SDK/Gradle/截图/日志不入库（`.gitignore` 覆盖）

### 6.2 安全
- [ ] `P0` `onReceivedSslError` 默认 `cancel()`，仅白名单域名+特定错误码放行
- [ ] `P0` `Settings.setSafeBrowsingEnabled(true)`；`javaScriptCanOpenWindowsAutomatically=false`
- [ ] `P0` 签名口令移至环境变量；`apps/build.gradle.kts` 中无明文
- [ ] `P1` `session.enc` 使用 AES-GCM（已实现）+ `setUserAuthenticationRequired(false)` 明确注释说明
- [ ] `P1` 诊断日志对 URL query 脱敏
- [ ] `P1` `DebugReceiver` 加 `android:permission` 限制
- [ ] `P2` `network_security_config` 证书 pin

### 6.3 业务逻辑与数据
- [ ] `P0` 开学日期单一来源（`settings.firstMondayOverride`），跨学期自动失效
- [ ] `P0` `Clock.now() == Clock.tick()`；`scheduleView` 不在 `copy()` 后重算
- [ ] `P0` `TimetableCodec.decode` 校验 `v` 字段，版本不兼容回退 `.bak`
- [ ] `P1` 周数边界：`weeks` 为空（每周）、含 0、含 > 30、乱序 —— 有单测
- [ ] `P1` 重叠课程（部分相交）不合并、不覆盖（`nest` 只合并完全同格）
- [ ] `P1` 空课表：`lastWeek` 兜底 20、`EmptyWeek` 三态文案不同
- [ ] `P2` `Settings` 增加 schema 版本号

### 6.4 UI / 交互 / 动效
- [ ] `P0` 网格可滚动（`rowHeight` 消费）、`floor` → 取整修正
- [ ] `P0` 主流程触控热区 ≥ 48dp（`TextAction`、`RefreshAction`、`StepButton`）
- [ ] `P1` 所有可交互元素具备即时按压反馈（统一 `pressable`）
- [ ] `P1` 动效时长落在 120–280ms；禁止内联 `tween(120)` 等散落值
- [ ] `P1` 深色模式适配（`values-night` + 动态色）
- [ ] `P1` 字体缩放 200% 走查不裁切
- [ ] `P2` TalkBack 全流程走查；Canvas 元素补语义

### 6.5 容错与降级
- [ ] `P0` `MainActivity` 全局异常兜底 + `ComposeErrorBoundary`
- [ ] `P1` 无网/超时/403/5xx/非法 HTML 五类场景有明确文案
- [ ] `P1` 弱网重试 1 次（仅 `Network` 类错误）
- [ ] `P1` 本地缓存损坏（JSON 截断、加密文件损坏）能启动到空状态而不是崩溃
- [ ] `P2` `retry` / `clearAll` 与进行中抓取的互斥（`seq` 校验）

### 6.6 工程规范
- [ ] `P1` detekt + ktlint 接入 CI；lint `abortOnError = true`
- [ ] `P1` 中文字符串抽到 `strings.xml`（至少主流程）
- [ ] `P1` 删除死资源（`file_paths.xml`、`fraction`、`rowHeight` 若保留则消费）
- [ ] `P2` `README` / `ARCHITECTURE` 与代码一致性校验脚本

---

## 7. 取证记录（可复核）

| 结论 | 取证命令 / 方式 | 结果 |
|---|---|---|
| release 应用名为英文 | `aapt2 dump resources app-release.apk \| grep -A1 app_name` | `() "ChronoTable"` |
| debug 应用名为中文 | 同上，`app-debug.apk` | `() "安科课程表"` |
| release 图标资源缺失 | `aapt2 dump resources` → `type mipmap entryCount=1` | 仅 `ic_launcher` |
| 发布包早于资源修改 | `Get-Item` mtime | release 19:21:29，`strings.xml` 20:06:54 |
| 签名口令明文 | `app/build.gradle.kts` `storePassword = "chronotable2026"` | 命中 |
| 无 gradle wrapper | 根目录无 `gradlew` / `gradle/wrapper` | 命中 |
| `rowHeight` 未使用 | 全局 `grep rowHeight` | 仅定义 |
| `followToday` 未消费 | 全局 `grep followToday` | 仅设置页读写 |
| `outgoingWeek` 不存在 | 全局 `grep outgoingWeek` | 仅注释 |
| 网格无滚动容器 | `grep verticalScroll` 于 `ui/**` | 仅 SettingsScreen / WelcomeScreen / CourseDetail / CredentialsScreen / FailedPanel |
| 中文字面量 250+ | `grep "[\u4e00-\u9fa5]"` 于 `app/src/main/java/**` | 命中 250 |
| 4 ABI native 库 | APK 解包 | 4 × `libandroidx.graphics.path.so` |
| `allowBackup=false`、`usesCleartextTraffic=false` | `aapt2 dump xmltree AndroidManifest.xml` | 均命中（正确） |
| 测试文件 8 个 | `app/src/test/**` 文件计数 | 8 |

---

## 8. 评审结论

- **可发布性**：当前 `deliverables/` 产物与源码不一致、应用名/图标有缺陷、WebView 证书放行与签名口令泄露，**不具备发布条件**。
- **架构评价**：分层意图清晰（`core` 纯 Kotlin 可单测、`app` 编排、`ui` 只画），并发纪律（`KeyedLock` / `SingleFlight`）与索引设计（`TimetableIndex`）是本项目的亮点，值得保留。主要问题集中在**"文档承诺 > 实现"、"配置产物 > 代码质量"**两类，修复成本低、收益高。
- **建议节奏**：
  1. 第 1 天：`A-01`、`A-03`、`B-01`、`B-02`、`B-07`（配置 + 安全 + 崩溃兜底 + 网格滚动）。
  2. 第 2–3 天：`B-04`、`B-05`、`B-06`（开学日期单一来源、时钟一致性、导入互斥）+ `H-01/H-02`（解析正确性）。
  3. 第 4–5 天：`H-03`～`H-12` 择要 + `M-01/M-07/M-11/M-13`。
  4. 发版前跑 §6 清单。

---

*本报告基于 2026-11-26 的仓库快照；若期间有改动，请以 commit 差异为准复核受影响的条目。*