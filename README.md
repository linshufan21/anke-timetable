# ChronoTable 工作区

Android 单机应用「ChronoTable（安科课程表）」的工程工作区。本文件说明目录职责、构建与交付约定，供后续维护者快速定位。

## 目录结构

```
work3/
├── README.md                      本文件：工作区导航与约定
├── .gitignore                     主仓库忽略规则
├── .workbuddy/memory/             会话工作日志（按日期）
├── reports/                       质量评审与优化实施报告（过程文档）
├── deliverables/                  对外交付物（唯一可信来源）
│   ├── ChronoTable-<版本>-release-<sha>.apk   当前可发布包
│   ├── SHA256SUMS.txt             所有包的 SHA-256 校验清单（ct.sh sums 生成）
│   ├── server/                    服务器端部署包
│   └── deprecated/                已废弃包 + README（禁止分发）
├── probe/                         教务系统抓包/逆向探针数据（含敏感信息，不入库）
└── .agents/worktrees/
    └── ahstu-course-app/          ★ Android 源码工程（分支 ahstu-course-app）
        ├── app/                   主模块源码与测试
        ├── docs/                  ENGINEERING（工程手册）/ ARCHITECTURE / CHANGELOG / eams-format
        ├── deploy/                服务端脚本与部署包源（APK 副本不入库）
        ├── .github/workflows/     CI：工程文件完整性 + 无密钥泄漏 + 单测 + lint
        ├── gradle/ gradlew*       Gradle wrapper（入库）
        ├── tools/                 构建与发布工具
        │   ├── ct.sh              ★ 统一入口（build/test/release/push/sums/strict）
        │   ├── verify-release.sh  产物校验（发布前必跑，跨平台）
        │   ├── push-update.py     清单生成 + RSA 签名 + 上传 + 回读校验
        │   ├── proguard-dictionary.txt  混淆字典（构建必需，必须入库）
        │   ├── _archive/obsolete/ 已废弃脚本（publish-update.sh 等，供追溯）
        │   ├── sdk/ gradle/       本地工具链（数 GB，不入库）
        │   ├── keystore/          签名库（不入库）
        │   └── ref/ _aar/ domtest/ frames/ 工程参考资料（不入库）
        └── local.properties       本机私有配置（不入库）
```

## 核心约定

1. **源码唯一可信位置**是 `.agents/worktrees/ahstu-course-app`，分支 `ahstu-course-app`。主仓库 `master` 只作容器与文档，不直接放源码。
2. **交付物唯一可信位置**是 `deliverables/`。只放通过 `tools/verify-release.*` 校验的包，文件名带版本与 commit 短 sha。发版前执行 `sha256sum -c SHA256SUMS.txt`。
3. **`reports/` 是过程文档**，记录评审与优化的决策依据；**`docs/CHANGELOG.md` 是用户可见变更的权威记录**。两者职责不同，不要混写。
4. **敏感数据隔离**：`probe/`（抓包、Cookie、令牌）与 `local.properties`（签名口令）绝不入库，已被 `.gitignore` 覆盖。
5. **`tools/_archive/` 是冷归档**：历史调试产物只进不出，不参与构建，不入库。需要时可按文件类型（scripts/screenshots/logs/data）检索。
6. **不做 git 推送**：所有改动均为本地操作。若需同步远端，由用户显式决定并执行。

## 构建与验证

**所有操作走统一入口 `tools/ct.sh`**，不要手敲 gradle 命令：

```bash
cd .agents/worktrees/ahstu-course-app

./tools/ct.sh status        # 当前版本 + 交付物 + 服务器在线清单
./tools/ct.sh test          # 只跑单测
./tools/ct.sh build         # 单测 + lint + release + 产物校验
./tools/ct.sh release       # 完整发版（构建→校验→拷交付→推送）
./tools/ct.sh sums          # 重新生成 SHA256SUMS.txt 并自检
```

签名口令通过环境变量 `CHRONOTABLE_STORE_*` 提供，缺失时 release 构建会明确失败（设计如此，防止静默产出 unsigned 包）。`ct.sh` 会自动从 `gradle-opt.ps1` 读取。

**详细的工程规范、发版流程、故障排查手册见 [`docs/ENGINEERING.md`](.agents/worktrees/ahstu-course-app/docs/ENGINEERING.md)** —— 包括「登录白屏先查端口」「检查更新 403 先查 strict」「推送 TLS 超时先重启服务」等真实踩坑记录。

## 当前状态

- 最新版本：**1.4.4**（versionCode 22），产物 `deliverables/ChronoTable-1.4.4-release-0a7080a.apk`；配套服务器重建包 `deliverables/server/chronotable-server-deploy.zip`（纯公开内容：脚本 / 公钥证书 / 清单与签名 / APK，**不含任何私钥或访问密钥**）。按约定只交付 APK，未发邮件。服务器清单已自动推送到 1.4.4。
- 已修复：WebView 未 loadUrl 白屏、CAS 登录检测矛盾、自动填表选择器、导入成功后卡在完成页。
- 已新增：凭据加密记忆（默认开启，独立 Keystore 密钥）、刷新会话优先静默更新、考试模块（三格导航 + 手工录入 + 文本粘贴导入）、教务导入与考试刷新（蓝/淡黄发光点标注来源）。
- 1.2.1：教务考试抓取改为「入口页取批次 → 数据页取考试」两步法，自动优先选「期末」，遍历全部表格，界面可切换批次并显示抓取诊断。
- 1.2.2：移除会导致 HTTP 500 的虚构批次选项（URL 始终带必需的 `examBatch.id`）；考试列表精简为科目+时间、点整行从底部弹出完整详情；修复课表课程块需二次点击；无具体时刻的考试不再显示 `00:00`。
- 1.2.3：抽出共用 `AppBottomSheet`，课程/考试详情复用同一套弹簧动画与渐变遮罩；详情「日期+时间」合并为一行「考试时间」；校区显示名改为「龙湖/凤阳」。
- 1.2.4：三个页面标题统一 28sp；校区分段改为与底部栏同款滑动胶囊；考试页去掉所有调试性说明文字（失败改走 Toast）；修通了从未被收集的 Toast 事件通道。
- 1.2.5：修复「考试安排」列时间整列漏读（真机表头不带「时间」二字）+ 全角波浪号归一化 + 未标注列兜底扫描；粘贴导入区间残片；刷新补时间时保持记录 id。装好后点一次「刷新」即可补全已存考试的时间。
- 1.2.6：课程 / 考试卡片改为与底部导航同款的并发响应——状态即时、动画追赶并可中途重定向、进场与退出期间输入穿透到下层；切 Tab 与卡片离场并发；动画规格不变。
- 1.2.7：修复「进场动画期间点空白不能取消」——移除 `settled` 门控，遮罩从第一帧起即可瞬间取消，动画从当前位移重定向滑回；保留退出期间输入穿透，按要求不提供进场期间连续切换卡片。
- 1.3.0：设置页内置应用内更新（HTTPS 清单 → 校验 SHA-256 与签名 → 下载 → 覆盖安装；AK 零进包，独立网络客户端不复用教务 Cookie）；发布脚本 `tools/publish-update.sh`；设置页说明小字全部删除、版本改为动态读取。
- 1.3.1：**不用买域名也能用内置更新**。服务器只有公网 IP 时用「自签证书 + App 内置信任」保持全程 HTTPS；默认更新源预置、装好即可用；服务器端已改为 Python HTTPS + systemd（该机没装 Nginx）。
- 1.4.0：**自动推送 + 更新源私密 + 按攻击报告加固**。`tools/push-update.py` 一条命令（或 `--watch` 常驻）自动完成清单生成、离线 RSA 签名、HTTPS 授权上传与回读校验，全程零 AK；设置页不再显示/编辑更新源，检查到新版本自动下载安装；清单先验签再解析，端点编码注入、dex 无明文 URL；修 P0-1/P0-2/P0-3（SSL 无条件放行、登录页子串判据、凭据长度旁路）与 P1（签名信任根、R8 字典、v3 签名、启动签名自检）。新增 9 条安全用例，全套 188 单测通过。
- 1.4.1：**回退 1.4.0 中拦死教务登录的两处加固**。校域白名单内放行所有 TLS 错误（非校域伪装域名仍拒绝），撤掉凭据密钥的 `setUnlockedDeviceRequired` / 生物特征失效限制并加入覆盖安装时的无损密钥轮换；JS 注入的 host 二次校验改为校域后缀匹配、允许 SSO 回跳 http。清单 RSA 验签、端点编码注入、五重下载校验、R8、v2+v3、签名自检等全部更新/反逆向加固保留。新增 1 条真跑回归用例，全套 189 单测通过。
- 1.4.2：**登录模块彻底放行**（用户明确要求）。清空登录 WebView 的全部校验：TLS 错误无条件 `proceed()`，删除 `SchoolHosts` 白名单、跳转拦截、登录页 URL 判据、注入 JS 的 host/协议二次校验与「只填一次」门控，关闭 Safe Browsing；每个页面加载完都尝试自动填充。凭据加密、密钥轮换与更新链路全部加固保留。**代价**：登录页不再做任何来源校验，中间人可伪造页面读取自动填入的账号密码（用户主动接受）。
- 1.4.3：**修复登录白屏的真正根因**。1.4.0 的安全加固把明文 HTTP 全局禁掉（`usesCleartextTraffic=false` + `cleartextTrafficPermitted=false`），而本校 SSO / 教务系统实际是 `http://`，WebView 请求被系统网络策略静默丢弃——表现是「进度条停 10%、整页纯白、没有失败页」，所以前几轮放宽 SSL 校验全都无效。现仅对 `ahstu.edu.cn` 子域放行明文，`base-config` 仍全面禁止，更新链路仍强制 HTTPS；WebView 混合内容改为 `ALWAYS_ALLOW`。
- 1.4.4：**登录页增加 TCP 可达性预检**（`core/net/SchoolReachability`）。真机根因确认：学校教务系统 `jwxt` / `sfzt` / `sso` / `www` 的 443 端口全部不可达（校园网 + 移动流量都失败），而 WebView 在 TCP 握手阶段会同时丢失 `onPageStarted` 与 `onReceivedError`，表现为纯白无提示。现在打开网页前先用 5 秒 TCP 探测，连不上直接显示「连不上学校服务器」并说明是学校侧问题；看门狗超时也从 25s 收紧到 12s。
- 发布密钥位于**项目外** `~/.chronotable/`（`update-rsa.key` / `update-rsa.pub` / `access.secret`），均不入库、不进 APK、不进部署包。
- 待真机验证：**学校教务系统恢复后能否正常登录导入**、CAS 回跳形态、SPA 输入框定位、滑块后会话采集、凭据记忆与锁屏静默刷新、底部详情卡片与课表单击交互、教务考试页真实 HTML 的解析结果。
- 相关方案：`reports/教务导入与考试刷新-实现方案.md`（已实施）。
