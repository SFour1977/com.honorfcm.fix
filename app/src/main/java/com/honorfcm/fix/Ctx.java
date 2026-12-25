package com.honorfcm.fix;

import android.content.Context;
import android.os.SystemClock;

import de.robv.android.xposed.XposedHelpers;

/** 拿 system_server 的 system context（懒加载，system_server 早期可能还拿不到）。 */
public final class Ctx {

    private static volatile Context cached;
    private static volatile long lastWarn;

    private Ctx() {
    }

    public static Context get() {
        Context c = cached;
        if (c != null) {
            return c;
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = XposedHelpers.callStaticMethod(at, "currentActivityThread");
            if (thread == null) {
                return null;
            }
            Object ctx = XposedHelpers.callMethod(thread, "getSystemContext");
            if (ctx instanceof Context) {
                cached = (Context) ctx;
                DevLog.i("system context ready");
                return cached;
            }
        } catch (Throwable t) {
            // 早期会一直失败，别刷屏
            long now = SystemClock.elapsedRealtime();
            if (now - lastWarn > 30_000L) {
                lastWarn = now;
                DevLog.w("system context 还没就绪: " + t);
            }
        }
        return null;
    }
}
