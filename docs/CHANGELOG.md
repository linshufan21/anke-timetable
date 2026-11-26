# 变更记录

本文件记录**对用户可见**或**对验收有影响**的变更。
格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循语义化版本。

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