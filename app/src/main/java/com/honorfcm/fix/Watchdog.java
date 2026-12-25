package com.honorfcm.fix;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telephony.TelephonyManager;

import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * FCM 链路看门狗：检测「FCM 到底通不通」，并在需要时切一次网络。
 *
 * <p>两层检测：
 * <ol>
 *   <li><b>长连接</b>（{@link FcmLink}）：读 /proc/net/tcp，看 GMS uid 有没有到 mtalk
 *       5228/5229/5230 的 ESTABLISHED 连接——这是「FCM 连接在不在」的直接证据；</li>
 *   <li><b>可达性</b>：另起一条 TCP 连 mtalk（先 5228，再 443），验证「现在能不能连上」；
 *       长连接缺失时再探测 GCM 候选备用端点 alt2 / alt5 / alt7，避免主端点成功
 *       掩盖备用端点不可达，也避免只盯 alt5 而漏掉 GCM 实际选中的 alt7。</li>
 * </ol>
 * 两者分开才有意义：连得上但长连接为 0 → GMS 没在维持连接（模块的保活策略该起作用了）；
 * 连不上 → 网络/DNS/端口问题，模块管不了，切网也未必有用。
 *
 * <p><b>切网默认关</b>，打开后连续失败 2 次才动一次；优先在 system_server 里直接关/开当前网络，
 * 没有权限就把 {@link Conf#ACTION_NET_SWITCH_REQUEST} 广播给模块 App，由它用 root 执行
 * {@code svc wifi/data disable|enable}（等价于 tools/fcm-watchdog.sh，但由模块托管、可配）。
 * 最多切 3 次，不恢复就熔断，等探测恢复再重新计数。
 *
 * <p>所有网络操作都在自己的守护线程里，不碰 system_server 的 main / binder 线程。
 */
public final class Watchdog {

    private static final String HOST = "mtalk.google.com";
    /**
     * GCM Diagnostics 实际出现过的备用端点。Google 会轮换 alt1~alt8，
     * 1.0.28 不再只盯 alt5；这里覆盖已实机见过的 alt2 / alt5 / alt7。
     */
    private static final String[] ALT_HOSTS = {
            "alt2-mtalk.google.com",
            "alt5-mtalk.google.com",
            "alt7-mtalk.google.com"
    };
    private static final int[] PORTS = {5228, 443};
    private static final int CONNECT_TIMEOUT_MS = 3000;

    private static final long OK_INTERVAL = 10 * 60 * 1000L;
    private static final long FAIL_INTERVAL = 3 * 60 * 1000L;
    /** 长连接缺失时的复查间隔；比正常 10 分钟更快，但不会像 config ping 那样每 6 秒一次。 */
    private static final long LINK_MISSING_INTERVAL = 3 * 60 * 1000L;
    /** config ping 触发即时探测的最小间隔；失败后的 kick 仍按 FAIL_INTERVAL 冷却。 */
    private static final long KICK_MIN_INTERVAL = 60_000L;
    /** 长连接缺失多久后先做轻量保活，避免网络刚恢复就误判。 */
    private static final long LINK_NUDGE_AFTER = 3 * 60 * 1000L;
    /** 轻量保活后仍无长连接，才允许把切网作为最后手段；总计从缺失开始算。 */
    private static final long LINK_SWITCH_AFTER = 6 * 60 * 1000L;
    private static final long LINK_NUDGE_COOLDOWN = 2 * 60 * 1000L;
    private static final long LINK_TOGGLE_COOLDOWN = 30 * 60 * 1000L;
    private static final int LINK_MAX_TOGGLES = 2;
    /** 切网上限后仍无长连接，才允许最后保底重启 GMS。 */
    private static final long LINK_FORCE_RESTART_AFTER = 15 * 60 * 1000L;
    /** 一次缺失周期最多重启两次；1.0.25 起两次之间至少隔 1 小时。 */
    private static final int MAX_FORCE_RESTARTS = 2;
    private static final long LINK_FORCE_RESTART_COOLDOWN = 60 * 60 * 1000L;
    private static final long ALT_PROBE_INTERVAL = 3 * 60 * 1000L;
    /** 长连接缺失时，用精确闹钟把看门狗从休眠里唤醒；只在缺失周期内生效。 */
    private static final long WAKE_ALARM_SLOP = 2_000L;
    /** 闹钟回调只持有很短一段 wakelock，够跑完一轮探测/DNS/解冻，不长期阻止休眠。 */
    private static final long WAKE_LOCK_TIMEOUT = 120_000L;
    /** 深切网是同步流程，必须单独持有一段更长的 wakelock，不能依赖已经结束的闹钟。 */
    private static final long DEEP_WAKE_LOCK_TIMEOUT = 5 * 60 * 1000L;
    /** GMS 重启后的唤醒阶梯：+1 / +5 / +10 分钟，每次只给 GMS 一个重连窗口。 */
    private static final long[] FORCE_WAKE_OFFSETS = {
            60_000L, 5 * 60 * 1000L, 10 * 60 * 1000L
    };
    /**
     * 网络变化时保持 GMS 解冻的时长。
     *
     * <p>依据 2026-12-01 的数据：04:02:36 深切网、04:02:43 PG 恰好把 GMS 放进冻结批次，
     * 04:02:48 网络恢复 validated —— GMS 在冻结状态下错过了 onAvailable，之后一直拿着
     * 失效的 network handle，重连一律 9ms 失败（net=0），直到重启手机才恢复
     * （09:59:34 `gtalk_heartbeat_reset: [66196,64.233.189.188:5228]`）。
     * 所以网络变化前后这两分钟，宁可多解冻几次，也不能让它错过回调。
     */
    private static final long THAW_WINDOW_MS = 120_000L;
    private static final long THAW_STEP_MS = 3_000L;
    private static volatile boolean thawRunning;
    private static volatile long thawUntil;
    private static volatile long lastThawAt;
    private static final int WAKE_REQUEST_CODE = 0x5741;
    /** 深切网：关掉当前网络后，最多等多久确认默认网络真的消失。 */
    private static final long NET_DOWN_CONFIRM_TIMEOUT = 20_000L;
    /** 确认断开后保持断网的时长；手动切网能救活的关键差异之一。 */
    private static final long NET_OFF_HOLD = 10_000L;
    /** 重新打开网络后，最多等多久确认新网络 validated。 */
    private static final long NET_UP_CONFIRM_TIMEOUT = 25_000L;
    /** validated 之后留给 GMS 重连的时间，再由看门狗复查长连接。 */
    private static final long NET_POST_UP_SETTLE = 8_000L;
    private static final long NET_POLL_STEP = 500L;
    private static final long FUSE_INTERVAL = 30 * 60 * 1000L;
    private static final long TOGGLE_COOLDOWN = 30 * 60 * 1000L;
    /** FCM 广播到达后，视为链路可用的观察窗口；窗口内不因 /proc 没看到 socket 就判定缺失。 */
    private static final long FCM_LIVENESS_GRACE = 15 * 60 * 1000L;
    private static final int FAIL_TRIGGER = 2;
    private static final int MAX_TOGGLES = 3;
    private static final long RECHECK_AFTER_TOGGLE = 15_000L;
    private static final long NET_EVENT_WINDOW = 20_000L;

    private static final Object LOCK = new Object();
    private static final Object PROBE_LOCK = new Object();
    private static final Object WAKE_LOCK = new Object();
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss", Locale.US);

    // ---- 长连接缺失时的定时唤醒（AlarmManager + 短 wakelock）----
    private static volatile AlarmManager alarmManager;
    private static volatile PowerManager.WakeLock wakeLock;
    private static volatile PowerManager.WakeLock deepWakeLock;
    private static volatile HandlerThread wakeThread;
    private static volatile PendingIntent wakePending;
    private static volatile String wakeToken;
    private static volatile boolean wakeReceiverRegistered;
    private static volatile boolean wakeReady;
    private static volatile boolean wakeExact = true;
    private static volatile boolean alarmScheduled;
    private static volatile long nextAlarmAt;
    private static volatile long lastWakeAt;
    private static volatile long lastWakeInitAt;
    private static volatile boolean forceWakeActive;
    private static volatile long forceWakeBase;
    private static volatile int forceWakeStep;
    private static final AtomicInteger WAKE_KICKS = new AtomicInteger();

    private static volatile Context ctx;
    private static volatile boolean started;
    private static volatile boolean requested;
    private static volatile boolean requestedForce;
    private static volatile boolean netRegistered;
    private static volatile boolean screenRegistered;
    private static volatile boolean screenTraceRunning;
    /** 深切网同步执行期间为 true：网络回调不能提前清零缺失计时/取消唤醒。 */
    private static volatile boolean deepSwitchInProgress;
    /** 注册默认网络回调时，系统会先回一次当前网络；这一次不是“切换”。 */
    private static volatile boolean netCallbackSeen;
    /** 熄屏期间跳过重启 GMS，只打一次日志。 */
    private static volatile boolean screenOffKillSkipped;
    /** 上一轮看到的 GMS 进程指纹，用来发现「没人杀、进程自己换了」。 */
    private static volatile String lastGmsPidSig = "";

    // ---- 断链快照（链路缺失时每 10 分钟留一条，供事后回看）----
    private static final int SNAP_MAX = 6;
    private static final long SNAP_INTERVAL = 10 * 60 * 1000L;
    private static final java.util.ArrayList<String> SNAPS = new java.util.ArrayList<>();
    private static volatile long lastSnapAt;

    // ---- 最近一次检测 / 累计计数（单写线程，读侧只读）----
    private static volatile long lastProbeAt;
    private static volatile long lastOkAt;
    private static volatile boolean lastOk;
    private static volatile boolean lastSkipped;
    private static volatile boolean lastProbeManual;
    private static volatile int lastPort;
    private static volatile long lastLatencyMs;
    private static volatile String lastError = "";
    private static volatile String lastSkipReason = "";
    private static volatile String lastDefaultNet = "";
    private static volatile boolean lastDefaultValidated;
    private static volatile String lastProbeNet = "";
    private static volatile boolean lastProbeFallback;
    private static volatile long lastAltProbeAt;
    private static volatile boolean lastAltOk;
    private static volatile boolean lastAltSkipped;
    private static volatile String lastAltError = "";
    private static volatile String lastAltText = "";
    private static volatile String lastPowerText = "";
    private static volatile FcmLink.State lastLink;
    private static volatile long linkAt;
    private static volatile long linkMissingSince;
    private static volatile long lastNudgeAt;
    private static volatile int linkNudges;
    private static volatile long lastLinkToggleAt;
    private static volatile int linkToggles;
    private static volatile boolean linkFuse;
    private static volatile String lastLinkToggle = "";
    private static volatile long lastForceRestartAt;
    private static volatile int forceRestarts;
    /** 「443 连接存在但 IP 未验证」的告警只打一次，避免每 3 分钟刷一条。 */
    private static volatile boolean link443Warned;
    private static volatile boolean fuse;
    private static volatile long lastToggleAt;
    private static volatile String lastToggle = "";
    private static volatile long lastNetEventAt;
    private static volatile String lastNetEvent = "";
    /** 最近一次 FCM 广播：它比 /proc 的 socket 扫描更早证明推送链路真的活着。 */
    private static volatile long lastFcmAt;
    private static volatile String lastFcmPkg = "";
    private static volatile boolean fcmRecoveryPending;
    private static volatile boolean linkWasPresent;
    private static volatile String lastHistoryError = "";
    private static volatile long lastHistoryErrorAt;
    private static volatile boolean lastTcpOk;
    private static volatile boolean lastTlsOk;
    private static volatile boolean lastTlsBlocked;
    private static volatile long lastTlsLatencyMs;
    private static volatile String lastTlsError = "";
    private static volatile int lastTlsPort;
    private static final AtomicInteger FCM_RECOVERIES = new AtomicInteger();
    private static final AtomicInteger TLS_BLOCKS = new AtomicInteger();
    private static final AtomicInteger PROBES = new AtomicInteger();
    private static final AtomicInteger OKS = new AtomicInteger();
    private static final AtomicInteger FAILS = new AtomicInteger();
    private static final AtomicInteger SKIPS = new AtomicInteger();
    private static final AtomicInteger MANUAL_PROBES = new AtomicInteger();
    private static final AtomicInteger MANUAL_OKS = new AtomicInteger();
    private static final AtomicInteger MANUAL_FAILS = new AtomicInteger();
    private static final AtomicInteger MANUAL_SKIPS = new AtomicInteger();
    private static final AtomicInteger STREAK = new AtomicInteger();
    private static final AtomicInteger TOGGLES = new AtomicInteger();
    private static final AtomicInteger NET_EVENTS = new AtomicInteger();

    private Watchdog() {
    }

    /**
     * 定时闹钟只发一个带随机 token 的私有 action；token 只存在于 system_server 内存里。
     * 第三方 App 即使知道 action，也伪造不了 token，最多触发一次无害的“忽略”。
     */
    private static final BroadcastReceiver WAKE_RECEIVER = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !Conf.ACTION_WAKE.equals(intent.getAction())) {
                return;
            }
            String token = intent.getStringExtra(Conf.EXTRA_WAKE_TOKEN);
            if (wakeToken == null || token == null || !wakeToken.equals(token)) {
                DevLog.event("wake", "忽略无 token 的定时唤醒广播");
                return;
            }
            onWakeAlarm();
        }
    };

    public static void start(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        ctx = app != null ? app : context;
        initWake(ctx);
        registerNetwork(ctx);
        registerScreen(ctx);
        if (started) {
            return;
        }
        synchronized (Watchdog.class) {
            if (started) {
                return;
            }
            started = true;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "honor-fcmfix-watchdog");
            t.setDaemon(true);
            t.start();
            DevLog.i("watchdog started");
        }
    }

    /**
     * 准备「长连接缺失时的定时唤醒」。
     *
     * <p>看门狗本身是一个普通 daemon 线程，设备进入深度休眠/Doze 后不会按墙上时间运行。
     * 1.0.22 在缺失周期里用 {@link AlarmManager#setExactAndAllowWhileIdle}（不可用时降级
     * 为 {@link AlarmManager#setAndAllowWhileIdle}）每 3 分钟发一次私有广播；广播里只做
     * {@link #kick()}，真正探测仍在看门狗线程，避免占用 system_server 的 binder/main 线程。
     *
     * <p>闹钟回调会持有一个 120 秒的短 wakelock，覆盖 DNS 4 秒超时、TCP 探测、解冻/保活等
     * 一轮动作；它不会在缺失周期外长期持有，也不会把一个 wakelock 一直挂着。深切网
     * 另有自己的 5 分钟 wakelock，不依赖这把闹钟短锁。
     */
    private static void initWake(Context c) {
        if (c == null) {
            return;
        }
        synchronized (WAKE_LOCK) {
            if (wakeReady) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (lastWakeInitAt != 0 && now - lastWakeInitAt < 30_000L) {
                return;
            }
            lastWakeInitAt = now;
            try {
                if (alarmManager == null) {
                    alarmManager = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
                }
                if (wakeLock == null) {
                    PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                                "HonorFcmFix:link-wake");
                        wakeLock.setReferenceCounted(false);
                    }
                }
                if (deepWakeLock == null) {
                    PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        deepWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                                "HonorFcmFix:deep-switch");
                        deepWakeLock.setReferenceCounted(false);
                    }
                }
                if (wakeToken == null) {
                    wakeToken = Long.toHexString(System.nanoTime())
                            + Long.toHexString(System.currentTimeMillis());
                }
                if (wakePending == null) {
                    Intent i = new Intent(Conf.ACTION_WAKE);
                    i.putExtra(Conf.EXTRA_WAKE_TOKEN, wakeToken);
                    i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                    wakePending = PendingIntent.getBroadcast(c, WAKE_REQUEST_CODE, i,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                }
                if (!wakeReceiverRegistered) {
                    if (wakeThread == null || !wakeThread.isAlive()) {
                        wakeThread = new HandlerThread("honor-fcmfix-wake");
                        wakeThread.start();
                    }
                    Handler handler = new Handler(wakeThread.getLooper());
                    IntentFilter filter = new IntentFilter(Conf.ACTION_WAKE);
                    if (Build.VERSION.SDK_INT >= 33) {
                        c.registerReceiver(WAKE_RECEIVER, filter, null, handler,
                                Context.RECEIVER_EXPORTED);
                    } else {
                        c.registerReceiver(WAKE_RECEIVER, filter, null, handler);
                    }
                    wakeReceiverRegistered = true;
                }
                wakeReady = alarmManager != null && wakePending != null
                        && wakeReceiverRegistered;
                if (wakeReady) {
                    DevLog.i("长连接定时唤醒就绪（缺失时 3 分钟，熔断后 30 分钟，精确闹钟）");
                } else {
                    DevLog.w("长连接定时唤醒不可用：AlarmManager/PendingIntent/Receiver 未就绪");
                }
            } catch (Throwable t) {
                wakeReady = false;
                DevLog.w("长连接定时唤醒初始化失败: " + t);
            }
        }
    }

    private static boolean ensureWakeReady() {
        // 开机时 AMS 还没发布，registerReceiver / getIntentSender 会全部拿到 null。
        // 这里每 60 秒把所有「一次注册、失败就没救了」的东西一起补一遍 —— 2026-12-02
        // 那次开机，screen receiver 挂了之后没有重试，灭屏窗口整晚都没生效。
        Context c = ctx;
        if (c != null) {
            if (!screenRegistered) {
                registerScreen(c);
            }
            if (!netRegistered) {
                registerNetwork(c);
            }
        }
        if (wakeReady) {
            return true;
        }
        if (c != null) {
            initWake(c);
        }
        return wakeReady;
    }

    /**
     * 安排下一次长连接缺失唤醒。只在缺失周期内调用，链路恢复/看门狗关闭会取消。
     */
    private static void scheduleWake(long now) {
        if (linkMissingSince == 0) {
            return;
        }
        long trigger = now + (recoveryFused() ? FUSE_INTERVAL : LINK_MISSING_INTERVAL)
                + WAKE_ALARM_SLOP;
        scheduleWakeAt(now, trigger);
    }

    /** 按指定触发时间安排主唤醒；深切网/重启阶梯进行中时让位，避免覆盖专用闹钟。 */
    private static void scheduleWakeAt(long now, long trigger) {
        if (linkMissingSince == 0) {
            return;
        }
        if (!Conf.on(SystemConfig.get().flags, Conf.F_WATCH)) {
            return;
        }
        // 只观测、不自动恢复时不需要把设备从休眠里叫醒；定时唤醒只服务恢复状态机。
        if (!Conf.on(SystemConfig.get().flags, Conf.F_WATCH_FIX)) {
            return;
        }
        if (deepSwitchInProgress || forceWakeActive) {
            return;
        }
        if (!ensureWakeReady()) {
            return;
        }
        if (trigger < now + 1_000L) {
            trigger = now + 1_000L;
        }
        synchronized (WAKE_LOCK) {
            if (alarmScheduled) {
                return;
            }
            armAlarmLocked(trigger, "已安排长连接唤醒（缺失推进，"
                    + (wakeExact ? "精确" : "降级") + "）");
        }
    }

    /** 调用方必须已经持有 {@link #WAKE_LOCK}。 */
    private static boolean armAlarmLocked(long trigger, String label) {
        try {
            if (wakeExact) {
                try {
                    alarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, wakePending);
                } catch (Throwable exactError) {
                    // 部分 ROM/省电策略会拒绝精确闹钟；降级成 allow-while-idle 后
                    // 仍能在 Doze 里唤醒，只是可能被系统延后几分钟。
                    wakeExact = false;
                    DevLog.w("精确闹钟不可用，降级为 setAndAllowWhileIdle: " + exactError);
                    alarmManager.setAndAllowWhileIdle(
                            AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, wakePending);
                }
            } else {
                alarmManager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, wakePending);
            }
            alarmScheduled = true;
            nextAlarmAt = trigger;
            DevLog.event("wake", label);
            return true;
        } catch (Throwable t) {
            alarmScheduled = false;
            nextAlarmAt = 0;
            DevLog.w("安排长连接唤醒失败: " + t);
            return false;
        }
    }

    /**
     * GMS 强制重启后，在 +1 / +5 / +10 分钟各叫醒一次。
     *
     * <p>强制 kill 只保证进程会重启，不保证 GMS 立刻重建 GCM 连接；这三段短窗口
     * 让它在有 CPU 的情况下自己跑重连。阶梯结束后仍回到原来的 30 分钟熔断节流。
     */
    private static void startForceWakeLadder(long now) {
        forceWakeBase = now;
        forceWakeStep = 0;
        forceWakeActive = true;
        DevLog.i("GMS 强制重启后启动唤醒阶梯：+1 / +5 / +10 分钟");
        scheduleForceWakeNext();
    }

    private static void scheduleForceWakeNext() {
        if (!forceWakeActive) {
            return;
        }
        if (!ensureWakeReady()) {
            forceWakeActive = false;
            return;
        }
        synchronized (WAKE_LOCK) {
            if (alarmManager == null || wakePending == null) {
                forceWakeActive = false;
                return;
            }
            int index = forceWakeStep;
            if (index < 0 || index >= FORCE_WAKE_OFFSETS.length) {
                forceWakeActive = false;
                return;
            }
            long now = SystemClock.elapsedRealtime();
            long trigger = forceWakeBase + FORCE_WAKE_OFFSETS[index];
            if (trigger < now + 1_000L) {
                trigger = now + 1_000L;
            }
            if (alarmScheduled) {
                try {
                    alarmManager.cancel(wakePending);
                } catch (Throwable ignored) {
                }
            }
            alarmScheduled = false;
            nextAlarmAt = 0;
            boolean armed = armAlarmLocked(trigger, "已安排强制重启后唤醒阶梯 "
                    + (index + 1) + "/" + FORCE_WAKE_OFFSETS.length
                    + "（+" + seconds(FORCE_WAKE_OFFSETS[index]) + " 秒）");
            if (!armed) {
                forceWakeActive = false;
            }
        }
    }

    private static void cancelWake(String reason) {
        synchronized (WAKE_LOCK) {
            boolean had = alarmScheduled;
            if (had && alarmManager != null && wakePending != null) {
                try {
                    alarmManager.cancel(wakePending);
                } catch (Throwable ignored) {
                }
            }
            alarmScheduled = false;
            nextAlarmAt = 0;
            forceWakeActive = false;
            forceWakeStep = 0;
            forceWakeBase = 0;
            releaseWakeLock();
            if (had) {
                DevLog.event("wake", "取消长连接唤醒: " + reason);
            }
        }
    }

    /** 闹钟广播线程：只拿短 wakelock、踢一下看门狗、安排下一次。 */
    private static void onWakeAlarm() {
        int firedBoost = -1;
        long now = SystemClock.elapsedRealtime();
        long forceBase = forceWakeBase;
        synchronized (WAKE_LOCK) {
            alarmScheduled = false;
            nextAlarmAt = 0;
            lastWakeAt = now;
            WAKE_KICKS.incrementAndGet();
            if (forceWakeActive) {
                firedBoost = forceWakeStep + 1;
                forceWakeStep++;
                if (forceWakeStep >= FORCE_WAKE_OFFSETS.length) {
                    forceWakeActive = false;
                }
            }
        }
        acquireWakeLock();
        long missing = linkMissingSince == 0
                ? 0 : now - linkMissingSince;
        if (firedBoost > 0) {
            DevLog.event("wake", "强制重启后唤醒阶梯：第 " + firedBoost + "/"
                    + FORCE_WAKE_OFFSETS.length + " 次（缺失 "
                    + (missing == 0 ? "未计时" : minutes(missing) + " 分钟") + "）");
        } else {
            DevLog.event("wake", "定时唤醒：推进长连接恢复（缺失 "
                    + (missing == 0 ? "未计时" : minutes(missing) + " 分钟") + "）");
        }
        kick();
        if (forceWakeActive) {
            scheduleForceWakeNext();
        } else if (firedBoost > 0) {
            // 阶梯结束；下一次按强制重启时刻 + 熔断间隔安排，保持原来的 30 分钟节流。
            long trigger = forceBase
                    + (linkFuse ? FUSE_INTERVAL : LINK_MISSING_INTERVAL) + WAKE_ALARM_SLOP;
            scheduleWakeAt(now, trigger);
        } else {
            scheduleWake(now);
        }
    }

    private static void acquireWakeLock() {
        try {
            if (wakeLock != null) {
                wakeLock.acquire(WAKE_LOCK_TIMEOUT);
            }
        } catch (Throwable t) {
            DevLog.w("获取探测 wakelock 失败: " + t);
        }
    }

    private static void acquireDeepWakeLock() {
        try {
            if (deepWakeLock != null) {
                deepWakeLock.acquire(DEEP_WAKE_LOCK_TIMEOUT);
            }
        } catch (Throwable t) {
            DevLog.w("获取深切网 wakelock 失败: " + t);
        }
    }

    private static void releaseDeepWakeLock() {
        try {
            if (deepWakeLock != null && deepWakeLock.isHeld()) {
                deepWakeLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 让探测线程醒一次（配置变更 / 手动探测 / 网络切换后调用）。
     *
     * <p>不立即绕过所有间隔：配置广播可能高频重复，真正是否探测仍由
     * {@link #shouldProbe()} 按最近一次结果和冷却时间决定。
     */
    public static void kick() {
        synchronized (LOCK) {
            requested = true;
            LOCK.notifyAll();
        }
    }

    /** 网络切换后延迟复测，避免刚断网/刚拨号时的假失败。 */
    private static void kickSoon(final long delayMs) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                sleep(delayMs);
                synchronized (LOCK) {
                    // 网络路径已经变了，这一次允许绕过 config kick 的 60 秒冷却；
                    // 但仍受失败后的 FAIL_INTERVAL 约束，避免把一次故障重复计数。
                    requested = true;
                    requestedForce = true;
                    LOCK.notifyAll();
                }
            }
        }, "honor-fcmfix-recheck");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 手动探测：当前线程直接跑一次，返回可读结果。
     *
     * <p>只有 ACTION_PROBE 的处理线程会调它，不占用 system_server 的 main/binder 线程。
     */
    public static String probeNowBlocking() {
        Probe p = probeOnce();
        record(p, true);
        AltReport alt = probeAltHosts();
        recordAlt(alt);
        return p.text + "；GCM 候选端点 " + alt.text;
    }

    // ------------------------------------------------------------------ loop

    /**
     * FCM 广播已经真实投递到目标 App：这比 /proc 里扫到 ESTABLISHED 更早、更强。
     *
     * <p>只在 BroadcastHook 命中真实 FCM intent 且目标在放行集合内时调用。
     * 这里不碰 AlarmManager / binder，只重置内存状态，避免在 AMS 广播锁内做重活；
     * 取消闹钟由看门狗线程看到 {@link #fcmRecoveryPending} 后再做。
     */
    public static void noteFcmBroadcast(String pkg) {
        long now = SystemClock.elapsedRealtime();
        lastFcmAt = now;
        lastFcmPkg = pkg == null ? "" : pkg;
        boolean hadMissing = linkMissingSince != 0;
        boolean hadState = hadMissing || fuse || linkFuse || linkToggles > 0
                || forceRestarts > 0 || TOGGLES.get() > 0;
        if (hadMissing) {
            long missingMs = now - linkMissingSince;
            DevLog.i("FCM 广播到达，判定链路可用：缺失 " + minutes(missingMs)
                    + " 分钟，包 " + (pkg == null ? "?" : pkg));
        } else if (hadState) {
            DevLog.i("FCM 广播到达，刷新链路活性，清空恢复计数");
        }
        // 广播已经到达，说明 GMS 到 FCM 的投递路径当前是活的；不要让缺失计时、
        // 切网冷却和 GMS 重启计数继续累积。
        linkMissingSince = 0;
        lastNudgeAt = 0;
        linkNudges = 0;
        lastLinkToggleAt = 0;
        linkToggles = 0;
        linkFuse = false;
        lastLinkToggle = "";
        forceRestarts = 0;
        lastForceRestartAt = 0;
        // 普通探测失败触发的网络熔断也一并解除：链路已活，没必要再按熔断节拍
        // 把设备叫醒；下一次探测仍会按正常 10 分钟节奏重新判断。
        fuse = false;
        TOGGLES.set(0);
        lastToggleAt = 0;
        lastToggle = "";
        if (hadMissing || hadState) {
            fcmRecoveryPending = true;
            FCM_RECOVERIES.incrementAndGet();
        }
    }

    /** FCM 广播是否在观察窗口内；窗口内不因 socket 未见就判长连接缺失。 */
    private static boolean fcmLivenessFresh(long now) {
        return lastFcmAt != 0 && now - lastFcmAt < FCM_LIVENESS_GRACE;
    }

    private static boolean recoveryFused() {
        return fuse || linkFuse || forceRestarts >= MAX_FORCE_RESTARTS;
    }

    private static void loop() {
        while (true) {
            synchronized (LOCK) {
                try {
                    LOCK.wait(60_000L);
                } catch (InterruptedException e) {
                    return;
                }
            }
            try {
                // 开机时 AMS 往往还没发布，第一次 initWake 会失败（registerReceiver/
                // getIntentSender 拿到 null）。看门狗每轮都重试一次；AMS 就绪后这里会
                // 自动注册唤醒 receiver，并给已经处于缺失周期的链路补排闹钟。
                ensureWakeReady();
                checkGmsProcessChange();
                if (fcmRecoveryPending) {
                    fcmRecoveryPending = false;
                    cancelWake("FCM 广播已到达，判定链路可用");
                }
                if (wakeReady && linkMissingSince != 0) {
                    scheduleWake(SystemClock.elapsedRealtime());
                }
                if (!shouldProbe()) {
                    continue;
                }
                Probe p = probeOnce();
                record(p);
                if (p.skipped) {
                    // 网络未就绪/没有默认网络时，探测不能算失败，但长连接缺失的
                    // 解冻和最后保底计时仍要继续推进；否则切网把数据关掉后，
                    // 看门狗会一直停在“跳过”，再也不会走到恢复分支。
                    if (maybeSelfHeal(p)) {
                        sleep(RECHECK_AFTER_TOGGLE);
                        Probe again = probeOnce();
                        record(again);
                        DevLog.event("wrecheck", "after skipped recovery: " + again.text);
                    }
                    continue;
                }
                if (p.ok) {
                    DevLog.event("wok", "mtalk reachable: " + p.port + " " + p.latencyMs + "ms");
                } else {
                    DevLog.event("wfail", "mtalk unreachable: " + p.error);
                }
                if (maybeSelfHeal(p)) {
                    sleep(RECHECK_AFTER_TOGGLE);
                    Probe again = probeOnce();
                    record(again);
                    DevLog.event("wrecheck", "after toggle: " + again.text);
                }
            } catch (Throwable t) {
                // 看门狗自己绝不能把 system_server 带崩
                DevLog.e("watchdog loop error", t);
                sleep(30_000L);
            }
        }
    }

    private static boolean shouldProbe() {
        int flags = SystemConfig.get().flags;
        if (!Conf.on(flags, Conf.F_WATCH)) {
            requested = false;
            requestedForce = false;
            cancelWake("看门狗关闭");
            return false;
        }

        long now = SystemClock.elapsedRealtime();
        if (requested) {
            boolean force = requestedForce;
            requested = false;
            requestedForce = false;
            if (lastProbeAt == 0) {
                return true;
            }
            if (!force && now - lastProbeAt < KICK_MIN_INTERVAL) {
                // 高频 config ping 不能每来一次就补一轮探测。
                return false;
            }
            if (!force && !lastOk && now - lastProbeAt < FAIL_INTERVAL) {
                // 失败后的补测仍按 3 分钟走；网络真正切换时 force 允许马上复测。
                return false;
            }
            if (!force && recoveryFused() && now - lastProbeAt < FUSE_INTERVAL) {
                // 熔断后已经进入被动等待；定时唤醒或配置 ping 不能绕过 30 分钟节流，
                // 否则缺失周期里会每 3 分钟白跑一轮探测。
                return false;
            }
            return true;
        }

        if (lastProbeAt == 0) {
            return true;
        }
        long interval;
        if (recoveryFused()) {
            // 切网已达上限，或 GMS 已重启到本周期上限：降频到 30 分钟，避免整夜空转。
            interval = FUSE_INTERVAL;
        } else if (lastOk) {
            FcmLink.State link = lastLink;
            boolean linkMissing = link != null && link.readable && link.gmsUid > 0
                    && link.gmsOwned == 0 && !fcmLivenessFresh(SystemClock.elapsedRealtime());
            interval = linkMissing ? LINK_MISSING_INTERVAL : OK_INTERVAL;
        } else {
            interval = FAIL_INTERVAL;
        }
        return now - lastProbeAt >= interval;
    }

    // ------------------------------------------------------------------ probe

    private static final class Probe {
        boolean ok;
        boolean skipped;
        boolean tcpOk;
        boolean tlsOk;
        boolean tlsBlocked;
        String skipReason = "";
        String host = HOST;
        int port;
        long latencyMs;
        long tlsLatencyMs;
        String error = "";
        String tlsError = "";
        String text = "";
        String defaultNet = "未知";
        boolean defaultValidated;
        String probeNet = "";
        boolean fallback;
    }

    /** 一次候选端点探测的汇总；不参与自动切网计数，只写状态和诊断。 */
    private static final class AltReport {
        boolean anyOk;
        boolean allSkipped;
        String text = "";
        String error = "";
    }

    /**
     * 探测 mtalk。只使用「有 INTERNET + VALIDATED」的网络；默认网络优先，失败后
     * 再试其它已验证网络。这样 Wi-Fi 已连但未验证、数据流量仍可用时，不会把探测
     * 误报成 FCM 故障。
     */
    private static Probe probeOnce() {
        return probeHost(HOST);
    }

    /** 探测 GCM 候选备用端点；GCM 实际选中哪个 Host 只有 GCM Diagnostics 知道。 */
    private static AltReport probeAltHosts() {
        AltReport report = new AltReport();
        StringBuilder text = new StringBuilder();
        StringBuilder errors = new StringBuilder();
        boolean anyOk = false;
        boolean allSkipped = true;
        for (String host : ALT_HOSTS) {
            Probe p = probeHost(host);
            if (text.length() > 0) {
                text.append(" · ");
            }
            text.append(shortHost(host)).append(' ');
            if (p.skipped) {
                text.append("跳过");
                appendError(errors, host, new IllegalStateException(p.skipReason));
            } else if (p.ok && p.tlsOk) {
                anyOk = true;
                allSkipped = false;
                text.append("TLS 可达 ").append(p.port).append(' ').append(p.latencyMs).append("ms");
            } else if (p.tcpOk) {
                anyOk = true;
                allSkipped = false;
                text.append("TCP 可达/TLS 不通 ").append(p.port);
                appendError(errors, host + "/TLS", new IllegalStateException(
                        p.tlsError == null || p.tlsError.length() == 0 ? "TLS failed" : p.tlsError));
            } else {
                allSkipped = false;
                text.append("不可达");
                appendError(errors, host, new IllegalStateException(
                        p.error == null || p.error.length() == 0 ? "unknown" : p.error));
            }
        }
        report.anyOk = anyOk;
        report.allSkipped = allSkipped;
        report.text = text.toString();
        report.error = errors.toString();
        return report;
    }

    private static Probe probeHost(String host) {
        synchronized (PROBE_LOCK) {
            Probe p = new Probe();
            p.host = host;
            Context c = ctx;
            if (c == null) {
                p.skipped = true;
                p.skipReason = "system context 未就绪";
                p.text = "网络未就绪（" + p.skipReason + "）";
                return p;
            }

            ConnectivityManager cm;
            Network defaultNet = null;
            NetworkCapabilities defaultCaps = null;
            try {
                cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            } catch (Throwable t) {
                cm = null;
            }
            if (cm == null) {
                p.skipped = true;
                p.skipReason = "拿不到 ConnectivityManager";
                p.text = "网络未就绪（" + p.skipReason + "）";
                return p;
            }

            try {
                defaultNet = cm.getActiveNetwork();
                if (defaultNet != null) {
                    defaultCaps = cm.getNetworkCapabilities(defaultNet);
                }
            } catch (Throwable ignored) {
            }
            p.defaultNet = defaultNet == null ? "无" : networkLabel(defaultCaps);
            p.defaultValidated = isValidated(defaultCaps);

            List<Network> candidates = new ArrayList<>();
            if (defaultNet != null && p.defaultValidated) {
                candidates.add(defaultNet);
            }
            try {
                Network[] all = cm.getAllNetworks();
                if (all != null) {
                    for (Network n : all) {
                        if (n == null || sameNetwork(n, defaultNet)) {
                            continue;
                        }
                        NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                        if (isValidated(caps)) {
                            candidates.add(n);
                        }
                    }
                }
            } catch (Throwable ignored) {
                // getAllNetworks 在部分 ROM 上可能被限制；至少有默认网络可试。
            }

            if (candidates.isEmpty()) {
                p.skipped = true;
                p.skipReason = defaultNet == null
                        ? "没有默认网络"
                        : ("默认网络 " + p.defaultNet + " 未验证，也没有其它已验证网络");
                p.text = "网络未就绪（" + p.skipReason + "）";
                return p;
            }

            StringBuilder errors = new StringBuilder();
            boolean tcpAny = false;
            int tcpPort = 0;
            long tcpLatency = 0;
            String tcpLabel = "";
            boolean tcpFallback = false;
            String lastTlsError = "";
            for (Network net : candidates) {
                String label;
                NetworkCapabilities caps = null;
                try {
                    caps = cm.getNetworkCapabilities(net);
                } catch (Throwable ignored) {
                }
                label = networkLabel(caps);

                InetAddress[] addrs;
                try {
                    // 用 getAllByName 而不是 getByName：Google DNS 常同时返回 IPv6/IPv4，
                    // 某些蜂窝网络只有其中一条能走，只试第一条会把可用探测误判成失败。
                    // Dns 带 4 秒硬超时，避免网络刚切换时解析卡住整个看门狗。
                    addrs = Dns.allByName(net, host);
                } catch (Throwable t) {
                    appendError(errors, label + "/DNS", t);
                    continue;
                }
                if (addrs == null || addrs.length == 0) {
                    appendError(errors, label + "/DNS", new IllegalStateException("empty address"));
                    continue;
                }

                int addrCount = Math.min(addrs.length, 3);
                for (int a = 0; a < addrCount; a++) {
                    InetAddress addr = addrs[a];
                    if (addr == null) {
                        continue;
                    }
                    for (int i = 0; i < PORTS.length; i++) {
                        Socket s = new Socket();
                        long t0 = 0;
                        try {
                            // 关键：把探测 socket 绑到这条网络，避免默认网络和 GMS 实际
                            // 使用的网络不一致时出现“长连接在、探测超时”。
                            net.bindSocket(s);
                            t0 = SystemClock.elapsedRealtime();
                            s.connect(new InetSocketAddress(addr, PORTS[i]), CONNECT_TIMEOUT_MS);
                            tcpAny = true;
                            p.tcpOk = true;
                            if (tcpPort == 0) {
                                tcpPort = PORTS[i];
                                tcpLatency = SystemClock.elapsedRealtime() - t0;
                                tcpLabel = label;
                                tcpFallback = !sameNetwork(net, defaultNet) || !p.defaultValidated;
                            }

                            // 裸 TCP 只能证明 SYN/ACK；GMS 的 MCS 还要过 TLS。
                            // TCP 通但 TLS 被 RST，是“探测可达、推送不来”的典型假阳性。
                            if (tlsHandshake(s, host, PORTS[i], p)) {
                                p.ok = true;
                                p.tlsOk = true;
                                p.tlsBlocked = false;
                                p.port = PORTS[i];
                                p.latencyMs = SystemClock.elapsedRealtime() - t0;
                                p.probeNet = label;
                                p.fallback = !sameNetwork(net, defaultNet) || !p.defaultValidated;
                                p.text = shortHost(host) + " TLS 可达 · " + label
                                        + (p.fallback ? "（回退）" : "")
                                        + " · " + p.port + " · " + p.latencyMs + "ms";
                                return p;
                            }
                            lastTlsError = p.tlsError;
                            appendError(errors, label + "/" + PORTS[i] + "/TLS",
                                    new IllegalStateException(p.tlsError == null
                                            || p.tlsError.length() == 0 ? "TLS failed" : p.tlsError));
                        } catch (Throwable t) {
                            appendError(errors, label + "/" + PORTS[i], t);
                        } finally {
                            try {
                                s.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }

            if (tcpAny) {
                // 保留“TCP 可达”这一事实，但明确标出 TLS 不通，别再把裸 TCP 当 FCM 健康。
                p.ok = true;
                p.tcpOk = true;
                p.tlsOk = false;
                p.tlsBlocked = true;
                p.port = tcpPort;
                p.latencyMs = tcpLatency;
                p.probeNet = tcpLabel;
                p.fallback = tcpFallback;
                p.tlsError = lastTlsError;
                p.error = lastTlsError;
                p.text = shortHost(host) + " TCP 可达/TLS 不通 · " + tcpLabel
                        + (tcpFallback ? "（回退）" : "")
                        + " · " + tcpPort + " · " + tcpLatency + "ms";
                return p;
            }

            p.error = errors.length() == 0 ? "没有可用的已验证网络" : errors.toString();
            p.text = shortHost(host) + " 不可达（" + p.error + "）";
            return p;
        }
    }

    /**
     * 用同一张已绑定的 TCP socket 做 TLS 握手。只验证连接能完成 TLS，
     * 不发送 MCS 协议；GCM 的 5228/443 都是 TLS，握手被 RST 就说明这条路不可用。
     *
     * <p>不设 endpointIdentification：alt2-mtalk.google.com 这类备用域名的证书名
     * 不一定与主域名一致；这里要做的是发现中间盒重置，而不是做 HTTPS 站点校验。
     */
    private static boolean tlsHandshake(Socket raw, String host, int port, Probe p) {
        SSLSocket ssl = null;
        try {
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            ssl = (SSLSocket) factory.createSocket(raw, host, port, true);
            SSLParameters params = ssl.getSSLParameters();
            try {
                params.setServerNames(Collections.singletonList(new SNIHostName(host)));
            } catch (Throwable ignored) {
                // 个别 ROM 的 SSLParameters 不认 SNIHostName；仍然尝试握手。
            }
            ssl.setSSLParameters(params);
            ssl.setSoTimeout(CONNECT_TIMEOUT_MS);
            long t0 = SystemClock.elapsedRealtime();
            ssl.startHandshake();
            p.tlsOk = true;
            p.tlsLatencyMs = SystemClock.elapsedRealtime() - t0;
            p.tlsError = "";
            return true;
        } catch (Throwable t) {
            p.tlsOk = false;
            p.tlsError = shortError(t);
            return false;
        } finally {
            if (ssl != null) {
                try {
                    ssl.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean isValidated(NetworkCapabilities caps) {
        return caps != null
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private static boolean sameNetwork(Network a, Network b) {
        return a != null && b != null && a.equals(b);
    }

    private static String shortHost(String host) {
        if (HOST.equals(host)) {
            return "mtalk";
        }
        if (host != null && host.endsWith("-mtalk.google.com")) {
            return host.substring(0, host.length() - "-mtalk.google.com".length());
        }
        return host == null ? "未知" : host;
    }

    private static String powerStateText() {
        Context c = ctx;
        if (c == null) {
            return "";
        }
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm == null) {
                return "";
            }
            String text = "屏幕 " + (pm.isInteractive() ? "亮" : "灭")
                    + " · 省电模式 " + (pm.isPowerSaveMode() ? "开" : "关")
                    + " · Doze " + (pm.isDeviceIdleMode() ? "开" : "关")
                    + " · " + PowerProbe.chargingText();
            if (!text.equals(lastPowerText)) {
                lastPowerText = text;
                DevLog.event("power", text);
            }
            return text;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String networkLabel(NetworkCapabilities caps) {
        if (caps == null) {
            return "未知";
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            return "VPN";
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            return "Wi-Fi";
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            return "数据";
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            return "有线";
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) {
            return "蓝牙";
        }
        return "其它";
    }

    private static void appendError(StringBuilder sb, String where, Throwable t) {
        if (sb.length() > 0) {
            sb.append("；");
        }
        sb.append(where).append(" ").append(shortError(t));
    }

    private static String shortError(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        String msg = t.getMessage();
        if (msg != null) {
            msg = msg.replace('\n', ' ');
            if (msg.length() > 80) {
                msg = msg.substring(0, 80) + "…";
            }
        }
        String name = t.getClass().getSimpleName();
        return msg == null || msg.length() == 0 ? name : name + ": " + msg;
    }

    private static void record(Probe p) {
        record(p, false);
    }

    private static void record(Probe p, boolean manual) {
        long now = SystemClock.elapsedRealtime();
        powerStateText();
        lastProbeAt = now;        lastProbeManual = manual;
        lastOk = p.ok && !p.skipped;
        lastSkipped = p.skipped;
        lastPort = p.port;
        lastLatencyMs = p.latencyMs;
        lastError = p.skipped ? "" : p.error;
        lastSkipReason = p.skipped ? p.skipReason : "";
        lastDefaultNet = p.defaultNet == null || p.defaultNet.length() == 0
                ? "未知" : p.defaultNet;
        lastDefaultValidated = p.defaultValidated;
        lastProbeNet = p.probeNet;
        lastProbeFallback = p.fallback;
        lastTcpOk = p.tcpOk;
        lastTlsOk = p.tlsOk;
        lastTlsBlocked = p.tcpOk && !p.tlsOk && !p.skipped;
        lastTlsLatencyMs = p.tlsLatencyMs;
        lastTlsError = p.tlsError == null ? "" : p.tlsError;
        lastTlsPort = p.port;
        if (lastTlsBlocked) {
            TLS_BLOCKS.incrementAndGet();
            DevLog.w("TLS 探测：TCP 可达但 TLS 不通（" + p.port + "）：" + lastTlsError);
        }

        try {
            FcmLink.State link = FcmLink.scan();
            lastLink = link;
            linkAt = now;
            updateLinkPresence(link, now);
        } catch (Throwable ignored) {
        }

        if (p.skipped) {
            if (manual) {
                MANUAL_SKIPS.incrementAndGet();
                DevLog.i("手动探测跳过: " + p.skipReason);
            } else {
                SKIPS.incrementAndGet();
                DevLog.event("wskipnet", "probe skipped: " + p.skipReason);
            }
            return;
        }

        if (manual) {
            MANUAL_PROBES.incrementAndGet();
            if (p.ok) {
                MANUAL_OKS.incrementAndGet();
                lastOkAt = now;
                DevLog.i("手动探测成功: " + p.text);
            } else {
                MANUAL_FAILS.incrementAndGet();
                DevLog.w("手动探测失败: " + p.error);
            }
            return;
        }

        PROBES.incrementAndGet();
        if (p.ok) {
            OKS.incrementAndGet();
            STREAK.set(0);
            lastOkAt = now;
            if (fuse) {
                fuse = false;
                TOGGLES.set(0);
                DevLog.i("mtalk recovered, watchdog counters reset");
            }
        } else {
            FAILS.incrementAndGet();
            STREAK.incrementAndGet();
            noteHistoryError(p.error);
            if (STREAK.get() > 1) {
                DevLog.w("mtalk unreachable x" + STREAK.get() + ": " + p.error);
            }
        }
    }

    /** 记录 GCM 候选端点探测，仅用于状态/诊断，不参与自动切网计数。 */
    private static void recordAlt(AltReport r) {
        long now = SystemClock.elapsedRealtime();
        lastAltProbeAt = now;
        lastAltOk = r.anyOk;
        lastAltSkipped = r.allSkipped;
        lastAltText = r.text;
        lastAltError = r.error;
        if (r.allSkipped) {
            DevLog.event("gcm", "GCM 候选端点跳过: " + r.text);
        } else if (r.anyOk) {
            DevLog.event("gcm", "GCM 候选端点: " + r.text);
        } else {
            DevLog.w("GCM 候选端点全部不可达: " + r.error);
        }
    }

    /**
     * 记录「GMS 长连接是否存在」的连续状态。只有读表成功且 GMS uid 已知时才判定缺失，
     * 避免把 /proc 读不到或 uid 未知误当成断线，更不能据此自动切网。
     */
    private static void updateLinkPresence(FcmLink.State link, long now) {
        if (link == null) {
            return;
        }
        if (!link.readable) {
            // /proc 读不到不是“断线”；不要基于未知状态继续定时唤醒，避免无意义耗电。
            cancelWake("读不到长连接状态");
            return;
        }
        if (link.gmsUid <= 0) {
            cancelWake("GMS uid 未知");
            return;
        }
        if (link.gmsOwned > 0) {
            if (!linkWasPresent) {
                linkWasPresent = true;
                MessageHistory.addConnect(lastPort > 0 ? lastPort : 5228);
            }
            if (linkMissingSince != 0) {
                long missingMs = now - linkMissingSince;
                DevLog.i("GMS 长连接恢复：缺失 " + minutes(missingMs) + " 分钟，期间保活 "
                        + linkNudges + " 次、切网 " + linkToggles + " 次、强制重启 "
                        + forceRestarts + " 次");
            }
            linkMissingSince = 0;
            lastNudgeAt = 0;
            linkNudges = 0;
            lastLinkToggleAt = 0;
            linkToggles = 0;
            linkFuse = false;
            lastLinkToggle = "";
            forceRestarts = 0;
            link443Warned = false;
            cancelWake("长连接已恢复");
            return;
        }
        // FCM 广播已经到达，说明投递路径活着；窗口内不要因为这一轮 /proc 没看到
        // ESTABLISHED 就重新开始缺失计时/切网。15 分钟后再按 socket 判定。
        if (fcmLivenessFresh(now)) {
            linkWasPresent = false;
            if (linkMissingSince != 0) {
                long missingMs = now - linkMissingSince;
                DevLog.i("FCM 广播仍新鲜，暂不清算长连接缺失（"
                        + minutes(missingMs) + " 分钟）");
                linkMissingSince = 0;
                lastNudgeAt = 0;
                linkNudges = 0;
                linkToggles = 0;
                linkFuse = false;
                lastLinkToggle = "";
                forceRestarts = 0;
                link443Warned = false;
                cancelWake("FCM 广播新鲜，暂不判缺失");
            }
            return;
        }
        // readable + uid 已知 + GMS 持有 0 条，才是“长连接确实缺失”。
        if (linkMissingSince == 0) {
            linkMissingSince = now;
            if (linkWasPresent) {
                linkWasPresent = false;
                noteHistoryError("GMS 长连接丢失：" + link.text());
            }
            DevLog.w("GMS 长连接丢失：" + link.text() + "（开始保活/切网计时）");
        }
        scheduleWake(now);
    }

    /** 广播记录页的「错误」事件；相同错误 5 分钟内只记一条，避免刷屏。 */
    private static void noteHistoryError(String detail) {
        if (detail == null || detail.length() == 0) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        if (detail.equals(lastHistoryError) && nowMs - lastHistoryErrorAt < 5 * 60 * 1000L) {
            return;
        }
        lastHistoryError = detail;
        lastHistoryErrorAt = nowMs;
        MessageHistory.addError(detail);
    }

    // ------------------------------------------------------------ network change

    private static void registerNetwork(Context c) {
        if (netRegistered) {
            return;
        }
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            HandlerThread ht = new HandlerThread("honor-fcmfix-net");
            ht.start();
            cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    if (!netCallbackSeen) {
                        // 注册后系统会先回一次“当前默认网络”。如果把它当切换，
                        // 会把 linkMissingSince 清零，让刚启动时的缺失恢复计时被推迟。
                        netCallbackSeen = true;
                        DevLog.i("network callback initial: 已连接");
                        return;
                    }
                    noteNetworkChange("网络已连接");
                }

                @Override
                public void onLost(Network network) {
                    if (!netCallbackSeen) {
                        netCallbackSeen = true;
                    }
                    noteNetworkChange("网络已断开");
                }

                @Override
                public void onCapabilitiesChanged(Network network,
                                                  android.net.NetworkCapabilities caps) {
                    // VPN 断开重连不一定有 onAvailable；validated 变化是最可靠的信号。
                    // 但这条回调很频繁（带宽/代理属性都会触发），5 分钟才允许开一次窗口。
                    if (caps == null || !caps.hasCapability(
                            android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        return;
                    }
                    long now = SystemClock.elapsedRealtime();
                    if (lastThawAt != 0 && now - lastThawAt < 5 * 60 * 1000L) {
                        return;
                    }
                    thawWindow("网络已验证");
                }
            }, new Handler(ht.getLooper()));
            netRegistered = true;
            DevLog.i("network callback registered");
        } catch (Throwable t) {
            DevLog.w("network callback 注册失败（不影响探测）: " + t);
        }
    }

    /**
     * 网络切换事件：计数 + 在探测开启时立刻安排一次复测。
     * 切换过程会连着触发若干回调，20 秒内的当同一次事件。
     */
    private static void noteNetworkChange(String what) {
        long now = SystemClock.elapsedRealtime();
        boolean fresh = now - lastNetEventAt > NET_EVENT_WINDOW;
        lastNetEvent = what + "（" + fmtWall(System.currentTimeMillis()) + "）";
        lastNetEventAt = now;
        if (fresh) {
            NET_EVENTS.incrementAndGet();
            DevLog.i("network change: " + what);
            // 网络变化的前后两分钟，GMS 必须在跑：冻结状态下会错过 onAvailable，
            // 之后拿着失效的 handle 一直 err=3，直到重启手机。
            thawWindow(what);
            if (what.contains("已连接")) {
                if (deepSwitchInProgress) {
                    // 深切网自己触发的“已连接”不能把缺失计时清零，更不能释放
                    // 深切网专用的 wakelock；等深切网 finally 里再重新安排唤醒。
                    DevLog.i("network change: 深切网进行中，保留长连接缺失计时和唤醒");
                } else {
                    // 新网络刚起来，GMS 需要时间重连；重新开始计算长连接缺失宽限期。
                    linkMissingSince = 0;
                    lastNudgeAt = 0;
                    cancelWake("网络已连接，重新计算缺失窗口");
                }
            }
            if (Conf.on(SystemConfig.get().flags, Conf.F_WATCH)) {
                kickSoon(15_000L);
            }
        } else {
            DevLog.event("net", "network change: " + what);
        }
    }

    // -------------------------------------------------------------- thaw window

    /**
     * 灭屏是断链的主场景（用户实测：绝大多数断链都发生在关屏睡觉期间）。
     *
     * <p>实测时序就是这样：`03:22:32 屏幕 灭` 当秒就记到「GMS 长连接丢失」，
     * 此后整夜 180 分钟没回来 —— 灭屏时荣耀会收紧后台网络/冻结策略，
     * GMS 如果在这时候被冻住，就会错过网络重配的回调，一直拿着失效 handle。
     *
     * <p>所以灭屏这一刻：① 开 120 秒解冻窗口，把重建连接的机会给它；
     * ② 之后 5 分钟每 30 秒采一次样，记录连接数、端口分布和 GMS 是否处于 T（被冻）状态，
     * 用来确认「断在灭屏后第几秒、当时冻没冻」。
     */
    private static void registerScreen(Context c) {
        if (screenRegistered) {
            return;
        }
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(android.content.Intent.ACTION_SCREEN_OFF);
            f.addAction(android.content.Intent.ACTION_SCREEN_ON);
            c.registerReceiver(new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context context, android.content.Intent intent) {
                    String action = intent == null ? null : intent.getAction();
                    if (android.content.Intent.ACTION_SCREEN_OFF.equals(action)) {
                        DevLog.i("灭屏：开解冻窗口，并采集 5 分钟连接状态");
                        thawWindow("屏幕熄灭");
                        screenOffTrace();
                    } else if (android.content.Intent.ACTION_SCREEN_ON.equals(action)) {
                        DevLog.event("screen", "亮屏");
                        thawWindow("屏幕点亮");
                    }
                }
            }, f);
            screenRegistered = true;
            DevLog.i("screen receiver registered");
        } catch (Throwable t) {
            DevLog.w("screen receiver 注册失败: " + t);
        }
    }

    /** 灭屏后 5 分钟、每 30 秒一条：连接数 / GMS 其他连接端口 / GMS 是否被冻。 */
    private static void screenOffTrace() {
        if (screenTraceRunning) {
            return;
        }
        screenTraceRunning = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    for (int i = 1; i <= 10; i++) {
                        sleep(30_000L);
                        FcmLink.State s = null;
                        try {
                            s = FcmLink.scan();
                        } catch (Throwable ignored) {
                            // 读不到就算了
                        }
                        StringBuilder sb = new StringBuilder();
                        sb.append("灭屏采样 #").append(i).append("：连接 ")
                                .append(s == null ? "?" : String.valueOf(s.established));
                        if (s != null && s.gmsAll > 0) {
                            sb.append("（GMS 其他 ").append(s.gmsAll)
                                    .append("：").append(s.portsText()).append("）");
                        }
                        sb.append(" · GMS ").append(PgHooks.gmsRunState());
                        DevLog.i(sb.toString());
                    }
                } finally {
                    screenTraceRunning = false;
                }
            }
        }, "honor-fcmfix-screen-trace");
        t.setDaemon(true);
        t.start();
    }


    /**
     * 网络变化窗口内保持 GMS 解冻。
     *
     * <p>数据依据（2026-12-01 凌晨）：04:02:36 模块深切网、04:02:43 PG 恰好把 GMS 放进冻结
     * 批次、04:02:48 网络恢复 validated。GMS 在冻结状态下没收到 onAvailable，之后一直拿着
     * 失效的 network handle，重连一律 9ms 失败（GCM Diagnostics 里 net=0、err=3），
     * 切网两次、kill 两次都没救回来，直到重启手机才出现
     * `gtalk_heartbeat_reset: [66196,64.233.189.188:5228]`。
     *
     * <p>所以：任何默认网络变化后的 120 秒内，每 3 秒把 GMS 解冻一次。只解冻，不拦截，
     * 不改荣耀的冻结状态机。
     */
    public static void thawWindow(String why) {
        long now = SystemClock.elapsedRealtime();
        if (thawRunning && now < thawUntil) {
            return;
        }
        thawRunning = true;
        thawUntil = now + THAW_WINDOW_MS;
        lastThawAt = now;
        DevLog.i("解冻窗口开始（" + why + "）：保持 GMS 解冻 "
                + (THAW_WINDOW_MS / 1000) + " 秒");
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                int hits = 0;
                int rounds = 0;
                try {
                    while (SystemClock.elapsedRealtime() < thawUntil) {
                        rounds++;
                        int n = PgHooks.unfreezeGmsProcesses();
                        if (n > 0) {
                            hits++;
                        }
                        sleep(THAW_STEP_MS);
                    }
                } catch (Throwable ignored) {
                    // 解冻失败不影响主流程
                } finally {
                    thawRunning = false;
                }
                DevLog.event("thaw", "解冻窗口结束：检查 " + rounds + " 轮，实际解冻 " + hits + " 次");
            }
        }, "honor-fcmfix-thaw");
        t.setDaemon(true);
        t.start();
    }

    // -------------------------------------------------------------- self-heal

    /**
     * 当前这轮探测刚读到的 GMS 长连接是否仍在。
     *
     * <p>仅认 15 秒内的扫描结果，避免读表失败时拿上一次的旧状态错误地阻止切网。
     */
    private static boolean hasRecentGmsLink() {
        FcmLink.State link = lastLink;
        return link != null && link.readable && link.gmsOwned > 0
                && SystemClock.elapsedRealtime() - linkAt < 15_000L;
    }

    /**
     * 连续失败到阈值、用户打开了「失败自动切网」、且没熔断时，切一次当前网络。
     *
     * <p>探测成功但 GMS 长连接缺失，是另一条恢复路径：先轻量保活，持续缺失才切网。
     *
     * @return true 表示这次真的切了（调用方会稍后复查）
     */
    private static boolean maybeSelfHeal(Probe p) {
        int flags = SystemConfig.get().flags;
        if (!Conf.on(flags, Conf.F_WATCH_FIX)) {
            return false;
        }
        // 长连接缺失是独立于探测成功/失败的一条恢复路径：
        // - 探测成功但 GMS 没长连接：解冻 + PG 保活 → 切网 → 最后重启 GMS；
        // - 探测被跳过（网络未验证/刚切网没默认网络）：探测不计数，但上面的
        //   长连接恢复计时仍要推进，不能在“跳过”分支直接 continue。
        if (maybeRecoverMissingLink()) {
            return true;
        }
        if (p.ok || p.skipped) {
            return false;
        }
        if (hasRecentGmsLink()) {
            // 临时探测失败不等于 FCM 断线：GMS 长连接还在时切网只会打断正常链路。
            DevLog.event("wskip", "探测失败，但检测到 GMS 长连接，跳过自动切网");
            return false;
        }
        if (fuse) {
            return false;
        }
        if (STREAK.get() < FAIL_TRIGGER) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastToggleAt != 0 && now - lastToggleAt < TOGGLE_COOLDOWN) {
            return false;
        }
        if (TOGGLES.get() >= MAX_TOGGLES) {
            fuse = true;
            DevLog.w("watchdog fuse blown: " + MAX_TOGGLES + " toggles without recovery");
            return false;
        }
        String what = toggleActiveNetwork();
        if (what == null) {
            DevLog.w("自动切网跳过：没有可切的 Wi-Fi / 移动数据，或系统不允许");
            return false;
        }
        TOGGLES.incrementAndGet();
        lastToggleAt = now;
        lastToggle = what + "（" + fmtWall(System.currentTimeMillis()) + "）";
        DevLog.i("自动切网 #" + TOGGLES.get() + "：" + what + "（连续失败 " + STREAK.get() + " 次）");
        return true;
    }

    /**
     * 网络正常、但 GMS 长连接持续缺失时的保守恢复：
     * 先等一段时间 → 轻量保活 → 仍没有才切一次网络。
     */
    /**
     * 断链快照：链路缺失时每 10 分钟记一条「时间 / 网络 / 是否已验证 / Doze / 连接数」。
     *
     * <p>为什么要它：GCM Diagnostics 只在失败瞬间才看得到 `net=0` 之类的内部状态，
     * 白天导出诊断时链路早就恢复了，什么都证明不了。留 6 条快照，第二天早上导出就能
     * 回看凌晨那几小时网络到底是什么样。
     */
    private static boolean isScreenOn() {
        Context c = ctx;
        if (c == null) {
            return true;
        }
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable t) {
            return true;
        }
    }

    /** GMS 进程被别人换掉时要留痕：这是夜里断链前最常见的可疑事件。 */
    private static void checkGmsProcessChange() {
        String sig;
        try {
            sig = PgHooks.gmsPidSignature();
        } catch (Throwable t) {
            return;
        }
        if (sig.length() == 0) {
            return;
        }
        String last = lastGmsPidSig;
        if (last.length() == 0) {
            lastGmsPidSig = sig;
            return;
        }
        if (!sig.equals(last)) {
            lastGmsPidSig = sig;
            DevLog.event("gmspid", "GMS 进程变化：" + last + " → " + sig);
        }
    }

    private static void recordLinkSnapshot(long missingMs) {
        long now = SystemClock.elapsedRealtime();
        if (lastSnapAt != 0 && now - lastSnapAt < SNAP_INTERVAL) {
            return;
        }
        lastSnapAt = now;
        String time = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                .format(new java.util.Date());
        String idle = "?";
        try {
            Context c = Ctx.get();
            android.os.PowerManager pm = c == null ? null
                    : (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
            idle = pm != null && pm.isDeviceIdleMode() ? "Doze" : "非Doze";
        } catch (Throwable ignored) {
        }
        FcmLink.State link = lastLink;
        StringBuilder s = new StringBuilder();
        s.append(time).append(" 缺失").append(minutes(missingMs))
                .append(" · 网络 ").append(lastDefaultNet.length() == 0 ? "未知" : lastDefaultNet)
                .append(lastDefaultValidated ? "/已验证" : "/未验证")
                .append(" · ").append(idle)
                .append(" · ").append(PowerProbe.chargingText())
                .append(" · 连接 ").append(link == null ? "?" : String.valueOf(link.established));
        if (link != null && link.gmsAll > 0) {
            s.append("（GMS 其他 ").append(link.gmsAll).append("：").append(link.portsText()).append("）");
        }
        synchronized (SNAPS) {
            SNAPS.add(s.toString());
            if (SNAPS.size() > SNAP_MAX) {
                SNAPS.remove(0);
            }
        }
    }

    private static String snapshotText() {        synchronized (SNAPS) {
            if (SNAPS.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("  断链快照（最近 ").append(SNAPS.size()).append(" 条）：");
            for (String s : SNAPS) {
                sb.append('\n').append("    ").append(s);
            }
            sb.append('\n');
            return sb.toString();
        }
    }

    private static boolean maybeRecoverMissingLink() {
        int flags = SystemConfig.get().flags;
        if (!Conf.on(flags, Conf.F_WATCH_FIX)) {
            return false;
        }
        FcmLink.State link = lastLink;
        if (link == null || !link.readable || link.gmsUid <= 0 || link.gmsOwned > 0) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        if (linkMissingSince == 0) {
            linkMissingSince = now;
            return false;
        }
        long missingMs = now - linkMissingSince;
        if (missingMs < LINK_NUDGE_AFTER) {
            return false;
        }
        recordLinkSnapshot(missingMs);

        // GMS 手里有 443 连接、但远端 IP 没命中 mtalk 地址表 —— 很可能是地址表为空
        // （VPN 下 DNS 解析失败）导致「明明连着却被当成没连」。这时候切网甚至杀 GMS，
        // 只会毁掉一个可能正在恢复的连接，所以只保活、不升级。
        boolean onlyUnverified443 = link.gmsOwned == 0 && link.gms443 > 0;
        if (onlyUnverified443 && !link443Warned) {
            link443Warned = true;
            DevLog.w("长连接缺失，但 GMS 有 " + link.gms443
                    + " 条 443 连接未验证为 mtalk（地址表可能为空）：暂不切网 / 不重启 GMS");
        }

        boolean fused = recoveryFused();
        // 熔断后不再每 3 分钟探 alt、每 2 分钟 nudge；降为 30 分钟一轮，
        // 避免断链整夜把设备反复叫醒。FCM 广播或长连接恢复会清掉熔断。
        long altInterval = fused ? FUSE_INTERVAL : ALT_PROBE_INTERVAL;
        if (lastAltProbeAt == 0 || now - lastAltProbeAt >= altInterval) {
            AltReport alt = probeAltHosts();
            recordAlt(alt);
        }

        long nudgeInterval = fused ? FUSE_INTERVAL : LINK_NUDGE_COOLDOWN;
        if (lastNudgeAt == 0 || now - lastNudgeAt >= nudgeInterval) {
            boolean keepAlive = Conf.on(flags, Conf.F_KEEPALIVE);
            boolean nudged = false;
            int unfrozen = 0;
            if (keepAlive) {
                // nudge 内部先解冻再调 PG；PG 失败也至少会尝试把进程拉出冻结状态。
                nudged = PgHooks.nudgeGmsKeepAlive();
            } else {
                unfrozen = PgHooks.unfreezeGmsProcesses();
            }
            lastNudgeAt = now;
            linkNudges++;
            String action;
            if (!keepAlive) {
                action = unfrozen > 0 ? ("已解冻 " + unfrozen + " 个 GMS 进程") : "解冻未触发";
            } else {
                action = nudged ? "已触发" : "未触发";
            }
            DevLog.i("GMS 长连接缺失 " + minutes(missingMs) + " 分钟，轻量保活第 "
                    + linkNudges + " 次：" + action);
        }
        if (onlyUnverified443) {
            return false;
        }
        if (missingMs < LINK_SWITCH_AFTER) {
            return false;
        }
        if (forceRestarts >= MAX_FORCE_RESTARTS) {
            if (!linkFuse) {
                linkFuse = true;
                DevLog.w("长连接缺失：GMS 重启已达 " + MAX_FORCE_RESTARTS
                        + " 次上限，暂停自动切网，降为 30 分钟复查");
            }
            return false;
        }
        if (linkToggles >= LINK_MAX_TOGGLES) {
            if (!linkFuse) {
                linkFuse = true;
                DevLog.w("长连接缺失：已切网 " + linkToggles + " 次仍无长连接，暂停自动切网");
            }
            return maybeForceRestartGms(now, missingMs);
        }
        if (linkFuse) {
            return maybeForceRestartGms(now, missingMs);
        }
        if (lastLinkToggleAt != 0 && now - lastLinkToggleAt < LINK_TOGGLE_COOLDOWN) {
            // 没有可切网络时，lastLinkToggleAt 已经记录，达到保底时间后由
            // maybeForceRestartGms 接手；这里不重复尝试切换。
            if (linkToggles == 0 && now - linkMissingSince >= LINK_FORCE_RESTART_AFTER) {
                return maybeForceRestartGms(now, missingMs);
            }
            return false;
        }

        lastLinkToggleAt = now;
        String what = toggleActiveNetwork();
        if (what == null) {
            DevLog.w("长连接缺失：没有可切的 Wi-Fi / 移动数据，或系统不允许");
            return false;
        }
        linkToggles++;
        lastLinkToggle = what + "（" + fmtWall(System.currentTimeMillis()) + "）";
        DevLog.i("长连接缺失自动切网 #" + linkToggles + "：" + what
                + "（缺失 " + minutes(missingMs) + " 分钟）");
        return true;
    }

    /**
     * 最后保底：切网上限之后仍无长连接，尝试重启一次 GMS。
     *
     * <p>只在 F_WATCH_FIX 打开、缺失达到 {@link #LINK_FORCE_RESTART_AFTER}、
     * 且没有在线长连接时执行；一次缺失周期最多两次，两次之间至少 1 小时。
     */
    private static boolean maybeForceRestartGms(long now, long missingMs) {
        int flags = SystemConfig.get().flags;
        if (!Conf.on(flags, Conf.F_WATCH_FIX)) {
            return false;
        }
        if (missingMs < LINK_FORCE_RESTART_AFTER) {
            return false;
        }
        FcmLink.State link = lastLink;
        if (link == null || !link.readable || link.gmsUid <= 0 || link.gmsOwned > 0) {
            return false;
        }
        if (forceRestarts >= MAX_FORCE_RESTARTS) {
            return false;
        }
        if (lastForceRestartAt != 0
                && now - lastForceRestartAt < LINK_FORCE_RESTART_COOLDOWN) {
            return false;
        }
        // 熄屏/Doze 里不杀 GMS。
        // 2026-12-02、12-04 两夜各杀了 2 次，一次都没把连接救回来；反而在 12-04
        // 01:32 重启过 GMS、01:48 链接就死了。新拉起的进程在 Doze 下 init 都跑不完，
        // 杀掉更像是把「还活着的 MCS 会话」换成「一个起不来的」。留到亮屏再评估。
        if (!isScreenOn()) {
            if (!screenOffKillSkipped) {
                screenOffKillSkipped = true;
                DevLog.w("熄屏期间跳过 GMS 重启（留到亮屏后再评估）");
            }
            return false;
        }
        screenOffKillSkipped = false;
        boolean killed = PgHooks.forceRestartGms();
        if (killed) {
            lastForceRestartAt = now;
            forceRestarts++;
            Status.countGmsRestart();
            // 新拉起的 GMS 在 Doze 里会立刻被冻住、init 都跑不完，更别提取网络。
            // 杀完必须给一段解冻窗口，否则这次重启只是白杀一个进程。
            thawWindow("强制重启 GMS 后");
            DevLog.w("GMS 长连接缺失 " + minutes(missingMs)
                    + " 分钟：执行最后保底重启 GMS（已切网 " + linkToggles + " 次）");
            startForceWakeLadder(now);
            if (forceRestarts >= MAX_FORCE_RESTARTS) {
                linkFuse = true;
                DevLog.w("GMS 重启已达 " + MAX_FORCE_RESTARTS
                        + " 次上限，本周期后续降为 30 分钟复查");
            }
        } else {
            // 没找到/没杀掉进程不算一次重启，不能把这个计数当成“已重启”；
            // 仍沿用 6 小时冷却，避免每 3 分钟反复尝试并刷日志。
            lastForceRestartAt = now;
            DevLog.w("GMS 长连接缺失 " + minutes(missingMs)
                    + " 分钟：最后保底重启未执行（没找到可杀进程）");
        }
        return true;
    }

    /**
     * 切当前网络。优先 system_server 直接做；没权限就广播给模块 App 用 root 执行 svc。
     *
     * @return 做了什么；null 表示当前网络类型不支持
     */
    private static String toggleActiveNetwork() {
        Context c = ctx;
        if (c == null) {
            return null;
        }
        ConnectivityManager cm;
        NetworkCapabilities caps;
        try {
            cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm == null ? null : cm.getActiveNetwork();
            caps = n == null ? null : cm.getNetworkCapabilities(n);
        } catch (Throwable t) {
            DevLog.w("读当前网络失败: " + t);
            return null;
        }
        if (caps == null) {
            return null;
        }

        // 深切网是同步的 Thread.sleep 流程：必须自己持有独立 wakelock。
        // 不能依赖 onWakeAlarm 的 120 秒短锁——深切网可能由普通看门狗轮次触发，
        // 也可能在“网络已连接”回调里被 cancelWake 提前释放。
        boolean previous = deepSwitchInProgress;
        deepSwitchInProgress = true;
        acquireDeepWakeLock();
        try {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                String what = deepWifiCycle(c, cm);
                if (what != null) {
                    return what;
                }
                if (requestAppSwitch("wifi")) {
                    return "Wi-Fi（已广播给 App，用 root 深切）";
                }
                return null;
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                String what = deepDataCycle(c, cm);
                if (what != null) {
                    return what;
                }
                if (requestAppSwitch("data")) {
                    return "移动数据（已广播给 App，用 root 深切）";
                }
                return null;
            }
            return null;
        } finally {
            deepSwitchInProgress = previous;
            releaseDeepWakeLock();
            // 深切网完成后，如果长连接仍缺失，重新接上定时唤醒。
            // 深切网期间网络回调不能提前 cancelWake，所以这里补排一次。
            if (linkMissingSince != 0) {
                scheduleWake(SystemClock.elapsedRealtime());
            }
        }
    }

    /**
     * 移动数据「深切网」：关闭 → 等默认网络真的消失 → 保持 10 秒 → 恢复 → 等 validated。
     *
     * <p>1.0.25 的自动切网是关 3 秒再开；日志里实际只断了约 5～6 秒，GMS 可能还没
     * 处理完 onLost 就已经回到原网络。这里把完整生命周期跑完，并在有已验证 Wi-Fi 时
     * 让 Wi-Fi 短暂接管，模拟手动切网的 transport 变化。
     */
    private static String deepDataCycle(Context c, ConnectivityManager cm) {
        TelephonyManager tm;
        try {
            tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
        } catch (Throwable t) {
            DevLog.w("深切网：拿不到 TelephonyManager: " + t);
            return null;
        }
        if (tm == null) {
            return null;
        }

        boolean wasEnabled = dataEnabled(tm);
        if (!wasEnabled) {
            try {
                setMobileData(tm, true);
                if (waitForValidatedTransport(cm, NetworkCapabilities.TRANSPORT_CELLULAR,
                        NET_UP_CONFIRM_TIMEOUT)) {
                    return "移动数据（原本已关闭，已重新打开并验证）";
                }
            } catch (Throwable t) {
                DevLog.w("深切网：原本关闭的移动数据重新打开失败: " + t);
            }
            return null;
        }

        boolean altWifi = hasValidatedTransport(cm, NetworkCapabilities.TRANSPORT_WIFI);
        String desc = altWifi
                ? "移动数据（深切：数据→Wi-Fi→数据，断开≥10秒）"
                : "移动数据（深切：断开确认→保持10秒→恢复验证）";
        DevLog.i("深切网开始：" + desc);
        // 断网前先确保 GMS 是醒着的，否则它会在断网/恢复的瞬间被冻住、错过 onAvailable
        thawWindow("模块深切网");
        boolean down = false;
        boolean restored = false;
        try {
            setMobileData(tm, false);
            down = waitForTransportLoss(cm, NetworkCapabilities.TRANSPORT_CELLULAR,
                    NET_DOWN_CONFIRM_TIMEOUT);
            if (down) {
                DevLog.i("深切网：移动数据已断开"
                        + (altWifi ? "，Wi-Fi 已接管" : "，当前没有默认网络")
                        + "，保持 " + seconds(NET_OFF_HOLD) + " 秒");
            } else {
                DevLog.w("深切网：关闭移动数据后 " + seconds(NET_DOWN_CONFIRM_TIMEOUT)
                        + " 秒内未确认默认网络断开，仍保持断网设置");
            }
            sleep(NET_OFF_HOLD);
        } catch (Throwable t) {
            DevLog.w("深切网：关闭移动数据异常: " + t);
        } finally {
            restored = restoreMobileData(tm);
        }

        if (!down) {
            DevLog.w("深切网未完成：未能确认移动数据真的断开");
            return null;
        }
        if (!restored) {
            DevLog.e("深切网：移动数据恢复失败，请手动打开", null);
            return null;
        }
        if (!waitForValidatedTransport(cm, NetworkCapabilities.TRANSPORT_CELLULAR,
                NET_UP_CONFIRM_TIMEOUT)) {
            DevLog.w("深切网：移动数据已打开，但 " + seconds(NET_UP_CONFIRM_TIMEOUT)
                    + " 秒内没有 validated；先交给看门狗复查");
            sleep(NET_POST_UP_SETTLE);
            return desc + "（恢复待验证）";
        }
        DevLog.i("深切网：移动数据已恢复并通过 validated，留 " + seconds(NET_POST_UP_SETTLE)
                + " 秒给 GMS 重连");
        sleep(NET_POST_UP_SETTLE);
        DevLog.i("深切网完成：" + desc);
        return desc;
    }

    /** Wi-Fi 版深切网：关闭 → 等 Wi-Fi 真的从默认网络消失 → 保持 10 秒 → 打开 → 等 validated。 */
    private static String deepWifiCycle(Context c, ConnectivityManager cm) {
        WifiManager wm;
        try {
            wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
        } catch (Throwable t) {
            DevLog.w("深切网：拿不到 WifiManager: " + t);
            return null;
        }
        if (wm == null) {
            return null;
        }

        boolean altData = hasValidatedTransport(cm, NetworkCapabilities.TRANSPORT_CELLULAR);
        String desc = altData
                ? "Wi-Fi（深切：Wi-Fi→数据→Wi-Fi，断开≥10秒）"
                : "Wi-Fi（深切：断开确认→保持10秒→恢复验证）";
        DevLog.i("深切网开始：" + desc);
        boolean wasOn = false;
        boolean turnedOff = false;
        boolean down = false;
        boolean restored = false;
        try {
            wasOn = wm.isWifiEnabled();
            if (!wasOn) {
                DevLog.w("深切网：Wi-Fi 当前已经是关闭状态");
            } else {
                boolean offRequested = wm.setWifiEnabled(false);
                // setWifiEnabled 是异步的：返回值只表示请求是否被接受，
                // 不能立刻用 isWifiEnabled 判断实际状态；两者任一为真都继续等断开。
                turnedOff = offRequested || !wm.isWifiEnabled();
                if (!turnedOff) {
                    DevLog.w("深切网：Wi-Fi 关闭没有生效");
                } else {
                    down = waitForTransportLoss(cm, NetworkCapabilities.TRANSPORT_WIFI,
                            NET_DOWN_CONFIRM_TIMEOUT);
                    if (down) {
                        DevLog.i("深切网：Wi-Fi 已断开"
                                + (altData ? "，移动数据已接管" : "，当前没有默认网络")
                                + "，保持 " + seconds(NET_OFF_HOLD) + " 秒");
                    } else {
                        DevLog.w("深切网：关闭 Wi-Fi 后 " + seconds(NET_DOWN_CONFIRM_TIMEOUT)
                                + " 秒内未确认默认网络断开，仍保持关闭");
                    }
                    sleep(NET_OFF_HOLD);
                }
            }
        } catch (Throwable t) {
            DevLog.w("深切网：关闭 Wi-Fi 异常: " + t);
        } finally {
            if (wasOn) {
                restored = restoreWifi(wm);
            }
        }

        if (!turnedOff || !down) {
            DevLog.w("深切网未完成：未能确认 Wi-Fi 真的断开");
            return null;
        }
        if (!restored) {
            DevLog.e("深切网：Wi-Fi 恢复失败，请手动打开", null);
            return null;
        }
        if (!waitForValidatedTransport(cm, NetworkCapabilities.TRANSPORT_WIFI,
                NET_UP_CONFIRM_TIMEOUT)) {
            DevLog.w("深切网：Wi-Fi 已打开，但 " + seconds(NET_UP_CONFIRM_TIMEOUT)
                    + " 秒内没有 validated；先交给看门狗复查");
            sleep(NET_POST_UP_SETTLE);
            return desc + "（恢复待验证）";
        }
        DevLog.i("深切网：Wi-Fi 已恢复并通过 validated，留 " + seconds(NET_POST_UP_SETTLE)
                + " 秒给 GMS 重连");
        sleep(NET_POST_UP_SETTLE);
        DevLog.i("深切网完成：" + desc);
        return desc;
    }

    private static boolean hasValidatedTransport(ConnectivityManager cm, int transport) {
        if (cm == null) {
            return false;
        }
        try {
            Network[] all = cm.getAllNetworks();
            if (all != null) {
                for (Network n : all) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                    if (caps != null && caps.hasTransport(transport) && isValidated(caps)) {
                        return true;
                    }
                }
            }
        } catch (Throwable t) {
            DevLog.w("深切网：枚举已验证网络失败: " + t);
        }
        return false;
    }

    /** 等当前默认网络不再是 transport；默认网络变成另一条已验证网络也算断开成功。 */
    private static boolean waitForTransportLoss(ConnectivityManager cm, int transport,
                                                long timeoutMs) {
        if (cm == null) {
            return false;
        }
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            try {
                Network n = cm.getActiveNetwork();
                NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
                if (n == null || caps == null || !caps.hasTransport(transport)) {
                    return true;
                }
            } catch (Throwable t) {
                DevLog.w("深切网：读取默认网络失败: " + t);
            }
            sleep(NET_POLL_STEP);
        }
        return false;
    }

    /** 等任意一条该 transport 的网络拿到 INTERNET + VALIDATED。 */
    private static boolean waitForValidatedTransport(ConnectivityManager cm, int transport,
                                                     long timeoutMs) {
        if (cm == null) {
            return false;
        }
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (hasValidatedTransport(cm, transport)) {
                return true;
            }
            sleep(NET_POLL_STEP);
        }
        return false;
    }

    private static boolean restoreMobileData(TelephonyManager tm) {
        boolean onOk = false;
        for (int i = 0; i < 5 && !onOk; i++) {
            if (i > 0) {
                sleep(2000L);
            }
            try {
                setMobileData(tm, true);
                onOk = dataEnabled(tm);
            } catch (Throwable t) {
                DevLog.w("深切网：重新打开移动数据失败（第 " + (i + 1) + " 次）: " + t);
            }
        }
        return onOk;
    }

    private static boolean restoreWifi(WifiManager wm) {
        boolean onOk = false;
        for (int i = 0; i < 5 && !onOk; i++) {
            if (i > 0) {
                sleep(2000L);
            }
            try {
                onOk = wm.setWifiEnabled(true) || wm.isWifiEnabled();
            } catch (Throwable t) {
                DevLog.w("深切网：重新打开 Wi-Fi 失败（第 " + (i + 1) + " 次）: " + t);
            }
        }
        return onOk;
    }

    private static String seconds(long ms) {
        return Long.toString(Math.max(1L, ms / 1000L));
    }

    private static boolean dataEnabled(TelephonyManager tm) {
        try {
            return tm.isDataEnabled();
        } catch (Throwable t) {
            // 老 ROM 上没有这个查询接口时，不要把一次正常的切网误判成失败。
            return true;
        }
    }

    /** Android 12+ 是 setDataEnabledForReason，老接口先试。 */
    private static void setMobileData(TelephonyManager tm, boolean on) throws Throwable {
        try {
            Method m = TelephonyManager.class.getMethod("setDataEnabled", boolean.class);
            m.invoke(tm, on);
            return;
        } catch (NoSuchMethodException ignored) {
            // 走下面的新接口
        }
        Method m = TelephonyManager.class.getMethod(
                "setDataEnabledForReason", int.class, boolean.class);
        m.invoke(tm, dataReasonUser(), on);
    }

    private static int dataReasonUser() {
        try {
            java.lang.reflect.Field f = TelephonyManager.class.getField("DATA_ENABLED_REASON_USER");
            Object v = f.get(null);
            if (v instanceof Integer) {
                return (Integer) v;
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    /**
     * 广播给模块 App：它在 root 下执行 svc，和 tools/fcm-watchdog.sh 同一条路径。
     * 收不到（App 被停用/自启被拦）也不报错，只在日志里留痕。
     */
    private static boolean requestAppSwitch(String kind) {
        Context c = ctx;
        if (c == null) {
            return false;
        }
        try {
            Intent i = new Intent(Conf.ACTION_NET_SWITCH_REQUEST);
            i.setPackage(Conf.MODULE_PKG);
            i.putExtra(Conf.EXTRA_NET_KIND, kind);
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            c.sendBroadcast(i);
            DevLog.i("已广播切网请求: " + kind);
            return true;
        } catch (Throwable t) {
            DevLog.w("发送切网广播失败: " + t);
            return false;
        }
    }

    // ----------------------------------------------------------------- report

    public static String describe() {
        StringBuilder sb = new StringBuilder();
        int flags = SystemConfig.get().flags;
        boolean on = Conf.on(flags, Conf.F_WATCH);
        boolean fix = Conf.on(flags, Conf.F_WATCH_FIX);
        long now = SystemClock.elapsedRealtime();

        sb.append("  看门狗：").append(on
                        ? "开（正常 10 分钟 / 长连接缺失 3 分钟 / 熔断后 30 分钟复查）"
                        : "关（只能手动探测）")
                .append(" · 自动恢复：").append(fix ? "开" : "关").append('\n');
        String defaultNet = lastDefaultNet.length() == 0 ? "未知" : lastDefaultNet;
        if ("无".equals(defaultNet) || "未知".equals(defaultNet)) {
            sb.append("  默认网络：").append(defaultNet).append('\n');
        } else {
            sb.append("  默认网络：").append(defaultNet)
                    .append(lastDefaultValidated ? " · 已验证" : " · 未验证").append('\n');
        }
        if (lastLink == null) {
            sb.append("  长连接：还没检测\n");
        } else {
            sb.append("  长连接：").append(lastLink.text()).append("（")
                    .append(timeAt(linkAt)).append("）\n");
        }
        if (lastFcmAt != 0) {
            sb.append("  FCM 广播：").append(ago(lastFcmAt, now));
            if (lastFcmPkg.length() > 0) {
                sb.append(" · ").append(lastFcmPkg);
            }
            if (fcmLivenessFresh(now)) {
                sb.append(" · 链路已活");
            }
            if (FCM_RECOVERIES.get() > 0) {
                sb.append(" · 判定恢复 ").append(FCM_RECOVERIES.get()).append(" 次");
            }
            sb.append('\n');
        }
        if (lastAltProbeAt == 0) {
            sb.append("  GCM 端点：候选 alt2/alt5/alt7 尚未探测\n");
        } else {
            sb.append("  GCM 端点：").append(lastAltText)
                    .append("（").append(timeAt(lastAltProbeAt)).append("）\n");
        }
        if (lastPowerText.length() == 0) {
            powerStateText();
        }
        if (lastPowerText.length() > 0) {
            sb.append("  电源：").append(lastPowerText).append('\n');
        }
        String snap = snapshotText();
        if (snap.length() > 0) {
            sb.append(snap);
        }
        if (wakeReady) {
            sb.append("  定时唤醒：");
            if (alarmScheduled) {
                sb.append("已安排 · 下次 ").append(timeAt(nextAlarmAt));
            } else {
                sb.append(linkMissingSince != 0 ? "等待安排" : "待命");
            }
            if (!wakeExact) {
                sb.append(" · 精确闹钟不可用，已降级");
            }
            sb.append(" · 已唤醒 ").append(WAKE_KICKS.get()).append(" 次");
            if (lastWakeAt != 0) {
                sb.append(" · 最近 ").append(timeAt(lastWakeAt));
            }
            sb.append('\n');
        } else {
            sb.append("  定时唤醒：不可用（长连接缺失时无法穿透休眠）\n");
        }
        if (forceWakeActive) {
            sb.append("  重启后唤醒：第 ").append(Math.min(forceWakeStep + 1,
                            FORCE_WAKE_OFFSETS.length)).append("/")
                    .append(FORCE_WAKE_OFFSETS.length).append(" 次")
                    .append(alarmScheduled ? (" · 下次 " + timeAt(nextAlarmAt)) : "")
                    .append('\n');
        }
        if (NET_EVENTS.get() > 0) {
            sb.append("  网络切换事件 ").append(NET_EVENTS.get()).append(" 次")
                    .append(lastNetEvent.length() > 0 ? (" · 最近：" + lastNetEvent) : "")
                    .append('\n');
        }
        if (lastProbeAt == 0) {
            sb.append("  还没探测过\n");
            return sb.toString();
        }
        String state = lastSkipped ? "未就绪"
                : (lastTlsBlocked ? "TCP 成功 / TLS 阻断" : (lastOk ? "成功" : "失败"));
        if (lastProbeManual) {
            state = "手动" + state;
        }
        sb.append("  最近探测 ").append(timeAt(lastProbeAt))
                .append(" · ").append(state);
        if (!lastSkipped && lastProbeNet.length() > 0) {
            sb.append(" · 经").append(lastProbeNet);
            if (lastProbeFallback) {
                sb.append("（回退）");
            }
        }
        sb.append('\n');
        if (lastSkipped) {
            if (lastSkipReason.length() > 0) {
                sb.append("    ").append(lastSkipReason).append('\n');
            }
        } else if (lastTlsBlocked) {
            sb.append("    TCP 端口 ").append(lastTlsPort).append(" 可达 / TLS 握手失败")
                    .append(" · TLS 阻断累计 ").append(TLS_BLOCKS.get()).append(" 次");
            if (lastTlsError.length() > 0) {
                sb.append(" · ").append(lastTlsError);
            }
            sb.append('\n');
        } else if (lastOk) {
            sb.append("    端口 ").append(lastPort).append(" · 耗时 ").append(lastLatencyMs).append("ms")
                    .append(lastTlsLatencyMs > 0 ? (" · TLS " + lastTlsLatencyMs + "ms") : "")
                    .append(" · ").append(ago(lastOkAt, now)).append("成功\n");
        } else if (lastError.length() > 0) {
            sb.append("    ").append(lastError).append('\n');
        }
        sb.append("  连续失败 ").append(STREAK.get())
                .append(" · 累计 探测 ").append(PROBES.get())
                .append(" / 成功 ").append(OKS.get())
                .append(" / 失败 ").append(FAILS.get());
        if (SKIPS.get() > 0) {
            sb.append(" · 跳过 ").append(SKIPS.get());
        }
        sb.append('\n');
        if (MANUAL_PROBES.get() + MANUAL_SKIPS.get() > 0) {
            sb.append("  手动探测 ").append(MANUAL_PROBES.get())
                    .append(" / 成功 ").append(MANUAL_OKS.get())
                    .append(" / 失败 ").append(MANUAL_FAILS.get());
            if (MANUAL_SKIPS.get() > 0) {
                sb.append(" / 跳过 ").append(MANUAL_SKIPS.get());
            }
            sb.append('\n');
        }
        int totalToggles = TOGGLES.get() + linkToggles;
        String latestToggle = lastToggle;
        long latestToggleAt = lastToggleAt;
        if (lastLinkToggleAt > latestToggleAt) {
            latestToggle = lastLinkToggle;
            latestToggleAt = lastLinkToggleAt;
        }
        sb.append("  已切网 ").append(totalToggles).append(" 次");
        if (fuse || linkFuse || forceRestarts >= MAX_FORCE_RESTARTS) {
            sb.append(" · 已熔断（30 分钟复查，等链路恢复再重新计数）");
        }
        if (latestToggle.length() > 0) {
            sb.append(" · 最近：").append(latestToggle);
        }
        if (forceRestarts > 0) {
            sb.append(" · GMS 重启 ").append(forceRestarts).append(" 次");
        }
        sb.append('\n');
        sb.append("  自动恢复：").append(recoveryText()).append('\n');
        return sb.toString();
    }

    private static String recoveryText() {
        int flags = SystemConfig.get().flags;
        if (!Conf.on(flags, Conf.F_WATCH_FIX)) {
            return "已关闭（只观测，不自动切网）";
        }
        FcmLink.State link = lastLink;
        if (link == null) {
            return "等待首次长连接扫描";
        }
        if (!link.readable) {
            return "读不到长连接，暂不自动切网";
        }
        if (link.gmsOwned > 0) {
            return "长连接在线，无需恢复";
        }
        if (link.gmsUid <= 0) {
            return "GMS uid 未知，暂不自动切网";
        }
        long now = SystemClock.elapsedRealtime();
        if (fcmLivenessFresh(now)) {
            return "FCM 广播正常（" + ago(lastFcmAt, now) + "），无需恢复"
                    + (lastFcmPkg.length() > 0 ? (" · " + lastFcmPkg) : "");
        }
        if (linkMissingSince == 0) {
            return "等待首次缺失判定";
        }
        long missingMs = now - linkMissingSince;
        if (lastTlsBlocked) {
            return "TLS 探测被阻断（TCP 通 / TLS 不通），先查代理/中间盒；缺失 "
                    + minutes(missingMs) + " 分钟";
        }
        boolean forceCooldown = lastForceRestartAt != 0
                && now - lastForceRestartAt < LINK_FORCE_RESTART_COOLDOWN;
        if (forceRestarts >= MAX_FORCE_RESTARTS) {
            return "已强制重启 GMS " + forceRestarts + " 次（本周期上限），30 分钟节拍等待重连（缺失 "
                    + minutes(missingMs) + " 分钟）";
        }
        if (forceRestarts > 0) {
            if (forceCooldown && lastForceRestartAt != 0) {
                long remain = Math.max(1L,
                        (LINK_FORCE_RESTART_COOLDOWN - (now - lastForceRestartAt)) / 60_000L);
                return "已强制重启 GMS " + forceRestarts + " 次，冷却中（约 "
                        + remain + " 分钟后可再试；缺失 " + minutes(missingMs) + " 分钟）";
            }
            return "已强制重启 GMS " + forceRestarts + " 次，等待第二次保底（缺失 "
                    + minutes(missingMs) + " 分钟）";
        }
        boolean forceReady = !forceCooldown && missingMs >= LINK_FORCE_RESTART_AFTER
                && forceRestarts < MAX_FORCE_RESTARTS;
        if (linkFuse) {
            if (forceReady) {
                return "已切网 " + linkToggles + " 次，准备强制重启 GMS（缺失 "
                        + minutes(missingMs) + " 分钟）";
            }
            return "已切网 " + linkToggles + " 次，暂停自动切网，30 分钟复查（缺失 "
                    + minutes(missingMs) + " 分钟）";
        }
        if (forceReady && linkToggles == 0 && lastLinkToggleAt != 0) {
            return "没有可切网络，准备强制重启 GMS（缺失 "
                    + minutes(missingMs) + " 分钟）";
        }
        if (missingMs < LINK_NUDGE_AFTER) {
            return "等待 GMS 重连（" + minutes(missingMs) + " 分钟）";
        }
        if (linkToggles > 0) {
            return "已切网 " + linkToggles + " 次，等待重连（缺失 " + minutes(missingMs) + " 分钟）";
        }
        if (linkNudges > 0) {
            return "已尝试保活 " + linkNudges + " 次，等待重连（缺失 " + minutes(missingMs) + " 分钟）";
        }
        return "准备轻量保活（缺失 " + minutes(missingMs) + " 分钟）";
    }

    private static long minutes(long ms) {
        return Math.max(1L, ms / 60_000L);
    }

    private static String ago(long at, long now) {
        if (at == 0) {
            return "从未";
        }
        long ms = now - at;
        if (ms < 60_000L) {
            return "刚刚";
        }
        if (ms < 3600_000L) {
            return (ms / 60_000L) + " 分钟前";
        }
        return (ms / 3600_000L) + " 小时前";
    }

    /** 把 elapsedRealtime 换算成墙钟时间显示（HH:mm:ss）。 */
    private static String timeAt(long elapsed) {
        long wall = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - elapsed);
        return fmtWall(wall);
    }

    /** SimpleDateFormat 不是线程安全的，状态页 / 看门狗 / 广播回调都可能同时格式化。 */
    private static String fmtWall(long wall) {
        synchronized (TIME) {
            return TIME.format(new Date(wall));
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
