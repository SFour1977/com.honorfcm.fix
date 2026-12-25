package com.honorfcm.fix;

import android.app.AppOpsManager;
import android.content.Context;

/**
 * GMS 的「后台能力」探针：后台运行、任意后台运行、唤醒锁三项 AppOps。
 *
 * <p>为什么需要：2026-12-04 那一夜，GMS 进程一直在（`2 个运行中`），但 `c2dm` 从
 * 01:32 之后整夜一条都没有 —— 它连尝试都没尝试。kill 掉重启也没用，直到亮屏折腾
 * 才回来。这个形态不像「网络被掐」，更像「服务被禁止启动」。
 *
 * <p>如果 PG 在夜里把 GMS 的 `run_in_background` / `wake_lock` 关掉，症状会完全吻合：
 * 进程壳还在、MCS 起不来、没有心跳、杀掉也拉不起服务。这三项读出来就能定性。
 */
public final class AppOpsProbe {

    private AppOpsProbe() {
    }

    public static String describe() {
        Context c = Ctx.get();
        if (c == null) {
            return "上下文未就绪";
        }
        int uid = Protected.gmsUid();
        StringBuilder sb = new StringBuilder();
        sb.append("后台运行 ").append(mode(c, "android:run_in_background", uid));
        sb.append(" · 任意后台 ").append(mode(c, "android:run_any_in_background", uid));
        sb.append(" · 唤醒锁 ").append(mode(c, "android:wake_lock", uid));
        return sb.toString();
    }

    private static String mode(Context c, String opName, int uid) {
        try {
            AppOpsManager am = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (am == null || uid <= 0) {
                return "?";
            }
            java.lang.reflect.Method strOpToOp =
                    AppOpsManager.class.getMethod("strOpToOp", String.class);
            Object op = strOpToOp.invoke(null, opName);
            if (!(op instanceof Integer)) {
                return "?";
            }
            java.lang.reflect.Method check = AppOpsManager.class.getMethod(
                    "checkOpNoThrow", int.class, int.class, String.class);
            Object r = check.invoke(am, op, uid, "com.google.android.gms");
            int m = r instanceof Integer ? (Integer) r : -1;
            switch (m) {
                case AppOpsManager.MODE_ALLOWED:
                    return "允许";
                case AppOpsManager.MODE_IGNORED:
                    return "忽略";
                case AppOpsManager.MODE_ERRORED:
                    return "拒绝";
                case AppOpsManager.MODE_DEFAULT:
                    return "默认";
                case AppOpsManager.MODE_FOREGROUND:
                    return "仅前台";
                default:
                    return "?" + m;
            }
        } catch (Throwable t) {
            return "读不到";
        }
    }
}
