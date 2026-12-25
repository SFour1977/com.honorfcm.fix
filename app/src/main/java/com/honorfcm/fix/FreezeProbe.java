package com.honorfcm.fix;

import android.os.SystemClock;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 只观测、不拦截的冻结探针。
 *
 * <p>history: 1.0.2~1.0.9 拦过冻结，导致荣耀冻结状态机与内核不一致（输入法调不出、
 * 相册/微信分身无响应），1.0.10 全部移除。这里刻意只做 after 观测，不 setResult、
 * 不改参数，确保不改变系统行为。
 *
 * <p>目的：确认 GMS 到底有没有被冻、走的是哪条 reason（PG / IAWARE_FAST / AOSP），
 * 而不是继续猜。
 */
public final class FreezeProbe {

    private static final AtomicInteger EVENTS = new AtomicInteger();
    private static final AtomicInteger GMS_FREEZE = new AtomicInteger();
    private static final AtomicInteger GMS_UNFREEZE = new AtomicInteger();
    /** uid -> {freeze, unfreeze}；实机上冻得最多的是 10321（不是 gmsUid），必须分开统计。 */
    private static final java.util.Map<Integer, int[]> BY_UID =
            new java.util.HashMap<>();
    private static final java.util.Map<Integer, String> NAMES = new java.util.HashMap<>();
    private static final java.util.Map<String, Integer> REASONS = new java.util.HashMap<>();
    private static final java.util.Map<Integer, Long> LAST_LOG =
            new java.util.HashMap<>();
    /**
     * GMS 被冻时的调用栈签名 -> 次数。
     *
     * <p>为什么需要：`reason=?`（直接调 `Process#setProcessFrozen`）占了冻结来源的大头，
     * 但 reason 为空就等于「不知道谁干的」。这里只在 uid 是 gmsUid 时抓 4 层栈
     * （每夜几十次，开销可忽略），去重后留 4 个签名，下次导出就能直接点名是哪个组件。
     */
    private static final java.util.Map<String, Integer> CALLERS =
            new java.util.LinkedHashMap<>();
    private static final int CALLER_MAX = 4;
    private static volatile String lastEvent = "";
    private static volatile long lastAt;

    private FreezeProbe() {
    }

    public static void install(ClassLoader cl) {
        hookHnFreezer(cl);
        hookProcessFreeze(cl);
    }

    private static void hookHnFreezer(ClassLoader cl) {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClassIfExists(
                    "com.android.server.am.HnFreezerController", cl);
        } catch (Throwable t) {
            Status.hookErr("freezeObs@HnFreezerController", t);
            return;
        }
        if (cls == null) {
            Status.hookMiss("freezeObs@HnFreezerController", "类不存在");
            return;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"setProcessFrozen".equals(m.getName())) {
                continue;
            }
            if (m.getParameterTypes().length < 3) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        observe(param, "HnFreezer");
                    }
                });
                n++;
            } catch (Throwable t) {
                Status.hookErr("freezeObs@HnFreezerController", t);
            }
        }
        if (n == 0) {
            Status.hookMiss("freezeObs@HnFreezerController", "setProcessFrozen 没找到");
        } else {
            Status.hookOk("freezeObs@HnFreezerController(" + n + ")");
        }
    }

    private static void hookProcessFreeze(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass("android.os.Process", cl);
            int n = 0;
            for (Method m : cls.getDeclaredMethods()) {
                if (!"setProcessFrozen".equals(m.getName())) {
                    continue;
                }
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != 3 || pt[0] != int.class || pt[1] != int.class
                        || pt[2] != boolean.class) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        observe(param, "Process");
                    }
                });
                n++;
            }
            if (n == 0) {
                Status.hookMiss("freezeObs@Process", "签名没找到");
            } else {
                Status.hookOk("freezeObs@Process(" + n + ")");
            }
        } catch (Throwable t) {
            Status.hookErr("freezeObs@Process", t);
        }
    }

    /** 只读参数：第一个 int 当 pid、第二个当 uid、第一个 boolean 当 frozen、第一个枚举当 reason。 */
    private static void observe(XC_MethodHook.MethodHookParam param, String from) {
        try {
            Object[] a = param.args;
            if (a == null || a.length < 3) {
                return;
            }
            int pid = -1;
            int uid = -1;
            boolean frozen = true;
            boolean haveBool = false;
            String reason = "";
            for (Object o : a) {
                if (o instanceof Integer) {
                    int v = (Integer) o;
                    if (pid < 0) {
                        pid = v;
                    } else if (uid < 0) {
                        uid = v;
                    }
                } else if (o instanceof Boolean && !haveBool) {
                    frozen = (Boolean) o;
                    haveBool = true;
                } else if (o instanceof Enum) {
                    reason = ((Enum<?>) o).name();
                }
            }
            if (uid < 0) {
                return;
            }
            // 观测范围是“全部 GMS 核心 uid”，不只是 com.google.android.gms：
            // 实机日志里 PG / IAWARE_FAST 冻的是 10321，而 gmsUid 是 10320。
            if (!Protected.isCoreUid(uid)) {
                return;
            }
            int base = Protected.baseUid(uid);
            EVENTS.incrementAndGet();
            String pkgName = Protected.coreName(base);
            if (pkgName.length() == 0) {
                pkgName = resolvePackage(base);
            }
            if (pkgName.length() > 0) {
                synchronized (NAMES) {
                    NAMES.put(base, pkgName);
                }
            }
            if (frozen) {
                synchronized (REASONS) {
                    String key = reason.length() == 0 ? "无reason" : reason;
                    Integer c = REASONS.get(key);
                    REASONS.put(key, c == null ? 1 : c + 1);
                }
            }
            synchronized (BY_UID) {
                int[] c = BY_UID.get(base);
                if (c == null) {
                    c = new int[2];
                    BY_UID.put(base, c);
                }
                if (frozen) {
                    c[0]++;
                } else {
                    c[1]++;
                }
            }
            if (base == Protected.gmsUid()) {
                if (frozen) {
                    GMS_FREEZE.incrementAndGet();
                    noteCaller();
                } else {
                    GMS_UNFREEZE.incrementAndGet();
                }
            }
            lastEvent = from + " " + (frozen ? "freeze" : "unfreeze")
                    + " pid=" + pid + " uid=" + uid + " reason=" + (reason.length() == 0 ? "?" : reason);
            lastAt = System.currentTimeMillis();
            // HnFreezerController 每秒能刷几十条，按 uid 限制成 60 秒一条，避免刷爆日志。
            boolean log = false;
            synchronized (LAST_LOG) {
                Long prev = LAST_LOG.get(base);
                long now = SystemClock.elapsedRealtime();
                if (prev == null || now - prev >= 60_000L) {
                    LAST_LOG.put(base, now);
                    log = true;
                }
            }
            if (log) {
                DevLog.event("freezeObs", lastEvent);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 抓 GMS 冻结的调用方签名：跳过本模块与 Xposed 自己的帧，只留真正的调度方。 */
    private static void noteCaller() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            StringBuilder sb = new StringBuilder();
            int used = 0;
            for (StackTraceElement e : st) {
                String cn = e.getClassName();
                if (cn.startsWith("com.honorfcm.fix.")
                        || cn.startsWith("de.robv.android.xposed.")
                        || cn.startsWith("java.lang.Thread")
                        || cn.startsWith("android.os.Process")) {
                    continue;
                }
                if (used > 0) {
                    sb.append(" < ");
                }
                sb.append(shortCls(cn)).append('#').append(e.getMethodName());
                if (++used >= 4) {
                    break;
                }
            }
            if (sb.length() == 0) {
                return;
            }
            String key = sb.toString();
            synchronized (CALLERS) {
                Integer c = CALLERS.get(key);
                if (c == null) {
                    if (CALLERS.size() >= CALLER_MAX) {
                        return;
                    }
                    CALLERS.put(key, 1);
                } else {
                    CALLERS.put(key, c + 1);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** `com.android.server.am.HnFreezerController` -> `am.HnFreezerController`，一行塞得下。 */
    private static String shortCls(String cn) {
        int last = cn.lastIndexOf('.');
        if (last <= 0) {
            return cn;
        }
        int prev = cn.lastIndexOf('.', last - 1);
        return prev < 0 ? cn : cn.substring(prev + 1);
    }

    public static String callersText() {
        synchronized (CALLERS) {
            if (CALLERS.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (java.util.Map.Entry<String, Integer> e : CALLERS.entrySet()) {
                if (sb.length() > 0) {
                    sb.append("\n    ");
                }
                sb.append('×').append(e.getValue()).append(' ').append(e.getKey());
            }
            return sb.toString();
        }
    }

    /** 冻结目标不一定是 GMS 核心包，用 PackageManager 反查 uid 对应的包名（带缓存）。 */    private static String resolvePackage(int uid) {
        try {
            android.content.Context c = Ctx.get();
            if (c == null) {
                return "";
            }
            String[] pkgs = c.getPackageManager().getPackagesForUid(uid);
            if (pkgs == null || pkgs.length == 0) {
                return "";
            }
            String p = pkgs[0];
            if (p.startsWith("com.google.android.")) {
                p = p.substring("com.google.android.".length());
            } else if (p.startsWith("com.android.")) {
                p = p.substring("com.android.".length());
            }
            return p;
        } catch (Throwable t) {
            return "";
        }
    }

    public static String describe() {
        if (EVENTS.get() == 0) {
            return "尚无核心应用冻结/解冻记录（两个探针都只观测，不拦截）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("核心冻结 ");
        int totalFreeze = 0;
        int totalUnfreeze = 0;
        StringBuilder per = new StringBuilder();
        synchronized (BY_UID) {
            for (java.util.Map.Entry<Integer, int[]> e : BY_UID.entrySet()) {
                int uid = e.getKey();
                int f = e.getValue()[0];
                int u = e.getValue()[1];
                totalFreeze += f;
                totalUnfreeze += u;
                if (f == 0 && u == 0) {
                    continue;
                }
                if (per.length() > 0) {
                    per.append(" / ");
                }
                String name;
                synchronized (NAMES) {
                    name = NAMES.get(uid);
                }
                if (name == null || name.length() == 0) {
                    name = Protected.coreName(uid);
                }
                per.append(name == null || name.length() == 0 ? String.valueOf(uid) : name)
                        .append('=').append(f).append('/').append(u);
            }
        }
        sb.append(totalFreeze).append(" / 解冻 ").append(totalUnfreeze).append(" 次");
        if (per.length() > 0) {
            sb.append("（").append(per).append("）");
        }
        sb.append(" · GMS 自身 冻结 ").append(GMS_FREEZE.get())
                .append(" / 解冻 ").append(GMS_UNFREEZE.get());
        synchronized (REASONS) {
            if (!REASONS.isEmpty()) {
                sb.append(" · 冻结来源 ");
                boolean first = true;
                for (java.util.Map.Entry<String, Integer> e : REASONS.entrySet()) {
                    if (!first) {
                        sb.append('/');
                    }
                    first = false;
                    sb.append(e.getKey()).append('×').append(e.getValue());
                }
            }
        }
        if (lastEvent.length() > 0) {
            sb.append(" · 最近 ").append(lastEvent);
            if (lastAt > 0) {
                long ago = Math.max(0, System.currentTimeMillis() - lastAt) / 1000;
                if (ago < 60) {
                    sb.append("（").append(ago).append(" 秒前）");
                } else if (ago < 3600) {
                    sb.append("（").append(ago / 60).append(" 分钟前）");
                } else {
                    sb.append("（").append(ago / 3600).append(" 小时前）");
                }
            }
        }
        return sb.toString();
    }
}
