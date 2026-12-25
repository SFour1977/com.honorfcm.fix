package com.honorfcm.fix;

import android.os.SystemClock;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XposedBridge;

/**
 * 日志：logcat + LSPosed 日志 + 内存环形缓冲（状态页通过广播取最近 40 条）。
 *
 * <p><b>热路径不要用 {@link #i}</b>：{@code XposedBridge.log} 是一次跨进程调用，
 * 在 system_server 的 wakelock / 冻结 / 广播钩子里频繁调用会拖慢甚至卡住系统。
 * 高频事件用 {@link #event}：只写 logcat（本地 socket），30 秒最多一条，
 * 并且 5 分钟才往 LSPosed 日志里写一次。
 */
public final class DevLog {

    private static final int MAX = 200;
    private static final ArrayDeque<String> RING = new ArrayDeque<>(MAX);
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static final ConcurrentHashMap<String, long[]> EVENTS = new ConcurrentHashMap<>();

    private DevLog() {
    }

    public static void i(String msg) {
        Log.i(Conf.TAG, msg);
        XposedBridge.log("[HonorFcmFix] " + msg);
        push("I " + msg);
    }

    /**
     * 高频事件：一定写 logcat（有节流），只有每 5 分钟才往 LSPosed 日志写一次。
     * 计数不丢——总数在状态页的计数器里。
     */
    public static void event(String key, String msg) {
        long now = SystemClock.elapsedRealtime();
        long[] state = EVENTS.get(key);
        if (state == null) {
            long[] fresh = new long[]{0L, 0L, 0L};
            state = EVENTS.putIfAbsent(key, fresh);
            if (state == null) {
                state = fresh;
            }
        }
        boolean logcat;
        boolean bridge;
        synchronized (state) {
            state[2]++;
            logcat = now - state[0] >= 30_000L;
            bridge = now - state[1] >= 300_000L;
            if (logcat) {
                state[0] = now;
            }
            if (bridge) {
                state[1] = now;
            }
        }
        if (logcat) {
            Log.i(Conf.TAG, msg);
            push("I " + msg);
        }
        if (bridge) {
            XposedBridge.log("[HonorFcmFix] " + msg);
        }
    }

    public static void w(String msg) {
        Log.w(Conf.TAG, msg);
        XposedBridge.log("[HonorFcmFix] W " + msg);
        push("W " + msg);
    }

    public static void e(String msg, Throwable t) {
        Log.e(Conf.TAG, msg, t);
        XposedBridge.log("[HonorFcmFix] E " + msg + (t == null ? "" : (": " + t)));
        push("E " + msg + (t == null ? "" : (": " + t)));
    }

    private static void push(String line) {
        synchronized (RING) {
            RING.addLast(TIME.format(new Date()) + " " + line);
            while (RING.size() > MAX) {
                RING.removeFirst();
            }
        }
    }

    public static String dump(int maxLines) {
        StringBuilder sb = new StringBuilder();
        synchronized (RING) {
            int skip = Math.max(0, RING.size() - maxLines);
            int i = 0;
            for (String s : RING) {
                if (i++ < skip) {
                    continue;
                }
                sb.append(s).append('\n');
            }
        }
        return sb.toString();
    }
}
