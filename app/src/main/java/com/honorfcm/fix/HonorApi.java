package com.honorfcm.fix;

import android.os.SystemClock;

import java.lang.reflect.Method;

import de.robv.android.xposed.XposedHelpers;

/**
 * 荣耀 system_server 里那几个「内部接口」的反射入口。
 *
 * <p>实现类（HwActivityManagerServiceEx 等）在另一个 jar 里，编译期拿不到；
 * 但工厂 {@code HwServiceExFactory.getHwActivityManagerServiceEx()} 是 public static，
 * 而且实现缺失时会退化成动态代理，所以调用它本身是安全的。
 *
 * <p>system_server 早期工厂可能还没准备好，所以失败后按 15 秒冷却重试，不是一次失败就永久放弃。
 */
public final class HonorApi {

    private static volatile boolean ok;
    private static volatile long lastAttempt;
    private static volatile int attempts;
    private static Object hwAms;
    private static Method setProcessUnfrozenForced;
    private static Method pgUpdateAppFreezeState;
    private static Object reasonPg;

    private HonorApi() {
    }

    public static boolean init(ClassLoader cl) {
        if (ok) {
            return true;
        }
        long now = SystemClock.elapsedRealtime();
        long last = lastAttempt;
        if (last != 0 && now - last < 15_000L) {
            return false;
        }
        synchronized (HonorApi.class) {
            if (ok) {
                return true;
            }
            now = SystemClock.elapsedRealtime();
            last = lastAttempt;
            if (last != 0 && now - last < 15_000L) {
                return false;
            }
            lastAttempt = now;
            attempts++;
            try {
                Class<?> factory = XposedHelpers.findClass("com.android.server.HwServiceExFactory", cl);
                hwAms = XposedHelpers.callStaticMethod(factory, "getHwActivityManagerServiceEx");
                if (hwAms == null) {
                    logFail("工厂返回 null");
                    return false;
                }
                if (java.lang.reflect.Proxy.isProxyClass(hwAms.getClass())) {
                    // 工厂在实现缺失时会退化成动态代理（所有方法返回默认值）。
                    // 这种对象不能用来「代替」原逻辑，否则冻结会变成什么都不做。
                    logFail("返回的是动态代理（实现 jar 缺失）");
                    return false;
                }
                Class<?> iface = XposedHelpers.findClass(
                        "com.android.server.am.IHwActivityManagerServiceEx", cl);
                Class<?> reason = XposedHelpers.findClass(
                        "com.android.server.am.IHnFrozenAppService$FreezerReason", cl);
                for (Object o : reason.getEnumConstants()) {
                    if (o instanceof Enum && "PG".equals(((Enum<?>) o).name())) {
                        reasonPg = o;
                    }
                }
                if (reasonPg == null) {
                    logFail("FreezerReason.PG 没找到");
                    return false;
                }
                setProcessUnfrozenForced = iface.getMethod("setProcessUnfrozenForced",
                        int.class, int.class, reason);
                try {
                    pgUpdateAppFreezeState = iface.getMethod("pgUpdateAppFreezeState",
                            String.class, boolean.class);
                } catch (Throwable ignored) {
                    pgUpdateAppFreezeState = null;
                }
                ok = true;
                DevLog.i("HonorApi ready: " + hwAms.getClass().getName());
            } catch (Throwable t) {
                logFail(t.toString());
            }
            return ok;
        }
    }

    private static void logFail(String why) {
        ok = false;
        if (attempts <= 3) {
            DevLog.w("HonorApi 不可用（第 " + attempts + " 次）：" + why);
        }
    }

    public static boolean ready() {
        return ok;
    }

    public static boolean setUnfrozenForced(int pid, int uid) {
        if (!ok) {
            return false;
        }
        try {
            setProcessUnfrozenForced.invoke(hwAms, pid, uid, reasonPg);
            return true;
        } catch (Throwable t) {
            DevLog.e("setProcessUnfrozenForced(" + pid + "," + uid + ") failed", t);
            return false;
        }
    }

    public static boolean pgUpdateAppFreezeState(String pkg, boolean keepAlive) {
        if (!ok || pgUpdateAppFreezeState == null) {
            return false;
        }
        try {
            pgUpdateAppFreezeState.invoke(hwAms, pkg, keepAlive);
            return true;
        } catch (Throwable t) {
            DevLog.e("pgUpdateAppFreezeState(" + pkg + ") failed", t);
            return false;
        }
    }
}
