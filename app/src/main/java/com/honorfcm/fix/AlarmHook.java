package com.honorfcm.fix;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 荣耀的「智能心跳 / 场景策略」会把应用闹钟推迟（HnAlarmManagerService 里
 * adjustAlarmsBySmartHeartBeat / removePendingAlarmsBySmartHeartBeat，
 * 最终问 {@code HwServiceFactory.shouldDeferAlarm(Alarm)}）。
 *
 * <p>FCM 的重连、心跳都靠 GMS 的 alarm；被推迟就等于断线不恢复。
 * 这里对受保护 uid 直接回 false（不推迟）。
 */
public final class AlarmHook {

    private AlarmHook() {
    }

    public static void install(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.HwServiceFactory", cl);
        if (cls == null) {
            Status.hookMiss("alarm", "HwServiceFactory 不存在");
            return;
        }
        Method m = XposedHelpers.findMethodExactIfExists(cls, "shouldDeferAlarm", Object.class);
        if (m == null) {
            Status.hookMiss("alarm", "shouldDeferAlarm 没找到");
            return;
        }
        try {
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!Conf.on(SystemConfig.get().flags, Conf.F_ALARM)) {
                            return;
                        }
                        Object alarm = param.args.length > 0 ? param.args[0] : null;
                        if (alarm == null) {
                            return;
                        }
                        int uid = uidOf(alarm);
                        if (uid >= 0 && Protected.isCoreUid(uid)) {
                            param.setResult(false);
                            Status.countAlarm();
                            DevLog.i("allow alarm uid=" + uid);
                        }
                    } catch (Throwable t) {
                        DevLog.e("alarm hook error (allow original)", t);
                    }
                }
            });
            Status.hookOk("alarm@HwServiceFactory.shouldDeferAlarm");
        } catch (Throwable t) {
            Status.hookErr("alarm", t);
        }
    }

    private static int uidOf(Object alarm) {
        for (String field : new String[]{"uid", "creatorUid", "mUid"}) {
            try {
                return XposedHelpers.getIntField(alarm, field);
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }
}
