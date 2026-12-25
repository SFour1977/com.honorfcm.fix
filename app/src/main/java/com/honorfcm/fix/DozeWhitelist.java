package com.honorfcm.fix;

import android.os.IBinder;
import android.os.SystemClock;

import java.lang.reflect.Method;

/**
 * 把 GMS 放进 Android 的 power-save whitelist（Doze 白名单）。
 *
 * <p>Gmail 不做特殊保护，不加入这份白名单；它跟普通 FCM 应用一样。
 *
 * <p>这不是 HAware 的 google_app_ctrl.xml，而是 DeviceIdleController 维护的系统白名单。
 * 白名单只解决 Android Doze 的断网/延迟，不能替代防火墙 hook；调用失败（SELinux /
 * 权限 / service 未就绪）只记日志，不阻塞主流程。
 */
public final class DozeWhitelist {

    private static final String[] CORE = {
            "com.google.android.gms",
    };
    private static final long RETRY_MS = 10 * 60 * 1000L;

    private static volatile long lastAttemptAt;
    private static volatile String state = "未执行";

    private DozeWhitelist() {
    }

    public static void ensure() {
        if (!Conf.on(SystemConfig.get().flags, Conf.F_KEEPALIVE)) {
            state = "未启用（保持 GMS 唤醒关闭）";
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastAttemptAt != 0 && now - lastAttemptAt < RETRY_MS) {
            return;
        }
        lastAttemptAt = now;
        Object svc;
        try {
            svc = deviceIdleService();
        } catch (Throwable t) {
            state = "deviceidle 未就绪: " + shortError(t);
            DevLog.w("Doze whitelist: " + state);
            return;
        }
        if (svc == null) {
            state = "deviceidle 未就绪";
            DevLog.w("Doze whitelist: deviceidle 未就绪");
            return;
        }
        StringBuilder sb = new StringBuilder();
        int added = 0;
        int already = 0;
        int failed = 0;
        for (String pkg : CORE) {
            try {
                if (isWhitelisted(svc, pkg)) {
                    already++;
                    sb.append(pkg).append("=已在 ");
                    continue;
                }
                addWhitelisted(svc, pkg);
                added++;
                sb.append(pkg).append("=已加 ");
            } catch (Throwable t) {
                failed++;
                sb.append(pkg).append("=失败(").append(shortError(t)).append(") ");
                DevLog.w("Doze whitelist add " + pkg + " failed: " + t);
            }
        }
        state = "加 " + added + " / 已 " + already + " / 失败 " + failed
                + " · " + sb.toString().trim();
        DevLog.i("Doze whitelist: " + state);
    }

    private static boolean isWhitelisted(Object svc, String pkg) throws Throwable {
        Class<?> iface = Class.forName("android.os.IDeviceIdleController");
        Method m = iface.getMethod("isPowerSaveWhitelistApp", String.class);
        Object ret = m.invoke(svc, pkg);
        return Boolean.TRUE.equals(ret);
    }

    private static void addWhitelisted(Object svc, String pkg) throws Throwable {
        Class<?> iface = Class.forName("android.os.IDeviceIdleController");
        Method m = iface.getMethod("addPowerSaveWhitelistApp", String.class);
        m.invoke(svc, pkg);
    }

    private static Object deviceIdleService() throws Throwable {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Method getService = sm.getMethod("getService", String.class);
        IBinder binder = (IBinder) getService.invoke(null, "deviceidle");
        if (binder == null) {
            return null;
        }
        Class<?> stub = Class.forName("android.os.IDeviceIdleController$Stub");
        Method asInterface = stub.getMethod("asInterface", IBinder.class);
        return asInterface.invoke(null, binder);
    }

    private static String shortError(Throwable t) {
        if (t == null) {
            return "?";
        }
        String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }

    public static String describe() {
        return state;
    }
}
