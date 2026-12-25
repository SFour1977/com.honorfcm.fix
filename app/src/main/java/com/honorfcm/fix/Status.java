package com.honorfcm.fix;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** system_server 侧的 Hook 状态与计数器，状态页通过广播读取。 */
public final class Status {

    public static final String AUTHOR = "酷安：白水加糖注汽";

    private static final Map<String, String> HOOKS = new LinkedHashMap<>();
    private static final AtomicInteger BROADCAST = new AtomicInteger();
    private static final AtomicInteger WAKELOCK = new AtomicInteger();
    private static final AtomicInteger KEEPALIVE = new AtomicInteger();
    private static final AtomicInteger ALARM = new AtomicInteger();
    private static final AtomicInteger GOOGLE = new AtomicInteger();
    private static final AtomicInteger NET = new AtomicInteger();
    private static final AtomicInteger FIREWALL = new AtomicInteger();
    private static final AtomicInteger HAWARE_GUARD = new AtomicInteger();
    private static final AtomicInteger GMS_RESTART = new AtomicInteger();
    private static final AtomicInteger FREEZE_BLOCK = new AtomicInteger();
    private static final AtomicInteger FREEZE_SEEN = new AtomicInteger();
    private static volatile long bootAt = System.currentTimeMillis();
    private static volatile String configSource = "default";

    private Status() {
    }

    public static synchronized void hook(String name, String state) {
        HOOKS.put(name, state);
    }

    public static synchronized void hookOk(String name) {
        HOOKS.put(name, "OK");
    }

    public static synchronized void hookMiss(String name, String why) {
        HOOKS.put(name, "MISS " + why);
    }

    public static synchronized void hookErr(String name, Throwable t) {
        HOOKS.put(name, "ERR " + (t == null ? "?" : t.getClass().getSimpleName() + ": " + t.getMessage()));
    }

    public static void configSource(String source) {
        configSource = source;
    }

    public static String configSource() {
        return configSource;
    }

    public static void countBroadcast() {
        BROADCAST.incrementAndGet();
    }

    public static void countWakelock() {
        WAKELOCK.incrementAndGet();
    }

    public static void countKeepAlive() {
        KEEPALIVE.incrementAndGet();
    }

    public static void countAlarm() {
        ALARM.incrementAndGet();
    }

    public static void countGoogle() {
        GOOGLE.incrementAndGet();
    }

    public static void countNet() {
        NET.incrementAndGet();
    }

    public static void countFirewall() {
        countFirewall(1);
    }

    public static void countFirewall(int n) {
        if (n > 0) {
            FIREWALL.addAndGet(n);
        }
    }

    public static void countHawareGuard() {
        HAWARE_GUARD.incrementAndGet();
    }

    public static void countGmsRestart() {
        GMS_RESTART.incrementAndGet();
    }

    public static void countFreezeBlock(int n) {
        if (n > 0) {
            FREEZE_BLOCK.addAndGet(n);
        }
    }

    public static void countFreezeSeen(int n) {
        if (n > 0) {
            FREEZE_SEEN.addAndGet(n);
        }
    }

    /** Doze 空闲与否：判断“断链”是否只在深度待机里发生。 */
    private static String idleText() {
        try {
            android.content.Context c = Ctx.get();
            if (c == null) {
                return "context 未就绪";
            }
            android.os.PowerManager pm = (android.os.PowerManager)
                    c.getSystemService(android.content.Context.POWER_SERVICE);
            if (pm == null) {
                return "PowerManager 不可用";
            }
            return pm.isDeviceIdleMode() ? "Doze 空闲中" : "非 Doze 空闲";
        } catch (Throwable t) {
            return "读取失败 " + t.getClass().getSimpleName();
        }
    }

    public static String report() {
        return report(40);
    }

    /** 读已安装 APK 的 versionName，用来发现“装了新版但系统框架没重启”。 */
    private static String installedVersion() {
        try {
            android.content.Context c = Ctx.get();
            if (c == null) {
                return "";
            }
            return c.getPackageManager()
                    .getPackageInfo("com.honorfcm.fix", 0).versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    /** @param maxLogLines 普通状态页 40 行，导出诊断时 200 行。 */
    public static String report(int maxLogLines) {
        StringBuilder sb = new StringBuilder();
        sb.append("模块 ").append(BuildInfo.VERSION_NAME).append(" 已进入系统框架\n");
        String installed = installedVersion();
        if (installed.length() > 0 && !installed.equals(BuildInfo.VERSION_NAME)) {
            // 新 APK 装上了但系统框架还是旧代码 —— 只有重启手机才会加载新模块，
            // 之前就因为这个把 test12 的采集功能误判成“没生效”。
            sb.append("已安装 ").append(installed).append(" · 框架内仍是旧版本，需重启手机生效\n");
        }
        sb.append(AUTHOR).append('\n');
        sb.append("运行 ").append((System.currentTimeMillis() - bootAt) / 1000 / 60).append(" 分钟")
                .append(" · 配置来源 ").append(configSource).append('\n');
        sb.append("\nHook\n");
        synchronized (Status.class) {
            if (HOOKS.isEmpty()) {
                sb.append("  （还没安装任何 hook）\n");
            }
            for (Map.Entry<String, String> e : HOOKS.entrySet()) {
                sb.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            }
        }
        sb.append("\n计数\n");
        sb.append("  FCM 广播放行 ").append(BROADCAST.get()).append('\n');
        sb.append("  放行 wakelock ").append(WAKELOCK.get()).append('\n');
        sb.append("  强制 keep-alive ").append(KEEPALIVE.get()).append('\n');
        sb.append("  放行闹钟 ").append(ALARM.get()).append('\n');
        sb.append("  改写 Google 探测 ").append(GOOGLE.get()).append('\n');
        sb.append("  放行 GMS 联网 ").append(NET.get()).append('\n');
        sb.append("  GMS 强制重启 ").append(GMS_RESTART.get()).append('\n');
        sb.append("  阻止 PG 冻结 GMS ").append(FREEZE_BLOCK.get()).append('\n');
        sb.append("  PG 批次含 GMS（未拦）").append(FREEZE_SEEN.get()).append('\n');
        sb.append("  防火墙 deny 改 allow ").append(FIREWALL.get()).append('\n');
        sb.append("  HAware force-stop 拦截 ").append(HAWARE_GUARD.get()).append('\n');
        sb.append("\n荣耀 PG：").append(PgHooks.describe()).append('\n');
        sb.append("防火墙：").append(FirewallHooks.describe()).append('\n');
        sb.append("HAware 清理保护：").append(GmsGuard.describe()).append('\n');
        sb.append("Doze 白名单：").append(DozeWhitelist.describe()).append('\n');
        sb.append("GMS 策略：").append(PolicyProbe.describe()).append('\n');
        sb.append("GMS 权限：").append(AppOpsProbe.describe()).append('\n');
        sb.append("GMS 进程：").append(PgHooks.gmsProcessSummary()).append('\n');
        sb.append("设备状态：").append(idleText()).append('\n');
        sb.append("冻结观测：").append(FreezeProbe.describe()).append('\n');
        String callers = FreezeProbe.callersText();
        if (callers.length() > 0) {
            sb.append("GMS 冻结调用方：").append(callers).append('\n');
        }
        sb.append("GCM 事件：").append(GcmEventLog.describe()).append('\n');
        sb.append("\n链路\n").append(Watchdog.describe());
        sb.append("\n受保护\n  ").append(Protected.describe()).append('\n');
        String coreDesc = Protected.coreUidDesc();
        if (coreDesc.length() > 0) {
            sb.append("  核心 uid 映射：").append(coreDesc).append('\n');
        }
        sb.append("消息记录：").append(MessageHistory.size()).append(" 条\n");
        String logs = DevLog.dump(maxLogLines);
        if (logs.length() > 0) {
            sb.append("\n最近日志\n").append(logs);
        }
        return sb.toString();
    }
}
