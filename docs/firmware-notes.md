# 固件核对记录

本模块的 hook 点全部来自用户提供的固件（`honor-fcm-analysis.tar.gz` 里的 `services.jar` / `framework.jar`），
用 dexdump 反汇编 + 一个自己写的 DEX 解析器逐条核对。**没有**任何一条是从 ColorOS / MIUI 版本照搬的。

## 0. 固件信息

| 项 | 值（来自 `honor-getprop.txt`） |
|---|---|
| `ro.build.fingerprint` | `HONOR/BVL-AN16/HNBVL:17/HONORBVL-AN16/11DLDLD110SP7C00E110:user/release-keys` |
| `ro.build.display.id` | `BVL-AN16 11.0.0.110(SP7C00E110R110P1)` |
| `ro.build.version.magic` | `MagicOS_11.0.0` |
| `ro.build.version.release` / `sdk` | `17` / `37` |
| `ro.build.version.security_patch` | `2026-09-01` |
| `ro.config.marketing_name` | `荣耀Magic6 Pro` |
| GMS | `26.42.31`，`UPDATED_SYSTEM_APP`，`installerPackageName=com.android.vending` |

Doze 白名单里本来就有 `com.google.android.gms`（`deviceidle.txt`：`Whitelist (except idle) system apps`），
所以「收不到推送」不是 Doze 名单缺失，而是 PowerGenie 的冻结 / wakelock / 闹钟策略。

## 1. 自动核对（可复跑）

```powershell
python tools\verify_targets.py --firmware ..\honor-fcm-analysis\honor-fcm
```

本机跑出来的结果（2026-11-06）：

| hook | 签名 | dex |
|---|---|---|
| FCM 广播放行 | `BroadcastController#broadcastIntentLocked(ProcessRecord,String,String,Intent,String,ProcessRecord,IIntentReceiver,int,String,Bundle,String[],String[],String[],int,Bundle,boolean,boolean,int,int,int,int,int,BackgroundStartPrivileges,int[],BiFunction)` | `services.jar!classes.dex` |
| PG 下发保活 | `PGManagerService#notifyGoogleKeepAlive(String,boolean)` | `services.jar!classes2.dex` |
| PG 冻结入口 | `PGManagerService#freezeAppProcesses(PGFreezeOptions)` | `services.jar!classes2.dex` |
| PG 掐 GMS wakelock | `PGGoogleServicePolicy#isGmsWakeLockFilterTag(int,String,WorkSource)` | `services.jar!classes2.dex` |
| 荣耀闹钟推迟判定 | `HwServiceFactory#shouldDeferAlarm(Object)` | `services.jar!classes.dex` |
| AOSP 冻结路径 | `CachedAppOptimizer$FreezeHandler#freezeProcess(ProcessRecord)` | `services.jar!classes.dex` |
| 冻结最后一道 | `android.os.Process#setProcessFrozen(int,int,boolean)` | `framework.jar!classes3.dex` |
| 荣耀 AMS 扩展工厂 | `HwServiceExFactory#getHwActivityManagerServiceEx()` | `services.jar!classes.dex` |
| 冻结接口 | `IHwActivityManagerServiceEx#setProcessFrozen(int,int,boolean,FreezerReason)` | `services.jar!classes.dex` |
| 强制解冻接口 | `IHwActivityManagerServiceEx#setProcessUnfrozenForced(int,int,FreezerReason)` | `services.jar!classes.dex` |
| 保活状态接口 | `IHwActivityManagerServiceEx#pgUpdateAppFreezeState(String,boolean)` | `services.jar!classes.dex` |

`FreezerReason` 的枚举常量（从固件里读出来）：`AOSP`、`IAWARE_ACC`、`IAWARE_FAST`、`PG`、`SPEEDUP`。

## 2. 手动核对（怎么再验一遍）

```powershell
# 1) 把 services.jar / framework.jar 里的 classes*.dex 取出来
# 2) 反汇编
dexdump -d services-classes2.dex > services-2.txt
# 3) 切一个类出来看
python tools\dexinventory.py services-*.dex -o services.txt
python tools\show.py services.txt com.android.server.pg.PGManagerService
```

`tools/dexlib.py` 是一个最小 DEX 解析器（string/type/proto/field/method/class_def），
`tools/dexinventory.py` 输出「类 → 方法签名」清单，用来 grep。

## 3. 固件里没有的东西

用户的 `services.jar` / `framework.jar` **不包含**下面这些类（应该在荣耀的另一个 jar，
例如 `hwservices.jar` / `hwframework.jar`）：

- `com.android.server.am.HnFreezerController`（日志 tag 同名）
- `HnBroadcastQueueImpl`、`HnBroadcastRM`
- `IHwActivityManagerServiceEx` 的**实现类**（只有接口在 `services.jar` 里）
- `com.hihonor.pgmng.PGFreezeOptions`（只有引用，定义不在）

因此本模块：

- 不在编译期依赖这些类；`FreezeHooks` 里对 `HnFreezerController` 的 hook 是**按类名探测**的兜底，
  类不存在就显示 `N/A`，不影响其它 hook；
- 对 `IHwActivityManagerServiceEx` 只通过 `HwServiceExFactory` 的公开静态工厂反射拿实例，
  用接口方法调用（接口本身在 `services.jar` 里，签名可核对）。

如果要继续深挖（比如 `HnFreezerController` 的精确签名），需要再 pull：

```sh
adb shell ls /system/framework/*.jar
adb pull /system/framework/hwservices.jar
adb pull /system/framework/hwframework.jar
```

## 4. 日志证据（`honor-fcm-log.txt`）

```
HnFreezerController: freeze pid=… uid=… reason=PG result=0 state=0x1(PG)
HnFreezerController: freeze pid=… uid=… reason=IAWARE_FAST result=1 state=0x6(IAWARE_FAST|AOSP)
HnFreezerController: unfreeze pid=… uid=… reason=AOSP result=4 state=0x2(IAWARE_FAST)
PG_ash: F_Z com.hihonor.magicvoice OK! Type: -1 pid=[19935]
PG_ash: cSockets >> com.hihonor.magicvoice, uids : [10055]
PG_ash: com.google.android.gms is called by other app, delay to D!
SWAP_SCENE: Entering notifySceneData. EventType: FREEZE app: … uid: …
```

- `reason=PG` 对应 2.3 的 `setProcessFrozen(..., FreezerReason.PG)`；
- `reason=IAWARE_FAST` 说明还有一条「快速冻结」路径（`FreezerReason.IAWARE_FAST`），
  这条路径的调用点不在给出的固件里，靠 2.5 的 `Process.setProcessFrozen` 兜；
- `cSockets >>` 是冻结时顺手关 socket —— 长连接断掉的直接原因之一；
- `com.google.android.gms … delay to D!` 是 PowerGenie 的状态机把 GMS 往更深的待机状态压。
