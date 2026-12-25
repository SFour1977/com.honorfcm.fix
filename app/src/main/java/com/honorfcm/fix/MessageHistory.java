package com.honorfcm.fix;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * system_server 侧保存最近的 FCM 事件，状态回包时随广播一起发给界面。
 *
 * <p>事件分三类：广播（应用收到 FCM 下行）、连接（GMS 长连接建立/恢复）、错误
 * （探测失败或长连接丢失）。只在内存里保留最近 {@link #MAX} 条，不写磁盘、不上传。
 * 模块重启后历史清空，这是测试版的预期行为。
 */
public final class MessageHistory {

    public static final int MAX = 200;

    public static final String KIND_BROADCAST = "broadcast";
    public static final String KIND_CONNECT = "connect";
    public static final String KIND_ERROR = "error";

    private static final String GMS_PKG = "com.google.android.gms";
    private static final Object LOCK = new Object();
    private static final ArrayList<Entry> ENTRIES = new ArrayList<>();
    private static volatile boolean notificationHook;

    private MessageHistory() {
    }

    public static void setNotificationHookAvailable(boolean available) {
        notificationHook = available;
    }

    public static final class Entry {
        public final long time;
        public final String kind;
        public final String pkg;
        public final String id;
        public final long durationMs;
        public final String priority;
        public final String title;
        public final String detail;
        /**
         * 广播是否真的走到了通知栏：1=已看到通知，0=只有广播没有通知（多半是后台同步），
         * -1=没有通知 hook，无法判断。
         */
        public volatile int shown;

        public Entry(long time, String kind, String pkg, String id, long durationMs,
                     String priority, String title, String detail, int shown) {
            this.time = time;
            this.kind = kind == null || kind.length() == 0 ? KIND_BROADCAST : kind;
            this.pkg = pkg == null ? "" : pkg;
            this.id = id == null ? "" : id;
            this.durationMs = Math.max(0L, durationMs);
            this.priority = priority == null || priority.length() == 0 ? "普通" : priority;
            this.title = title == null ? "" : title;
            this.detail = detail == null ? "" : detail;
            this.shown = shown;
        }

        public boolean isBroadcast() {
            return KIND_BROADCAST.equals(kind);
        }
    }

    public static void add(String pkg, String id, long durationMs, String priority) {
        if (pkg == null || pkg.length() == 0) {
            return;
        }
        int shown = notificationHook ? 0 : -1;
        Entry entry = new Entry(System.currentTimeMillis(), KIND_BROADCAST, pkg, id,
                durationMs, priority, "", "", shown);
        synchronized (LOCK) {
            ENTRIES.add(0, entry);
            trimLocked();
        }
    }

    public static void addConnect(int port) {
        int p = port > 0 ? port : 5228;
        addEvent(KIND_CONNECT, "FCM", "mtalk.google.com:" + p + " connected");
    }

    public static void addError(String detail) {
        addEvent(KIND_ERROR, "FCM", sanitize(detail));
    }

    private static void addEvent(String kind, String title, String detail) {
        Entry entry = new Entry(System.currentTimeMillis(), kind, GMS_PKG, "", 0L, "",
                title, detail, -1);
        synchronized (LOCK) {
            ENTRIES.add(0, entry);
            trimLocked();
        }
    }

    /**
     * 通知栏出现某个包的通知：把该包最近一条还没有标记过的 FCM 广播标成“实际显示”。
     *
     * <p>只接受广播之后 2 分钟内、或广播前 10 秒内的通知，避免把很久以后用户自己
     * 打开 App 产生的通知算到旧广播上。
     */
    public static void noteNotification(String pkg, long at) {
        if (pkg == null || pkg.length() == 0) {
            return;
        }
        synchronized (LOCK) {
            for (Entry e : ENTRIES) {
                if (!e.isBroadcast() || !pkg.equals(e.pkg)) {
                    continue;
                }
                long delta = at - e.time;
                if (delta < -10_000L || delta > 120_000L) {
                    continue;
                }
                e.shown = 1;
                return;
            }
        }
    }

    private static void trimLocked() {
        while (ENTRIES.size() > MAX) {
            ENTRIES.remove(ENTRIES.size() - 1);
        }
    }

    private static String sanitize(String detail) {
        if (detail == null) {
            return "";
        }
        String s = detail.replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    public static int size() {
        synchronized (LOCK) {
            return ENTRIES.size();
        }
    }

    public static List<Entry> list(int limit) {
        synchronized (LOCK) {
            int n = Math.min(Math.max(limit, 0), ENTRIES.size());
            return new ArrayList<>(ENTRIES.subList(0, n));
        }
    }

    public static Entry latest() {
        List<Entry> list = list(1);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * system_server -> App 的紧凑 JSON；字段 t=时间、k=类型、p=包名、id=消息 ID、
     * d=耗时、pr=优先级、ti=事件标题、de=事件详情、sh=通知是否显示。
     */
    public static String toJson(int limit) {
        JSONArray array = new JSONArray();
        for (Entry e : list(limit)) {
            try {
                JSONObject o = new JSONObject();
                o.put("t", e.time);
                o.put("k", e.kind);
                o.put("p", e.pkg);
                o.put("id", e.id);
                o.put("d", e.durationMs);
                o.put("pr", e.priority);
                if (e.title.length() > 0) {
                    o.put("ti", e.title);
                }
                if (e.detail.length() > 0) {
                    o.put("de", e.detail);
                }
                if (e.shown >= 0) {
                    o.put("sh", e.shown);
                }
                array.put(o);
            } catch (Throwable ignored) {
            }
        }
        return array.toString();
    }

    /** App 侧解析；任何一条坏数据都跳过，不影响其它记录。 */
    public static List<Entry> parse(String json) {
        List<Entry> out = new ArrayList<>();
        if (json == null || json.length() == 0) {
            return out;
        }
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String pkg = o.optString("p", "");
                if (pkg.length() == 0) {
                    continue;
                }
                String kind = o.optString("k", KIND_BROADCAST);
                out.add(new Entry(o.optLong("t", 0L), kind, pkg, o.optString("id", ""),
                        o.optLong("d", 0L), o.optString("pr", "普通"),
                        o.optString("ti", ""), o.optString("de", ""),
                        o.optInt("sh", -1)));
            }
        } catch (Throwable ignored) {
        }
        return Collections.unmodifiableList(out);
    }
}
