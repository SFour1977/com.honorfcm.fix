# 工作原理

> **说明（1.0.10）**：本文是逆向分析记录，包含 1.0.2~1.0.9 试过的所有 hook 点。
> 其中**冻结相关 hook（§2.3–2.5.1）已在 1.0.10 全部移除**——实机证明任何形式的冻结拦截都会让
> 荣耀的冻结状态机失稳（输入法调不出、相册无响应）。当前版本只保留：
> 广播放行、`isGoogleConnectOK`、`notifyGoogleKeepAlive`、`isGmsWakeLockFilterTag`、
> `shouldDeferAlarm`、`NetworkPolicyManagerService` 网络放行。
>
> **1.0.34-test7 例外**：新增一个默认关闭的实验开关 `F_FREEZE`，只在
> `PGManagerService#freezeAppProcesses` 的 `PGFreezeOptions.ops()` 中剔除
> `com.google.android.gms` 的冻结项，不碰 `Process.setProcessFrozen` /
> `HnFreezerController`，也不保护普通应用。默认关闭，异常时关掉开关即可回退。

> **1.0.34-test8 补充**：test7 实机跑 689 分钟，`freezeAppProcesses` 的拦截计数为 **0**，
> 同期长连接缺失 443 分钟 —— 说明 GMS 不是经这条路径被冻的，该假设不成立。test8 因此
> 改成**只观测不拦截**：`FreezeProbe` 用 after hook 读
> `HnFreezerController#setProcessFrozen` 与 `android.os.Process#setProcessFrozen` 的
> uid / frozen / reason，只对 GMS uid 计数并记录最近一条，**不 `setResult`、不改参数**，
> 所以不会重演 §2.3 说的状态机失稳。等观测确认是谁在冻（PG / IAWARE_FAST / AOSP），
> 再决定下一版拦哪一层。

> **1.0.34-test12 补充**：`GcmEventLog` 在系统框架里常驻一个 tag 过滤的 logcat
> （`-b events,main,system -s c2dm:V GcmService:V McsService:V`），只保留 `c2dm` 行
> （GMS 自己往 events 缓冲区打的 GCM 事件，如 `[-19,ERR_SERVICE_NOT_AVAILABLE,0,0]`），
> 内存环形缓冲 200 条，随诊断导出。起因是 test11 隔夜导出里一条 GCM 记录都没有 ——
> 屏幕熄灭后 logcat 缓冲区只覆盖几分钟，凌晨的报错全被冲掉。该采集**只读日志**，
> 不参与任何恢复决策。

每个 hook 点的依据都来自**用户这台机器的固件**（`services.jar` / `framework.jar`，Android 17 / MagicOS 11），
不是从 ColorOS / MIUI 猜过来的。核对记录见 [firmware-notes.md](firmware-notes.md)。

## 0. 现场

| 项 | 值 |
|---|---|
| 机型 | 荣耀 Magic6 Pro（`BVL-AN16` / `HNBVL`） |
| 系统 | `MagicOS_11.0.0`，`ro.build.version.release=17`，SDK 37，安全补丁 2026-09-01 |
| GMS | `com.google.android.gms` 26.42.31，`UPDATED_SYSTEM_APP`，安装来源 `com.android.vending` |
| Doze 白名单 | GMS 本来就在 `Whitelist (except idle) system apps` 里 —— 所以问题不在 Doze 名单，在 PowerGenie |
| 日志里的关键行 | `HnFreezerController: freeze pid=… uid=… reason=PG|IAWARE_FAST|AOSP`、`PG_ash: F_Z …`、`PG_ash: cSockets >> …`、`PG_ash: com.google.android.gms is called by other app, delay to D!` |

`HnFreezerController` / `PG_ash` 这两个类不在用户给的 `services.jar` 里（在荣耀的另一个 jar，
应该是 `hwservices.jar` 一类），所以模块**不按它们写 hook**，而是在它们必然经过的、
`services.jar` 里能核对的那些入口上拦。

## 1. FCM 链路与 MagicOS 的五个断点

```text
应用服务器 → Google FCM → GMS（com.google.android.gms）→ 广播 <pkg>.android.c2dm.intent.RECEIVE → 应用
```

| 断点 | MagicOS 干的事 | 现象 |
|---|---|---|
| A | PowerGenie 把 GMS / 应用进程冻掉（`reason=PG` / `IAWARE_FAST`） | socket 线程停、心跳停，服务端超时断链；解冻后要等下一次心跳才恢复 |
| B | Google 连通性探测失败 → 掐 GMS/GSF 的 partial wakelock | 熄屏后 CPU 不进 GMS，心跳/重连跑不动 |
| C | `notifyGoogleKeepAlive(pkg,false)` → 不给保活 | 更容易被 A 冻 |
| D | 应用被划掉/停止后，广播不带 `FLAG_INCLUDE_STOPPED_PACKAGES` | 消息投递不到，打开应用才一起出现 |
| E | 「智能心跳」把 GMS 的闹钟推迟 | 断线后不按时重连 |

## 2. 五个断点对应的五个 hook（含字节码依据）

### 2.1 掐 wakelock：`PGGoogleServicePolicy#isGmsWakeLockFilterTag(int, String, WorkSource)`

`services.jar!classes2.dex`，方法体（节选）：

```text
0004: const v1, 0x0000ffff
0007: and-int/2addr v5, v1          # 参数 uid
0009: if-eq v1, v5, 000c            # 不是系统 uid 就直接返回 false
000c: iget-boolean v5, v4, …mIsGoogleServerConnectedOK:Z
000e: if-nez v5, 0045              # ← Google 连上了就返回 false（不掐）
0010: const-string v5, "com.google.android.gms"
0012: invoke-virtual {v6, v5}, String.contains
0018: if-nez v5, 003e
001a: const-string v5, "com.google.android.gsf"
001c: …contains
0022: goto 003e
0023: if-eqz v7, 0045               # WorkSource == null → 不掐
0026: … 遍历 WorkSource，命中 mGmsUid
0034: const-string "worksource has gms, prevent hold partial wakelock"
0037: Log.d
003a: return true                   # ← 掐
003e: const-string "prevent gms/gsf hold partial wakelock"
0041: Log.d
0044: return true                   # ← 按 tag 掐
0045: return false
```

结论：**「Google 连不上」这件事本身会把 GMS/GSF 的 wakelock 掐掉**。国行 + 无代理时
`mIsGoogleServerConnectedOK` 长期是 false，于是 FCM 的心跳/重连没有 CPU 时间。

**首选修法（`F_GOOGLE`，1.0.29）**：`PGManagerService.setPgConfig(6 /*CONFIG_TYPE_GOOGLE_CTRL*/, 0, urls)`
→ `PGGoogleServicePolicy.setGoogleUrl(urls)`，把 `googleUrlList` 换成
`http://www.baidu.com` / `http://www.qq.com`。`setGoogleUrl` 会在 2 秒后主动重跑一次
`mWakelockMonitor`；`isGoogleConnectOK()` 对国内 URL 拿到 HTTP 200（国行 SIM 还要求响应体
长度大于 2）后，PG 自己会把 `mIsGoogleServerConnectedOK` 置 true、`mIsConnectedOnce`
置 true 并 `reportGoogleConn(true)`。国行 SIM 一旦 latch，本次开机后续直接跳过探测。
这条路径是从上游改 PG 的输入，不是只改返回值，状态机最完整。

**兜底（`F_GOOGLE`）**：保留 `isGoogleConnectOK()` hook，让探测永远返回 true；再通过
`PGManagerService.getInstance(Context).mGoogleServicePolicy.mIsGoogleServerConnectedOK = true`
踢一脚。MagicOS 11 的这个工厂是带 `Context` 的静态方法，不是无参版本；1.0.20 已修正，
并且反射时显式锁定 `getInstance(Context.class)` 的方法签名，避免把运行时的 `ContextImpl`
当成参数类型又去找 `getInstance(ContextImpl)`。1.0.19 在 nudge 路径里曾因此报
`NoSuchMethodError#getInstance[]`。

**长期开关（1.0.29）**：每次注入探测源时顺带写
`settings put secure google_service_status 1` 和
`persist.sys.iaware_google_conn="0,1"`；每 30 分钟重推一次，对应
`HonorSchedulerUnlock` 的 `fcm_assert` 周期。前者是 Settings.Secure，运行中可写；
后者按注释是 iAware 每次开机读一次，在 system_server 里写不一定赶得上当前 boot，
失败只记日志，不阻塞主流程。

**兜底**：`isGmsWakeLockFilterTag` 在 `after` 里把 true 改成 false——万一探测还是被判失败，
也不会掐 GMS 的 wakelock。

### 2.2 不保活：`PGManagerService#notifyGoogleKeepAlive(String, boolean)`

```text
000d: invoke-static Binder.getCallingUid()
0011: const/16 v2, 1000
0013: if-eq v0, v2, 002c            # 只允许 system uid
002c: iget-object v3, …mAM:Lcom/android/server/am/ActivityManagerService;
002e: invoke-virtual {v3}, ActivityManagerService.getHwAMSEx()
0032: invoke-interface {v3, v4, v5}, IHwActivityManagerServiceEx.pgUpdateAppFreezeState:(Ljava/lang/String;Z)V
```

即：**PowerGenie 通过这条 binder 调用决定某个包要不要保活**，最终落到
`pgUpdateAppFreezeState(pkg, keepAlive)`。模块在 `before` 里把受保护包的 `keepAlive` 强制成 `true`，
让荣耀自己的状态机去做后续动作（不自己伪造内部状态）。

### 2.3 冻结（PG 路径）：`PGManagerService#freezeAppProcesses(PGFreezeOptions)`

```text
0017: invoke-virtual {v9}, PGFreezeOptions.ops()Ljava/util/List;
002b: check-cast PGFreezeOptions$PGFreezeOp
002d: invoke-virtual {v4}, PGFreezeOp.operation()I
0032: if-ne v5, 3, 0046            # operation == 3 → 解冻
003e: invoke-interface setProcessUnfrozenForced:(IIL…FreezerReason;)I   (reason=PG)
0046: … operation != 1 → frozen = true
0059: invoke-interface setProcessFrozen:(IIZL…FreezerReason;)I          (reason=PG)
```

模块**不修改 `PGFreezeOptions`**（那是荣耀的 Parcelable，改字段容易踩坑），而是把这段逻辑原样重放：
逐条读 `operation()/pid()/uid()`，需要保护（GMS 核心 uid，或「投递窗口」内的放行应用）的冻结跳过，
解冻照做，其余原样调用荣耀的
`IHwActivityManagerServiceEx.setProcessFrozen/setProcessUnfrozenForced`（通过
`HwServiceExFactory.getHwActivityManagerServiceEx()` 反射拿实现，`FreezerReason.PG` 取枚举常量）。

1.0.34-test7 没有恢复上面那套完整重放，而是做了一个更窄的实验：直接读
`PGFreezeOptions.ops()`，只把 `operation == 1`（冻结）且 `uid == com.google.android.gms`
的项从列表里删掉；解冻项（`operation == 3`）和其他应用不动。开关默认关闭。

1.0.34-test8 的实测结论：这条路径**没被命中**（689 分钟计数 0）。同时修了一个观测 bug：
`XposedBridge.hookAllMethods` 在“一个方法都没匹配上”时**不抛异常**，所以 test7 状态页的
`freeze@PGManagerService: OK` 可能代表 0 个方法被挂上。test8 改成枚举
`getDeclaredMethods()` 逐个 `hookMethod` 并计数，状态页显示 `(n)` 或 `MISS`。
现在的做法是：开关关着也读一遍批次，统计「PG 批次含 GMS（未拦）」；开关打开才剔除。

### 2.4 冻结（AOSP 路径）：`CachedAppOptimizer$FreezeHandler#freezeProcess(ProcessRecord)`

```text
0105: invoke-virtual Freezer.freezeBinder:(IZI)I        # binder 冻结
016b: sget-object v13, IHnFrozenAppService$FreezerReason.AOSP
016d: invoke-interface IHnFrozenAppService.setProcessFrozen:(IIZL…;)I
```

AOSP 的缓存进程冻结也被荣耀接管了（reason=AOSP）。模块直接判 `ProcessRecord.uid`，
**只对 GMS 核心** `setResult(null)`（1.0.6 起不再保护放行应用的 20 秒窗口，避免 PowerGenie 反复重试）。

### 2.5 网络层：`NetworkPolicyManagerService#isUidNetworkingBlocked`

冻结之外还有一条更隐蔽的断链方式：系统把 GMS 判成「禁止联网 / 后台数据受限」，
`ConnectivityService` 直接把它的网络请求判失败，FCM socket 被拆、心跳发不出去。

```text
NetworkPolicyManagerService#isUidNetworkingBlocked(int uid, boolean metered)
NetworkPolicyManagerService#isUidRestrictedOnMeteredNetworks(int uid)
```

模块对 GMS/GSF/Play 核心 uid 直接返回 false（不拦），其它应用完全走原逻辑（1.0.6 的 `F_NET`）。

### 2.5.1 为什么不再 hook `Process.setProcessFrozen`

1.0.2~1.0.4 也拦了 `android.os.Process#setProcessFrozen`，结果内核那一步被吞掉，
但荣耀的 `HnFreezerController` 状态机已经记成「已冻结」。状态与内核不一致的后果是实机
**输入法调不出来、微信分身/Gmail 无响应**。1.0.6 起只在决策层拦
（`HnFreezerController#freeze` / `PGManagerService#freezeAppProcesses` / `CachedAppOptimizer$FreezeHandler`），
并且只保护 GMS 核心。

`FreezerReason` 的完整常量（从固件里读出来的）：
`AOSP`、`IAWARE_ACC`、`IAWARE_FAST`、`PG`、`SPEEDUP`。

### 2.6 投递：`BroadcastController#broadcastIntentLocked`

Android 17 的签名（25 个参数）：

```text
(ProcessRecord, String, String, Intent, String, ProcessRecord, IIntentReceiver,
 int appOp, String, Bundle, String[], String[], String[], int userId, Bundle,
 boolean, boolean, int, int, int, int, int, BackgroundStartPrivileges, int[], BiFunction)
```

模块在运行时定位：**唯一的 `Intent` 参数**（本机 index 3）和 **`IIntentReceiver` 之后的第一个 int**
（本机 index 7，即 appOp）。命中 `Conf.isFcmAction()`（`com.google.android.c2dm.intent.RECEIVE`
与 `<pkg>.android.c2dm.intent.RECEIVE` 都匹配，与上游 fcmfix 一致）且目标是放行应用时：

- 补 `Intent.FLAG_INCLUDE_STOPPED_PACKAGES`；
- 若 appOp 是 `-1`（OP_NONE）则置 11（POST_NOTIFICATION）——沿用上游 fcmfix 的做法。

### 2.7 闹钟：`HwServiceFactory#shouldDeferAlarm(Object)`

```text
0000: invoke-static HwServiceFactory.getImplObject()
0006: invoke-interface {v0, v1}, HwServiceFactory$Factory.shouldDeferAlarm:(Ljava/lang/Object;)Z
```

`HnAlarmManagerService` 的 `adjustAlarmsBySmartHeartBeat` / `removePendingAlarmsBySmartHeartBeat` /
`shouldDeferAlarm` 是荣耀「智能心跳」的入口。模块对 GMS 核心 uid 的 alarm 直接返回 false（不推迟）。

### 2.8 投递窗口（为什么应用不是永久免冻结）

```text
BroadcastController#broadcastIntentLocked  命中 FCM 且目标是放行应用
        → Window.open(pkg, 20s)
        → 之后 20 秒内，这个 uid 的 freeze 请求（PG / AOSP / Process.setProcessFrozen）都跳过
        → 窗口过期，恢复系统原有省电策略
```

参考 FCMFix ColorOS 的做法：只把 **GMS 核心**长期挂在「不可冻结」，应用按 20 秒窗口放开。
这样既能保证「推送到达 → 应用醒来 → 拉正文」这段不被打断，又不会让几十个应用一直可运行。

## 3. 为什么不去 hook PowerGenie（`com.hihonor.iaware`）

- 它是独立 APK，代码不在用户给的固件里；它的策略是数据驱动的（`PG_ash` 日志里的 `conf`），
  hook 单个方法很容易被 OTA 绕过；
- 它所有会影响到进程/广播/闹钟的动作，最终都要进 system_server；
- 在 system_server 拦，作用域只需要 `android`，不用把模块注入一个系统应用进程。

## 4. 顺序与开关

```
FCM 到达 ──► BroadcastController.broadcastIntentLocked   （补 flag，让 stopped 应用也收）
                     │
                     └─► Window.open(pkg, 20s)            （该应用 20 秒内免冻结）
GMS 想被冻 ──► PGManagerService.freezeAppProcesses        （跳过 GMS 核心 / 窗口内应用）
             ──► CachedAppOptimizer$FreezeHandler          （同上）
             ──► Process.setProcessFrozen                  （兜底吞掉）
GMS 要 wakelock ──► PGGoogleServicePolicy.isGmsWakeLockFilterTag  （true → false）
PowerGenie 说不保活 ──► PGManagerService.notifyGoogleKeepAlive    （核心包强制 true）
GMS 要闹钟 ──► HwServiceFactory.shouldDeferAlarm          （核心包 false）
```

9 个功能位（`Conf.F_*`）都能在界面里单独关，方便定位「关掉哪个就不行」。

## 5. 失效模式

| 情况 | 表现 | 处理 |
|---|---|---|
| OTA 改了类名/方法签名 | 状态页对应项 `MISS` | 用 `tools/verify_targets.py --firmware <新固件>` 重新核对，改对应 Hook 类的字符串 |
| `HwActivityManagerServiceEx` 实现在另一个 jar，工厂返回 null | `freeze@PGManagerService` 里 `HonorApi.init` 失败，PG 路径不拦（兜底仍生效） | 看日志 `HonorApi init failed` |
| `appOp` 位置变了 | 广播仍补 flag，只是不设 appOp | 无害 |
| 荣耀改成 native 冻结、完全绕过 `Process.setProcessFrozen` | 兜底失效 | 需要补 `HnFreezerController` 那一层（`FreezeHooks` 已经留了按类名探测的代码） |

## 6. 链路看门狗（1.0.12）

原来的 `tools/fcm-watchdog.sh` 只能在 root shell 里手动起，关机就没了；1.0.12 把同样的探测搬进
system_server（每次开机必然在），并补上「GMS 长连接」这一层判断。

### 6.1 两层检测

| 检测 | 做法 | 能说明什么 |
|---|---|---|
| 长连接 | 读 `/proc/net/tcp`、`/proc/net/tcp6`，取 `st=01`（ESTABLISHED）且远端端口为 5228/5229/5230 的条目；443 只取远端地址匹配 `mtalk.google.com` 或 `alt1`~`alt8-mtalk.google.com` 的条目，避免把普通 Gmail HTTPS 算进来。按 uid 统计 GMS 持有几条 | GMS **此刻**有没有维持到 GCM 的 socket |
| 可达性 | 只取 `INTERNET` + `VALIDATED` 的网络，默认网络优先，`Network.bindSocket` 绑定后连 `mtalk.google.com:5228`，失败再试 443，单次超时 3 秒；每条网络最多尝试 3 个 DNS 解析结果（IPv6/IPv4 都试），默认网络不可达时再试其它已验证网络 | 这台机器**此刻**从哪条网络能不能连上 FCM 前端 |
| TLS/SNI（1.0.32） | 同一张已绑定的 TCP socket 连上后，再用 `SSLSocket.startHandshake()` 做 TLS 握手，SNI 填 `mtalk.google.com` / `alt*-mtalk.google.com`；`5228` TLS 失败再试 `443`。不设置 endpointIdentification，避免备用域名证书名差异造成误报 | 区分「TCP 能连」和「TLS 能过」。TCP 通但 TLS 被 RST，常见于中间盒/代理分流；此时状态页会显示 `TCP 可达/TLS 不通`，而不是笼统的“探测成功” |
| FCM 广播（1.0.32） | `BroadcastHook` 命中真实 FCM intent 且目标在放行集合内时，调用 `Watchdog.noteFcmBroadcast()`；只写 volatile 标记并清零缺失/切网/重启计数，取消闹钟交给看门狗线程 | 广播到达比 `/proc` 扫到 `ESTABLISHED` 更早、更直接地证明 GMS→App 的投递路径是活的；广播后 15 分钟内不再因 socket 扫描为 0 重新判缺失 |
| GCM 端点 | 长连接缺失时额外探测 `alt2` / `alt5` / `alt7-mtalk.google.com:5228/443`，只在缺失恢复周期内限频执行，结果写入「GCM 端点」行 | 1.0.27 的日志显示 GCM 会选中 `alt7`，只探 `alt5` 会漏；但模块仍不知道 GCM 当前选中的 Host，真正的 Host 以 GCM Diagnostics 为准 |
| 电源状态 | 每次探测读取 `PowerManager.isInteractive/isPowerSaveMode/isDeviceIdleMode`，状态变化写日志；状态页显示「屏幕 亮/灭 · 省电模式 开/关 · Doze 开/关」 | 区分长锁屏降频、省电模式和 Doze 对 GCM 心跳/重连的影响 |
| 荣耀 PG（1.0.29） | 每 30 分钟重推 `setPgConfig(6,0,百度/QQ)`、`google_service_status=1`、`iaware_google_conn=0,1`；状态页读 `mIsGoogleServerConnectedOK` / `mIsConnectedOnce` | 区分「GCM 传输层没连上」和「荣耀政策层又把 GMS 降级了」；`PG 认可 是 + latch 已锁` 说明上游假连通已经生效 |

两者必须一起看，结论完全不同：

| 可达性 | 长连接 | 结论 |
|---|---|---|
| OK | ≥1 | 链路健康；应用还收不到就是应用自己的 FCM 注册 / 服务端问题 |
| OK | 0 | 网络没问题，GMS 没在保连接——这才是模块保活 hook 该起作用的地方 |
| TCP 通 / TLS 不通 | 任意 | 传输层被中间盒/代理重置的概率高；先把「TLS 阻断」当诊断信号，不直接据此切网，优先查代理分流、Wi-Fi/蜂窝路由和运营商策略 |
| 失败 | 0 | DNS / 端口 / 路由问题，切网未必救得回来，状态页才判「链路异常」 |
| 失败 | ≥1 | **不判异常**：直连探测路径受限（VPN 分流、IPv4/IPv6 路由、防火墙都可能），GMS 长连接仍在，不自动切网 |
| 未就绪（跳过） | 任意 | 默认网络未验证或没有可用网络，本次探测不成立：不计失败、不累加连续失败、不触发切网 |

`/proc/net` 在新内核或 SELinux 策略下可能读不到，这时只降级成「读不到」，探测本身不受影响；
不会因为读不到就把状态页搞成错误。

### 6.2 节奏

- 正常 10 分钟一次；失败后 3 分钟复查；长连接缺失时 3 分钟复查；
  **1.0.32 起，切网熔断（`linkFuse`）或 GMS 重启达到 2 次上限后，探测、nudge、alt 端点和
  `scheduleWake` 统一降到 30 分钟一轮**；FCM 广播或长连接恢复后解除熔断，回到正常节奏；
- 1.0.29 另有一条独立的 **30 分钟政策重推**：`setPgConfig(6,0,百度/QQ)`、`google_service_status=1`、
  `iaware_google_conn=0,1`、`notifyGoogleKeepAlive`，只挂在 system_server 现有的 60 秒循环上，
  不额外创建 wakelock 或闹钟；开机先做 10 次 ×3 秒重试，抢 PowerGenie 的开机下发窗口。
  **1.0.30 修正**：60 秒循环里的 `restoreProbeSourceIfNeeded()` 只在 `F_GOOGLE` 关闭时才还原，
  避免 1.0.29 刚注入的百度/QQ 在 60 秒后被无条件还原成原厂 URL。
- **长连接缺失且自动恢复开启时，1.0.22 用 `AlarmManager.setExactAndAllowWhileIdle` 每 3 分钟
  把看门狗从深度休眠/Doze 里唤醒一次**；精确闹钟被 ROM 拒绝时降级为
  `setAndAllowWhileIdle`。唤醒广播只调用 `kick()`，真正的探测、DNS、解冻和切网仍在
  `honor-fcmfix-watchdog` 线程，不占 system_server 的 main/binder 线程；链路恢复、网络重连、
  看门狗关闭时取消闹钟。切网熔断后定时唤醒跟随 30 分钟节流，不会每 3 分钟白跑；
  开机时 AMS 可能还没发布，`PendingIntent`/`registerReceiver` 会拿到 null；1.0.23 让
  看门狗每轮重试初始化，AMS 就绪后再注册 receiver、补排缺失链路的闹钟；
- 每次唤醒拿一个 **120 秒短 wakelock**（1.0.26 起；1.0.22–1.0.25 为 90 秒），覆盖一轮
  探测/DNS/解冻/保活，超时自动释放；它只在缺失周期内出现，不会常驻。**深切网不再依赖
  这把短锁**：它可能由普通看门狗轮次触发，也可能在“网络已连接”回调里被 `cancelWake`
  提前释放。1.0.27 起深切网在 `toggleActiveNetwork()` 的 `try/finally` 里另持一把
  **5 分钟 `deep-switch` wakelock**，只覆盖断开确认、保持、恢复验证和 GMS 重连窗口。
  缺失期间每 3 分钟一次唤醒，待机耗电会明显高于普通“只观测”模式；因此只观测
  （`F_WATCH_FIX` 关闭）时不安排定时唤醒。**1.0.32 起，切网熔断或 GMS 重启达到
  2 次上限后，定时唤醒也降到 30 分钟；FCM 广播到达时看门狗线程会立刻 `cancelWake`**，
  不必再等下一次 3 分钟闹钟，避免 8 小时断链里反复 68 次保活/唤醒；
- 1.0.27 增加 `deepSwitchInProgress`：深切网期间收到“网络已连接”时，不清零
  `linkMissingSince`、不取消定时唤醒；深切网结束后如果链路仍缺失，再补排下一次唤醒。
  这是 2026-11-24 08:54 诊断里 `07:15:41 validated → 07:20:40 完成` 空了 4 分 59 秒的
  直接修复：那次 `07:15:39 网络已连接` 走了 `cancelWake()`，把闹钟 wakelock 提前释放，
  后面的 8 秒 settle 被系统挂起，直到 GMS 闹钟 `07:20:32` 才恢复；
- GMS 强制重启成功后，1.0.27 额外安排 **+1 / +5 / +10 分钟** 三段唤醒阶梯，复用同一
  精确/降级闹钟和 120 秒短 wakelock。11/24 两次恢复都在最后一次重启约 30 分钟后
  （`05:55:34 → 06:25:34`、`07:47:09 → 08:20:33`），说明 kill 只换进程，GCM 重连仍需
  时间；阶梯先给三个短 CPU 窗口，结束后回到原来的 30 分钟熔断节流；
- DNS 解析有 4 秒硬超时（`Dns`），`FcmLink` 解析 9 个 GCM 域名也不会把看门狗卡住；解析失败只记失败，
  不阻断后面的 GCM 候选端点、解冻、切网和强制重启；
- 探测被跳过（默认网络未验证/刚切网没有默认网络）时，仍然推进长连接缺失的恢复计时；
  跳过只是不增加“连续失败”，不是让整个恢复状态机停住；
- 配置广播可能高频重复，`config ping` 触发的即时探测至少间隔 60 秒；失败后的补测仍按 3 分钟冷却，
  避免把一次网络故障重复采样成很多次“连续失败”；
- 手动「立即探测」只更新界面和独立的手动计数，不增加「连续失败」、不触发自动切网；
  只有自动探测才维护连续失败、冷却、熔断和恢复状态；
- 注册 `ConnectivityManager.registerDefaultNetworkCallback`，网络切换（Wi-Fi ↔ 数据、断线重连）
  后 15 秒补一次探测，避免刚断网/刚拨号时的假失败；网络切换的 `force` 探测可以跳过失败冷却，
  新网络连接后会重新计算长连接缺失宽限期。注册回调后的第一次 `onAvailable` 只是系统回传
  “当前网络”，不会当成切换去清零缺失计时，否则开机后的 3 分钟恢复窗口会被不断推迟；
- 全部在自己的守护线程（`honor-fcmfix-watchdog` / `honor-fcmfix-net`）里，
  不占 system_server 的 main / binder 线程；状态页读的只是 volatile 字段，不做 IO。

### 6.3 切网：默认关，两条恢复路径

打开「失败自动切网」后，原来只有“连续失败 2 次才动一次”的网络失败路径；1.0.18 增加
“探测成功但 GMS 长连接持续为 0”的恢复路径：

1. 网络恢复后先等待 3 分钟，避免 GMS 还没来得及重连就误判；
   **1.0.32 例外**：如果这 3 分钟内已经有 FCM 广播真实到达目标 App，直接判定链路已活，
   清零缺失计时和恢复计数，不再走后续解冻/切网/重启；
2. 仍然没有长连接时，先枚举 UID 10320 的 GMS 进程并调用 `setProcessUnfrozenForced` 解冻；
   随后调用轻量保活（PG keep-alive + 冻结状态标记）；如果 PG 保活开关关闭，也仍会先尝试解冻；
3. 持续缺失到 6 分钟，才把切网作为最后手段；最多 2 次，30 分钟冷却，长连接恢复后重新计数；
4. 切网上限后仍无长连接，或没有可切网络但缺失超过 15 分钟，执行一次 GMS 进程重启
   （只 kill 进程，不做 force-stop；由系统重新拉起），每个缺失周期最多 2 次；1.0.24 起
   两次重启至少间隔 1 小时，之前是 6 小时；第二次之后等待链路恢复，不再继续 kill。
   状态页「自动恢复」会显示「准备强制重启 GMS」/「已强制重启 GMS N 次」/「冷却中（约
   N 分钟后可再试）」；只有真的杀到 GMS 进程才计一次，没找到进程或 kill 失败不会冒充“已重启”。

正常运行情况下最早是：3 分钟解冻/保活 → 6 分钟第一次切网 → 30 分钟冷却后第二次切网 →
约 39 分钟强制重启；如果没有可切网络，约 15 分钟进入强制重启。1.0.21 修掉 DNS 解析
无超时后，这个时间轴不会再被几十分钟的 DNS 卡顿拉长。1.0.22 进一步用精确闹钟 + 短
wakelock 解决深度休眠导致的计时漂移：缺失期间每 3 分钟唤醒一次，使 3/6/15 分钟阈值在
息屏/Doze 下也按预期推进。1.0.22/1.0.23 仍保持“每周期强制重启不做 force-stop”的安全边界；
1.0.24 把跨周期冷却从 6 小时缩短为 1 小时；1.0.25 把同一缺失周期的强制重启上限提高到
2 次：典型是约 39 分钟第一次、约 1 小时 39 分第二次，第二次后等待链路恢复；1.0.26
不再用 3 秒闪断，而是把“确认断开→保持 10 秒→恢复→等 validated”的深切网完整跑完，
并在有备用网络时切换 transport。1.0.27 补上深切网的独立 5 分钟 wakelock：深切网
期间网络回调不再清零缺失计时或取消唤醒，避免 `07:15:41 validated → 07:20:40 完成`
这种被休眠拉长 5 分钟的情况；强制重启后另加 +1/+5/+10 分钟唤醒阶梯。深切网会把一次
切网拉长约 60 秒，但只发生在长连接持续缺失、且用户已打开自动恢复的场景。

网络失败路径仍保留：连续失败 2 次才动一次，两次切网至少隔 30 分钟，最多 3 次；3 次都不恢复就熔断，
等探测恢复后重新计数。**1.0.16 起，当前回包仍有 GMS 长连接时直接跳过自动切网**：
临时探测失败不等于长连接断开，切网反而会打断正在工作的连接。

1. **system_server 深切网**：不再只关 3 秒。关闭当前网络后，每 500 毫秒轮询
   `ConnectivityManager.getActiveNetwork()`，最多 20 秒确认默认网络已经不是当前
   transport（有已验证备用网络时，默认网络变成另一条网络也算断开成功）；确认后保持
   **10 秒**，再恢复网络，最多等 25 秒确认该 transport 拿到 `INTERNET + VALIDATED`，
   最后留 8 秒给 GMS 重连，再由看门狗复查 `FcmLink`。
   - 有已验证 Wi‑Fi 时，关移动数据会让 Wi‑Fi 短暂接管，形成“数据→Wi‑Fi→数据”；
     Wi‑Fi 是当前网络且数据已验证时同理形成“Wi‑Fi→数据→Wi‑Fi”。
   - 没有备用网络时走“断开→无默认网络→恢复”。
   - Wi‑Fi / 移动数据的恢复都放在 `try/finally` 里，最多重试 5 次；如果恢复后仍没有
     validated，日志会写“恢复待验证”，交给下一轮看门狗复查，不会把网络留在关闭状态。
   - 深切网可能持续约 60 秒。1.0.26 把闹钟短锁从 90 秒提高到 120 秒；1.0.27 进一步
     给深切网单独持 5 分钟 `deep-switch` wakelock，并在 `deepSwitchInProgress` 期间
     禁止“网络已连接”回调清零缺失计时或取消唤醒。这样即使深切网不是由闹钟触发，
     也不会在恢复网络后把线程交给系统休眠。
2. **直接切失败**（`SecurityException` / ROM 拦 / 方法被删）→ 发
   `com.honorfcm.fix.action.NET_SWITCH_REQUEST` 给模块 App，App 用 root 执行
   `svc wifi disable; sleep 12; svc wifi enable; sleep 10`（移动数据同理）——
   和 system_server 深切网一样保留断开时间和恢复等待，不再使用 3 秒闪断。

App 侧 `NetSwitchReceiver` 由签名级权限 `com.honorfcm.fix.permission.NET_SWITCH` 保护：
system_server（uid 1000）能发，第三方 App 伪造不了。没有给 App 授权 root 时只留一行失败日志，
不影响模块其它功能。

### 6.4 它证明不了什么

- 1.0.32 的 TLS 握手只验证“能完成 TLS”，不发送 MCS 协议；TLS 能过也不等于 FCM 消息一定到
  （服务器没发、token 失效、应用没起 `FirebaseMessagingService` 都不在探测范围内）；
- 1.0.32 把 TLS 失败作为诊断信号而不是切网触发器：`p.ok` 仍以 TCP 为准，避免备用域名证书、
  用户代理 CA 或 VPN 分流造成误切；状态页显示「TCP 可达/TLS 不通」时，优先查代理/中间盒；
- GCM Diagnostics 的 `Host` 可能是 `alt2` / `alt5` / `alt7-mtalk.google.com` 等备用端点；`mtalk` 主探测成功并不证明
  GCM 当前端点可用，所以 1.0.20 增加了独立备用端点探测，1.0.28 扩展到 alt2/5/7，不能只看「最近探测成功」；
- 长连接为 0 说明「此刻没有 GMS 到 5228/5229/5230，或到 mtalk/alt 的 443 ESTABLISHED socket」；
  GMS 走 QUIC 时仍可能看不到；
- 直连探测只代表 system_server 新开一条 TCP 能否到达解析到的那个地址，可能被 VPN 分流、
  IPv4/IPv6 地址选择或运营商路由影响；长连接存在时它失败不能证明 FCM 断线；
- 切网只对「socket 卡死 / 路由变了 / 半开连接」有效；DNS 污染、5228–5230 被封，切多少次都没用；
- GMS 进程重启是最后保底，不是万能恢复：如果 alt2/alt5/alt7 被代理/运营商拦截，重启后仍可能连不上；
  只 kill 进程、不 force-stop，避免把包标记成 stopped；重启期间推送会暂时中断；
- 定时唤醒只保证“恢复状态机按时推进”，不保证 GMS 一定重连：1.0.21 的 03:55 重启后
  长连接仍缺到 10:04，说明重启本身不是可靠救活手段；1.0.22 用它把保活/切网/保底的时间轴
  跑准，便于下一份日志判断到底哪一步无效。

