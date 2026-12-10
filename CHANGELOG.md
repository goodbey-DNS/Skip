# CHANGELOG

> 规矩：每轮修改必须记录（改了什么/为什么/影响面/踩坑），换电脑先读本文件再动手。

## 0.17.87 - 2026-12-10 · 审查修复：构建门禁、数据安全、文档对齐（B1–B6 + M 系列）

### 背景

对 0.17.86 做了一次从 0 的静态审查（本机无 JDK/SDK，未编译、未跑单测）。以下六条是必须先修的，逐条记录。

### B1 `build.gradle` 编码损坏：三条配置静默失效（最重要）

0.17.82 那次提交（`96c2875`）把整份文件用 GBK 转了一遍：中文注释变乱码，**换行被吞**——
`minifyEnabled false`、`disable += [...]`、`warningsAsErrors = true` 三行并进了上一行注释，
`implementation 'androidx.core:core-ktx:1.18.0'` 同样被吞。后果：

- `warningsAsErrors = true` 不生效 → CI 的 lintRelease 只拦 error，warning 全放过。本 CHANGELOG 里 0.17.82 写的「warning 也算失败」与实际不符；
- `lint.disable` 不生效 → OldTargetApi / GradleDependency / ObsoleteSdkInt 照常报（只是没被当错）；
- `minifyEnabled false` 落到 AGP 默认值（同为 false），当前行为不变，但显式声明没了；
- core-ktx 直接依赖丢失，靠 appcompat 的传递依赖编译通过，版本不受控。

处理：按损坏前的原文（`HEAD~5`）恢复整份文件，只保留 versionCode 158 / versionName 0.17.86 这两处后续改动；注释里写错的 `core 1.12.0→1.19.1` 按实际依赖改成 `→1.18.0`。CI 新增 `Guard build.gradle encoding and key flags`：python3 校验 UTF-8 合法、无乱码字符、四条关键配置独立成行，下次再被编辑器转码直接红叉。

### B2 导出引擎日志后分享必失败

`MaintenanceActivity.exportEngineLog` 把日志写到 `filesDir/engine-export/`，而 `file_paths.xml` 只声明了 `backup/`，`FileProvider.getUriForFile` 抛 `Failed to find configured root`，用户只看到「分享失败」。

处理：`file_paths.xml` 增加 `<files-path name="engine_export" path="engine-export/" />`。

### B3 快照保存泄漏 FileOutputStream

`SnapshotStore.save` 里 `compress(fmt, 90, FileOutputStream(...))` 没有关流，每抓一份快照漏一个 fd，只能等 finalizer 回收。

处理：改成 `FileOutputStream(...).use { }`；服务里两处 `bitmap.recycle()` 移进 `finally`，存盘抛异常也回收。

### B4 规则/词表文件并发写可能整体丢失

`RuleStore.write` 无锁、tmp 名固定、改名失败先 `f.delete()`。备份恢复（Io 线程）与界面改动/记账（主线程）交错时，最坏会把 `rules.json` 删掉且无处回填。

处理：`write` 加 `@Synchronized`（与 `flushHits` 同一把锁，重入安全）、tmp 名带 UUID、回退改为「覆盖写」不删原文件；`KeywordStore.write` 同样处理。

### B5 无障碍声明与实际动作范围不符

`accessibility_service_description` 写的是「只在应用冷启动的头几秒内动作」，实际用户规则与结构路径规则在匹配的应用/页面上随时会点。

处理：description / summary 改成真实边界——内置词限开屏窗口，自建规则限它记录的那个应用与页面。

### B6 SimpleDateFormat 跨线程 + 保活日志丢行

`StatsStore` 是 object，`timeFmt` 被主线程与 Io 线程共用；`pushLog` 是「读-改-写」复合操作，两线程交错会丢行。

处理：换 `DateTimeFormatter` + `LocalDateTime.now()`，`logEvent` 加 `@Synchronized`。

### 第二批：中优先级（M 系列）

同一轮审查里剩下的问题，按「会不会咬人」排：

- **M5 快照广播可被任意 App 触发**：接收器必须 `EXPORTED`（通知栏 PendingIntent 由系统代发），又没有权限可挂，固定 action 等于把「截屏 + 抓控件树 + 落盘」开放给全设备。现在 action 改成服务启动时生成的随机串（`TAKE_SNAPSHOT.<uuid>`），外部猜不到也重放不了；服务退出时同时撤掉常驻通知（M9），旧按钮不会变成死键。**副作用**：早期记在 CHANGELOG 里的 `am broadcast -a …TAKE_SNAPSHOT` 调试命令不再生效，验证接收器改用通知栏按钮或悬浮球。
- **M6 路径规则绕过两道闸**：`tryPathRule` 原来排在「同 App 4 秒冷却」和「误点页 10 分钟静默」之前，等于刚点错的页面上路径规则下一帧还能再点。两闸前移到 `scanAndAct` 开头，三条通道一视同仁。
- **M7 词表静默覆盖**：同一 App 再存一份词表会 `removeAll` 掉旧的，界面只提示「已保存」。改成并集合并（命中/排除各自去重、按 20 条截断），保留用户原来的启用状态；对话框与 Toast 都写清楚是「合并」。
- **M8 词表删除无确认**：与规则、快照的删除交互不一致，补确认框。
- **M10 遍历超时用墙钟**：`NodeScanner` 原来用 `System.currentTimeMillis()`，校时会让它提前中止或永不触发；改 `SystemClock.elapsedRealtime()`。
- **M11 备份恢复无上限**：`readBytes()` 对 zip 条目没有上限，构造过的包能让恢复 OOM 或塞满存储。加四道限制：单条目 8MB、解压总量 64MB、条目数 5000、快照目录 200，超限整份拒绝。
- **M12 CI 改的是仓库外的配置**：原来 CI 用 `sed` 删 `settings.gradle` 的镜像行再构建。现在 `settings.gradle` 用 `CI` 环境变量关镜像，CI 删掉那条 sed，构建配置与仓库一致（Gradle 发行包的下载源仍单独 sed，那是纯下载）。
- **M13 手动关闭后不再复活**：以前用户关掉无障碍，15 分钟周期任务会把它写回去（授权即视为接受），本质上是在与用户对抗。现在服务 `onUnbind` 延迟 1.5s 再读一次设置，确认里面已经没有本服务，就记 `manual_off_at`；`checkAndRecover` 看到它只返回一句提示——不写回设置、也不发提醒。覆盖安装同样会清设置，靠 `lastUpdateTime` 2 分钟窗口排除，否则每次升级都会把自动复活永久关掉；用户重新打开（服务连上）即清标记，之后的崩溃仍照常复活。
- **M3/M4 文档与许可**：README 补权限表（5 项，逐项写用途），把「零权限」改成「不申请 INTERNET/存储/位置」；许可表述改成「以 MIT 为准」，不再写与 MIT 冲突的「禁止商业用途」。
- **M1/M2 文档漂移**：README 与 `design.md` 第 2 节原来仍在讲坐标规则、右上角启发式；改成与代码一致（L4 标「已停用 0.17.72」，补一节说明用户规则不受 4 秒窗口限制）。
- **L 级**：`.gitignore` 补 `*.apk` / `dist/`；修三处「代码与左花括号同一行」的格式；`!!` 清理到 0；通知失败的 `catch (SecurityException)` 改成留痕；新增 `.editorconfig`（`charset=utf-8`），从编辑器层面断掉 B1 那类转码事故；**删掉 `util/GlassBar.kt`**——里面的 `GlassTabBar` 全仓库 0 引用（只出现在 0.6.x 的历史条目里），是那版被子窗口模糊实测否定的实现，后来换成 `GlassBarView` 之后原文件一直留在仓库里。

### 验证

静态层（改完当场跑的）：

- python3 校验脚本本地实跑：修好的文件 exit 0；对 0.17.86 的损坏文件 exit 1（乱码 + 三行缺失）；
- `file_paths.xml` / `strings.xml` / `AndroidManifest.xml` 通过 XML 解析；
- `build.yml` 通过 PyYAML 解析（15 个 step），并把新增 step 的 `run` 抽出来用 Git bash 实跑通过；
- 改动过的 `.kt` 括号计数配平；`settings.gradle` 的两处 `def` 都在各自 block 内（Gradle 要求 `pluginManagement` 是首个语句）。

构建层（2026-12-10 本机补跑，JDK 21.0.13 + AGP 9.5.0 + compileSdk 36）：

| 命令 | 结果 |
|---|---|
| `:app:testDebugUnitTest` | ✅ 112 个用例，0 失败 0 跳过（真正编译通过） |
| `:app:lintRelease` | ✅ 零 issue（`warningsAsErrors = true` 真生效） |
| `:app:assembleDebug` | ✅ `app-debug.apk` 3.94 MB |
| `:app:assembleRelease` | ✅ `app-release-unsigned.apk` 2.95 MB（本地无密钥，未签名） |

两条环境侧记录：

- **工程路径含中文**（`G:\teleagent工作区\Skip`）会让 AGP 直接拒绝构建，已在 `gradle.properties` 加 `android.overridePathCheck=true` 并注明原因；CI 在 ASCII 路径下构建不受影响，代价是每次构建会多一行 experimental 警告。
- `local.properties` 的 `sdk.dir` 必须写成 `G\:/android-sdk`（冒号要转义），否则 lint 的 `PropertyEscape` 会以 error 级杠下。

### 真机验证（2026-12-10，Xiaomi 22081212C / Android 15 / HyperOS 3）

用自建探针 App（`SplashProbe`：全屏黑底 + 右上角可点「跳过」+ 5s 倒计时，主页上故意再放一个「跳过」）把链路变成确定性用例：

| 场景 | 结果 | 证据 |
|---|---|---|
| 开屏命中 → 点击 → 核验 | ✅ | 探针 18:02:54.382 显示开屏，54.539 被点（157ms），54.572 进主页；引擎 `HIT「跳过」264x132 规则=splash-common-text`(2ms) → `hot-hit` → `verified (attempts=0)` |
| 同 App 冷却 | ✅ | `cooldown com.test.splashprobe 402ms` / `3998ms`，冷却期内事件被拦 |
| 续窗落点 | ⚠️ 符合设计 | 点击后 56ms 开续窗，把主页上的第二个「跳过」也点了；这是 design 第 8 节第 19/21 条的行为，靠 `plain-act learn` 收敛 |
| 高德地图（0.17.60 曾误点） | ✅ 无误点 | 28 次扫描 / `nodes=86` / `hits=0` |
| 抖音（图片型开屏） | ✅ 不崩不乱点 | 22 次扫描 / `nodes=65` / `hits=0` |
| 手动关闭不复活（M13） | ✅ | 清空设置 → 4s 内写 `manual_off_at`；强跑 Job 后设置仍为空；保活流水有「检测到你在系统设置里手动关闭」；重新打开后标记被清 |
| 抓快照（原入口） | ❌ 不可用 | HyperOS 把常驻通知折进「更多通知」，悬浮球受 MIUI 悬浮窗策略限制；三步操作在 3~5 秒开屏里根本来不及 |
| 导出引擎日志 → 分享（B2） | ✅ | 生成 55,069 B 的日志，系统分享面板 `ChooserActivity` 打开 |
| 备份导出 → 恢复 | ✅ | 导出 2,155 B 的 zip 并弹分享面板；「恢复最近一次」对话框列出文件名，恢复后提示「规则 0 / 关键字 0 / 快照 2 份 / 设置 2 项」，恢复前自动存了后悔药 `…-215051.zip` |
| **指定 App 自动抓（新增）** | ✅ | 探针 21:33:10.716 开窗 → 11.374 `auto-capture`（650ms）→ 11.621 `snapshot saved nodes=3 1220x2712`；它的 `tree.json` 里是 `跳过` + `5s 后进入`，证明确实抓到了开屏页 |

附带确认一条已知行为：`uiautomator dump` 会解绑并重建无障碍服务（第 8 节第 26 条），保活流水里 18:04–18:11 那一串「已连接」是 dump 造成的，不是 App 在重启。

### 抓取入口改造：指定 App 自动抓一张

真机测试把原来的抓取入口判了死刑：开屏只有 3~5 秒，「下拉 → 更多通知 → 抓取」三步来不及，悬浮球又受 MIUI 悬浮窗限制。于是新增一条**不依赖手速**的路径：

- 规则页新增「抓不到的开屏，让它下次自动抓一张」+「选择 APP」→ 写 `pending_capture` 集合；
- `enterHotWindow` 时若该包在集合里，**开屏窗口打开后 650ms** 抓一次（更早广告没渲染，更晚可能已被引擎点掉）；
- **只在「本轮 0 命中」时抓**并消费标记（`takePendingCapture`）：命中了说明引擎已处理，标记留到下次，不白白用掉机会；
- 不无条件抓：每次冷启动都截图会把正常页面一起存下来，隐私与存储都不接受；
- 验证：抖音、探针两次自动落盘，探针那张的节点文本里正好有「跳过」「5s 后进入」。

遗留：真实广告跳过仍待有人值守时补测（今晚高德/抖音都没下发广告）。

### 真机又抓到一个：分享面板读不到文件

导出备份时系统日志里有：`Permission Denial: opening provider ... FileProvider ... not exported`。
原因：只给 `EXTRA_STREAM` + `FLAG_GRANT_READ_URI_PERMISSION` 不够——Android 11+ 的分享面板会在
**独立进程**里读文件做预览，只有通过 `clipData` 声明的 URI 才会被一起授权过去。

处理：`share()` 里补 `clipData = ClipData.newRawUri(file.name, uri)`。重测后同样的操作再无 Permission Denial。
这条不影响“能不能分享成功”（选中目标 App 拿得到授权），但预览缺失、且部分只读 clipData 的接收方会失败。

### 还没动

- 发布包不混淆（`minifyEnabled false`）。源码本来就公开，混淆只影响体积与逆向门槛，不影响任何「藏起来的东西」；代价是崩溃栈要看 mapping，与现在靠 logcat 排查的工作流冲突，所以保持关闭。真要开，见当轮讨论的结论。
- `SkipAccessibilityService` 仍是 2500+ 行单类：拆分要牵动服务生命周期，单独评估。

## 0.17.86 - 2026-11-15 · 祖先过大时退回点自身；补 Android 13 受限设置引导

### 为什么

读了 `pxlwjp0425/autoskip`（快跳）的 README。它不是同类里最强的，但有两处正好戳中我们的空白：

1. 它把「面积闸」同时用在**向上找可点祖先**这一步上——「祖先太大就不点它，退回点节点自身中心」。
   我们只把面积闸用在最终候选上，祖先超限就整次放弃。
   现实场景是：不少 App 把根布局设成 `clickable` 实现「点空白关闭弹窗」，开屏页的「跳过」
   挂在这层整屏容器下面，于是可点祖先 = 整屏 → 面积闸判掉 → 连带把真按钮一起放弃。
   日志只写「超出面积上限」，看着像规则写错了。
2. 它的 README 用整整一段讲 Android 13+ 侧载应用拿不到无障碍权限（「受限制的设置」），
   四步解法写得很细。我们的用户全是自己装 APK，这一关大概率会遇到，而界面上只有一句
   「查看无障碍设置」——进去看到灰色开关就卡死了。

### 改了什么

- `NodeGates.shouldFallbackToSelf`：纯函数，祖先超限而命中节点自身合规时返回 true。
- `NodeScanner`：候选目标改为可变（`target`），祖先面积超限且自身合规时退回点命中节点，
  命中日志加后缀 `(祖先过大→点自身)`，便于在诊断里认出这类命中。
- 首页状态卡底部新增「受限制的设置」引导（`restricted_hint` + `open_detail_button`），
  只在**设置里没开**无障碍时出现，开了完全不占空间；按钮直达本应用详情页。
- 自检时发现并修：`RuleStore.sameMatcher` 没把 `parentCls` 算进「同一个匹配条件」，
  于是同词同页、只差锁父容器的两条规则，后建的会把前一条覆盖掉。加一行比较修掉。

### 验证

- 单测 **112 条全过**，`NodeGatesTest` 新增 4 条：整屏祖先配小按钮退回 / 祖先合规不退回 /
  两边都超限放弃 / 自身尺寸无效放弃。
- `lintRelease` 通过（0 条 error，仅剩 3 条既有 info：targetSdk 版本提示、compileSdk 有新版、
  mipmap-anydpi-v26 冗余）。
- 真机 ac250e7d 覆盖安装到 0.17.86：首页无障碍已开时，引导文字与按钮均不显示，布局无异常
  （与 0.17.85 截图逐块对比一致）。
- 真机实跳回归（覆盖同一份 0.17.86 产物）：
  - 第 1 轮 17:25 冷启动 360 清理大师，**没跳**（15 次未变）。原因是覆盖安装后服务刚重连，
    落在 20 秒预热期里（design.md 第 25 条的已知机制），不是引擎问题；
  - 第 2 轮 17:26 再冷启动一次，**跳过成功**，累计 15 → 16，360 清理大师 14 → 15。
  - 诊断页日志完整：`hot-hit 2758ms 规则=splash-common-text` → `verified (attempts=0)`，
    两段式开屏靠 `retry-window` 补了第二段命中。
  - 本轮**没有**出现 `(祖先过大→点自身)` 后缀，说明新加的退回逻辑没有干扰正常命中路径。
- 「受限制的设置」引导分支补测通过（此前只验证了「已开启时不显示」，未验证显示侧）：
  关掉无障碍后首页状态卡变「✗ 未开启，点下方按钮去系统设置开启」+「去开启无障碍服务」，
  下方出现引导文案与「打开应用详情页」，文案四步完整、布局无空白、排行榜未受挤压；
  点按钮跳到 MIUI 自家「大小姐 · 0.17.86」应用信息页
  （`com.miui.securitycenter/.appmanager.ApplicationsDetailsActivity`，taskDescription=「应用详情」），
  右上角 ⋮ 就在文案所指的位置，说明 `ACTION_APPLICATION_DETAILS_SETTINGS + package: URI` 走通。
  复现这道分支有两个坑：
  1. 只删 `enabled_accessibility_services` 没用——15 分钟周期的 `KeepAliveJobService`
     会在包被拉起瞬间补跑 `checkAndRecover → tryReEnable`，2 秒内把服务登记写回去，
     界面只闪一下「已开启但没连上」的中间态。必须先 `pm revoke WRITE_SECURE_SETTINGS`
     （真实侧载用户本来也没有这个 adb 权限，所以这反而更接近现场）。
  2. `pm disable` 改不动发布版应用的组件状态，报
     `SecurityException: Shell cannot change component state`，想停 Job 走这条路行不通。
  测试完成后已 `pm grant` 回权限并确认 `Bound services` 重新出现。

### 影响面

退回点自身只在**祖先是整屏容器**时触发，此时原本是直接放弃，所以只会增加命中、不会新增
误点方向——点几十像素的小控件比点整屏容器安全。引导文案只在未开启无障碍时出现，
已开启用户（含 adb 强开的）看不到任何变化。

### 没做的（看得到但这次不抄）

- `excludes` 反向词：它能治「用户写『关闭』结果点到『关闭个性化推荐』」，但要动规则 schema
  和规则页编辑入口，属于新功能，等攒到真实误点样本再说。
- 规则组（应用-组-规则三级）：它需要是因为有几百条订阅规则要归类；用户自己点选出来的规则
  通常个位数，分组的价值不如「按应用排除」。
- 订阅分发：它的核心卖点，必须联网；我们的红线是不申请 INTERNET 权限。
- root 守护（KernelSU 模块 + `oom_score_adj=-1000` + 15 秒复活）：确实能做到，代价是
  解锁 Bootloader。我们实测两天进程没死，暂不需要。

## 0.17.85 - 2026-11-15 · 规则支持锁定父容器（parentNames）（与 0.17.86 合并发布，未单独打 tag）

### 为什么

读 GKD 的文档后确认了两件事：它和大小姐用的是同一棵无障碍树，**图片型开屏它同样跳不了**
（`node` 类型只有 id/vid/name/text/desc/几何/父子关系，没有任何图像属性）；真正的差距在
**规则能描述什么**——它的选择器能写 `A > B`（祖先）、`B + C`（兄弟），我们只能描述节点自己。

这正好卡在 design.md 第 13 条上：`tt_` 前缀被迫移除，因为静态分析只能证明「这个 id 名在包里
存在」，证明不了「它属于穿山甲还是淘宝 3D 试穿」。看一眼父容器就能分开。

按「只取最小子集」的原则，不做完整选择器，只加一层「爹是谁」。

### 改了什么

- `SkipRule.parentNames`：命中节点的祖先类名包含其中之一才放行，向上看 6 层。
- `NodeGates.ancestorAllowed`：纯函数，短名包含匹配、忽略大小写；祖先读不到时按**不通过**处理
  （方向与全局一致——宁可漏跳）。
- `NodeScanner`：`neighborHints` 校验之后加这道闸，只对声明了 `parentNames` 的规则执行，
  普通规则零开销；新增 `ancestorClassesOf()` 逐层 `runCatching`，读失败只丢该层。
- `SkipAppRule.parentCls`：持久化字段（json 键 `parentCls`），默认 null。
- 快照点选生成的确认框新增第三个按钮「锁父容器」：选了才写入 `parentCls`，
  且只在能取到父节点类名时出现（根节点、路径为空则不提供，不猜）。
- 规则列表把锁定条件显示出来（`/ 锁定父容器 LinearLayout`）。不显示的话，
  用户看到一个「收窄过」的规则和普通规则长得一样，漏跳时会以为规则坏了。
- 顺带修：删除单条规则 / 单条快照的确认按钮原来借用「确认清空」，删一条却说清空，
  现在改用新增的 `action_delete`「删除」（`action_confirm_clear` 只留给真正的清空操作）。

### 验证

- 单测 **108 条全过**，`NodeGatesTest` 新增 7 条：没要求就放行 / 读不到祖先不放行 /
  短名包含 / 大小写不敏感 / 都不匹配 / 任意一层命中 / 空串等于没要求。
- `lintRelease` 通过（0 条 error；3 条既有的版本提示属于 info 级，不在闸门内）。
- 真机 ac250e7d 完整走通（0.17.84 → 0.17.85 覆盖安装，数据延续）：
  1. 设置 → 跳过规则 → 快照「设置 11-09 07:43」→ 选 `#28 TextView`（文字「已关闭」）→
     生成跳过规则 → 输入框预填「关闭」→ 下一步；
  2. 确认框出现三个按钮「锁父容器 / 取消 / 保存」，正文说明「要求按钮的上一层是 LinearLayout」，
     说明 `parentClsOf()` 从快照 path 正确取到了父节点；
  3. 点「锁父容器」→ 规则页出现「设置 1 条」，描述为
     `按编号 com.android.settings:id/text_right / 文字里包含「关闭」 / 锁定父容器 LinearLayout / 动作：点一下`
     —— 这一行同时证明 `parentCls` 写进了 json、重新读回来、并且 UI 能展示；
  4. 删除该测试规则 → 列表回到「迅雷 1 条」，与测试前一致；
  5. 迅雷那条旧规则显示为 `按编号 … / 文字里包含「跳过」 / 动作：点一下`，没有锁定提示，
     向后兼容没问题；
  6. 删除确认框按钮已变为「删除」。

### 影响面

旧规则、内置规则 `parentNames` 全为空，行为与 0.17.84 完全一致。只有用户在确认框里主动选了
「锁父容器」的新规则才多一层约束，失配表现为漏跳，不会乱点。

### 没做的

不做完整的 CSS 式选择器（兄弟、后代、深度先序、正则组合）。理由：规则 schema、点选 UI、
诊断翻译、单测全要跟着改，属于结构性重构；而当前观察期还没有「某 App 反复漏跳、节点树里明明
有按钮」的真实样本，改完无法验收。等有样本再说。

## 0.17.84 - 2026-11-15 · 内置词表长期关闭时首页给出提示

### 为什么

内置默认词是文字型开屏广告的总闸（design.md 第 29 条）。关掉之后，页面上明明写着
「跳过」也一律 `no-match`，日志表现和「引擎坏了」完全一样。真机上已经发生过一次：
用户自己在规则页关的开关，几天后回来问是不是失效了。

这不是新问题，是第 29 条的另一半——那条只把「排查顺序」写进了文档，靠人自己想起来去翻
开关；这一条把话说在用户看得见的地方。

### 改了什么

- `core/BuiltinWordsNudge`：判定抽成纯函数，四条同时成立才提示——开关关着、起点时间有效、
  关闭期间扫过一次页面、已满 24 小时。缺任何一条都不打扰。
- `EnginePrefs`：新增 `builtin_off_since` / `builtin_off_scanned` 两个键。
  重复写 false **不刷新起点**（否则每次冷启动重写一遍，计时永远回零，提示永远出不来）；
  重新打开时两个键一起清。`ensureOffSince()` 给升级前就关着的存量用户补一个起点，
  从补的那一刻起算，不会升级完立刻弹。
- `SkipAccessibilityService`：扫描未命中分支调 `noteScanWhileOff()`。热路径只多一个
  volatile 布尔判断，首次写盘一次，之后直接返回。
- 首页新增横幅 `builtin_off_banner`（默认 `gone`，压在一级标题与服务状态卡之间），
  按钮直达规则页那个开关，不让用户自己找。

### 验证

- 单测 **101 条全过**，新增 `BuiltinWordsNudgeTest` 9 条：开关开着 / 无起点 / 没扫过页面 /
  差一分钟满一天 / 正好满一天 / 四条齐全 / 时长向上取整 / 未来时间戳不倒挂 / 文案小时与天换算。
- `lintRelease` **0 条**（`warningsAsErrors` 生效下通过）。
- 真机 M098FE（Android 17 / 0.17.83 → 0.17.84 覆盖安装，数据延续）：首页横幅不显示，
  开关为开时布局与升级前一致，没有多出空白。

### 影响面

只在「关着 + 满一天 + 还在用」三种条件同时成立时多一张卡片。其余情况零变化：
开关打开时 `refreshBuiltinOff()` 直接走 `GONE` 分支，不读额外数据；热路径不新增 IO。

### 踩坑

`app/build.gradle` 里的中文注释是历史遗留的双重编码乱码（UTF-8 与 GBK 混写，注释行还丢了
换行），git 里存的就是这个样子。改版本号只能用**字节级替换**（Latin1 一一映射读写），
用文本编辑器或 `Set-Content` 写回会把乱码固化，甚至吃掉换行破坏语法。

## 0.17.83 - 2026-11-09 · 备份恢复补一处文件名显示

### 为什么

`备份与导出` 这条路径从 0.17.79 起就没在真机上完整跑过（导出 → 恢复），
而它牵涉规则、关键字、快照三类数据，写坏了比漏跳一个广告严重得多。补测时撞到一个显示问题。

### 改了什么

从「文件选择器」选备份包时，标题显示成 `来自：image:1000002645`——那是
`uri.lastPathSegment`，媒体入口给的是一串文档 ID，不是文件名。用户看不出自己选的是哪个包。
现在先按 `OpenableColumns.DISPLAY_NAME` 取真实文件名，取不到才退回 lastPathSegment。

「恢复最近一次备份」那条入口本来就把文件名拼对了（`来自：最近备份 大小姐-backup-….zip`），不受影响。

### 真机实测（导出 → 恢复，Redmi 22081212C / Android 15）

- 导出：隐私提示准确报出「备份包含 6 份快照的页面文字（不含截图）」；zip 10215 字节，
  内含 `rules.json`、`engine.json`、6 组 `meta.json + tree.json`、`manifest.json`
  （`app=daxiaojie`、`version=0.17.82`、`fileCount=14`、注明不含截图）。
  没有关键字时 `keywords.json` 缺席，符合「有才打」的实现。
- 恢复走了两条入口：文件选择器选的包、以及「恢复最近一次备份」。两次都先生成一份
  「后悔药」zip（`backup/大小姐-backup-<时间>.zip`），再执行恢复。
- 恢复后核对：迅雷规则 1 条、快照 设置 5 份 + 迅雷 1 份（共 6）、关键字仍为空——
  与恢复前完全一致，快照按目录合并、没有产生重复。

### 统计写入压测（30 轮）

`tools/soak-stats.py --rounds 30`：verified 2 次、写被拒 0 次、排队超 3 秒 0 次、
执行超 5 秒 0 次。两轮命中都正常入库，首页计数从 6 涨到 12（含期间人工测试的几次）。
第 24 条的失效这轮没撞到，IO 埋点也一次都没告警——说明当前阈值不会误报，可以继续挂着观察。

### 踩坑

用 PowerShell 的 `Set-Content -Encoding UTF8` 改 `app/build.gradle` 会写入 BOM，
Groovy 解析直接报 `Unexpected character: '﻿' @ line 1`，构建起不来。
改构建脚本一律用 `UTF8Encoding($false)`（并顺手确认首字节不是 239,187,191）。

### 后续（同日）· 压测脚本改掉一个会「自己坑自己」的动作

30 轮压测里出现过三行 `疑似点进广告：com.qihoo.cleandroid_cn → com.android.settings`，
一度以为是引擎误判。查下来是脚本自己造的：每轮开头要切到「设置」制造换包，
如果上一轮的点击落在 sleep 窗口末尾，800ms 核验正好撞上切换动作，
前台已经是设置 → 判 `off-app` → 目标 App 还被拉黑 10 分钟，后面几轮自然全 0 命中。

改法：本轮收完日志后先静 4 秒（新增 `--settle`，默认 4.0）再进下一轮；
同时把 `off-app` 计数单独列一列，脚本自己造的误判能一眼看出来。

改完复跑 3 轮：verified 2 次、off-app 误判 0 次——同一目标、同一台机器，
之前是 0 次命中加三行误判。这套脚本以后要跑长压测，`--settle` 不要调小。

## 0.17.82 - 2026-11-09 · 统计写入加固、几何判据补测、lint 归零（未发布）

三件事一起做：design.md §8 第 24 条那笔只有怀疑没有证据的悬案、第 3 条列着的两块无测试判定、
以及一直挂着的 109 条 lint warning。

### A. 统计写入：把「静默失败」变成「有痕迹」

第 24 条的形态是：`verified` 一直在打，`skipad.db` 不涨，`DaxiaojieIo` 一条失败都没有，
force-stop 之后自愈。这轮没能在真机上复现，所以做的是**加可观测性**，不是猜着改逻辑：

- `StatsDb.insert()` 现在检查返回值。`SQLiteDatabase.insert()` 写失败时**不抛异常、只返回 -1**
  （SQLException 被它自己吞了，日志打在 `SQLiteDatabase` 这个 tag 上）——这正好解释了
  「为什么一条失败都没留下」。现在返回 -1 会先隔 50ms 重试一次，仍失败就由调用方记账。
- 统计入库那里补一行：`stats-insert-fail <pkg> 「<detail>」 两次写入都被拒`，同时进
  `decision.log`，手机上也能看到。
- `Io` 加了排队与执行耗时埋点：任务从提交到开始超过 3 秒记 `排队 Nms 才轮到（前一个任务在堵）`，
  单个任务超过 5 秒记 `执行 Nms`。单线程队列的盲点就是「排队的任务连一行日志都不会留」，
  这两条正好补上。只观测，不改行为。

### B. 几何判据抽成纯函数并补 30 条单测

`NodeScanner` 的中央区/面积/文本长度三道闸抽到 `core/NodeGates`；`CornerSkipFinder` 的
面积、宽高比、右上角位置、文案语义、打分抽到 `core/CornerGates`。判定逻辑逐条对齐，阈值原样搬。

- `NodeGatesTest` 12 条：30%/70%、20%/80% 四条边界都是开区间（压线算外面，宁可漏跳也不误点）、
  1 平方像素下限、面积上限含等号、真实 180×84 按钮能过、整屏容器过不了。
- `CornerGatesTest` 18 条：0.15%/3.5% 面积边界、宽高比 0.5/4.5 边界、72%/22%/2% 位置边界、
  8 字上限、非跳过语义（更多/菜单/search…）、四级打分与叠义。
- 测试总数 62 → **92 条，全过**。

踩到两个坑并写进注释：① 「8 个字」用 `跳过跳过跳过跳` 数出来是 7 个，用例一开始就写错了；
② 面积「小于上限 30%」不能用正好 30000 做边界，`0.3f` 在 Float 上是 0.30000001，
100000×0.3f = 30000.001，边界值会误判成「偏小」。

### C. lint 109 → 0

| 类别 | 条数 | 处理 |
|---|---|---|
| RtlHardcoded / RtlSymmetry | 28 | `paddingLeft/Right`、`marginLeft/Right` 全部改 `Start/End`，补对称 paddingEnd |
| HardcodedText | 32 | 抽到 `strings.xml`（26 个资源，←/› 各复用一个） |
| UseKtx | 16 | `edit {}`、`toUri()`、`createBitmap`、`withClip` |
| SetTextI18n | 8 | 改 `getString(R.string.x, args)`，新增 10 个带占位符的资源 |
| Switch / ClickableViewAccessibility 等 | 12 | `SwitchCompat`；`performClick`；`withClip`；`@SuppressLint` 附理由 |
| GradleDependency / OldTargetApi / ObsoleteSdkInt | 4 | 项目级 disable，注释写明原因（targetSdk 压 34、compileSdk 37 前提未验证、`-v26` 后缀删了 AAPT 报错） |
| UselessParent | 2 | `tools:ignore` + 注释：外层 padding 是刻意的「卡片外留白」，挪上去视觉会变 |

一次性把 `Switch` 换成 `SwitchCompat` 时踩到：XML 标签名换掉之后，Kotlin 侧
`findViewById<Switch>` 也要跟着换，否则运行期类型转换崩；另外 PowerShell 单引号里的
`` `n `` 不会转义，写文件时会留下字面量反斜杠 n，两次把 XML 写坏又修回来。

### 验证

- `testDebugUnitTest` 92 条全过；`assembleDebug`、`compileReleaseKotlin`、`lintRelease` 通过，
  **lint 0 条 warning**。
- 真机（Redmi 22081212C / Android 15）：装机 0.17.82，无障碍绑定未被更新打断；
  首页、设置、跳过规则（开关已是 SwitchCompat，绿色滑块在右）、数据与维护、诊断页逐页截图核对，
  没有 `@string` 残留、没有错位或截断；统计从 6 次继续累加，无崩溃、无 `DaxiaojieIo` 告警。
- 统计写入这次**只加了观测**，第 24 条的根因仍未复现；下次出现时抓
  `stats-insert-fail` 或 `排队 Nms` 这两行就能定性。

### 后续（同日晚）

**1. 0.17.82 真机实跳**：冷启动 360 清理，`hot-open` → `match「跳过」180x84` 耗时 3ms →
点击 → 1.1 秒后 `verified (attempts=0)`。几何判据换调用方式后主路径没有退化。

**2. lint 进 CI 当闸门**：`app/build.gradle` 加 `warningsAsErrors = true`，
`.github/workflows/build.yml` 在出包前加 `lintRelease` 步骤（失败时把最后 60 行贴进
Step Summary）。这一版刚把 109 条清到 0，不设闸门过两个月就会长回来。
刻意保留的四条在 `lint { disable }` 里逐条写了理由，不用 baseline 整体压掉。

**3. 压测脚本 `tools/soak-stats.py`**：循环「切到设置 → 冷启动目标 App → 收日志」，
逐轮统计 `verified` / `stats-insert-fail` / `排队 >3s` / `执行 >5s` 四列。
写脚本时踩到两个坑：① Python 的 PATH 与 PowerShell 不是同一份，`adb` 要三步兜底
（显式参数 → PATH → `%LOCALAPPDATA%\Android\Sdk`）；② `subprocess` 用 `text=True`
会在 logcat 的 0xa0 字节上抛 `UnicodeDecodeError`，整轮日志被吞成 0 条，必须自己
`decode("utf-8", "replace")`。

**顺带观察（不是本版引入）**：360 清理今天多次在广告关闭时崩进自己的
`crashhandler.UploadActivity`，就是 design.md 第 22 条那个百度 SDK `cancelVibrate`
缺 `VIBRATE` 权限的老问题；同一批里「运满满」素材的「跳过」也出现过扫 16 次
`hits=0`（无障碍树读不到，与第 21、30 条同源）。两件都不影响结论，但压测时会被误当成
「引擎失效」，写在这里免得下次重新查一遍。

## 0.17.81 - 2026-11-08 · 核验包名判定抽成纯函数 + 15 条单测（已发布，versionCode 153）

### 为什么

design.md §8 第 3 条列着三块没有测试的判定：`NodeScanner` 的面积/位置、`CornerSkipFinder`
的几何闸、核验的包名判定。核验这段最该先补——它判错的方向不对称：

- 把真跳过判成「点进广告」：这个 App 被拉黑十分钟，下一次开屏直接不动作；
- 把点进广告判成跳过：统计虚高、落地页不进黑名单（0.17.33「我的」页那次误点就是这么进的榜单）。

这段逻辑原来整段内联在 `verifySkipOnce()` 里（服务类约 2500 行），要覆盖只能上真机、
还得靠广告整好在 800ms 核验时刻换页面才能撞到。

### 改了什么

- 新增 `core/VerifyJudge.kt`：
  - `classify(skipPkg, foregroundPkg, gateways)` → `SAME_APP / GATEWAY / OFF_APP`；
  - `statsPackage(skipPkg, foregroundPkg, outcome)` → 统计记到哪个包名下。
  判据与原内联代码逐条对应，容器放行、前台读不到、跨包三种情形语义不变。
- `verifySkipOnce()` 改为调用这两个函数，删掉内联的 `gatewaySucceeded` 变量。
- 一处加固：前台包名读成空串 / 全空白时按「读不到」处理。原逻辑会落到 `OFF_APP`，
  把真跳过记成误点并静默十分钟；`packageName?.toString()` 返回空串的机型没有实测
  样本，这里按保守方向处理。

### 验证

- `testDebugUnitTest`：**62 条全过**（新增 `VerifyJudgeTest` 15 条：同包、读不到、空串、
  跳商店、跳浏览器、空门禁集合、包名精确匹配、容器回宿主、容器未换包、容器读不到、
  以及 `statsPackage` 的四种记账口径与一条完整链路）。
- `compileReleaseKotlin` 通过。
- 真机未重跑：本次是等价抽取 + 一处保守加固，没有出新包。

### 注意

本次是等价抽取 + 一处保守加固，正常路径的跳过行为不变。0.17.81 与 0.17.80 的差异只在
代码组织和核验判定的测试覆盖上，装机回归以「服务能挂上、开屏能跳、快照能抓」为准。

## 0.17.80 - 2026-11-07 · 快照预览可读性（已发布，versionCode 152）

### 为什么

用户反馈快照页「图片显示这样不能设计规则」。拿到两张图对比后定位到两件事：

1. 淘宝那一页节点有 111 个以上，`ScreenshotOverlayView.onDraw` 对**每一个节点**都画框
   （可点击绿框、其余半透明灰框），一百多个框叠在预览图上就是一层黑网格，页面内容全被盖住；
2. 整屏比例（1220×2712）的截图铺满宽度后高度是两三屏，节点列表被顶到最下面，
   要滚很久才够得到「生成跳过规则」。

另外确认了一件事：另一张图里淘宝红包弹窗的关闭 X 落在弹窗外侧、压着商品标题，
**是淘宝自己的布局**，不是截图截错。

### 改了什么

- `onDraw` 只画「可点击节点 + 当前选中节点」。不可点击的节点不再画框。
  点选逻辑完全不变：点在空白处仍会选中「包含该点且面积最小」的节点，
  用它生成结构路径规则的能力也还在，只是不再把一百多个框糊在图上。
- `onMeasure` 把预览高度上限压到屏幕高度的 55%，`onDraw` 按较短边等比缩放并居中；
  以前是直接铺满宽高，高度受限后会被压扁。
- 触摸与长按的坐标换算同步减去居中偏移（`drawLeft/drawTop`），否则缩小后会点偏。
- 删掉已无调用点的 `scaleToView()`。

### 验证

- `assembleRelease` 通过；`lintRelease` error 0 / warning 108；单测 47 条通过。
- **2026-11-08 真机验收**（Redmi 22081212C、Android 15、versionCode 152）

  抓一张小米无障碍设置页快照（22 节点、1220×2712）后进点选页逐项量：

  | 检查项 | 实测 |
  |---|---|
  | 预览限高 | 视图区 1349px，占可用高度 2453 的 55%，占整屏 2712 的 49.7% |
  | 只画可点节点 | 22 个节点画出 8 个绿框，落在返回箭头、三个选项卡、四个列表行上 |
  | 点选精度 | 在返回箭头位置点一下，选中 `#5 Button 说明「返回」位置 (62,142) 148×124`，与真实 bounds 一致 |
  | 内容可读 | 状态栏到底部导航完整显示、居中、无裁切，文字全部可辨认 |

  `drawScale / drawLeft / drawTop` 的换算正确，没有出现「缩小后点偏」。

### 同轮回归

- **通知栏抓取**：从通知栏触发（系统代发 PendingIntent，与 adb 广播不是同一条路径），
  `ContextCompat.registerReceiver` 正常收到：`capture nodes=31` → `snapshot saved ... 1220×2712`。
  「先收起通知栏再截屏」的判定也生效——抓到的是宿主 App，不是 SystemUI。
- **appcompat 1.6.1 → 1.8.0**：首页状态栏留白正常、标题与状态栏无重叠；应用窗口止于 2453px，
  内容没有钻到导航栏下；底部 Tab 纯色可辨。深色模式下应用整体仍是浅色——项目没有 `values-night`、
  颜色硬编码，属**未适配而非回退**，文字对比正常、无黑底黑字。
- **内置默认词开关**：真机上该开关处于关闭，导致引擎对所有文字型广告 `scan ... no-match`，
  表面现象与「引擎失效」完全一致。打开后 360 清理三轮：1 轮主窗口 `nodes=1` 读不到树、
  2 轮命中（首点 3702ms / 3363ms，均 `verified attempts=0`）。开关是热重建的
  （扫描器缓存键含开关状态），改完下一个事件即生效，不需要重启服务。

### 踩坑（本轮新增）

- **`force-stop` 会摘掉无障碍且不自动恢复**：改深色模式时图省事停了一次进程，`stopped=true`、
  `enabled_accessibility_services` 直接变 null，服务不再绑定。恢复靠
  `settings put secure enabled_accessibility_services <pkg>/<cls>` 再 `am start` 一次清 `stopped`。
  **做界面回归不要用 force-stop 换配置。**
- **这台机器 adb 注入触摸会被随机丢弃**（约三到五成）：日志只留
  `MIUIInput: Input event injection from package: null action ACTION_DOWN/UP`，成功失败都打；
  判据是后面有没有跟 `[MotionEvent] publisher ..., channel '<window> (server)'`。
  批量点击必须「点完回读状态」，本轮就因一次丢弃误判过「抓取按钮失效」。

## 0.17.79 - 2026-11-07 · 无设备静态检查后的五项处理（已发布）

0.17.78 之后又做了一轮静态检查（A 坐标残留、B 落盘隐私、C 依赖、D 死代码、E 数据完整性），
这一版处理检查出来的问题。

### A. 坐标规则死代码

- 删除 `RuleStore.pointRules()`：全项目没有调用点，留着只会让人以为引擎还在执行坐标规则。
- 删除 `SkipAppRule.hasDpPoint`：无任何使用。
- 保留 `dpX/dpY` 的序列化/反序列化与规则详情页的展示分支——旧备份要能读、旧规则要看得见删得掉。

### B. 备份导出的隐私提示

`Backup` 只打 `meta.json` + `tree.json`，不含截图；但 `tree.json` 存的是整页节点的
`text` / `desc`。用户在聊天、账单、验证码页面抓过快照时，这些文字会跟着 zip 走，
而原来 `exportBackup()` 直接打包、直接弹分享面板，一个字都没提示。

现在有快照时先弹确认框：「备份包含 N 份快照的页面文字（不含截图）……发给别人或
传到网盘前，请确认没有你不想外传的内容。」没有快照时不打扰。

### C. 依赖升级

| 依赖 | 之前 | 现在 |
|---|---|---|
| androidx.core:core-ktx | 1.12.0 | **1.18.0** |
| androidx.appcompat:appcompat | 1.6.1 | **1.8.0** |

core 1.19.1 要求 compileSdk 37，本项目是 36，退到 1.18.0。
appcompat 1.8.0 对主题与 edge-to-edge 有行为变化，本项目是手写 `Ui.edgeToEdge`，
**升级后必须真机看一遍界面**（无设备时只能保证编译、lint、单测通过）。

### D. 资源与死代码清理

- 删除 13 个未使用字符串 + `bg_tabbar.xml`（删坐标规则后的遗留）
- 删除 3 处 `SDK_INT >= O` 死判断（`CaptureBubble` 2 处、`KeepAlive` 1 处、通知渠道 1 处），
  顺手清掉 `CaptureBubble` 与 `KeepAlive` 里的 `Build` 导入
- `docs/design.md` 缺口标注从 0.17.62 更新到 0.17.78，补第 27、28 条
  （图片型开屏实测、备份含页面文字）

### E. 数据库迁移提醒

`StatsDb.onUpgrade` 原来只有一句「暂无迁移」。补上说明：以后加字段必须同时写
`ALTER TABLE` 并升 `DB_VERSION`，只升版本号会让老用户查询时报「列不存在」，
统计整块失效且界面无提示（0.17.62 那次排查过两回）。

### 验证

- `assembleRelease` 成功
- `lintRelease`：error 0，warning 126 → **108**
- `testDebugUnitTest`：47 条全过

### 踩坑

- 把 `mipmap-anydpi-v26` 改成 `mipmap-anydpi`（lint 的 ObsoleteSdkInt 建议）后，
  AAPT 直接报 `resource mipmap/ic_launcher not found`——自适应图标必须待在带 API 限定的
  目录里。已回退，这条建议不适用。
- 依赖升级第一次选 core 1.19.1，被 `checkReleaseAarMetadata` 拦下：它要求 compileSdk 37。

## 0.17.78 - 2026-11-06 · 代码检查后修三项（已发布）

无测试机，只做静态检查：`gradlew lintRelease` 报了 8 个 error、130 个 warning。
逐条核过之后，7 个 NewApi 属于 Lint 无法跨方法推断版本判断，1 个 WrongConstant 是常量来源问题。

### 改了什么

1. **`TakeScreenshotCallback` 加 `@RequiresApi(R)`**（`SkipAccessibilityService.kt`）
   内部类直接继承 API 30 的接口，minSdk 是 26。调用点都有 `SDK_INT >= R` 判断，
   运行时安全，但类本身没有标注会让 lint 把整片判成 NewApi error、`gradlew lint` 直接失败。
2. **广播注册改用 `ContextCompat.registerReceiver`**（同文件，`onServiceConnected`）
   原来直接调 `registerReceiver(receiver, filter, int flags)`。该方法 API 26 就有，
   flags 传 `ContextCompat.RECEIVER_EXPORTED`（值 2）在 Android 13 以下会被系统忽略，
   功能不受影响（老系统动态注册默认导出）；但 Lint 按 API 33 常量表校验，判成 WrongConstant。
   换成 ContextCompat 后版本差异由 androidx 处理。
3. **`onDraw` 预分配对象**（`GlassBarView`、`ScreenshotOverlayView`）
   每帧 new 两个 `IntArray(2)` 和一个 `RectF` 改成字段复用。剩一处 `Bitmap.createBitmap`
   是有尺寸缓存的（只在尺寸变化时创建），Lint 识别不了条件，保留。

### 验证（本机，无设备）

- `gradlew lintRelease`：**BUILD SUCCESSFUL，error 8 → 0**，warning 130 → 126
- `gradlew testDebugUnitTest`：47 条全过
  （BuiltinRuleLogic 14 / Diagnosis 15 / SplashAccounting 12 / RuleStoreMatch 6）
- 新增 `RuleStoreMatchTest` 6 条：页面匹配判错的后果是「用户规则静默不生效」，
  界面上开关还在、就是永远不跳。把无页面规则全局生效、有页面但页面未知时不生效、
  简写后缀匹配、`MainActivity` 命中 `SomeMainActivity` 的宽松行为都钉住。

### 未做

- 真机验证：三项改动都不涉及行为，但 `ContextCompat.registerReceiver` 换了注册路径，
  通知栏「抓取」按钮要等有设备时确认一次。
- 未使用的 14 个资源、32 处硬编码中文、5 处 ObsoleteSdkInt：纯清理项，没动。

## 2026-11-06 广告投放实测（0.17.77，ac250e7d，无代码改动）

6 个 App 各冷启动 3 轮，启动一律 `am start`，每轮抓 `DaxiaojieEngine` 日志。
脚本：`.temp\run-adtest.py`，原始日志：`.temp\adtest-20261106-203605\`。

| App | 本轮是否有开屏 | 结果 |
|---|---|---|
| 微博 | 有（肯德基，纯图片） | 3 轮 0 命中；扫描树只有 31 个节点，无「跳过」文本 |
| 360 清理 | 有（文字「跳过」） | 3 轮 2 次成功：一次 7ms 首点命中，一次 3248ms（按钮 3 秒后才出现，引擎持续扫 12 次等到） |
| 高德 | 无（直接进首页） | 扫 21 次无目标 |
| 淘宝 | 无（直接进首页，截图确认） | 无事件 |
| 京东 | 无 | 无事件 |
| 抖音 | 无 | 无事件 |

结论：

1. **文字型「跳过」可靠**：360 两轮都点中，且 `verified` 核验通过（`attempts=0`）。
2. **3.2 秒那次不是引擎慢**：`scan` 从头连扫 12 次，按钮出现当帧命中（31ms 匹配、3ms 点击），
   慢的是广告页本身。说明热窗口内的持续扫描是有效的，不依赖首帧。
3. **图片型开屏仍然无解**：微博这版肯德基广告的「跳过」是图片，无障碍树里 31 个节点没有该文本，
   与 design.md 第 8、14 条一致，属平台能力边界，不是可修缺陷。
4. 淘宝/京东/抖音/高德本轮没有真实投放，样本无效——不能据此判断「跳不过」。

## 0.17.77 - 2026-11-04 · 首页直达诊断

### 为什么

0.17.75 把诊断做成了一页人话，但要看到它得走 设置 → 数据与维护 → 查看诊断 三层。
刚遇到「明明有开屏没跳」的人，第一反应是打开 App 看一眼——入口在最深的角落等于没有。

### 改了什么

- 首页「广告排行榜」卡片底部从一行入口改成两个：「查看最近记录 ›」「为什么没跳过 ›」，
  点后者直接进 `DiagnosisActivity`。
- 服务连接/断开不再进诊断时间线（原来只过滤了「连接成功」）。
  原因是实测装包后服务重连会连打两三条「被系统断开」，把真正的跳过记录挤到下面，
  而概览里那行「无障碍服务：运行中/已断开」已经说清了当前状态。

### 验证（ac250e7d，0.17.77 本地包）

- 首页底部两个入口依次可见，点「为什么没跳过 ›」直接进诊断页，
  概览与时间线正常，不再出现「服务被系统断开」的条目。
- **入口位置随排行榜条目数变化**：3 个应用时 y≈1847，4 个应用时 y≈2128。
  测试必须先 `uiautomator dump` 取 bounds，不能写死坐标——写死会导致「怎么点都没反应」，
  一度误判成「冷启动后几秒内点不动」，实际是点在了排行榜的行上。

## 0.17.76 - 2026-11-04 · 修诊断页偶发空白（0.17.75 发布后当日补）

### 为什么

0.17.75 发出去后，用 Release 包复验：受控页冷启动触发 `verified`，紧接着打开诊断页，
页面却是「还没有可读的记录」。当场 `run-as` 看 `decision.log`，`verified` 那行明明在文件里。

原因是读取路径只挑一处来源：结论日志非空就用它，不再看别处。
结论日志由服务进程写，UI 进程打开诊断页的那一刻文件还没读到最新几行时，页面就是空的。
单看代码看不出来，只有「装完包立刻触发跳过、立刻打开诊断页」这个时序能撞上。

### 改了什么

- `DiagnosisActivity.collectLines()`：结论日志 + 滚动日志 + 内存记录三处合并，
  内存行补当天 `MM-dd` 后统一成落盘格式，`distinct()` 去掉三处重复，再按时间排序。
- `fromDisk` 提示改为「内存为空且合并结果非空」时才出现。

### 验证（ac250e7d，0.17.76 本地包）

- 装包 → 等 20 秒预热 → 受控页 `HideActivity` 冷启动 → 立刻打开诊断页：
  显示「最近一次跳过：SkipTest（07:06:50）」+ 两条记录（含 06:58:34 的历史），计数 2 次。
- 修复前同一时序为空白页。

### 踩坑

- 三来源合并会带来重复行：内存 `HH:mm:ss.SSS` 与落盘 `MM-dd HH:mm:ss.SSS` 不是同一个字符串，
  `distinct()` 去不掉。必须先补日期再比较。
- 合并后最多约 900 行，`explain` 里逐行查应用名，靠 `AppLabels` 的 30 条缓存兜住；
  不缓存列表的话这里会变成几百次 PackageManager 跨进程调用。

### 测试环境（与本 App 无关，但会误导排查）

- **`adb shell monkey` 会打开系统自动旋转**：方向锁定从开（0）变成关（1）。
  实测 monkey 启动 skipad 或 skiptest 都会改；而 `adb install -r` 连续 3 次、
  `uiautomator dump`、`am start` 均不改。以后启动 App 一律用
  `adb shell am start -n com.noteatoranges.skipad/.ui.MainActivity`，不要用 monkey。
  2026-11-04 这次「谁把方向锁定关了」查了一上午，元凶就是它。

## 0.17.75 - 2026-11-04 · 诊断可见化：把引擎痕迹翻成人话（已发布）

### 为什么

维护页的「引擎诊断」原来把 `verified` / `no-ad-evidence` / `reject=「跳过」在中央区域`
这类英文短码直接弹出来。写它的人一眼能懂，用的人只看到一屏代号——
「刚才那个 App 为什么没跳过」这个问题仍然没有答案。诊断的价值不在记录多全，
在于**用户能不能读懂**。

### 做了什么

- 新增 `core/Diagnosis.kt`：把痕迹行翻译成中文结论，带 `Tone`（成功/警告/提示）
  与 `Kind`（跳过结果 / 未动手原因 / 抓取 / 服务状态）。**只在读的时候翻译**，
  埋点一行没改，`logcat | grep verified` 仍然可用。
- 新增 `ui/DiagnosisActivity.kt`：「引擎诊断 → 查看诊断」进入。顶部概览
  （最近一次跳过、服务是否在线、顺利跳过/没跳成次数），下面是时间线（时间 + 一句话 +
  一句原因），右上角「原始日志」保留完整原文。
- 新增**结论日志** `files/engine/decision.log`：`EngineTrace.add()` 里按前缀识别
  `verified / giveup / landing / off-app / userfree-skip / demote-page-skip / miss /
  hot-close / hot-skip / capture* / snapshot saved / service-*`，额外追加一份，
  超 64KB 裁到最近 240 行。原因：滚动日志只有 3×300 行，一次冷启动的 scan
  就能写掉一百多行，上午跳过成功那条下午就没了。
- 时间线过滤：
  - 服务「连接成功」不进时间线（只在概览占一行），否则每次重连刷一屏；
  - 相邻同文案且时间差 ≤3 秒才折叠（同一次操作打出的多条）；
  - 同一 App **30 秒内已经出过跳过结果**，其后的 `miss` / `hot-close` 不再显示——
    否则「跳过成功」下面紧跟着「看了一圈没找到」，自相矛盾。
- 扫描拒绝理由翻成人话（`reasonOf`）：疑似教程 / 文本超长 / 中央区域 / 面积上限 /
  no-root 等 13 条。
- 维护页文案同步：「查看」→「查看诊断」；清空弹窗说明三份记录的区别，
  「只清内存」不会清掉诊断页看到的历史。

### 验证

- 单元测试 `DiagnosisTest` 15 条全过（各事件类型的标题/原因、噪声行、
  落盘时间戳、服务事件不计入跳过、30 秒抑制窗口）。
- 真机 ac250e7d：受控工程 `HideActivity` 冷启动 → `verified ... (attempts=0)`
  → 诊断页显示「SkipTest 跳过成功 / 点的是「跳过」，第一次点击就生效」；
  概览「最近一次跳过：SkipTest（06:34:17）」「顺利跳过 4 次 · 没跳成 0 次」。
- 跨重启保留：装包重装后，06:24 的微博跳过记录仍在（读的是 decision.log）。
- 「原始日志」仍是完整内存日志（`ev-nopkg` 一类过程行都在），不是筛过的那份。
- 清空后空态：概览卡隐藏，提示「让一个 App 冷启动一次再回来看」。

### 踩坑

- **`matchEntire` 必须整串匹配**：`USERFREE` / `CAPTURE_EMPTY` 两条正则没写到行尾，
  用 `matchEntire` 永远不命中（两者都改成了 `find`）。单测一次就暴露了。
- **时间戳长度判断**：内存 `HH:mm:ss.SSS` 是 12 字符、落盘是 18 字符，
  最早写成 `> 8` 直接 substring 越界，13 条用例全崩。
- `tally` 最初把所有 `Tone.OK` 算成「顺利跳过」，结果服务连接也被算进去，
  出现「顺利跳过 4 次」但列表全是「无障碍服务已连接」。加 `Kind` 后才分开。
- **本机跑不了 Gradle 测试**：用户名 `wang'chen` 含单引号，
  Gradle 生成的 `@...gradle-worker-classpath...txt` 参数文件路径被破坏，
  worker 报 `ClassNotFoundException: GradleWorkerMain`。把 JDK 与 Gradle 主目录
  挪到无引号路径（`H:\jdk21`、`H:\gradle-home`）后正常：
  `$env:GRADLE_USER_HOME='H:\gradle-home'; $env:JAVA_HOME='H:\jdk21'`。
  `tools\build-local.ps1` 本身不受影响（不 fork test worker）。

## 0.17.72–0.17.73 - 2026-11-04 · 删除坐标规则，聚焦快照识别（未发布）

### 为什么删

用户判断：**识别不出来的广告，点坐标本来就没意义——用户自己点关闭按钮更快，
而且坐标规则位置一变就点到别处**。整条「按屏幕坐标」的链路全部移除：

- 悬浮球长按菜单（「抓快照 / 点坐标」两项）整体删掉，长按 = 单击 = 抓取，
  少一层等待；`CaptureBubble.onLongClick` 与 `bubbleLongClicked` 一并移除。
- 快照详情页的「长按截图取点」删除（`askLongPressPoint`）。
- 纯图标节点的「按现在的位置记」「挨着某个字记」两个选项删除
  （`askFallback` / `askAnchor` / `useAnchor`）。
- 冷启动自动执行坐标规则的 `schedulePointTaps` 删除，
  `resolvePoint` / `findAnchorRect` / `POINT_RETRY_OFFSETS` / `POINT_MAX_WINDOW_AGE_MS` 一并清理。
- 旧坐标规则数据保留在库里但不再执行，规则列表显示「坐标规则（已停用），建议删除」。
- `SkipAppRule` 的 `dpX/dpY` 字段保留（兼容旧备份与旧规则反序列化），只是不再写新值。

### 顺带的三项优化

- **节点列表排序**：文案像「跳过/关闭/skip/close/×」的排最前，其次可点击，
  最后按面积从小到大。以前整页容器和关闭钮挤在一起，用户得自己找。
- **补全页面名**：抓快照时 `lastActivityClass` 为空就退到窗口根节点的类名，
  避免规则落成「整个 App 生效」。
- **无页面规则的误点防护**：`nodeRulesAsScannerRules` 对没绑定页面的规则打 `userfree:`
  前缀；`scanAndAct` 命中后先算广告证据，`userfree:` 且无任何广告迹象时**不点**，
  只记 `userfree-skip`。有页面绑定的规则行为不变。
  **0.17.74 调整**：只凭「无广告字样」拦截会误伤——大量真实开屏页只有「跳过」二字。
  改为同时要求「页面节点数 > 40」（`USERFREE_MAINSCREEN_NODES`）才拦，
  用节点规模区分开屏页与主界面。

### 验证（ac250e7d，0.17.73 本地包）

- 长按悬浮球 1200ms 直接抓取：`bubble-hide ok` → `capture nodes=3` → `snapshot saved`，
  不再弹菜单。
- 快照详情长按截图无任何反应（取点已删）。
- 节点列表首项是 `#2 TextView ⬆能点 文字「跳过」`，排序符合预期。
- 规则生成对话框只剩「文字里包含「跳过」」，无坐标相关选项。
- 新规则在冷启动时正常命中：`HIT「跳过」168x84 规则=userfree:6271f...`，
  `StuckActivity` 点了不消失 → `giveup`「目标仍在，已补刀2次不记账」，链路完整。
- 0.17.73 的「无广告迹象就拦」会把只有「跳过」二字的开屏页也拦掉，
  0.17.74 加上节点数条件后恢复正常；主界面拦截需要「主界面也有跳过字样」的真实场景，暂未构造。

## 0.17.67–0.17.71 - 2026-11-04 · 通知栏折叠状态直接抓取（仅本地验证，未发布）

### 目标

开屏只停 3–5 秒，下拉通知栏后还要展开 action 才点，根本来不及。要求：
**下拉就能看到「抓取」按钮，不用展开、不用长按。**

### 做法

系统不允许应用强制展开 action，唯一能控制收起状态外观的是**自定义视图**：

- 新增 `res/layout/notification_capture.xml`：一行文字 + 绿色「抓取」按钮，高度 48dp
  （Android 12+ 对折叠视图有高度限制）。
- `postWorkNotification` 改用 `RemoteViews`，分别设 `setCustomContentView` 与
  `setCustomBigContentView`；根布局 `notif_root` 和按钮 `notif_action` 都绑
  `PendingIntent`（MIUI 上子控件偶尔收不到点击）。
- 整条通知的 `contentIntent` 也指向抓取，少一步是一步。
- 渠道换到 `snapshot_v5`，`IMPORTANCE_DEFAULT`；旧渠道 v3（MIN）、v4（LOW）
  在 `createNotificationChannel` 时一并删除。

### 四个坑，按踩到的顺序

1. **`IMPORTANCE_MIN` 下通知整条被折叠，下拉连条目都看不到**，按钮自然也没有。
   MIN → LOW 也不行，LOW 会被归进「静默通知」分组。
2. **`setSilent(true)` 会给通知打上 `groupKey=silent`**，同样进静默分组。
   无声改用渠道 `sound=null`，不再调 `setSilent`。
3. **广播接收器注册成 `RECEIVER_NOT_EXPORTED` 时，通知按钮完全没反应**：
   按钮走 `PendingIntent`，由系统代发，发送方不是本应用 uid，直接被丢弃。
   改成 `ContextCompat.RECEIVER_EXPORTED` 后正常。
4. `groupKey` 改成自定义的 `daxiaojie_capture`，避免被系统按「静默」聚合。

### 验证（ac250e7d，0.17.71 本地包）

- 下拉通知栏，大小姐那条**收起状态**就显示「大小姐 运行中」+ 绿色「抓取」，
  右侧仍有系统的展开箭头，但不需要点它。
- 点「抓取」：`capture attempt=0 candidates=2` → `nodes=3` →
  `snapshot saved 1220x2712`，通知栏自动收起，前台回到目标 App。
- 用 `am broadcast -a com.noteatoranges.skipad.TAKE_SNAPSHOT -p com.noteatoranges.skipad`
  单独验证接收器本身可用，排除广播注册的问题。
  （**2026-12-10 起这条命令失效**：action 改成带随机后缀了，见「未发布」里的 M5；
  要单独验证接收器，改用通知栏的「抓取」按钮或抓取悬浮球。）

### 未发布

用户明确要求个人项目不要每次小改都提交/发版，这几版只出了本地包，仓库里
尚未提交（`0.17.67`–`0.17.71` 的改动都在工作区）。

## 0.17.66 - 2026-11-04 · 修悬浮球「幽灵窗口」

### 改了什么

`CaptureBubble.hide` 只有在 `removeViewImmediate` 真正成功后才把 `view` 置空。
以前失败也置空，窗口就变成既不可见、又没有任何引用能再移除的幽灵窗口，
之后每次都只打 `bubble-hide skipped view=null`，开关也关不掉，只能杀进程。

### 为什么会踩到

悬浮球全功能测试时，安装新包后出现一个 `NOT_VISIBLE` 的 skipad overlay：
`dumpsys input` 里窗口在、但点什么都没反应，切换开关只打 `view=null`。
`removeViewImmediate` 在部分时序下会抛异常，旧代码 catch 完照样把引用清空，
于是这个窗口永远留在 WindowManager 里。

### 悬浮球功能测试（ac250e7d，0.17.65 正式包）

| 功能 | 结果 |
|---|---|
| 默认关闭（`pm clear` 后） | 不显示圆钮 |
| 手动开启（需悬浮窗权限） | `bubble-show enter exists=false canDraw=true`，出现在右上角 |
| 拖动 + 位置持久化 | 拖到 `[208,1684]`，断开重写无障碍触发重连，位置不变 |
| 长按 1200ms | 窗口扩到 `[208,1684][496,1942]`，弹出「抓快照 / 点坐标」 |
| 单击抓取 | `bubble-hide ok` → `capture nodes=3` → `snapshot saved 1220x2712` |
| 菜单「抓快照」 | 同上，正常 |
| 菜单「点坐标」 | 先建一条坐标规则，再长按选它：`manual-point ... (90%,6%) ok=true` |

### 另一个发现

覆盖安装后 `SYSTEM_ALERT_WINDOW` 被系统重置成 `ignore`（`appops get` 确认），
表现是点开关直接跳系统设置页、开了也不显示。这不是程序问题，但升级后要重新允许一次；
App 已有的授权引导是对的，只是用户会以为开关坏了。

## 0.17.65 - 2026-11-04 · 悬浮球与通知都改为默认关闭

### 改了什么

- `CaptureBubble.isEnabled` 默认值定为 **false**：圆钮常驻会挡内容，由用户在
  「跳过规则与快照」里自己打开。**注意 0.17.64 里那次「默认 true」的编辑实际没有落盘**
  （提交 diff 只有日志改动），所以 0.17.64 的行为一直是默认关闭，这里补上正确实现。
- 常驻通知渠道换到 `snapshot_v3`，重要性 `IMPORTANCE_MIN`，`PRIORITY_MIN` +
  `setSilent` + `setShowWhen(false)`；同时删除旧渠道 `snapshot` 与 `snapshot_v2`。
  渠道重要性创建后不可改，只能换 id。
- 悬浮球位置持久化：拖动后把 `lp.x/lp.y` 存进 `capture_bubble` 偏好，
  重连时读回并 `clamp()` 到屏幕内。以前服务每次重连都弹回默认位置。

### 测试（ac250e7d，0.17.65 本地包）

- `pm clear` 模拟新用户：悬浮球不出现（`dumpsys input` 无 skipad overlay），
  符合默认关闭。
- 通知渠道 `snapshot_v3` 的 `mImportance=1`（MIN）。此时 `POST_NOTIFICATIONS`
  未授予（`pm clear` 重置），通知完全不显示——比 MIN 更不显眼，但保活优先级也最低。
- 授权悬浮窗后手动开启：`bubble-show enter exists=false canDraw=true`，圆钮出现在
  `[1040,1017][1220,1197]`。
- 拖动到 `[208,1684][388,1864]` → 断开再写回 `enabled_accessibility_services`
  触发服务重连 → 位置仍是 `[208,1684][388,1864]`，持久化生效。
- 长按 1200ms：窗口扩展到 `[208,1684][496,1942]`，截图可见「抓快照 / 点坐标」两项。
- 单击与菜单项「抓快照」都正常：`bubble-hide ok` → `capture nodes=20` →
  `snapshot saved 1220x2712`。

### 操作坑

- `input tap` 对重连后/拖动后的悬浮球不一定生效，`input touchscreen tap` 才行；
  长按要用 `input touchscreen swipe x y x y 1200`（原地），`input swipe` 与
  `input motionevent DOWN/UP` 都弹不出菜单。
- `pm clear` 会重置 `POST_NOTIFICATIONS` 与 `SYSTEM_ALERT_WINDOW`，测默认行为后
  要重新授权，否则点开关只会跳系统设置页。

## 0.17.64 - 2026-11-03 · 抓取入口改为悬浮球

### 改了什么

- `CaptureBubble.isEnabled` 默认改为 `true`：通知栏不再提供「抓取快照」，不开悬浮球就没有入口。
- `postWorkNotification` 去掉抓取 action 与广播 PendingIntent，整条通知只负责
  「运行中」和点进来；文案改为「正在跳过开屏广告 · 点此查看设置」。
- `Backup` 恢复时 `bubble` 缺字段按开处理（否则旧备份会把新默认值覆盖回关闭）。
- `BUBBLE_HIDE_DELAY_MS` 350 → 800，悬浮球恢复时间 1500 → 3000ms。
- `ScreenshotOverlayView.onTouchEvent`：竖向滑动超过 touchSlop 时把事件交还父 `ScrollView`。
- `CaptureBubble.show/hide` 增加日志（`bubble-show enter exists=` / `bubble-hide ok`）。

### 为什么要改

0.17.63 的抓取入口在通知栏，下拉通知栏对 3–5 秒的开屏太慢。悬浮球点一下就能抓，
且测试机实测抓取结果完整。

### 验证（ac250e7d，0.17.64 本地包）

- 悬浮球显示正常；点击坐标以 `dumpsys input` 的 `touchableRegion` 为准
  （`[1040,1017][1220,1197]`，圆心约 `1112,1089`；`mAttrs` 里的 900 是布局坐标，
  直接按它点会落空）。
- 抓取：`capture nodes=3 windows=1`（受控页）、`nodes=49`（微博主页），
  截图 `1220x2712` 全屏，与 uiautomator dump 的坐标系一致。
- **截图里没有悬浮球**：`bubble-hide ok` 之后才抓帧。此前在详情页看到的绿色圆钮
  是悬浮球浮在 App 界面上的叠加层，不是快照图片内容——关掉悬浮球再打开快照即可证实。
- 端到端：抓取 → 详情页滚动到节点列表 → 点选「跳过」→ 生成规则（自检「这一帧命中 1」）
  → 保存 → 规则列表出现「文字里包含「跳过」 / 动作：点一下」。

### 修掉的真实 bug：详情页滚不动

截图是整屏比例（1220×2712），`ScreenshotOverlayView` 高度约 2445px，
节点列表和「生成跳过规则」按钮全在它下方。原来 `onTouchEvent` 无条件 `return true`，
`ScrollView` 收不到任何滑动事件，用户永远滚不到列表——抓完快照却没法建规则。
现在竖向滑动超过阈值就 `requestDisallowInterceptTouchEvent(false)` 交还父容器，
点击仍然照旧选中节点。

### 待查

- 覆盖安装后无障碍服务被系统清空（`enabled_accessibility_services=null`），
  即使已授予 `WRITE_SECURE_SETTINGS` 也没有自动恢复，需要手动写回。
  `onUnbind` 里已有 `KeepAlive.checkAndRecover`，这次没生效，原因未确认。

  **2026-11-03 21:45 复测：连续覆盖安装 5 次，5/5 自动恢复**，
  耗时 1.4–6.7 秒（首次 6.7s，其余 1.4–1.5s），每次都伴随
  `enabled_accessibility_services` 保持有值。授予 `WRITE_SECURE_SETTINGS` 之后
  恢复是稳定的；21:09 那次失败只能按偶发处理，未再复现。若以后再次遇到，
  先确认权限仍在（`dumpsys package | grep WRITE_SECURE_SETTINGS`），
  再看 `connect.log` 里安装时刻有没有 `service-connected`。

## 验证 - 2026-11-03 · 遗留三件（无代码改动）

### 1. 受控工程编译问题解决，但回撤仍然覆盖不到

`H:\skiptest` 里没有 gradle wrapper、系统 PATH 里也没有 gradle。可用的在
`%USERPROFILE%\.gradle\wrapper\dists\gradle-9.8.2-bin\...\gradle-9.8.2\bin\gradle.bat`，
配上 `JAVA_HOME=G:\teleagent工作区\.temp\jdk\jdk-21.0.13+9` 能正常 `assembleDebug`。

新增 `DelayedStageSplashActivity`（第 1 段点完后延迟 N 毫秒再进第 2 段），用来给
「过渡页回撤」造时序。900ms 与 1500ms 两版都试过，**都不行**：

- 900ms 版：第二段在 496ms 就出现 `retry-check new=FrameLayout`，续窗先开，
  点击落在第一段残留按钮上，第一段的 `pending` 被覆盖；
- 1500ms 版：同样在 506ms 出现 `retry-check new=FrameLayout lastHit=SecondAdAltActivity`，
  说明 `lastActivityClass` 已经提前变成第二段，续窗照样提前开。

根因是 Activity 切换本身会产生 `FrameLayout` 的 `wcc-switch` 事件，引擎在 500ms 左右
就会开续窗。**受控工程构造不出「第一段先核验记账、第二段再触发回撤」的时序**，
这条只能靠真实 App（猎豹 `SplashAdActivity`、360 的百度 mobads）验证。

### 2. 统计写入：10 次连续跳过，10/10 对上

不读数的前提下连跑 10 次 `HideActivity`，累计 69 → 79，与 10 次 `verified` 完全一致。
中途没有任何 `stats-insert` 失败。design.md 第 24 条那个整段失效**无法复现**，
暂按「旧进程的一次性状态 / 测试期间 dump 重建服务」处理，不再投入。

### 3. 淘宝、抖音：仍然没有开屏广告

- 淘宝：`scan 23 次`、`nodes=155`、全程 `no-match`，6 秒后前台上是 `TBMainActivity`，
  也就是没有开屏，直接进主界面；
- 抖音：`scan 27 次`、`nodes=34`，8 秒后**仍停在 `splash.SplashActivity`**，
  树里没有「跳过」文本。节点只有 34 个，说明开屏大概率是图片/视频自绘，
  属于 0.17.62 停掉几何猜测之后覆盖不到的那一类。样本量仍不足以下结论。

## 验证 - 2026-11-03 · 受控工程全量回归 + 保活（无代码改动）

真实广告样本太薄（18 轮只碰到 6 次），把 `H:\skiptest` 里构造好的形态全部跑一遍，
再补上保活/掉线恢复。跑之前确认源码与设备上的 APK 一致（源码 11:22:08、APK 11:22:34）。

### 受控工程结果

| 用例 | 结果 | 判定 |
|---|---|---|
| HideActivity | HIT 1、记账 1 | 通过 |
| StuckActivity | HIT 2、补刀后 `giveup`、记账 0 | 通过 |
| DialogActivity | HIT 1、`win-hit` 1、记账 1 | 通过（多窗口那条路通） |
| LandingActivity | HIT 1、`landing` 1、记账 0 | 通过（识别成同包落地页，不记账） |
| WebViewActivity | HIT 1、记账 1 | 通过（H5 的「跳过」进了无障碍树） |
| TwoStageSplashActivity | HIT 2、记账 1，第 3 段未被点 | 通过 |
| AdTagSplashActivity | HIT 2、记账 1 | 与源码旧注释不符，见下 |
| PlainStageSplashActivity | HIT 2、记账 1、`demote` 0 | 与源码旧注释不符，见下 |
| ToMainActivity ×3 | 续窗 1/1/0，`plain-act learn` 0 | 覆盖不到，见下 |

**两段开屏只记 1 次是设计行为**：`pending` 是单例，第二段在 800ms 核验延迟内出现并点掉时，
第一段那条根本不会记账（0.17.60 已记录）。所以 AdTag / PlainStage 的「前一条被回撤」
在受控工程里永远走不到——两段间隔 <800ms，走的是覆盖而不是回撤。
**过渡页回撤与空窗页学习这两条，受控工程覆盖不到**，只能靠真实 App（360、微博、猎豹的日志）。
要让它们可测，得构造「第二段稳定晚于 800ms」的变体，但之前试过 1.2 秒延迟会先触发假续窗。

### 保活 / 掉线恢复

| 场景 | 结果 |
|---|---|
| `adb reboot` 后 | 无障碍自动恢复（系统按 `enabled_accessibility_services` 重新绑定），进程 7144，`KeepAliveJobService` 已调度 |
| 省电模式（`low_power=1`） | 进程保留、服务保持绑定，冷启动 HideActivity 正常 `HIT「跳过」168x84` + `verified` |
| `am kill` | 杀不掉——前台通知把 adj 抬住了（符合设计） |
| `am force-stop` | 无障碍被停且**不会自愈**，`enabled_accessibility_services` 变 `null`，必须手动写回 |

### 关键发现：`uiautomator dump` 会让服务重建

第一次跑 11 个用例时**全部零命中**，日志统一是 `wsc ... prev=com.miui.home fresh=false`。
单独验证：只执行一次 `uiautomator dump`，立刻出现 `service-unbind`；紧接着冷启动 App，
`prev=null fresh=false`，整轮零扫描。原因就是服务重建后重新计 20 秒预热期。

这条推翻了 0.17.62 回归里「猎豹 r1 漏跳是未知服务重连」的归因——那次是脚本每轮读统计
（`dump`）自己触发的。**以后批量验证里读数与启动必须隔开 20 秒以上**，否则测到的全是预热期。

## 0.17.63 - 2026-11-03 · 预热期放行系统广告容器

### 为什么改

0.17.62 回归里，猎豹 r1 出了容器广告但一次没跳。日志是
`wsc com.cleanmaster.mguard_cn prev=com.miui.home fresh=false`，全程零扫描。
`fresh=false` 只可能来自 `warmingUp`——服务在那轮之前重连过，`connectedAt` 被重置，
广告落在 20 秒 `SERVICE_WARMUP_MS` 之内。

预热期本身不能删：它防的是「服务刚连上、屏幕上停着一张正常页面，词表把正文里的‘跳过’
当成按钮点掉」（0.17.33 实测点过微博「我的」页）。但系统容器页面上只有开屏广告本身，
可点的只有 `view_skip_button_nearby_top_right` 这类具名控件，不存在正文误伤面。

### 改了什么

- 新增 `warmupExempt(pkg)`：只有 `SYSTEM_AD_GATEWAYS` 里的包（当前仅
  `com.miui.systemAdSolution`）在预热期放行，其余一律照旧。
- 三个判断点同步放行：WSC 分支的 `freshSwitch`、`wcc-switch` 兜底路径的 `!warmingUp`、
  `enterHotWindow` 的预热拦截。
- `EngineTrace.addConnect()`：服务连接事件单独写 `files/engine/connect.log`
  （保留 60 行）。常规落盘只有 3×300 行，`scan` 一秒几条，一次冷启动就把
  `service-connected` 顶掉了——这次排查就卡在这上面。`trimLocked`、`files()`、
  `exportText()` 都已排除该文件，避免它被当成序号 0 的老日志删掉。

### 验证（真机）

- 制造预热期的方式：`am force-stop` 大小姐 → 立刻重开无障碍 → 4 秒内冷启动。
  6 轮里 3 轮出现容器广告，**3/3 命中并 `verified`**，走的是 `wcc-switch` 兜底路径
  （容器事件里 `prev=null`，WSC 分支本来就不进），`hot-hit` 6–8ms。
- 反向验证：预热期内冷启动微博，日志只有 `wsc ... fresh=false`，没有 `hot-open`、
  没有 `HIT`，广告页（`com.sina.weibo.mobileads.view.b`）没被点——普通 App 仍被拦住。
- 预热期结束后再启动微博：`HIT「跳过」174x96`、`hot-hit 433ms`、`verified`，恢复正常。
- 未跑 CI 单测：本次改的都是服务内分支判断，没有可下沉的纯逻辑。

### 操作坑

- **`am force-stop com.noteatoranges.skipad` 之后 MIUI 不会自动恢复无障碍**，
  `enabled_accessibility_services` 会变成 `null`，必须手动 `settings put` 写回去。
  这次有一批微博测试就是这样空跑的（服务根本没起来，日志一片空白），
  所以脚本里必须每轮检查 `a11y_ok()`。

## 验证 - 2026-11-03 · 0.17.62 六款 App 回归（无代码改动）

0.17.61 动的是公共路径（`wcc-switch` 清状态），0.17.62 又停了右上角猜测。
微博、360、高德那批结论都是改之前测的，必须在新版本上重跑。18 轮冷启动
（六款 ×3），每轮额外读一次「累计已跳过」当统计写入的探针。

### 结果：6 次真广告全跳，0 误点

| App | 轮次 | 出广告 | 命中 | 记账 |
|---|---|---|---|---|
| 360 清理大师 | r2/r3 | 百度 mobads | 「跳过」120x120 | 1 / 1 |
| 微博 | r2/r3 | 开屏 | 「跳过」174x96 | 1 / 1 |
| 猎豹清理大师 | r3 | 小米容器 300x189 | 1 | 1 |
| 高德地图 | r2 | 开屏倒计时 | 「5」269x96（`splash-countdown-num`） | 1 |

- `gate-max` 0 次、`giveup` 0 次、`off-app` 0 次、落地页 0 次、`corner-hit` 0 次；
- 统计 40→46，与 6 次 `verified` 一一对应，**design.md 第 24 条的写入失效没有复现**；
- 淘宝、抖音各 3 轮全无广告，样本仍不足，不能据此说这两款没问题。

### 1 次真实漏跳：服务重连落在预热期

猎豹 r1 出了容器广告，日志是 `wsc com.cleanmaster.mguard_cn prev=com.miui.home
fresh=false`，全程零扫描。`fresh=false` 只可能来自 `warmingUp`——
服务在这轮之前重连过，`connectedAt` 被重置，20 秒 `SERVICE_WARMUP_MS` 之内
不认任何「切 App」。诱因没查到：r1 的 `logcat -c` 把 `service-connected` 那行清掉了。

这属于保护期带来的必然代价，不是判定错误。**改进方向（未实施）**：预热期目前一刀切，
而系统容器广告走的是具名 viewId（`view_skip_button_nearby_top_right`），
误点风险远低于词表扫描；可以考虑让「容器 + 具名 viewId」在预热期也放行。
改之前必须先在 `H:\skiptest` 上验证，不能直接发版。

> 2026-11-03 补记：这次的诱因后来查清了——是本脚本每轮读统计时的 `uiautomator dump`
> 解绑并重建了无障碍服务，见文末「受控工程全量回归」一条。0.17.63 的容器放行仍然有效
> （重启、系统重绑、覆盖安装都会重连），但**它不是这次漏跳的原因**。

## 验证 - 2026-11-03 · 猎豹容器广告（0.17.62，无代码改动）

0.17.61 改的是「`wcc-switch` 兜底路径也要清规则计数」，当时只验证到「装完不报错」，
真机一次广告都没等到。这次等到投放，补上验证。

### 结论：修复有效

连续 8 次容器广告（`com.miui.systemAdSolution`，跳转按钮 300x189）：

- 8 次全部首点即中，`hot-hit` 121ms 内，随后 `verified (attempts=1)`；
- **`gate-max` 一次都没出现**（0.17.60 时第二轮起每轮 12 行 `2/2`，一次点不下去）；
- `giveup` 0 次、`action-fail` 0 次；
- 第二轮起重复命中走的是 `match-dup` 与 `gate-cd 1200ms`，属于规则内冷却，不是次数上限。

日志：`.temp/hunt-container/container-1-1439.log`、`container-2-1441.log`、
`verify-r1..r6.log`（后六轮）。

### 顺带发现

- 清掉猎豹数据后，它除了系统容器还多了一条**自有开屏** `SplashAdActivity`，
  按钮是文字「跳过」（`id/aoc`），也被正常点掉。这条路径的 `hasAdEvidence` 为 false
  （无 SDK 前缀、无「广告」字样、无倒计时），只影响「过渡页回撤」是否可撤，不影响记账。
- **统计写入曾整段失效**：12:26–14:52 之间 10 次 `verified` 没有进 `skipad.db`
  （「最近记录」最新一条停在 12:05，累计次数一直是 37）。14:53 进程重启后恢复，
  之后每跳一次必 +1（实测 39→40、40→41）。原因未定位，`DaxiaojieIo` 无失败日志，
  怀疑是旧进程的 IO 单线程被某个任务卡住、队列积压；**列为待查**，
  复现方式：持续运行进程、连续触发跳过、每轮读「累计已跳过」。见 design.md 第 24 条。

### 操作坑（这次踩到的）

- **`am force-stop com.noteatoranges.skipad` 会连带停用无障碍服务**，MIUI 不会自动恢复。
  重开要 `settings put secure enabled_accessibility_services` + `accessibility_enabled 1`。
- 服务重连后 **20 秒预热期**（`SERVICE_WARMUP_MS`）内不认任何「切 App」，
  日志是 `wsc ... fresh=false` 且不扫描。这期间冷启动出来的广告**一定不会跳**，
  不是判定失败。实测 14:53:45 的容器广告就是这样漏掉的。
- `pm clear` 猎豹后先弹隐私协议页，`input touchscreen tap` 和原地 `swipe` 都点不动
  「同意」，要先 `input keyevent 61` 把焦点移到按钮、再 `keyevent 66`（回车）才生效。

## 验证 - 2026-11-03 · 备份恢复实测（无代码改动）

0.17.59 把备份标识从 `SkipAd` 改成 `daxiaojie`，同时加了 `LEGACY_APP_NAMES` 兼容。
这套兼容此前只存在于代码里，没在真机跑过。这次补上端到端验证。

### 结论：正常

- **导出**：`大小姐-backup-<时间戳>.zip` 落在 `Android/data/com.noteatoranges.skipad/files/backup/`，
  内容为 manifest.json + rules.json + keywords.json + engine.json + 快照节点树。
- **旧标识兼容**：造了一份 manifest 里 `app` 写 `SkipAd`、带一条规则和两份引擎开关的包，
  恢复提示「已恢复：规则 1 条、关键字 0 条、快照 0 份、设置 2 项」、「这份备份来自 0.17.58」，
  进规则页能看到那条规则。**改名没有让旧备份失效。**
- **新标识**：同样的包改成 `app` 写 `daxiaojie`，恢复结果为规则 0 条，规则页回到
  「还没有自建规则」——`RuleStore.importFrom` 是覆盖式写入，空数组会清空旧规则。
- **后悔药**：每次恢复前自动导出一份当前数据，文件名带时间戳，实测生成。
- **备份不含统计**：统计在 `StatsDb`，不在 zip 里。恢复不会改动「已跳过 N 次」。

验证用的测试规则与测试 zip 已全部删除，设备上规则页回到空状态。

### 操作坑（换电脑做同类验证时会重新踩）

- `input tap` 在这台设备上对部分 View 无效（点 tab、点按钮都没反应）。
  能用的是 `input touchscreen tap x y`，以及 `input swipe x y x y 120`（原地短按）。
- 系统对话框（AlertDialog）用坐标点最稳，但按钮位置要先 dump 确认；
  键盘 TAB（`input keyevent 61`）能在页面间移动焦点，dump 里看 `focused="true"` 确认，
  但对话框内的按钮用 ENTER 不触发，仍要坐标点。
- **`adb push` 到 `Android/data/<包名>/files/backup/` 会把文件名截断**：
  `clean.zip` 变成 `clea`、`legacy-SkipAd.zip` 变成 `legacy-SkipA`。
  推完必须 `mv` 改回带扩展名的全名，否则 App 的 `latestBackup` 会选错或读不到。
- 备份文件名带中文（`大小姐-backup-...`），跨设备传输时也可能遇到命名问题；
  目前不影响本机使用，暂不改。

## 0.17.62 - 2026-11-03 · 停用右上角几何猜测

### 为什么停

不是一次误点，是全量账：24 次真实冷启动（0.17.60 三轮 + 0.17.61 一轮 + 容器取证六轮），
它只触发过 2 次，都是高德地图右上角的「图层入口」（`1072,288-1204,408`，真实功能按钮），
**成功跳过真广告 0 次**。

更早的记录也一致：微博「我的」页编辑按钮、通知直连落进功能页、桌面网格小图标——
每次都是出事之后补一道闸（2.5 秒时间闸、可滚动整页放弃、不补刀）。

它的定位本来是「广告有跳过按钮、但既没文字也没 skip 类 id」的唯一出路。
这类开屏在 24 次样本里一次都没出现。零收益、持续误点，按「宁可少跳不可乱点」不该默认开。

### 改了什么

- `scanAndAct` 里那段主动调用整段注释掉，`CornerSkipFinder` 与 `CORNER_RULE` 都保留，
  恢复只需取消注释（但要先拿到「几何命中且确实跳掉了广告」的真机证据）。
- 辅助功能说明文案删掉「必要时按右上角位置猜一次」——那句话现在已经不成立，
  留着等于给用户一个错误的安全预期。

### 影响面

- 收益：高德这类「冷启动直接进主界面」的场景不再被点。
- 代价：真遇到「无文字、无 id、只能靠位置猜」的开屏会漏跳。24 次样本里暂无此形态。
- 核验路径里 corner 那段（`p.ruleId == CORNER_RULE.id`）不会被走到，代码保留。

### 验证

同条件重跑高德冷启动 3 次，日志里不应再出现 `corner-hit` 或 `hot-hit 规则=corner-skip`。

## 0.17.61 - 2026-11-03 · 兜底路径也必须清规则计数（小米广告容器漏跳）

### 怎么发现的

0.17.60 跑批 18 次冷启动，猎豹清理大师三轮都有广告，只跳掉一轮。日志里是：

```
hot-open com.miui.systemAdSolution
match ... HIT「com.miui.systemadsol」300x189 规则=ad-skip-viewid(viewId)
gate-max com.miui.systemAdSolution|ad-skip-viewid 2/2
（同样一行重复 12 次）
```

第一眼像「按钮点不动」。翻第一轮的时间线才发现不是：0.17.60 第一轮猎豹是**成功跳掉**的，
那次把 `ad-skip-viewid` 的 `maxCount=2` 用满了；之后每一轮容器广告一来，`count` 还停在 2，
`gate` 在点击**之前**就把动作拦下了——是根本没点，不是点了没用。

### 根因

`ruleState` 的计数只在 `onAppSwitched` 里清零，而 `onAppSwitched` 只挂在 WSC 的
`freshSwitch` 分支上。小米广告容器走的是 `wcc-switch` 兜底路径，那条路 0.17.58 只补了
`resetRetryState`（续窗三件套），**漏了规则计数**。

同一个坑 0.17.58 已经踩过一次（续窗状态），当时的结论写在 design.md 第 23 条：
「两个入口都要清」。这次漏的是另一类状态，说明逐个补是不行的。

### 改法

`wcc-switch` 分支不再单独调 `resetRetryState`，改成调 `onAppSwitched(ep)`——
它内部就是「清矩形桶 + 清续窗 + 清规则计数」这一整套。以后往「新的一轮」里加状态，
只改 `onAppSwitched` 一处，两个入口自动同步。

### 影响面

只影响「同一个包再次进入新一轮」时的计数重置。`wcc-switch` 有 1 分钟节流，
同一 App 不会因此反复清零；实际效果是容器广告第一次之后，第二次仍然有两次点击额度。

### 验证

- 回归：360 清理大师、微博各 1 轮冷启动，跳过与记账都正常，无误点。
- 猎豹容器广告：修复后连跑 6 次，广告一次都没填充（跑批消耗触发了频控），
  **这条修复的真实效果还没在设备上看到**，等广告恢复后看 `gate-max` 是否消失。

### 顺带记下：高德误点已稳定复现（未修）

同一轮跑批里，高德地图冷启动两次被右上角启发式点中「图层入口」
（`bounds=(1072,288,1204,408)`，高德地图的真实功能按钮），补刀判据把它拦下没有记账，
但点击已经发出去了。已补进 design.md 第 1 条，单独评估，不在本版处理。

## 工程 - 2026-11-03 · 本地出包脚本 + CI 只在 tag 构建（不动版本号）

这一条不含任何应用行为改动，0.17.60 仍然是当前发布版本。

### 起因

实测两个数字：本地改完代码增量构建 **15 秒**，CI 从 push 到 Release 上线端到端约 **4 分钟**。
更要紧的是 `push branches: [main]` 和 `push tags: [v*]` 都会触发构建——每次发版跑两遍，
main 那遍只上传 artifact、从来不下载，等于白等一倍时间。

### 改了什么

- `.github/workflows/build.yml`：去掉 `branches: [main]`，只在打 tag 时构建；
  `workflow_dispatch` 保留，需要单独验证 CI 时手动触发。
- 新增 `tools/build-local.ps1`：从 `H:\SkipAd-signing` 取 keystore 与密码，
  构建 `assembleRelease`，产物按 `daxiaojie-v<版本>-local.apk` 落到 `.temp\local-build`。

### 为什么本地包不能当发布包

签名相同（同一 keystore，能互相覆盖安装），但本地绕过了 CI 的两道闸：
`testDebugUnitTest` 和 apksigner/aapt2 校验（验签、查 debuggable）。
本地 JDK 在含中文的路径下，Gradle 起测试 worker 会 classpath 断裂，单测只能在 CI 跑。
所以分工是：本地负责快（改代码、装机看日志），CI 负责对（单测、验签、发布）。

### 踩坑

`gradlew.bat` 按**当前工作目录**找 `settings.gradle`。脚本第一次从 `G:\teleagent工作区`
直接调用，报 `Directory 'G:\teleagent工作区' does not contain a Gradle build`。
现在构建前 `Push-Location $repo`，无论从哪里调用脚本都能跑。

keystore 临时复制到仓库根（`build.gradle` 固定读 `rootDir/ci-keystore.jks`），
`finally` 里无论成败都删除；跑完实测 `ci-keystore.jks` 与其 `.bak` 都不存在。

### 实测

脚本一次跑通：14.6 秒出包，产物 2,835,874 字节——与 CI 发布包**字节数完全相同**，
说明两边 build-tools 一致，本地验证结论可以直接迁移到发布包上。

## 0.17.60 - 2026-11-03 · 过渡页不计数 + 空窗页不再续窗

两条都是 design.md「已知缺口」里的遗留项，共同点是**表面改法都会引入新问题**，
所以都改了判据本身，没有动点击行为。

### 第 18 条：启动页自带的「跳过」被记成跳过广告

清理大师冷启动时，`splash-common-text` 会先点掉启动页自己的「跳过」（126x64），
86ms 后真正的 `SplashAdActivity` 才出现、又被点掉一次。前一次不是广告，
统计里却算了一次「已跳过广告」。

**改法**：命中那一刻采集「广告迹象」（SDK 资源名前缀 / 「广告」「推广」「Sponsored」
字样 / 1–3 位纯数字倒计时），随 PendingSkip 传到核验阶段。若同一 App **两秒内**
又 verified 一次，且前一次是「无广告迹象」的弱证据，就把前一条从统计里删掉，
另记一条 `StatsStore` 事件（`过渡页跳过：包名`）。

**为什么不用 Activity 名判**：很多 App 的窗口事件不带类名（受控 App 的 `hot-open`
里 `act=` 就是空），这条判据对它们直接失效。

**为什么方向是「宁可多记」**：只有「明确没有任何广告迹象」才允许撤；有一点迹象就留下。
判错时是少撤一次（多记），不是把真广告算掉。

**代价**：需要一次额外的树遍历（上限 400 节点）。命中本来就少，可忽略。
`StatsDb.insert` 改成返回行 id，新增 `deleteById`，只服务这一处回撤。

### 第 21 条：续窗落在主界面上白扫四秒

0.17.58 日志里的 `retry-window MainActivity@831ms`：点完直接进主界面，续上的
四秒窗口一直在主界面空扫。

**没做的改法**：缩短续窗窗口、或第一次扫不到就收窗。实测第二段广告在点击后
**493–1400ms** 才出现（design.md 第 19 条还记过「4 秒窗口只剩 65ms」的情形），
任何早退都会把真广告一起漏掉——白扫四秒无风险，漏跳一段是能力回退。

**改法**：事后学习。某个 Activity 连续 **两次**作为续窗落点、整轮零命中，才记进
`plainActs`，下次不再为它开窗（`retry-skip-plain`）；该页面命中一次就立刻作废记录。
状态只在内存里，服务重启清空。

### 踩坑

**一、`hotHitCount++` 必须赶在 `exitHotWindow()` 之前。** 第一版写在 PendingSkip 构造前，
而 `exitHotWindow` 在记录点击凭据时就调用了——续窗轮点中后计数仍是 0，会被学成
「空窗页」，等于自己把续窗能力关掉。编译和单测都发现不了这种顺序错误。

**二、受控工程推翻了一个前提：第二段点击会覆盖第一段的 pending。** 引擎同一时刻只有一个
pending，第二段在 800ms 核验延迟内出现并被点掉时，第一段根本不记账。也就是说 0.17.53
加了续窗之后，「启动页记一次 + 广告页再记一次」在大多数情况下已经不会发生——
第 18 条缺口大半是被续窗顺带修掉的。

回撤逻辑只在**窄场景**生效：第二段比 800ms 核验更晚出现（实测 360 的两段间隔
493–1400ms，确实会跨过这条线）。保留它是兜底，不是主修。

**三、类名不可用时空窗学习会退化成 `FrameLayout`。** 受控工程第一轮日志是
`plain-act count act=FrameLayout hits=1`——部分 App 的窗口事件只给控件类名，
拿它当键等于把该 App 所有页面共用一个「空窗」标记，误学一次续窗能力全废。
`PlainActTracker.learn` 现在直接拒收不可用的类名（`android.*` / `java.*` / 不含点）。

**四、受控场景的坑要记下来**：两段按钮放在同一位置会被 `match-dup` 挡掉（按矩形桶判重），
第二段只能靠补刀完成、不产生第二条 verified；而给第一段加 1.2 秒延迟又会在等待期间
触发一次**假续窗**，把唯一的续窗名额用掉。两个坑都会让「两段各记一次」永远测不到。

### 验证

两块判定都抽成了纯逻辑（`core/SplashAccounting.kt`：`TransitionDemoter` / `PlainActTracker`），
`SplashAccountingTest` 用 15 个用例钉死边界——时间窗内/外、强证据不撤、时钟回拨不撤、
一次不学两次才学、命中即忘、不可用类名拒收、不同包隔离。跑在 CI 的 `testDebugUnitTest`。

抽出来的理由很直接：这两条判据都是时间序问题，真机上要广告正好在同一秒里演两段才撞得到，
受控 App 的窗口事件时序又会让结论飘。放 JVM 上才是能重复的验证。

受控工程（`H:\skiptest`）负责证明接线：`no-ad-evidence` / `ad-evidence` 按页面内容区分，
`plain-act count act=MainOnlyActivity hits=1` 只在续窗落点是真 Activity 时出现，
`act=FrameLayout` 一律不记。新增变体：`AdTagSplashActivity`（带「广告」角标）、
`PlainStageSplashActivity`（无角标）、`ToMainActivity` → `MainOnlyActivity`（点完进空主界面）。

## 0.17.59 - 2026-11-03 · 名称全面统一为「大小姐 / daxiaojie」

SkipAd 是几年前的项目，现在重新启用。0.17.50 只改了显示名，当时特意保留了一批
「用户看不到的内部标识」。这次按「所有相关的一律改」重做一遍。

### 改了什么

| 位置 | 原来 | 现在 |
|---|---|---|
| `settings.gradle` | `rootProject.name = "SkipAd"` | `"daxiaojie"` |
| `themes.xml` / `AndroidManifest.xml` | `Theme.SkipAd` | `Theme.Daxiaojie` |
| 引擎日志 TAG | `SkipAdEngine` | `DaxiaojieEngine` |
| IO 线程日志 TAG | `SkipAdIo` | `DaxiaojieIo` |
| `Backup.APP_NAME` | `"SkipAd"` | `"daxiaojie"` |
| 备份恢复失败提示 | 「不是可识别的 SkipAd 备份」 | 「不是可识别的「大小姐」备份」 |
| 代码注释里的自指 | 「SkipAd 图标」「SkipAd 的界面」 | 「大小姐图标」「大小姐的界面」 |
| 文档标题 | `# SkipAd 设计文档` | `# 大小姐 设计文档` |
| APK 文件名 | `SkipAd-vX-N.apk` | `daxiaojie-vX-N.apk` |
| Actions 产物名 | `SkipAd-apk-N` | `daxiaojie-apk-N` |
| Release 标题 | `SkipAd vX` | `大小姐 vX` |

### 老备份仍然能恢复

`Backup.APP_NAME` 从 `"SkipAd"` 改成 `"daxiaojie"`，但读取时加了
`LEGACY_APP_NAMES = setOf("SkipAd")`：manifest 里写旧标识的 zip 照样通过校验。
**新导出写新标识，旧导出仍可读**——这是改这个字段唯一稳妥的做法，直接改会把
改名之前导出的备份全部作废。

### 特意没改的（这次是硬约束，不是偷懒）

- **`applicationId` 仍是 `com.noteatoranges.skipad`**。改包名等于换一个应用：
  已装版本无法覆盖升级、两个图标并排、无障碍要重新授权、规则/统计/快照全部留在旧应用里。
  显示名改了不影响任何已有数据。
- **类名与包路径**（`SkipAccessibilityService`、`com.noteatoranges.skipad.*`）：
  改它们要同步 Manifest、几十处 import 和资源引用，收益为零、风险不小。
- **`CHANGELOG.md` 里的历史记录**：那是当时的真实状态，改了会让历史失真。
  本文件从这一版起，新条目一律用新名称。

### 排查影响

日志 TAG 变了，**所有 `adb logcat -s SkipAdEngine` 的用法都要改成 `-s DaxiaojieEngine`**，
包括排查脚本与文档里写死的命令。本仓库内已同步；仓库外的临时脚本如果还有旧的，会抓不到日志。

## 0.17.58 - 2026-11-03 · 连跑 10 次 360：统计口径错了，但抓到一个真 bug

### 先说统计口径

第一次连跑 5 次，按「HIT 出现几次」判定，得出「3 次两段都跳、2 次只跳第一段，成功率 60%」。
**这个判定是错的。** `HIT=2` 只能说明「这一轮出现了第二段广告并且两段都跳了」，
`HIT=1` 既可能是「只有一段广告」，也可能是「第二段漏跳」。

改成看 `SplashRecommendActivity` 到底出没出现，重跑 5 次并保存完整日志：

| 批次 | 第二段出现 | 结果 |
|---|---|---|
| 第 1 批 5 次 | 3 次出现 | 出现的都跳了；另外 2 次只有一段，也跳了 |
| 第 2 批 5 次 | 0 次出现 | 全部只有一段，全部跳掉 |

**所以两天加起来 10 次冷启动，没有一次漏跳。** 360 的广告投放本身在变（有时一段有时两段），
拿 HIT 次数当成功率会得到假数据。

### 抓到的真 bug：续窗状态跨轮残留

```
run2: retry-check new=FrameLayout   lastHit= age=-1 retried=true
      retry-check new=SplashActivity lastHit= age=-1 retried=true
```

`retried=true` 但 `lastHit` 是空的——这是**上一轮的状态**。

`onAppSwitched`（清续窗凭据）只在 WSC 的 `freshSwitch` 分支调用，而 360 冷启动走的是
`handleEvent` 里的 **`wcc-switch` 兜底路径**，不经过那里。于是上一轮的 `retried=true`
一路残留到下一轮：**只要那一轮出现第二段广告，就永远不会续窗**。

**改**：抽出 `resetRetryState(pkg)`，`onAppSwitched` 与 `wcc-switch` 两处都调。
这是 0.17.53 引入续窗时就该一起处理的——当时只想到「真切换」是新一轮，
漏了「内容变化兜底」也算。

### 顺带观察（未改）

续窗有时会落在 `MainActivity` 上（`retry-window MainActivity@1113ms`），
等于白开一次窗扫主界面四秒。没有误点风险（主界面没有「跳过」字样时全是 no-match），
但浪费一次预算。要不要按 Activity 名排除主界面，得先看更多形态——名字匹配太脆弱，
360 的主界面叫 `MainActivity`，别的 App 未必。

## 0.17.57 - 2026-11-03 · 真实 360 点击成功了，但续窗没触发（加诊断）

终于撞上一次有广告的 360 开屏。这一轮信息量很大：

### 广告形态（截图确认）

百度 mobads 的短剧推广，「跳过」在**左下角**，灰色圆形按钮、**没有倒计时数字**。
而且它不在主窗口里——主窗口 `nodes=1` 一直是空的，是 **0.17.37 的多窗口扫描**
在另一个窗口里找到的：

```
16.330  win-scan com.qihoo.cleandroid_cn #732
16.787  win-hit  com.qihoo.cleandroid_cn #732
16.788  match ... HIT「跳过」120x120 规则=splash-common-text
16.846  hot-hit ... 3113ms
17.673  verified
```

### 360 自己会崩（不是我们的问题）

用户手动点跳过时 360 崩了，日志：

```
Process: com.qihoo.cleandroid_cn
java.lang.SecurityException: cancelVibrate: ... has android.permission.VIBRATE
  at com.baidu.mobads.sdk.api.SplashAd.destroy
  at adsdk.rj$a$a.onAdDismissed
```

广告关闭后百度 SDK 调 `cancelVibration`，360 没申请 `VIBRATE` 权限 → 自己崩。
这是 360 集成百度 SDK 的缺陷。**我们自动点的那次没有崩**（360 进程存活）。

### 问题：续窗没触发

第二段按预期出现了：

```
17.350  wsc com.qihoo.cleandroid_cn prev=同包 fresh=false cls=...SplashRecommendActivity
```

距离点击（16.846）只有 **504ms**，`newAct` 与点击时的 `SplashActivity` 不同，
`lastHitAt` 也确实在 `performHit` 里写过（`hot-hit` 那行能证明执行到了 1144 行）。
三个条件看起来全部满足，**但 `retry-window` 没有出现，`hot-open` 也没有**。

代码位置、写入时机、判据条件都逐行核对过，找不到差异。所以先加诊断，
不猜、不盲改：在 `maybeReopenAfterHit` 开头打一行 `retry-check`，
把 `newAct` / `lastHit` / `age` / `retried` 四个值全打出来。
只在该包确实点过时才打（`lastHitAt` 存在或已续过），不会刷屏。

**装上 0.17.57 后立刻验证通过，真实 360 两段开屏全部跳掉：**

```
44.877  HIT「跳过」120x120            ← 第 1 段（多窗口里找到的）
44.927  hot-hit
45.405  wsc ... SplashRecommendActivity
45.406  retry-check new=SplashRecommendActivity lastHit=SplashActivity age=884 retried=null
45.410  retry-window act=SplashRecommendActivity after=884ms
45.536  HIT「跳过」180x84              ← 第 2 段，点掉
45.564  hot-hit
46.328  retry-check new=MainActivity lastHit=SplashRecommendActivity age=798 retried=true
```

主界面那次 `retried=true`，续窗没有再次发生——「只续一次」在真实环境也成立。
360 进程存活、无 FATAL，自动点击没有触发那个百度 SDK 的 VIBRATE 崩溃。

**这说明 0.17.56 的代码本来就是对的。** 09:55 那次没触发，三个条件看起来全部满足
却什么都没发生；这次同样的条件、同样的包、同样的路径，一次就过。中间唯一的差别是
装了一次新包（服务重启）。合理解释是那一刻服务内部某个状态没有初始化到位，
但**没有证据、不复现，就不写结论**——`retry-check` 这行保留着，下次再出现能直接看是哪个值不对。

`retry-check` 只在「这个包确实点过」时打印，每次开屏最多两行，保留成本可以接受。

### 顺带确认

- 360 的 SplashActivity 在无广告时节点树长期只有 1–4 个节点（自绘或图片渲染），
  这类情况文本规则无从下手，只能靠多窗口或坐标规则。
- 用户手动点跳过会触发 360 崩溃，自动点不会——两者走的回调路径不同。

## 0.17.56 - 2026-11-03 · 冷却有两层，0.17.55 只清了一层

0.17.55 清掉了 `ruleState` 里的规则冷却，重跑受控 App 依然是 `cooldown 501ms`。
原因：`scanAndAct` 开头还有一层**完全独立**的同 App 冷却——

```kotlin
if (lastSkipPkg == pkg && now - lastSkipAt < COOLDOWN_MS) {   // COOLDOWN_MS = 4000
    traceV("cooldown $pkg ...")
    return false
}
```

它不走 `ruleState`，所以清表对它没用。

**改**：续窗时 `lastSkipPkg = null`。只解绑包名、**不动 `lastSkipAt`**——
后者还被 `landedOnAdPage` 用来判断「点击后 3 秒内有没有出现下载类 CTA」，
清成 0 会让那条判据直接失效，等于把 0.17.40 的落地页保护一起关掉。

### 为什么连着三版都没修对

每一版修的都是「真实存在的一层」，但不是全部：

- 0.17.53：以为「点完关窗」是唯一障碍 → 补了续窗；
- 0.17.54：以为「类名过滤」和「凭据重设」是障碍 → 补了原始类名和 `retriedAfterHit`；
- 0.17.55：以为「规则冷却」是障碍 → 清了 `ruleState`；
- 0.17.56：还有 `lastSkipPkg`。

这三层冷却/闸门分布在三个不同的地方，任何一处留着，续窗都是空转。
**教训：改「能再次触发某条判定」这类逻辑时，先把这条判定前面所有的 return 和节流列一遍**，
而不是修一个跑一次。

### 待验证

重跑受控 App，预期第 2 段被点掉、第 3 段不动。

## 0.17.55 - 2026-11-03 · 续窗后规则冷却没清，白续了一个空窗

0.17.54 改完重跑受控 App，续窗这次落在第 2 段了（`retry-window ... after=495ms`），
但第 2 段仍然没被点，点掉的是第 3 段。日志里原因一目了然：

```
38.158  retry-window com.noteatoranges.skiptest act=FrameLayout after=495ms
38.161  splash-window com.noteatoranges.skiptest open
38.162  cooldown com.noteatoranges.skiptest 502ms
38.281  cooldown ... 621ms
38.411  cooldown ... 746ms
38.541  retry#1 ...
```

**续窗开了，但 `splash-common-text` 还在第 1 段点击后的冷却里**，整个第 2 段
（38.15–38.71，只有 550ms）都在 `cooldown` 中度过，一次都没命中。等到冷却结束，
第 3 段已经出现，于是点到了第 3 段。

### 根因

`onPageChanged` 是**故意**保留冷却的——注释写着「点击后页面往往会跳到下一屏，
那里若还有同一个词（App 名、标题），清掉冷却就会紧接着点第二下」。
这条对「同页面刷新」是对的，但续窗面对的是**另一个页面**，规则还带着上一页的冷却，
等于续了个空窗。

### 改动

在 `maybeReopenAfterHit` 里清掉本包所有规则的 `lastAt` 与 `count`。
和 `onPageChanged` 的保留策略不冲突：那个函数管的是同页刷新，这里管的是确认换页后的续窗。

### 连续三个错，说明什么

0.17.53 写的时候，每一个判断看起来都对：类名变了算换页、删凭据就只续一次、
续窗后能扫到。**三个都是错的**，而且都不报错、不崩、编译通过、单测通过。
只有把三段串起来真跑一遍，才依次暴露「晚一段」「无限续」「冷却挡住」。

这和 0.17.40 第一版落地页判据是同一类问题。以后凡是「状态机 + 时间窗」的改动，
必须用受控 App 串起来跑一遍再发，不能只看代码。

### 待验证

改完重跑受控 App，预期：第 1 段点掉 → `retry-window` → 第 2 段点掉 → 第 3 段不再被点。

## 0.17.54 - 2026-11-03 · 受控 App 复现出 0.17.53 的两个错

0.17.53 的续窗逻辑没有实机验证（360 的广告位空了），改用受控 App 复现。
在 `H:\skiptest` 加了三个 Activity：`TwoStageSplashActivity` → `SecondAdActivity` →
`ThirdAdActivity`，三段都带「跳过」，第 3 段用来验证「只续一次」。

**跑出来两个错，都是照 360 的形态写的代码，但机制上错了。**

### 错一：续窗晚了一整段

```
26.309  HIT「跳过」168x84 规则=splash-common-text   ← 第 1 段
26.798  wsc ... cls=android.widget.FrameLayout      ← 第 2 段的窗口事件
27.588  wsc ... cls=ThirdAdActivity
27.590  retry-window act=ThirdAdActivity            ← 续窗落在第 3 段
```

第 2 段的 WSC 只报了 `android.widget.FrameLayout`（Activity 的根视图被包了一层），
`isSystemUiClass` 按 `android.` 前缀把它当成系统控件滤掉，`realCn` 为 null，
续窗判据根本没被调用。等到第 3 段报出真类名，才触发。

**改**：换页判断改用**原始** `event.className`，不用过滤后的 `realCn`。
真实 360 报的是真类名，受控 App 报的是 FrameLayout，两条路都要走通。

### 错二：防重入实际失效

原设计是「续完就删凭据」，但 `performHit` 每次点击成功都会重新写 `lastHitAt`。
于是「点第 2 段 → 跳第 3 段 → 仍满足 6 秒内且换了类名」会继续续下去，
每多一段广告就多续一次，等于没有任何上限。

**改**：新增 `retriedAfterHit`，一轮里只允许续一次；`onAppSwitched`（真的切到这个
App = 新的一轮）时清掉。删凭据保留，两层一起挡。

### 这轮验证的意义

这两个错都不会在编译、单测、CI 里暴露，静态看代码甚至觉得逻辑是对的。
只有把三段串起来真跑一遍才会露出「续窗晚一段」和「无限续」。
上次 0.17.40 第一版落地页判据也是同一类问题（依赖一个永远是空的字段，功能为零）。

**待验证**：改完需要重跑受控 App，确认续窗落在第 2 段、且第 3 段不再被点。

## 0.17.53 - 2026-11-03 · 同包两段开屏：点击后允许续窗一次

用户反馈：360 清理大师「开屏跳过后马上又是广告」。抓日志确认是真的，不是应用内弹窗。

### 证据

```
31.095  match HIT「跳过」120x120 规则=splash-common-text
31.145  hot-hit                          ← 点了第一段
31.179  splash-window closed             ← 立即关窗
31.635  wsc ... SplashRecommendActivity  ← 第二段广告，窗口已关
```

前台采样时间线：`SplashActivity`（2–3.2s）→ `SplashRecommendActivity`（4.5–6.3s）→
`MainActivity`（7.5s 起）。两段广告都在 `com.qihoo.cleandroid_cn` 自己包里。

### 根因

点掉第一段时 `splashClosedAt[pkg] = now`，窗口立即关闭；而第二段是同包换页，
`freshSwitch` 要求「上一屏不是自己」，所以拿不到新窗口。
时间上也对不上：窗口从切到 App 起算 4 秒（27.7→31.7），第二段 31.635 出现时只剩 65ms。

### 改动

新增 [maybeReopenAfterHit]：点击成功时记下时刻与当时的 Activity；若 **6 秒内**、
**同一个包**、**Activity 确实变了**，则清掉 `splashClosedAt`、重置 `lastStateChangeAt`、
续开一次热窗口，然后立刻销毁凭据——**只续一次**。

**没有延长 `SPLASH_WINDOW_MS`。** 延长窗口会让所有 App 的主界面都多扫两秒，
而真正需要续扫的只有「刚点完又同包换页」这一种形态。为特例放宽全局闸门不划算。

续窗后仍走面积 / 位置 / 文本长度 / 核验全部闸门，主界面没有「跳过」字样时扫满四秒也只是 no-match。

### 取舍

残留风险：点击后主界面若恰好换了 Activity，也会触发这一次续窗，代价是多扫四秒。
只有当主界面上确实存在「跳过」两个字（新手引导之类）才会点下去——这与正常开屏窗口内的行为一致，
没有新增攻击面。不续窗的代价则是每次多段开屏都漏跳第二段，用户直接看得见。

### 待验证

装 0.17.53 后冷启动 360 清理大师，确认日志出现 `retry-window ... act=SplashRecommendActivity`
并且第二段也被点掉。广告位在连续冷启动后会空，可能要多试几次。

## 0.17.52 - 2026-11-03 · 面积日志改成像素尺寸

0.17.51 装好后跑清理大师验证诊断日志，日志里出现

```
match com.cleanmaster.mguard_cn 1ms: HIT「跳过」面积0% 规则=splash-common-text
```

「面积0%」第一眼读成「1 平方像素的碎屑被点」，差点去收紧面积闸。
读代码才发现 `val pct = (area / screenArea * 100).toInt()` 是整数截断：
**所有小于 1% 的节点都打印成 0%**。1220×2712 的屏上 1% 是三万三千平方像素，
0.99% 也有 180×180——一个完全正常的按钮，日志里和碎屑长得一模一样。

**改动**（`NodeScanner.kt`）：`pct` 换成 `sizeText = "${rect.width()}x${rect.height()}"`，
命中与超限两条日志都改打尺寸。判断逻辑一点没动，`area in 1f..screenArea * maxAreaRatio`
原样保留——这次只改看得见的字。

**为什么不顺手收紧面积闸**：下限 `1f` 确实很松，理论上能点到 1 平方像素的节点。
但这次那一下不是这种情况——它发生在 `SplashAdActivity` 出现前 86ms，
点的是清理大师启动页自己的「跳过」，节点是正常尺寸，点完也没挡住后面那次真正的跳过。
收紧闸门要真实误点的尺寸证据，现在没有；凭「下限太松」就改，等于把猜测当依据。
先把尺寸打出来，攒到证据再动。

**顺带记下那次点击的性质**：`splash-common-text` 在启动过渡层上命中并点击了一次，
发生在广告出现之前，不是广告按钮。没有造成损害，但确实是「在非广告页动了一下手」。
这类启动页自带的「跳过」以后可能还会命中，是否要拦需要更多样本。

## 0.17.51 - 2026-11-02 · 把两处静默 return 改成留痕

0.17.48 排查系统广告容器时，引擎给出的唯一线索是一行 `hot-close ... scans=0`。
`scanAndAct` 里有两个地方会一声不响地走掉，两处都不打日志：

1. `rootInActiveWindow` 与 `activeWindowRoot` 都拿不到，`?: return`；
2. 两个扫描器都为空、又不在开屏窗口，`return false`。

第 2 条正是当时的情形：`hot-open` 打的是宿主包名，而真正承载广告的是
`com.miui.systemAdSolution`——它没有规则、也不在开屏窗口，于是被静默放过。
最后是靠手动 `uiautomator dump` 看到根节点包名才发现的。

**改动**：两处都改成「只在热窗口期内」记一条 `miss`：

- `reject=no-root`：Event 包名已知且 `isHot(now)` 为真时才记；
- `reject=no-rule-in-hot`：同上条件。

加 `isHot` 这个前提是为了不刷屏——正常页面拿不到 root、或没有规则，是绝大多数情况，
无条件记会把引擎日志变成噪音。热窗口只有 4 秒，最多几条。

**为什么值得单独发版**：这条日志不改变任何行为，但它把「下次遇到同类问题要花两小时」
压成「看一眼日志」。而且它记录的包名直接就是线索：看到
`miss com.miui.systemAdSolution reject=no-rule-in-hot`，结论就摆在眼前。

**未验证**：装 0.17.51 后没有再遇到系统广告容器填充（广告位已被今晚的反复冷启动消耗完），
这两行日志只在代码层面成立，没有实机跑到。下次广告填充时确认能打出来。

## 0.17.50 - 2026-11-02 · 应用显示名改为「大小姐」

**只改显示名，`applicationId` 保持 `com.noteatoranges.skipad` 不动。**
理由：改包名等于换一个应用——已装的旧版不会被覆盖、两个图标并排、
无障碍要重新授权、规则统计快照全部留在旧应用里。而这个项目没有服务器、
没有推送、没有第三方 SDK，包名换了不带任何实际收益，代价却全由用户承担。

### 改了什么

- `app_name`：SkipAd → 大小姐（桌面图标、最近任务、应用信息页）
- `accessibility_service_label`：SkipAd 开屏跳过 → 大小姐 开屏跳过（系统设置里的无障碍列表）
- `accessibility_service_description` 开头自称、`snap_notif_title`、`ka_notify_title`、
  `ka_mode_explain`、`autostart_hint` 里所有提到 SkipAd 的地方
- 引擎诊断导出文件名 `SkipAd-engine-*.log` → `大小姐-engine-*.log`，剪贴板标签同步
- 备份 zip 文件名 `SkipAd-backup-*.zip` → `大小姐-backup-*.zip`

### 特意没改的

- **`Backup.APP_NAME` 仍是 `"SkipAd"`**。它是 manifest.json 里的格式标识，不是显示名。
  改了就读不出老备份——用户改名前导出的包会全部作废。已在代码里加注释说明，
  避免以后有人「顺手统一一下」。
- **`applicationId`**：见上。
- **logcat TAG（`SkipAdEngine` / `SkipAdIo`）**：内部排查用的过滤标签，改了要同步所有
  文档里的 `logcat -s` 命令，收益为零。
- `keepalive_cmd` 里那条 `adb shell pm grant com.noteatoranges.skipad ...`：包名没变，命令不变。
- `Theme.SkipAd` 样式名：内部资源标识，用户看不到。

### 顺带

`status_on` 原来写「已开启，只按你从快照里建的规则动手」，又是那句与实现相反的话
（0.17.47 修同类文案时漏了这条），改成「自建规则与内置跳过词都在工作」。

## 0.17.49 - 2026-11-02 · 修 0.17.48 的记账：容器跳掉了却被判成「点进广告」

0.17.48 实测里，广告确实点掉了、前台 0.4 秒就回到主界面，但核验那条链路判成了

```
retry#1 com.miui.systemAdSolution gesture ok=true
off-app com.miui.systemAdSolution → com.cleanmaster.mguard_cn，不计入跳过
```

**后果不只是统计少一次**：`off-app` 分支会调 `markBadPage`，把容器页拉黑 10 分钟。
也就是说连跳两次之后，第三、四次开屏会直接不动作——用户看到的是「时灵时不灵」。

### 根因

`off-app` 判据（0.17.42 加的）是「点完之后前台换成了别的包」，用来识别
「点进广告落地页/应用商店」。对普通 App 成立，对系统广告容器正好反过来：
容器的包名和宿主本来就是两个，点掉之后从容器回到宿主，**跨包恰恰是成功的样子**。

### 改动

`p.pkg in SYSTEM_AD_GATEWAYS && fg != null && fg != p.pkg` 时不算 off-app，
走正常记账分支；记账的包名用宿主（`fg`）而不是容器，否则统计里会出现
`com.miui.systemAdSolution` 这个用户完全看不懂的名字。

拉黑与 `landedOnAdPage` 的判据都没动——容器命中后窗口已经消失，
同包落地页那条本来就不会成立。

### 待验证

清理大师的广告位在连着两次冷启动后不再填充，0.17.49 的记账修正
**只有代码与 0.17.48 的日志作依据，没有实机跑到 `verified` 那一刻**。
下次广告填充时确认统计能 +1、且 `off-app` 不再出现。

## 0.17.48 - 2026-11-02 · 认出系统级开屏广告容器（小米）

**这是本轮真实广告回归挖出来的，也是第一次命中真广告。**

### 现象

冷启动猎豹清理大师，引擎只有一行 `hot-close com.cleanmaster.mguard_cn scans=0`——
一次扫描都没发生，而且不是「无广告填充」：`uiautomator dump` 拿到的是完整开屏广告，
快手极速版的推广位，带 `view_skip_button`（文本「跳过 | 3」）和
`view_skip_button_nearby_top_right`，两个都可点击。

### 根因

前台根节点的包名不是清理大师，是 **`com.miui.systemAdSolution`**——小米 HyperOS
把开屏交给系统广告方案渲染，日志里那句 `splash-window com.miui.systemAdSolution closed`
就是它。

`countsAsForeground(pkg)` 原来只认两种包：有启动图标的（`getLaunchIntentForPackage`），
或属于桌面（`homePkgs`）。系统广告容器两样都不是 → WSC 分支整段被跳过 →
`lastStateChangeAt` 从不写入 → `isSplashNow` 恒为 false → `scanAndAct` 在
「两个扫描器都空且不在开屏窗口」处静默 return。

所以这类广告引擎**不是跳错，是根本没看见**。小米上所有被系统广告方案接管的 App
都是这个样子，而且日志里只有 `scans=0`，从现象完全看不出来。

### 改动

新增 `SYSTEM_AD_GATEWAYS`（当前只有 `com.miui.systemAdSolution`），
`countsAsForeground` 把它也算作「用户此刻在前台」。只收有实机节点证据的包名，不按厂商猜。

豁免不放宽任何一道闸：热窗口仍是 4 秒、仍要求真的从别的包切过来、命中后照样核验、
桌面与系统界面照样在黑名单里。区别只是引擎终于能看见这个窗口。

### 验证

**真机跳掉了。** 装 0.17.48 后冷启动猎豹清理大师，日志从原来的 `scans=0` 变成：

```
wcc-switch com.miui.systemAdSolution prev=com.cleanmaster.mguard_cn
hot-open com.miui.systemAdSolution act=
splash-window com.miui.systemAdSolution open
scan com.miui.systemAdSolution 11ms: no-match nodes=1
match com.miui.systemAdSolution 198ms: HIT 规则=ad-skip-viewid(viewId)
hot-hit com.miui.systemAdSolution 86ms 规则=ad-skip-viewid
```

广告倒计时本来是「跳过 | 3」，点击后 **0.4 秒**就切到 `com.keniu.security.main.MainActivity`。
不是广告自己播完（那要 3 秒），是点掉的。这是本项目第一次在真机上跳过**系统容器类**开屏广告。

第一次扫描 `nodes=1` 说明容器窗口刚起来时树还是空的，第二次 198ms 才建好——
时序上和 0.17.44 的 WebView 结论一致，不用额外处理。

**但记账判错了**，见 0.17.49。

### 顺带记一个排查陷阱

前面测京东时连续三次「引擎零日志」，一度怀疑是 Android 11 包可见性让
`getLaunchIntentForPackage` 返回 null。**实际是 logcat 环形缓冲区被京东冷启动的
36 万字符日志冲掉了**，SkipAd 的 VERBOSE 日志全被挤出缓冲区。
`adb shell logcat -G 16M` 加大后，同样的操作立刻正常。
以后排查「某 App 完全不跳」第一步先看缓冲区，不要先怀疑代码。

## 0.17.47 - 2026-11-02 · 修三处与实现相反的文案

补 README 时顺带发现：界面和系统设置里有几处说明还停在 0.17.28 之前的状态，内容与实现相反。
用户最先看到的就是这些字，比 README 更容易误导。

**改的是什么**

1. `accessibility_service_description`（系统设置 → 无障碍里显示的说明）原来写
   「只在你从快照里点选生成的规则命中的控件上动手，不套用通用词表、不猜位置」。
   现在三层识别都在跑，其中两层正是「通用词表」和「猜位置」，这句话完全反了。
   改成如实描述：只在冷启动头几秒动作；识别包括自建规则、内置跳过词与广告控件命名、
   必要时按右上角位置猜一次；内置部分可在规则页关闭。
2. `accessibility_service_summary` 从「按你自建的规则点击要跳过的按钮」改为
   「按自建规则与内置跳过词点击开屏按钮」。
3. `footer_note`（规则页底部）原写「只执行你从快照里点选生成的规则；没有规则的应用一律不动手」，
   同样与事实相反。改成「内置默认词负责没建过规则的 App，自建规则优先」，操作引导部分保留。
4. 规则页「启用内置默认词」的副标题原写「跳过 / Skip / 倒计时 / skip 控件 ID」，
   漏了 0.17.36 与 0.17.46 补的七家 SDK 前缀，补成「以及常见广告平台的跳过按钮」。

**为什么值得单独发一版**：无障碍服务的描述是系统设置里用户第一次开这个权限时读到的文字。
它写着「不猜位置」，而引擎实际上会按右上角几何猜一次——这两句并存时，用户对误点没有任何预期。

**影响面**：纯文案，不改任何判定逻辑。装入后系统设置里的说明会更新；
已授权过无障碍的机器不需要重新授权，但系统缓存了旧描述时可能要开关一次服务才刷新。

**顺带**：README 已在 0.17.46 之后单独更新（三层识别、内置词开关的后果、已知边界补三条）。

## 0.17.46 - 2026-11-02 · 复核 49 个样本的 SDK 前缀，移除 tt_、补两家

起因是「第二批候选前缀证据不足」这条待办。真去复核时先发现**上一轮的扫描方法本身有问题**。

**旧方法的缺陷**：`scan_layouts.py` 先按「布局名含 `splash|skip`」筛布局，再只解析这些布局。
微博 6156 个 layout 只看了 1 个，淘宝 1468 个看了 0 个。所以 `layout-scan.json` 里只有
12 个包有记录，另外 37 个包「没有数据」不是没有广告 SDK，是压根没被扫到。

**改用 ARSC id 全表**：`aapt2 dump resources` 直接取全部 id 名（不依赖布局，能覆盖代码里
动态 `new` 出来、没有 XML 引用的控件）。49 个包共 487402 个 id。同时写了 AXML 直读解析器，
与 `aapt2 dump xmltree` 随机抽 40 个布局比对，id 集合 **40/40 完全一致**，微博 6156 个布局
全量解析 2.4 秒（旧方法逐个调 aapt2 要几十分钟）。

**复核出来的三条结论**

1. **`tt_` 必须移除。** 它覆盖 31 个包，但含 close 语义的 24 个 id 里，只有多看阅读的
   4 个是真穿山甲（`tt_splash_card_close`、`tt_splash_eye_close_btn`、`tt_splash_icon_close`、
   `tt_splash_skip_btn`）。另外 30 个包全是业务控件：`tt_detail_3d_tryon_close`（淘宝 3D 试穿）、
   `tt_cj_pay_common_dialog_cancel_btn_view`（支付弹窗取消，3 个包）、`tt_time_list_close_btn`、
   `tt_comment_close`、`tt_titlebar_close`、`tt_bu_close`。这些名字含 close，配上 `tt_` 前缀
   就进了射程——点掉淘宝 3D 试穿的关闭会直接打断用户正在做的事。而真穿山甲的
   `tt_splash_skip_btn` / `tt_top_skip` 都含 skip，由 `ad-skip-viewid` 负责，**移除不损失覆盖**。

2. **`bsyad_` 与 `mimo_` 够格收录。** 各跨 2 个包，且 id 名在各自包里逐字相同：
   `bsyad_plg_iv_ad_close` / `bsyad_plg_iv_patch_close`（迅雷、我的记账）、
   `mimo_banner_view_close` / `mimo_interstitial_close_img`（迅雷、美图秀秀）。
   两家都有**不含 skip** 的关闭钮，是 `ad-skip-viewid` 覆盖不到的真实增量。
   （此前记的 `mimo_` 单包证据，实际是 2 包。）

3. **`csj_` / `topon_` / `gdt_` 增量为零但不删。** 49 个样本里含关闭语义的 id 分别是
   0 / 0 / 2，且 `gdt_` 那 2 个（`rl_gdt_skip`、`tv_gdt_skip`）都含 skip，已被
   `ad-skip-viewid` 覆盖。保留是因为老版本 SDK 仍可能出这些名字，删了只减不增。

**根因提醒**：`ad-skip-viewid` 的规则是 `viewIds = ["skip"]` 且不要求关闭语义，所以
**所有名字含 skip 的 id 早已被它覆盖**。SDK 前缀的真实增量只剩「没有 skip、只有
close/cancel」的按钮。判断任何前缀要不要加，先问它在 skip 规则之外还剩什么。

**样本质量问题（影响结论可信度）**：49 个 APK 里 7 个资源严重残缺，占 14%。京东只有
774 个 id（正常应上万）、快手极速版 763、WPS lite 823、小米录音机 612、护眼仪 0 个。
所以「京东不含 jad_」这条旧结论**不可信**，它是被裁剪过的包。

**单测**：新增 4 组用例（`tt_` 业务关闭钮必须拒绝、`bsyad_`/`mimo_` 关闭钮命中、
两家 CTA 仍在射程外），原「`tt_splash_skip_btn` 命中 ad-sdk-viewid」改为 `assertFalse`。
`tt_splash_skip_btn` 由 `ad-skip-viewid` 命中的断言保留在 skip 规则那组。

**未做**：没上真机。这次改的是前缀集合，行为变化只在「原本会误点的业务关闭钮不再被点」，
以及两个新增前缀带来的关闭钮。真实广告回归仍欠着（广告位被今天的冷启动消耗完）。

## 0.17.45 - 2026-11-02 · 加一条「事件没有包名」的诊断

跑真实广告回归时发现微博**完全不产生任何引擎日志**：同一时刻京东正常（34 行），
`uiautomator dump` 也能读到微博的 137 个节点，说明界面本身对无障碍可见。

两种可能，现有日志分不出来：

1. 系统根本没把事件送给服务；
2. 事件送来了，但 `event.packageName` 是 null —— `handleEvent` 里两个分支都要求
   `ep != null`，会静默丢弃，一条日志都不留。

第 2 种是真实存在的形态（部分 ROM / 重要页面不发包名），而且是最难排查的那种：
「这个 App 不跳」但日志里什么都看不到。

**改动**：`onAccessibilityEvent` 里判断 `packageName == null` 时记一行
`ev-nopkg type=... cls=...`，一秒最多一次。纯诊断，不改任何行为。

**下一步**：装上后开一次微博，看有没有这行——有就是第 2 种，再决定用
`rootInActiveWindow` 的包名兜底；没有就是第 1 种，得从服务绑定的角度查。

**实测结果：上一条结论是错的，问题在测试方法。**

先说当时的判断：装上 0.17.45 后开微博 0 行、滑动也 0 行、关开无障碍总开关无效、
重启手机无效，而京东/淘宝/微信同一时刻都正常——于是写成「微博侧抑制了无障碍事件」。

**这个结论站不住。** 按「先 `am force-stop`、确认 `pidof com.sina.weibo` 为空、
再从 `com.sina.weibo/.SplashActivity` 启动」重测，事件立刻正常：

```
wsc com.sina.weibo prev=com.miui.home fresh=true cls=com.sina.weibo.SplashActivity
hot-open com.sina.weibo act=MainTabActivity
```

之前那些「0 行」的轮次里，App 只是从后台被唤回（`monkey -p` 在进程还活着时相当于
恢复前台），没有产生新的窗口状态事件。所谓「对比组正常」也没有可比性——对照组都是
真正被结束过进程的。

**教训**：验证「冷启动」之前必须先证明进程已死（`pidof` 为空），否则测的是热启动。
这条和 0.17.40 的「判据没生效」是同一类错误——对自己的实验条件想当然。

顺带确认了另一个真实约束：`freshSwitch` 要求 `prev != 当前包`。杀进程后如果桌面切换
事件没被观察到，`prev` 仍是同一个包，开屏窗口不会打开，表现同样是「不跳」。用桌面或
另一个 App 过一手即可；日常从桌面点图标本来就是这个顺序。

京东、清理大师各跑两轮，**均无广告填充**，真实广告回归仍未完成。

## 0.17.44 之后 · WebView 验证结论（无代码改动）

一直把「WebView 开屏跳不了」当成需要 OCR 才能解决的大工程，依据是「节点树里只有一层
WebView 壳」。这个依据没有实测过，用受控 App 验了一次，结论相反。

**实验**：`WebViewActivity` 用 `loadDataWithBaseURL` 载入一段 HTML，右上角画一个
「跳过」，元素 id 特意取成 `btn1`（无意义），排除靠 id 命中的可能。

**结果**：

| 时刻 | 日志 |
|---|---|
| 44ms | `scan ... no-match nodes=2 texts=[]` —— DOM 还没挂到无障碍树 |
| 174ms | `match ... HIT「跳过」规则=splash-common-text` → `verified` |

纯文本规则命中，与 id 无关。**标准 WebView 的 DOM 是暴露的**，只存在「晚到一百多
毫秒」的时序问题；热窗口 120ms 的主动扫描节拍本来就盖得住这个延迟。

**结论**：L5 OCR 对这类 H5 开屏不必要，这条从待办里划掉。仍然扫不到的只剩真正没有
DOM 的形态——视频开屏用 SurfaceView/TextureView 渲染，或 SDK 主动把 WebView 标成
`importantForAccessibility=no`。

教训与 0.17.40 那次一样：**没验证过的「做不到」和没验证过的「做到了」一样不可信**。

## 0.17.44 - 2026-11-02 · bad-page 日志节流

0.17.43 修好静默之后立刻暴露一个副作用：静默期内每个窗口事件都会走进
`isBadPage` 分支，每次打一行 `bad-page ... 静默中`。实测第二次启动受控 App，
9 秒里打了 31 行完全相同的记录。

`EngineTrace` 每条都 flush，这属于纯写放大，而且会把真正有用的上下文挤出 300 行
的环形缓冲——本该用来排障的文件被同一句话占满。

**改动**：按包名一秒一次封顶（`lastBadPageTrace`）。行为不变，只是不再刷屏。

**真机验证**：同一受控 App 连跑两次——第一次 `match` → `landing`（记账被拦），
第二次只剩 `bad-page 静默中`，且日志从 31 行降到 4 行。

## 0.17.43 - 2026-11-02 · 误点页静默对「读不到 Activity」的 App 也生效了

0.17.34 加的「误点过的页面静默 10 分钟」，判据是 `包名/Activity`。`markBadPage` 里
`lastActivityClass[pkg] ?: return` —— 拿不到类名就直接返回，标记根本没落下；
`isBadPage` 同样直接 false。于是**对不报类名的 App，这套防护从来没启动过**。

这不是新问题，是 0.17.42 排障时顺带发现的：受控 App 的日志里 `hot-open ... act=` 后面
是空的，而「落地页 → 静默 → 再启动仍能匹配」的实测现象正好印证了它没生效。

**改动**：新增 `badPageKey(pkg)`——有 Activity 用 `包名/Activity`，没有就用 `包名/*`。
`isBadPage` 两个 key 都查，`markBadPage` 按能拿到的粒度落 key。

- 正常 App：行为不变，仍然只静默出问题的那一页；
- 读不到类名的 App：退化为整个包静默 10 分钟。

代价是后者范围内「十分钟不跳」，换来的是「点错一次不会接着点」。按一贯的取舍
（宁可少跳不可乱点），这个交换是划算的，但影响面要说清楚。

**为什么现在能修**：受控 App 能稳定复现——第一次 `landing` 后立刻再启动，
过去仍然 `match`，修复后应当只剩 `bad-page ... 静默中`。

## 0.17.42 - 2026-11-02 · 疑似点进广告的两条分支早退，不再打 verified

0.17.41 回测时日志出现 `landing ... 不记账` 紧接着又一行 `verified`。核对统计确认没有
写入（4 条停住不动），功能是对的，**日志在说谎**：`verified` 那行在 if/else 之外无条件
执行，`off-app` 和 `landing` 两条分支走完都会落到它上面。

日志是这套东西唯一的排障入口（真机不带电脑、用户反馈「没跳」时全靠它），一行假的
verified 足以让人把「点进广告」当成「跳过成功」排查半天。

**改动**：两条分支各自早退，`verified` 只留给真的写入统计的那条路径。

**另一个发现（未改）**：`markBadPage` / `isBadPage` 依赖 `lastActivityClass`，
而这个值在部分 App 上是空的（本次受控 App 就是），于是「静默 10 分钟」对这些 App
从来没生效过。改动它会牵动误点防护的整体行为，单独评估，不塞进这次。

**真机验证（0.17.42，受控 App）**

| 变体 | 日志 | 统计 |
|---|---|---|
| `LandingActivity`（点跳过 → 同包落地页） | `match` → `landing ... 疑似点进广告，不记账`，**无 verified** | 不变 |
| `HideActivity`（点跳过 → 按钮消失） | `match` → `verified (attempts=0)` | +1 |

两次连跑后统计从 4 变 5，只有 `HideActivity` 那次加了一，落地页那次一条没涨。
受控工程四个变体（Stuck / Hide / Dialog 多窗口 / Landing 落地页）现在都在 `H:\skiptest`。

## 0.17.41 - 2026-11-02 · 修 0.17.40：落地页判据靠 Activity 名等于没生效

0.17.40 上线后立刻用受控 App 回测，日志仍是 `verified`，判据没触发。

**原因**：判据要求「当前 Activity 与点击时不同」，而 `PendingSkip.act` 取自
`lastActivityClass[pkg]`。实测这个 App 的 WSC 事件**不带类名**，`act` 一直是空字符串
（同一次测试里 `hot-open ... act=` 后面就是空的），判据第一行 `p.act.isEmpty()` 直接
返回 false，后面全部走不到。

这是设计时就该想到的：`isSystemUiClass` 会把 `android.widget.FrameLayout` 这类类名
过滤掉，而广告页的窗口根节点经常就是这类名字。靠它判断「换页」本来就是不可靠信号。

**改动**：判据改成不依赖 Activity 名，只用三件事——目标已消失（调用方已在
`found == null` 分支）、前台仍是同一个包、点击后 3 秒内页面上出现下载/安装类 CTA。
判别位置也从函数开头挪进 `found == null` 分支内部，语义更直白：**只有「看起来跳成功了」
的那条路径才需要怀疑**。

**踩坑记录**：0.17.40 是一个「编译通过、单测通过、CI 全绿、但功能等于没写」的例子。
要不是用受控 App 回测，它会带着一个从没生效的判据一直躺着。

## 0.17.40 - 2026-11-02 · 同包落地页不再算「跳过成功」

0.17.35 加的 `off-app` 判据只看前台包名：点完之后包名换了，说明被带到商店/浏览器，
判为「疑似点进广告」。这条挡住了一半，另一半一直没挡——**广告落地页如果是这个 App
自己用新 Activity 或 WebView 打开的，包名不变**，于是「目标消失 + 包名未变」两条判据
全部满足，被记成一次成功跳过。

后果有两层：统计虚高；落地页不进拉黑名单，下一轮还会在上面点。

**复现**：受控 App 加 `LandingActivity` —— 点「跳过」跳进同包的 `AdLandingActivity`，
页面底部一个「立即下载」。旧版本日志是 `verified 「跳过」(attempts=0)`，统计 +1。

**改动**：核验开始时先判一次「是不是被带进了落地页」，三条同时成立才算：

- 页面变了（Activity 与点击时不同）——没换页是 giveup 的事，不走这条；
- 还在同一个包里——跨包由 `off-app` 负责；
- 点击后 3 秒内，且新页面上出现下载/安装类 CTA。

判成立就日志 `landing`、记一条「疑似点进广告：<pkg>（同包落地页）」、给该页
`markBadPage` 静默 10 分钟，**不记账**。

**CTA 词表**只收落地页专属说法：立即下载 / 马上下载 / 一键安装 / 立即安装 / 下载安装 /
安装应用 / 免费下载。故意不含「打开」「查看」「购买」「领取」——这几个在正常首页、
商品页、消息页上到处都是，收进来会让真跳过也不记账。宁可少记，不可记错。

**影响面**：只影响点击后有页面跳转的情形。原地没动的（giveup）和点击后按钮消失的
（verified）都不受这条影响，受控 App 三种变体已覆盖。

## 0.17.39 - 2026-11-02 · 核验再收一道：只认同一个位置

0.17.38 把内置规则接进了核验，但漏了一种情况：**微博这类单 Activity 应用，开屏页和主界面
是同一个 Activity 名**。`onPageChanged` 判不出换页，`lastActivityClass` 也不变，
于是「换 Activity 就当作点掉了」这条闸对它们完全失效。

失效的后果不是漏跳，是**反向误点**：点完跳过按钮后页面进了主界面，800ms 后复核，
若主界面上恰好有一处「跳过」两个字且过得了所有闸，就会被判成「按钮还在」然后补刀——
那一下点是往正文里点的。

**改动**：`PendingSkip` 记下点击时控件的矩形桶键（`rectKeyOf`），复核时只认**同一位置**
的命中。位置不同就当页面上另有其字，不是按钮没点掉，直接算成功。日志里打
`verify-other`，便于区分「真的没点掉」和「换了页面」。

三道闸合起来才成立：同一条规则 id + 同一个 Activity + 同一个位置。少任何一道都会
在单 Activity 应用上给出错误结论。

**真机验证（2026-11-02，受控 App，不依赖广告填充）**

当天冷启动三十多次后所有测试 App 的广告位都被消耗光，等不到真实开屏，于是造了一个
最小对照 App：右上角一个「跳过」小按钮，两个变体只差点击行为。项目在 `H:\skiptest`，
APK 在 `G:\teleagent工作区\.temp\skiptest-debug.apk`，可复用。

| 变体 | 点击行为 | 期望 | 实测 |
|---|---|---|---|
| `StuckActivity` | 什么都不做 | 判「还在」→ 补刀 → 不记账 | `retry#1` `retry#2` `giveup ... 目标仍在(TextView clickable=true bounds=(1010,297,1178,381))`，统计不变 |
| `HideActivity` | 把自己隐藏 | 判「已跳过」→ 记账 | `verified 「跳过」(attempts=0)`，统计 +1 |

统计从 0 变成 1，且唯一那条记录的 App 是 SkipTest——说明「点了没反应」那次确实没记账。
0.17.37 及以前，这两支都会被记成成功跳过。

## 0.17.38 - 2026-11-02 · 内置规则也会被核验了

0.17.37 之后查统计时发现两件事：清理大师命中了「跳过」却没进记录，而记录里多了一条
「设置 1 次」。查下来是同一个根因。

**根因：内置规则从来没有被真正核验过。**

`verifySkipOnce` 的 else 分支调 `findUserTargetInAnyWindow`，而那个函数只查 `userScanner`
（用户从快照点选出来的规则）。内置词表在 `kwScanner` 里、手输关键字也在 `kwScanner` 里
（规则 id 形如 `kw:<pkg>`），两者都查不到 —— 于是**必然返回 null，必然判为「已跳过」**。
换句话说，内置规则命中后，不管点击有没有生效、不管页面有没有变化，都会记一次成功。
统计里的「设置 1 次」就是这么来的：设置页出现「跳过」被当成开屏按钮，点了一下页面没变，
照样记账。

**改动一：核验走对通道**

`isBuiltinRuleId()` 认出这两族，改用 `findBuiltinTarget()` —— 用同一个内置扫描器、
在同一批同包窗口里再找一遍，且只认**同一条规则 id**。目标还在就补刀，补满两次仍在就不记账。

**改动二：换页即视为点掉了**

内置规则的复核是「再扫一遍看同一个词还在不在」，而点完之后页面往往已经换掉。
新页面上出现同样的字（列表项、正文）会被误判成「目标还在」然后补刀——那是往正文里点。
`PendingSkip` 因此记下点击时的 Activity，核验时 Activity 变了就直接判成功，不再扫。

**改动三：giveup 日志带上节点形态**

`cls` / `clickable` / `bounds` 三项决定下次该往哪儿查：`clickable=false` 说明只剩坐标
点击可用，`bounds` 出屏说明中心点本来就没打中，`cls` 是自定义 View 说明点的是容器。
清理大师那次的具体原因还没坐实——广告没填充、复现不出来，等下次出现再看这行。

**改动四：系统设置与权限安装器进黑名单**

`com.android.settings`、`com.android.packageinstaller`、`com.google.android.packageinstaller`、
`com.lbe.security.miui`（MIUI 权限弹窗宿主）。系统页没有广告，被当开销毁的是用户自己的
设置项；权限弹窗更危险，那里点错就是替用户点了「允许」。

**影响面**：统计会变少但不虚高。之前「命中即记账」的那些内置命中，现在点不掉就不记。
微博冷启动实测仍是 `verified`。

## 0.17.37 - 2026-11-02 · 扫描阶段补多窗口

0.17.33 那一轮收紧的是「不许点错」，这一轮补的是「该点却没点到」。

**问题**：扫描只从 `rootInActiveWindow` 拿一个根节点。广告 SDK 把关闭钮放进独立窗口、
Dialog 或悬浮窗时，主窗口那棵树里根本没有这个控件，扫四十次也全是 no-match。
而核验阶段（`findUserTargetInAnyWindow`）早就在遍历 `windows` 了——**扫描阶段没有**，
这是结构性的漏跳路径，不是参数没调好。

**改动**：主窗口扫完没命中，且处在开屏窗口内时，再遍历 `windows` 里同包的其它根节点，
每个跑一遍用户规则和内置词表。命中即停。

四道限制，全部服从「宁可少跳不可乱点」：

- 只在开屏窗口内做。窗口外只认用户规则，扩大扫描面等于扩大误点面；
- 只认同包名的窗口。跨包扫描就是 0.17.30 那次跨应用误点的来源；
- 额外窗口最多 2 个（`MAX_EXTRA_WINDOWS`），每次遍历都计入 `HOT_MAX_SCANS` 总预算；
- 右上角启发式**不**在额外窗口上跑——它是几何猜测，浮层窗口的尺寸不代表开屏页布局。

顺带调整了顺序：多窗口排在右上角启发式之前，真实命中优先于几何猜测。

**去重**：`sameRoot` 用「外接矩形 + 类名 + 子节点数」判断是否同一个窗口，不用
`AccessibilityNodeInfo.equals`——后者跨版本语义不一致，拿不准就不依赖。误判成同一个
只是少扫一次，误判成不同也只是多扫一次，都不是不可逆的代价。

**影响面**：只影响开屏窗口内、且主窗口没命中的情况。原先能跳的路径一条没变。
**未覆盖**：WebView 内部控件仍然看不到（L5 OCR 未做）；同包内落地页仍判不出来。

**真机验证（2026-11-02 补记）**：当天测过的真实 App 开屏都是单窗口，`win-scan`
一次都没出现过，这条路等于没验证。后来用受控 App 补上：`DialogActivity` 的主窗口
不放按钮，按钮放在一个 `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL` 的独立窗口里，
主窗口保持活动窗口身份。日志依次出现 `hot-open` → `win-scan #4843` → `win-hit #4843`
→ `match` → `verified`，统计 +1。说明主窗口扫空后确实会去扫同包的其它窗口。

## 0.17.36 - 2026-11-02 · 内置 SDK 前缀按真实 APK 扩充（第一批）

0.17.35 之后开屏链路的判定逻辑不再改动，剩下的是**覆盖面**：内置 viewId 只认 6 个前缀，
实际在用的广告 SDK 远不止这些。

这次依据不是推测，是 48 个真实 APK（6.24 GB，全部取自测试机）逐个 `aapt2 dump resources`
导出资源表，再解析开屏布局 XML，把「id 名 → 控件类型 → 所在布局」三者对上。取样条件是
「该 id 至少在 3 个不同 App 里一致出现」，因为单个 App 可能只是它自己写的控件。

**一、新增三个前缀**

- `anythink_`：TopOn 的新版命名。旧前缀 `topon_` 在样本里已经一条都不出现，4 个 App
  同时在用新命名（墨迹天气、记账、两个天气类）；
- `jad_`：京东广告，3 个 App（迅雷、墨迹、鲨鱼记账）；
- `noah_`：腾讯广告，3 个 App（UC、两个天气类）。

只加前缀，判定仍是「前缀 + 关闭语义」两个条件同时满足。因此同为这些前缀的
`anythink_myoffer_splash_ad_install_btn`（安装）、`jad_splash_click_area_container`（点击区）、
`noah_splash_lp_top`（落地页）依旧进不来——名字里没有 close/skip/cancel。

**二、补五条单测**

`BuiltinRuleLogicTest` 增加真实资源名正例与广告 CTA 反例，把「加前缀不等于提高误点率」
这件事钉进 CI。

**影响面**：所有 App 的开屏窗口内。窗口外内置规则一条都不跑，主界面、信息流不受影响。

**第二批未做**：`bsyad_`、`sdm_`、`adprof_`、`mimo_`、`msplash_`、`ptgSkip`、`xadsdk_`
都是单样本证据，等这一批在真机跑几天再加。

## 0.17.35 - 2026-11-02 · 让「跳过成功」不再包含「点进广告」

0.17.34 之后剩下的问题是：引擎会认错页面，但更麻烦的是**它不知道自己认错了**。
核验只看「目标还在不在」，点进广告落地页时目标也消失了，于是照样记一次「已跳过」。
0.17.33 那次「我的」页误点就是这样进到排行榜里的。

**一、核验分两种结果**

点击后目标消失时，再看一眼前台包名：
- 还是这个 App → 真的跳过，计入统计；
- 换成了别的包（应用商店、浏览器、别的 App）→ 判为「疑似点进广告」，不计入跳过，
  诊断里记 `off-app`，统计里记一条「疑似点进广告：A → B」。

读不到包名（部分 ROM 在切换瞬间返回 null）时按「跳过」处理——无法判定就不冤枉它。

**二、误点过的页面短期静默**

被判「疑似点进广告」的页面（包名 + Activity）在 10 分钟内不再自动动手。
这条闸用的是**上一次真实结果**，不是猜出来的风险：同一张页面上试第二次，
大概率还是点同一个位置。

**三、开屏信号开始采集**

`hot-open` 日志现在带上开窗时的 Activity 名。这是判断「开屏页 vs 主界面」最直接的
信号，但现在还不够证据做硬闸——微博冷启动和它的主页同为 `MainTabActivity`，
一刀切会把唯一验证成功的样本误杀。先记录，等真机日志攒够再定阈值。

**四、补上第一批单元测试**

`app/src/test` 从不存在到有 8 个用例，覆盖：
- `ad-sdk-viewid` 必须「前缀 + 关闭语义」双命中（`gdt_btn_download` 必须拒绝）；
- `csj_ad_logo` 不再被当成关闭钮；
- 文本长度闸：两字词只放宽 8 字、长短语不超过绝对上限、非文本命中走绝对上限。

只测不依赖 Android 运行时的纯逻辑。测试跑在 CI（`testDebugUnitTest`），
出包前先跑——跑不过就不发 Release。

**踩坑**

本机 JDK 装在 `G:\teleagent工作区\.temp\jdk\...`（含中文）。编译没问题，
但 Gradle 起测试 worker 时 classpath 里的中文会让它 `ClassNotFoundException:
GradleWorkerMain`。复制一份到 `G:\jdk21` 能跑通，但这不该是常态——测试统一交给 CI，
本地只做编译自检。

**验证**

- 本地 `compileReleaseKotlin` 通过；CI 跑 `testDebugUnitTest` + `assembleRelease`。
- 真机（Redmi 22081212C，0.17.35 / 107）：
  - 冷启动微博命中「跳过」并核验通过（17:02:23 match → 17:02:24 verified）；
  - 微博停在「我的」页后关开无障碍两次，日志只有 `service-unbind` / `service-connected`
    与窗口到期，**没有任何 match**——0.17.34 的预热修复在 0.17.35 上仍然成立；
  - 未验证：`off-app` 分支需要一次真实的「点进广告」才能触发，本机没能构造出来。
- 测试方法上的一个坑：先用 `monkey` 冷启动微博再测「我的」页，那次冷启动本身会
  正常跳过并 +1，看起来像「重连又误点」。判断误点要看日志里有没有 match，不能只看计数。

## 0.17.34 - 2026-11-02 · 真机复现出最后一个洞：预热只挡了热窗口，没挡开屏窗口

0.17.33 装到测试机（Redmi 22081212C）后，真实开屏跳过成功 4 次（微博），
随后按 0.17.31 的原始场景复现：

1. 微博停在「我的」页（右上角有添加好友 / 扫一扫 / 设置三个小图标）；
2. 关闭无障碍服务，3 秒后重新开启（模拟服务重连）；
3. 服务连上后 3 秒，**「我的」页上新增了一条「命中『跳过』」记录**——第 5 次。

**根因：预热期只拦住了 `enterHotWindow`，没拦住 `isSplashNow` 依赖的时间戳。**

`enterHotWindow` 在预热期直接 return，但 WSC 分支在调用它之前已经写了
`lastStateChangeAt[ep] = now`。而 `isSplashNow()` 只看这个时间戳、不看热窗口状态，
于是热窗口没开、开屏窗口（词表扫描）照常开了 4 秒。

**触发链**：服务重绑那一瞬 `rootInActiveWindow` 读到的是**桌面**窗口 →
`onServiceConnected` 把 `lastShownPkg` 补成 `com.miui.home` → 下一条微博 WSC 的
`prevShown` 是桌面，`freshSwitch` 成立 → 开屏窗口在「我的」页上打开 → 内置词命中。
上一次（0.17.32）是 `lastShownPkg == null` 走兜底路径，这次是「补错值」，同一个洞的第二种入口。

**修复（两处，都在源头）**

- 预热期内不认任何「切 App」：WSC 主路径和 wcc 兜底路径都加 `warmingUp` 判断，
  只更新 `lastShownPkg`，不写 `lastStateChangeAt`、不开任何窗口。20 秒后判据才可信。
- `onServiceConnected` 补 `lastShownPkg` 时排除桌面包名（`homePkgs`）：
  桌面不能代表「上一个 App」，否则服务重连后任何 App 的 WSC 都会被判成「从桌面切过来」。

**影响面**：服务重启后 20 秒内用户的真实冷启动会漏跳一次。这是有意的取舍，
和预热期的本意一致——宁可漏，不在用户正看着的页面上动手。

**验证**
- 本地 `compileReleaseKotlin` 通过。
- 0.17.33 真机已验：热窗口 300→50 正常；微博开屏真实跳过 4 次；桌面/京东停留无记录。
- 0.17.34 待验：重跑「服务重连 + 停在『我的』页」，确认不再新增记录。

## 0.17.33 - 2026-11-02 · 全链路复查：把闸门从「入口」挪到「点下去的那一下」

0.17.32 之后通读复查了全部开屏链路（Service 约 1900 行 + 扫描器 + 规则表 + 三个 Store），
发现的问题有同一个共性：**四道闸都加在「怎么进来」上，而真正点下去的那一下有两条路
绕开了全部闸门**。这一版按「完善」处理，不是逐条打补丁。

**一、viewId 通道把广告 CTA 也纳入了射程（最严重）**

`ad-sdk-viewid` 原来直接列 `gdt_` / `topon_` / `hiad_` 这些 SDK **全前缀**，而 viewId
命中在扫描器里免文本闸、免位置闸。优量汇/华为/TopOn 的「下载」「查看详情」按钮 id
就是 `gdt_btn_download` / `topon_btn_cta` 这类，含前缀即命中，`maxCount=2` 还允许点两下
——点下去就是唤起应用商店或触发下载。
- `SkipRule` 新增 `viewIdNeeds`：「SDK 前缀」与「关闭语义」是与关系。前缀必须同时出现
  close / dismiss / skip / cancel 才认它是退出按钮。
- 删除 `csj_ad_logo`：穿山甲的广告角标，点击是打开落地页，不是关闭。
- 判定抽成 `SkipRule.viewIdHit()`，扫描与核验共用一份，避免两边分叉。

**二、核验补刀是裸坐标点击，没有任何闸**

corner 命中后 800ms 复核，只要同包里右上角还有一个小方块就 `clickPoint` 补刀，最多两次，
不看时间闸、不看页面形态。补刀时页面往往已经是主界面。
- corner 的 `PendingSkip.maxRetry` 固定 0：只判一次，不补刀。漏一个广告远好过在主界面上点一口。

**三、WSC 主路径没判 prevShown（0.17.32 只修了一半）**

`wcc-switch` 加了 `hadPrev`，主路径 `freshSwitch = prevShown != ep` 没加。服务刚连上时
`lastShownPkg` 是 null，系统补发的第一个 WSC 就被当成「刚切进来」。
- `freshSwitch` 要求 `prevShown != null`。
- `onServiceConnected` 里用 `rootInActiveWindow` 把 `lastShownPkg` 一起补上（原来只补
  `lastFgPkg`），这样下一个 WSC 能正确判成「同一个 App」。

**四、点完不立即收手**

点击成功后要等 800ms 核验通过才写 `splashClosedAt`，这 800ms 里开屏窗口还开着，跳到的
新页面会被词表继续扫；同窗口冷却又因为 `windowKeyFor` 用了 `event.className`（内容变化
事件报的是具体控件类），跳转后键一变就失效。
- 点击成功即写 `splashClosedAt`，不等核验。
- 冷却从「窗口键」改成「包名」：刚点掉一个广告，4 秒内不在同一个 App 里再动手。

**五、启发式只拦三种列表**

`LIST_CLASSES` 只有 RecyclerView / ListView / ScrollView。GridView（九宫格）、
NestedScrollView（详情页）、ViewPager2（新手引导页）都不拦，而引导页右上角的「跳过」
恰恰是纯图标按钮——文字排除表碰不到，点掉就是用户跳过新手引导。
- 任意节点 `isScrollable` 即整页放弃。
- 负向词（教程/引导/新手/tutorial/guide/intro/onboard）扩展到 viewId，`skip_intro` /
  `skip_guide` 这类 id 一并挡掉。

**六、遍历没有防护**

`NodeScanner` 与 `CornerSkipFinder` 里 `childCount` / `getChild` / `parent` 直接调，节点
失效时系统内部 `LongArray.get` 抛 `ArrayIndexOutOfBoundsException`——0.17.12 在淘宝页
崩掉整个服务就是这个。外层 catch 只救得回进程，救不回这次扫描。
- 全部包 `runCatching`，单节点失败跳过，其余继续。

**七、热窗口里的高频读盘**

`KeywordStore.version()` 与 `EnginePrefs.builtinWordsEnabled()` 每次读 SharedPreferences，
而 `keywordScannerFor` 在热窗口里每 80ms 问一次版本、一次开关。
- 两个都改成 `@Volatile` 内存缓存（用 `null` 表示未读，因为 0 是合法版本号），写入时同步。

**八、屏宽高基准不一致**

节点 `rect` 是整屏坐标（1220×2712），扫描却用 `displayMetrics`（1220×2453，少导航栏）。
中央区下边界被抬高 10%，右上角 22% 同步缩紧，而用户规则的 zone 是按整屏比例存的。
- `scanAndAct` / 核验 / 多窗口查找统一走 `realScreenPx()`。

**九、倒计时正则绕过首尾约束**

`(?i)skip[\s\d]*(s|sec|秒)?` 后半段全可空，等于「含 skip 就命中」，而正则不走 `strictText`，
把 0.17.28 的修复绕过去了。「Skip 5s」由 `splash-common-text` 以 skip 开头的首尾判定
覆盖，这条只留必须以「跳过」收尾的句式。

**踩坑**

- `matched.node` 是 `Compiled` 不是 `SkipRule`，`viewIdHit` 要写 `matched.node.rule.viewIdHit()`。
- 负向闸改成同时看文本和 viewId 之后，命中可能是 `text == null` 的纯 viewId 路径，
  日志里 `text.take(12)` 会编译不过，改成 `(text ?: vid)`。
- 批量替换屏宽高时同一段代码在多处出现，第一次只改到其中两处，`scanAndAct` 里那处
  是第二轮才发现漏的——改完必须 grep 全文件确认。

**验证**

- 本地 `compileReleaseKotlin` 通过。
- 无设备，真机行为待验。

## 0.17.32 - 2026-11-02 · 再堵三个「非开屏页被当成开屏」的口子

0.17.31 装机后复测，又抓到一次误点，比第一版更值得记：服务重启 5 秒后，微博「我的」页
被当成开屏页，右上角的编辑按钮被点了，补刀两次后跳进个人资料页。

引擎诊断原文（13:01:37）：
```
13:01:37.046 wcc-switch com.sina.weibo prev=null
13:01:37.054 hot-open com.sina.weibo
13:01:37.661 match com.sina.weibo 581ms: corner-hit「android.widg」
13:01:37.749 hot-hit com.sina.weibo 7ms 规则=corner-skip
13:01:40.307 verified com.sina.weibo 「com.sina.weibo:id/mine_edit_button」
```

**三个独立漏洞叠在一起**

1. **服务重启后 lastShownPkg 是 null**，内容变化兜底路径把「屏幕上本来就停着的页面」
   当成「刚切进来」，直接开了热窗口。修：这条路径要求 `lastShownPkg != null`。
2. **没有预热期**：服务刚连上时根本不知道用户从哪来。修：连接后 20 秒内一律不开热窗口
   （`SERVICE_WARMUP_MS`）。
3. **启发式不区分「开屏页」和「App 的正常页面」**。修：页面里存在可滚动的
   RecyclerView/ListView/ScrollView 就整体放弃——开屏广告是一整块静态画面，
   而微博「我的」、商城首页这类正常页面几乎都有列表。
   注意判序：列表类本身在 EXCLUDED_CLASSES 里，必须先判列表再 `continue`，否则查不到。

**另加一个用户开关**：启发式现在跟随「内置词表」开关。用户关掉内置词表，
就不再有任何「靠位置猜」的动作，只剩用户自建规则和 viewId。

**已知仍未消除的风险**（如实记）
从通知或 deep link 直接落到一个「没有可滚动列表、右上角有真按钮」的页面时，
热窗口内 2.5 秒仍可能误判一次。这一条靠位置猜的路径本质上不可能是零风险，
所以它：① 有时间闸（2.5s）② 有列表闸 ③ 有黑名单 ④ 可被用户开关关掉。

**验证**
- 本地 `compileReleaseKotlin` 通过；
- 待验证：装 0.17.32 后在微博「我的」页切出再切回，确认不再产生新记录。

## 0.17.31 - 2026-11-02 · 修 0.17.30 的桌面误点：黑名单要覆盖主动扫描

0.17.30 装到测试机后第一次验证就抓到一个真误点：回桌面时统计里多了一条
「系统桌面 · 命中「SkipAd」」——桌面上的 SkipAd 图标被点了。

**根因**：`enterHotWindow` 在「切到某个 App」时无条件调用，没看黑名单；主动扫描
`activeScan` 又是新路径，`handleEvent` 里那句 `if (pkg in blacklist) return` 挡不到它。
于是按 Home 回桌面也算「切到桌面」→ 开热窗口 → 主动扫描桌面 → 内置词和用户规则都为空
→ 落到右上角启发式 → 桌面网格里的小图标满足「小、可点击、在右上角」，被当成跳过按钮。

**修法（三层）**
1. `enterHotWindow` 只在 `ep !in blacklist` 时调用——桌面/系统界面根本不进热窗口；
2. `activeScan` 入口加黑名单与自身包名检查；
3. `scanAndAct` 入口再挡一次，覆盖将来新增的调用方。

**另外给启发式加了时间闸 `HOT_CORNER_WINDOW_MS=2500`**
原先是整个 4 秒热窗口都允许右上角启发式。问题是：从通知或 deep link 直接落到某个
功能页时，那页右上角常有发布/保存/分享这类真按钮，4 秒足够误点一次。
现在只有切前台后 2.5 秒内才启用——广告的跳过按钮在这之前早该出现，
主界面则通常在广告倒计时结束后才出现。

**验证**
- 本地 `compileReleaseKotlin` 通过；
- 真机：切到设置后 `notificationTimeout` 由 300 降到 50，6 秒后恢复 300；
- 待验证项：回桌面不再产生新记录（本版装机后复测）。

**踩坑记录**
桌面统计里那条 12:19:57 的记录确认是本次改动引入的，不是历史数据；
另一条 10:32:48「抖音 · 红果广告自动跳过」是 0.17.30 之前留下的，与本次无关。

## 0.17.30 - 2026-11-01 · 开屏链路提速：热窗口 + 主动扫描 + 右上角启发式

只做开屏这一个场景，于是「窗口外零开销」可以换成「窗口内算力拉满」。这一版把开屏
那 4 秒里的三件事一起改了，应用内行为一条没动。

**1. 热窗口：把系统的事件合并窗口临时压到 50ms**
`notificationTimeout` 原来写死在 xml 里 300ms（省电），代价是跳过按钮出现后最多晚
300ms 才被投递。现在 App 真的切到前台时 `setServiceInfo` 临时压到 50ms，4 秒后还原成
xml 里的原值（`onServiceConnected` 读出来存 `baseNotifTimeout`，读不到按 300 算）。
只在切换点调两次，常驻开销不变。服务被销毁时 `onDestroy` 也会还原，不会把 50ms 留给下一次。

**2. 主动扫描：不再等事件自己来**
新增每 120ms 一次的自取 root 扫描，跑满 4 秒或点中即停。这一条治的是「按钮明明在屏幕上
却没有跳过」——广告 SDK 的跳过按钮出现时不一定发内容变化事件，纯事件驱动整段是瞎的。
为此把 `handleEvent` 里从「刷新扫描器」到「点击 + 记 pending」整段抽成 `scanAndAct`，
事件路径和主动路径共用，主动路径不必伪造 AccessibilityEvent。

**3. 扫描总预算 40 次**
事件路径（80ms 节流）和主动路径（120ms 节拍）叠起来会互相挤占主线程，统一在
`scanAndAct` 入口计数：`HOT_MAX_SCANS=40` 用完就退窗。单次扫描实测 15~25ms，
40 次约 1 秒 CPU，摊在 4 秒里可接受；没有这个闸，狂发事件的 App 会让人明显觉得卡。

**4. 热窗口内放宽节流**
`THROTTLE_MS` 300→80、`CONTENT_THROTTLE_MS` 600→120，仅在热窗口内生效，
窗口外仍是 300/600，省电指标不变。

**5. 右上角启发式（新的 `core/CornerSkipFinder.kt`）**
有些开屏的跳过按钮既没文字也没有 skip 类 id（SDK 自绘图标、或只有倒计时数字）。
加了一条「靠位置猜」的规则，判据收得很紧：必须在开屏窗口内、真的可点击、
面积占屏 0.15%~3.5%、宽高比 0.5~4.5、中心在宽 72% 右侧且高 22% 上方、
不压状态栏、文案 ≤8 字、排除「更多/菜单/搜索/分享/设置/登录」等语义。
命中用虚拟规则 `CORNER_RULE`（冷却 3 秒、每 App 每次切前台最多 1 次）。
核验阶段单独用同一个启发式复核——否则它不在任何扫描器规则集里，
`findUserTargetInAnyWindow` 永远返回 null，等于「点完就记账」，点错了也照记成功。

**顺带修的两处**
- 重复切 App 时旧主动扫描任务没被移除，会和新链叠成两条 —— `enterHotWindow` 先 removeCallbacks。
- `exitHotWindow` 没清 `hotOpenedAt`，窗口外点中时会打印一个假的耗时。

**踩坑记录**
- 主动扫描与事件路径共用同一份 `hotScanCount`，一开始在 `scheduleActiveScan` 和
  `scanAndAct` 各加了一次，等于预算砍半；统一收到 `scanAndAct` 入口。

## 0.17.29 - 2026-11-01 · 诊断落盘 + 规则记账 + 开屏判定补两处硬缺口

### 背景：一次对照实验

拿李跳跳 2023 年的 AllRules.json（214 包 521 条）做了一轮实测：转成 SkipAd 规则格式导入
（38 条，覆盖本机已装的 14 个包），冷启动微博/京东/淘宝/高德/哔哩哔哩各一次。

- 内置词开启 + 38 条导入规则：命中 2 次（微博、哔哩哔哩）
- 关掉内置词、只留 38 条导入规则：**0 次命中**

同时用 `aapt2 dump resources` 静态比对：这批规则引用的 19 个 viewId 里 16 个仍在当前
APK 资源表中（84%）。**id 还在，运行时一次都不生效** —— 名字留着不等于那个弹窗还会出现，
更不等于它出现在你以为的位置。

两个结论直接写进了这一版：开屏成败全压在内置规则上，所以内置规则漏一类就是整类漏掉；
而规则库最大的问题不是「写得不全」，是「不知道哪条已经死了」。

### 1. 引擎诊断落盘（EngineTrace）

**根因**：诊断记录只在内存（400 条），进程结束即清。而上一次实测就死在这：
读它必须先 dump 界面，dump 必然抢走无障碍通道、让服务重建实例，内存记录在看见之前
就没了 —— 工具链自己把自己锁死。

**改法**：`EngineTrace.init(context)` 建 `filesDir/engine/`，每条记录同时 append 到
`N.log`（单文件 300 行，轮转，保留 3 份）。`exportText()` 拼上「落盘三份 + 内存尾巴」，
维护页新增「导出日志」按 text/plain 分享；「清空」拆成「只清内存 / 连文件一起清」。

**为什么每条 flush 而不缓冲**：一条几十字节、只追加，代价是一次 write 系统调用。
无障碍回调里本来就有统计库的磁盘写入，多这一笔不改变量级；而缓冲攒着，进程被杀就丢了
最后几十行 —— 恰恰是最需要的那几十行。写失败一律吞掉并退回纯内存模式。

### 2. 规则记账（lastHitAt / hitCount / lastEvidence）

`SkipAppRule` 加三个字段，落在 rules.json 里。命中时 `recordRuleHit` 记一次，
证据形如 `ImageView 240x96 「跳过」` —— 用来事后区分「点对了关闭钮」和
「点到了一段含关键字的正文」，后者在记账里长得一模一样，只有看形状分得出来。

规则列表每条下面多一行：`3 天前命中过 · 共 7 次 · 上次点的是 ImageView 240x96 「跳过」`；
从未命中的显示 `从未命中（建了 92 天）`，超过 30 天转警示色。**不自动删**，判死权留给人。
新建不满 7 天的不显示，否则新用户一进列表满屏可疑。

**为什么延迟 5 秒合并写盘**：一次跳转会连来好几个事件，每条都 read+write 整个 rules.json
等于每次开屏都序列化一遍几百条规则。攒在 `ConcurrentHashMap`，5 秒后一次 flush，
服务 `onDestroy` 再补一次。flush 用 `bump=false` —— 记账不改匹配条件，不该让服务重建扫描器
（重建要重编正则，还会打断当前窗口的冷却）；但写完必须同步更新内存缓存，否则下一次
flush 会拿着旧 hitCount 再写一遍，累加就丢了。

### 3. 未命中原因进日志

以前只在 `verbose` 下记 `scan ... reject=...`，而 verbose 默认关着，于是
「规则为什么没生效」在真机上永远没有答案。现在只要 `lastDebug` 里有明确拒绝理由
（`reject=` / `EXCLUDE`）就记一条 `miss <pkg> ...`，同包 3 秒最多一条防刷屏。

### 4. SDK 关闭钮白名单（新规则 ad-sdk-viewid）

**依据**：原来只认 viewId 含 `skip`。拿 382 个去重的真实控件名测，`skip` 只覆盖 2 个
（1%），而 `csj_btn_close` / `topon_btn_close` / `gdt_btn_close` / `csj_ad_logo`
这类聚合 SDK 的关闭钮一个都不中 —— 等于把 TopOn、优量汇、穿山甲非 splash 的开屏全放过。

新增前缀组：`tt_splash_skip` / `csj_btn_close` / `csj_ad_logo` / `topon_` / `ksad_skip` /
`gdt_` / `hiad_`。命中走 viewId 通道，免文本与位置闸。

**误伤面**：`btn_close`、`close_button`、`iv_close` 这类通用命名**不**在白名单里，
实测不命中，只有带 SDK 前缀的才放行。

### 5. 倒计时数字独立成条（新规则 splash-countdown-num）

纯数字 `^\s*\d{1,2}\s*(s|S|秒)?\s*$` 单看没有判别力：楼层号、价格、消息数都能中。
但也不能并进 `splash-countdown-regex` —— 那条能匹配任意位置的「skip 5s」，共用 zone
会让按钮挪到屏幕下方就全废。

所以单独一条，两道约束：**zone 限制在右上带**（横 40%~100%、纵 0~45%），
**neighborHints 要求自身/父/兄弟节点里有「跳过/关闭/skip」**（向上最多看两层，
再往上就是整张广告图，那里的文字和这个数字没有判别关系）。

### 6. 验证与已知边界

- 括号/符号/布局三组静态自检通过（7 个文件、28 项符号、3 个控件 ID）
- viewId 白名单 11 条用例：4 条新增覆盖，无误伤
- 首尾闸 8 条用例与 0.17.28 行为一致
- 倒计时 5 个场景：右上+邻居命中，无邻居/中央不命中
- **已知边界**：楼层号「3」若既在右上带、旁边又恰好有「跳过」二字，仍会命中。
  位置闸 + 面积闸 + 4 秒开屏窗口是仅剩的三道防线，但都不是硬保证。
- **未能验证**：本机无 JDK（只有 JRE），改动未编译、未装机、未跑真机回归。
  构建与真机验证待办。

**影响面**：内置规则从 3 条变 5 条，只在开屏窗口内生效；用户规则、快照、统计、
备份格式全部不变（新增字段有默认值，旧 rules.json 照常读）。

## 0.17.28 - 2026-11-01 · 内置词不再点掉「含跳过二字的正文/标题」

用户报「TeleAgent 没有广告，为什么统计里有一条跳过记录」。查实证：TeleAgent 侧边栏
有一条会话标题叫「广告跳过项目」（就是做本项目的那个对话），被内置词表当开屏按钮点了。

**根因**：splash-common-text 的关键词「跳过」是包含匹配，命中后长度闸是
「命中词长度 + TEXT_SLACK(8)」= 10 字，6 字的「广告跳过项目」顺利过关；负向词只有
教程/引导/新手，拦不住；位置闸又只拒屏幕中央（cy 20%~80%），条目被滚到上方就放行。
点击后侧边栏收起、目标文字消失，erifySkipOnce 判定成功，于是记账。
复现留证：同界面两次扫描都是 
o-match nodes=37，因为该条目在 y=531~663
（占屏 22.9%）正好落进中央区被拦 —— 说明位置闸是唯一防线，且只有 20% 这个硬边界。

**改法**：给 SkipRule 加 strictText，内置通用词置 true：关键词必须落在文本
**开头或结尾**（首尾标点先裁掉）。用户自己写的词不受影响，仍是包含匹配 —— 他写
「放弃福利」就是要那一段出现在控件里。正则规则与 viewId 规则不动。

**为什么没收紧长度闸**：TEXT_SLACK=8 是当初为「跳过广告，进入APP」（10 字）这类
带引导语的真实按钮留的余量，降到 4 会让上限变 6 字、误杀这种按钮。首尾约束已经
把「关键字夹在中间」的长句全部排除，长度闸不用动。

**验证**：12 条用例全过 —— 广告跳过项目 / 广告跳过项目,运行中 / 怎么跳过这一步 拒；
跳过 / 跳过广告 / 跳过 5s / 5 秒后跳过 / 跳过广告，进入APP / 跳过。/ [跳过] / Skip 5s 过；
同一条文字在 strictText=false 时仍命中（用户词行为不变）。

**影响面**：只影响内置三条规则里的文本那条。已建的用户规则、viewId 规则、
倒计时正则规则行为不变。

## 0.17.27 - 2026-11-01 · 内存/省电专项：堵泄漏、砍存储、少唤醒

一次「内存占用 + 常驻省电」的整体检查，量了真机数据（后台纯服务 PSS 57MB、前台 88MB，
抓完快照内存回落无泄漏），改的是查出来的七处加一个顺带。

**1. 截图回调没有异常兜底，失败时 HardwareBuffer 不关（真泄漏）**
`TakeScreenshotCallback.onSuccess` 里 `wrapHardwareBuffer` / `copy` 任何一步抛异常，
后面的 `hardwareBuffer.close()` 就执行不到 —— 一张全屏 buffer 是十几 MB native 内存。
0.17.25 补崩溃兜底时补了广播、延迟任务、核验、抓取，唯独漏了这个系统回调。
现在解码包 `try`、关闭放 `finally`、`onResult` 单独包一层（它内部还有存盘转码整套流程）。
失败会退化成 `onResult(null)`，走"只存节点树不存截图"的既有分支。

**2. CaptureBubble 持有已销毁的 Activity**
`CaptureBubble` 是进程级单例，`RulesActivity` 在 onResume 里把 `onClick` 赋成捕获 this 的
lambda，退出页面没有清 —— 单例会一直攥着那个 Activity 直到下次被覆盖。
现在 `onDestroy` 把回调改指回服务实例：既释放 Activity，又不会让还挂在屏幕上的悬浮钮变哑巴。

**3. 快照从 PNG 改存 WebP**
`compress(CompressFormat.PNG, 90, …)` 里的 quality 对 PNG 完全无效，等于每张全尺寸无损图
（1220×2712 约 1.5~4MB），30 份上限下最坏能吃到上百 MB。改成 WebP 质量 90
（API 30+ 用 `WEBP_LOSSY`，26~29 用已废弃的 `WEBP`），体积约为原来的 1/5。
文件名 `screen.webp`；`loadScreen` 两种后缀都认，旧快照不迁移、照常能看。

**4. 统计表只在打开 App 时才清理**
`StatsDb.prune(KEEP_EVENTS=1000)` 原来只有 `MainActivity` 调，用户装完不再打开 App
的话表就只增不减，"保留最近 1000 条"的设计没落地。改成每写入 200 条顺手 prune 一次
（调用方本来就是后台 IO 线程，不需要额外加锁）。

**5. 「数据与维护」看不到快照占用**
原来只显示内存和数据库大小，而快照恰恰是唯一可能吃掉几十上百 MB 的项。
新增 `SnapshotStore.totalSizeBytes`，那行改成「内存 X MB · 数据库 Y KB · 快照 Z MB」。

**6. 内容变化事件的系统合并窗口从 100ms 放宽到 300ms**
`notificationTimeout` 决定系统把同类型事件合并多久再投递。100ms 时信息流类应用
每秒几十个内容变化几乎全量投递，是常驻耗电的大头；300ms 把回调压到约 1/3，
代价是开屏按钮最多晚 300ms 开始处理（开屏倒计时通常 3~5 秒，不影响点中）。
服务内部 600ms 的内容变化节流照旧。

**7. `RuleStore.version()` 每次事件都过一次 SharedPreferences 锁**
类里 `@Volatile ver` 明明维护着同一个值，`version()` 却没用它。改成先读内存，
`ver==0`（还没读过盘）才回落到 SharedPreferences。

**8. 顺带修一个静默失效**：`isRunningNow` 在服务实例为空时查
`getEnabledAccessibilityServiceList`，而那个列表是**配置态**——服务崩溃后被系统标记为
不可用、不再自动绑定时，配置里仍写着启用，于是永远判成"运行中"，永不复活。
改成看「最近真的连上过没有」：`lastConnectedAt` 在 10 秒宽限期内算运行中（覆盖重绑过渡期），
超期即认定掉线交给复活逻辑。

**版本** 0.17.27 / versionCode 99。

## 0.17.26 - 2026-11-01 · 规则按 App 分组收起；点选不再让人在五种定位方式里选

两条都是"界面在替用户做判断"的收尾，没动引擎匹配逻辑。

**1. 规则列表和快照列表按 App 分组，默认收起**
以前是扁平列表，一条规则占三行（标题、匹配条件、页面范围）+ 一行操作，
十几条规则要滚好几屏，想找某个 App 的只能翻。现在按包名分组，组头一行
（图标 + App 名 + 「N 条」 + 折叠箭头），默认全部收起 —— 8 个 App 只占 8 行。

展开/收起用「组内容容器切 visibility」，不是「重建整个列表」：重建会把 ScrollView
的滚动位置顶回顶部，点一下跳一下，没法用。

新建规则后要能看见自己刚加的东西，所以生成成功时往 `rules_ui` 写一个
`expand_pkg`，规则页读到就展开那一组并清掉标记。这个状态是纯界面偏好，
丢了不影响任何功能。

快照列表用同一套分组（同样的问题：5 份就要滚），单位显示「份」，
分组 key 加了 `snap:` 前缀，免得和同名 App 的规则组互相顶掉。

**2. 生成规则不再让用户选「用哪种方式找这个按钮」**
以前点完节点弹五个选项：按文字 / 按编号 / 按层级 / 按屏幕位置 / 挨着某元素。
这等于让人判断"这个按钮有没有 id、结构路径可不可用"——这些信息在界面上
根本看不见，用户只能猜，"最稳 / 易失效 / 最盲"这种标注只会增加焦虑。

改的依据是引擎的实际行为：`NodeScanner.firstMatch` 里文字和编号是 **或** 的关系
（先比文字再比编号，任一命中即算）。既然能同时存，就不必二选一。现在的规则：

- **有文字或描述** → 直接问关键词，同时把 `viewId` 一起存上。广告改版换了文案
  但编号没变能救回来，编号变了文字还兜着
- **没文字有编号** → 直接存，不问
- **纯图标（都没有）** → 才问一次「旁边有没有字」：
  - 有 → 从这一页的文字里挑一个作锚点，偏移自动算（`useAnchor`）
  - 没有 → 按当前屏幕比例记一个点
  - 「按结构位置记」保留但降到第三项，标注「进阶，改版就失效」，不进主流程

**3. 删掉 `askRelative`：手填 dp 偏移等于让用户抄提示**
原来选「挨着某个元素点」会让人填「往右多少, 往下多少」，单位是 dp，
示例写着 0, 0 —— 没人知道那是什么，于是大家都填 0,0。
现在改成选一个锚点元素，两端矩形一减就是偏移，与
`SkipAccessibilityService.resolvePoint` 的算法对齐（落点 = 锚点中心X + dx、锚点底边Y + dy）。

**坑**：`edit` 工具改 `RulesActivity.kt` 时把整个文件写成了 CRLF，git 立刻报警
（working copy of ... CRLF will be replaced by LF）。`.kt` 一律 LF，改完要复核。

**未验证**：分组渲染和新的点选流程只过了括号自检，真正的界面效果和命中行为
要装到机器上点一遍才算数。

**版本** 0.17.26 / versionCode 98。

## 0.17.25 - 2026-11-01 · 补崩溃兜底、把引擎痕迹搬进 App、位置证据认方向

这一轮是「整体审视」的产物，不是修用户报的 bug。逐项都有代码依据，不是猜的。

**1. 异常兜底只做了一个入口，另外几条异步路径全裸奔**
`onAccessibilityEvent` 外面一直有 `try/catch Throwable`，但同一进程里还有几条异步路径没人接：
广播 `onReceive` 直接调 `takeSnapshot()`、`schedulePointTaps` 的 `postDelayed` 四拍、
`captureNow` 的三处延迟调度、`bubbleClicked` 里恢复悬浮窗的延迟任务。
`Handler.postDelayed` 的 runnable 和 `BroadcastReceiver.onReceive` 抛出的异常都会直接带走整个进程，
而进程一死无障碍服务跟着掉线 —— 用户看到的就是「跳着跳着不跳了」。
现在这几处全部包住并记 `traceW`：`snapshot-fail` / `point-fail` / `capture-fail` /
`verify-fail` / `bubble-restore-fail`。`verifySkip` 和 `captureNow` 用「外层包一层 + 内部加 Unsafe 后缀」
的写法，避免给几十行函数整段重排缩进。

**2. 引擎诊断搬进 App：`EngineTrace`**
`takeSnapshot` 之外的引擎诊断原本只写 logcat。实测一台 Android 17 设备上
`adb logcat -g` 显示每个缓冲区都是 `0 B readable` —— 日志系统整个被关掉，
那种机器上一旦「该跳没跳」，外部完全无法取证。
新增 `core/EngineTrace.kt`：进程内环形缓冲 400 条，带毫秒时间戳，线程安全。
服务的日志统一走 `traceV/traceD/traceI/traceW`（先写 EngineTrace 再写 logcat），
覆盖窗口切换、开屏窗口开合、扫描结果、命中、冷却拒绝、点击、核验、抓快照全过程。
界面在「设置 → 数据与维护 → 引擎诊断」：查看（时间倒序）、复制全部、清空。
只在内存里，进程结束即消失 —— 要回答的是「刚才那一下为什么没跳」，不是跨重启审计。

**3. zone 记录屏幕方向（`zoneLand`）**
0.17.24 的 zone 是四边占屏比例，而比例只在同一屏幕方向下可比：竖屏记的按钮在右上
（宽 85%–98%、高 40%–53%），横屏回放换算出来是宽 39%–46%、高 87%–98%，
拿旧比例去校验会让整条规则静默失配 —— 界面仍显示「已启用」，实际一次都不命中。
`SkipAppRule` 新增 `zoneLand`，保存时按快照的 `screenW > screenH` 决定；
`RuleStore.zoneFor` 在回放时比对当前方向，不一致就**放弃这一层约束**（文字匹配照常生效），
并在 EngineTrace 留一条 `zone-skip` 说明原因。
旧规则没有这个字段，按「没有证据说它错」处理，沿用原行为，避免升级本身变成行为回归。

**4. 韩语关键词拼错**
`건너떄기` → `건너뛰기`。第三个字符是 `떄`(U+B584) 而不是 `뛰`(U+B6B0)，
韩语界面永远匹配不到；`docs/design.md` 里写的本来是对的，代码里错了。

**5. 文档补齐**
`docs/design.md` 里程碑表停在 M1.8，M2/M3 实际早就做完却空着；新增「§8 当前已知缺口」，
按会不会咬人排序记下规则记账、测试、诊断覆盖、zone 分辨率适应、大类拆分五条。
README 之前只有致谢，补齐「它做什么 / 怎么用（含 Android 14+ 受限设置那条）/ 已知边界」。

**6. `app/build.gradle` 的注释被写成问号**
文件本身是 UTF-8 无 BOM，但 7 处中文注释已经变成 `?`（早前某次写入用了错误编码，
内容不可恢复）。按代码实际语义重写了这 7 条注释。

**坑**：`.kt` 文件用裸 LF，`Get-Content` 按 CRLF 分行会把行数算少（主服务 1286 vs 实际 1455）。
统计行数要在 Python 里 `splitlines()`。

**版本** 0.17.25 / versionCode 97。

## 0.17.24 - 2026-11-01 · 把「闸」换成「证据」：文字规则按位置校验、长按不再直接点

这一版不是加闸，是把一个错误的抽象换掉。前三天的做法是「发现一次误点加一道闸」，
而闸本身会误杀——0.17.22 里文字规则踩位置闸就是被自己的闸弄死的。

**1. 文字规则改成「按用户点选的位置校验」，取代「屏幕正中一律算正文」**
`SkipAppRule` 新增 `zoneL/T/R/B`（四边占屏幕比例，取该节点在快照里的矩形）。
`SkipRule.zone` 一路传到 `NodeScanner`：命中节点与记录位置的相交面积 ≥ 较小者的 25% 才动手。
效果是两头都变好——屏幕中央的真按钮能点了（以前被当成正文直接拒），页面别处出现同一串字点不动了。
容差横向 8%、纵向 12%：纵向大是因为规则存的是抓取时的全屏比例，回放比的是不含导航栏的可用高度，
两者差约 9%，容差不够会把整条规则判死。比较对象是**命中节点自己**的矩形，不是可点击祖先：
跳过按钮常是「全宽横栏里靠右的两个字」，用祖先矩形比会被判在外面。
只给文字规则加位置约束——viewId 和结构路径已经精确指向控件，再加位置反而会在布局微调后把规则判死。

**2. 长按悬浮钮不再直接执行坐标点击，改成两项菜单**
以前按住 600ms 就在别人界面上按坐标点一下，手慢一点的点按也算长按，点错了不可撤销。
现在长按只弹菜单：「抓快照 / 点坐标」，点哪个才执行哪个，5 秒不选自动收起，展开时不能拖动。
这一条把「靠时长猜意图」换成了「明确选择」。

**3. 内置词表加冷却与次数上限**
`ad-skip-viewid` / `splash-common-text` / `splash-countdown-regex` 之前 `cooldownMs=0`、`maxCount=0`，
一个 4 秒窗口里能把页面上所有像跳过的控件挨个点一遍，第二下落在已经跳走的页面上。
现在间隔 1.2 秒、单页面最多两次。

**4. 备份补上引擎开关**
之前只备份规则/关键字/快照，换机恢复后「内置默认词」开关悄悄变回默认开。现在多一个 `engine.json`
（内置词开关 + 悬浮窗开关），恢复时一并应用并计入「设置 N 项」。

**5. 快照通知渠道提到 DEFAULT**
旧渠道建成了 `IMPORTANCE_LOW`，折叠时连 action 按钮都不显示，抓快照这条唯一不装悬浮窗的入口
等于被藏起来。渠道重要性创建后改不了，只能换新 id（`snapshot_v2`）并删掉旧渠道；声音显式关掉。

**坑**：`CaptureBubble` 里被覆盖的那次编辑留下了 `{ {` 双大括号，`check_kt.py` 当场报 unclosed，
没进 CI。

**版本** 0.17.24 / versionCode 96。

## 0.17.23 - 2026-11-01 · 最近记录页主线程查 200 次包名、快照列表会留半截目录

**1. 「最近记录」最多 200 行，每行的应用名和图标都在主线程查**
`AppLabels.get` 是 `PackageManager` 跨进程查询，而且内部缓存只留 30 个 —— 行数一多就边淘汰边查，等于每行都查一次，进页面会卡住好几秒。改成在已有的后台线程里先把 200 行的名称/图标取好，再切主线程铺 View。

**2. 快照保存到一半被杀，列表里会留一行打不开的空快照**
目录存在、`meta.json` 不存在，`loadMeta` 返回 null → 标题空、0 节点，点进去 Activity 直接 finish，看着像坏了。`snapshotList` 现在只列带 `meta.json` 的目录；`prune` 改用原始目录列表，半截目录照样会被清理，不会一直占着。

**版本** 0.17.23 / versionCode 95。

## 0.17.22 - 2026-11-01 · 第二轮走查：坐标规则在兜底路径上不执行、文字规则踩位置闸不自知

接着 0.17.21 又过了一遍剩下的文件（统计库、最近记录、保活三件套、悬浮钮、玻璃栏、备份、资源格式串）。

**1. 坐标规则只挂在窗口切换事件上，不走窗口事件的应用一次都不执行**
`schedulePointTaps` 只在 `WINDOW_STATE_CHANGED` 分支里调用，而「内容变化兜底」这条路径（计算器这类启动不发 WSC 的应用）只开窗、不排点按。现在兜底开窗时一并排。
已知仍有限：不走 WSC 的应用，`lastActivityClass` 拿不到页面名，所以**限定页面的**坐标规则在它们身上匹配不上，只有「整个 App」范围的规则能生效。

**2. 文字规则选中页面正中的按钮会静默失效**
`nodeRulesAsScannerRules` 生成的规则没开 `allowCenter`，而位置闸会跳过屏幕中央 30%–70% × 20%–80% 区域（那里多半是正文）。用户从快照里点的按钮若正好在中央，规则保存成功、运行时一条都不触发，日志里只有一行 reject，用户只会觉得「坏了」。
这次**不改行为**（session 级规则放开位置闸，误点风险比关键词大得多，关键词只在 4 秒开屏窗里跑），改成**保存前当面说清**：预览里检测命中节点是否落在中央区，命中就提示「会被当成正文跳过，请改用按编号或按层级找」。

**3. `viewId` 转小写用了默认 Locale**
`r.viewId?.lowercase()` 在土耳其语等区域会把 `I` 变成 `ı`，规则里的 `SKIP` 与运行时按 `Locale.ROOT` 归一化的 `skip` 对不上，规则静默失效。改成 `Locale.ROOT`。

**本轮复核过、确认没问题的**：所有带占位符的字符串与调用参数一一对应（不会 `MissingFormatArgumentException`）；`FileProvider` 路径覆盖 `external-files` 与内部 `backup/`；备份恢复的 zip 路径遍历有拦截；`minSdk 26` 与 `getPendingJob` / `TYPE_APPLICATION_OVERLAY` / `takeScreenshot`（30+ 已判版本）都对得上；统计入库、快照落盘、诊断树写文件全在单线程 IO 上，主线程只做节点读取。

**版本** 0.17.22 / versionCode 94。

## 0.17.21 - 2026-11-01 · 「内容变化兜底」把 App 内换页当成切 App，开屏窗反复重开

真机复现（0.17.20 的 `wsc` / `wcc-switch` 日志）：

```
14:27:14.250 wcc-switch com.android.settings prev=com.miui.home
14:27:14.251 splash-window com.android.settings open
14:27:14.313 wsc com.android.settings prev=com.android.settings fresh=false
```

`WINDOW_CONTENT_CHANGED` 比 `WINDOW_STATE_CHANGED` **早到 60ms**。兜底分支判「切 App」用的是
`事件包名 != lastShownPkg`，此刻 `lastShownPkg` 还是桌面 → 直接开了 4 秒开屏窗。同一个机制在
App 内部换页（点搜索框、弹面板）也会触发，因为只要 `lastShownPkg` 滞后一拍，下一次内容变化就是
一次「切换」。开屏窗一开，词表就在非开屏页面上跑一遍——正是 0.17.0 要消灭的那类风险。

**修法**：兜底路径加一分钟额度（`SPLASH_FALLBACK_GAP_MS = 60s`），同一 App 只补一次。
这条路径本来只用来接住「启动不发窗口切换事件」的应用（计算器这类），冷启动一次就够；
真正的切 App 由 `WINDOW_STATE_CHANGED` 走精确路径，不受影响。代价是：不发窗口事件的应用
在一分钟内二次启动拿不到开屏窗（漏跳，不误点）。

**顺带留下两条 V 级诊断**：`wsc <pkg> prev= fresh= cls=` 与 `wcc-switch <pkg> prev=`，
排查「开屏窗为什么开了/没开」时直接看这两行。

**版本** 0.17.21 / versionCode 93。

## 0.17.19 - 2026-11-01 · 静态走查 9 处，含「开屏只生效第一次」和「输入法让开屏窗重开」

用户要求「检查完善是否还有 bug」，这一版只修代码，不加功能。按「会让功能失效 / 会产生误点」筛，其余没动。

**1. 单 Activity 应用第二次冷启动，跳过按钮再也点不动（最严重）**
`clickedRects`（本页已点过的控件矩形）只在 `onPageChanged` 里清，而它按 Activity 类名判换页。微博、淘宝这类「开屏页和主界面同一个 Activity」的应用，第二次冷启动时类名没变 → 提前 return → 记录一直留着 → 同一个按钮被当成 `match-dup` 直接放过。服务不重启就永远点不动。
修法：真的切到某个 App 时（`freshSwitch`）调 `onAppSwitched()` 清空；只归零次数上限，**不动冷却时间**（切出去看一眼通知栏再回来，不该立刻又获得一次点击机会）。

**2. 输入法窗口污染「切到了哪个 App」→ 开屏窗在聊天页重开**
`WINDOW_STATE_CHANGED` 里输入法、系统权限弹窗都会发自己的包名，被当成「用户切到了这个包」。于是：聊天页弹键盘 → `lastShownPkg` 变成输入法 → 键盘收起后 App 的下一个事件又被算成「刚切进来」→ 开屏 4 秒窗口重开 → 词表在聊天页跑一遍。这正是 0.17.0 删掉启发式通道要避免的。
修法：`countsAsForeground()`，只有桌面和「有启动图标的应用」才算切 App 目标（输入法、权限弹窗都没有启动图标）。结果按包名缓存。

**3. 同一页只能有一条坐标/层级规则**
`RuleStore.add` 的去重键只有 app/kind/viewId/textContains/activity，而坐标规则和层级规则这几个字段全是空的 → 在同一页建第二条时被当成重复，把前一条覆盖掉。
修法：`sameMatcher()` 补上 nodePath、锚点、偏移、dp 落点、比例落点。

**4. 坐标规则与长按悬浮钮在 root 为 null 的机器上完全不触发**
主扫描链路 0.17.4 就有了 `activeWindowRoot` 兜底，但 `schedulePointTaps` 和 `bubbleLongClicked` 仍只用 `rootInActiveWindow`。
修法：新增 `currentRootOf(pkg)`，两处统一走它。

**5. 排除词只拒了一个节点，没「整屏放弃」**
界面上写的是「排除词命中就整屏放弃」，代码里只是把这个节点 `continue` 掉，接着扫下一个。
修法：命中排除词立即 `return null`（`EXCLUDE ... 整屏放弃`）。方向是「宁可少跳」。

**6. 路径规则的核验永远算成功**
`findUserTargetInAnyWindow` 的扫描器不含路径规则（`nodeRulesAsScannerRules` 把它们排除了），所以路径规则点完去核验，永远拿不到节点 → 每次都记「已点掉」，`maxRetry=1` 的补刀从来没发生过。
修法：`PendingSkip` 带上 `path`，核验时按路径本身复核；同时 `findByPathAnyWindow` 优先用抓取时记录的 `nodeWinId` 那个窗口（主窗口和浮层窗口路径前缀常常一样）。

**7. 核验时可能拿新页面的规则去补刀**
点完跳到新页面后，`userScanner` 已换成新页面的规则，拿它去核验会命中一个新目标然后手势补刀——跨页误点。
修法：`PendingSkip` 带 `ruleId`，核验只认触发这次动作的那条规则。

**8. 规则文件每个事件都读一次盘**
`pathRules` / `nodeRulesAsScannerRules` 在无障碍回调里每个事件都调 `RuleStore.read()`（读盘 + 解析 JSON），信息流一滑就是主线程反复卡顿。
修法：按 `version` 失效的内存缓存；每次 `write` 都会自增版本，失效是精确的。

**9. 另外两处**
- `NodeScanner` 的正则改成 `runCatching` 编译：写错一条不会让整组规则失效（以前 `Regex()` 在构造时抛异常，扫描器永远建不起来）。
- 快照预览里锚点落点把 dp 当 px 加（`往右 130` 显示成 130px）；参照物 `0, 0` 的说明与实际落点（锚点下边缘正中间）不符。

**新增一行诊断**：`splash-window <pkg> open/closed`，只在翻转时打（V 级）。排查「为什么没触发」第一件事就是看这一刻窗口是开的还是关的。

**没动的（已知边界）**
- 用户自建的文字规则仍受位置闸约束（中央区域不点）。这是「宁可少跳」的取舍，不放开。
- 内置词表里 `skip` viewId 那条 `maxCount=0`，只靠 `clickedRects` 去重；开屏 4 秒内最多点到不同的 skip 控件。
- 长按悬浮钮 600ms 即触发坐标规则，慢一点的点按会被判成长按。

**版本** 0.17.19 / versionCode 91。

## 0.17.18 - 2026-11-01 · 快照点选与规则列表全部改成白话说

**起因**：用户反馈「文字描述功能不易懂」——界面上是控件 ID / 结构路径 / 锚点 / dp 这类词，跳过广告的人不需要懂这些。

**五个选项（快照点选 → 生成跳过规则）改成按“你看到的样子”选**
| 原来 | 现在 |
|---|---|
| 按文字 | 按文字：按钮上写着「跳过」这类字 |
| 按控件 ID | 按编号：没字，但有一串 id（最稳） |
| 按结构路径（图标按钮推荐） | 按层级找：叉号没字没 id（易失效） |
| 按坐标（屏幕比例） | 按屏幕位置：整页读不到控件（最盲） |
| 相对此控件（推荐无文字按钮） | 挨着某个元素点：叉号旁边有文字 |

顺序也调了：按文字 → 按编号 → 挨着某元素点 → 按层级 → 按屏幕位置（稳定度递减）。

**修掉一个真 bug（0.17.16）**：`AlertDialog` 里 `setMessage` 和 `setItems` 同时用会互斥，实测选项列表被说明文字顶掉，对话框里只剩一段话、**根本没法选**——也就是说改文案之前，这个对话框本身就已经坏了。去掉 setMessage，把提示并进选项文字。

**其余文案**
- 节点行：`文本「」/描述「」/id=xxx/(无文本)/⬅可点击` → `文字「」/说明「」/编号 close/(没有文字)/⬅能点`。
- 规则类型：`节点点击 / 坐标点击` → `找按钮 / 点位置`。
- 规则摘要：`id=xxx / 文本=xxx / 路径=1/2 / 动作=点击 / 冷却1000ms` → `按编号 xxx / 文字里包含「xxx」/ 按层级 1/2 / 动作：点一下 / 间隔 1.0 秒`。
- 动作名：`点击 / 返回键 / 只匹配` → `点一下 / 按返回键 / 只看不动`。
- 范围：`范围：VisitorMainTabActivity` → `只在那一页动手`（类名对用户没意义，多规则靠匹配条件区分）。
- 对话框：`匹配文字` → `它上面写的哪几个字`；`相对此控件` → `选一个参照物，再填往哪边偏`（"锚点"→"参照物"，"dx, dy（dp）"→"往右 X、往下 Y，单位约一根手指宽"）。

**实测（Redmi / 0.17.18）**
- 对话框正常列出选项：`按编号：没字，但有一串 id（最稳）` / `挨着某个元素点：叉号旁边有文字` / `按层级找：叉号没字没 id（易失效）` / `按屏幕位置：整页读不到控件（最盲）`。
- 规则列表：`微博 · 点位置` / `挨着「close」点，偏移 0, 0 · 动作：点一下，等 900ms` / `只在那一页动手 · 间隔 1.0 秒`。

**版本** 0.17.18 / versionCode 90。

## 0.17.13 - 2026-11-01 · 修服务崩溃循环（用户报「淘宝抓不到快照」）

**现象**：在淘宝页点通知抓快照毫无反应，日志里只有 `PendingIntentRecordImpl: notifyGreeze ... systemui -> skipad`；`dumpsys accessibility` 显示 `Bound services:{}`、`Crashed services:{SkipAccessibilityService}`，`pidof` 为空——进程早就死了，通知是挂在栏里的残留。

**根因**（dropbox `data_app_crash`，0.17.12 连续 6 次）
```
java.lang.ArrayIndexOutOfBoundsException: length=3; index=3
  at android.internal.util.ArrayUtils.checkBounds(ArrayUtils.java:846)
  at android.util.LongArray.get(...)
  at AccessibilityNodeInfo.getChild(...)
  at SkipAccessibilityService.findByPath(...)
  at ...tryPathRule -> onAccessibilityEvent
```
`AccessibilityNodeInfo.getChild(i)` 在 `i >= childCount` 时**不返回 null**，而是在系统内部直接抛越界。用户给淘宝建的路径规则是 `2/2/1/0/8/0`，淘宝页面结构一变，某一层取 `getChild(8)` 就越界。

崩溃后果最麻烦：系统把服务记进 `crashed services` 并不再自动绑定，期间通知还挂着、点了没反应——看起来就像"这个 App 抓不到快照"。恢复后事件一来又崩（13:09:36→37、13:12:51→52，每次都换 PID），进入崩溃循环。

**修了什么**
1. `findByPath` 先读 `childCount` 再取子节点，`runCatching` 兜住跨进程读取。
2. `onAccessibilityEvent` 整体 try/catch（`handleEvent`）：**单次事件里的任何异常都不许把服务打死**。漏跳一个广告无所谓，服务死掉是整条链路停摆。

**实测**
- 装 0.17.13 后进程 29839 一直存活，`Bound services` 正常、`Crashed services` 空，dropbox 最后一条崩溃停在 13:16:47（旧版本）。
- 淘宝页点通知抓取：`capture attempt=0 candidates=1 pkg=com.taobao.taobao` → `snapshot saved nodes=102`。
- 同一页面扫描 `scan com.taobao.taobao 130ms: no-match nodes=157`，路径规则在跑且不再崩。

**版本** 0.17.13 / versionCode 85。

## 0.17.12 - 2026-11-01 · 删掉三处盲点；通知整条可点

**删除冷启动右上角盲点**
- 删 `CORNER_TAP_PKGS`（酷安 / 网易邮箱 / e 海）、`CORNER_TAP_DELAYS`、`scheduleCornerTaps()`、`adSignature()` 及 `AD_VIEWID_HINTS` / `AD_TEXT_HINTS` / `AD_SIGNATURE_SCAN_NODES` / `CORNER_X_RATIO` / `CORNER_Y_RATIO`。
- 这是最后一条「不来自快照/规则、按写死坐标点」的自动路径。删完之后引擎的动作只有三类来源：开屏窗口内的词表、快照生成的规则、用户点按手动执行。

**通知栏**
- 起因：用户反馈「文字太长，无法直接点击抓取快照」。实测 HyperOS 上该通知折叠时**不显示 action 按钮**（只有右侧展开箭头），所以只有按钮能点等于点不到。
- 改为 `setContentIntent(pi)`：整条通知点一下就抓快照；action 仍保留，并补上图标（原来 icon=0）。
- 正文 `snap_notif_text` 缩短为「点一下抓取当前页面」。
- 实测：点通知本体 → `capture attempt=0 candidates=1 pkg=com.android.settings` → `snapshot saved nodes=22`。

**版本** 0.17.12 / versionCode 84。

## 0.17.11 - 2026-11-01 · 开屏窗口收到 4 秒、内容节流 600ms、点掉即关窗

**背景**：用户反馈「接触到的开屏都是马上出现」，不需要为延迟出现的广告留 6 秒余量，反而该收紧，减少主界面暴露。

**改了什么**
1. `SPLASH_WINDOW_MS` 6000 → 4000（冷启动首帧常用 0.5–2 秒，4 秒有余量）。
2. `CONTENT_THROTTLE_MS` 900 → 600（单次扫描实测 4–77ms，600ms 一次撑得住）。
3. 新增 `splashClosedAt`：`verifySkip` 成功（目标消失、记一次跳过）时立刻关掉该 App 的开屏窗口，不等满 4 秒。判定条件加 `sinceSwitch > splashClosedAt[pkg]`，下次真的切到该 App 时 `lastStateChangeAt` 刷新，窗口自动重开。

**实测（Redmi / Android 15）**
| 场景 | 日志 |
|---|---|
| 设置冷启动、窗口内密集滑动 | `12:41:16.681 → 20.222` 连续 6 条 `scan`，间隔 0.68–0.9 秒（600ms 节流生效） |
| 同一页面，4 秒后滑动 | 零日志（窗口已关） |
| 冷启动命中搜索框 | `12:48:19.149 match HIT「搜索系统设置项」面积7%` → `12:48:20.028 verified` |
| 命中之后 | 剩余约 3 秒窗口内**零扫描**（点掉即关窗生效） |
| 微信 | `scan ... nodes=1`，零命中 |

**版本** 0.17.11 / versionCode 83。

## 0.17.10 - 2026-11-01 · 换页只重置次数上限，保留冷却

- `onPageChanged` 原来把该 App 的 `ruleState` 整条删掉，冷却随之失效。关键字点掉开屏后往往立刻跳到下一屏，那一屏若还有同一个词（App 名、标题），就会紧接着点第二下——实测 `com.xiaomi.account` 在 1 秒内被点两次。
- 改为只把 `count` 归零、保留 `lastAt`。实测第二次命中被推迟到 3.7 秒后（冷却 3 秒生效）。

## 0.17.9 - 2026-11-01 · 关键字规则 3 秒冷却

- 关键字规则（`kw:<pkg>`）设 `cooldownMs = 3000`：开屏点掉后进入的新页面上若还有同一个词，不设冷却会连点。

## 0.17.8 - 2026-11-01 · 用户手输关键字免位置闸

- 实测加点：命中词「K50」被位置闸拒掉（`「K50」在中央区域(cx=610,cy=767)`）。位置闸本来是防正文里提到关键字，但**用户手输的词就是他明确要点的东西**，而开屏按钮常在屏幕中央。
- `SkipRule` 加 `allowCenter`，用户词那条设 true；内置通用词保持 false，位置闸照旧。

## 0.17.7 - 2026-11-01 · 关键字入口接回开屏窗口通道 + 内置默认词开关

**恢复**
- 规则页「关键字」卡片回来了：按应用（或所有应用）填命中词 / 排除词，单条 ≤10 字、每类 ≤20 条。
- 新增「启用内置默认词」开关（`EnginePrefs`，默认开）。关掉之后开屏窗口只认用户手输的词；两侧都空则完全不扫。

**接入**
- `keywordScannerFor(pkg)`：内置默认词（开关控制）+ 该 App 的命中词合成一组扫描规则，排除词走 `NodeScanner` 新增的 `excludes` 参数（命中即拒，优先于命中词）。
- **只在开屏窗口内调用**——这是它不会在聊天页、信息流里动手的唯一保证。
- 缓存键 = 词表版本 | 内置开关 | 包名，改词或拨开关后下一次事件就重建，不用重启服务。

**实测**
| 场景 | 结果 |
|---|---|
| 加命中词「K50」+ 内置词开，从桌面进设置 | `HIT「K50」` → 点击 → `verified`（记一次跳过） |
| 关掉内置词，同一页面 | 完全没有扫描日志（无词可用 → 不建扫描器） |
| 重新打开 | 恢复 `scan ... no-match nodes=46` |
| 微信 | `nodes=1` 空树，零命中 |

**版本** 0.17.10 / versionCode 82。

## 0.17.6 - 2026-11-01 · 分层落地：开屏 6 秒窗 + 运行期只认快照规则（实测通过）

**链路为什么一直不通（本轮查清的三处真因，全部实测确认）**
1. **设置被误当桌面拉黑**：`findHomePackages()` 用 `queryIntentActivities(CATEGORY_HOME)`，而 AOSP 的 `com.android.settings.FallbackHome` 也声明了 CATEGORY_HOME，于是整个「设置」进了黑名单，规则在设置里一条都不生效且完全静默。改为 `resolveActivity(MATCH_DEFAULT_ONLY)` 只取默认桌面。
2. **`rootInActiveWindow` 在部分页面为 null**：窗口列表可读（抓快照走的就是这条路），主路径却直接 return。加 `activeWindowRoot(preferredPkg)` 兜底，按事件包名优先匹配。
3. **轻量页不发 WSC**：计算器这类应用启动只发内容变化事件，`lastStateChangeAt` 永远为空 → 开屏窗口打不开。改为非 WSC 事件里也做「切 App」判定（和 `lastShownPkg` 比，桌面/系统界面也算切换）。
4. 另修：从桌面点图标进入时 `freshSwitch` 曾用 `lastFgPkg` 比较，桌面在黑名单里不更新它，导致「切回同一 App」永远判不成，开屏窗口算不出来。改用独立的 `lastShownPkg`（含桌面）。

**分层规则（实测数据）**
- 开屏窗口 = App 真的切到前台那一刻起 6000ms。窗口内：用户规则优先，没命中再跑内置关键字。
- 窗口外：只跑快照生成的用户规则，没有规则一次节点遍历都不做。

| 场景 | 实测日志 |
|---|---|
| 计算器启动 0–3s | `chain ... splash=true` → `scan-none nodes=67`（内置在扫，无命中） |
| 计算器 9s 后点按 | `splash=false` → 无扫描，直接停 |
| 设置 8s 后滑动 | `splash=false` → `HIT「系统个性化」面积6%` → `match-only`（用户规则照常生效） |
| 设置启动 0–3s | 同一份规则在窗口内同样命中 |

**清理**：0.17.1–0.17.5 期间的 DEBUG-TEMP 日志（`ev`/`no-root`/`skip-pkg`/`chain`/`idle`/`scan-none`）全部删除，`scan` 恢复 V 级。

**版本** 0.17.6 / versionCode 78。

## 0.17.5 - 2026-11-01 · 无 WSC 时也判定切 App；窗口 root 兜底按事件包名匹配

- 见 0.17.6 条目第 3、2 条。

## 0.17.4 - 2026-11-01 · 修设置被误当桌面拉黑导致规则静默失效

- 见 0.17.6 条目第 1 条。

## 0.17.3 / 0.17.2 / 0.17.1 - 2026-11-01 · 链路定位的中间版本

- 0.17.1：按「开屏 6 秒窗」分层，恢复 `BuiltinRules`，加 `rootInActiveWindow` 兜底。
- 0.17.2：加链路诊断日志，修「从桌面切回 App 时开屏窗口算不出来」。
- 0.17.3：加 `no-root` / `skip-pkg` / `chain` 卡点日志，据此定位到设置被拉黑。

## 0.17.1 - 2026-11-01 · 开屏 6 秒窗 + 事件诊断（待实测）

**背景**：0.17.0 出厂后在真机上发现规则不触发——设置页有一条「蓝牙·全应用·只匹配」规则，界面显示正常，但引擎既没打 `scan` 也没打 `match`，整条链路安静失效。

**分层（按用户提出的思路）**
- 开屏窗口 = App **从别的 App 切到前台**的那一刻起 `SPLASH_WINDOW_MS = 6000`。用户实测开屏广告 2–5 秒，6 秒留余量；再多会盖住开屏页跳过去之后的主界面。
- 窗口内：用户规则优先，没命中再用内置关键字（`BuiltinRules` 恢复，三条：skip viewId / 多语言「跳过」/ 倒计时正则）。
- 窗口外：只认快照生成的用户规则，没有规则就一条都不扫。
- `lastStateChangeAt[pkg]` 改为**只在真的切到这个 App 时**打点：开屏页跳主界面会再来一个 WSC，若每次都刷新，主界面前 6 秒也会被当成开屏窗口，那正是误点来源。

**修链路（待日志确认）**
- `rootInActiveWindow ?: activeWindowRoot()`：部分 ROM 上 `rootInActiveWindow` 返回 null，而 `getWindows()` 里的窗口 root 可读（抓快照走的正是这条路）。没有这个兜底，规则链路会静默不工作。
- 加 DEBUG-TEMP 日志 `ev type=.. pkg=.. act=.. splash=..`（1 秒一条），定位事件投递与 root 可读性，**定位完成后删除**。

**版本** 0.17.1 / versionCode 73。

## 0.17.0 - 2026-11-01 · 撤掉两条启发式通道，改为只执行自建规则

**起因**：微信聊天窗口里出现误操作。查代码确认两条通道在聊天页都能命中：内置关键字扫描（`跳过/skip` 文本、`skip` viewId、倒计时正则）对任何 App 的任何页面生效，唯一约束是「排除屏幕中央区 + 面积 ≤12% 屏 + 文本长度闸」；弹窗通道 `tryPopupClose` 在任何内容变化后都跑，E3「文本以『关闭』开头且 ≤6 字、横向居中偏下」、E1「贴营销卡片边缘的小控件（含头像）」、E6「居中大图下一个控件」都能落在聊天内容上；`popupWindowCandidates()` 只排除自己和桌面，**输入法窗口也在扫描范围内**。

**改了什么**
1. 删除 `BuiltinRules`（`SkipRule.kt`），`builtinScanner` 与所有调用点一并移除。
2. 删除弹窗通道整块：`tryPopupClose` / `popupWindowCandidates` / `gatePopup` / 弱证据两次确认 / `findPopupCloseTarget` + E1–E7 全部证据与常量。
3. `NodeScanner` 只保留 `findSkipTarget`（用户 node 规则的匹配 + 位置/面积/长度闸），删掉 `findCornerButton`、`popupHit`、`lastPopupDebug` 等死代码；`hasAdHint` 参数一并去掉（没有内置命中，免位置闸的入口不存在了）。
4. 事件入口只收 `WINDOW_STATE_CHANGED` / `WINDOW_CONTENT_CHANGED`；去掉「启动窗口 12 秒内才扫描」的开屏闸——规则是自己建的，任何时候都该生效；没有节点规则就直接返回，一次节点遍历都不做。
5. 核验改成 `findUserTargetInAnyWindow(pkg)`：只扫**属于该 App** 的窗口，且必须拿到按该包名构建的扫描器；没有对应规则时返回 null（不拿别的规则凑数补刀）。
6. 规则页删掉「关键字」整卡（`KeywordStore` 只喂弹窗通道，通道没了就是死配置）；`keywords.json` 与备份/恢复逻辑保留不动，老备份照样能读。
7. 文案：无障碍服务说明、首页状态、页脚改为「只执行你从快照里点选的规则，规则按应用隔离」。

**影响面**
- 没有自建规则的应用（含微信等聊天类）：**不再有任何自动动作**。
- 开屏广告不再被自动识别，只在「该 App 已有规则且命中」时才点。
- 规则仍按 `app` + 可选 `activity` 过滤（`RuleStore.nodeRulesAsScannerRules` / `pathRules` / `pointRules`），跨应用一条都不套用。

**没动的**：`CORNER_TAP_PKGS`（酷安 / 网易邮箱 / e海）冷启动右上角盲点仍在，属用户未要求改动的范围，待确认后再决定是否关闭。

**版本** 0.17.0 / versionCode 72。

## 0.16.24 - 2026-11-01 · 包名彻底拿不到也存截图（unknown + 手动指定）

- 0.16.23 只加了「指定应用」的界面，但抓取侧在 `pkg == null` 时仍然 `snap_no_pkg` 直接返回，等于路还是堵着。
- 改为 `val pkg = otherPkg ?: lastFgPkg ?: UNKNOWN_PKG`，`UNKNOWN_PKG = "unknown"`；候选窗口为空的分支也直接走 `captureScreenshotOnly(attempt, fg ?: UNKNOWN_PKG)`。
- 于是货拉拉这种「屏蔽无障碍 + 不发事件」的应用：抓 → 存截图（pkg=unknown）→ 详情页点「目标应用」选货拉拉 → 长按截图取点 → 坐标规则落到正确 App。
- 版本 0.16.24 / versionCode 71。

## 0.16.23 - 2026-11-01 · 降级快照让用户指定目标应用

**日志确认**（0.16.22，Redmi / Android 15）
```
capture attempt=3 candidates=1 pkg=null otherPkg=null
```
- 货拉拉前台时 `captureCandidates()` 只有 1 个窗口（能拿到 root 的只剩我们自己的），`rootInActiveWindow`、`event.packageName`、`lastFgPkg` **全是 null**。
- 结论：这个 App 不光是裁掉节点树，连无障碍事件和活动窗口都不给。任何无障碍 API 都拿不到它的包名。

**改了什么**
1. `SnapshotStore.setPkg(dir, pkg)`：把用户指定的包名写回 `meta.json`。
2. 快照详情页在「节点数为 0」时显示一行「目标应用：xxx（点这里改）」，点击列出有桌面图标的已安装应用，选完立即写回并刷新标题。
3. 规则生成用的 `meta.pkg` 随之更新，坐标规则能落到正确的 App 上。
- 版本 0.16.23 / versionCode 70。

**为什么这样**
- 坐标规则本来就不依赖控件树（长按截图取点 → dpX/dpY），唯一缺的是「这条规则属于哪个 App」。让用户点一次比自己猜可靠。

## 0.16.22 - 2026-11-01 · 点击与抓取时补前台包名

- `bubbleClicked()` 与 `captureNow()` 开头各补一次 `rootInActiveWindow?.packageName` 写进 `lastFgPkg`。
- 实测对货拉拉无效（root 也是 null），但路径保留——对「事件不发、窗口还在」的应用有用。
- 版本 0.16.22 / versionCode 69。

## 0.16.21 - 2026-11-01 · 一个窗口都拿不到时也要能存截图

- 0.16.20 在货拉拉上仍然存不下快照：`captureCandidates()` 为空（货拉拉禁无障碍、自己的悬浮钮又被 hide 掉了），代码直接跳到 `snap_failed`。
- 改为：候选为空且 `lastFgPkg` 有值 → 走 `captureScreenshotOnly(attempt, lastFgPkg)`。只要知道前台是谁，纯截图就能存。
- 抓取链路加三行 `Log.i`（candidates 数 / pkg / 节点数），Redmi 上 logcat 可读，以后不用靠 Toast 猜。
- 版本 0.16.21 / versionCode 68。

## 0.16.20 - 2026-11-01 · 降级快照的包名改为「非自己 + 前台包」

**现象**（0.16.19 实测）
- 货拉拉前台点抓，快照显示 `com.noteatoranges.skipad · 0 节点`——把自己当成了目标 App。

**原因**
- 货拉拉禁了无障碍遍历，它的窗口 root 全是 null，`captureCandidates()` 里只剩我们自己的悬浮钮窗口。
- 旧逻辑 `val pkg = candidates.first()...` 直接取了这个自己——因为按 `self` 排序后它确实排第一（只有它一个）。
- 另一条：`windowRoots` 为空时会把 `candidates.first()`（自己的根）塞进去当兜底，等于把 SkipAd 界面当成目标应用存下来。

**改了什么**
1. 包名改为「候选里第一个不属于自己的包」→ 其次 `lastFgPkg`；两者都为空才提示 `snap_no_pkg`。
2. `windowRoots` 为空时不再塞自己的根，直接走 `captureScreenshotOnly(attempt, pkg)`。
3. `lastFgPkg` 补两条来源：非 WSC 事件也记录 `event.packageName`；`onServiceConnected` 时用 `rootInActiveWindow` 初始化一次（服务重启后不用等下次切页）。
- 版本 0.16.20 / versionCode 67。

## 0.16.19 - 2026-11-01 · 修降级快照存成 unknown

- 0.16.18 真机验证：Toast 正确、快照确实生成，但列表里显示 `unknown · 0 节点`。
- 原因：`captureScreenshotOnly` 里自己又读了一次 `lastFgPkg`（null），把调用方已经算好的包名扔了。`SnapshotStore` 的 meta.pkg 就是规则的 `app` 字段——存成 unknown 的规则不会在任何应用生效，等于白抓。
- 改为把 `pkg` 作为参数传进去，`captureScreenshotOnly(attempt, pkg)`。
- 版本 0.16.19 / versionCode 66。

## 0.16.18 - 2026-11-01 · 找到真正的限制：货拉拉自己禁用了无障碍遍历

**证据链（Redmi / Android 15）**
- 0.16.17 装上后在货拉拉首页点悬浮钮，Toast「这个页面几乎读不到控件」。
- 关键对照：**关掉 SkipAd 的无障碍服务后，`uiautomator dump` 照样报 `null root node returned by UiTestAutomationBridge`**。系统级的无障碍自动化都读不到，说明是货拉拉企业版在主界面禁用了无障碍遍历（`importantForAccessibility` / 无障碍节点被裁掉），不是 SkipAd 取错窗口。
- 也就是说：这个 App 的主界面，任何无障碍工具（TalkBack、uiautomator、GKD、李跳跳）都读不到控件。用户截图的弹窗是独立 PopupWindow，能不能读要看它自己的设置。

**改了什么**
- `captureNow` 在重试仍拿不到树时，不再直接报错，走 `captureScreenshotOnly()`：**只存截图**（结构照旧，节点列表为空），Toast 说明「这个应用禁止读取控件，已只保存截图——点开快照长按取点可建坐标规则」。
- 坐标规则本来就不依赖控件树：`ScreenshotOverlayView` 在节点为空时仍可长按取点，`askLongPressPoint` 按截图尺寸换算 dp，生成 `dpX/dpY` 规则；执行侧 `resolvePoint` 用真实屏幕尺寸还原。
- 版本 0.16.18 / versionCode 65。

**影响面**
- 无障碍被禁的应用，现在也能通过「抓图 → 长按取点 → 坐标规则」这条路过；不需要树。
- 正常应用仍走原路径（截图 + 完整节点树）。

**结论（给用户的）**
- 货拉拉主界面抓不到控件是 App 侧限制，任何无障碍工具都一样；弹窗广告场景会单独验证。

## 0.16.17 - 2026-11-01 · 抓取失败的真正原因：活动窗口是个空壳弹窗

**怎么查到的（Redmi 测试机，货拉拉首页）**
- 0.16.16 装上后照旧点悬浮钮，连拍两张截图：第 2 张捕到 Toast「这个页面没抓到内容，换个页面再试」。
- 即 `nodes.size < 3`。窗口不是没有，是**选错了窗口**。

**根因**
- `rootInActiveWindow` 在货拉拉首页指向一个空白 tooltip 弹窗（PopupWindow），它的 root 有效但几乎没有子节点。
- 旧逻辑只认这一个根：`windowRoots` 只收 `root.packageName == pkg` 的窗口，主窗口的 root 在这一帧拿不到，于是一棵空树都凑不满 3 个节点。
- 0.16.16 那句「包名为空静默返回」是另一条并存的死路（已修），但不是这一例的主因。

**改了什么**
1. `pickCaptureRoot` 换成 `captureCandidates()`：返回**候选窗口列表**，按「别的 App 优先 → 面积大的优先」排序。窗口面积用 `getBoundsInScreen` 算，主窗口面积远大于 tooltip。
2. `captureNow` 按候选顺序收集同包窗口（含 `packageName` 为 null 的），最多 4 个，节点合并；空壳弹窗排在后面，主窗口一定能进来。
3. `nodes.size < 3` 也纳入重试：第一次可能只抓到空壳，320ms 后主窗口的树就绪。
4. 「几乎读不到控件」单独给文案 `snap_too_few`，不再复用硬编码字符串。
- 版本 0.16.17 / versionCode 64。

**踩坑记录**
- 光看 Toast 文案会误判：`snap_failed`（没有窗口）和 `too_few`（有窗口没节点）是两回事，必须在代码里分开。
- Android 17 那台读不到 logcat，只能靠 Toast 截图定位——所以每条失败分支都必须有自己的文案。

## 0.16.16 - 2026-11-01 · 抓取失败的真凶：包名为空时静默返回

**真机复现（M098FE / Android 17）**
- 货拉拉弹出 PopupWindow 广告时点悬浮钮：圆钮正常隐藏（说明点击到位），但既没有快照、也没有提示，外部 diag 目录也没生成。
- 没有提示 = 没走到 `snap_failed`；没生成 diag = 没走到重试失败分支。那就只剩一条路：`val pkg = root.packageName?.toString() ?: return` —— 包名读不到，直接静默退出。

**根因**
- PopupWindow 的 `AccessibilityNodeInfo` 经常没有 `packageName`。0.16.15 的 `pickCaptureRoot` 还会把这类节点当"不可用"过滤掉，于是要么落到 `snap_failed`（0.16.12 用户看到的那句），要么拿到 root 后又被 `?: return` 吞掉。

**改了什么**
1. `pickCaptureRoot` 不再丢弃 `packageName` 为 null 的窗口，先收进候选，由调用方用「最后记录的前台包」补。
2. `captureNow` 的包名改为 `root.packageName ?: lastFgPkg`，两个都拿不到才提示 `snap_no_pkg`，不再静默返回。
3. 截图失败（`takeScreenshot` 的 onFailure）补上提示 `snap_shot_failed` 并恢复悬浮钮——原来只写日志，用户以为点了没反应。
4. `TakeScreenshotCallback` 改成 inner class 以便弹 Toast。
- 版本 0.16.16 / versionCode 63。

**教训**
- 抓取链路上任何 `?: return` 都必须带提示。静默返回在无 logcat 的 ROM 上等于黑盒。

## 0.16.15 - 2026-11-01 · 修「手动抓取失败：没找到可抓取的应用窗口」

**现场**
- 新设备（M098FE / Android 17 / HyperOS）在货拉拉弹窗广告上点悬浮钮，Toast「快照失败：没找到可抓取的应用窗口」。当时版本 0.16.12。
- 那台设备上 `dumpsys accessibility` 里能看到 1 个 TYPE_APPLICATION 窗口，说明系统侧窗口正常；release 包读不到 logcat（ROM 关了），只能靠推理 + 事后落盘。

**根因**
- 旧逻辑是「一次性判断」：`rootInActiveWindow` 为 null 或 systemui 时，去 `windows` 里找带 root 的非系统窗口，找不到就立刻报错。
- 而点悬浮钮会先 `CaptureBubble.hide()`：圆钮移除后窗口在重排，这一瞬间 `rootInActiveWindow` 和 `window.getRoot()` 都可能是 null。250ms 的等待在部分 ROM 上不够，于是"明明有窗口却报没有"。

**改了什么**
1. `captureNow` 拆出 `pickCaptureRoot()`，失败后每 320ms 重试一次，最多 3 次（总等待不到 1 秒），全部失败才提示。
2. `pickCaptureRoot` 统一取窗口：先活动窗口，再按 `isActive` 排序遍历 `windows`；优先别的 App，只剩自己时才抓自己（原来会抓到 SkipAd 自己的界面）。
3. 点悬浮钮到发广播的等待 250ms → 350ms。
4. 彻底失败时把现场写进 `Android/data/…/files/diag/snapfail_<ts>.txt`（窗口数、每个窗口的 type/包名/root 是否为空/边界）。release 包读不到 logcat 时，这是唯一能事后查的证据，adb 可直接拉。
5. 失败文案改为「读不到当前页面的控件，稍等一秒再点一次」——原文案把瞬时问题说成了"没有窗口"，误导排查方向。

**影响面**
- 抓取链路改动，不影响自动跳过。规则、快照、统计数据不受影响。

## 0.16.13 - 2026-11-01 · 换应用图标

**改了什么**
- 前景换成用户提供的插画（`G:\logo.png`，432×432，透明底）。裁掉原图四周空白（内容位于 104,158–330,430），按自适应图标规范放到 108dp 画布的中间，人物高度占 68/108、水平居中，输出 mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi 五套 `mipmap-*/ic_launcher_foreground.png`。
- 底色由品牌绿 `#16A34A` 改为雾蓝 `#DCE8F3`（`colors.xml` 的 `launcher_bg`）。三色对比过：白底会让插画的白色上衣消失，深藏青底会让深色头发糊掉，雾蓝底两条轮廓都在。
- `mipmap-anydpi-v26/ic_launcher.xml` 与 `ic_launcher_round.xml` 的前景从 `@drawable/ic_launcher_foreground` 改指向 `@mipmap/ic_launcher_foreground`；旧的双三角矢量前景文件删除。

**验证**
- 圆角方形与圆形两种遮罩各出一张预览：面部、发型、白上衣、蓝背带裤全部完整，只有身体下沿轻微被裁，不影响辨识。
- 真机覆盖安装后桌面图标、应用信息页、最近任务三处显示正常。

**影响面**
- 只动资源，无代码逻辑改动；规则、关键字、快照、统计均不受影响，覆盖安装即可。

## 0.16.12 - 2026-11-01 · 收尾清理

- 快照详情切换时清掉上一次的长按十字标记（原来换一份快照，旧落点会留在新图上）。
- 规则页点悬浮钮时，若无障碍服务没连上，明确提示「无障碍服务未连接，抓不到快照」，不再静默无反应。
- 主界面加载统计时不再顺带算 PSS 与数据库体积（这两个值只给维护页用，算完也没展示）。
- 版本 0.16.12 / versionCode 59。

## 0.16.11 - 2026-11-01 · 快照尺寸与坐标空间对齐（真机实测出来的一串偏位）

**怎么发现的**
- 0.16.10 修完缩放后真机抓快照验证，框仍然「顶部基本吻合、越往下越偏下」。导出备份解开看数据，一眼就明白：`meta.json` 记的是 `screenW=1220, screenH=2453`，而节点根节点 `b=2712`、截图也是 1220×2712。
- 2453 是 `resources.displayMetrics.heightPixels`（不含导航栏的应用可用高度），截图是整屏。拿它当纵向基准，比例差 2712/2453 = 1.106，越靠下的控件偏得越多。

**改了什么**
1. `captureNow` 的截图回调改为读 `ScreenshotResult.hardwareBuffer` 的宽高（必须在 `close()` 之前读），`SnapshotStore.save` 记这套尺寸。无截图分支（API < 30）改用 `realScreenPx()`。
2. 新增 `realScreenPx()`（`currentWindowMetrics.bounds`，低版本 `getRealMetrics`），服务与快照页各一份。
3. `ScreenshotOverlayView.setContent` 取 `max(meta, 节点包围盒)`：旧快照的 meta 是错的，靠节点坐标兜住，不用重抓也能对齐。
4. **坐标规则的落点也一起修了**：`resolvePoint` 的 dp 点与屏幕比例原本用 `displayMetrics` 算，而生成侧按截图/真实屏幕算，两边差 259px（≈94dp）。现在生成与回放统一走 `realScreenPx()`。这条影响所有已存的坐标规则——旧规则在 y 方向会相对过去上移约 9% 屏高，是真机重新标一遍更稳。
5. 长按取点改用 `overlay.contentW/H`（已校准的截图尺寸），不再读 meta。

**踩坑记录**
- `HardwareBuffer.close()` 后再读宽高不保证有效，必须在 close 前取。
- `displayMetrics` ≠ 屏幕像素。凡是与 `dispatchGesture` 坐标、全屏截图相关的换算都必须用 `currentWindowMetrics`。
- 备份 zip 里不含 `screen.png`，靠 `tree.json` + `meta.json` 复现问题足够——这次就是靠导出的备份定位的。

## 0.16.10 - 2026-11-01 · 去掉关于页 + 全项目复查修一批缺陷

**改了什么（用户要求）**
- 删掉「关于」Tab 整页，底栏从三格变两格（首页 / 设置）。关于页里的隐私红线、开发路线、开源信息一并删除，`tab_about` / `section_about*` / `about_*` 八条文案从 `strings.xml` 清掉。
- 设置页「通用」卡片里新增一行「版本」，右侧显示 `v0.16.10`。这是关于页里唯一长期有用的信息，其余属于一次性说明。

**改了什么（复查发现的缺陷）**
1. **快照叠层的控件框整体偏 2 倍**（真 bug，0.8.0 起就有）。`screen.png` 按 `inSampleSize = 2` 解码，位图只有屏幕的一半大，而节点矩形是全屏像素；缩放基准取 `width / bmp.width` 等于放大 2 倍。后果：截图上的绿框位置与真实控件错位，点框选中错控件，长按取点算出的 dp 也偏一倍——这正是「dp 取点没验证过」的根因。改为按 `meta.screenW/H`（抓取时屏幕像素）算缩放，`ScreenshotOverlayView.setContent` 增加两个参数，`scaleToView()` 不再依赖绘制顺序。
2. **清空统计会把保活日志一起清掉**。`MaintenanceActivity` 里调了 `StatsStore.clear()`，而它清的是保活流水；界面上却写着「保活日志不受影响」。删掉这行调用。
3. **备份恢复的路径穿越**。zip 条目名 `snapshots/../../x/meta.json` 会被 `File(snapRoot, "../../x")` 写到 filesDir 之外。现在目录名含 `/`、`\`、`..` 一律丢弃。
4. **用户规则跨应用生效**。`findTargetInAnyWindow` 遍历所有窗口却只用当前前台包构建的 `userScanner`，A 应用的规则会被套到 B 应用窗口的控件上。新增 `userScannerPkg`，包名不符时只用内置规则。
5. **快照没记到页面名时规则静默变成全 App 生效**。生成规则的确认框原来写「只在「本页面」生效」，但 `activity` 为空时实际是全应用。现在改成明确警示并建议重抓快照。
6. `findTargetInAnyWindow` 的 `windows` 加空值保护（平台类型，服务刚起来可能为 null）。
7. 诊断树 `dumpTree` 的保留策略从按文件名改成按修改时间——文件名有三种前缀，按名字排序会让某一类被整批删掉。
8. 换页面时清 `adHintCache`（按窗口 id 记的广告标识缓存，换页后无意义）。
- 版本 0.16.10 / versionCode 57。

**影响面**
- 快照点选、长按取点两条路径的坐标从此与屏幕一致；已有快照不需要重抓（meta 里本来就存了 screenW/H），旧快照若 `screenW=0` 会退回位图尺寸（仍然偏，但不会崩）。
- 升级不需要卸载：签名不变。规则、关键字、快照、统计全部保留。

## 0.16.9 - 2026-11-01 · 运行态判断改用服务实例

**根因（0.16.6 的修复没修干净）**
- 0.16.6 把标识格式统一了，但 `isRunningNow` 仍然只查 `AccessibilityManager.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK)`。HyperOS 上实测：`dumpsys accessibility` 显示服务已绑定，主界面却仍显示「⚠ 设置里已开启，但服务没连上（上次连上 1 分钟前）」——那份列表里查不到本服务。
- 后果是主界面状态长期显示错误，回前台自动恢复也会每 30 秒触发一次无谓的 `checkAndRecover`。

**改了什么**
- `isRunningNow` 先看同进程的 `SkipAccessibilityService.instance`（`@Volatile`，服务连上时赋值、onDestroy 清空）。这是最直接的证据，不依赖任何系统列表。列表查询保留为兜底，只覆盖「服务刚起来、实例还没赋值」那一瞬间。
- 版本 0.16.9 / versionCode 56。

## 0.16.8 - 2026-11-01 · 自启动说明去掉写死的「荣耀」

**改了什么**
- `autostart_hint` 原文写死「自启动（荣耀）：系统不提供开关直达，下面按钮进手机管家……」，在小米/OPPO/vivo 上都是误导。改成通用描述并点名各家叫法：小米叫自启动、OPPO 叫自动启动、vivo 叫后台启动。
- 版本 0.16.8 / versionCode 55。

**实测补充（0.16.7，Redmi / HyperOS）**
- 「去自启动管理」直达 `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity`，页面标题「自启动管理」，SkipAd 出现在「允许自启动」列表里——小米 Intent 命中。
- `am force-stop` 后 HyperOS 会把 `enabled_accessibility_services` 清成 null（不是「配置在但没连上」），所以强停场景下主界面显示「未开启」是对的，走的也是「打开一次 App 恢复」这条既定路径。

## 0.16.7 - 2026-11-01 · 维护页功能小字 + 自启动覆盖小米/OPPO/vivo + 断线感知

**改了什么**
- 设置页「数据与维护」的副标题从「内存占用 · 清理缓存 · 清空统计」改成「内存占用 · 清理缓存 · 清空统计 · 备份规则」——这一行是用户唯一能一眼看到该页有什么的地方，原来漏了备份。
- **自启动跳转补齐厂商**（`openAutostartSettings`）。原来只有荣耀/华为的两三个 Intent，小米、OPPO、vivo 全都退化成跳应用详情页。现在按「本机最可能先命中」的顺序排：小米 `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity` + `miui.intent.action.OP_AUTO_START`；OPPO/一加 `com.coloros.safecenter`（两个 Activity）、`com.oppo.safe`、`com.oneplus.security`；vivo/iQOO `com.vivo.permissionmanager`、`com.iqoo.secure`（两个 Activity）；荣耀/华为保持原样；三星 `com.samsung.android.lool`。全部失败时给一句提示再退应用详情。
- **断线感知**：
  - `KeepAlive.markConnected` 在服务连上时记时间戳（进程被杀时没有任何回调可写，只能反过来记「最后活着的时刻」）。
  - 主界面三态的第二态带上分钟数：「⚠ 设置里已开启，但服务没连上（上次连上 %1$d 分钟前）」。
  - 回前台自动尝试恢复（`autoRecoverIfDropped`）：配置态开着但运行态没连上就立刻跑一次 `checkAndRecover`，30 秒内不重复触发。原来只能等 15 分钟的周期 Job 或手动点自检。
- 版本 0.16.7 / versionCode 54。

**为什么**
- 用户要求：维护页小字加上备份；保活补 OPPO、vivo；断线感知继续完善。

## 0.16.6 - 2026-11-01 · 修「设置里开着但自检说掉线」+ 状态三态

**根因**
- `KeepAlive.isRunningNow` 拿 `AccessibilityServiceInfo.id` 和 `ComponentName.flattenToString()` 直接比字符串。前者用的是 `flattenToShortString()`，同包名的类会被缩写成 `com.noteatoranges.skipad/.SkipAccessibilityService`；后者给的是完整类名 `com.noteatoranges.skipad/com.noteatoranges.skipad.SkipAccessibilityService`。两者永远不相等 → `isRunningNow` 恒为 false。
- 后果链：主界面用 `isEnabledInSettings`（配置态）显示「✓ 已开启」，自检用运行态判断 → 必然走「掉线」分支 → 没授权静默复活就提示「未授权静默复活」。用户去系统设置一看，无障碍明明是开的，于是对不上。
- 更隐性的代价：静默复活模式（有 adb 授权）下，每次自检都会判定「掉线」并走两段式写入，等于把服务重启一遍。

**改了什么**
- 新增 `sameService(raw, ComponentName)`：把标识反解析成 `ComponentName` 再比包名与类名，短名/全名都能对上。`isEnabledInSettings` / `isRunningNow` / `tryReEnable` / 异常补偿四处统一改用它。
- `checkAndRecover` 的失败分支分两种文案：配置态还开着 → `ka_result_not_bound`「系统设置里显示已开启，但服务实例没绑上——把无障碍开关关开一次，或稍等几秒再自检」；配置态也关了 → 原来的 `ka_result_notified`。
- 主界面状态改三态：运行中 → `status_on`；设置里开着但没连上 → 新增 `status_not_bound`；未开启 → `status_off`。
- 版本 0.16.6 / versionCode 53。

**为什么**
- 用户报告「点立即自检提示未授权静默复活，但系统设置里无障碍是开启状态」。

## 0.16.5 - 2026-11-01 · 去重提前到 dumpTree 之前 + 扫描耗时实测

**改了什么**
- 把「这个位置本轮已点过」的判断从 `clickNodeOnce` 内部提前到主流程与弹窗通道里、`dumpTree` 之前（新增 `rectKeyOf`）。0.16.4 的去重虽然行为正确，但每来一个后续事件都会重写一份 300 节点的诊断树，并且走进 `action-fail` 分支把日志写成「点击失败」——实际只是重复位置被拦下。
- 版本 0.16.5 / versionCode 52。

**为什么**
- 0.16.4 真机验证时观察到连续 `click-dup` + `action-fail` 成对出现，日志语义错了，而且 `dumpTree` 会写 `files/diag` 文件，每个事件一份。

**实测数据（0.16.4，微博首页）**
- 97 节点：277ms（首次，属性缓存冷）
- 802 节点 ABORT：28ms
- 264 节点：72ms
- 稳态 28–72ms，远低于 `TRAVERSE_TIMEOUT_MS = 400ms` 上限；`CONTENT_THROTTLE_MS = 900ms` 下占用 3%–8%。**结论：不做「每 App 事件次数预算」**，数据不支持这个优化。
- 去重实测：`match「发现」→ click-dup 61|303|91|320 → action-fail`，确认键值生成与拦截生效。

## 0.16.4 - 2026-11-01 · Activity 类名过滤 + 节点点击去重 + 扫描耗时日志

**改了什么**
- **Activity 类名过滤系统控件**（`isSystemUiClass`）。WSC 事件的 `className` 不一定是 Activity：弹浮层、列表刷新时可能是 `android.widget.PopupWindow`、`androidx.recyclerview.widget.RecyclerView`。以前直接记进 `lastActivityClass`，`activityMatches` 按类名后缀比对，导致「页面限定」的规则一直失配（漏跳）。现在只接受非 `android.*` / `androidx.*` / `com.android.internal.*` 的类名，且空串不覆盖已有值。用前缀判断而不是 `Class.forName` 反射：跨进程加载不到对方的类，反射只会抛异常还慢。参考 GuoXiCheng/SKIP 的 `getActivityName`。
- **节点点击按矩形去重**（`clickNodeOnce`）。`gate` 的冷却是按「规则」记账，两条不同规则（内置 + 用户自建、开屏通道 + 弹窗通道）命中同一控件时会各点一次，第二下落在已跳转的页面上就是误点。现在按节点实际矩形分 8px 桶做键，同页面内已点过就不再点；只在点击真正成功后才记账（失败允许重试）；换页面时清空。参考 SKIP 的 `clickedRect`。坐标规则的重试是故意连点，不走这条路。
- **扫描耗时写进日志**：`scan $pkg 37ms: ...`。用来决定要不要给「每 App 事件次数」加预算——上限是 `TRAVERSE_TIMEOUT_MS=400ms`，不看实测数字就是拍脑袋。
- 版本 0.16.4 / versionCode 51。

**为什么**
- 用户要求检查 GuoXiCheng/SKIP 是否有可借鉴处。核对后确认两处是真实缺陷（Activity 类名未过滤、节点矩形未去重），一处需要先测再定（事件次数预算）。

**影响面/备注**
- 未采纳：云端规则下发、MediaProjection 录屏采集、精确矩形 ±1px 规则（跨机型不可迁移）、音量键触发采集（已有悬浮窗抓取）。
- 节点树用 `parentId`/`nodeId` 而非路径字符串更健壮（中间节点取不到时路径会错位），但要改 `tree.json` 格式并影响已有快照，未在本轮做。

## 0.16.3 - 2026-11-01 · 关键字的相对长度闸 + 分隔符归一化 + 坐标重试

**改了什么**
- **文本长度闸从绝对值改成相对值**（`NodeScanner.allowedLen`）。原来是 `maxTextLength = 24` 的绝对上限，对「跳过」这种两字词等于放进一整句广告语——正文里提到"跳过"的句子也能过闸。现在改成 `min(24, 命中短语长度 + 8)`：命中「跳过」只允许 10 字，「跳过广告，进入APP」（9 字）通过，「跳过广告可以领取新人红包」（12 字）拦下。viewId 与正则命中没有确定短语，仍走绝对上限。
- **分隔符归一化**（`NodeScanner.normalizeForMatch`）。匹配前去掉空白、零宽字符、全角空格、中点、常见括号与竖线：「跳 过」「[跳过]」「跳·过」「跳\n过」现在都能命中，之前一个都匹配不上，是纯漏跳。弹窗通道的 E3/E4/E5/E7 四条证据也一起走归一化。
- **坐标规则重试 4 拍**（`SkipAccessibilityService.schedulePointTaps`）。原来是 `delayMs` 与 `delayMs+1000` 两次；现在 0/600/1200/1800 四拍。原因是开屏出现时界面还没就绪，第一下常落在入场动画上，落空后再没有机会。闸门只在第一拍记一次账，后三拍是同一轮重试，不被冷却挡掉。
- **盲点时间盒**：坐标规则在窗口出现超过 8 秒后不再执行（`POINT_MAX_WINDOW_AGE_MS`）。按坐标点是没有文本证据的盲点，窗口存活太久说明早不是开屏了，这时点下去是拿用户的操作界面赌运气。只作用于坐标规则，文字/控件匹配的规则有自己的形状闸。
- 版本 0.16.3 / versionCode 50。

**为什么**
- 用户要求重看 GKD 与 Android-Touch-Helper，取长补短。核对了这两个项目的实际实现（`SkipAdRules.java` 的 `KEYWORD_MAX_EXTRA_LENGTH`、`normalizeSeparators`、`findCompositeKeyword`、`PACKAGE_POSITION_CLICK_RETRY`），挑出四条改动成本低、收益直接的落地。

**影响面/备注**
- 相对闸用离线脚本验证（`check_len_gate.py`，复刻同一套规则）：`跳过`/`跳过 5s`/`跳 过`/`[跳过]`/`跳·过`/`跳\n过`/`Skip 3s`/`跳过广告，进入APP` 全部 hit；`跳过广告可以领取新人红包`（12 字）、`跳过广告并进入主界面浏览更多精彩内容`（18 字）被拒。
- 未采纳的两条：兄弟节点拼接关键字（要改 `collectSnaps` 的树遍历，单独一轮）、扫描背压队列（现有间隔节流够用）。
- 未采纳：无障碍披露确认（不上架应用商店，无政策要求）。

## 0.16.2 - 2026-11-01 · 权限全量审计 + 改出 release 包 + 推 tag 自动发 Release

**改了什么**
- 权限全量审计（以 `dumpsys package` 的 requested/install/runtime 三段为准，不看源码猜）：实际生效就 5 个，没有第三方库偷偷合并进来的（无 WAKE_LOCK / FOREGROUND_SERVICE / INTERNET）。逐个核对调用点，全部在用，删不掉：

  | 权限 | 实际用途 | 去掉的后果 |
  |---|---|---|
  | `RECEIVE_BOOT_COMPLETED` | `keepalive/BootReceiver.kt:18` 开机 / 覆盖安装后立刻尝试复活 | 开机后要等一个 Job 周期（15 分钟）才恢复，升级完无障碍被系统关掉也不会自动拉回 |
  | `SYSTEM_ALERT_WINDOW` | `util/CaptureBubble.kt:60,87` + `ui/RulesActivity.kt:56-65` 抓取悬浮窗 | 只能下拉通知栏抓快照，广告出现时来不及点 |
  | `POST_NOTIFICATIONS` | `keepalive/KeepAlive.kt:208` 掉线提醒、`SkipAccessibilityService.kt:818` 抓取完成提示 | 掉线不提醒，静默失效 |
  | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | `ui/KeepAliveSettingsActivity.kt:68,91` 一键申请电池白名单 | 只能手动进系统设置翻 |
  | `WRITE_SECURE_SETTINGS` | `keepalive/KeepAlive.kt:123-140` 静默复活写回无障碍开关 | 静默模式失效（该权限 signature 级，普通安装拿不到，必须电脑 adb 手动给） |

  同时确认没有的：`INTERNET` / `ACCESS_NETWORK_STATE` / 存储读写（备份走 SAF + 应用私有目录）/ `QUERY_ALL_PACKAGES`（`<queries>` 只声明 LAUNCHER 与 HOME 两类 intent）/ `REQUEST_INSTALL_PACKAGES`。
- **CI 出包从 `assembleDebug` 改为 `assembleRelease`**。以前装到手机上的是 debug 包，`android:debuggable=true`（`dumpsys package` 里 `flags=[ DEBUGGABLE … ]`，`run-as` 直接能进），拿到手机的人可读私有数据、attach 调试器改内存。对一个常驻无障碍服务的 App 这不能留。签名仍是同一个 ci keystore，覆盖安装不受影响。
- 工作流加「已签名 + 非 debuggable」硬校验：`apksigner verify --print-certs` 输出 SHA-256（原来带 `|| true`，等于没校验）；`KEYSTORE_B64` 缺失直接失败；`aapt2 dump badging` 里出现 `application-debuggable` 直接失败。
- Release 步骤补 `name` / `prerelease: false`，`draft: false` 保持。推 `v*` tag 即自动发 Release，APK 匿名可下。
- 版本 0.16.2 / versionCode 49。

**为什么**
- 用户要求「把 App 内所有权限检查一遍，确保不需要的全部禁用」+「每次推 tag 都用 CI 自动发 Release，APK 可直接匿名下载」。审计结论是没有冗余权限，但发现出的是 debuggable 包，属于比多余权限更实际的口子。

**影响面/备注**
- 换成 release 包后 `run-as` 不可用，读 `rules.json` 要改用 App 内的备份导出（0.15.0 已有）。
- 不混淆（`minifyEnabled false`），崩溃栈仍可读。
- 该 App 至今 Release 停在 v0.10.1，0.11–0.16 都没打 tag，所以「手动下载更新」此前拿不到最新版；本轮补 `v0.16.2` tag。

## 0.16.1 - 2026-11-01 · 备份导入的容错与认人

**改了什么**
- `RuleStore.read()` / `KeywordStore.read()` 改成逐条解析（`parseOne` + `parseAll`）。以前 `getString("id")` / `getString("app")` / `getString("kind")` 是必填，**一条残缺就把整份读成空列表**，界面上看着像规则全没了；更糟的是此时随手点一下开关或删除，`write(context, read().filter{…})` 会把空列表写回磁盘，原数据真丢。现在缺 app / kind 的单条丢弃并计数（不知道作用域，留着反而会变成全局规则），缺 id 的补 `legacy-<位置>-<createdAt>` 稳定 id，其余照常加载。
- `RuleStore.importFrom` / `KeywordStore.importFrom` 改成「解析成对象 → 规范化 write → 返回真实可用条数」。原来是整份合法 JSON 数组就原样写回，残缺条目能骗过校验：提示恢复 5 条，实读 0 条。
- `Backup.restore` 真读 `manifest.json` 的 `app` / `version`。原来只判断文件是否存在，任何带 manifest.json 的 zip 都能过闸；现在 app 写了但不是 SkipAd 直接拒。三块数据各自 `runCatching`，某块坏了不连累另外两块（原来一处抛错整份恢复归零）。
- `RuleStore.write` / `KeywordStore.write` 改原子写（先写 `.tmp` 再 rename）。直接 `writeText` 若中途被杀会留下半截 JSON，那份文件连合法数组都不是。
- `SnapshotStore.loadNodes` / `loadMeta` 同样改 opt 取值 + 逐条兜；缺 `pkg` 时从目录名 `<ts>_<pkg>` 兜底。
- 恢复结果从 Toast 改成对话框，把「跳过 N 条」「哪一块文件损坏」「备份来源版本」都写清楚。
- 版本 0.16.1 / versionCode 48。

**为什么**
- 用户问「导入没做版本兼容处理是否需要现在完善」。核查结论：加字段那类兼容本来就有（读取全部走 `optXxx`，缺字段走默认值），不需要另立版本号；真正的坑是坏条目连带整份归零、以及 manifest 闸门形同虚设。

**影响面/备注**
- 真机实测（Redmi 22081212C / Android 15 / 0.16.1）：
  - 5 条规则（1 条缺 app、1 条缺 kind、1 条缺 id、1 条正常、1 条非对象）→ 规则页显示 3 条、不崩；改动作后文件被规范化写回，坏条目被清掉，缺 id 补成 `legacy-4-1761954700000`。
  - `bad-mixed.zip` 导入 → 「规则 2 条、关键字 2 条、快照 0 份 / 规则跳过 3 条 / 关键字跳过 1 条 / 来自 0.12.0」，落盘 JSON 规范。
  - `foreign.zip`（manifest app=OtherApp）→ 「恢复失败：不是可识别的备份」，原规则未被覆盖。
  - `broken-json.zip`（规则文件截断）→ 「规则文件不是合法 JSON，原有规则未被改动」，原 2 条规则完好。
- 未验证：规则页「删除」按钮用 adb 点不动（`clickable=true`、bounds 正确，`input tap` / 同点 swipe / `input touchscreen tap` 三种都无响应，也无确认框弹出），判断是该 TextView 在 row 里的触摸区域问题，早于本次改动就存在；`write` 写路径已由「改动作」实测覆盖。
- 测试数据已清理：`rules.json` / `keywords.json` 还原为 `[]`，`backup/` 下测试期间生成的 zip 全部删除。

## 0.16.0 - 2026-11-01 · 备份恢复（导入）

**改了什么**
- 「数据与维护 → 备份与导出」新增 **从备份恢复**（系统文件选择器，SAF 选 zip，不申请存储权限）与 **恢复最近一次备份**（直接吃 backup 目录里最新那份，省得每次翻文件）。
- `Backup.restore()`：读 zip 里的 `rules.json` / `keywords.json` / `snapshots/**/{meta,tree}.json`。
  - 备份里**没有**的那类数据不动（不会因为旧备份把现在的关键字清空）；
  - 快照按目录名合并，不删已有（目录名带时间戳，重名即同一份）；
  - 先校验 `manifest.json`，不是 SkipAd 备份就拒绝。
- 恢复前自动导出一份当前数据到 backup/（后悔药），Toast 里会报这次自保备份的文件名。
- `RuleStore.importFrom` / `KeywordStore.importFrom`：校验 JSON 合法才覆盖，并各自 bump 版本号，让无障碍服务立刻重建扫描器 / 重新取词，不用重装或重启。
- 版本 0.16.0 / versionCode 47。

**为什么**
- 用户指出只有导出没有导入，恢复链路不完整。

**影响面/备注**
- 恢复是覆盖式：同名快照会被备份里的版本替换；其余快照保留。
- 只认 zip，且必须含 manifest/规则/关键字/快照之一，其他 zip 直接拒绝。

## 0.15.0 - 2026-11-01 · 备份导出（数据与维护）+ 构建环境钉版本

**改了什么**
- 新增 `util/Backup`：把 `rules.json`、`keywords.json`、所有快照的 `meta.json` + `tree.json` 打包成 zip，附 `manifest.json`（版本号、时间、文件数、说明），落在 `Android/data/<包名>/files/backup/`。
- **不含 screen.png**：一份全屏图十几 MB，30 份快照就是几百 MB；备份的目的是保住「重建规则所需的最小数据」，节点树足够，截图可重抓。
- 「数据与维护」页新增「备份与导出」卡片 + 导出按钮：打包走 IO 线程，完成后 Toast 报文件名与大小，并拉起系统分享面板（FileProvider，`${applicationId}.fileprovider`），可直接存网盘或发给自己。
- 工作流 `runs-on` 从 `ubuntu-latest` 钉到 **ubuntu-24.04**：那条 “ubuntu-latest will migrate to Ubuntu 26” 是 GitHub 的 notice（不是错误），但迁移会换掉预装 JDK/SDK 组合，钉版本让构建环境可复现。
- 版本 0.15.0 / versionCode 46。

**为什么**
- 用户要求快照生成的规则可导出备份。现在规则全在本机 filesDir，换机或清数据就没了。

**影响面/备注**
- 导出文件在应用外部私有目录，卸载应用会被一起删掉；要长期保留请通过分享面板另存。
- 只做导出，没有导入：恢复需要解压覆盖 filesDir，涉及文件覆盖风险，等明确需求再做。

## 0.14.0 - 2026-11-01 · 快照补全：多窗口 + 结构路径 + 长按取点

**改了什么**
- **抓取覆盖多窗口**：同一个 App 的主窗口与浮层/对话框窗口全部抓（只收本 App 的窗口，避免混入输入法与别的 App 悬浮窗）；总上限从 400 提到 **1500**，单窗口 800。此前只抓活动窗口，应用内浮层弹窗的关闭钮经常根本不在树里。
- **节点记录结构路径**：每个节点存 `path`（窗口根 → 子索引，如 `0/3/1`）与 `winId`，纯图标按钮没有 text/desc/viewId 时也能唯一定位。
- **meta 记录屏幕尺寸** `screenW/screenH`，长按取点做 dp 换算要用。
- **新增规则类型「按结构路径」**：快照点选纯图标控件 → 存 path + 类名 + 尺寸(dp)。运行时服务直接用路径下钻（先活动窗口，再本 App 的其他窗口），并有**类名一致 + 尺寸偏差 ≤40%** 的校验，页面改版导致路径指向别的控件时不点。
- **新增「长按取点」**：在快照截图上长按任意位置，直接取点生成规则，不依赖节点树（H5、自绘控件、图片内部都能点）；坐标存成**相对屏幕中心的 dp**，换分辨率/密度按当前屏幕换算，不再是纯百分比。
- 规则页显示新字段：`路径=...`、`屏幕中心偏移 x,y dp`。
- 版本 0.14.0 / versionCode 43。

**为什么**
- 用户要求“快照要能精确点到纯图标的关闭按钮”。原实现单窗口 + 400 节点上限会漏，且图标节点没有 vid/文字时只能退化成屏幕比例坐标。

**影响面/备注**
- 快照体积变大（1500 节点，tree.json 约 200KB），单份仍有上限保护；`prune` 保留最近 30 份不变。
- 路径规则的稳定性依赖控件层级：App 改版可能失效，失效时不点（有校验）；重抓快照即可重建。
- 长按取点存 dp，同密度设备完全一致；跨密度按比例换算，误差在几 dp 内。

## 0.13.1 - 2026-11-01 · 关键字严格按窗口所属包取用（防跨应用误伤）

**改了什么**
- 原来关键字在事件入口按「前台包名」加载一次，但弹窗通道会扫**多个窗口**（最多 3 个，含浮层窗口），那些窗口可能属于别的包——等于把 A 应用的关键字套到 B 应用的窗口上。校验「跳过」这类泛词时，这就是实打实的跨应用误伤。
- 改成 `keywordsFor(pkg)` 按**窗口自己的包名**取词，带版本号缓存（改关键字即整份失效）；`tryPopupClose` 和 `findTargetInAnyWindow`（验证路径）都按窗口包名取。
- 加了 V 级日志 `kw <pkg>#<winId> hits=N excludes=M`，只在有词时打印，便于确认「这个窗口用的是谁的词」。
- 版本 0.13.1 / versionCode 42。

**为什么**
- 用户明确要求：针对某个 App 的关键字不能跨应用生效。关键字会放宽位置限制，跨应用生效等于把误点面放大到全部 App。

**影响面/备注**
- 「所有应用」条目仍是显式全局生效（用户主动选的），不接受这一点就不要建全局条目。

## 0.13.0 - 2026-11-01 · 自定义关键字（命中词提高识别 / 排除词防误点）

**改了什么**
- 新增 `KeywordStore`（`files/keywords.json`）与规则页「关键字」区块：每个作用对象一条，含**命中词**与**排除词**，可开关、可删；作用对象在弹窗里选（所有应用 + 已安装可启动应用，不用手打包名）。
- 引擎接入：`findPopupCloseTarget` 增加 `extraClose` / `extraExclude` 两个参数。
  - 命中词走新的 **E7** 证据：文字包含该词、控件尺寸像按钮（小控件 ≤22% 屏宽，或卡片级 ≤92% 宽 × ≤12% 高）即命中，不受位置限制，强度与 E5 同级（tier 2）。
  - 排除词并入 `businessWordIn` 的两道闸（中央区 + 卡片内），**排除优先**：命中就整窗放弃。
- 关键字改动即时生效：`KeywordStore` 自带版本号，服务按 `关键字版本|包名` 重新取词，不用重装或重启服务。
- 约束写死在存储层：单条 ≤10 字、每类 ≤20 条、去空去重；排除词优先级高于命中词。
- 版本 0.13.0 / versionCode 41。

**为什么**
- 内置词表只覆盖「关闭/跳过/×/我知道了」这类通用说法，App 自己的措辞只能靠几何证据硬猜，那正是误点高发区。用户知道某 App 的按钮叫什么，让他直接告诉引擎，是成本最低的覆盖率提升。

**影响面/备注**
- 关键字只作用于弹窗通道，不影响开屏跳过。
- 命中词会放宽位置限制，写「关闭」这种泛词等于把全屏任意位置的关闭类文字都当按钮——风险由用户自己承担，UI 上已写明「仍要求控件像按钮」。

## 0.12.1 - 2026-11-01 · Gradle 9 工具链（消掉 out of date 提示）

- Gradle wrapper 8.7 → **9.8.2**；AGP 8.2.2 → **9.5.0**；compileSdk 34 → **36**；CI JDK 17 → **21**（AGP 9 要求）。
- AGP 9 内置 Kotlin：删除 `org.jetbrains.kotlin.android` 插件（AGP 会直接报 `Failed to apply plugin` 并提示移除），`kotlinOptions {}` 换成顶层 `kotlin { compilerOptions { jvmTarget = ... } }`，jvmTarget 默认跟随 `compileOptions.targetCompatibility`。
- 工作流：安装 `platforms;android-36` + `build-tools;36.0.0`。
- 结果：`Gradle version is out of date` 提示消失（grep 日志 0 次），构建全绿，0.12.1 装机后服务连接、引擎扫描、界面渲染均正常。
- 残留（非阻塞）：`Deprecated Gradle features were used ... incompatible with Gradle 10`，来自 AGP/settings 脚本，Gradle 9 下不影响构建。
- 版本 0.12.1 / versionCode 40。

## 0.12.0 - 2026-10-31 · 弹窗候选打分 + 图片弹窗 E6 + 弱证据二次确认

**改了什么**
- **候选打分**：原来「BFS 先遇到谁就点谁」，低证据命中可能抢在高证据前面。现在按强度排序取最优——E3（文字就是关闭且在中下）> E5（关闭某活动）> E4（卡片全宽按钮）> E1（卡片边缘小控件）> E2（角落小图）> E6（图片弹窗唯一小控件），同档取面积更小的那个（更像按钮本体）。
- **E2 放宽**：不再只认「节点数 ≤60」，窗口本身没铺满屏幕（对话框/浮层）也算弹窗窗口。首页那种节点几百的浮层以前完全进不了 E2。
- **E6 图片弹窗**：整窗只有一个居中大卡片（面积 8%~55%、宽 30%~92%、高 12%~55%）且它下沿**只有一个**小可点控件时命中。针对没有营销文案的纯图片弹窗，此前三条证据都要文字或卡片文案，这类必漏。
- **弱证据二次确认**：E2 / E6 这类几何证据要求连续两次（间隔 ≤2.5s）命中同一控件同一位置才动手，首次命中只记账并 450ms 后补扫一次。弹窗插入瞬间布局未稳，单帧判断最容易点偏。
- **歧义放弃**：弱证据同时出现两个以上候选时直接不点，日志记 `popup-ambiguous`。
- **顽固窗口静默**：点 3 次仍没关掉的窗口，该窗口静默 30 秒，不再反复去点。
- 版本 0.12.0 / versionCode 39。

**为什么**
- 用户要求继续提高识别率、继续降误点。识别率的短板集中在「无文案的图片弹窗」和「满屏节点的浮层」；误点风险集中在「单帧弱证据」和「多点候选挑错」。

**影响面/备注**
- 弹窗通道单次扫描仍在 500 节点上限内，E6 只复用同一次 BFS 结果，不额外读节点。
- 弱证据多等一次扫描（≥450ms），换来「点错一次」的概率下降；强证据（E3/E5/E4/E1）不受影响，仍是即时命中。

## 0.11.2 - 2026-10-31 · E5 放开位置闸，修掉京东「关闭浮层活动」漏点

- 实测京东首页那个「关闭浮层活动」：`Button`，bounds `[1064,2170][1220,2222]`，宽 12.8% 屏宽、高 1.9% 屏高，中心 x=93.6%——尺寸没问题，卡在关闭钮位置闸的 92% 上限（它贴在屏幕右缘）。
- 新增 `closeSizeOk()`：只做尺寸与类名闸（宽 ≤22% 屏宽、高 ≤9% 屏高），不看位置；E5 改用它，E3/E4/E1/E2 维持原闸。
- E5 仍要求「文字以关闭开头 + 含活动/广告/浮层/弹窗/推荐/推广/营销」，业务词排除在前。
- 版本 0.11.2 / versionCode 38。

## 0.11.1 - 2026-10-31 · E5 关闭广告浮层 + 工作流升到 node24 Action

**改了什么**
- **E5 证据**：文字以「关闭」开头且含「活动/广告/浮层/弹窗/推荐/推广/营销」时直接命中，不再要求落在屏幕中央偏下。京东首页顶部的「关闭浮层活动」就是这么漏掉的（`startsWith("关闭")` 成立，但 top 区域被位置闸挡下，且页面营销文案分散、卡片包围盒不成立）。
- **服务连接日志**改成读 `PackageInfo.versionName`，不再写死版本号（0.11.0 装上去还打着 `service-connected 0.10.1`）。
- **工作流**：`actions/checkout@v7`、`actions/setup-java@v6`、`gradle/actions/setup-gradle@v6`、`actions/upload-artifact@v7`、`softprops/action-gh-release@v3`，全部 node24 运行时，消掉 Node 20 停用提示；Setup Gradle 加 `continue-on-error`，GitHub 缓存服务偶发 5xx 时只影响速度、不标红（日志里那条 “Our services aren’t available” 就是缓存服务抖动，构建本身是成功的）。
- 版本 0.11.1 / versionCode 37。

**影响面/备注**
- E5 放宽了位置，但仍是「小控件形状 + 明确关闭语义 + 广告词」三重条件，且业务词排除在前；风险面是某些 App 的「关闭活动面板」会被点掉（本就要关）。

## 0.11.0 - 2026-10-31 · 弹窗通道提覆盖：按窗口冷却、全宽关闭按钮、卡片内业务词、新增窗口触发

**改了什么**
- **冷却粒度**：弹窗点击冷却从「整 App 20 秒」改为**按窗口**——同窗口 4 秒内不重复点、最多 3 次，另加 1200ms 全局最小间隔（让 800ms 验证先跑完）。原来一个 App 里连着两个弹窗，第二个会被 20 秒冷却直接放过。
- **E4 证据**：卡片下沿 16% 范围内的全宽文字按钮（「我知道了」「以后再说」「暂不开启」）也可命中，宽度放开到 92% 屏宽、高度到 12% 屏高。这类按钮过不了 `closeCandidate` 的小控件形状闸，此前必然漏。
- **业务词优先**：业务词表从 17 个扩到 23 个（补收货、实名、绑定、注销、退款、提现、转账、银行卡、订单）；判断从「只看屏幕中央区」改为**两道**——先中央区早退，算出营销卡片后再在卡片范围内查一遍。命中业务词整窗放弃，宁可漏营销弹窗。
- **新增窗口触发**：无障碍配置加 `typeWindowsChanged`，`WINDOWS_CHANGE_ADDED` 时只走弹窗通道（400ms 间隔），解决浮层弹窗不改变活动 root、只靠 WSC/WCC 会漏的问题。
- **多窗口扫描**：弹窗通道不再只看 `rootInActiveWindow`，改为扫所有可交互窗口（活动窗口优先，最多 3 个），浮层弹窗常在独立窗口里。
- 手动执行坐标规则后的静默期独立成 `popupSuppressUntil`（8 秒），不再借用弹窗冷却字段。
- 版本 0.11.0 / versionCode 36。

**为什么**
- 用户要求「最大限度自动识别弹窗、最低限度误点」。上一版的漏点集中在：整 App 长冷却、全宽按钮形状闸、业务词只在中央区、浮层窗口不在活动 root；误点集中在业务词表太窄。

**影响面/备注**
- 弹窗通道扫描成本上升（最多 3 棵树 × 500 节点），但只在窗口变化/新增/SUBTREE 变化时触发，且有 400–1800ms 间隔；`NodeFactsCache` 让同一节点的属性只读一遍。
- 业务词命中即整窗放弃，代价是「开通会员立减」这类含业务词的营销弹窗会被放过（漏），这是刻意的取舍。
- 新增 `typeWindowsChanged` 后事件量略增，`THROTTLE_MS` 300ms 仍是第一道闸。

## 0.10.1 - 2026-10-31 · 服务连接留痕（排障用）

- `onServiceConnected` / `onUnbind` 各打一行日志（`service-connected 0.10.1`），并加 5 秒一次的事件心跳（`event <type> <pkg>`），确认装包后无障碍事件是否真的在进来；`builtinScanner` 未初始化时弹窗通道改为报 W 而不是静默返回。
- 为什么：0.10.0 装到机器上之后日志一片空白，无法判断是"没收到事件"还是"没命中"；实测根因是 HyperOS 在重新安装后把 `enabled_accessibility_services` 写成同值不触发重绑，需要先删再写才会重新连接（可用 `adb shell settings delete secure enabled_accessibility_services` 后重设，或在系统设置里关再开一次）。
- 版本 0.10.1 / versionCode 35。

## 0.10.0 - 2026-10-31 · 规则按 App 页面隔离 + 冷却限次 + 返回键/只匹配 + 相对坐标 + 节点属性缓存

**改了什么**
- **规则隔离**：`nodeRulesAsScannerRules` 此前完全不看 `app` 字段，一条淘宝规则会在所有 App 里生效（`maxAreaRatio` 还放宽到 0.3），是明确的误触隐患。现在节点规则与坐标规则都按 **包名 + 页面（Activity 类名，支持只写后缀）** 过滤，扫描器按 `规则版本|包名|页面` 重建；快照详情页新建的规则默认只在该快照的 Activity 生效，规则页显示生效范围。
- **冷却与次数上限**：规则加 `cooldownMs`（默认 1000ms）与 `maxCount`（默认 0 = 不限），动作前过闸，换页面清零。此前只有 900ms 延迟，页面卡住会连点。
- **动作类型**：`action` = click / back / none。back 走 `GLOBAL_ACTION_BACK`（有些弹窗只有返回键能关），none 只记命中不动手。规则页每条规则有「改动作」循环切换。
- **相对坐标**：坐标规则可挂锚点控件（viewId 或文字），落点 = 锚点中心 X + dx、锚点底边 Y + dy，单位 dp，锚点取命中的最小面积节点；找不到锚点才退回屏幕比例。快照详情页新增「相对此控件（推荐无文字按钮）」入口，默认 0,0 = 点该控件本身。
- **节点属性缓存**：新增 `NodeFacts`/`NodeFactsCache`，每个节点的 text/desc/viewId/clickable/visible/bounds 在一次事件内只跨进程读一遍，开屏通道与弹窗通道共用；TTL 1.2s、上限 1500 条、换 App 或换页清空。
- 版本 0.10.0 / versionCode 34。

**为什么**
- 接社区规则库（李跳跳 214 个 App / 528 条）之前必须先有包名隔离，否则等于把 528 条规则全局广播；
- 参考 GKD 的 `activityIds`、`actionCd`、`actionMaximum`、`position` 表达式与 `A11yQueryContext` 节点缓存四套机制，取其思路不搬其代码。

**影响面/备注**
- **行为变化**：老规则没有 `activity` 字段，按「全应用」处理，但从此只在自己那条 `app` 里生效；之前若有跨 App 误点，属本次修正。
- 相对坐标的 dx/dy 是 dp 不是比例，换密度不同的机型仍准；锚点若在新版 App 里改版消失，规则退回屏幕比例（有比例时），否则静默不执行。
- 节点缓存按 `AccessibilityNodeInfo` 的 equals（windowId + sourceNodeId）命中，主线程使用，不加锁。

## 0.8.0 - 2026-10-23 · 抓取悬浮窗（GKD 交互）+ 快照可视化点选 + 快照管理

**改了什么**
- **抓取悬浮窗**：SYSTEM_ALERT_WINDOW 权限 + CaptureBubble（TYPE_APPLICATION_OVERLAY 小圆钮，可拖动）；开启后常驻屏幕，点一下 → 圆钮自隐 → 抓取当前页 → 自动弹回，**不用再下拉通知栏**（广告 3 秒倒计时不再被通知栏路径耽误）；
- 快照列表显示 **App 图标名**（AppLabels，无文本广告也能认出是哪个 App）+ **删除**（带确认）；
- 快照详情改 **可视化点选**：截图上叠加全部节点框（可点击绿框/其余灰框），点图上任意元素即选中（红框高亮，选包含点且面积最小的最具体节点），底部信息条展示详情 + 生成规则（viewId/文本/坐标三选一）；
- tree.json 补 w/h 字段；版本 0.8.0 / versionCode 19。

**为什么**
- 用户实测反馈四连：抓快照抓到通知栏（0.7.2 已修收起逻辑但通知栏路径本身太慢）；快照列表只有包名分不清 App；快照不能删；节点平铺看不懂对不上元素。

**影响面/备注**
- 新增 SYSTEM_ALERT_WINDOW 权限（悬浮窗必需，规则页开关引导授权，或 adb appops）；开关偏好持久化，无障碍服务连接时自动恢复悬浮窗；
- 通知栏「抓取快照」保留（通知栏收起逻辑 0.7.2 已修，两条路径并存）。

## 0.7.2 - 2026-10-23 · 热修：抓快照抓到通知栏的问题

- 用户实测：从通知栏点「抓取快照」时，前台是通知栏自身——截图截到通知栏、控件树抓的也是通知栏节点，毫无用处；
- 修复：触发时若检测到前台为 com.android.systemui（通知栏），先 performGlobalAction(GLOBAL_ACTION_BACK) 收起通知栏，延迟 600ms 再截屏抓树；非通知栏触发则立即抓；
- 兜底：活动窗口仍是系统层时，从窗口列表里找第一个非系统/非自家的应用窗口抓取；成功/失败均有 Toast 与快照日志反馈；
- 版本 0.7.2 / versionCode 18。


## 0.7.1 - 2026-10-23 · 设置页重构：分组列表化，专页专责

**改了什么**
- 设置 Tab 从「所有内容平铺一页」重构为**分组入口列表**：广告跳过（跳过规则与快照）/ 保活（保活与后台）/ 通用（数据与维护），每行标题+副标题+箭头，点击进对应二级页；
- 新增 KeepAliveSettingsActivity（保活与后台：模式/adb 授权/电池优化/自启动/通知/保活日志/边界说明）与 MaintenanceActivity（数据与维护：内存占用/清缓存/清统计）——设置页不再堆内容；
- 首页不变：服务状态+立即自检+广告排行榜；版本 0.7.1 / versionCode 17。

**为什么**
- 用户令：「设置界面乱糟糟，什么东西都铺在这里，你看哪个软件这样设置？」

**影响面/踩坑**
- 纯 UI 重排，无逻辑变化；MainActivity 移除设置页相关字段与处理器（modeText/battery/notif/kaLog/mem/copy/settings_check），保活逻辑迁 KeepAliveSettingsActivity，维护逻辑迁 MaintenanceActivity。

## 0.7.0 - 2026-10-23 · GKD-lite：规则系统 + 快照点选生成规则（用户点选元素自动生成跳过规则）

**改了什么**
- **规则系统（M2）**：`RuleStore` JSON 落盘，规则 = App + 匹配条件（viewId / 文本包含 / 屏幕比例坐标）+ 启用开关；引擎**用户规则优先**于内置关键字（node 类规则复用 NodeScanner，版本号变化自动重建）；
- **快照抓取（M3 前置）**：服务常驻通知带「抓取快照」按钮（动态 receiver，NOT_EXPORTED），点击后 `takeScreenshot`（API 30+，config 已加 canTakeScreenshot）+ 400 节点上限的控件树 JSON 落盘 `snapshots/<时间戳>_<包名>/`（保留 30 份）；
- **快照点选生成规则（M3-lite）**：`RulesActivity`（规则列表：开关/删除；快照列表）+ `SnapshotDetailActivity`（广告截图 + 节点列表，可点击节点排前），点选节点 → 三选一生成规则：按控件 ID / 按文本 / 按坐标（比例坐标，跨分辨率有效）——规则立即生效；
- 设置页新增「快照与规则 ›」入口；版本 0.7.0 / versionCode 16。

**为什么**
- 用户令：「李跳跳 GKD 都是有规则来实现广告跳过的你咋没有？为什么没有那种选择页面元素模拟点击自动生成规则的功能？」——这就是 GKD 的核心闭环：抓快照 → 点选元素 → 生成规则 → 引擎自动跳。

**影响面**
- 新增 2 Activity + 1 receiver（动态注册，无清单权限变化）；规则/快照存 App 私有目录；无联网。

**踩坑/备注**
- window.root.className 是根视图类名（FrameLayout），Activity 类名要从 STATE_CHANGED 事件取（0.5.4 已修的点，本次快照 meta 复用）；
- 酷安广告页实测是 **virtualNode 虚拟节点**（连文本都没有，ids 是哈希）——文本/viewId 引擎对它失明，坐标点按规则是唯一解，印证 per-App 坐标规则的必要性；
- 动态 NOT_EXPORTED 接收器收不到 adb shell 的广播（仅同应用），远程测试需走通知按钮路径。

## 0.6.0 - 2026-10-23 · 引擎升级：viewId 结构匹配（GKD 路数）

**改了什么**
- SkipRule 新增 `viewIds` 字段；内置 `ad-skip-viewid` 规则：**viewIdResourceName 含 "skip"（忽略大小写）即命中**，无需任何文本；
- 国产广告 SDK 的跳过按钮普遍**有 id 无文本**（穿山甲 `tt_splash_skip_btn`、快手 `ksad_*_skip`、各家 `xxx:id/skip_btn`）——这正是酷安/邮箱大师此前零匹配的根因，文本引擎对它们天生失明，GKD 订阅规则的主力手法就是 viewId/结构匹配；
- viewId 命中**免文本长度检查与右上角位置闸**（id 里带 skip 的就是按钮本体）；仍要求可点击祖先 + 可见 + 面积 ≤12%；
- 诊断采样加入 `vid=` 记录：无文本广告的证据入口（下次漏网广告的树里能看到真实 viewId，按它补规则）；
- 版本 0.6.0 / versionCode 15。

**为什么**
- 用户令"好好学学李跳跳 GKD"。

**影响面/备注**
- viewId 匹配全设备生效、无位置假设；覆盖率待真实广告样本验证（酷安/邮箱大师广告填充有时段性，自动化冷启动两轮未出广告，靠日常使用积累样本）；
- SkipRule.patterns 改为有默认值（纯 viewId 规则可省略 patterns）。

## 0.5.4 - 2026-10-23 · 坐标点按跑通：一嗨租车真机实跳（截图证据）

**改了什么**
- per-App 右上角坐标点按（李跳跳同款兜底）全链路跑通：酷安 / 网易邮箱大师 / 一嗨租车（com.ehai）冷启动切入后 0.9s/1.9s/2.9s 朝 (93%W, 6.5%H) 真实手势点三下，专治跳过按钮无可读文本的广告；
- **广告在场闸**：每次点按前核验前台 Activity 类名，含 splash/ad/launch（如一嗨的 LoadingActivity）才真点——无广告的冷启动零误触（实测三次点按全被正确拦截）；
- 版本 0.5.4 / versionCode 14。

**为什么**
- 用户三连实测：酷安/邮箱大师零反应（跳过按钮无可读文本，关键字引擎天然失明）；一嗨租车假记账。关键字路线修到头后，坐标点按是确定性方案。

**影响面**
- 三个 App 的**每次冷启动**都会尝试点按（有广告就跳，没广告被闸门拦下）；坐标点按不记账（无法核验），统计只收文本引擎的验证跳过；其他 App 仍走关键字引擎。

**踩坑/备注（本版三连坑，全是真机调试实锤）**
- ① 调度必须用 `event.packageName` 且放在 root/黑名单判定**之前**：App 切换瞬间 rootInActiveWindow 还是旧窗口（桌面），包名判成桌面直接 return，点按永不调度；
- ② 前台切换事件常在 **4ms 内连发**（桌面→App），任何时间节流（哪怕 300ms）都会恰好吞掉切换事件——该路径只写 map 零开销，节流已删；
- ③ 广告在场闸不能用 `window.root.className`——那是根**视图**类名（恒 FrameLayout 之类），永远不含 splash/ad，闸门会拦掉一切；正确来源是 STATE_CHANGED 事件的 **Activity 类名**；
- 实测证据：一嗨租车 LoadingActivity 开屏（"跳过 3"按钮）→ corner#1 (93%W,6.5%H) ok=true → +1.5s 截图广告已消失、+5s 已进登录页；
- 已知边界：点按坐标固定 (93%, 6.5%)，个别广告按钮位置偏移的 App 后续 per-App 规则化（M2）。

## 0.4.4 - 2026-10-23 · 结构闸门：启动窗口闸 + 右上角锚定闸

- 实锤统计污染源：Via 浏览器开着含「跳过」字样的 ZCode 页面被匹配记账 2 次（假）；com.ehai 4 条为 0.4.1 假账；
- **启动窗口闸**：每 App 仅"新窗口出现后 8s 内"扫描（开屏广告只在此时段存在），浏览器长驻页面不再空转误触；
- **右上角锚定闸**：命中节点中心须在上半屏偏右（cx>40%W, cy<60%H），页面中部「跳过 xxx」文本直接拒绝。

## 0.4.3 - 2026-10-23 · 核验改全窗口扫描 + 控件树落盘诊断

- 一嗨租车假记账根因之一：开屏广告可能是 overlay 窗口，rootInActiveWindow 扫不到 → 误判已消失；verifySkip 改遍历 windows 找目标，全窗口无命中才记账；
- match/giveup 时完整控件树（文本/viewId/可点击/坐标）+ 窗口清单落盘 filesDir/diag/（run-as 可拉）；
- no-match 日志降 VERBOSE 防刷屏（实测 Via 浏览器含「跳过」字样会 13 次/秒全量扫描）。

## 0.4.2 - 2026-10-23 · 玻璃 Tab 栏重做：快照自模糊（不依赖 ROM 开关）

**改了什么**
- `GlassTabBar`（子窗口 blurBehind）**废弃**——真机上系统跨窗口模糊静默不渲染，用户看到的只是 65% 白透明贴片，设置页文字从后面透上来糊成一片（用户实测差评："明明就是透明效果"）；
- 新方案 `GlassBarView`（**快照自模糊，BlurView 库同款原理**）：挂在内容层 OnPreDraw 上，每帧把内容层 1/8 缩微截屏 → CPU 盒式模糊×3 → 放大垫底，叠 70% 白 + 圆角裁剪 + 描边；不依赖任何 ROM 模糊开关，效果全设备一致；继承 LinearLayout，三个 Tab 文字 weight 平分浮在玻璃上；
- 布局：三个页面 ScrollView 包进独立 `blur_content` 容器作模糊目标（**目标绝不能包含玻璃栏自己，否则 draw 自递归 StackOverflow**——首版实测）；
- 版本 0.4.2 / versionCode 7。

**为什么**
- 用户令：Tab 栏必须是真磨砂玻璃（酷安观感），透明贴片不算数；0.4.0 的子窗口方案在荣耀上没效果。

**影响面**
- 滚动期间每帧多一次内容层小区域绘制 + 百余像素的模糊，实测设置页长列表滚动流畅；玻璃栏必须为 `blur_content` 的兄弟节点。

**踩坑/备注**
- 首版把模糊目标设成含玻璃栏自己的 content_frame → `GlassBarView.onDraw` 里 `target.draw()` 无限自递归，StackOverflowError 启动即崩（logcat 栈里全是 onDraw 互调）；
- 玻璃栏从 LinearLayout 换 FrameLayout 时，子 Tab 文字的 `layout_width=0dp + weight` 失效 → 零宽全隐身（截图文字消失），改回继承 LinearLayout 解决；
- 手动安装的 platform-37 已随 0.4.0 就位，compileSdk 37 保留，为将来真上 `SurfaceView.setBlurRegions` 留着（那需要独立玻璃面板 overlay 场景）。

## 0.4.1 - 2026-10-23 · 点击后验证制 + 手势补刀 + 全链路诊断日志（修"记录了但没跳过"）

**改了什么**
- **真机实锤的失败模式**（用户报：一嗨租车广告没跳过、记录却上了）：`performAction(ACTION_CLICK)` 返回 true ≠ 广告被跳过——国产广告 SDK 普遍不理会无障碍点击、只认真实触摸，而旧版把"返回 true"当成功记账；
- **点击后验证制**：点击后 800ms 重扫当前窗口——目标已消失/换了 App → 才记一次跳过；目标还在 → 用 `dispatchGesture` 在目标中心**手势补刀**（模拟真实触摸，最多补 2 次），3 次都没点掉就不记账（诚实统计，失败只进诊断日志）；
- **全链路诊断日志**（TAG=`SkipAdEngine`）：每个非黑名单窗口的扫描结果全量输出——节点数、采样文本（前 20 条）、命中文案、拒绝原因（文本超长/无可点击祖先/祖先面积超限）——酷安、网易邮箱大师"零记录"类的失败从此有据可查；
- 版本 0.4.1 / versionCode 6。

**为什么**
- 用户实测三连失败：酷安/邮箱大师零反应零记录（疑似跳过按钮无可读文本，待诊断日志确认）；一嗨租车假成功（本次修的）。

**影响面**
- 统计口径变了：只记"验证消失"的真跳过，失败不记；补刀手势只点命中目标的中心，配合会话冷却不产生风暴。

**踩坑/备注**
- 验证的"消失判定"不能拿事件的 className 和重扫根节点的 className 比（前者是 Activity 名后者是布局类名，永不相等 → 永远误判已消失），只比包名 + 是否仍命中；
- NodeScanner 把拒绝原因分支从合并 if 拆成 when，文案直接进 lastDebug；
- 真机回归待用户解锁手机后进行（PIN 锁 adb 无法越过），测试入口：冷启动酷安 / 网易邮箱大师(com.netease.mail) / 一嗨租车。

## 0.4.0 - 2026-10-23 · 真·玻璃 Tab 栏（系统跨窗口模糊）+ 底部全沉浸 + compileSdk 37

**改了什么**
- **玻璃悬浮 Tab 栏**：`GlassTabBar` 用依附子窗口（TYPE_APPLICATION_ATTACHED_DIALOG）+ `FLAG_BLUR_BEHIND` + `blurBehindRadius`，走系统对话框同一条 Kawase 模糊管线，真实模糊栏后滚动的页面内容；**三个 Tab 文字放进玻璃窗口内**（玻璃必然盖住底下视图，文字必须在玻璃上面），窗口 NOT_FOCUSABLE＝可点不可焦点，点击回调切页；无模糊环境自动加浓白底退化；
- **底部全沉浸**：删掉底部 inset 垫片，页面内容直接滚到手势条和 Tab 栏底下（尾部留 96dp+inset 清空区），玻璃栏浮在手势条上方 14dp；
- **compileSdk 34→37**（targetSdk 仍 34）：AGP 8.2.2 + `android.suppressUnsupportedCompileSdk=37` 压警告，不冒险升 AGP/Gradle；platform-37 手动解压进 SDK 并手写 package.xml（api-level 整数 37）；
- 版本 0.4.0 / versionCode 5。

**为什么**
- 用户令：Tab 栏要「安卓17的玻璃，不是毛玻璃」≈ 酷安效果；底部安全区也要真沉浸（内容延伸到底）。

**影响面**
- Tab 文字从布局迁进子窗口：`selectTab` 双写（布局 Tab 兜底 + 玻璃 Tab），`currentTab` 统一状态；玻璃创建失败/低版本自动退回自绘底色的普通 Tab 栏，功能无损；无权限变化。

**踩坑/备注**
- **Android 17 玻璃 API 考据**（SDK 37 的 api-versions.xml 对比 36.1 差集）：37 新增 `android.view.BlurRegion` / `RoundedRectBlurRegion` / `SurfaceView.setBlurRegions()`——玻璃片语义，但 SurfaceView 在单窗口打孔模式下"身后"没有可模糊层，实测渲染成黑块；其正确场景是独立 overlay 的玻璃片。当前采用 **31+ 跨窗口模糊管线**（`mBlurEnabled=true` 实测可用，dumpsys 可见 `AtchDlg` 窗口 `blurBehindRadius=98`），后续做独立玻璃面板时再上 BlurRegion；
- **子窗口创建时机**：onCreate 阶段 `decorView.windowToken` 还是 null，addView 必 BadToken——必须推迟到首帧 attach 后（decorView.post 重试），就绪后回调里再隐藏布局 Tab 栏，失败保持兜底底色；
- Android 12+ 有些 ROM 把跨窗口模糊藏在开发者选项，关掉时 `isCrossWindowBlurEnabled=false`，本 App 自动加浓白底不破相；
- platform-37 的 source.properties 里 ApiLevel 写作 "37.0"（minor 版本化），手动装平台时 package.xml 的 api-level 要写整数 37。

## 0.3.1 - 2026-10-23 · 悬浮 Tab 信息架构（首页 / 设置 / 关于）

**改了什么**
- **单 Activity 三 Tab + 悬浮底部胶囊栏**（自定义实现，零新依赖）：首页＝服务状态 + 立即自检 + 广告排行榜；设置＝服务保活（模式/adb 授权/自检）+ 系统权限（电池优化/通知/自启动直达）+ 保活日志 + 应用维护（内存/清缓存/清统计）+ 边界说明；关于＝版本、定位、**隐私红线与权限清单**、开发路线（M1→M4 勾选清单）、开源信息（GitHub/MIT）；
- **砍掉 KeepAliveActivity 二级页**（内容摊平进设置 Tab，层级从"首页→二级页"降为"Tab 直达"）；最近记录保留二级页（长列表适合独立页，从首页排行榜卡进入）；
- Tab 切换原地显隐 + 胶囊高亮（bg_tab_on 浅绿底），悬浮栏 elevation 浮于内容上、随 inset 避开手势条；版本 0.3.1 / versionCode 4。

**为什么**
- 用户令：「菜单层级好混乱，加个悬浮 tab 栏，首页/设置/关于，好好梳理」——原结构首页塞了入口行 + 两个二级页（最近记录/保活）确实绕。

**影响面**
- KeepAliveActivity 及其布局删除（git rm）；Main 视图切换为显隐不重建，刷新逻辑统一在 onResume；无数据/权限变化。

**踩坑/备注**
- 对「桌面为何触发跳过」的结论沉淀：桌面没有广告，是通用关键字规则把**本 App 桌面图标文字里的 "skip"** 当跳过按钮点了（0.3.0 的 HOME 动态拉黑已根治，桌面整体不再扫描）；
- adb 远程验证教训：`input tap` 前必须先 `dumpsys window` 确认前台是我们自己的 App——本轮盲点坐标点进了用户正在用的酷安切了人家的 Tab；坐标换算按 截图像素 × (实际分辨率/截图分辨率) 算。

## 0.3.0 - 2026-10-23 · UI 二级页重构 + 统计数据库化 + 电池/自启动 + 沉浸式

**改了什么**
- **信息架构**：最近记录、保活设置收进二级页（`RecentActivity` / `KeepAliveActivity`），「立即自检」按需求留在首页；保活页补齐：模式与边界说明、adb 授权、**申请忽略电池优化**（新权限 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS，弹系统确认框，状态实时显示）、**去自启动管理**（荣耀管家 `hihonor.intent.action.HSM_STARTUPAPP_MANAGER` → 已知组件 → 应用信息页逐级兜底，荣耀组件实测探测自真机）、去通知设置；保活页明示边界：**只保活 SkipAd 自己，无法替其他 App 保活**；
- **广告排行榜（分应用统计）**：新增 `StatsDb`（SQLiteOpenHelper，零外部依赖）单表事件流，聚合出累计次数/涉及应用数/分应用计数；首页 Top10 行 = 名次 + **真实应用图标 + 应用名 + 比例计数条**，超出部分汇总"还有 N 个应用"；`prune` 只留最近 1000 条事件；
- **最近记录页**：每行图标 + 应用名 + 时间 + 命中文案（图标名称经 `AppLabels` 进程内缓存，卸载应用回退包名+系统默认图标）；清空按钮与首页一致走警示弹窗（清空不可恢复）；
- **应用维护卡**：实时内存占用（自身进程 PSS，一位小数）+ 数据库体积；「清除内存缓存」（仅图标缓存，无数据影响）与「清空统计数据」（红色按钮 + AlertDialog 警示：累计/排行/最近记录全部归零不可恢复）；
- **沉浸式**：主题状态栏/导航栏透明 + `Ui.edgeToEdge`（systemBars+displayCutout inset 落到专用垫片 View），三页全部生效，浅色背景配深色状态栏图标；
- 修复：**桌面图标被当跳过按钮**——HOME 类应用动态拉黑（`CATEGORY_HOME` 解析，不枚举包名，全桌面通吃）；版本 0.3.0 / versionCode 3。

**为什么**
- 用户令：二级页收纳 + 统计样式重做（分应用/图标/排行榜）+ 本地数据库 + 内存占用与清缓存（带影响提示）+ 电池忽略优化 + 自启动入口 + 沉浸式，一次性全做。

**影响面**
- 统计从 SharedPreferences 迁 SQLite，旧统计（3 次误报）未迁移直接清零起算；保活日志环仍在 SP；事件表 1000 条上限，库体积有界；新增权限 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 属运营性，红线（无 INTERNET/存储/位置）不变。

**踩坑/备注**
- **真机抓到自点 bug**：荣耀桌面（com.hihonor.android.launcher）不在 M1 静态黑名单里，主屏上的「SkipAd」图标文字含 skip，被引擎连点 6 次（App 不断自己打开）；修复后桌面待 12 秒零记录；
- Kotlin 字符串模板会把 SQL 里的 `$_id` 当变量解析（Unresolved reference），建表语句改用列名常量；
- 内存 PSS 用 `ActivityManager.getProcessMemoryInfo`，系统对高频调用有节流，本 App 只在 onResume 刷新一次，无碍；
- 荣耀启动管理页无公开直达开关，action + 组件链兜底到应用信息页已在真机登记组件名。

## 0.2.0 - 2026-10-23 · 无障碍保活 + 首次真机部署

**改了什么**
- 新增 `keepalive/` 三件套：`KeepAlive`（保活中枢：配置态/运行态双检查、静默复活写入、周期 Job 调度、掉线本地通知、复活冷却阀）、`KeepAliveJobService`（JobScheduler 原生 15 分钟周期自检，persisted 跨重启，刻意不引 WorkManager 保持零重型依赖）、`BootReceiver`（BOOT_COMPLETED + MY_PACKAGE_REPLACED 兜底，开机/升级后立即尝试恢复）；
- 服务本体加 `onUnbind` 钩子：被解绑后的黄金几秒进程还活着，延迟 1.5s 自检——静默模式当场拉起，提醒模式立刻发通知；周期 Job 继续兜底"进程被整体杀掉"的场景；
- 分级保活：①**静默复活** = 电脑 adb 授权 WRITE_SECURE_SETTINGS 后，检测到自身服务掉线就把服务名写回 enabled_accessibility_services 并置 accessibility_enabled=1，系统自动重绑；写回分两路——配置缺失走单次追加（干净拉起），配置在但没绑定（开机被 ROM 拦）才走两段式制造变更；②**提醒模式** = 默认零授权，掉线发本地通知引导去设置页；
- 防震荡三阀：复活冷却 30s（`isRunningNow` 在系统重绑过渡期会滞后返回 false，没有冷却会震荡成每秒几十次的活循环，真机首测实锤后修）、`scheduleJob` 幂等（`getPendingJob` 已注册不重排，掐断"重连→重排 Job→Job 立即首跑"的反馈回路）、两段式写入仅在陈旧绑定场景启用；
- UI 新增「无障碍保活」卡：授权状态、一键复制 adb 授权命令、立即自检按钮；Android 13+ 首次打开请求通知权限；MainActivity 服务状态判断统一走 KeepAlive；StatsStore 抽出通用 logEvent（保活事件与跳过记录同环展示），服务连接/复活均留痕；
- Manifest：新增 RECEIVE_BOOT_COMPLETED / POST_NOTIFICATIONS / WRITE_SECURE_SETTINGS（tools:ignore ProtectedPermissions）；**红线不变——无 INTERNET / 存储 / 位置**；versionCode 2 / versionName 0.2.0；
- 构建配置：Gradle wrapper **8.2→8.7**（本机 JDK 21 最高只配 Gradle 8.2 不兼容，AGP 8.2.2/Kotlin 1.9.22 不动）；wrapper 发行包源改腾讯云镜像；settings.gradle 加阿里云镜像源（google/central 镜像在前、官方源兜底）——国内直连 mavenCentral 慢到卡死首建（102MB 缓存跑了 14 分钟没完，换镜像后全量解析+编译 76 秒）。

**为什么**
- 用户令：装机前先集成无障碍保活（服务被 ROM 杀 / 升级被关是类李跳跳 App 的头号痛点），原排 M3/M4 提前落地。

**影响面**
- 系统设置只写 enabled_accessibility_services / accessibility_enabled 两项，且仅在检测到自身服务掉线时写；授权静默后用户手动关闭也会被周期任务拉起（UI 有说明，撤销授权即回到提醒模式）；被一键强停后 App 处于 stopped 态、一切调度失效，需打开一次 App 恢复。

**踩坑/备注**
- **真机首测抓到两个保活 bug 并当场修掉**（荣耀 BKQ-AN10 / Android 17 实测）：① 热循环——最初"固定两段式写入 + 每次连接都重排 Job + isRunningNow 过渡期滞后"三者叠加，杀服务后日志出现同秒几十对"掉线→复活→连接"，极端时设置值被写空；修复=冷却阀 + 幂等调度 + 两段式只用于陈旧绑定。② 修掉热循环后暴露无快速触发——周期 Job 最长 15 分钟才跑，杀掉后服务干等；修复=服务加 `onUnbind` 黄金几秒自检。**最终复测通过：09:34:57 杀 → 09:35:00 自动复活，仅一次，30 秒稳定**；
- 首次构建在 Windows 工作站打通：本机 SDK 缺 android-34 / build-tools 34.0.0，已用 cmdline-tools 11 补齐；开发机 JAVA_HOME 是 JDK 21（DevEco JBR），故升 Gradle wrapper；本机 local.properties 指 D:\Program Files\Android-SDK\Sdk（gitignore 内，仅本机）；M1 代码一次编译通过率很高，仅 JobInfo/JobScheduler 导错包（在 android.app.job 非 android.app）、FEEDBACK_ALL 应为 FEEDBACK_ALL_MASK 两处小错；
- **已知行为（M2 待解）**：全局关键字会命中系统页面里含"跳过"的可点击节点（实测误点系统设置 3 次），4s 窗口冷却兜住了频次；per-App 规则（M2）才是根治；
- WRITE_SECURE_SETTINGS 是 signature 级：清单声明 + `adb shell pm grant` 手动给才生效，属"用户显式授权"而非悄悄索权；Android 13+ 侧载应用的「受限设置」会拦设置页里的手动开关，但 adb settings put / 本 App 静默写入不受影响；
- BOOT_COMPLETED receiver 用 exported=true：protected broadcast 仅系统发得出，无安全面、跨 ROM 兼容最稳；
- 荣耀 ROM 还需用户在 启动管理 里放行自启动（UI 有提示）；adb 调试坑：Git Bash 非登录 shell 会丢 MSYS_NO_PATHCONV，`adb shell` 里的 `/sdcard` 路径被转换成本地盘路径，必须命令前补 `MSYS_NO_PATHCONV=1`。

## 0.1.0 - 2026-10-22 · 节点1：M1 骨架 + 通用跳过引擎

**改了什么**
- 全新仓库。Kotlin + minSdk 26 / targetSdk 34 / AGP 8.2.2 / Gradle 8.2 / Kotlin 1.9.22，单模块，依赖仅 core-ktx + appcompat；
- 核心链路落地：`SkipAccessibilityService`（事件节流 150ms + 包名黑名单 + 会话冷却 4s）→ `NodeScanner`（BFS 遍历，双上限 800 节点/400ms；多语言关键字 + 倒计时正则；text/contentDescription 双查；沿父链找 clickable 祖先）→ `ClickPerformer`（ACTION_CLICK → 祖先逐级 → dispatchGesture 坐标兜底）；
- 防误触三保险：节点文本 ≤24 字、可点击祖先面积 ≤12% 屏、同窗口冷却；
- UI：服务状态卡（含跳转系统设置引导）、跳过统计、最近日志（50 条 ring buffer，SharedPreferences）；
- 文档：`docs/design.md`（五层匹配/快照截屏方案/规则格式/红线清单）、README、本 CHANGELOG；
- **Manifest 零权限**：不申请 INTERNET/存储/任何权限（隐私红线，永久保持）。

**为什么**
- 用户的类李跳跳自用需求；M1 先用"通用关键字 + 防误触约束"覆盖 ~80% 常规开屏，后续节点再加 per-App 规则与调试工具。

**影响面**
- 全新仓库，无存量影响。未经真机验证，预期下一节点在 Android Studio 首次构建并真机跑通。

**踩坑/备注**
- 本节点在 VM103（无 Android SDK/JDK）上完成，**代码未编译验证**：gradle wrapper 已用 Gradle 8.2 官方发行版生成，明天任何电脑 clone 后 Android Studio 直接可开；
- 有意不调用 `AccessibilityNodeInfo.recycle()`（API 33+ 已废弃，低版本不回收仅轻微内存压力，见 NodeScanner 注释）；
- `isAccessibilityTool` 属性写在服务配置 XML（API 31+ 强制声明要求，低版本系统忽略该属性不报错）；
- 图标用纯 XML adaptive icon（mipmap-anydpi-v26），minSdk 26 恰好全覆盖，无需 PNG 兜底；
- colors.xml 初版手滑混入一行 string 占位符，已修（历史见 git 历史）。
