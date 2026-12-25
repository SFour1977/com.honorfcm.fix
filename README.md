# FCMFix 荣耀 · LSPosed 模块

修 **MagicOS（国行）把 Google Play 服务（GMS）冻掉 / 掐网 / 掐 wakelock / 缓闹钟** 导致的
FCM 推送收不到、夜间长连接保不住的问题。需要 **Root + LSPosed**，作用域只勾 **系统框架（`android`）**。

- 包名：`com.honorfcm.fix`
- 当前版本：**1.0.35**（versionCode 59）· 更新记录见 [CHANGELOG.md](CHANGELOG.md)
- 适配：`MagicOS 11.0.0.110`（Android 17 / SDK 37，荣耀 Magic6 Pro `BVL-AN16`），minSdk 30
- 作者：**酷安：白水加糖注汽**
- 参考：[kooritea/fcmfix](https://github.com/kooritea/fcmfix)（MIT）、[FCMFix ColorOS](https://modules.lsposed.org/module/io.github.artifical0.fcmfix.coloros/)

> 与荣耀、Google 均无关联，仅供学习交流，自担风险。

## 它改了什么

MagicOS 的 PowerGenie（`com.hihonor.iaware`）在「连不上 Google」或夜间长待机时，会对 GMS
做下面几件事。模块在 system_server 里逐项处理，每项都有独立开关（见「功能开关」），只改和
GMS 推送相关的判定：

| # | MagicOS 的行为（固件里的证据） | 模块做什么 |
|---|---|---|
| 1 | `PGGoogleServicePolicy#isGoogleConnectOK` 探测失败 → `mIsGoogleServerConnectedOK=false` → 随后掐 wakelock、不保活、缓闹钟 | 首选把 PG 的探测 URL 换成国内可达地址（`setPgConfig`），让它自己探测成功；兜底让 `isGoogleConnectOK` 直接返回 true |
| 2 | `isGmsWakeLockFilterTag` 返回 true，掐掉 GMS / GSF 的 partial wakelock | 兜底改回 false |
| 3 | `PGManagerService#notifyGoogleKeepAlive(pkg, false)`，不给 GMS 保活 | 强制 `keepAlive = true` |
| 4 | `HwServiceFactory#shouldDeferAlarm`：荣耀「智能心跳 / 场景策略」推迟 GMS 的闹钟 | 对受保护 uid 返回 false |
| 5 | 应用被划掉 / 被停止后，FCM 广播到不了 | `BroadcastController#broadcastIntentLocked` 命中真实 FCM action 且目标是放行应用时，补 `FLAG_INCLUDE_STOPPED_PACKAGES` |
| 6 | NPMS 把 GMS 判成禁止联网 / 后台数据受限；HAware 给 GMS 下发 dozable 防火墙 deny 规则 | `NetworkPolicyManagerService` 两个判定对核心 uid 返回 false；`NetworkManagementService` 只把 chain 1 上核心 uid 的 deny 改成 allow |
| 7 | HAware SleepClean 对 GMS / GSF force-stop | 只在调用方是 `com.hihonor.powergenie` 时跳过 |
| 8 | Doze 白名单里没有 GMS | 把 `com.google.android.gms` 加进 power-save whitelist |

此外还有两块**看门狗**相关的功能：

- **链路看门狗**（默认开，只观测）：定期读 `/proc/net/tcp{,6}` 里 GMS 到 mtalk 5228/5229/5230 的
  `ESTABLISHED` 连接，同时另起 TCP / TLS 探测 `mtalk.google.com` 与 `alt2 / alt5 / alt7-mtalk.google.com`。
  状态页把「长连接」和「可达性」分开显示：连得上但长连接为 0 说明是 GMS 没在维持连接；可达失败则是网络侧问题。
- **失败自动切网**（默认关）：链路异常时依次自动恢复 —— 先解冻 GMS 并调用 PG 的 keep-alive（轻量保活）；
  持续缺失 6 分钟才深切网（关闭当前默认网络 → 确认断开 → 保持约 10 秒 → 恢复 → 等 validated）；
  切网上限后仍无长连接，保底重启 GMS 进程（每个缺失周期最多 2 次，间隔 ≥ 1 小时）。
  切网在 system_server 里切不动时会广播给模块 App 用 root 执行 `svc`（App 侧接收器受签名级权限保护，第三方 App 伪造不了）。

原理、字节码依据和逐项固件核对见 [docs/how-it-works.md](docs/how-it-works.md) 与
[docs/firmware-notes.md](docs/firmware-notes.md)。

## 安装

1. 手机已 Root，LSPosed 正常工作（传统 Xposed API，`xposedminversion=93`）。
2. 安装 APK（Releases 里的正式包，或按下文自行构建）。
3. LSPosed 里启用模块，**只勾「系统框架」（`android`）**，不要勾别的应用。
4. 重启手机（或重启 system_server）。
5. 打开「FCMFix 荣耀」，确认状态页里能看到 `模块 1.0.35 已进入系统框架` 和一行行 `OK`。

默认「自动放行」打开：所有声明了 FCM 接收组件的应用都算放行应用，不用逐个勾。想收紧就关掉
自动放行，只勾需要的应用。同签名覆盖安装即可升级。

## 界面

主色 `#1661AB`，跟随系统深浅色，底部悬浮图标 Tab：**状态 / 放行 / 设置**。

- **状态**：链路概览卡片（标题按长连接与探测结果分档：`FCM 连接正常` / `连接在线，探测超时` /
  `探测可达，连接未建立` / `FCM 链路异常` 等）、最近消息、「立即探测」「刷新状态」、
  Hook 与计数卡片、链路详情（看门狗 / 默认网络 / 长连接 / GCM 端点 / 荣耀 PG / 电源状态 / 定时唤醒 /
  最近探测 / 自动恢复 / 网络切换 / 受保护）、完整诊断报告（原始回包展开）。
- **广播记录**（从状态页「最近消息」进入）：最近的 FCM 广播与连接事件，带完整广播 ID、耗时、优先级，
  支持搜索、按优先级筛选、自动滚动，以及导出系统 FCM 日志。
- **放行**：自动放行开关、应用搜索、只看已选择；使用真实应用图标。
- **设置**：9 个功能开关、导出诊断日志（含 Hook、链路、计数与最近 200 行模块日志，不含账号或通知正文）。

配置存在 App 的 SharedPreferences 里，改动立刻推给 system_server；system_server 自己落盘到
`/data/system/honor_fcmfix.conf`，重启后先读它，App 开机也会再推一次。

## 功能开关

| 开关 | 位 | 默认 | 作用 |
|---|---|---|---|
| FCM 广播放行 | `F_BROADCAST` | 开 | 已停止的应用也能收到 FCM 广播 |
| 保持 GMS 唤醒 | `F_WAKELOCK` | 开 | 不掐 GMS / GSF 的 wakelock，维持心跳 |
| 强制 Google keep-alive | `F_KEEPALIVE` | 开 | 让 PG 持续为 GMS 保活，并加入 Doze 白名单 |
| 不放缓 GMS 闹钟 | `F_ALARM` | 开 | GMS 的重连闹钟不被荣耀智能心跳推迟 |
| Google 可达 | `F_GOOGLE` | 开 | 改写 PG 的 Google 探测，避免系统降级 |
| GMS 后台联网 | `F_NET` | 开 | GMS 不被判成禁止联网 / 后台数据受限 |
| 链路看门狗 | `F_WATCH` | 开 | 探测 mtalk 与长连接（只观测） |
| 失败自动切网 | `F_WATCH_FIX` | **关** | 看门狗的总恢复开关：定时唤醒、解冻保活、深切网、保底重启 GMS |
| 阻止 PG 冻结 GMS（实验） | `F_FREEZE` | **关** | 只跳过 `PGManagerService` 冻结批次里的 GMS 项 |

## 已知限制

- 只覆盖 system_server 这一侧。PowerGenie 自身进程（`PG_ash`）不做 hook，它下发的冻结 / 代理请求在
  system_server 入口被拦；如果某个 OTA 改成绕过 `PGManagerService` 直接走 native，需要补 hook。
- **不拦截冻结**：1.0.2–1.0.9 的 `Process.setProcessFrozen` 等冻结 hook 会让荣耀冻结状态机失稳
  （输入法调不出、相册 / 微信分身无响应），已整体移除。`FreezeProbe` 只做只读观测；
  「阻止 PG 冻结 GMS（实验）」默认关闭，只跳过 `PGManagerService` 冻结批次里的 GMS 项。
- 「失败自动切网」的 root 兜底路径需要 Magisk / KernelSU 给本 App 授权，且 App 不能被「自启动 / 后台」策略停掉；
  没有 root 授权时只有 system_server 直切那条路。
- 模块不伪造推送：GMS 连不上 FCM 服务器（`mtalk.google.com` 解析被污染、5228–5230 被封、没代理）、
  应用自己不用 FCM、通知权限被关、荣耀自家 Push 的问题，模块都帮不上。
- 看门狗只证明「能连上」和「此刻有 ESTABLISHED 连接」，不保证每条消息都会投递；
  `/proc/net/tcp{,6}` 在部分 ROM 的 SELinux 下对 system_server 不可读，这一项显示「读不到」，探测不受影响。
- 自动放行按「声明了 FCM 接收组件」判断，个别应用把 receiver 藏在动态注册里会漏，手动勾上即可。
- 广播 hook 只核验 action 与目标包，没有核验发送方是不是真 GMS。恶意应用伪造同名 action
  也只能让「已放行的应用」多收一条广播，不扩大权限面。
- 适配以 MagicOS 11（Android 17）为准；换大版本或 OTA 后先跑 `tools/verify_targets.py` 核对 hook 点。

## 从源码构建

不需要 Android Studio / Gradle，只要 Python 3：

```bash
python tools/fetch_toolchain.py    # 下载 JDK 17 + build-tools 34 + platform 34 到 _toolchain/
python tools/build.py              # javac -> aapt2 -> d8 -> zipalign -> apksigner
python tools/check_apk.py          # 结构 / 清单 / 签名自检
```

- 已有工具链时用环境变量 `HONOR_FCMFIX_TOOLCHAIN=/path/to/_toolchain` 直接指向，不必重新下载。
- 默认用 `keystore/honor-fcmfix.jks` 签名；本地没有时会自动生成一个（不入库，换密钥后需卸载重装）。
  用 `HONOR_FCMFIX_KEYSTORE` / `HONOR_FCMFIX_KS_ALIAS` / `HONOR_FCMFIX_KS_PASS` 可指定自己的密钥。
- 只要未签名包：`UNSIGNED=1 python tools/build.py`。
- 版本号只有一处：`app/src/main/java/com/honorfcm/fix/BuildInfo.java`。
- `python tools/verify_targets.py --firmware <固件解包目录>`：拿固件 dex 核对所有 hook 点是否仍存在。

## 目录

```
app/src/main/java/com/honorfcm/fix/
  XposedInit.java        入口（assets/xposed_init）
  SystemHooks.java       装 hook + 等 context + 周期刷新受保护集合
  BroadcastHook.java     BroadcastController#broadcastIntentLocked：补 INCLUDE_STOPPED_PACKAGES
  NotificationHook.java  只读观测：FCM 广播最后有没有变成通知
  PgHooks.java           PG 探测源 / isGoogleConnectOK / notifyGoogleKeepAlive / GMS 冻结观测
  AlarmHook.java         HwServiceFactory#shouldDeferAlarm
  NetHooks.java          NetworkPolicyManagerService：GMS 不被判禁止联网
  FirewallHooks.java     NetworkManagementService：HAware dozable deny → allow
  GmsGuard.java          HAware SleepClean force-stop 拦截
  DozeWhitelist.java     Doze power-save 白名单
  FreezeProbe.java       只读冻结探针
  GcmEventLog.java       夜间 c2dm 事件留存（常驻 logcat 子进程）
  HonorApi.java          反射拿 IHwActivityManagerServiceEx
  Protected.java         GMS 核心 + 显式放行 + 自动扫描，按 uid 判定
  SystemConfig.java      /data/system/honor_fcmfix.conf 读写 + provider 拉取
  ConfigReceiver.java    system_server 侧收配置 / 回状态 / 手动探测
  Watchdog.java          长连接 + 可达性 + 定时唤醒 + 自动恢复
  FcmLink.java           /proc/net/tcp{,6} 里 GMS↔mtalk 的 ESTABLISHED 连接统计
  NetSwitchReceiver.java App 侧：收到切网请求后用 root 执行 svc
  FcmScan.java           扫 FCM 广播接收器 / FirebaseMessagingService
  MainActivity.java      界面 / 应用搜索 / 消息历史 / 诊断日志导出
  AppConfig.java / ConfigProvider.java / BootReceiver.java   App 侧配置与开机重推
  MessageHistory.java    最近 FCM 事件（内存，最多 200 条）
  PolicyProbe / AppOpsProbe / PowerProbe / FreezeProbe / Dns / GcmEventLog   只读探针与工具
  Conf / DevLog / Status / Ctx / Window / BuildInfo
app/src/main/assets/     xposed_init、xposed_scope.list
tools/                   build.py / check_apk.py / fetch_toolchain.py / verify_targets.py / dexlib.py / dexinventory.py / fcm-watchdog.sh
docs/                    how-it-works.md（原理与字节码依据）、firmware-notes.md（固件核对）
.github/workflows/       build.yml（推送 / PR 时构建未签名包）
```

## 许可

[MIT](LICENSE)。Hook 思路沿用 [kooritea/fcmfix](https://github.com/kooritea/fcmfix)（MIT）与
[FCMFix ColorOS](https://modules.lsposed.org/module/io.github.artifical0.fcmfix.coloros/)；
荣耀侧的类名 / 方法 / 语义全部来自固件反汇编，没有打包任何荣耀或 Google 的代码或资源。