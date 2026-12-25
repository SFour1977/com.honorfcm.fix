package com.honorfcm.fix;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;

/**
 * system_server 侧收「配置变了」的提醒 / 回状态。
 *
 * <p>配置数据本身**不从广播里取**：实测 system_server 收到的 App 广播 sender uid 会被记成 1000、
 * pkg=null，没法鉴权。广播只当提醒，真正的数据由 {@link SystemConfig#pull(Context)} 去模块 App 的
 * 只读 provider 拉——provider 的 authority 由模块包独占，来源可信。
 */
public final class ConfigReceiver extends BroadcastReceiver {

    private static volatile boolean registered;
    private static HandlerThread thread;

    public static synchronized boolean register(Context ctx) {
        if (registered) {
            return true;
        }
        if (ctx == null) {
            return false;
        }
        try {
            if (thread == null || !thread.isAlive()) {
                thread = new HandlerThread("honor-fcmfix-cfg");
                thread.start();
            }
            Handler handler = new Handler(thread.getLooper());
            IntentFilter filter = new IntentFilter();
            filter.addAction(Conf.ACTION_CONFIG);
            filter.addAction(Conf.ACTION_STATUS_REQ);
            filter.addAction(Conf.ACTION_PROBE);
            ConfigReceiver receiver = new ConfigReceiver();
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, null, handler, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter, null, handler);
            }
            registered = true;
            Status.hookOk("configReceiver");
            DevLog.i("config receiver registered");
            return true;
        } catch (Throwable t) {
            // 典型：AMS 还没发布，registerReceiver 内部 NPE。等几秒再试。
            DevLog.w("register config receiver failed (will retry): " + t);
            return false;
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String action = intent == null ? null : intent.getAction();
            if (action == null) {
                return;
            }
            if (Conf.ACTION_CONFIG.equals(action)) {
                boolean pulled = SystemConfig.pull(context);
                boolean refreshed = pulled && Protected.refresh(context);
                Watchdog.kick();
                DevLog.i("config ping: pulled=" + pulled + " refreshed=" + refreshed);
                reply(context, pulled ? null : "收到配置变更，但读取模块配置失败");
                return;
            }
            if (Conf.ACTION_PROBE.equals(action)) {
                // 手动探测：先回执，探测完再回一条完整状态（探测本身是阻塞调用，放独立线程）
                Watchdog.start(context);
                reply(context, "收到，正在探测 mtalk 与 GMS 长连接…");
                final Context c = context;
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String result;
                        try {
                            result = Watchdog.probeNowBlocking();
                        } catch (Throwable e) {
                            result = "探测异常: " + e;
                        }
                        reply(c, "手动探测：" + result);
                    }
                }, "honor-fcmfix-manual-probe");
                t.setDaemon(true);
                t.start();
                return;
            }
            reply(context, null, intent.getBooleanExtra(Conf.EXTRA_DIAG, false));
        } catch (Throwable t) {
            DevLog.e("config receiver error", t);
        }
    }

    private static void reply(Context context, String note) {
        reply(context, note, false);
    }

    private static void reply(Context context, String note, boolean diagnostic) {
        Intent r = new Intent(Conf.ACTION_STATUS);
        r.setPackage(Conf.MODULE_PKG);
        String report = Status.report(diagnostic ? 200 : 40);
        if (note != null) {
            report = note + "\n\n" + report;
        }
        r.putExtra(Conf.EXTRA_REPORT, report);
        r.putExtra(Conf.EXTRA_VERSION, BuildInfo.VERSION_NAME);
        r.putExtra(Conf.EXTRA_DIAG, diagnostic);
        r.putExtra(Conf.EXTRA_HISTORY, MessageHistory.toJson(200));
        try {
            context.sendBroadcast(r);
        } catch (Throwable t) {
            DevLog.e("status reply failed", t);
        }
    }
}
