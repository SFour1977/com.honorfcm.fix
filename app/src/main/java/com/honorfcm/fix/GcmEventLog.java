package com.honorfcm.fix;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 夜间 GCM 事件留存。
 *
 * <p>为什么需要它：GCM Diagnostics 页面只在打开的那几秒能看到 STATUS，而模块导出的
 * logcat 在屏幕熄灭时缓冲区只有几分钟内容 —— 昨天凌晨 03:22～06:23 长连接连续缺失
 * 208 分钟，导出里却一条 GCM 记录都没有。
 *
 * <p>`c2dm` tag 是 GMS 自己往 events 缓冲区打的 GCM 事件（例如
 * `I c2dm : [-19,ERR_SERVICE_NOT_AVAILABLE,0,0]`），体积极小。这里常驻一个
 * tag 过滤的 logcat 进程，把 c2dm 行留在内存环形缓冲里，随诊断一起导出。
 */
public final class GcmEventLog {

    private static final int MAX = 200;
    private static final int TAIL = 10;

    private static final ArrayDeque<String> LINES = new ArrayDeque<>();
    private static final AtomicInteger TOTAL = new AtomicInteger();
    private static final AtomicInteger ERRORS = new AtomicInteger();
    private static volatile boolean started;
    private static volatile long startedAt;
    private static volatile String stopReason = "";
    private static volatile Process proc;
    private static volatile long lastAt;
    private static final AtomicInteger SESSIONS = new AtomicInteger();

    private GcmEventLog() {
    }

    public static void start() {
        if (started) {
            return;
        }
        started = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                startedAt = System.currentTimeMillis();
                Process p = null;
                try {
                    // 注意：不要再套 su。system_server 是 uid 1000，自己就有 READ_LOGS，
                    // 直接跑 logcat 就行；套 su 会被 Magisk 拒绝，2026-12-02 那版就是这么
                    // 采了 777 分钟 0 条的。
                    p = new ProcessBuilder("logcat", "-b", "events", "-b", "main", "-b", "system",
                            "-v", "threadtime", "-s", "c2dm:V", "GcmService:V", "McsService:V")
                            .redirectErrorStream(true).start();
                    proc = p;
                    BufferedReader in = new BufferedReader(new InputStreamReader(
                            p.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while ((line = in.readLine()) != null) {
                        add(line);
                    }
                } catch (Throwable t) {
                    stopReason = "无法启动 su/logcat";
                    DevLog.w("GCM 事件采集不可用: " + t);
                } finally {
                    if (p != null) {
                        int code = -1;
                        try {
                            code = p.waitFor();
                        } catch (Throwable ignored) {
                            // 忽略
                        }
                        p.destroy();
                        if (stopReason.length() == 0) {
                            stopReason = "logcat 已退出(code=" + code + ")";
                        }
                        DevLog.w("GCM 事件采集结束：" + stopReason + "，已收 " + TOTAL.get() + " 条");
                    }
                }
            }
        }, "honor-fcmfix-gcm-events");
        t.setDaemon(true);
        t.start();
    }

    private static void add(String line) {
        if (line == null || line.length() == 0) {
            return;
        }
        // logcat 自己的报错（权限不足等）要留下来，否则又变成「采了 0 条不知道为什么」
        if (line.contains("Permission denied") || line.contains("logcat:")) {
            stopReason = line.length() > 60 ? line.substring(0, 60) : line;
            return;
        }
        if (line.startsWith("---------")) {
            return;
        }
        // 只要 GMS 自己的 c2dm 事件；GcmService 的普通日志噪声很大，丢弃。
        if (!line.contains("c2dm")) {
            return;
        }
        String s = line.trim();
        synchronized (LINES) {
            LINES.addLast(s);
            if (LINES.size() > MAX) {
                LINES.removeFirst();
            }
        }
        TOTAL.incrementAndGet();
        lastAt = System.currentTimeMillis();
        if (s.contains("[-2,")) {
            SESSIONS.incrementAndGet();
        }
        if (s.contains("ERR_") || s.contains("[ -") || s.contains("[-")) {
            ERRORS.incrementAndGet();
        }
    }

    public static String describe() {
        if (!started) {
            return "未启动";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("采集 ").append(minutes()).append(" 分钟 · 事件 ")
                .append(TOTAL.get()).append(" 条 · 会话 ").append(SESSIONS.get())
                .append(" 次 · 错误 ").append(ERRORS.get()).append(" 条");
        if (lastAt != 0) {
            long age = Math.max(0, System.currentTimeMillis() - lastAt) / 60_000L;
            sb.append(" · 最后一条 ").append(age).append(" 分钟前");
        } else {
            sb.append(" · 最后一条 从未");
        }
        Process p = proc;
        sb.append(" · 采集进程 ").append(p == null ? "未启动" : (p.isAlive() ? "存活" : "已退出"));
        if (stopReason.length() > 0) {
            sb.append(" · ").append(stopReason);
        }
        synchronized (LINES) {
            int size = LINES.size();
            if (size == 0) {
                sb.append(" · 暂无 c2dm 记录");
                return sb.toString();
            }
            int skip = Math.max(0, size - TAIL);
            int i = 0;
            for (String s : LINES) {
                if (i++ < skip) {
                    continue;
                }
                sb.append("\n    ").append(s);
            }
        }
        return sb.toString();
    }

    private static long minutes() {
        if (startedAt == 0) {
            return 0;
        }
        return Math.max(0, System.currentTimeMillis() - startedAt) / 60_000L;
    }
}
