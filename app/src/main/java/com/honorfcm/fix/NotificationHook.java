package com.honorfcm.fix;

import android.app.Notification;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 判断 FCM 广播最后有没有真的变成通知栏消息。
 *
 * <p>FCM 的后台同步消息只走广播，不会调用 NotificationManager；用户能看见的消息
 * 一定会经过 {@code NotificationManagerService#enqueueNotificationInternal}。这里不拦截、
 * 不改通知，只在方法成功后把「同包名、最近的 FCM 广播」标成已显示，供状态页
 * 「最近消息」过滤后台同步消息。
 *
 * <p>Android 17 的参数表可能随 OTA 变化，因此不写死参数下标：只从 args 里找第一个
 * 包名字符串和 {@link Notification} 对象。hook 失败时不影响系统，只是「最近消息」
 * 退回无法判断通知状态的状态。
 */
public final class NotificationHook {

    private NotificationHook() {
    }

    public static void install(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.notification.NotificationManagerService", cl);
        if (cls == null) {
            Status.hookMiss("notify", "NotificationManagerService 不存在");
            return;
        }
        try {
            int count = 0;
            for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
                if (!"enqueueNotificationInternal".equals(m.getName())) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            handle(param);
                        } catch (Throwable t) {
                            DevLog.e("notification hook error (ignored)", t);
                        }
                    }
                });
                count++;
            }
            if (count == 0) {
                Status.hookMiss("notify", "enqueueNotificationInternal 没找到");
                return;
            }
            MessageHistory.setNotificationHookAvailable(true);
            Status.hookOk("notify@NotificationManagerService(" + count + ")");
            DevLog.i("notification hook: enqueueNotificationInternal x" + count);
        } catch (Throwable t) {
            Status.hookErr("notify", t);
            DevLog.e("notification hook failed", t);
        }
    }

    private static void handle(XC_MethodHook.MethodHookParam param) {
        if (param == null || param.args == null || param.getThrowable() != null) {
            return;
        }
        String pkg = null;
        for (Object arg : param.args) {
            if (arg instanceof String) {
                String s = (String) arg;
                if (s != null && s.length() > 0) {
                    pkg = s;
                    break;
                }
            }
        }
        if (pkg == null) {
            return;
        }
        boolean hasNotification = false;
        for (Object arg : param.args) {
            if (arg instanceof Notification) {
                hasNotification = true;
                break;
            }
        }
        if (!hasNotification) {
            return;
        }
        MessageHistory.noteNotification(pkg, System.currentTimeMillis());
    }
}
