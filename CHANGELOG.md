# 更新日志

> 时间倒序，最新的在最上面。

**1.0.35（2026-12-25）—— 源码整理，无功能变化**

- 删除已停用的实验类 `PowerLie`（对 GMS 谎报屏幕/Doze）与 `ScreenPulse`（亮屏脉冲），正式版不再携带测试分支代码。
- 清理未使用的辅助代码：`PolicyProbe.restrictText`、`DevLog.setVerbose`、`HonorApi.setFrozen`、
  `Protected.coreCount / deliveryCount`、`Conf.KEEP_UNFROZEN / isKeepUnfrozen`。
- 修正 `NetHooks` 的 varargs 调用警告（`javac` 编译 0 警告）；修正 `Conf` 里关于冻结拦截的自相矛盾注释。
- 构建脚本去个人化：`tools/build.py`、`tools/check_apk.py` 不再写死本机路径，
  工具链 / keystore / 口令分别可用环境变量 `HONOR_FCMFIX_TOOLCHAIN`、`HONOR_FCMFIX_KEYSTORE`、
  `HONOR_FCMFIX_KS_ALIAS`、`HONOR_FCMFIX_KS_PASS` 覆盖；`tools/fetch_toolchain.py` 恢复 TLS 证书校验。
- 文档：README 精简为公开项目说明，历史更新日志移到 `CHANGELOG.md`；新增 `LICENSE`（MIT）与 GitHub Actions 构建工作流。
- 行为与 1.0.34 完全一致（同为 test20 基线）；版本 1.0.35 / versionCode 59。

**1.0.34 正式版（2026-12-11）——以 test20 为基线收敛**

- 行为基线取 **test20（versionCode 54）**，即长期在实机上跑的那一版：
  看门狗 + 定时唤醒 + 解冻/保活 + 深切网 + 熄屏不杀 GMS，全部保持原样。
- 去掉测试分支的实验性改动：**不启用 `PowerLie`**（test22 的“对 GMS 谎报屏幕/Doze”），
  `ScreenPulse`（test21 的亮屏脉冲）保持停用。正式版不改变系统语义。
- 保留 test23 的进程指纹排序修复（纯 bug 修复）：不再把
  `getRunningAppProcesses()` 的返回顺序变化误报成“GMS 进程变化”。
- 诊断页不再输出 `谎报 GMS` 一行（该功能未启用）。
- 版本 1.0.34 / versionCode 58；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `6DE1D9BB8EDE57D2B0DF48EF037148D7CAD1BFA7DB2965330E90DB524A32744C`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test23（2026-12-07）——进程指纹排序，别再假警**

- 12-07 那份日志里 `GMS 进程变化：12351 gms | … → 22193 ui | 12351 gms | …`
  是**误报**：`getRunningAppProcesses()` 返回顺序每次都可能变，pid 集合其实没变。
  现在按 `pid + 进程名` 排序后再比较。
- 该日志的版本号仍是 **test20（54）**，说明 test21/22 没被真正跑起来 ——
  `谎报 GMS：屏幕 N 次` 这一行根本没出现。装完必须重启，否则 SYSTEM 里跑的还是旧代码。
- 版本升为 1.0.34-test23 / versionCode 57；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `5B4DA7A9F294F72E15AA6C9F058673E1FCBE4851865CC4409D52C488B1EE8E50`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test22（2026-12-05）——不点屏，直接对 GMS 谎报「屏幕亮着」**

- test21 的亮屏脉冲能验证机制，但要真点亮屏幕，夜里会闪。换个更干净的做法：
  在 system_server 里给 `PowerManagerService.isInteractive()` / `isDeviceIdleMode()`
  挂 after hook，**只对 GMS 的 uid（含沙箱 12810320）把结果改成 true / false**，
  系统自己和别的应用看到的仍是真实值。真实电源状态一点都不动。
- 诊断多一行 `谎报 GMS：屏幕 N 次 · Doze M 次`，记录 GMS 到底问过多少次。
  **整夜 0 次就说明它不看这两个接口**，这条路当场作废，不用猜。
- 本版把 test21 的亮屏脉冲注释停用，保证只有一个变量（`Watchdog` 里已注明）。
- 版本升为 1.0.34-test22 / versionCode 56；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `1C8D6F591F1E27249290945E4A1FD796F74B530E3778BC1CF684FB166FADE230`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test21（2026-12-05）——亮屏 24 秒就恢复，那就用「亮屏脉冲」去戳它**

- 12-05 凌晨（未插电）链路 01:38 断到 05:17，缺失 219 分钟；
  `GMS 权限：后台运行 允许 · 任意后台 允许 · 唤醒锁 允许`、待机桶 exempted、
  数据节省关 —— AppOps 这条也排除了。
- 决定性的一行：`05:16:51 亮屏 → 05:16:53 c2dm [-2,,1,1]（新会话）→ 05:17:15 恢复`。
  **219 分钟的缺失，在亮屏后 24 秒内结束**；而整夜 12 次保活、2 次深切网、
  0 次 kill 都没用。这说明 MCS 只在「屏幕点亮」这个状态下工作。
- 所以 test21 做最小实验：链路缺失 ≥8 分钟且屏幕熄灭时，每 30 分钟
  `PowerManager.wakeUp()` 点亮 **3 秒**再 `goToSleep()`，看 MCS 会不会像真人亮屏
  那样立刻重连。只在真缺链路时触发，不是每晚无脑闪屏。
- 若这个成立，就找到了开关，下一步再找更轻的触发（广播/显示状态）替代真实亮屏；
  若不成立，说明亮屏只是「用户解锁」的副作用，得换方向。
- 版本升为 1.0.34-test21 / versionCode 55；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `119C9372816829C722D3EB539D88BA3B313EDC2F7C212FD6CEC2DAD96CB32DA0`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test20（2026-12-04）——去看 GMS 的后台权限是不是被关了**

- 12-04 一夜的形态已经很怪：进程活着、网络通、策略全绿，但 `c2dm` 从 01:32 起
  整整 6 小时一条都没有，kill 重启也拉不起来，直到亮屏折腾才恢复。
  这更像「服务被禁止启动」，不像「网络被掐」。
- 所以加 `GMS 权限` 一行：`后台运行 允许 · 任意后台 允许 · 唤醒锁 允许`
  （`android:run_in_background` / `run_any_in_background` / `wake_lock` 三项 AppOps）。
  如果夜里这三项里有一项变成「忽略/拒绝」，根因就定死了，下一步直接把 GMS 的
  AppOps 设回允许（system_server 有 MANAGE_APP_OPS_MODES）。
- 版本升为 1.0.34-test20 / versionCode 54；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `CB3106E5A6A0F2D2AC0FA16156FE237AAD912DD4DD99F41E335206F1C9EDEA49`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test19（2026-12-04）——熄屏不再杀 GMS，并且让采集自己证明还活着**

- 12-04 真正拔电、进 Doze 的一夜：长连接在 **01:48** 断，缺失 383 分钟，
  38 次唤醒、66 次保活、2 次深切网、2 次 kill 全部无效。
  `c2dm` 最后一串是 `01:32:06 [-2,,1,1]`（新会话）和 `01:32:07 [-7,,4,2]`，
  之后再无任何心跳 —— 也就是说 GMS 自己也没在尝试。
- 时间线上最可疑的是 01:32 那次 **GMS 进程重启**（模块计数里对不上），
  16 分钟后链接就没了。因此本版三处改动：
  1. **熄屏期间不再杀 GMS**。两夜 4 次 kill，没有一次救回连接，而新拉起的进程
     在 Doze 下 init 都跑不完 —— 杀掉更像是把活着的会话换成一个起不来的。
  2. 看门狗每 60 秒比一次 GMS 进程指纹（pid + 进程名），一变化就记
     `GMS 进程变化：21269 gms | 21799 unstable → …`，把「没人杀、自己换了」抓下来。
  3. `GCM 事件` 一行补上自证：`会话 N 次 · 最后一条 X 分钟前 · 采集进程 存活/已退出`。
     昨晚 6 小时没有 c2dm，得先排除「logcat 采集线程其实早就停了」这种可能。
- 版本升为 1.0.34-test19 / versionCode 53；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `21FF77394E0A17BF1E55154F44FA26CF9149ACDE2B6CAD3741C35E751F063437`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test18（2026-12-03）——先把「有没有插电」写进日志，再谈这一夜算不算**

- 12-03 那一夜整夜没断，但用户是**插着充电器**睡的。充电时基本不进 Doze，
  这一夜不能算「关屏睡觉」的真实条件 —— 而日志里根本看不出来。
- 所以 `电源` 一行和 `断链快照` 都追加供电状态：
  `屏幕 灭 · 省电模式 关 · Doze 开 · 未充电` / `充电中(AC)`。
  以后每份日志自带条件，不用再回头问。
- `GMS 策略` 的 `后台数据 读不到`（反射 `getRestrictBackgroundStatus(int)` 失败）
  换成全局 `数据节省 关/开`（`Settings.Global.data_saver_mode_enabled`），
  配 `待机桶` 与 `电池优化` 两项，三项就能说明系统有没有掐 GMS 后台。
- 版本升为 1.0.34-test18 / versionCode 52；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `98C6EF361C276A5E3331F2BDA704500CA9E36505475190D7D17BF56D4573E86B`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test17（2026-12-02）——开机注册补漏 + 顶部卡片按链路状态变色**

- 09:06 那次开机暴露一个真 bug：`screen receiver 注册失败` 之后**没有任何重试**，
  而 `config receiver`、`长连接定时唤醒` 都在几秒后自愈了。也就是说 test15 的灭屏窗口
  在这台机器上可能整晚都没注册上。现在 `ensureWakeReady()` 每 60 秒把
  screen / network / wake 三样一起补注册，AMS 就绪后必然补齐。
- 顶部卡片不再是永远一块蓝：正常 `#1661AB`，可疑（网络未就绪 / 探测可达但连接未建立 /
  TLS 被阻断但长连接还在）转深琥珀 `#8A5A12`，确认断链（无长连接 + 探测失败 / TLS 阻断）
  转深红 `#A32B24`，`未连接系统框架` 也是深红。
- 09:29 那份日志里，`GCM 事件` 第一次采到真东西：`[-7,,11,6]` ×5 与
  `[-19,ERR_SERVICE_NOT_AVAILABLE,0,0]` ×3。方向从"系统掐网"转向"MCS 注册被拒后
  指数退避"，今晚整夜的 c2dm 序列是判断依据。
- 版本升为 1.0.34-test17 / versionCode 51；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `1C569EF2D9AEE4C440880F251230F49E9180CA2215423F9523609BD0D891D3C3`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test16（2026-12-02）——冻结排除了，那就去看 GMS 到底有没有发起连接**

- 12-02 隔夜 777 分钟把「冻结」这条线否掉大半：GMS 整夜只被冻 **16 次**，
  `灭屏采样 #1–#10` 全部是「连接 0 · GMS 2 个运行中」；25 轮解冻、两次 kill
  （01:32 `5713,31512`、02:34 `15420`）都没把连接救回来。**进程活着、网络也好
  （探测 40/40、alt2/5/7 在 5228 全部 TLS 可达、iptables 无 GMS 规则），就是不建 socket。**
- 还有一条时间线要记住：`network callback registered` / `screen receiver registered`
  都出现在 **02:51:28**，也就是 test15 是装完之后（LSPosed 软重启）才真正跑起来的，
  而断链 00:48 就已经发生。**所以昨晚并没有测到「灭屏那一刻」**，灭屏窗口这条仍待验证。
- 本版三件事：
  1. `GcmEventLog` 去掉 `su`，直接用 system uid 跑 `logcat`（system_server 本来就有
     READ_LOGS，套 su 才会被 Magisk 拒）。采集失败时把 logcat 的报错记进 `stopReason`，
     不再出现「采了 777 分钟 0 条且不知道为什么」。
  2. 新增 `PolicyProbe`，诊断里多一行
     `GMS 策略：后台数据 允许 · 待机桶 10(active) · 电池优化 已忽略`。
     进程活着却不建连，最后的大嫌疑就是系统按 uid 施加的策略限制（后台数据被禁、
     待机桶被压到 rare/restricted、被当成可优化应用）。
  3. 强制重启 GMS 之后补 120 秒解冻窗口：新拉起的进程在 Doze 里会立刻被冻住、
     init 都跑不完，之前那两次 kill 等于白杀。
- 版本升为 1.0.34-test16 / versionCode 50；构建 107,137 字节（104.6 KiB），
  APK SHA-256 `2C4AF64B93D42C3CC14A3B9D38B0C6E6E5EAD6B8801718A95DBB22894B4E8BA6`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test15（2026-12-01）——断链发生在灭屏睡着以后，那就把灭屏这一刻抓住**

- 用户实测：**绝大多数断链都发生在关屏睡觉期间**。翻回 12-01 凌晨，时序完全吻合：
  `03:22:32 屏幕 灭` 当秒就记到「GMS 长连接丢失」，此后 180 分钟没回来；
  03:52 才进 Doze —— 也就是说**触发点是灭屏，不是 Doze**。
  这也说明 test14 那种「网络变化才开窗」覆盖不到主场景：整夜网络一直是 `VPN/已验证`，
  根本没有网络变化事件可挂。
- 因此 test15 直接挂灭屏事件：`ACTION_SCREEN_OFF` 到来时
  ① 开 120 秒解冻窗口（每 3 秒解冻 GMS，把重建连接的机会给它）；
  ② 之后 5 分钟每 30 秒采一次样，记
  `灭屏采样 #n：连接 0（GMS 其他 2：7890×2） · GMS 2 个（1 个已冻结）`。
- 新增 `PgHooks.gmsRunState()`：读 `/proc/<pid>/stat` 的状态位，`T` 就是被 SIGSTOP 冻着。
  以前只有「冻过多少次」的计数，看不出「此刻是不是冻着」，而判断灭屏那一刻 GMS 醒没醒，
  要的正是后者。
- 亮屏也开一次窗口：醒来后的重连同样需要 GMS 是活的。
- 版本升为 1.0.34-test15 / versionCode 49；构建 103,041 字节（100.6 KiB），
  v3 签名，APK SHA-256
  `18943EAC3D10614E158DF2E6CE72F8008AAFF17C0696385D8B0F0412E24DCF1C`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test14（2026-12-01）——网络变化时不许 GMS 被冻着**

- **先修正一条错误结论**：09:59:34 的 `gtalk_heartbeat_reset: [66196,64.233.189.188:5228]`
  不是"重启救回来的"，是**用户手动切网**救回来的（实测手动切网必能重连）。
  这条纠正直接指向根因：模块夜里也切了两次网（03:32、04:02），为什么没救回来？
- 差别在**切网那一刻 GMS 是不是醒着**：04:02:36 断网 → **04:02:43 PG 把 GMS 放进冻结批次**
  （`PG 批次含 GMS 冻结项 x2`）→ 04:02:48 网络恢复 validated。GMS 在冻结状态下错过
  `onAvailable`，之后一直拿着失效的 network handle，重连 9ms 失败（`net=0`、`err=3`），
  切网两次、kill 两次都救不回来；手动切网时你在用手机，GMS 是活的，所以一次就好。
- 因此新增**解冻窗口**（`Watchdog.thawWindow`）：默认网络 `onAvailable` / `onLost` /
  `validated` 变化后 120 秒内，每 3 秒把 GMS 解冻一次；模块自己深切网**开始前**先开窗口。
  只解冻，不拦截、不改荣耀冻结状态机。
- 日志可核对：`解冻窗口开始（网络已连接）：保持 GMS 解冻 120 秒` /
  `解冻窗口结束：检查 N 轮，实际解冻 M 次`。
- 版本升为 1.0.34-test14 / versionCode 48；构建 103,041 字节（100.6 KiB），
  v3 签名，APK SHA-256
  `F733D1C03DDE8749346DF81F03C050CFC7593CDC2653BF64C50E80ECF86AEA12`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test13（2026-12-01）——谁在冻 GMS，抓调用栈；顺修 443 误判**

- **test12 其实没生效**：09:44 的诊断里框架内还是 `1.0.34-test11`。LSPosed 的模块代码在
  system_server 里，装新 APK 不重启手机不会换代码。test13 起诊断首行会直接写
  `已安装 X · 框架内仍是旧版本，需重启手机生效`，不再靠人比对。
- 12 小时的数据把问题从"夜间"升级成"一整天"：03:22 丢链后**连续缺失 361 分钟**，
  06:54 / 07:28 的快照出现 `（GMS 其他 8）`、`（GMS 其他 2）` —— GMS 手里有别的 TCP，
  但没有一条落在 GCM 端口上；09:29 亮屏之后照样没恢复，09:29:35 还出现
  `Process freeze pid=2290 uid=10320 reason=?`（亮屏也冻）。这说明不是 Doze / 夜间策略，
  而是 GMS 被反复冻住后卡在一个稳定的坏状态里。
- 因此 test13 加**冻结调用栈追踪**：只对 gmsUid 的 freeze 抓 4 层栈，跳过本模块与 Xposed 帧，
  按签名去重留 4 个，诊断里输出 `GMS 冻结调用方：×12 am.HnFreezerController#... < ...`。
  `reason=?` 占比最大，只有栈能点名是谁在调 `Process#setProcessFrozen`。
- **443 误判收口**：新增 `State.gms443`，把"GMS 的 443 连接但远端 IP 没命中 mtalk 表"
  单独计数（VPN 下 DNS 解析失败时地址表是空的）。这种状态下**只保活，不切网、不重启 GMS**，
  并打一条 `暂不切网 / 不重启 GMS` 的日志 —— 之前正是靠这个误判去杀 GMS。
- 断链快照补端口分布：`（GMS 其他 8：7890×5 / 443×3）`，下次不用再猜那条 7890 是什么。
- **扫描口径修正（可能是最大的一条）**：之前只认 `uid == 10320` 的 socket，但 GMS 还有一个
  沙箱进程 `uid=12810320`（诊断里 `allow alarm uid=12810320`、`Process freeze uid=12810320`
  都出现过）。若 MCS 跑在沙箱进程里，它一个字节都扫不到 —— 整夜「GMS 0 条连接」可能就是这么来的。
  test13 起按 `Protected.baseUid()` 归一化，沙箱连接也算 GMS 的，并单独显示
  `其中沙箱 12810320 持有 N 条`。
- 版本升为 1.0.34-test13 / versionCode 47；构建 103,041 字节（100.6 KiB），
  v3 签名，APK SHA-256
  `18943EAC3D10614E158DF2E6CE72F8008AAFF17C0696385D8B0F0412E24DCF1C`；
  `tools/check_apk.py` 通过。**装完必须重启手机。**

**1.0.34-test12（2026-12-01）——把凌晨 GCM 自己的 c2dm 事件留下来**

- test11 隔夜（09:22 丢链 → 次日 06:50，490 分钟）暴露的是**取证缺口**而不是新结论：
  断链快照六条连续 `VPN/已验证 · Doze · 连接 0`（缺失 24→180 分钟），45/45 探测全成功、
  alt2/alt5/alt7 的 443 TLS 全可达，iptables 命中 GMS uid 0 条 —— 网络与防火墙都能排除，
  但**导出里没有一条 GCM 自己的日志**：屏幕熄灭后 logcat 缓冲区只剩几分钟，凌晨 04 点的
  `c2dm` 报错全被冲掉了。
- 因此新增 `GcmEventLog`：系统框架里常驻一个 tag 过滤的 logcat
  （`-b events,main,system -s c2dm:V GcmService:V McsService:V`），只留 `c2dm` 行，
  内存环形缓冲 200 条，随诊断导出成
  `GCM 事件：采集 N 分钟 · 事件 X 条 · 错误 Y 条` + 最近 10 条原文。
  这就是「凌晨 GCM 到底在报什么」的连续记录，不再依赖起床后去翻 GCM Diagnostics。
- 仍然是纯观测：不解冻、不拦截、不改恢复策略。
- 版本升为 1.0.34-test12 / versionCode 46；构建 103,041 字节（100.6 KiB），
  v3 签名，APK SHA-256
  `CE978FD311B23F4CCBACD5C662E8F2C353CB33CE27414991D1C18CC0537CD132`；
  `tools/check_apk.py` 通过。

**1.0.34-test11（2026-11-30）——GMS 自身也在被 AOSP 缓存冻结；补断链快照**

- test10 实机 16 分钟就把两件事说清楚了：
  - **10321 不是 GSF**。核心 uid 映射是 `10320=gms / 10022=gsf / 10138=vending /
    10140=configupdater / 10078=ext.shared`，10321 是另一个应用（待反查）。
  - **GMS 自己被冻了 6 次**，来源是 `reason=AOSP`（AOSP 缓存进程冻结，被荣耀接进
    `HnFreezerController`），日志原文
    `HnFreezerController: freeze pid=18032 uid=10320 reason=AOSP result=0 state=0x4(AOSP)`。
    之前 test7 的 `PGManagerService#freezeAppProcesses` 计数为 0，是因为 PG 那条入口压根没走。
- 冻结观测升级：核心 uid 之外的目标用 `PackageManager.getPackagesForUid()` 反查包名，
  显示成 `gm=6/4` 这种可读形式；新增「冻结来源 AOSP×6 / PG×2 / 无reason×1」统计，
  用来区分是 AOSP 缓存冻结还是 PG 深度冻结。
- 新增「断链快照」：链路缺失时每 10 分钟记一条
  `MM-dd HH:mm 缺失N分钟 · 网络 Wi-Fi/已验证 · Doze · 连接 0`，内存里留最近 6 条，
  随诊断一起导出。这是为了解决「白天导出时链路早就好了，取证没有意义」的问题 ——
  第二天早上导出就能回看凌晨那几小时的网络与 Doze 状态。
- 版本升为 1.0.34-test11 / versionCode 45；构建 98,945 字节（96.6 KiB），
  v3 签名，APK SHA-256
  `4C7E76D4BBABCA7D1334D9F2F2ECB7235B60675BE6B38DF0F63D8B6039BC17FC`；
  `tools/check_apk.py` 通过。
- 说明：test11 仍然只观测，不解冻、不拦截。

**1.0.34-test10（2026-11-30）——冻结的其实是 uid 10321，不是 gmsUid 10320**

- 09:19 的 FCM 导出里拿到了实锤（`HnFreezerController` 首次被完整抓到）：
  PG 和 IAWARE_FAST 反复冻结的是 **uid=10321 和 12810321**（沙箱进程），
  `reason=PG` / `reason=IAWARE_FAST`，而 `com.google.android.gms` 的 uid 是 **10320**，
  一条冻结记录都没有。**这解释了 test7 为什么计数恒为 0：不是 PG 不冻，是目标 uid 不同。**
- 因此 test10 把「冻结观测」的判据从 `uid == gmsUid` 改成 `Protected.isCoreUid(uid)`，
  并新增 `baseUid()` 把 12800000 偏移的沙箱 uid（12810321）归一化到 10321 再匹配。
- 新增「核心 uid 映射」诊断行：`10320=gms / 10321=gsf / …`，一眼能看出冻的是谁。
  冻结观测改为按 uid 分开统计：`核心冻结 N / 解冻 M 次（gsf=12/0 / gms=0/0）`，
  日志按 uid 限流到 60 秒一条，避免 `HnFreezerController` 每秒几十条刷爆。
- 修 `network_management 未就绪` 残留：`FirewallHooks.ensureCoreAllowed()` 全部成功后清空
  `lastError`，状态页不再一直挂着旧错误。
- FCM 日志导出继续降噪：过滤 `--------- beginning of …`（含荣耀那条 HKS 超长哈希）、
  `SubscriptionManager`、`NearbyMediums`、`FraudProtectUtils`、`wm_on_*`、`viewroot_*`、
  `PG_ash: view add/remove/input=` 等与 FCM 无关的刷屏行。
- 版本升为 1.0.34-test10 / versionCode 44；构建 98,945 字节（96.6 KiB），
  v3 签名，APK SHA-256
  `E3FCFFD83615EC1107F877232C572A47A6EB21E6B4620AAFCBF204F31C65CF50`；
  `tools/check_apk.py` 通过。
- 待确认：10321 若是 `com.google.android.gsf`，被冻会影响 checkin，进而可能触发
  `c2dm: [-19, ERR_SERVICE_NOT_AVAILABLE]`；test10 装后看「核心 uid 映射」与
  「冻结观测」两行即可定论。

**1.0.34-test9（2026-11-30）——GCM Diagnostics 实证：不是冻结，是连接被本地秒拒**

- 实机 GCM Diagnostics（02:32–03:00）显示：GMS 每 5 分钟主动重连一次，
  `Connecting using McsConnection{GcmNetwork{114 Cell(0)}}` 到 `Failed connection err:3`
  只隔 **9 毫秒**；5228 与 `FALLBACK_ALTERNATIVE_HOSTPORT`（443）同时秒失败；
  失败后 `Reconnect alarm delay` 从 27 分钟拉到 45 分钟（还出现负值 `-1159688 ms`，
  是墙钟跳变）。GMS 明显是醒着的、在反复尝试，**冻结假设到此排除**。
- 秒失败说明不是“被墙超时”，而是本地在 connect 之前就被拒（无可用 Network
  handle 或按 uid 的 REJECT）。test9 因此只加取证，不改行为：
  - 导出诊断日志时追加「网络层取证」段：GMS uid、`Doze 空闲中/非空闲`、
    `iptables -S` / `ip6tables -S` 的总行数、`REJECT` 规则数、以及所有
    `--uid-owner <GMS uid>` 的规则原文（最多 8 条）。
  - 状态页新增「设备状态」行（Doze 空闲中 / 非空闲），用来判断断链是否只在深度待机里发生。
  - 取证跑在后台线程 + 10 秒超时，不阻塞界面；只读，不改任何规则。
- 版本升为 1.0.34-test9 / versionCode 43；构建 98,945 字节（96.6 KiB），
  v3 签名，APK SHA-256
  `17F1589ACADA7B292E429D6229C91F04A865C62ABB6483D3182BCA2AF8908490`；
  `tools/check_apk.py` 通过。
- 下一步：如果取证里出现 `--uid-owner 10320 ... REJECT`，说明是荣耀按 uid 掐 GMS，
  再针对性删规则/放行；如果一条都没有，方向转向“GMS 拿不到可用 Network handle”。

**1.0.34-test8（2026-11-30）——冻结只观测不拦截，重做 FCM 日志导出**

- test7 实机结论：689 分钟里「阻止 PG 冻结 GMS」计数为 0，同期长连接缺失 443 分钟。
  说明 GMS **不是**经 `PGManagerService#freezeAppProcesses` 被冻，这条假设不成立。
  顺带发现一个真 bug：`XposedBridge.hookAllMethods` 在“一个方法都没匹配到”时不会
  抛异常，test7 的 `freeze@PGManagerService: OK` 可能是 0 个方法，已改为自己枚举
  `getDeclaredMethods()` 计数，状态页会显示 `freeze@PGManagerService(n)` 或 `MISS`。
- 新增 `FreezeProbe`：只读观测 `HnFreezerController#setProcessFrozen` 与
  `android.os.Process#setProcessFrozen`，**after hook、不 setResult、不改参数**，
  确保不重演 1.0.2~1.0.9 的冻结状态机失稳。只记 GMS uid 的冻结/解冻次数与
  reason（PG / IAWARE_FAST / AOSP），状态页新增「冻结观测」行。
- 状态页新增「GMS 进程」行，直接看 `:persistent`（持有 FCM socket 的进程）在不在；
  早期日志里夜间反复出现 `unfroze GMS 1/1`，说明可能只剩一个 GMS 进程。
- 计数新增「PG 批次含 GMS（未拦）」：开关关着也统计，用来判断 PG 到底碰没碰 GMS。
- `FcmLink` 补「GMS 其他 ESTABLISHED」统计：长连接为 0 时，如果 GMS 还持有其它端口的
  连接，会显示 `GMS 其他 ESTABLISHED N 条：443×2`，用来区分“真没连”和
  “连了但 443 地址没匹配上（DNS 被墙导致 mtalk 地址表为空）”。
- 重做 FCM 日志导出：
  - 旧实现 `isFcmLogLine` 用 `lower.contains("fcm")`，而模块自己的包名
    `com.honorfcm.fix` 就含 `fcm`，test7 导出 10,074 行 / 命中 193 行几乎全是模块
    自己的 UI 噪声；现在先排除 `com.honorfcm.fix` / `honorfcm`。
  - 旧实现 `logcat -t 10000` 在本机只覆盖约 25 秒；现在分三路取：
    ① `logcat --uid=<gms uid>` 取 GMS 全量 buffer ②
    `-s HnFreezerController PG_ash PGManagerService ActivityManager` 取冻结证据
    ③ 都为空才退回关键字筛选。
- 版本升为 1.0.34-test8 / versionCode 42；构建 98,945 字节（96.6 KiB），
  v3 签名，APK SHA-256
  `5EC9DC93A3DFE8EE3AC1128CAEAFCE09728410B9B5EE389D038372AAACA2985F`；
  `tools/check_apk.py` 通过。
- 说明：test8 不改变任何拦截行为，`F_FREEZE` 开关仍然保留（默认关闭）。
  这一版的目的是拿到“GMS 有没有被冻、被谁冻、冻结时还有没有其它连接”三件事的实证，
  再决定 test9 拦哪一层。

**1.0.34-test7（2026-11-29）——实验性 PG 冻结保护（默认关闭）**

- 新增默认关闭的「阻止 PG 冻结 GMS（实验）」开关 `Conf.F_FREEZE`。
- hook `PGManagerService#freezeAppProcesses(PGFreezeOptions)`：只从冻结批次的
  `ops()` 列表中剔除 `operation == 冻结` 且 `uid == com.google.android.gms` 的项；
  同一批次的解冻操作、GSF/Play 商店和其他应用全部保持原逻辑。
- 不 hook `Process.setProcessFrozen`，不 hook `HnFreezerController#setProcessFrozen`，
  也不拦 AOSP 冻结路径。目标是先验证“只把 GMS 从 PG 冻结名单里拿掉”能否消除
  夜间长连接消失，同时不破坏荣耀冻结状态机。
- 状态页新增计数「阻止 PG 冻结 GMS」；「荣耀 PG」行显示冻结保护开/关。
  开关默认关闭，出现输入法、相册、微信分身异常时直接关掉开关即可回退。
- 限制：只挡 PG 路径，挡不住 `IAWARE_FAST` / AOSP 路径；如果装后仍出现冻结，
  说明还有其他冻结入口，需要继续抓 `HnFreezerController` 日志确认。
- 版本升为 1.0.34-test7 / versionCode 41；构建 94,849 字节（92.6 KiB），
  v3 签名，APK SHA-256
  `0962D485A77F51F251D30FE217022308CE289E8F38A244060563D93DE6EC1325`；
  `tools/check_apk.py` 通过。

**1.0.34-test6（2026-11-28）——最近消息只算真实通知，广播页补连接/错误事件**

- 新增 `NotificationHook`：hook `NotificationManagerService#enqueueNotificationInternal`，
  只观察、不改通知；通知成功 enqueue 后，把同包名、最近的 FCM 广播标记为“已显示”。
  状态页「最近消息」只显示这类真正进入通知栏的消息；只有广播、没有通知的后台同步消息
  不再占据最近消息卡。
- 如果通知 hook 没有装上（例如 OTA 改了类名/方法），「最近消息」退回最近一条广播，
  并标注“通知状态未确认”，不会把状态卡变成空白。
- 广播记录页每条广播增加「后台」标记：有广播但没看到通知的，标为后台同步；仍然保留
  在完整记录里，方便排查。
- 广播记录页筛选改为 **全部 / 广播 / 连接 / 错误** 四个，统计按事件类型实时计算。
  `Watchdog` 在长连接建立/恢复时写入「连接」事件（`mtalk.google.com:5228 connected`），
  在长连接丢失、探测失败时写入「错误」事件；同类错误 5 分钟内去重，避免刷屏。
- 状态页「最近消息」卡：去掉时间后的 `›` 箭头；整张卡不再可点击，
  只有右上角「广播记录 >」文字区域打开广播记录页。
- 底部右侧按钮文案改为「打开 FCM Diagnostics」，与实际直跳的
  `com.google.android.gms/com.google.android.gms.gcm.GcmDiagnostics` 一致。
  左侧「导出 FCM 日志」仍导出 root logcat 中的 FCM/GCM 系统行，**不是**
  FCM Diagnostics 页面 EVENTS/STATUS 的内部数据；GMS 没有对第三方开放该页面数据的
  读取/导出接口。要看 FCM Diagnostics 只能点右侧按钮打开。
- 版本升为 1.0.34-test6 / versionCode 40；构建 94,849 字节（92.6 KiB），
  v3 签名，APK SHA-256
  `FEF2238630CE07B639047DB785D97D28059AF323BA54C3F77A8C68A8884F5255`；
  `tools/check_apk.py` 通过。待实机确认：`NotificationHook` 在 MagicOS 11 /
  Android 17 上是否命中、后台同步过滤是否准确，以及广播记录页连接/错误事件是否
  按实际链路变化出现。效果图里的 128/121/5/2 是示例数字，实际数量由当前内存事件流
  决定（重启后清空）。

**1.0.34-test5（2026-11-28）——导出改为 FCM 系统日志**

- 底部左侧按钮改为「导出 FCM 日志」，通过 root 执行
  `logcat -d -b all -v threadtime -t 10000`，筛选 FCM/GCM、McsService、
  mtalk、c2dm、Firebase、`com.google.android.gms` 相关行；最多保留最近
  2000 条，导出 txt 带设备、版本、扫描/命中行数和来源说明。
- 这不是 `*#*#426#*#*` 页面 EVENTS/STATUS 的原样导出，因为 FCM Diagnostics
  是 Google Play 服务内部页面，没有对第三方应用开放的日志读取接口；导出的是
  系统 logcat 中同一套 FCM/GCM 链路的原始行，能看连接、断线、错误和模块 hook。
- 无 root 或没有命中行时只提示，不回退导出广播记录。
- 版本升为 1.0.34-test5 / versionCode 39；构建 90,753 字节（88.6 KiB），
  v3 签名，APK SHA-256
  `5260DD115D00435540AA13CF541C64E6E6E4290E3F544BDDA1A29A0C57391109`；
  `tools/check_apk.py` 通过。待实机确认：`logcat -b all` 在 MagicOS 上是否正常、
  命中行数量，以及 `su` 授权耗时是否超过 20 秒。

**1.0.34-test4（2026-11-28）——移除内置日志兜底**

- 「打开系统原始日志」只直跳 FCM Diagnostics；两个组件都打不开时仅提示
  “未找到 FCM Diagnostics”，不再进入模块内置 `SystemLogActivity`。
- 删除 `SystemLogActivity.java` 及清单中的 activity 声明；APK 缩到
  90,753 字节（88.6 KiB），versionCode 38。
- 澄清：「导出日志」当前仍只导出模块自己的广播记录
  （时间、包名、消息 ID、广播耗时、优先级），**不是** FCM Diagnostics 的
  EVENTS/STATUS。FCM Diagnostics 是 Google Play 服务的内置页面，没有对第三方
  应用开放的日志读取或导出接口。
- v3 签名，APK SHA-256
  `8CD5ACF3F08F365403E1F6742C9B28AC676AA7481467D3B14D13D0F30574C0CE`；
  `tools/check_apk.py` 通过。

**1.0.34-test3（2026-11-28）——系统原始日志改为直跳 FCM Diagnostics**

- 「打开系统原始日志」不再打开模块内置 logcat 页，先直跳 Google Play 服务的隐藏页面
  `com.google.android.gms/com.google.android.gms.gcm.GcmDiagnostics`，也就是拨号
  `*#*#426#*#*` 打开的 FCM Diagnostics；兼容旧版
  `com.google.android.gms.gcm.GTalkServiceDiagnostics`。
- 两个组件都打不开时才回退到模块内置 `SystemLogActivity`，避免按钮无响应。
- 版本升为 1.0.34-test3 / versionCode 37；构建 94,849 字节（92.6 KiB），
  v3 签名，APK SHA-256
  `98F252540045A54966568ED4B640A78D02012F813F317FBE68AF6A2AEBE08535`；
  `tools/check_apk.py` 通过。待实机确认：GMS 的 `GcmDiagnostics` 是否允许外部直跳，
  若被 SELinux/exported 限制则看回退页是否正常。

**1.0.34-test2（2026-11-28）——广播记录页、日志导出与系统原始日志入口**

- 原「推送历史」改为「广播记录」：按时间倒序的原始日志流，每条显示毫秒时间、
  应用图标/名称、广播标签、完整消息 ID、广播耗时和优先级；最新一条有蓝色高亮。
- 状态页「最近消息」卡保留最新一条，右上角入口改为「广播记录 >」；
  打开后每 5 秒请求一次状态回包，支持自动滚动/暂停、应用名/包名/ID 搜索、
  全部/高优先/普通筛选。
- 广播记录页底部并排增加两个控制：左侧「导出日志」把当前记录导出为 txt；
  右侧「打开系统原始日志」跳转新增的 `SystemLogActivity`，用 root 读取
  最近 500 行 `logcat`；没有 root 时回退为应用自身可见日志并提示。
- 版本升为 1.0.34-test2 / versionCode 36；构建 94,849 字节（92.6 KiB），
  v3 签名，APK SHA-256
  `F2B1D313527C95C0366DDCBDC65BBFB48F244FE7E3E68CD5E209D9A84F81F2D0`；
  `tools/check_apk.py` 通过。待实机确认：广播记录页双按钮在窄屏是否并排完整、
  `logcat` root 授权流程、导出 txt 的文件名与内容。

**1.0.33（2026-11-28）——拦 HAware chain 1 防火墙、GMS 进 Doze 白名单**

- 新增 `FirewallHooks`：hook `NetworkManagementService#setFirewallUidRule` /
  `setFirewallUidRules`，并扫描荣耀自定义的 `setPgFilterCmd`。只把 chain 1（dozable）
  上 core UID 的 deny 改成 allow，其它 UID、其它链不动；每 5 分钟用
  `INetworkManagementService#setFirewallUidRule` 核对一次，清掉 hook 安装前已存在的规则。
- 新增 `DozeWhitelist`：通过 `DeviceIdleController#addPowerSaveWhitelistApp` 把
  `com.google.android.gms` 加入 Android Doze 白名单。只加 GMS；Gmail 不做特殊保护。
- 新增 `GmsGuard`：在 `ActivityManagerService` 的 force-stop 入口拦截
  `com.hihonor.powergenie` 对 GMS/GSF 的 force-stop（`SleepClean` / `C0890c`）。
  Gmail 不拦，跟普通 FCM 应用一样。
- `Conf.KEEP_UNFROZEN` 清空，Gmail 不再进入 core UID；`NetHooks` 不再单独放行 Gmail，
  `AlarmHook` 也不再单独保护 Gmail 闹钟。
- 状态页/诊断新增「防火墙」「HAware 清理保护」「Doze 白名单」三行，计数新增
  「防火墙 deny 改 allow」「HAware force-stop 拦截」。
- 本次构建：82,561 字节，versionCode 34，v3 签名，APK SHA-256
  `B1E5F5FE3A2562A78AC81D4D5D8B47E4451E9A2278DA1B9C1E21E016DA72BFAA`；
  `tools/check_apk.py` 通过。待实机确认：chain 1 规则是否真的被改回 allow、
  `setPgFilterCmd` 是否命中、DeviceIdle 白名单是否写入成功、GmsGuard 是否抓到
  HAware 的 force-stop 调用。Gmail 通知被清问题不在本版特殊处理范围内。

**1.0.32（2026-11-27）——FCM 广播当作链路已活、TLS/SNI 探测、熔断后降频**

- 1.0.31 的 09:48 诊断里，09:32:27 已经一次性放行 5 个 App 的 FCM 广播，
  但模块直到 09:33:06 扫到 `ESTABLISHED` 才标记恢复。1.0.32 在
  `BroadcastHook` 命中真实 FCM intent 且目标是放行应用时调用
  `Watchdog.noteFcmBroadcast()`：广播到达即视为链路已活，立刻清空缺失计时、
  保活/切网/GMS 重启计数和熔断；取消闹钟交给看门狗线程，不在 AMS 广播锁内做 binder。
  广播后的 15 分钟内，即使这一轮 `/proc` 没看到 socket，也不会重新开始缺失计时。
- 探测从“裸 TCP 成功即算成功”升级为**TCP + TLS/SNI**：同一张已绑定网络的 socket 连上后，
  用 `SSLSocket.startHandshake()` 做 TLS 握手，SNI 使用 `mtalk.google.com` / `alt*-mtalk...`。
  `5228` TLS 失败会再试 `443`；状态区分「TLS 可达」「TCP 可达/TLS 不通」。
  这样能识别“TCP 能连、但 TLS 被中间盒/代理 RST”的假阳性。当前 `p.ok` 仍以 TCP 为准，
  TLS 失败不直接触发自动切网，避免把证书/代理差异误判成链路故障；它先进入诊断和状态页。
- 熔断降频：长连接缺失且 `linkFuse`（切网上限）或 GMS 重启达到 2 次上限后，
  `shouldProbe`、`maybeRecoverMissingLink` 的 nudge/alt 探测、`scheduleWake` 统一降到
  **30 分钟**一轮；FCM 广播或长连接恢复后自动解除。修掉 1.0.31 里
  `scheduleWake` 已按 30 分钟、但 loop 和恢复路径仍按 3/2 分钟空转的问题。
- 状态页/诊断新增：`FCM 广播：最近 … · 链路已活 · 判定恢复 N 次`、
  `最近探测 … TCP 成功 / TLS 阻断`、`TLS 阻断累计 N 次`；自动恢复在广播新鲜时显示
  “FCM 广播正常，无需恢复”，熔断后显示“30 分钟复查”。
- 本次构建：78,465 字节，versionCode 33，v3 签名，APK SHA-256
  `59827B4C7BB68D2632959E2CEF5894A3B403C62AB0F46B87C89AB43BA9A42500`；
  `tools/check_apk.py` 通过。待实机确认：FCM 广播到达时缺失是否立即清零、
  TLS 阻断是否出现在状态页、熔断后是否稳定在 30 分钟节拍。

**1.0.31（2026-11-26）——修复 Hook 7/8 误报，精简探测源代码**

- 10:27:05 诊断确认 1.0.30 已修好“60 秒还原”：`探测源 百度/QQ · 最近注入 4 分钟前`、
  `PG 认可 是 · latch 已锁`、`组件 1 · grace 0,1（已写）`，长连接 1 条 ESTABLISHED。
- Hook 显示 7/8 不是有 hook 失败，而是 1.0.29/1.0.30 把 `pg/probeSource` 这个**状态值**
  塞进了 Hook 列表。`MainActivity.hookSummary()` 只把结尾 `: OK` 算正常，`百度/QQ`
  就被算成“需检查”。1.0.31 把 `pg/probeSource` 从 Hook 列表移出（探测源仍显示在
  `荣耀 PG` 行），Hook 只保留 7 个真实 hook，状态恢复为 **7/7 正常**。
- 顺手精简 `PgHooks`：`assertProbeSource()` 和 `restoreProbeSource()` 合并到
  `applyProbeSource(urls, source, clearLatch)`，去掉重复的 try/catch、状态写入和计数；
  行为不变，只是少了一棵重复代码。
- 诊断里的 `GCM 端点：候选 alt2/alt5/alt7 尚未探测` 是设计行为：备用端点只在
  长连接缺失时探测；本次长连接 1 条，所以跳过，不是故障。
- 唯一值得留意的是 `默认网络：Wi-Fi · 已验证`，但 `最近探测 成功 · 经数据（回退）`：
  说明模块从 Wi-Fi 到 mtalk:5228 的这条路径没通，回退到移动数据才成功。长连接还在，
  可能是 GMS 的 socket 落在数据或 VPN 上；如果 Wi-Fi 下反复断，优先查 Wi-Fi 的
  代理分流/路由，不是模块 hook 的问题。
- 本次构建：74,369 字节，versionCode 32，v3 签名，APK SHA-256
  `6B9875314052B57505E9E5CAEAC4DE7B3E2AD1DAA9AE420CB0C097532A9D7B3B`；
  `tools/check_apk.py` 通过。

**1.0.30（2026-11-26）——修复 1.0.29 探测源在 60 秒后被还原**

- 10:13:58 诊断暴露：10:06:32 已成功 `probe source -> baidu/qq`、`PG probe source applied (boot)`，
  但 10:07:32 出现 `PG probe source restored to stock google URLs`，正好 60 秒。
  原因是 `SystemHooks` 的 60 秒循环**无条件**调 `restoreProbeSourceIfNeeded()`，而该函数
  没有检查 `F_GOOGLE` 是否还开着；结果 1.0.29 的“首选路径”只活了 60 秒，之后全靠
  `isGoogleConnectOK` hook 兜底。诊断里的 `荣耀 PG：探测源 默认 · PG 认可 是 · latch 已锁`
  就是这个状态。
- 1.0.30 在 `restoreProbeSourceIfNeeded()` 开头加 `F_GOOGLE` 开关判断：开关还开着时
  绝不还原；只有用户关闭 `F_GOOGLE` 才恢复原厂 `googleUrlList` 并清 latch。
- 这次诊断同时确认了几件好事：`setPgConfig` 在本机 MagicOS 11 上返回成功、
  `PG 认可 是 · latch 已锁`、`google_service_status=1`、`persist.sys.iaware_google_conn`
  写成 `0,1（已写）`，说明 system_server 有权限，不需要额外 root/post-fs-data 兜底。
- 不改变 1.0.29 的其它逻辑：30 分钟政策重推、看门狗、深切网、GMS 重启、唤醒阶梯都保留。
- 本次构建：74,369 字节，versionCode 31，v3 签名，APK SHA-256
  `9137712BD016193A8B1FD875E11096998587AE2D17D46A7D95E622D272786596`；
  `tools/check_apk.py` 通过。待实机确认：10:06 注入后，状态页是否长期保持
  `探测源 百度/QQ · PG 认可 是 · latch 已锁`，而不是 60 秒后变回“默认”。

**1.0.29（2026-11-26）——取长补短：PG 探测源换源 + 长期保活 + 原有看门狗**

- 逆向 `HonorSchedulerUnlock v2.4.0` 后确认，它比我们多的是**上游政策层**：
  `service call pgservice 12 i32 6 i32 0 ...` → `PGManagerService.setPgConfig(6,0,urls)`
  → `PGGoogleServicePolicy.setGoogleUrl(urls)`，把荣耀的 Google 探测 URL 换成
  `http://www.baidu.com` / `http://www.qq.com`。PG 自己跑 HTTP 200 成功后会
  `mIsGoogleServerConnectedOK=true`、`mIsConnectedOnce=true` 并 `reportGoogleConn(true)`，
  国行 SIM 随后直接 latch，本次开机不再探测 Google。
- 1.0.29 把这条作为**首选路径**：system_server（uid 1000）直接反射调
  `setPgConfig(6,0,百度/QQ)`，失败再退回 protected 的 `setGoogleUrl`；原有的
  `isGoogleConnectOK` hook 和 `kickConnected` 保留为**兜底**。`F_GOOGLE` 关闭时会把
  `googleUrlList` 还原成 `http://www.google.com` / `https://accounts.google.com`，
  并清掉 `mIsConnectedOnce`，避免“关了开关还在骗”。
- 补上它的两个长期开关：`settings put secure google_service_status 1` 和
  `persist.sys.iaware_google_conn="0,1"`。后者注释说 iAware 每次开机读一次，
  在 system_server 里写不一定赶得上当前 boot，失败会写日志，不会阻塞主流程；
  要保证开机即生效，后续可以再加 root/post-fs-data 兜底。
- 每 30 分钟重推一次探测源、Google 组件、grace 和 `notifyGoogleKeepAlive`，
  对应 `HonorSchedulerUnlock` 的 `fcm_assert` 周期；开机仍走 10 次 ×3 秒重试，
  不新增 wakelock 或闹钟。
- 状态页「链路详情」新增 **「荣耀 PG」**：显示探测源（百度/QQ、默认、注入失败）、
  `PG 认可 是/否`、`latch 已锁/未锁`、Google 组件状态、grace 状态和最近错误。
  完整诊断报告同步输出这一行。
- 不改变 1.0.28 的链路看门狗：深切网、GMS 强制重启、+1/+5/+10 唤醒阶梯、
  alt2/5/7 端点和电源状态仍在。**仍然不做 VPN 锁定、不做固定 host**：
  `HonorSchedulerUnlock` 的 `vpn_lock` 在 v2.4.0 也已退化成只读监控，
  GMS 的 `wasVpnBypassed=true` 只能靠代理覆盖 `*.mtalk.google.com` 或全局 TUN 解决。
- 本次构建：74,369 字节，versionCode 30，v3 签名，APK SHA-256
  `33A8C36BA2401064AE2B32419CE5C42F62D5BB8AEFF2D0F36EC36AEB0255774F`；
  `tools/check_apk.py` 通过。待实机确认：`setPgConfig` 是否在 MagicOS 11 上返回 true、
  PG 是否在 2 秒内 latch、`persist.sys.iaware_google_conn` 是否被 SELinux 拒绝，
  以及「荣耀 PG」行是否与 GCM Diagnostics 的实际状态对得上。

**1.0.28（2026-11-26）——补 alt6~alt8、候选端点探测与电源状态诊断**

- 2026-11-26 05:37 诊断显示：GCM Diagnostics 的 `Host` 是 **`alt7-mtalk.google.com:5228`**，
  `Server: Not connected`、`No previous connection`；而模块只探 `alt5-mtalk:5228`，
  `alt5` 可达 216ms，不能证明 `alt7` 可用。09:09 又显示 GCM 已连回主端点
  `mtalk.google.com/108.177.97.188:5228`、`Server: Connected`。这说明 GCM 会在主端和
  alt1~alt8 之间切换，只盯一个备用端点会漏诊。
- `FcmLink` 的 443 回退域名从 `alt1`~`alt5` 扩到 **`alt1`~`alt8`**，避免 GCM 用
  `alt6`/`alt7`/`alt8:443` 时模块误报 0 条。
- `Watchdog` 的备用端点从单一 `alt5` 改为 **`alt2` / `alt5` / `alt7`** 三个候选，
  长连接缺失时每 3 分钟限频探测一次；状态页「GCM 端点」显示每个候选的
  可达/不可达/跳过结果。**模块仍然不知道 GCM 当前实际选中的 Host**，实际 Host 以
  GCM Diagnostics 为准；这一版只补诊断，不做强制 host。
- 状态页新增 **「电源状态」**：`屏幕 亮/灭 · 省电模式 开/关 · Doze 开/关`；
  每次探测读取 `PowerManager.isInteractive/isPowerSaveMode/isDeviceIdleMode`，
  状态变化写入日志。这样下一份诊断能直接区分「长锁屏降频」「省电模式」和「Doze」。
- 不改变 1.0.27 的恢复策略：深切网仍用独立 5 分钟 `deep-switch` wakelock，
  `deepSwitchInProgress` 保护不变，强制重启后仍安排 +1/+5/+10 分钟唤醒阶梯；
  每周期仍最多 2 次切网、2 次 GMS 强制重启、两次重启至少间隔 1 小时。
- 本次构建：74,369 字节，versionCode 29，v3 签名，APK SHA-256
  `550D975DFE7AFBEAD162D7EB2E4FDED5736949E61E739F0BF61C9CA3782C209D`；
  `tools/check_apk.py` 通过。仍需实机确认：状态页三个候选端点显示是否与实际 GCM Host
  对上，以及「电源状态」在长锁屏时是否记录到省电/Doze 变化。

**1.0.27（2026-11-24）——修复深切网被休眠挂起，并增加重启后唤醒阶梯**

- 2026-11-24 08:54 诊断暴露：`07:14:12` 深切网开始，`07:15:39` 网络已连接、
  `07:15:41` 已 validated，但“深切网完成”拖到 `07:20:40`，中间空了 **4 分 59 秒**。
  原因是 `07:15:39` 的 `network change: 网络已连接` 调用了 `cancelWake()`，把 120 秒
  的闹钟 wakelock 提前释放；后面的 8 秒 settle 没有锁，看门狗线程被系统挂起，直到
  GMS 自己的闹钟在 `07:20:32` 把设备叫醒才继续。
- 1.0.27 给深切网加独立的 **5 分钟 `deep-switch` wakelock**，在
  `toggleActiveNetwork()` 的 `try/finally` 里持有和释放，不再依赖闹钟的 120 秒短锁。
- 新增 `deepSwitchInProgress`：深切网期间收到“网络已连接”时，**不清零
  `linkMissingSince`、不 `cancelWake`、不取消定时唤醒**；深切网结束后如果链路仍缺失，
  再补排下一次唤醒。这样不会把一次完整深切网误当成“网络恢复，重新计时”。
- GMS 强制重启成功后增加 **+1 / +5 / +10 分钟** 的三段唤醒阶梯（复用同一精确/降级
  闹钟，每次仍持 120 秒短 wakelock）。理由：11/24 两次恢复都发生在最后一次强制重启
  约 30 分钟后（`05:55:34 → 06:25:34`、`07:47:09 → 08:20:33`），说明 kill 后 GMS
  不会立刻重建 GCM 连接；先给三个短窗口让它自己跑重连，阶梯结束后仍回到 30 分钟
  熔断节流。
- 不改变 1.0.25/1.0.26 的恢复上限：每周期最多 2 次切网、每周期最多 2 次 GMS
  强制重启、两次重启至少间隔 1 小时。1.0.27 只是把深切网和重启后的 CPU 窗口补完整，
  不保证 GMS 一定重连。
- 本次构建：70,273 字节，versionCode 28，v3 签名，APK SHA-256
  `59227D8DA1A6DCD141C6DB9B5791217FA43C7EE1C7B11D977B99C6FB9734E266`；
  `tools/check_apk.py` 通过。仍需实机确认：深切网是否在 `07:14` 这类非闹钟触发场景
  下稳定在约 60 秒内完成，以及重启后阶梯有没有提前恢复。

**1.0.26（2026-11-23）——自动切网改为完整深切流程**

- 1.0.25 的自动切网是“关 3 秒再开”，但 2026-11-23 08:07 诊断里实际只断了约 5～6 秒
  （`00:55:51` 断、`00:55:56` 连；`01:30:50` 断、`01:30:56` 连），GMS 还没处理完
  `onLost` 就回到原网络，所以两次自动切网都没有恢复长连接。
- 1.0.26 把 `toggleActiveNetwork()` 改成“深切网”：
  1. 关闭当前网络后轮询 `ConnectivityManager.getActiveNetwork()`，最多等 20 秒确认默认网络
     真的不是当前 transport；
  2. 确认断开后再保持 **10 秒**；
  3. 重新打开网络，最多等 25 秒确认该 transport 拿到 `INTERNET + VALIDATED`；
  4. 再留 8 秒给 GMS 重连，之后由看门狗复查长连接。
- 有已验证的备用网络时（例如数据开启时 Wi‑Fi 可用），深切过程会让备用网络短暂接管，
  形成“数据→Wi‑Fi→数据”或“Wi‑Fi→数据→Wi‑Fi”的 transport 变化，更接近手动切网；
  没有备用网络时走“断开→无默认网络→恢复”。
- `WAKE_LOCK_TIMEOUT` 从 90 秒提高到 120 秒，覆盖深切网 + 复查的完整时间窗。
- App 侧 root 兜底 `NetSwitchReceiver` 同步改为断开 12 秒、恢复后再等 10 秒，不再使用
  3 秒闪断；system_server 直切失败时仍会回退到这条路径。
- 不改变 1.0.25 的恢复策略：每周期最多 2 次切网、30 分钟冷却、熔断后 30 分钟唤醒；
  每周期最多 2 次 GMS 强制重启、两次至少间隔 1 小时。
- 这次先把“切网动作”做完整；能否恢复仍要看实机日志里的 `深切网开始/已断开/保持/恢复/完成`
  和切网后的 `FcmLink` 结果，不能仅凭“切过网”判断有效。

**1.0.25（2026-11-22）——每个缺失周期允许第二次 GMS 保底重启**

- `MAX_FORCE_RESTARTS` 从 `1` 改为 `2`，`LINK_FORCE_RESTART_COOLDOWN` 保持 `1h`：
  第一次重启后若长连接仍缺失，1 小时后允许第二次；第二次之后不再继续 kill，直到链路恢复。
- 典型时间轴：约 39 分钟第一次重启 → 若仍缺失，约 1 小时 39 分第二次重启；
  没有可切网络时约 15 分钟第一次、1 小时 15 分第二次。
- 状态页「自动恢复」在第一次重启后会显示「已强制重启 1 次，冷却中（约 N 分钟后可再试）」，
  达到上限后显示「已强制重启 2 次（本周期上限），等待重连」。
- 1.0.21 的诊断证明 GMS 重启不保证立即救活；第二次重启只是多给一次机会，不代表一定恢复。
- 保持 1.0.23 的定时唤醒初始化重试、精确/降级闹钟、90 秒短 wakelock 和长连接丢失/恢复日志。

**1.0.24（2026-11-22）——GMS 强制重启冷却从 6 小时缩短到 1 小时**

- `LINK_FORCE_RESTART_COOLDOWN` 由 `6h` 改为 `1h`；`MAX_FORCE_RESTARTS` 保持 `1`，
  即同一缺失周期仍然最多强制重启 1 次，只有链路恢复后再次丢失、且距上次重启超过 1 小时，
  才会允许下一次保底重启。
- 这次只改冷却，不改变 1.0.23 的定时唤醒、精确/降级闹钟、90 秒短 wakelock、熔断后
  30 分钟节流和长连接丢失/恢复日志。
- 1.0.21 的诊断显示 03:55 那次 GMS 重启没有立即救活链路，1 小时冷却不等于“1 小时必恢复”，
  只是让下一次丢失周期更早获得一次保底重启机会。

**1.0.23（2026-11-22）——修复开机 AMS 未就绪导致「定时唤醒不可用」**

- 1.0.22 首次开机诊断（11:21）显示：模块在 `11:19:57` 启动时 AMS 还没发布，
  `initWake` 里的 `registerReceiverWithFeature` / `getIntentSenderWithFeature` 拿到
  null 对象抛出 NPE，`定时唤醒` 状态直接变成「不可用」；之后看门狗只等待，不会重新初始化。
- 1.0.23 让看门狗循环每轮调用 `ensureWakeReady()` 重试：AMS 就绪后自动注册唤醒 receiver、
  创建 `PendingIntent`，并对已经处于长连接缺失周期的链路补排第一次闹钟。
- 除启动时序外，1.0.22 的精确/降级闹钟、90 秒短 wakelock、熔断后 30 分钟节流、
  长连接丢失/恢复日志保持不变。
- 这一版只改初始化，不改变强制重启策略（每个缺失周期最多 1 次、至少间隔 6 小时）。

**1.0.22（2026-11-22）——长连接缺失定时唤醒（及时版）**

- 看门狗线程本身在深度休眠/Doze 下不会按墙上时间运行，1.0.21 日志里仍有
  `02:10→03:20`、`04:01→05:10`、`05:10→06:30` 这类 70～80 分钟空档，导致
  「3 分钟保活、15 分钟保底」被拉长到 105 分钟才执行强制重启。
- 1.0.22 在**长连接缺失且自动恢复开启**时，用 `AlarmManager.setExactAndAllowWhileIdle`
  每 3 分钟发一次私有唤醒广播（切网熔断后跟随 30 分钟节流）；精确闹钟被 ROM 拒绝时降级为
  `setAndAllowWhileIdle`。广播只负责踢一下看门狗，真正探测、DNS、解冻和切网仍在原守护线程执行。
- 每次唤醒持有一个 **90 秒短 wakelock**，覆盖一轮探测/DNS/解冻/保活；链路恢复、网络重连
  或关闭看门狗后立即取消闹钟并释放 wakelock，不在正常状态长期持有。
- 唤醒 action 使用随机 token，第三方 App 伪造广播会被忽略；状态页新增「定时唤醒」行，
  显示是否已安排、下次时间（近似）、精确/降级和累计唤醒次数。
- 新增「GMS 长连接丢失」「GMS 长连接恢复」日志，恢复时记录缺失时长、期间保活/切网/
  强制重启次数，方便下一份诊断直接判断恢复是否真的发生。
- 保持 1.0.21 的 DNS 4 秒超时、探测跳过仍推进恢复、数据开关校验，以及 1.0.20 的
  PG 带参工厂、GMS 解冻、alt5 诊断和 GMS 最后保底重启；**强制重启仍为每个缺失周期
  最多 1 次、至少间隔 6 小时，不 force-stop**。

**1.0.21（2026-11-20）——修复 DNS 卡死导致的切网/重启延迟**

- `FcmLink` 解析 6 个 GCM 域名和 `Watchdog` 探测解析 `mtalk/alt5` 时，原先直接调用
  `InetAddress.getAllByName` / `Network.getAllByName`，**没有超时**；网络刚断/刚切数据时
  DNS 可能卡几十秒到几十分钟，看门狗线程会整段停住，后面的 alt5、解冻、切网和强制重启都不推进。
  1.0.21 新增 `Dns` 工具，每次解析最多等 4 秒，超时按 DNS 失败继续下一项。
- `FcmLink` 的 DNS 缓存改为“无论解析成功失败都记录本次尝试时间”，断网时不会每轮扫描都重复解析
  6 个域名；旧地址尽量保留，避免 443 长连接识别突然归零。
- 长连接缺失恢复不再要求探测结果必须是“成功”：探测被跳过（刚切网没有默认网络）时，
  解冻、计时和最后保底仍继续推进，不会在 `probe skipped` 分支里停死。
- 移动数据直切后检查 `TelephonyManager.isDataEnabled()`：如果 ROM 实际没关掉/没打开，
  不再假装切网成功，而是回退到 App 的 root `svc data` 路径。
- 1.0.20 的 PG 带参工厂、GMS 解冻、alt5 诊断和 GMS 最后保底重启保持不变。

**1.0.20（2026-11-20）——修复 PG 保活、解冻 GMS、alt5 端点诊断与最后保底重启**

- 修正 `PGManagerService.getInstance(Context)`：荣耀 MagicOS 11 固件里是带 `Context` 的
  静态工厂，不是 1.0.19 调用的无参版本；反射时显式锁定 `Context.class` 签名，避免把
  运行时的 `ContextImpl` 当成参数类型，`notifyGoogleKeepAlive` 的轻量保活现在能真正走到
  `pgUpdateAppFreezeState`，不再反复出现 `NoSuchMethodError#getInstance[]`。
- 长连接缺失时，先枚举 UID 10320 的 GMS 进程（`com.google.android.gms`、`:persistent` 等），
  调用 `setProcessUnfrozenForced` 解冻；如果 PG 保活开关关闭，也仍会先尝试解冻，再做切网。
- `alt5-mtalk.google.com` 加入 GCM 备用端点探测：只在长连接缺失时测，不拖慢正常 10 分钟探测；
  状态页新增「GCM 端点」行。`mtalk` 主探测成功但 alt5 不可达时，标题会直接写
  「GCM 端点 alt5 不可达」，不再被单条 mtalk 成功误导。
- `/proc` 的 443 回退识别扩展到 `mtalk` + `alt1`~`alt5` 备用域名，避免 GCM 实际使用
  `alt5-mtalk.google.com` 时把长连接误判成 0。
- 探测不再只试 DNS 返回的第一个地址：每条已验证网络最多尝试 3 个解析结果（IPv6/IPv4
  都试），避免蜂窝网络只有一条地址可用时把可达误判成失败。
- 注册默认网络回调后的第一次 `onAvailable` 只是系统回传当前网络，不再当成“网络切换”而
  清零长连接缺失计时；否则刚开机/刚注册回调时会把 3 分钟恢复窗口不断推迟。
- 最后保底：切网达到上限（2 次）且长连接仍缺失，或没有可切网络但缺失超过 15 分钟，
  执行一次 GMS 进程重启（SIGKILL 后由系统重新拉起；不做 force-stop，避免包被标记为 stopped）。
  每个缺失周期最多 1 次，两次之间至少 6 小时；只有真的 kill 到进程才计「GMS 强制重启」。
- 保持 1.0.19 的「只探测已验证网络 + `Network.bindSocket`」和手动/自动探测分开计数。

**1.0.19（2026-11-19）——探测绑定可用网络，修复双网误报**

- 探测前读取 `getActiveNetwork()` 和 `NetworkCapabilities`：只有具备
  `INTERNET` + `VALIDATED` 的网络才参与探测；默认网络未验证时不再当作 FCM 失败，
  状态页显示「网络未就绪」，本次探测跳过且不计连续失败。
- 每个探测 socket 在 `connect` 前调用 `Network.bindSocket(socket)`，绑定到实际使用的
  网络；默认网络不可达时再依次尝试其它已验证网络，状态显示「经数据（回退）」。
- 每个网络分别解析 `mtalk.google.com`，5228/443 的失败按「网络/端口」聚合保留，
  不再只显示最后一个端口的错误。
- 手动探测与自动探测分开计数：手动点击只更新界面和手动计数，不增加「连续失败」，
  也不触发自动切网；网络切换广播仍可强制立即复测。
- 状态页链路详情新增「默认网络」行，显示 Wi-Fi / 数据 / VPN 及「已验证 / 未验证」；
  「最近探测」会标出「未就绪」「手动成功」「经数据（回退）」。
- 1.0.19 仍保留 5228/443 双端口、443 mtalk 识别、长连接缺失恢复和日志导出。

**1.0.18（2026-11-19）——修正长连接误判、自动恢复与探测节流**

- `FcmLink` 增加 `mtalk.google.com:443` 回退连接识别：443 只统计远端地址确实属于
  `mtalk.google.com` 的 GMS 连接，避免把普通 Gmail HTTPS 连接误算成 FCM 长连接。
- 修复高频 `config ping` 反复触发探测的问题：配置广播触发的即时探测至少间隔 60 秒；
  失败后的补测仍按 3 分钟冷却，`连续失败` 不再被重复采样放大。
- 新增“网络正常但 GMS 长连接缺失”的保守恢复：网络恢复后等待 3 分钟，先轻量保活，
  持续缺失到 6 分钟才尝试切网；最多 2 次，30 分钟冷却；长连接恢复后自动重置。
- 状态页链路详情新增「自动恢复」一行，直接显示“等待 GMS 重连 / 已尝试保活 /
  已切网 / 已暂停自动切网”等状态；看门狗节奏改为“正常 10 分钟 / 长连接缺失 3 分钟复查”。
- 自动切网开关的说明改为“探测失败或长连接缺失时尝试恢复”，仍然只在用户打开该开关时生效。

- Gmail 收发已正常，彻底移除「Gmail 定时同步」：设置开关、system_server 每 10 分钟的
  `SyncNudge`、状态计数一并删掉；旧配置里的该功能位会随 `F_ALL` 迁移自动清掉。
- 底部 Tab 改成图标 + 文字：状态 / 放行 / 设置，选中项使用浅色描边胶囊，
  切页时胶囊横向滑动 260ms；深色模式使用亮蓝色图标与文字，跟随系统深浅色。
- 「完整诊断报告」从设置页移回状态页，放在链路详情下方；点「查看」才请求 200 行回包，
  避免日常状态刷新把日志区刷成 40 行。
- 设置页「诊断与反馈」只保留「导出诊断日志」，不再重复放报告入口。

**1.0.16（2026-11-18）——修正「长连接在、探测失败」的误报**

- 诊断回包显示 `长连接：1 条 ESTABLISHED（GMS 持有 1 条）`，同时 `mtalk:443` 探测超时。
  旧界面只看最近探测，直接把这种情况显示为「FCM 链路异常」，实际是判定逻辑误报。
- 状态页现在分开判断两件事：GMS 长连接是否存在、直连探测是否成功。
  长连接存在但探测超时时显示「连接在线，探测超时」，并注明「长连接仍在，直连探测受限」。
- 只有长连接为 0 且探测失败时才显示「FCM 链路异常」。
- 「连续失败」统计卡改名为「连续探测失败」，避免被误解成 FCM 断开次数。
- 失败自动切网增加保护：当前回包仍有 GMS 长连接时，不再因探测失败去关/开 Wi-Fi 或数据。
- 直连探测从 system_server 发起，可能受 VPN 分流、运营商网络或 IPv4/IPv6 路由影响；
  它只是辅助证据，不再单独决定链路是否异常。

**1.0.15（2026-11-18）——修复 1.0.14 启动闪退**

- 1.0.14 实机安装后打开即闪退。该版新增的自定义 `AppTheme` 与
  `setDecorFitsSystemWindows(false)`/WindowInsets 启动路径全部回退。
- 恢复 1.0.13 已验证的窗口与系统栏处理，只在 `onCreate` 里调用
  `requestWindowFeature(FEATURE_NO_TITLE)` 隐藏默认标题栏，保留“无重复顶部”和主色状态栏。
- 保留 1.0.14 的其它界面成果：设置页统一诊断卡、无阴影按钮、真实应用图标列表、页脚居中。
- 应用图标加载增加兜底：任何图标异常都退回首字母圆形占位，不让列表拖垮进程。

**1.0.14（2026-11-18）——顶部沉浸与界面精修（实机启动异常，已由 1.0.15 取代）**

> 发布后实机反馈：安装后打开闪退。以下改动中的自定义主题与 edge-to-edge 启动路径已回退。

- 去掉系统默认 ActionBar，消除顶部重复的黑色标题栏；系统状态栏与导航栏改为透明，
  按 Insets 给内容留出安全区，悬浮 Tab 随手势/三键导航自动抬高。
- 「导出诊断日志」与「完整诊断报告」从状态页移到设置页，统一成一张无阴影操作卡：
  导出使用紧凑主色按钮，完整报告在原卡内展开，不再出现两个割裂的圆角按钮。
- 放行页改用真实应用图标，横向对齐图标、名称、包名和勾选框，列表改为整卡分隔行；
  修复此前列表过窄、图标与勾选框上下错位的问题。
- 作者信息及下方三条说明改为全宽居中，避免文字块只按自身宽度靠左。
- 移除按钮默认高度动画和阴影，保留 `#1661AB` 主色与深浅色主题。

**1.0.13（2026-11-18）——三页界面重构 + 诊断日志导出**

- 按确认的 `#1661AB` 设计重构为「状态 / 放行 / 设置」三页，底部悬浮 Tab，
  浅色与深色主题跟随系统，作者署名更新为「酷安：白水加糖注汽」。
- 状态页改为链路卡片、Hook/放行/失败/切网概览，保留手动探测、刷新和完整诊断。
- 放行页支持按应用名或包名搜索、只看已选择；全部开关与应用放行逻辑保持 1.0.12 行为。
- 新增「导出诊断日志」：通过系统文件选择器保存文本，包含版本、设备、MagicOS、Hook、
  链路、计数及最近 200 行模块日志，不包含账号或通知正文。
- 构建脚本改为先把 class 打成 JAR 再交给 d8，避免 Windows 命令行长度上限。

**1.0.12（2026-11-18）——FCM 链路看门狗 + 切网广播**

把 `tools/fcm-watchdog.sh` 的探测搬进模块（system_server 每次都开机自启，不用手动挂脚本），
并补上「GMS 长连接」这一层判断。**行为开关全部默认保守**：只观测，不动网络。

- 🔍 **长连接检测**：读 `/proc/net/tcp{,6}`，统计 GMS uid 到 mtalk
  `5228/5229/5230` 的 `ESTABLISHED` 连接。这是「FCM 连接在不在」的直接证据，
  比单纯 ping 一个端口更有意义（可达 OK 但长连接 0 → 是 GMS 没保连接，不是网络不通）。
- 🌐 **可达性探测**：TCP 连 `mtalk.google.com:5228`，失败再试 `443`，单次超时 3 秒；
  正常 10 分钟一次、失败后 3 分钟复查、熔断后 30 分钟被动探测。
- 🔁 **网络切换感知**：`registerDefaultNetworkCallback`，Wi-Fi ↔ 数据、断线重连后 15 秒自动复测，
  状态页记录切换次数与最近事件。
- 🔌 **失败自动切网（默认关）**：连续失败 2 次才动一次，两次至少隔 30 分钟，最多 3 次后熔断。
  1.0.26 起在 system_server 里执行**深切网**：关闭当前 transport → 每 500ms 轮询
  `getActiveNetwork()`，最多 20 秒确认默认网络真的断开 → 保持 10 秒 → 恢复网络 →
  最多等 25 秒确认 `VALIDATED` → 再留 8 秒给 GMS 重连。1.0.27 给这段流程单独持
  5 分钟 wakelock，并禁止“网络已连接”回调提前清零缺失计时/取消唤醒。有已验证备用网络时会形成
  “数据→Wi‑Fi→数据”或“Wi‑Fi→数据→Wi‑Fi”的切换；**切不动就广播**
  `NET_SWITCH_REQUEST` 给模块 App，由 App 用 root 执行
  `svc wifi/data disable; sleep 12; svc wifi/data enable; sleep 10`。
  App 侧接收器由签名级权限保护，第三方 App 伪造不了。
- 📊 状态页新增「链路」段：长连接条数 / 最近探测结果与耗时 / 连续失败 / 累计计数 /
  切网次数与熔断状态 / 网络切换事件；新增「探测 FCM 链路（mtalk）」按钮，点一下立即探测。
- 🧩 原 `tools/fcm-watchdog.sh` 保留：没有 LSPosed、或想手动排障时仍可直接跑。
- 其余 hook 与 1.0.11 完全一致（无冻结 hook、稳定优先）。

**1.0.11（2026-11-07）——Gmail 定时同步（代替推送，默认关）**

实机证据（FCM Diagnostics）：日志里只有 Twitter / Telegram 的 FCM 记录，**没有 Gmail**；
在「设置→账户→Google→全部同步」手动同步时 Gmail 能弹通知，但 FCM 日志里没有对应记录。

**能得出的结论**：手动同步触发通知走的是账号同步，不是 FCM；并且在观测窗口内没有看到 Gmail 的
FCM 投递记录（GcmDiagnostics 是滚动日志，只能说明「这段时间没有 Gmail 的 FCM 事件」，
不能证明 Gmail 永不使用 FCM）。所以对 Gmail 来说，**账号同步是当前唯一被证实有效的通知路径**，
FCM hook 对它没有可观测的作用。

- 新增可选开关「Gmail 定时同步」：system_server 每 10 分钟替所有 Google 账号请求一次
  `com.google.android.gm` 同步（等价于点一次「全部同步」）；
- **默认关闭**，因为它会费电；打开后状态页「触发 Gmail 同步」会计数；

> 注：Gmail 收发正常后，1.0.17 已整体移除这个定时同步功能。
- 其余行为与 1.0.10 完全一致（无冻结 hook、稳定）。

**1.0.10（2026-11-06）——干净稳定版（最终版）**

- 🧹 删掉只读诊断（DiagHooks）与全部冻结/启动 hook 源码，只保留 4 个不碰冻结状态机的策略 hook：
  FCM 广播放行、Google 可达、keep-alive、wakelock、闹钟、网络放行；
- 🎛️ 界面只剩 6 个有效开关，去掉已停用的「阻止冻结」和实验性的「放行启动」；
- ✍️ 界面顶部与底部新增作者署名：**白水加糖注汽&蓝色大肥鱼**；
- 行为与 1.0.8 一致（实机确认不卡顿、输入法正常）。

**1.0.9（2026-11-06）——只读诊断版**

不改变任何行为（不 `setResult`、不拦冻结），只统计：

- `GMS 拉起尝试`：`HwActivityManagerServiceEx#shouldPreventStartService/Process` 里
  目标是 `com.google.android.gm` 的调用次数与最近时间；
- `冻结尝试`：`HnFreezerController#freeze` 与 `PGManagerService#freezeAppProcesses` 里
  Gmail uid 的出现次数与最近时间。

判读：
- 拉起尝试持续增长、通知不来 → GMS 一直在投 → Gmail 自身的同步/通知问题；
- 只在开机后增长一次 → 之后 GMS 不再投递 → FCM 连接/网络问题；
- 冻结尝试持续增长 → Gmail 一直被冻，投递被挡。

**1.0.8（2026-11-06）——稳定优先，冻结拦截整体移除**

实机结论：1.0.6/1.0.7 的「决策层冻结拦截」同样会让荣耀状态机失稳——1.0.7 里相册直接无响应。
**这台 ROM 上任何形式的冻结拦截都不能做**。

- 🗑️ `FreezeHooks` **不再安装**（1.0.10 已连同源码一起删除）；
- 🧹 升级时强制清掉 `F_FREEZE` 一次（`safe_108`），界面上该项已标为停用；
- 保留：FCM 广播放行、Google 可达、keep-alive、wakelock、闹钟、网络策略放行；
- 放行启动仍默认关。

**1.0.7（2026-11-06，Gmail 定向实验）**

实机证据：Telegram 的 FCM 广播持续到达（31 条），`放行 GMS 联网 0`（GMS 没被断网），
而 Gmail 只在开机后不久收到一次（锁屏那条是 41 分钟前的），之后一直静默。
差异只剩「Gmail 进程本身被冻 / 被停止，GMS 投递时拉不起来」。

- 只对 **Gmail 一个包** 做最小豁免：加入冻结保护集合 + 允许 GMS 调用
  `shouldPreventStartService` / `shouldPreventStartProcess` 时放行；
- 其它 27 个放行应用完全不变，也不开投递窗口（避免再次出现 1.0.3 那种 ANR）；
- `F_START` 仍然默认关，但 Gmail 的豁免不依赖它（由 `F_FREEZE` 总开关控制）。

如果这版 Gmail 仍然收不到，基本可以判定不是系统拦截，而是 Gmail 侧的 FCM 注册/账号问题，
需要从 Gmail 自身（清除数据重登、账号同步）排查。

**1.0.6（2026-11-06，第六轮实机反馈后）——只保 GMS、只在决策层拦**

实机证据：重启后 Gmail 弹出了上一次测试的消息 → **Gmail 的 FCM 是通的**，断的是开机一段时间之后的链路。
1.0.5 为了修输入法把冻结全关了，GMS 也就跟着被冻，所以新消息又不来。

- 🎯 冻结保护改成 **只保护 GMS 核心**（GMS/GSF/Play），不再管放行应用；
- 🎯 只在 **决策层** 拦（`HnFreezerController#freeze` / `PGManagerService#freezeAppProcesses` /
  `CachedAppOptimizer$FreezeHandler`），**删掉 `Process.setProcessFrozen` 那个内核层 hook**——
  就是它让荣耀的冻结状态机与实际 cgroup 不一致，导致输入法调不出来；
- 🌐 新增 `F_NET`：`NetworkPolicyManagerService#isUidNetworkingBlocked` /
  `isUidRestrictedOnMeteredNetworks` 对 GMS 核心返回 false，防止「后台数据限制」把 FCM socket 拆了；
- 📊 状态页新增「放行 GMS 联网」计数、「冻结拦截 开/关」。

**1.0.5（2026-11-06，第五轮实机反馈后）——安全模式**

- 🛑 **默认不再直接拦冻结**。1.0.2~1.0.4 的冻结拦截（`Process.setProcessFrozen` / `HnFreezerController` /
  `PGManagerService.freezeAppProcesses`）会让荣耀内部的冻结状态机与实际 cgroup 状态不一致，实机出现
  **输入法调不出来、微信分身/Gmail 无响应**。`F_FREEZE` 默认改为关，升级时强制清一次。
- ✅ 改成顺着荣耀走：`isGoogleConnectOK` 返回 true + 直接置位 `mIsGoogleServerConnectedOK`，
  再强制 `notifyGoogleKeepAlive(pkg,true)` —— 让系统**自己**决定不冻 GMS，而不是我们去抢冻结。
- 📊 状态页新增「冻结拦截 开/关、放行启动 开/关」，一眼看出当前是不是激进模式。
- 需要更激进的冻结拦截时，界面上手动打开「阻止系统冻结」即可，但要知道代价。

**1.0.4（2026-11-06，第四轮实机反馈后）**

- 🐛 **修「模块导致微信分身 / Gmail 卡死、无响应」**：1.0.3 的 `F_START` 挂了 10 个 `shouldPrevent*` 方法、
  对任意调用方放行，还每次开 20 秒免冻结窗口——4 分钟放行 **1714 次**，PowerGenie 不停重试冻结，
  系统被拖住。现在：
  - `F_START` **默认关闭**，升级时自动清掉一次（`AppConfig.migrate`）；
  - 即使手动打开，也只挂 `shouldPreventStartService`，且只认「调用方是 GMS/GSF」+「目标在放行列表」，
    不再开窗口、不再碰 `shouldPreventBgProcessLocked` / `isExemptBroadcast` 这些大范围入口。
- 📉 状态页「放行启动」计数应回到 0（除非你手动打开该开关并真的收到 GMS 拉起）。
- ℹ️ Gmail 如果**前台也收不到、必须手动下拉刷新**，说明它根本没收到 FCM（不是后台限制），
  模块无法修复 FCM 注册；见 §3.1。

**1.0.3（2026-11-06，第三轮实机日志后）**

- 🐛 **配置终于能改动了**：实测 system_server 收到的 App 广播 sender 被记成 `uid=1000 pkg=null`，按身份校验必然拒绝。
  改成模块 App 提供**只读 ContentProvider**（`com.honorfcm.fix.config`），system_server 直接 `query` 拉配置；
  广播只当「配置变了」的提醒。界面上的勾选/开关现在会真正生效。
- ✨ **新增 `F_START`：放行 GMS 拉起应用**（`shouldPreventStartService` / `shouldPreventStartProcess` /
  `shouldPreventSendBroadcast` / `isExemptBroadcast` 等）。现代 FCM 有两条投递路径，广播只是其中一条：
  Gmail 这类应用由 GMS **直接 startService 到 `FirebaseMessagingService`**，不经过广播（实机日志里
  Telegram 有 22 条 FCM 广播、Gmail 0 条）。这条路径原来被荣耀的关联启动/服务启动限制拦住。
- 放行启动时同样开 20 秒投递窗口，避免刚拉起又被冻回去。
- 状态页新增「放行启动」计数。

**1.0.2（2026-11-06，第二轮实机日志后）**

- 🐛 **修「配置广播注册失败」**：1.0.1 在 AMS 还没发布时 `registerReceiver` 直接 NPE，之后不再重试 →
  状态页永远「查询中…」。现在 3 秒一次重试（最多 3 分钟），成功才算数。
- 🐛 **修卡顿/刷屏**：`allow GMS wakelock` 这类热路径原来每来一次就 `XposedBridge.log`（一次跨进程调用），
  在 system_server 的锁里高频调用会拖慢系统。现在热路径只写本地 logcat，30 秒最多一条，
  5 分钟才往 LSPosed 日志写一次；计数不丢。
- ✨ **新增 `F_GOOGLE`：让连通性探测返回 true**。`PGGoogleServicePolicy#isGoogleConnectOK()` 是
  「Google 能不能连上」的唯一探测点（只被周期任务调用）。改成 true 后，荣耀自己会把
  `mIsGoogleServerConnectedOK` 置真、上报「Google 可达」，后面掐 wakelock / 降闹钟 / 不保活这串降级**根本不发生**。
  这比逐个拦热路径更干净，也是默认开。
- 🔁 状态页查询改成 2 秒一次、最多 6 次；13 秒还没有回包就给排查提示。
- 📊 状态页新增「改写 Google 探测」计数。

**1.0.1（2026-11-06，实机首轮反馈后）**

- 🐛 **修 system_server 早期 `PackageManager` 是 null**：1.0.0 在模块加载瞬间就去查包，日志里
  `queryBroadcastReceivers failed: NullPointerException`、`core uid=0 gmsUid=-1` —— 等于一个应用都没保护。
  现在等 PM 真能解析 `android` 的 uid 再刷新，失败每 3 秒重试（最多 30 次），之后每分钟自愈。
- 🐛 **修状态页一直「查询中…」**：状态查询不再要求发送方身份（只回状态）；配置仍严格校验
  （`getSentFromPackage()` == 模块包名，或发送 uid == 模块 uid），拒绝时回包里写明原因。
- 🔎 `HnFreezerController#freeze` 挂上了（1.0.0 实机日志确认这个类存在），现在会打印
  `params=[...] ret=...`，并按返回类型给安全的空结果（避免 `setResult(null)` 撞基本类型）。
- 🔁 `HonorApi`（拿 `IHwActivityManagerServiceEx`）失败后每 15 秒重试，不再一次失败就永久放弃。
- 📊 状态页新增「受保护：GMS 核心 uid N 个，放行包 M 个」。

**1.0.0**：首版。
