# 架构说明

> **相关文档**：工程规范与故障排查见 [ENGINEERING.md](ENGINEERING.md)；
> 用户可见变更见 [CHANGELOG.md](CHANGELOG.md)。
> 本文档只描述**代码结构**与层间契约。

> **实现状态徽标**：`✅ 已实现` / `🚧 计划中` / `❌ 已移除`。
> 本文件每一条"硬规矩"都给出对应的代码位置；没有代码位置的条目视为**不存在**，
> 不应被用来验收。（上一版这里描述过 `UiState.outgoingWeek`、`ScheduleDomain.settleWeek`、
> 周次胶囊 `LazyRow`，它们在代码里都已不存在，见 [CHANGELOG.md](CHANGELOG.md)。）

「前后端」在这里指 **逻辑层（后端）** 与 **界面层（前端）**。
两者之间只通过**一份纯数据模型**通信，界面层不做任何计算，逻辑层不碰任何 Compose。

```
┌──────────────────────────────────────────────────────────────┐
│ ui/                    「前端」：只负责画和接手势              │
│   shell/               页面外壳、底部标签栏、课程详情浮动层     │
│   screens/             课表页 / 设置页 / 欢迎页                │
│   schedule/            周次切换、课程网格（唯一的像素布局）      │
│   login/               学号密码表单 + 内嵌 WebView + SSL 策略   │
│   design/              颜色（含深色）、字号、间距、动效、通用组件 │
├──────────────────────────────────────────────────────────────┤
│          ↑ 只读 UiState / ScheduleView（纯数据，无副作用）      │
├──────────────────────────────────────────────────────────────┤
│ app/                   「后端」的编排层                        │
│   AppViewModel         只做转发                                 │
│   Connectivity         无网预检                                 │
│   state/StateStore     唯一持有 UiState 的地方（+ ScheduleView 缓存）│
│   login/LoginUseCase        登录流程（两段式）                  │
│   login/TimetableImportUseCase  抓课表 → 落盘 → 更新状态        │
├──────────────────────────────────────────────────────────────┤
│ core/                  纯 Kotlin 领域与基础设施（可单测）       │
│   async/Concurrency    线程纪律：调度器、按 key 串行、单飞       │
│   domain/ScheduleDomain 「第几周」等全部推导，唯一来源          │
│   model/                Course / Timetable（自带按周索引）/ BellSlot │
│   net/                  SchoolHttp / TimetableFetcher / WebCookies │
│   parse/                课表脚本 & 网页表格两套解析器            │
│   store/                Repo（异步、按文件串行落盘）+ Codec     │
│   WeekMath / SchoolCalendar                                    │
└──────────────────────────────────────────────────────────────┘
```

## 五条硬规矩

1. **界面不算数。** ✅
   任何"第几周、今天周几、每周几节课、当前第几节、同格有几门课、开学日期从哪来"
   都在 `core/domain/ScheduleDomain` 里算一次，结果放进 `ScheduleView`。
   UI 里出现 `firstMonday?.let { ... }` 这种推导就是回归 bug。

2. **状态只有一份，且派生结果按输入缓存。** ✅
   `app/state/StateStore.kt`：
   ```
   ScheduleView ← 只在 timetable / settings / pinnedWeek / today 变化时重算
   Clock        ← 时钟：每分钟一个值，只喂给"当前节次"那一个圆圈
   UiState      ← 其余：Tab、浮层、提示、诊断
   ```
   注意 `ScheduleView` 的缓存**不是** `by lazy`（`UiState` 每次 `copy()` 都是新实例，
   `lazy` 只对同一实例有效）。真正的缓存是 `StateStore.derivedKey` + `derivedView`，
   缓存键里**没有时钟的分钟数**——时钟变化不会触发整张课表重算。

3. **时间只有一个来源。** ✅
   `Clock.now()` 与 `Clock.tick()` 恒等（都截到分钟），时区固定 `Asia/Shanghai`。
   不再有"同一分钟内两个值不相等"导致去重失效的问题。

4. **线程只在一个地方决定。** ✅
   见 `core/async/Concurrency.kt`：
   - IO 一律 `withContext(AppDispatchers.io)`，**不自建线程池**；
   - 同一个文件的写用 `KeyedLock` 串行，不同文件互不阻塞；
   - 同一件事同时只跑一个：`TimetableImportUseCase` 的序号 + Job 判活。
   网络层和解析层都是**无状态**的，可以安全并发调用。

5. **流程在用例里，不在 ViewModel 里。** ✅
   登录和导入各是一个 `UseCase`，`AppViewModel` 只把 UI 事件转给它们。

## 数据流（一次登录 + 抓取）

```
用户填学号密码
  → AppViewModel.submitCredentials()      UI 事件
  → LoginUseCase.submit()                 状态：进入 Verify，打开学校登录页
  → 用户在内嵌 WebView 里自己拖滑块        ← 绝不绕过验证码
  → VerifyWebView.deliver()               幂等：页面完成/轮询/按钮三处触发只交付一次
        └─ 读 Cookie 在 IO 线程，结果切回主线程再改状态
  → LoginUseCase.onCookies()              存入 SchoolHttp + 异步落盘
  → TimetableImportUseCase.start()        已有任务在跑时返回 false
        ├─ TimetableFetcher.fetch()       无网预检 → 入口页 → 数据页（弱网重试 1 次）
        ├─ HtmlTableParser 优先           以网页表格为准
        └─ AhstuParser 兜底               脚本位串
  → StateStore.onTimetableImported()      先落盘，再更新内存；学期变了自动作废旧 override
  → UI 只看 state.scheduleView 重绘
```

## 三个"看起来像 UI，其实是状态"的设计

### 周次切换：只有两个入口 ✅

`state.pinnedWeek` 是**唯一**的周次状态（`null` = 跟随今天）。

- 点 `‹` `›` → `StateStore.pinWeek()`；
- 点「回到本周」→ `StateStore.unpinWeek()`；
- 课表区**不拦截**指针事件，没有横滑换周（`ScheduleGrid` 里没有任何 `pointerInput`）。

> ❌ 已移除：`UiState.outgoingWeek`、`ScheduleDomain.settleWeek`、周次胶囊 `LazyRow`。
> 换周过渡现在由 `ScheduleScreen` 的 `AnimatedContent(targetState = view.week)` 完成，
> 不再需要"冻结即将离开的那一周"——因为过渡的两帧都由同一个 `ScheduleView` 绘制，
> 不存在两份数据源。

### 点击 vs 滑动 ✅

`Modifier.tapGesture`（`ui/design/Interaction.kt`）按**位移**而不是"手指是否在控件内"
判定点击：手指在课程块上纵向滚动时始终没离开卡片，用 `clickable` 会在抬起时弹出详情。

### 开学日期：单一来源 + 跨学期自动失效 ✅

`ScheduleDomain.resolveFirstMonday()`：

| 情况 | 采用值 |
|---|---|
| override 的 `firstMondayTermId` == 当前 `semester.id` | 用户手动值（来源标记 `MANUAL`） |
| 学期不一致 | 教务快照（`SEMESTER`），并要求用户重设 |
| override 来自旧版本（无 termId）且课表已有学期 id | 视为过期，同教务快照 |
| 还没导入课表 | 保留用户手动值 |

`setFirstMonday()` **只写 settings**，不写 `timetable.semester`。
设置页会显示当前生效值的来源（「来自教务系统」/「你手动设置（仅本学期有效）」）。

## 安全边界

| 面 | 做法 | 位置 |
|---|---|---|
| TLS | 默认 `cancel()`；只有校域 + `SSL_UNTRUSTED` 放行 | `ui/login/SchoolWebSecurity.kt` |
| 多窗口 | `javaScriptCanOpenWindowsAutomatically = false` | `VerifyWebView.configureSchoolWebView` |
| Safe Browsing | `setSafeBrowsingEnabled(true)` | 同上 |
| 会话存储 | AES-256-GCM，密钥在 Android Keystore | `data/KeystoreCrypto.kt` |
| 签名口令 | 环境变量 / `local.properties`，**不在源码** | `app/build.gradle.kts` |
| 调试钩子 | `DebugReceiver` 仅 debug 包，且需 signature 级权限 | `app/src/debug/AndroidManifest.xml` |
| 日志脱敏 | URL 只保留 host+path；诊断面板"复制"时再抹一遍 token | `TimetableFetcher.redact`、`AppRoot.CopyDetails` |

## 分层与包名的对照

| 层 | 包 | 依赖方向 |
|---|---|---|
| 界面 | `dev.chronotable.ui.*` | → `core.domain`、`app.state`（只读） |
| 编排 | `dev.chronotable.app.*` | → `core.*` |
| 领域 | `dev.chronotable.core.domain` | → `core.model` |
| 并发 | `dev.chronotable.core.async` | → kotlinx.coroutines |
| 网络 | `dev.chronotable.core.net`、`.parse` | → `core.model` |
| 存储 | `dev.chronotable.core.store` | → `core.model`、`core.async` |
| 平台 | `dev.chronotable.data.KeystoreCrypto` | → Android Keystore |

`core/` **不允许** import `androidx.compose.*` 或 `android.*`（`data/` 与 `core/net/WebCookies.kt` 除外，
后者必须直读 WebView 的 Cookie 库）。

## 动效参数的唯一来源

`ui/design/Interaction.kt` 的 `Motion` 对象定义全部时长与曲线：

| 名称 | 时长 | 用途 |
|---|---|---|
| `pressSpec` | 130ms | 按压下沉 / 抬起 |
| `SWAP_IN_MS` / `SWAP_OUT_MS` | 240 / 150ms | 换周内容切换 |
| `pageIn` / `pageOut` | 260 / 180ms | Tab 切换 |
| `moveSpec` / `scrollSpec` / `settleSpec` | spring | 指示条 / 滚动 / 回位 |

全部落在 **120–280ms**；**禁止在调用点内联 `tween(120)` 这类魔数**。

## 测试

```
./gradlew :app:testDebugUnitTest
```

当前 **88 个用例 / 15 个测试类**（`app/build/test-results` 可复核）。

| 文件 | 锁住的契约 |
|---|---|
| `core/async/ConcurrencyTest` | 按 key 串行、单飞去重、取消不挂死、落盘顺序 |
| `core/domain/ScheduleDomainResolveTest` | 同格多课合并、pinnedWeek、周末开关、索引复用 |
| `core/domain/ScheduleDomainTest` | 第几周、锁定周次、当前节次 |
| `core/RegressionFixesTest` | **评审报告各条缺陷的回归**（每个用例注释标注 `B-xx` / `H-xx`） |
| `core/CoreTest2`、`CalendarTest`、`WeekMathTest`、`NowLineTest`、`CourseTextTest` | 周次数学、作息表、课程文案 |
| `core/CookieScopeTest`、`CampusBellTest`、`TimetableCodecTest` | Cookie 域名作用域、校区作息、磁盘格式 |
| `AhstuRealDataTest`、`AhstuRealShapeTest`、`RealScriptDumpTest` | 用真实抓包脚本回归解析器 |

## 尚未实现（不要照着这里验收）

| 项 | 状态 |
|---|---|
| 课程清单 / 课程详情页（作为 Tab） | ❌ 已移除（`StateStore.kt` 的 `enum class Tab` 只有两个值） |
| CSV / 文本粘贴导入 | ❌ 不存在 |
| `.ics` 导出、复制文本 | ❌ 不存在（`res/xml/file_paths.xml` 已删除） |
| 周次胶囊 `LazyRow` | ❌ 不存在（现在是 `‹ ›` 步进） |
| 解析规则热更新 / 服务端下发行车 | 🚧 计划中（`AhstuEndpoints` 仍是编译期常量） |
| baseline profile | 🚧 计划中 |
| detekt / ktlint | 🚧 计划中（lint 已强制 `abortOnError = true`） |