package com.honorfcm.fix;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * system_server 侧的配置：/data/system/honor_fcmfix.conf。
 *
 * <p>App 通过广播把配置推过来（校验发送方 uid），system_server 自己落盘、自己读；
 * 不依赖 XSharedPreferences（那套在多用户 / SELinux 下不稳）。
 */
public final class SystemConfig {

    public static final class Config {
        public final Set<String> allow = new LinkedHashSet<>();
        public boolean auto = true;
        public int flags = Conf.F_DEFAULT;

        public Config copy() {
            Config c = new Config();
            c.allow.addAll(allow);
            c.auto = auto;
            c.flags = flags;
            return c;
        }
    }

    private static volatile Config current = new Config();

    private SystemConfig() {
    }

    public static Config get() {
        return current;
    }

    public static void set(Config c) {
        current = c == null ? new Config() : c;
    }

    public static void load(Context ctx) {
        File f = new File(Conf.SYS_CONF);
        if (!f.exists()) {
            Status.configSource("default");
            return;
        }
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            Config c = new Config();
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if ("allow".equals(k)) {
                    c.allow.clear();
                    for (String p : v.split(",")) {
                        if (!p.trim().isEmpty()) {
                            c.allow.add(p.trim());
                        }
                    }
                } else if ("auto".equals(k)) {
                    c.auto = "1".equals(v) || "true".equalsIgnoreCase(v);
                } else if ("flags".equals(k)) {
                    try {
                        c.flags = Integer.parseInt(v);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            current = c;
            Status.configSource("file");
            DevLog.i("config loaded: allow=" + c.allow.size() + " auto=" + c.auto + " flags=" + c.flags);
        } catch (Throwable t) {
            DevLog.e("config load failed", t);
            Status.configSource("default(load failed)");
        }
    }

    /**
     * 从模块 App 的只读 provider 拉配置。
     *
     * <p>不用广播里的数据：实测 system_server 收到的 App 广播 sender uid 会被记成 1000 / pkg=null，
     * 没法鉴权；provider 的 authority 由模块包独占，数据来源可信。
     */
    public static boolean pull(Context ctx) {
        if (ctx == null) {
            return false;
        }
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(Uri.parse(Conf.PROVIDER_URI), null, null, null, null);
            if (c == null || !c.moveToFirst()) {
                return false;
            }
            Config cfg = new Config();
            String allow = c.getString(0);
            if (allow != null) {
                for (String p : allow.split(",")) {
                    if (!p.trim().isEmpty()) {
                        cfg.allow.add(p.trim());
                    }
                }
            }
            cfg.auto = c.getInt(1) == 1;
            cfg.flags = c.getInt(2);
            Config old = current;
            if (old != null && old.auto == cfg.auto && old.flags == cfg.flags
                    && old.allow.equals(cfg.allow)) {
                Status.configSource("provider(same)");
                return true;
            }
            current = cfg;
            save(cfg);
            Status.configSource("provider");
            return true;
        } catch (Throwable t) {
            DevLog.w("pull config from provider failed: " + t);
            return false;
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void save(Config c) {
        File tmp = new File(Conf.SYS_CONF + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(serialize(c).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            DevLog.e("config temp write failed", t);
            return;
        }
        if (!tmp.renameTo(new File(Conf.SYS_CONF))) {
            // 有些 SELinux 策略下 rename 会失败，退回直接写
            try (FileOutputStream out = new FileOutputStream(Conf.SYS_CONF)) {
                out.write(serialize(c).getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) {
                DevLog.e("config write failed", t);
            }
        }
    }

    private static String serialize(Config c) {
        StringBuilder sb = new StringBuilder();
        sb.append("# honor-fcmfix config, written by system_server\n");
        sb.append("v=1\n");
        sb.append("auto=").append(c.auto ? 1 : 0).append('\n');
        sb.append("flags=").append(c.flags).append('\n');
        sb.append("allow=");
        boolean first = true;
        for (String p : c.allow) {
            if (!first) {
                sb.append(',');
            }
            sb.append(p);
            first = false;
        }
        sb.append('\n');
        return sb.toString();
    }
}
