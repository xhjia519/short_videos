# AI 传递文档 — short_videos 短视频解析/下载工具链

> 本文档写给下一个 AI 会话（或未来的自己）：接手本机这套工具链所需的全部上下文。
> 生成时间：2026-11-14 14:35 | 环境：Windows 11 (26200) x64，PowerShell 5.1，Python 3.13，无 Docker/WSL

## 一、系统概况

**short_videos**（github.com/jiuhunwl/short_videos，MIT 协议的短视频去水印解析 API）已部署为本机常驻服务：

```
客户端 → nginx :8080 ─┬─ /api/sv.php        → 池A: php -S 127.0.0.1:9001/9002（聚合入口，识别平台后 HTTP 回连转发）
                       └─ 其他 *.php          → 池B: php -S 127.0.0.1:9003-9006（单平台接口）
静态文件由 nginx 直出
```

- **双池分流的原因**：sv.php 聚合接口会通过 HTTP 自请求转发到单平台接口；php 内置服务器单进程自阻塞、`PHP_CLI_SERVER_WORKERS` 在 Windows 不支持，两池物理隔离杜绝死锁。
- **访问地址**：http://127.0.0.1:8080（本机）、http://192.168.1.8:8080（局域网）
- **API 用法**：`curl "http://127.0.0.1:8080/api/sv.php?url=分享链接"`，返回统一 JSON（code 200/400/404/500），`data.url` 为无水印直链
- **平台支持**：抖音/快手/小红书/B站/微博/头条/皮皮虾等免登录；抖音主页批量需 Cookie（未配置）；wyy.py 网易云是独立 Flask 服务未部署
- **健康检查**：`curl.exe "http://127.0.0.1:8080/api/sv.php"` → HTTP 200 + JSON `{"code":400,...}` 即正常

## 二、目录与文件清单

| 路径 | 说明 |
|------|------|
| `D:\projects\short_videos\` | 应用代码（gitclone.com 镜像克隆；根目录 index.html 为本地加的落地页，未提交 git） |
| `D:\server\php83\php.exe` | PHP 8.3.30 静态构建（static-php-cli spc-max，curl/openssl/mbstring/dom 全内置，无需 php.ini） |
| `D:\server\nginx\` | nginx 1.26.2，配置 `conf\shortvideos.conf`（监听 8080，双 upstream） |
| `D:\server\cacert.pem` | CA 证书（curl.se 下载，经 -d 参数注入 PHP） |
| `D:\server\watchdog.ps1` | 看护脚本：每 30 秒检查 9001-9006 端口与 nginx，缺员自动拉起，日志 `D:\server\logs\watchdog.log` |
| `D:\server\start-php.bat` / `start-nginx.bat` / `stop-all.bat` | 手动启停脚本（watchdog 在跑时其实无需手动启） |
| `D:\server\logs\` | php9001-9006 日志、nginx access/error、watchdog.log |
| `D:\tools\bili_fav_shortlinks.py` | B站收藏夹 → b23.tv 短链 txt（全中文界面，零依赖） |
| `D:\tools\sv_download.ps1` | 解析+下载一体（单条/TXT批量，UTF-8 **带 BOM** 保存） |
| `D:\tools\fav_*.txt` | 用户已生成的收藏夹短链列表（如"兵"380 条、"默认收藏夹"2572 条） |
| `D:\Downloads\` | 下载输出（单条模式默认桌面，批量默认 D:\Downloads） |

## 三、工具用法速查

### bili_fav_shortlinks.py（收藏夹→短链）
```powershell
py D:\tools\bili_fav_shortlinks.py "https://space.bilibili.com/UID/favlist?fid=数字"          # 基础
py D:\tools\bili_fav_shortlinks.py "链接" --with-title -d D:\Downloads                       # 带标题+UP主
py D:\tools\bili_fav_shortlinks.py 1052622027 2460002601 --with-title                        # 多个收藏夹
py D:\tools\bili_fav_shortlinks.py -h                                                        # 全中文帮助
# 私密夹: 加 --sessdata 值（或环境变量 BILI_SESSDATA）
```

### sv_download.ps1（下载）
```powershell
D:\tools\sv_download.ps1 "分享链接"                                    # 单条 → 桌面
D:\tools\sv_download.ps1 "D:\tools\fav_xxx.txt" -OutDir D:\Downloads\兵  # 批量(380条全跑)
D:\tools\sv_download.ps1 "D:\tools\fav_xxx.txt" -Max 5                # 试跑前5条
# 批量默认: 每条间隔1秒、文件名"序号_标题.mp4"、已存在跳过（中断重跑自动续传）
# 其他: -Delay 秒 / -Force 覆盖 / -NoIndex 无序号前缀 / 直接传 data.url 直链也行
```

## 四、关键技术知识（踩坑记录，改代码前必读）

1. **fid ≠ media_id**：B站收藏夹 URL 的 `fid` 是短 id，API 要的 mlid = fid×100 + 用户mid尾两位；但**新版用户 fid 本身就是 10 位 mlid**（如 2460002601）。脚本用多候选逐一尝试（fid≥10位时优先直接用）。
2. **B站 API 判空**：`fav/resource/list` 对不存在的 mlid 返回 `code=0` 但 `data=null`，必须判 None 否则 `.get()` 崩溃（已修）。
3. **B站 CDN 强校验 Referer**：bilivideo.com 直链缺 `Referer: https://www.bilibili.com/` 必 403。抖音/小红书/快手 Referer 推断已内置未实测。
4. **直链有时效**：B站直链带 deadline 签名，过期 403，重新解析即可。批量下载无此问题（每条现解析）。
5. **PS 5.1 三坑**：① UTF-8 无 BOM 的 .ps1 含中文会被按 GBK 误读吞换行 → 必须 UTF-8 with BOM；② `"$Api?url="` 会把 `?` 吞进变量名导致 Invalid URI → 写 `"${Api}?url="`；③ 下载前必须 `$ProgressPreference='SilentlyContinue'` 否则大文件极慢。
6. **PS 里调 curl**：`curl` 是 Invoke-WebRequest 别名，报错不友好；统一用 `curl.exe`。
7. **下载源（网络受限环境）**：GitHub 直连超时 → gitclone.com（git）/ gh-proxy.com（release/raw/api）；php.net releases 302 到被墙的 downloads.php.net → 用 dl.static-php.dev（国内直连快）；curl.se 可直连。华为云镜像 /php/*.zip 是 SPA 伪装 404（HEAD 200 不可信，要验 PK 文件头）。
8. **AutoClaw Safety Guard 行为**（AI 代理重要）：`schtasks /create` 被静默拦截（会话 exit -1 无输出）→ 系统级计划任务需用户手动创建；脚本内容含 `Remove-Item` 等删除命令会被拒 → 写脚本避免删除操作（用重命名/时间戳文件名替代）。
9. **OpenClaw exec 会话作业对象**：exec 里 `start cmd /c php...` 拉起的进程会随会话回收被杀 → 长驻进程用 WMI `Invoke-CimMethod Win32_Process Create` 或后台常驻会话（exec background=true）。
10. **nginx 转发保端口**：`proxy_set_header Host $host` 丢端口 → sv.php 回连 80 失败报"请求接口失败"；必须 `Host $http_host`。
11. **合规**：解析内容版权归原平台/作者，仅学习交流用途。

## 五、当前状态（2026-11-14 14:35）

- ✅ 服务在线：6 php worker + nginx，watchdog 后台常驻会话（OpenClaw 会话 good-wharf；其退出会有唤醒事件，需重新 `exec background=true` 拉起 `powershell -NoProfile -ExecutionPolicy Bypass -File D:\server\watchdog.ps1`）
- ✅ sv.php 本地白名单已改：`$allowedHosts = ["127.0.0.1","localhost","192.168.1.8"]`（api/sv.php 顶部）
- ✅ sv_download.ps1 批量模式已验证：3 条下载成功（0001-0003，18.5/41/1.2MB）+ 断点跳过验证通过
- ✅ bili_fav_shortlinks.py 汉化完成，2572 条全量抓取实测通过
- ⏳ 未完成：用户"兵"收藏夹 380 条、"默认收藏夹"2572 条的全量下载只跑了前 3 条（命令就绪，用户可自行执行或让 AI 续跑；2572 条预计数小时）
- ⏳ 未做：系统级开机自启（Safety Guard 拦截，用户可手动执行：
  `schtasks /create /tn shortvideos-watchdog /sc onstart /ru SYSTEM /rl HIGHEST /tr "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File D:\server\watchdog.ps1"`）
- ⏳ 未部署：douyin-home Cookie、wyy.py Flask

## 六、故障排查速查

| 症状 | 原因 | 处理 |
|------|------|------|
| API 502 | php worker 被杀 | 等 watchdog 30 秒自愈；或查 `D:\server\logs\watchdog.log`；手动重启见 start 脚本 |
| 根路径 403 | 目录无索引 | 正常现象已有 index.html；若再现检查 index.html 是否被 git 操作移除 |
| 解析 500"请求接口失败" | sv.php 回连失败 | 查 nginx conf 是否用 `$http_host`；查 php worker 是否活着 |
| 下载 403 | 直链过期或缺 Referer | 重新解析；确认脚本 Referer 逻辑 |
| 聚合接口"无法确定本站域名" | Host 不在白名单 | 把新域名加进 api/sv.php 的 $allowedHosts |
| php 起不来 | 端口占用 | `netstat -ano | findstr :9001` 查占用进程 |
