package com.honorfcm.fix;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 推送投递窗口：FCM 广播到达后，目标应用在这段时间内免冻结，够它拉正文 / 建连接。
 *
 * <p>参考 FCMFix ColorOS 的 20 秒窗口：不长期把用户装的所有 FCM 应用都挂成「不可冻结」，
 * 只保 GMS 长期活着，应用按需放开。
 */
public final class Window {

    public static final long DEFAULT_MS = 20_000L;

    private static final Map<String, Long> OPEN = new ConcurrentHashMap<>();

    private Window() {
    }

    public static void open(String pkg, long ms) {
        if (pkg == null) {
            return;
        }
        OPEN.put(pkg, System.currentTimeMillis() + Math.max(1000L, ms));
    }

    public static boolean isOpen(String pkg) {
        if (pkg == null) {
            return false;
        }
        Long until = OPEN.get(pkg);
        if (until == null) {
            return false;
        }
        if (until < System.currentTimeMillis()) {
            OPEN.remove(pkg, until);
            return false;
        }
        return true;
    }

    public static int size() {
        long now = System.currentTimeMillis();
        int n = 0;
        for (Long v : OPEN.values()) {
            if (v != null && v >= now) {
                n++;
            }
        }
        return n;
    }
}
