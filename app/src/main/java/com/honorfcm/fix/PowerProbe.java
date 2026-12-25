package com.honorfcm.fix;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

/**
 * 供电状态探针。
 *
 * <p>为什么需要：2026-12-02 那一夜整夜没断，但用户是插着充电器睡的。Android 在充电时
 * 基本不会进 Doze，这一夜因此不能算「关屏睡觉」的真实条件。日志里如果不写清楚有没有
 * 在充电，第二天看到「整夜正常」根本分不清是模块起效还是手机压根没睡。
 */
public final class PowerProbe {

    private PowerProbe() {
    }

    /** 例：充电中(AC) / 充电中(USB) / 未充电。 */
    public static String chargingText() {
        Context c = Ctx.get();
        if (c == null) {
            return "?";
        }
        try {
            Intent it = c.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (it != null) {
                int status = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int plugged = it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL
                        || plugged != 0;
                if (!charging) {
                    return "未充电";
                }
                switch (plugged) {
                    case BatteryManager.BATTERY_PLUGGED_AC:
                        return "充电中(AC)";
                    case BatteryManager.BATTERY_PLUGGED_USB:
                        return "充电中(USB)";
                    case BatteryManager.BATTERY_PLUGGED_WIRELESS:
                        return "充电中(无线)";
                    default:
                        return "充电中";
                }
            }
        } catch (Throwable ignored) {
            // 取不到就用 BatteryManager 兜底
        }
        try {
            BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
            return bm != null && bm.isCharging() ? "充电中" : "未充电";
        } catch (Throwable t) {
            return "?";
        }
    }

    public static boolean charging() {
        String s = chargingText();
        return s.startsWith("充电");
    }

    /** 全局「数据节省」开关；开着时后台数据会被系统掐。 */
    public static String dataSaverText() {
        Context c = Ctx.get();
        if (c == null) {
            return "?";
        }
        try {
            int v = android.provider.Settings.Global.getInt(c.getContentResolver(),
                    "data_saver_mode_enabled", 0);
            return v == 0 ? "关" : "开";
        } catch (Throwable t) {
            return "读不到";
        }
    }
}
