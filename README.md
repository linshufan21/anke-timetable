# ChronoTable · 安科课程表

> 一个没有广告、没有会员、没有登录页的安徽科技学院（AHSTU）安卓课表 App。
> 从学校教务系统读取**你自己的**课表，解析后保存在本机，断网可看。

- 版本：1.0.1（versionCode 2）
- 包名：`dev.chronotable`
- 最低支持：Android 8.0（API 26），目标 SDK 36
- 体积：release ≈ 1.55 MB，debug ≈ 13 MB
- 权限：仅 `INTERNET` / `ACCESS_NETWORK_STATE`（无存储、无定位、无通讯录、无后台）

> **文档与代码一致性**：本文件只描述**当前代码里真实存在**的功能。
> 每个功能都标了实现位置（文件:行），改代码时请同步改这里。
> 历史版本与本轮修复记录见 [docs/CHANGELOG.md](docs/CHANGELOG.md)。

---

## 1. 怎么用（三步）

| 步骤 | 操作 | 说明 |
|---|---|---|
| 1 | 打开 App → 在表单里填学号与密码 | 表单由本应用绘制；点「继续」后会用内嵌 WebView 打开学校统一身份认证（`sfzt.ahstu.edu.cn`），并把学号密码**注入到学校页面的输入框**里。**滑块验证由你本人拖动**——这是学校服务端的行为校验，应用不参与、不破解 |
| 2 | 验证通过 → 点 **我已完成验证，抓取课表** | 应用把 WebView 的会话 Cookie 带回原生 HTTP 客户端，按教务系统的正常页面流程读取课表页 |
| 3 | 完成 | 课表落在本机，进入周视图。可在「设置」里改开学日期、切校区、清空数据、重新登录 |

**登录信息会失效**：学校会话大约几周过期。失效后抓取会给出「登录状态没有生效」，
在「设置 → 重新登录 / 更新课表」再走一次即可。

> 当前版本**没有**课程清单页、没有 CSV / 文本粘贴导入、没有 `.ics` 导出。
> 这些曾经写在旧版 README 里，但代码中并不存在（见 [docs/CHANGELOG.md](docs/CHANGELOG.md)）。

---

## 2. 可行性结论（已实测）

| 项目 | 结论 | 证据 |
|---|---|---|
| 教务系统可访问 | ✅ | `jwxt.ahstu.edu.cn/eams/*` 在线；`login.action` 302 → `sfzt.ahstu.edu.cn/sso/login` |
| 登录方式 | ✅ 可行，但**必须人工过滑块** | 新版身份中台（山西集创 ob-api）在账号密码提交前强制"行为认证"（滑块拼图），服务端返回 `{"code":228,"msg":"未正确进行行为认证"}`。滑块校验接口 `/ob-api/auth/tcaptcha/check` 另有 wasm 轨迹检测 |
| 于是采用 | ✅ **应用内 WebView 登录** | 让学校网页自己完成滑块 → 用户在真实网页里登录是唯一既合规又稳妥的路径；应用只读取登录后的课表页 |
| 课表数据格式 | ✅ 已知且已适配 | EAMS 课表脚本：`var teachers=[...]` + `index =N*unitCount+M` + `new TaskActivity(...,"课程名","教室","周次位串",...)`。参考开源项目 [XFY9326/Schedule](https://github.com/XFY9326/Schedule) 中安徽科技学院的适配器 |
| 课表页入口 | ✅ 两步 GET | `courseTableForStd.action`（取 `ids` 与 `semester.id`）→ `courseTableForStd!courseTable.action?setting.kind=std&ignoreHead=1&semester.id=..&ids=..` |
| 离线能力 | ✅ | 课表 / 学期设置存本地；会话 Cookie 用 Android Keystore（AES-256-GCM）加密存储 |

> 未做的事：没有暴力解滑块、没有伪造轨迹、没有绕过任何认证，也没有对学校站点做任何高频或并发请求。开发期对该站的访问都是**单发、串行、模拟正常浏览器**。

---

## 3. 界面与交互

### 3.1 页面结构

只有两个 Tab：**课表**与**设置**（`app/state/StateStore.kt` 的 `enum class Tab`）。

```
┌───────────────────────────────┐
│  课表            回到本周  刷新  │  ← ui/schedule/WeekStrip.kt: ExpandedHeader
│        ‹  第 13 周  ›          │  ← WeekSwitcher（仅 ‹ › 步进）
│        11月23日 – 11月29日      │
├───────────────────────────────┤
│  一  二  三  四  五  六  日     │  ← ui/schedule/ScheduleGrid.kt: DayHeaderRow（固定）
├───────────────────────────────┤
│  ①②③ 课程块…                  │  ← ScheduleGrid（可纵向滚动）
├───────────────────────────────┤
│      课表       设置           │  ← ui/shell/BottomBar.kt
└───────────────────────────────┘
```

### 3.2 交互规则（都有代码依据）

- **换周只有两个入口**：点 `‹` `›` 逐周步进，或点「回到本周」取消手动选周。
  课表区没有横滑换周手势（`ScheduleGrid` 不拦截任何指针事件）。
- **纵向滚动**：可视区放得下时按节数等分铺满；放不下（矮屏 / 横屏 / 分屏 / 大字号 / 节数 > 12）
  就退回最小行高 `GridMetrics.rowHeight` 并启用 `verticalScroll`。
  见 `ScheduleGrid.kt` 的 `BoxWithConstraints` 分支。
- **课程块**：按下缩放走 `graphicsLayer`（不重排文字，按下不跳字）；先滑再松手不会误开详情
  （`ui/design/Interaction.kt` 的 `tapGesture` 按位移判定）。
- **课程详情**：从底部滑入的档案卡，向下拖或点遮罩关闭，拖动时遮罩透明度跟手变化。
- **底部标签栏**：选中块是一枚会滑动的胶囊，切换 Tab 时滑过去而不是硬切。

### 3.3 深色模式

跟随系统（`isSystemInDarkTheme()`）。整套颜色由 `ui/design/AppColor.kt` 的
`ChronoColors` 提供浅色 / 深色两套，课程配色也有两套（深色下不会出现"浅底深字放黑底上发光"）。
`res/values-night/` 负责窗口底色与状态栏图标。

### 3.4 动效

全部参数集中在 `ui/design/Interaction.kt` 的 `Motion`：

| 名称 | 时长 | 用途 |
|---|---|---|
| `pressSpec` | 130ms | 按压下沉 / 抬起 |
| `SWAP_IN_MS` / `SWAP_OUT_MS` | 240 / 150ms | 换周内容切换 |
| `pageIn` / `pageOut` | 260 / 180ms | Tab 切换 |

全部落在 **120–280ms** 区间；**禁止在调用点内联 `tween(120)` 这类魔数**。

---

## 4. 代码结构

```
app/src/main/java/dev/chronotable/
├── ChronoTableApp.kt         # Application：安装 CrashGuard
├── MainActivity.kt           # 唯一的 Activity，挂 AppChrome（深色模式）
├── CrashGuard.kt             # 全局未捕获异常落盘（filesDir/logs/crash-*.txt）
├── app/                      「后端」编排层
│   ├── AppViewModel.kt       # 只做转发
│   ├── Connectivity.kt       # 无网预检
│   ├── state/StateStore.kt   # 唯一持有 UiState（+ ScheduleView 缓存 + Clock）
│   └── login/                # LoginUseCase / TimetableImportUseCase
├── core/                     纯 Kotlin，可单测，不依赖 Compose
│   ├── async/Concurrency.kt  # ★ 线程纪律：调度器、按 key 串行、单飞去重
│   ├── domain/               # ★ ScheduleDomain：第几周/每天几节/同格合并/开学日期来源
│   ├── model/                # Course / Timetable（自带按周索引）/ BellSlot
│   ├── net/                  # SchoolHttp / TimetableFetcher / WebCookies
│   ├── parse/                # AHSTU 脚本、通用 EAMS、网页表格
│   ├── store/                # Repo：异步落盘、按文件串行；TimetableCodec 带版本号
│   └── WeekMath.kt           # 周次数学、当前节次、课程文案
├── data/KeystoreCrypto.kt    # Keystore AES-GCM 会话加密
└── ui/                       「前端」只画和接手势
    ├── design/               # 颜色（含深色）/ 字号 / 间距 / 动效 / 通用组件
    ├── schedule/             # 周次选择条、课程网格、页面骨架
    ├── shell/                # 页面外壳、底部栏、课程详情浮层、错误边界
    ├── login/                # 学号密码表单 + 内嵌 WebView + SchoolWebSecurity
    └── screens/              # 课表 / 设置 / 欢迎
```

### 4.1 解析规则要点（都在单元测试里覆盖）

- 优先级 1 是**网页表格**（`core/parse/HtmlTableParser.kt`），与用户肉眼看到的一致；
  优先级 2 才是脚本通道（`core/parse/AhstuParser.kt`）。
- 课程名取法与周次取法见 `HtmlTableParser.extractName` / `parseWeeks`（注释里写了为什么这么写）。
- 相邻小节的合并条件：**星期 + 课程名 + 教师 + 地点 + 周次全部相同**才合并。

### 4.2 并发契约

- 所有 IO 走 `AppDispatchers.io`，不另起线程池；
- 三个文件各一把 `KeyedLock`，同文件写串行、不同文件互不阻塞；
- 抓取用 `TimetableImportUseCase` 的序号 + Job 判活，旧结果不会覆盖新结果。

详细分层与并发契约见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

---

## 5. 构建与发布

工具链：JDK 25 + Gradle 9.9.2（**已提交 wrapper**）+ AGP 9.5.2 + Kotlin 2.4.21 Compose 插件 + compileSdk 37.1。

### 5.1 首次准备

```bash
cp local.properties.sample local.properties   # 再按需改 sdk.dir 与签名口令
```

`local.properties` 不入库；CI / 干净机器用同名环境变量替代（见样例文件注释）。

### 5.2 常用命令

```bash
./gradlew :app:testDebugUnitTest     # 单元测试
./gradlew :app:lintDebug             # 静态检查（abortOnError = true，报错即失败）
./gradlew :app:assembleDebug         # 调试包
./gradlew :app:assembleRelease       # 正式包（需要签名口令）
```

Windows 上如果中文日志乱码，用仓库里的 `gradle-opt.ps1` 包装一层：

```powershell
.\gradle-opt.ps1 :app:testDebugUnitTest
```

### 5.3 签名

口令**不在源码里**。release 构建从下列位置读取（都没有会明确失败，不会静默用调试签名）：

| 变量 | 含义 |
|---|---|
| `CHRONOTABLE_STORE_FILE` | 签名库路径，默认 `tools/keystore/chronotable.jks` |
| `CHRONOTABLE_STORE_PASSWORD` | 签名库口令 |
| `CHRONOTABLE_KEY_ALIAS` | 密钥别名，默认 `chronotable` |
| `CHRONOTABLE_KEY_PASSWORD` | 密钥口令 |

### 5.4 发布前必跑产物校验

```bash
./tools/verify-release.sh app/build/outputs/apk/release/app-release.apk
# Windows：
.\tools\verify-release.ps1 app\build\outputs\apk\release\app-release.apk
```

它会逐项检查：应用名是中文、`mipmap` 入口 ≥ 3、ABI 只含 ARM、`allowBackup`/`usesCleartextTraffic`
为 false、正式包中没有 `DebugReceiver`、签名有效。**任何一项不过就拒绝发布。**

`deliverables/` 只放通过了这个校验脚本的包，文件名带 commit 短 sha；
每个包的 SHA-256 记录在 `deliverables/SHA256SUMS.txt`。

---

## 6. 已知限制

1. **必须人工登录一次**：滑块验证由学校服务端 wasm 检测，应用不尝试自动过。登录态失效（约数周）后需要再登录一次。
2. **学校站点证书**：默认拒绝所有 TLS 错误；只有"学校域名 + 证书链不完整（`SSL_UNTRUSTED`）"
   这一种情况会放行并提示，其余（域名不匹配 / 过期 / 设备时间错误）一律中断加载。
   见 `ui/login/SchoolWebSecurity.kt`。
3. 如果学校把登录入口换成新域名或再次改版，WebView 里点「返回」+「重新登录」仍可用，
   但解析器可能需要更新——三条通道（网页表格 / AHSTU 脚本 / 通用 EAMS）是分层设计，改一处即可。
4. 课表页抓取使用移动端 UA（与系统 WebView 一致）。
5. 开学日期：优先用教务系统给的；没有时可在「设置 → 开学第一周」手动校准。
   **手动值只在当前学期有效**，换学期后自动失效并提示（`ScheduleDomain.resolveFirstMonday`）。
6. 时区固定为 `Asia/Shanghai`（`app/state/StateStore.kt` 的 `SCHOOL_ZONE`），不跟随设备时区。