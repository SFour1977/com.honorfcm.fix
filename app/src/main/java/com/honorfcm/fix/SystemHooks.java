package com.honorfcm.fix;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.SystemClock;

/**
 * system_server 入口：先装 hook，再等 context / PackageManager 可用后加载配置、刷新保护集合、注册收配置的广播。
 *
 * <p>注意：模块在 system_server 里加载得很早（PMS 还没 ready），
 * 这时候 {@code context.getPackageManager()} 可能是 null，直接查包会 NPE ——
 * 所以这里必须等 PM 真的能解析出 "android" 的 uid 再刷新，并且失败后持续重试。
 */
public final class SystemHooks {

    private static volatile boolean installed;

    private SystemHooks() {
    }

    public static void install(final ClassLoader cl) {
        if (installed) {
            return;
        }
        installed = true;
        DevLog.i("system_server: android " + android.os.Build.VERSION.RELEASE
                + " (sdk " + android.os.Build.VERSION.SDK_INT + "), " + android.os.Build.MODEL);
        BroadcastHook.install(cl);
        NotificationHook.install(cl);
        PgHooks.install(cl);
        FreezeProbe.install(cl);
        AlarmHook.install(cl);
        NetHooks.install(cl);
        FirewallHooks.install(cl);
        GmsGuard.install(cl);
        startBackground(cl);
    }

    private static void startBackground(final ClassLoader cl) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                long t0 = SystemClock.elapsedRealtime();
                Context ctx = waitContext(180_000L);
                if (ctx == null) {
                    DevLog.e("system context 一直拿不到，配置 / 自动放行不可用（hook 仍在）", null);
                    return;
                }
                // 配置是文件，不依赖 PM；先读。注册广播尽早点一次（AMS 没起来会失败，后面重试）
                SystemConfig.load(ctx);
                ConfigReceiver.register(ctx);
                // 链路看门狗：探测 + 长连接状态；自己的守护线程，先起来
                Watchdog.start(ctx);
                // 夜间 GCM 事件留存（c2dm）：屏幕熄灭时 logcat 缓冲区只剩几分钟，
                // 没有它就无法知道凌晨 GCM 自己在报什么错
                GcmEventLog.start();

                if (!waitPackageManager(ctx, 180_000L)) {
                    DevLog.e("PackageManager 一直没就绪，自动放行不可用（可手动勾选）", null);
                } else {
                    DevLog.i("PackageManager ready after " + (SystemClock.elapsedRealtime() - t0) + "ms");
                }
                // 等 PM 就绪通常也意味着 AMS 已发布，这时再注册一次；失败继续每 3 秒重试
                for (int i = 0; i < 60 && !ConfigReceiver.register(ctx); i++) {
                    sleep(3000L);
                }
                // 配置：先读本地文件，再从模块 App 的只读 provider 拉一次（用户在界面上的勾选）
                SystemConfig.pull(ctx);
                refreshWithRetry(ctx, 30);
                HonorApi.init(cl);
                FirewallHooks.ensureCoreAllowed();
                DozeWhitelist.ensure();
                // PGManagerService 通常在 systemReady 后才可用。先走首选路径：
                // setPgConfig(6,0,百度/QQ) 换探测源；失败再用 kickConnected 兜底。
                for (int i = 0; i < 10; i++) {
                    if (PgHooks.assertProbeSource()) {
                        DevLog.i("PG probe source applied (boot)");
                        break;
                    }
                    PgHooks.kickConnected(cl);
                    sleep(3000L);
                }
                PgHooks.applyPolicyExtras();
                long lastPolicyAt = SystemClock.elapsedRealtime();

                while (true) {
                    try {
                        Thread.sleep(60_000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    PgHooks.restoreProbeSourceIfNeeded();
                    FirewallHooks.ensureCoreAllowed();
                    DozeWhitelist.ensure();
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastPolicyAt >= 30 * 60 * 1000L) {
                        // 每 30 分钟重推 URL / Google 组件 / grace / keepalive，
                        // 对应 HonorSchedulerUnlock 的 fcm_assert 周期。
                        PgHooks.reassertPolicy();
                        lastPolicyAt = now;
                    } else {
                        PgHooks.kickConnected(cl);
                    }
                    SystemConfig.pull(ctx);
                    if (!pmReady(ctx)) {
                        continue;
                    }
                    try {
                        Protected.refresh(ctx);
                    } catch (Throwable t) {
                        DevLog.w("periodic refresh failed: " + t);
                    }
                }
            }
        }, "honor-fcmfix-init");
        t.setDaemon(true);
        t.start();
    }

    private static Context waitContext(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            Context ctx = Ctx.get();
            if (ctx != null) {
                return ctx;
            }
            sleep(1000L);
        }
        return null;
    }

    private static boolean waitPackageManager(Context ctx, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (pmReady(ctx)) {
                return true;
            }
            sleep(2000L);
        }
        return false;
    }

    public static boolean pmReady(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            return pm != null && pm.getPackageUid("android", 0) > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void refreshWithRetry(Context ctx, int attempts) {
        for (int i = 0; i < attempts; i++) {
            try {
                if (Protected.refresh(ctx)) {
                    return;
                }
            } catch (Throwable t) {
                DevLog.w("refresh attempt " + i + " failed: " + t);
            }
            sleep(3000L);
        }
        DevLog.e("受保护集合仍然为空，自动放行没有生效；请在界面上手动勾选应用", null);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
