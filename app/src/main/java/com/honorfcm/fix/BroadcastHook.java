package com.honorfcm.fix;

import android.content.Intent;
import android.os.SystemClock;

import java.lang.reflect.Method;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * FCM 广播放行到「已停止 / 刚被冻结」的应用。
 *
 * <p>Hook 点：{@code com.android.server.am.BroadcastController#broadcastIntentLocked}（Android 14+，
 * 荣耀 Android 17 上确认存在）。命中真实的 FCM action、且目标是放行应用时补
 * {@code FLAG_INCLUDE_STOPPED_PACKAGES}。
 *
 * <p>参数位置不写死：找唯一的 {@link Intent} 参数；appOp 是 {@code IIntentReceiver}
 * 之后的第一个 int（本机签名：Intent=3、appOp=7）。这样换 OTA 也不会因为参数表变动直接失配。
 */
public final class BroadcastHook {

    private static final long LOG_INTERVAL_MS = 60_000L;
    private static final java.util.HashMap<String, Long> LAST_LOG = new java.util.HashMap<>();

    private BroadcastHook() {
    }

    public static void install(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.am.BroadcastController", cl);
        if (cls == null) {
            Status.hookMiss("broadcast", "BroadcastController 不存在");
            return;
        }
        Method target = null;
        int intentIdx = -1;
        int appOpIdx = -1;
        int best = -1;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"broadcastIntentLocked".equals(m.getName())) {
                continue;
            }
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length <= best) {
                continue;
            }
            int ii = -1;
            int ri = -1;
            for (int i = 0; i < ps.length; i++) {
                if (ps[i] == Intent.class && ii < 0) {
                    ii = i;
                }
                if ("android.content.IIntentReceiver".equals(ps[i].getName())) {
                    ri = i;
                }
            }
            if (ii < 0) {
                continue;
            }
            int ai = -1;
            if (ri >= 0) {
                for (int i = ri + 1; i < ps.length; i++) {
                    if (ps[i] == int.class) {
                        ai = i;
                        break;
                    }
                }
            }
            target = m;
            intentIdx = ii;
            appOpIdx = ai;
            best = ps.length;
        }
        if (target == null) {
            Status.hookMiss("broadcast", "broadcastIntentLocked 没找到");
            return;
        }
        final int fi = intentIdx;
        final int fa = appOpIdx;
        try {
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        handle(param, fi, fa);
                    } catch (Throwable t) {
                        DevLog.e("broadcast hook error (allow original)", t);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object extra = param.getObjectExtra("fcm_history");
                    if (!(extra instanceof Pending)) {
                        return;
                    }
                    Pending pending = (Pending) extra;
                    long duration = SystemClock.elapsedRealtime() - pending.start;
                    try {
                        MessageHistory.add(pending.pkg, pending.id, duration, pending.priority);
                    } catch (Throwable t) {
                        DevLog.e("message history add failed", t);
                    }
                }
            });
            Status.hookOk("broadcast@BroadcastController(" + target.getParameterTypes().length + " args)");
            DevLog.i("broadcast hook: " + target + " intent=" + fi + " appOp=" + fa);
        } catch (Throwable t) {
            Status.hookErr("broadcast", t);
            DevLog.e("broadcast hook failed", t);
        }
    }

    private static void handle(XC_MethodHook.MethodHookParam param, int intentIdx, int appOpIdx) {
        if (!Conf.on(SystemConfig.get().flags, Conf.F_BROADCAST)) {
            return;
        }
        if (intentIdx >= param.args.length) {
            return;
        }
        Object arg = param.args[intentIdx];
        if (!(arg instanceof Intent)) {
            return;
        }
        Intent intent = (Intent) arg;
        if (!Conf.isFcmIntent(intent)) {
            return;
        }
        String pkg = Conf.targetPackage(intent);
        if (pkg == null || !Protected.isDeliveryTarget(pkg)) {
            return;
        }
        param.setObjectExtra("fcm_history", new Pending(
                pkg, messageId(intent), priorityOf(intent), SystemClock.elapsedRealtime()));
        boolean added = false;
        if ((intent.getFlags() & Intent.FLAG_INCLUDE_STOPPED_PACKAGES) == 0) {
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            added = true;
        }
        // appOp：与上游 fcmfix 一致，把 -1（OP_NONE）补成 POST_NOTIFICATION(11)，
        // 让这次投递带上可追踪的 op。参数位不确定时不动。
        if (appOpIdx >= 0 && appOpIdx < param.args.length
                && param.args[appOpIdx] instanceof Integer
                && ((Integer) param.args[appOpIdx]) == -1) {
            param.args[appOpIdx] = 11;
        }
        Status.countBroadcast();
        Window.open(pkg, Window.DEFAULT_MS);
        // 广播到达目标 App，比 /proc 扫到 ESTABLISHED 更早；只写内存标记，
        // 不在 AMS 广播锁内取消闹钟，具体取消交给看门狗线程。
        Watchdog.noteFcmBroadcast(pkg);
        logRateLimited(pkg, added);
    }

    private static String messageId(Intent intent) {
        String v = intent.getStringExtra("google.message_id");
        if (v == null || v.length() == 0) {
            v = intent.getStringExtra("message_id");
        }
        if (v == null || v.length() == 0) {
            v = intent.getStringExtra("gcm.message_id");
        }
        return v == null || v.length() == 0 ? "-" : v;
    }

    /**
     * FCM 的高优先级通常放在 google.priority=high；没有该字段时按普通处理。
     * 同时兼容不同 ROM 使用的 gcm.priority / priority / delivered_priority。
     */
    private static String priorityOf(Intent intent) {
        String[] keys = {"google.priority", "gcm.priority", "priority",
                "google.delivered_priority"};
        for (String key : keys) {
            Object raw = intent.getExtras() == null ? null : intent.getExtras().get(key);
            String value = raw == null ? null : String.valueOf(raw);
            if (value == null || value.length() == 0) {
                continue;
            }
            String s = value.trim().toLowerCase(Locale.ROOT);
            if ("high".equals(s) || "1".equals(s)) {
                return "高";
            }
            if ("normal".equals(s) || "2".equals(s) || "0".equals(s)) {
                return "普通";
            }
        }
        return "普通";
    }

    private static final class Pending {
        final String pkg;
        final String id;
        final String priority;
        final long start;

        Pending(String pkg, String id, String priority, long start) {
            this.pkg = pkg;
            this.id = id;
            this.priority = priority;
            this.start = start;
        }
    }

    private static void logRateLimited(String pkg, boolean added) {
        long now = System.currentTimeMillis();
        synchronized (LAST_LOG) {
            Long last = LAST_LOG.get(pkg);
            if (last != null && now - last < LOG_INTERVAL_MS) {
                return;
            }
            LAST_LOG.put(pkg, now);
        }
        DevLog.i("FCM broadcast -> " + pkg + (added ? " (补 INCLUDE_STOPPED_PACKAGES)" : ""));
    }
}
