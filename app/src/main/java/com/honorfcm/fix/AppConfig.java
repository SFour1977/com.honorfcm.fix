package com.honorfcm.fix;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/** App 侧保存用户选择，并把整份配置推给 system_server。 */
public final class AppConfig {

    private static final String PREFS = "config";
    private static final String KEY_ALLOW = "allow";
    private static final String KEY_AUTO = "auto";
    private static final String KEY_FLAGS = "flags";
    private static final String KEY_NET_USER = "net_user_set";
    private static final String KEY_WATCH_USER = "watch_user_set";

    private AppConfig() {
    }

    /**
     * 升级迁移：
     * <ul>
     *   <li>清掉已删除的功能位（旧的冻结/放行启动位），只保留当前 {@link Conf#F_ALL}；</li>
     *   <li>新增的网络放行默认打开，用户自己关过就保留；</li>
     *   <li>1.0.12 新增的链路看门狗同理默认打开，用户关过就不再强开。</li>
     * </ul>
     */
    public static void migrate(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int f = sp.getInt(KEY_FLAGS, Conf.F_DEFAULT);
        if (!sp.getBoolean(KEY_NET_USER, false)) {
            f |= Conf.F_NET;
        }
        if (!sp.getBoolean(KEY_WATCH_USER, false)) {
            f |= Conf.F_WATCH;
        }
        f &= Conf.F_ALL;
        sp.edit().putInt(KEY_FLAGS, f).apply();
    }

    /** 记住「用户改过这个开关」，迁移时就不要再替他打开。 */
    public static void markUserSet(Context ctx, String key) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(key, true).apply();
    }

    public static String keyNetUser() {
        return KEY_NET_USER;
    }

    public static String keyWatchUser() {
        return KEY_WATCH_USER;
    }

    public static Set<String> allow(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> def = new LinkedHashSet<>();
        Set<String> v = sp.getStringSet(KEY_ALLOW, def);
        return new LinkedHashSet<>(v == null ? def : v);
    }

    public static boolean auto(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, true);
    }

    public static int flags(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_FLAGS, Conf.F_DEFAULT);
    }

    public static void save(Context ctx, Set<String> allow, boolean auto, int flags) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet(KEY_ALLOW, new LinkedHashSet<>(allow))
                .putBoolean(KEY_AUTO, auto)
                .putInt(KEY_FLAGS, flags)
                .apply();
    }

    /** 把当前配置推给 system_server（真正数据走 provider，这条只是提醒）。 */
    public static void send(Context ctx) {
        try {
            Intent i = new Intent(Conf.ACTION_CONFIG);
            i.putStringArrayListExtra(Conf.EXTRA_ALLOW, new ArrayList<>(allow(ctx)));
            i.putExtra(Conf.EXTRA_AUTO, auto(ctx));
            i.putExtra(Conf.EXTRA_FLAGS, flags(ctx));
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static void requestStatus(Context ctx) {
        try {
            Intent i = new Intent(Conf.ACTION_STATUS_REQ);
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    /** 请求完整诊断回包，供界面导出日志；普通状态刷新仍只带最近 40 行。 */
    public static void requestDiagnostic(Context ctx) {
        try {
            Intent i = new Intent(Conf.ACTION_STATUS_REQ);
            i.putExtra(Conf.EXTRA_DIAG, true);
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    /** 手动让 system_server 立刻探测一次 mtalk。 */
    public static void requestProbe(Context ctx) {
        try {
            Intent i = new Intent(Conf.ACTION_PROBE);
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }
}
