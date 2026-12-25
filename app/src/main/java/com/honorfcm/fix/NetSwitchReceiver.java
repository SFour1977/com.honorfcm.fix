package com.honorfcm.fix;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 模块 App 侧：收 system_server 的切网请求，用 root 执行 {@code svc}。
 *
 * <p>system_server 里调 Wi-Fi / 移动数据开关在部分 ROM 上会被拦（或缺权限），
 * 这时 {@link Watchdog} 会广播 {@link Conf#ACTION_NET_SWITCH_REQUEST} 过来；
 * 这里执行的就是 {@code tools/fcm-watchdog.sh} 里验证过的那两条命令，只是由模块托管。
 *
 * <p>只在「失败自动切网」打开时才会收到；需要 Magisk/KernelSU 已给本 App 授权 root，
 * 第一次会弹一次授权框。没有 root 就只会在 logcat 里留一行失败，不影响其它功能。
 *
 * <p>接收器受签名级权限 {@link Conf#PERM_NET_SWITCH} 保护，第三方 App 伪造不了。
 */
public final class NetSwitchReceiver extends BroadcastReceiver {

    private static final String TAG = "HonorFcmFixApp";

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String kind = intent.getStringExtra(Conf.EXTRA_NET_KIND);
        final String cmd;
        if ("data".equals(kind)) {
            // 和 system_server 的深切网保持同一语义：确认断开后保持 12 秒，
            // 恢复后再留 10 秒给 GMS 重连；不再使用 3 秒闪断。
            cmd = "svc data disable; sleep 12; svc data enable; sleep 10";
        } else {
            cmd = "svc wifi disable; sleep 12; svc wifi enable; sleep 10";
        }
        final PendingResult pending = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
                    int code = p.waitFor();
                    Log.i(TAG, "net switch via root: " + cmd + " exit=" + code);
                } catch (Throwable t) {
                    Log.w(TAG, "net switch via root failed (no su?): " + t);
                } finally {
                    if (pending != null) {
                        try {
                            pending.finish();
                        } catch (Throwable ignored) {
                        }
                    }
                }
                // 让打开着的界面刷新一次状态（探测结果会在下一次回包里）
                AppConfig.requestStatus(context);
            }
        }, "honor-fcmfix-net-switch").start();
    }
}
