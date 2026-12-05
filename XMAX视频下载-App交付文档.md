# XMAX 视频下载（Android）交付文档

> 更新日期：2026-12-05　版本：v1.5（versionCode 6）
> 一句话说明：**解析能力已内置到 App，手机单独联网即可解析下载；v1.5 把桌面端的微信视频号解析移植进手机端（`weixin.qq.com/sph/…` 分享链接直接可用），v1.4 补上的断线重连、断点续传与多档画质继续有效。**

---

## 一、交付物

| 交付物 | 路径 | 说明 |
| --- | --- | --- |
| 安装包 | `D:\projects\short_videos\XMAX视频下载-v1.5.apk` | 约 14.9 MB（15,650,909 字节），debug 签名，可直接侧载安装 |
| 源码工程 | `D:\projects\short_videos\XMAXVideo` | Gradle + Kotlin 工程，可用 Android Studio 打开 |
| 内置解析引擎 | `XMAXVideo\app\src\main\java\com\xmax\videodownload\parse\` | 6 个平台解析器 + 路由引擎 |
| 界面风格定义 | `XMAXVideo\app\src\main\res\values\{colors,styles,themes}.xml` | 红色主题、磨砂卡片、按钮/输入框样式 |
| 桌面端（无关但同项目） | `D:\tools\sv-studio` | Electron 版 XMAX，v1.11.0 便携版 |

安装包元信息：

```
包名      com.xmax.videodownload
版本      versionName 1.5 / versionCode 6
minSdk    29（Android 10）
targetSdk 29
应用名    XMAX 视频下载
```

---

## 二、本次变更（v1.4 → v1.5）

1. **微信视频号解析（移植桌面端 v1.13 线路）**：新增 `parse/ChannelsParser.kt`，支持 `weixin.qq.com/sph/…` 公开分享链接与 `channels.weixin.qq.com/finder-preview/…` 官方预览链接。视频号数据锁在微信生态内，公开平台接口拿不到，与桌面端走同一条路：社区免费接口 `api.bugpk.com`，主线路 `wxsph`、兜底聚合线路 `short_videos`，任一条返回成功即用；两条都失败时把各自原因拼出来（「专用线路：…；聚合线路：…」），不再只报「接口未返回」。
2. **直链适配下载内核**：接口返回的腾讯 CDN 直链（`finder.video.qq.com/251/…/stodownload`）实测支持 `Range`（HTTP 206、`video/mp4`），无需登录 Cookie，直接复用现有的分段下载 + 断点续传；`Names.refererFor` 补了 `finder.video` / `channels.weixin` → `https://channels.weixin.qq.com/`，下载时自动注入。
3. **平台识别与文案**：`Names.platformOf` 加视频号判定（结果卡平台徽章显示「视频号」），解析页副标题改为「抖音 · 快手 · 小红书 · B站 · 微博 · 视频号」，输入框提示同步更新。
4. **单测**：新增 `ChannelsParserTest` 5 条——成功响应映射、主线路失败回退聚合线路、双线路失败带出各自原因、成功但无直链报错、只认视频号链接。为了让 `org.json` 在本地 JVM 单测里真正可用，`testImplementation` 加了 `org.json:json:20240303`（Android 自带的是空壳实现，调用即抛 `not mocked`）。
5. **版本号**：versionCode 5 → 6，versionName 1.4 → 1.5。

> 视频号解析依赖第三方免费接口 `api.bugpk.com`（可用性 / 限流不受本软件控制），且接口返回的直链带时效签名（响应里 `extra.expire_time`，实测约 12 小时），过期后需重新解析；仅支持公开分享内容，请只下载本人创作或已获授权的内容。

---

## 三、v1.4 已包含（仍然有效）

1. **断线重连 + 断点续传（对齐桌面端 v1.14）**：抖音等 CDN 直链带时效签名，长视频下到一半常被 403 掐掉，以前只能失败后重新解析、从 0 重下。现在任务里保留**原始分享链接**，遇到 403/404/410、连接被掐、分片不完整、读超时，自动重新解析换新直链（最多 3 次），任务行显示「连接中断，正在重新解析（n/3）…」。
2. **分片级续传**：每个分片单独落成 `cacheDir/xmax_dl/parts-<taskId>/seg-N`，重连后已完成的段直接从磁盘回灌，只补没下完的那几片；`meta.txt` 记录总长度，换链接后长度变了就整批作废重下，宁可多下也不拼坏文件。磁盘写入 / 保存失败不重连——换链接没用。
3. **多档画质可选**：解析结果卡片新增「画质」下拉（原画 / 1080p / 720p / 540p，带体积估算），选择写入 `Prefs` 下次沿用。抖音 3 分钟竖屏原画常 50 MB 起步，选 720p 能省一半以上；文件名自动加 `_720p` 后缀，重新解析时按同一档位取流。
4. **解析提速**：以前每次解析都要额外请求一次 `aweme.snssdk.com/aweme/v1/play/` 走 302 拿「原画」，手机网络下这一跳经常十几秒。现在只要详情接口的 `bit_rate` / `bitRateList` 里已经有 CDN 直链就直接用，跳过 302；拿不到直链才回退原画解析。实况照片的多条 `vid` 解析也从串行改成最多 6 路并发。
5. **修掉续传必崩**：缓存分片没有占用信号量，写入端却对它 `release()`，kotlinx `Semaphore` 直接抛 `IllegalStateException`——恢复下载的第一秒就崩。改为只有真正走网络的分片才归还许可，并补了 JVM 单测守住这条路径。
6. **并行任务**：前台服务最多同时跑 2 个任务（对齐桌面端的并行任务视图），其余排队自动接上。每个任务一条独立进度通知（下拉栏可分别看到文件名与百分比），常驻通知改成汇总「n 个任务下载中」+ 总体进度；完成 / 失败各弹一条可点击的结果通知，取消则静默移除。
7. **版本号**：versionCode 4 → 5，versionName 1.3 → 1.4。

### v1.3 已包含（仍然有效）

1. 修掉设置页闪退（MaterialSwitch 的 `SwitchCompat.makeLayout` NPE），改为纯 Canvas 自绘 `TogglePill`。
2. 线程选项改成一行 4 个等宽分段按钮，选中红底白字。
3. 输入框改为 OutlinedBox 描边风格，聚焦时描边转主红。

### v1.2 已包含（仍然有效）

1. **新图标**：按 `C:\Users\Administrator\Desktop\1794703037957.png` 重制全套图标——红渐变底 + 白色「播放 + 下载」组合图形，含 5 个密度的 legacy 方图、圆形图标和自适应前景。
2. **红色磨砂界面**：整屏改为暖白 + 红色氛围光背景，卡片用半透明玻璃填充 + 细红描边 + 大圆角（26–28dp），底部导航为悬浮药丸玻璃条，整体向 iOS 观感靠拢。
3. **按钮阻尼感**：所有主按钮换成自研 `DampedButton`，按下 0.955 缩放 + 系统轻触反馈，抬起用 `OvershootInterpolator(2.4f)` 回弹。
4. **多线程分段下载**：新增 `SegmentedDownloader`，网络侧多路并发取、磁盘侧单队列顺序落盘，慢盘不再「线程越多越慢」。
5. **下载线程可调**：设置页新增「下载加速」，可选自动 / 单线程 / 4 线程 / 6 线程，默认自动。
6. **剪贴板自动识别**：回到前台时若剪贴板是受支持的分享链接，自动填入输入框；输入框为空则直接开始解析。
7. **页面转场**：切换底部导航时淡入 + 上移 18dp，240ms 缓出。

---

## 四、界面与交互说明

| 元素 | 规格 |
| --- | --- |
| 主色 | `#E8212B`（按下 `#B21219`） |
| 页面背景 | `bg_app.xml`：白→暖白线性渐变 + 顶部红色柔光 + 底部浅红晕 |
| 卡片 | `bg_glass`：白 91% 不透明填充、1dp 红色 10% 描边、26dp 圆角、5dp 阴影 |
| 输入框 | Material OutlinedBox，18dp 圆角、1dp 浅红描边，聚焦时 1.5dp 主红描边 |
| 底部导航 | `bg_dock`：上圆角 30dp 的玻璃条，选中项红色图标 + 红色粗体文字 |
| 按钮 | 高 52dp、17dp 圆角、15sp 粗体；描边按钮 1.5dp 红边透明底 |
| 开关 | 自绘 `TogglePill`：52×32dp 胶囊 + 白色滑块，按压 0.93 缩放回弹 |
| 线程分段按钮 | 高 40dp、14dp 圆角、12.5sp 粗体，4 个等分一行，选中红底白字 |
| 标签徽章 | `bg_chip`：10dp 圆角、浅红底、红色 11.5sp 粗体 |

底部导航仍为三页：**解析下载 / 任务 / 设置**。顶部自定义 header 显示「XMAX」标题、副标题和版本胶囊（自动读取 `BuildConfig.VERSION_NAME`）。

---

## 五、安装与使用（手机端）

1. 把 `XMAX视频下载-v1.5.apk` 传到手机（微信文件传输助手 / 数据线 / U 盘均可），点击安装，允许「安装未知来源应用」。
2. 首次打开授予通知权限（下载进度依赖前台服务通知）。
3. 解析页：粘贴分享文案或链接 → 点「解析」→ 结果卡片出现封面、标题、平台徽章、媒体统计。
4. 点「下载视频」或「下载图集」→ 自动跳转任务页，可在通知栏看进度。
5. 文件保存位置：**系统「下载 / XMAX」目录**（MediaStore，无需存储权限即可在 Android 10+ 访问）。

> 不需要电脑，不需要和电脑同一 Wi-Fi，不需要任何服务器。

### 下载加速怎么选

| 选项 | 适用场景 |
| --- | --- |
| 自动（默认） | 按文件大小自动决定 1–6 路并发，绝大多数情况选它 |
| 单线程 | 直链不稳定、服务器频繁返回 403/断流时更稳 |
| 4 / 6 线程 | Wi-Fi 好、想压满带宽时手动指定 |

分段下载的实际并发还会被安全上限约束（最多 6 路、单段 512KB–4MB、在途数据不超过 48MB），避免把内存和磁盘写队列压垮。服务器不支持 Range 时自动回退单线程。

同时排队多个文件时，最多 2 个任务并行（各任务内部再按上面的线程数并发），其余按入队顺序自动接上；每个任务在通知栏有独立进度条。

---

## 六、支持的平台与限制

| 平台 | 支持内容 | 是否需要 Cookie | 备注 |
| --- | --- | --- | --- |
| 抖音 | 视频（原画 / 1080p / 720p / 540p 可选）、图集、实况照片 | 否 | 直链带时效，过期自动重连续传 |
| 快手 | 视频、图集 | 是（默认为空） | 与原 PHP 版一致，未登录时可能解析失败 |
| 小红书 | 视频、图集、实况 | 是（默认为空） | 同上，风控较严 |
| B站 | 视频（含分 P） | 否 | 高码率可能需要登录，普通清晰度可用 |
| 微博 | 视频、图集 | 否 | — |
| 视频号 | 视频 | 否 | 走 api.bugpk.com 第三方接口，直链带时效签名，过期需重新解析 |

已知限制：

- 快手、小红书在无 Cookie 时可能返回空结果或报错，属于平台风控，不是 App 缺陷；如需稳定可后续做扫码登录取 Cookie。
- 平台接口随时可能变更，解析失败时优先提示「可在设置中改用自定义解析接口」。
- 部分直链有 Referer 防盗链，下载时已按平台自动注入 Referer。
- 分段下载需要服务器支持 `Range`，不支持时会探测到并回退单线程，速度按单连接算。

---

## 七、技术架构

### 目录结构

```
XMAXVideo/
├─ settings.gradle.kts        阿里云 Maven 镜像（google/central/gradle-plugin）
├─ build.gradle.kts           AGP 8.5.2 + Kotlin 2.0.21
├─ local.properties           sdk.dir 指向本机 Android SDK
└─ app/src/main/
   ├─ AndroidManifest.xml     INTERNET / 前台服务 / 存储（maxSdk 29）
   ├─ java/com/xmax/videodownload/
   │  ├─ App.kt               通知渠道 xmax_downloads
   │  ├─ MainActivity.kt      底部导航（解析 / 任务 / 设置）+ 页面转场
   │  ├─ data/Prefs.kt        接口地址、内置解析开关、下载线程数
   │  ├─ data/Names.kt        UA、URL 提取、平台判定、Referer、文件名/扩展名/MIME
   │  ├─ net/Models.kt        ParsedContent / VideoPart / LivePhoto / ParseException
   │  ├─ net/ParseApi.kt      远端自定义接口解析（回退方案）
   │  ├─ parse/PlatformParser.kt   解析器接口
   │  ├─ parse/HttpClient.kt       OkHttp 单例，统一 UA、GET/POST/跟随跳转
   │  ├─ parse/LocalParseEngine.kt 按链接路由到对应平台解析器
   │  ├─ parse/{Channels,Douyin,Kuaishou,Xiaohongshu,Bilibili,Weibo}Parser.kt
   │  ├─ download/DownloadCenter.kt      StateFlow 队列表
   │  ├─ download/DownloadService.kt     前台服务：探测 → 分段/单流 → 入库
   │  ├─ download/SegmentedDownloader.kt 多路并发取 + 单队列顺序写 + 分片断点（v1.4）
   │  ├─ download/MediaSaver.kt          MediaStore 写入 Download/XMAX
   │  └─ ui/                    解析页 / 任务页 / 设置页 / 列表适配器 / DampedButton
   ├─ test/…/SegmentedDownloaderTest.kt  断点续传 JVM 单测（v1.4）
   ├─ test/…/ChannelsParserTest.kt       视频号解析 JVM 单测（v1.5）
   └─ res/                      布局、主题、图标、底部导航菜单
```

### 解析调用链

```
ParseFragment.parseLink()
  └─ Prefs.useLocal() ?
       ├─ true  → LocalParseEngine.parse(text)        // 全程在 Dispatchers.IO
       │            ├─ Names.extractUrl(text)
       │            ├─ 依次 matches: Channels / Douyin / Kuaishou / XHS / Bilibili / Weibo
       │            └─ ParsedContent(..., videos[], images[], livePhotos[], qualities[])
       └─ false → ParseApi.parse(apiBase, text)       // 电脑端 PHP 接口
  → showResult() → DownloadCenter.enqueue() → DownloadService.start()
```

### 下载调用链（v1.4）

```
DownloadService.runTask(task)
  └─ 循环：首次 + 最多 3 次重连
       ├─ probe(request)                     // Range: bytes=0-0 → 总长度 + 是否支持分段
       ├─ planConnection(total, requested)   // 自动 / 单线程 / 4 / 6，受 6 路上限与文件大小约束
       ├─ connections > 1 ?
       │    ├─ 是 → SegmentedDownloader.download(..., partDir)
       │    │        ├─ N 个 worker：已有 seg-N 直接回灌，其余 Range 拉取 → Channel 投递
       │    │        ├─ 1 个 writer：按段序 FileOutputStream 顺序写 + fd.sync()
       │    │        └─ 完成 → 校验长度 → MediaSaver 入库 → 清 partDir
       │    └─ 否 → downloadSingle(...)      // 单流直接写 MediaStore
       └─ 网络类异常（403/404/410/断流/超时/分片不完整）
            ├─ refreshUrl(task)：用 sourceUrl 重新解析，按 qualityKey 取新直链
            ├─ 成功 → 保留 partDir，只补缺失分片（总长度变了则整批作废）
            └─ 失败 / 超 3 次 / 磁盘错误 → markFailed
```

### 数据模型

```kotlin
ParsedContent(
  platform, sourceUrl, title, author, cover, description, url,
  videos: List<VideoPart>, images: List<String>, livePhotos: List<LivePhoto>,
  qualities: List<QualityOption>   // v1.4：多档码流 key / label / url / size / estimated
)

DownloadTask(
  id, url, fileName, kind, referer,
  sourceUrl,    // v1.4：原始分享链接，直链过期用它重新解析
  qualityKey    // v1.4：选中的档位，重连时沿用
)
```

---

## 八、编译与打包

### 环境（本机已验证）

| 项 | 值 |
| --- | --- |
| JDK | `D:\jdk-21.0.11` |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk`（platform 34、build-tools 34.0.0） |
| Gradle | 8.7（wrapper，已配置阿里云镜像，无需梯子） |
| 构建类型 | debug（默认签名，非正式发布签名） |

### 命令

```powershell
# 在工程目录执行
cd D:\projects\short_videos\XMAXVideo
$env:ANDROID_HOME="C:\Users\Administrator\AppData\Local\Android\Sdk"
$env:JAVA_HOME="D:\jdk-21.0.11"
.\gradlew.bat assembleDebug --no-daemon
```

产物：`XMAXVideo\app\build\outputs\apk\debug\app-debug.apk`

### 改版本号

`XMAXVideo\app\build.gradle.kts`：

```kotlin
versionCode = 6
versionName = "1.5"
```

### 图标重新生成

图标位图由脚本生成，源图放在桌面：`D:\projects\short_videos\.tmp_bench\make_icons.py`

```powershell
python .tmp_bench\make_icons.py      # 输出 5 个密度的 ic_launcher / _round / _foreground
python .tmp_bench\icon_preview.py    # 生成 .tmp_bench\icon_preview.png 对比预览
```

脚本要点：从源图按亮度抠出白色前景（红底全透明），`CONTENT_RATIO = 0.47` 控制自适应图标里图形占画布的比例，`CARD_RADIUS_RATIO = 0.225` 控制 legacy 图标的圆角。

### 安装（有 adb 时）

```powershell
adb install -r "D:\projects\short_videos\XMAX视频下载-v1.5.apk"
```

---

## 九、回退方案：改回电脑端 PHP 解析

解析服务仍在仓库：`D:\projects\short_videos\api\sv.php`（及 `douyin/`、`kuaishou/`、`xiaohongshu/`、`bilibili/`、`weibo.php`）。

1. 电脑启动服务：

   ```powershell
   cd D:\projects\short_videos
   php -S 0.0.0.0:8080
   ```

2. App 设置页关闭「使用内置解析」开关。
3. 接口地址填 `http://<电脑局域网IP>:8080/api/sv.php`（例如 `http://192.168.1.8:8080/api/sv.php`），保存。
4. 手机与电脑需在同一 Wi-Fi；`api/sv.php` 的 `$allowedHosts` 需包含电脑 IP。

---

## 十、验证情况与已知风险

已完成：

- `assembleDebug` 编译通过（Gradle 输出 BUILD SUCCESSFUL）。
- 包信息校验（aapt2 badging）：versionCode 6 / versionName 1.5 / minSdk 29 / targetSdk 29。
- `:app:testDebugUnitTest` 7/7 通过：
  - 断点续传（2 条）：8 MB 文件预置 7 个完成分片，只发出 **1 次** Range 请求（最后一片），拼出的文件与原文件逐字节一致；`meta.txt` 记录的总长与本次不一致时，旧分片整批作废、全部重下，不拼坏文件。
  - 视频号解析（5 条）：成功响应映射（标题 / 作者 / 封面 / 直链 / 平台徽章 / 请求 Referer）、主线路失败自动回退聚合线路（2 次请求）、双线路失败拼出各自原因、成功但无直链报错、只认视频号链接。
- APK 的 dex 内已确认含新文案「视频号」「专用线路」「聚合线路」「没有可用的视频地址」「api.bugpk.com」。
- APK 内已确认包含 5 个密度的 `ic_launcher.png`、`ic_launcher_round.png`、`ic_launcher_foreground.png`，以及 `mipmap-anydpi-v26` 的自适应图标与 `drawable/ic_launcher_background.xml`。
- 图标预览图（legacy / round / adaptive 三版对比）已人工确认留白合适。
- 资源引用全部通过 AAPT2 校验（无缺失颜色、样式、字符串）。

真机验证（华为 NOH-AL00 / Android 12 / arm64-v8a / density 560，USB 连接 adb）：

| 项 | 结果 |
| --- | --- |
| 设置页闪退 | 修复前必现崩溃（`SwitchCompat.makeLayout` NPE）；修复后连点多次不崩，`logcat -b crash` 无 FATAL |
| 线程分段按钮 | 4 个一行等宽，「4 线程」选中红底白字并 toast「已设为 4 线程」，`isSelected` 状态切换正确 |
| TogglePill | 开/关两态、滑块动画、副文案「已开启 · 手机独立完成解析」/「已关闭 · 走你自己填的解析接口」联动正确 |
| 输入框描边 | 圆角描边完整，聚焦时描边转为主红，无粗黑底线 |
| 解析链路 | 关闭内置解析并指向本地 mock 接口后，解析出标题 / 平台徽章 / 描述 / 「视频 1 段」并正常渲染结果卡（封面为空时封面卡自动隐藏） |
| 分段下载端到端 | 20 MB 直链（支持 Range）下载成功，落到 `/sdcard/Download/XMAX/本地测试视频 20MB.mp4`，字节数精确 20971520；任务页显示「已完成 · 20.0 MB · 点击打开」 |
| 视频号解析（v1.5） | 输入 `https://weixin.qq.com/sph/AnjnoyNdwp` 点解析，结果卡正常渲染：封面、标题、「视频号 · 学术蒟蒻」徽章、「视频 1 段」；5 秒内出结果 |
| 视频号下载（v1.5） | 点「下载视频」后任务页显示「已完成 · 2.2 MB · 点击打开」，落盘 `/sdcard/Download/XMAX/PHP2Shell（CVE-…）.mp4`，**2,331,502 字节与接口 `size` 完全一致**；ffprobe 校验为 h264 + aac / 720×1280 / 43.4s，可播放 |
| 视频号错误提示（v1.5） | 无效链接 `weixin.qq.com/sph/INVALIDTEST01` 弹出「专用线路：此内容暂时无法播放；聚合线路：此内容暂时无法播放」，两条线路原因都带出，不再出现「接口未返回」 |

视频号线路探测（PC 上用 curl 对同一接口实测，接口行为与 App 内一致）：

| 项 | 结果 |
| --- | --- |
| 接口存活 | `api/wxsph` 与 `api/short_videos` 均可达，无效链接返回 `{"code":404,"msg":"此内容暂时无法播放"}` |
| 真实分享链接 | `weixin.qq.com/sph/AnjnoyNdwp` 返回 `code 200`，含 title / author.name / cover / 1080p 直链（2.33 MB），`extra.expire_time` 约 12 小时 |
| 直链下载 | `finder.video.qq.com/251/20302/stodownload` 带 Android UA、**不带 Referer** 请求 `Range: bytes=0-1023` 返回 `206` + `video/mp4`，分片下载内核可直接吃 |

未完成 / 风险：

- debug 签名，安装时会出现「未知来源」提示；如需分发建议配置正式签名。
- 快手、小红书 Cookie 为空，解析成功率取决于平台风控策略。
- 磨砂玻璃效果在 Android 10/11 上是半透明填充 + 描边的近似实现，没有真正的实时高斯模糊（`RenderEffect` 需要 API 31+，且对列表滚动有性能代价）。
- 分段下载的真机吞吐只用本机 mock 直链（localhost 反向隧道）验证过，真实平台的 CDN 限速与直链时效未覆盖。
- 视频号在 v1.5 已做真机端到端；接口仅返回单一档位（响应 `quality` 标称 1080p，实际流为 720×1280），因此画质下拉不显示，属预期行为。
- 视频号接口是第三方免费服务，随时可能限流或下线；直链带时效签名，长时间挂起再下载会 403，重连会重新解析换新链。

---

## 十一、后续可做

1. 逐平台真机回归（抖音 / 快手 / 小红书 / B站 / 微博 / 视频号）：重点看真实 CDN 下的分段吞吐，以及直链过期、403 时能否正确回退单线程；视频号优先补端到端实测。
2. 给 API 31+ 做真正的背景模糊（`RenderEffect` + `View.setRenderEffect`），低版本保持现在的近似方案。
3. 快手 / 小红书登录取 Cookie（WebView 登录后写 SharedPreferences）。
4. 解析结果缓存、失败重试；断点分片目前只在同一次任务生命周期内复用，App 被杀后队列与 `parts-<id>` 目录都不会恢复，可考虑持久化。
5. 正式签名 + release 包 + 混淆规则。
6. 下载任务持久化：现在任务列表只在内存（`DownloadCenter` 的 StateFlow），App 被系统杀掉后列表清空，已下载文件仍在。
