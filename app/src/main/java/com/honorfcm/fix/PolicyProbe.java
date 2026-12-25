package com.honorfcm.fix;

import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.PowerManager;

/**
 * GMS 的「后台策略」探针：后台数据、待机桶、电池优化。
 *
 * <p>为什么需要：2026-12-02 凌晨这一夜把「冻结」这条线基本排除了 —— 整夜 GMS 只被冻
 * 16 次，灭屏采样 10 条全部是「连接 0 · GMS 2 个运行中」，25 轮解冻也一次没救回来，
 * 甚至 01:32、02:34 两次 kill 后重新拉起的进程照样不建连。
 *
 * <p>进程活着、网络可达（alt2/5/7 全部 TLS 可达 5228）、却一条 socket 都不建，
 * 剩下最可能是系统按 uid 施加的策略限制：后台数据被禁、待机桶被压到 rare/restricted、
 * 或者电池优化把 GMS 当成可优化应用。这三项都能从系统 API 直接读出来。
 */
public final class PolicyProbe {

    private PolicyProbe() {
    }

    public static String describe() {
        Context c = Ctx.get();
        if (c == null) {
            return "上下文未就绪";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("数据节省 ").append(PowerProbe.dataSaverText());
        sb.append(" · 待机桶 ").append(bucketText(c));
        sb.append(" · 电池优化 ").append(batteryText(c));
        return sb.toString();
    }

    /** 待机桶：10 active / 20 working set / 30 frequent / 40 rare / 45 restricted / 50 never。 */
    private static String bucketText(Context c) {
        try {
            UsageStatsManager usm =
                    (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) {
                return "?";
            }
            int bucket = -1;
            try {
                java.lang.reflect.Method m = UsageStatsManager.class
                        .getMethod("getAppStandbyBucket", String.class);
                Object v = m.invoke(usm, "com.google.android.gms");
                if (v instanceof Integer) {
                    bucket = (Integer) v;
                }
            } catch (Throwable ignored) {
                // 取不到就只显示未知
            }
            return bucket + "(" + bucketName(bucket) + ")";
        } catch (Throwable t) {
            return "读不到";
        }
    }

    private static String bucketName(int bucket) {
        switch (bucket) {
            case 5:
                return "exempted";
            case 10:
                return "active";
            case 20:
                return "working";
            case 30:
                return "frequent";
            case 40:
                return "rare";
            case 45:
                return "restricted";
            case 50:
                return "never";
            default:
                return "?";
        }
    }

    private static String batteryText(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm == null) {
                return "?";
            }
            return pm.isIgnoringBatteryOptimizations("com.google.android.gms")
                    ? "已忽略" : "未忽略";
        } catch (Throwable t) {
            return "读不到";
        }
    }
}
