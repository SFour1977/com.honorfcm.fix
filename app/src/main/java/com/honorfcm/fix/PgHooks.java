package com.honorfcm.fix;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Process;
import android.os.SystemClock;
import android.os.WorkSource;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * PowerGenie 针对 Google 的几条策略：
 *
 * <ul>
 *   <li>{@code PGManagerService#setPgConfig(6, 0, urls)}：把 PowerGenie 的 Google
 *       连通性探测 URL 换成国内可达的百度/QQ，让 {@code PGGoogleServicePolicy}
 *       自己跑成功并 latch。**这是首选路径**，比只改返回值更接近根因。</li>
 *   <li>{@code PGGoogleServicePolicy#isGoogleConnectOK()}：连通性探测（只被周期任务调用）。
 *       返回 true 时系统自己把 {@code mIsGoogleServerConnectedOK} 置 true、上报「Google 可达」，
 *       后面那一串降级（掐 wakelock、降闹钟、不保活）就都不会发生。**这是兜底开关**。</li>
 *   <li>{@code PGGoogleServicePolicy#isGmsWakeLockFilterTag(int, String, WorkSource)}：
 *       返回 true 表示「掐掉这个 GMS/GSF wakelock」。作为兜底，只在探测没被改写时生效。</li>
 *   <li>{@code PGManagerService#notifyGoogleKeepAlive(String pkg, boolean keepAlive)}：
 *       PowerGenie 通过它告诉 AMS「这个包要不要保活」（内部走 pgUpdateAppFreezeState）。</li>
 * </ul>
 */
public final class PgHooks {

    /** 给 PGGoogleServicePolicy 用的国内可达探测 URL；第一个 200 就成功。 */
    private static final String[] PROBE_URLS = {
            "http://www.baidu.com",
            "http://www.qq.com"
    };
    /** 关闭 F_GOOGLE 时恢复的原厂 URL（来自 HonorSchedulerUnlock 的 uninstall 逻辑）。 */
    private static final String[] DEFAULT_PROBE_URLS = {
            "http://www.google.com",
            "https://accounts.google.com"
    };
    private static final long PROBE_REASSERT_MS = 30 * 60 * 1000L;

    private static volatile ClassLoader sCl;
    private static volatile long lastProbeAssertAt;
    private static volatile String lastProbeSource = "未注入";
    private static volatile String lastProbeError = "";
    private static volatile String googleServiceState = "未检查";
    private static volatile String graceState = "未检查";
    private static volatile boolean graceWarned;

    private PgHooks() {
    }

    public static void install(ClassLoader cl) {
        sCl = cl;
        hookGoogleConnect(cl);
        hookKeepAlive(cl);
        hookWakeLockFilter(cl);
        hookFreeze(cl);
    }

    /**
     * MagicOS 11 的 PGManagerService 签名是 {@code getInstance(Context)}，不是无参版本。
     * 优先取静态 sInstance；为空时再用 system context 调带参工厂，避免 1.0.19 的
     * {@code NoSuchMethodError: PGManagerService#getInstance[]}。
     */
    private static Object pgInstance(Class<?> svc) throws Throwable {
        try {
            Object cached = XposedHelpers.getStaticObjectField(svc, "sInstance");
            if (cached != null) {
                return cached;
            }
        } catch (Throwable ignored) {
            // 字段不存在或还没初始化，走带参 getInstance。
        }
        Context c = Ctx.get();
        if (c == null) {
            return null;
        }
        // 注意：不能直接把 c 传给 XposedHelpers.callStaticMethod(svc, "getInstance", c)。
        // 该 API 按运行时参数类型找方法，c 实际是 ContextImpl，会去找
        // getInstance(ContextImpl) 而不是固件里的 getInstance(Context)，又会变成
        // NoSuchMethodError。这里显式用 Context.class 锁定签名再 invoke。
        Method factory = XposedHelpers.findMethodExactIfExists(
                svc, "getInstance", Context.class);
        if (factory == null) {
            DevLog.w("PGManagerService.getInstance(Context) 没找到");
            return null;
        }
        try {
            factory.setAccessible(true);
        } catch (Throwable ignored) {
        }
        return factory.invoke(null, c);
    }

    /**
     * 当前 UID 为 GMS 的所有进程（com.google.android.gms、:persistent、:gcm 等）。
     * 只用于解冻 / 最后保底重启，不参与普通探测。
     */
    private static List<ActivityManager.RunningAppProcessInfo> gmsProcesses() {
        List<ActivityManager.RunningAppProcessInfo> out = new ArrayList<>();
        Context c = Ctx.get();
        if (c == null) {
            return out;
        }
        int uid = Protected.gmsUid();
        if (uid <= 0) {
            try {
                Protected.refresh(c);
            } catch (Throwable ignored) {
            }
            uid = Protected.gmsUid();
        }
        if (uid <= 0) {
            return out;
        }
        ActivityManager am;
        try {
            am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        } catch (Throwable t) {
            DevLog.w("unfreeze GMS: 拿不到 ActivityManager: " + t);
            return out;
        }
        if (am == null) {
            return out;
        }
        List<ActivityManager.RunningAppProcessInfo> all;
        try {
            all = am.getRunningAppProcesses();
        } catch (Throwable t) {
            DevLog.w("unfreeze GMS: 枚举进程失败: " + t);
            return out;
        }
        if (all == null) {
            return out;
        }
        for (ActivityManager.RunningAppProcessInfo info : all) {
            if (info == null || info.uid != uid || info.processName == null) {
                continue;
            }
            if (info.processName.startsWith("com.google.android.gms")) {
                out.add(info);
            }
        }
        return out;
    }

    /**
     * 把 GMS 的每个进程从 PowerGenie 的冻结状态拉回来。
     *
     * <p>只做解冻，不杀进程、不改包状态；这是长连接缺失恢复里最先尝试的动作。
     * 返回成功解冻的进程数。
     */
    public static int unfreezeGmsProcesses() {
        if (!HonorApi.ready() && sCl != null) {
            HonorApi.init(sCl);
        }
        if (!HonorApi.ready()) {
            DevLog.w("unfreeze GMS skipped: HonorApi 不可用");
            return 0;
        }
        List<ActivityManager.RunningAppProcessInfo> ps = gmsProcesses();
        if (ps.isEmpty()) {
            DevLog.w("unfreeze GMS skipped: 没找到 GMS 进程");
            return 0;
        }
        int ok = 0;
        for (ActivityManager.RunningAppProcessInfo info : ps) {
            if (HonorApi.setUnfrozenForced(info.pid, info.uid)) {
                ok++;
            }
        }
        if (ok > 0) {
            DevLog.i("unfroze GMS " + ok + "/" + ps.size() + " processes");
        } else {
            DevLog.w("unfreeze GMS failed: 0/" + ps.size());
        }
        return ok;
    }

    /**
     * 此刻 GMS 进程有没有被冻住。
     *
     * <p>冻结点最终都是 SIGSTOP，进程在 `/proc/<pid>/stat` 里会变成 `T` 状态。
     * 光看 Frozen 计数只能知道「冻过多少次」，看不出「现在是不是冻着」——
     * 而判断「网络变化/灭屏那一刻 GMS 醒着没有」需要的正是后者。
     */
    public static String gmsRunState() {
        List<ActivityManager.RunningAppProcessInfo> ps = gmsProcesses();
        if (ps.isEmpty()) {
            return "无进程";
        }
        int stopped = 0;
        for (ActivityManager.RunningAppProcessInfo info : ps) {
            if (isStopped(info.pid)) {
                stopped++;
            }
        }
        if (stopped == 0) {
            return ps.size() + " 个运行中";
        }
        return ps.size() + " 个（" + stopped + " 个已冻结）";
    }

    /**
     * GMS 进程集合的指纹（pid + 进程名）。看门狗每轮对比，一旦变化就打一条日志。
     *
     * <p>为什么需要：2026-12-04 凌晨 01:32 出现过一次「模块没杀、GMS 自己换了进程」，
     * 十六分钟后长连接就死了，整夜没回来。以前的日志只能看到 c2dm 会话号变了，
     * 分不清是模块重启、系统重启还是 GMS 自己崩了。
     */
    public static String gmsPidSignature() {
        List<ActivityManager.RunningAppProcessInfo> ps = gmsProcesses();
        if (ps.isEmpty()) {
            return "无进程";
        }
        // 必须排序：getRunningAppProcesses 的返回顺序每次都可能变，
        // 12-07 就因为这个打出过一条假警（同一组 pid 只是换了次序）。
        java.util.ArrayList<String> items = new java.util.ArrayList<>();
        for (ActivityManager.RunningAppProcessInfo info : ps) {
            items.add(info.pid + " " + shortProc(info.processName));
        }
        java.util.Collections.sort(items);
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            sb.append(s);
        }
        return sb.toString();
    }

    private static String shortProc(String name) {
        if (name == null || name.length() == 0) {
            return "?";
        }
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(i + 1) : name;
    }

    private static boolean isStopped(int pid) {
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.FileReader("/proc/" + pid + "/stat"));
            String line = r.readLine();
            if (line == null) {
                return false;
            }
            int rp = line.lastIndexOf(')');
            return rp > 0 && rp + 2 < line.length() && line.charAt(rp + 2) == 'T';
        } catch (Throwable t) {
            return false;
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                    // 忽略
                }
            }
        }
    }

    /**
     * 最后保底：杀掉 GMS 进程，让系统按持久进程策略重新拉起。
     *
     * <p>不做 force-stop（那会把包标记成 stopped，反而可能阻止重连），
     * 只发 SIGKILL；是否恢复由系统/GMS 自己决定。调用方必须在切网上限之后
     * 且长连接仍缺失时才允许进入这里。
     */
    public static boolean forceRestartGms() {
        List<ActivityManager.RunningAppProcessInfo> ps = gmsProcesses();
        if (ps.isEmpty()) {
            DevLog.w("GMS force restart: 没找到 GMS 进程");
            return false;
        }
        StringBuilder pids = new StringBuilder();
        int killed = 0;
        for (ActivityManager.RunningAppProcessInfo info : ps) {
            try {
                Process.killProcess(info.pid);
                killed++;
                if (pids.length() > 0) {
                    pids.append(',');
                }
                pids.append(info.pid);
            } catch (Throwable t) {
                DevLog.w("GMS force restart: kill " + info.pid + " failed: " + t);
            }
        }
        if (killed > 0) {
            DevLog.w("GMS force restart: kill " + pids + "（等系统重新拉起 GMS）");
        }
        return killed > 0;
    }

    /**
     * 长连接缺失时先走轻量恢复：先把 GMS 从冻结状态拉回来，再标记为需要保活，
     * 并走一遍 PG 的 keep-alive 接口。
     *
     * <p>这里不杀 GMS；强制重启只在看门狗切网上限之后作为最后保底单独调用。
     * 失败只记录，不抛到看门狗线程外。
     */
    public static boolean nudgeGmsKeepAlive() {
        return nudgeGmsKeepAlive(true);
    }

    /**
     * @param unfreeze 长连接缺失的恢复路径传 true；30 分钟政策重推传 false，
     *                 只重发 keep-alive 状态，不反复对全部 GMS 进程做强制解冻。
     */
    public static boolean nudgeGmsKeepAlive(boolean unfreeze) {
        if (!Conf.on(SystemConfig.get().flags, Conf.F_KEEPALIVE)) {
            return false;
        }
        boolean invoked = false;
        int unfrozen = 0;
        // 先解冻，再让 PG 的 keep-alive 真正走到 AMS；顺序反过来时，
        // 冻结中的 GMS 可能收不到后续的保活状态更新。
        if (unfreeze) {
            unfrozen = unfreezeGmsProcesses();
            if (unfrozen > 0) {
                invoked = true;
            }
        }
        ClassLoader cl = sCl;
        try {
            if (cl != null) {
                Class<?> svc = XposedHelpers.findClassIfExists(
                        "com.android.server.pg.PGManagerService", cl);
                if (svc != null) {
                    Object inst = pgInstance(svc);
                    if (inst != null) {
                        Method m = XposedHelpers.findMethodExactIfExists(
                                svc, "notifyGoogleKeepAlive", String.class, boolean.class);
                        if (m != null) {
                            try {
                                m.setAccessible(true);
                            } catch (Throwable ignored) {
                            }
                            m.invoke(inst, "com.google.android.gms", true);
                            invoked = true;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            DevLog.w("nudge GMS keep-alive failed: " + t);
        }
        try {
            if (HonorApi.ready()) {
                if (HonorApi.pgUpdateAppFreezeState("com.google.android.gms", true)) {
                    invoked = true;
                }
            }
        } catch (Throwable t) {
            DevLog.w("nudge GMS freeze state failed: " + t);
        }
        if (invoked) {
            Status.countKeepAlive();
            DevLog.event("nudge", "nudge GMS keep-alive (unfrozen=" + unfrozen + ")");
        } else {
            DevLog.w("nudge GMS keep-alive: 没有可用的 PG / 解冻路径");
        }
        return invoked;
    }

    /**
     * 直接把当前 PGGoogleServicePolicy 的「Google 可达」状态置真，立刻生效，
     * 不用等周期任务下一次跑（mCheckDuration 最长 30 分钟）。
     *
     * <p>路径：{@code PGManagerService.getInstance(Context)} → 私有字段 {@code mGoogleServicePolicy}
     * → 私有字段 {@code mIsGoogleServerConnectedOK}。PG 不存在就静默跳过。
     */
    public static boolean kickConnected(ClassLoader cl) {
        if (!Conf.on(SystemConfig.get().flags, Conf.F_GOOGLE)) {
            return false;
        }
        try {
            Class<?> svc = XposedHelpers.findClassIfExists(
                    "com.android.server.pg.PGManagerService", cl);
            if (svc == null) {
                return false;
            }
            Object inst = pgInstance(svc);
            if (inst == null) {
                return false;
            }
            Object policy = XposedHelpers.getObjectField(inst, "mGoogleServicePolicy");
            if (policy == null) {
                return false;
            }
            XposedHelpers.setBooleanField(policy, "mIsGoogleServerConnectedOK", true);
            return true;
        } catch (Throwable ignored) {
            // 字段/实例还没准备好，下一轮再试
            return false;
        }
    }

    /**
     * 优先把 PG 的 Google 探测源换成国内可达 URL。
     *
     * <p>路径：{@code PGManagerService.setPgConfig(6, 0, urls)}，type 6 对应
     * {@code CONFIG_TYPE_GOOGLE_CTRL} → {@code PGGoogleServicePolicy.setGoogleUrl(urls)}。
     * 它会把 {@code googleUrlList}
     * 换掉并在 2 秒后主动重跑 {@code mWakelockMonitor}，让 PG 自己走一次
     * HTTP 200 成功、{@code mIsConnectedOnce=true} 的完整状态机。
     *
     * <p>system_server 的调用 uid 就是 1000，能过 setPgConfig 的权限检查；
     * 如果 setPgConfig 不可用，再退回 protected 的 setGoogleUrl。
     */
    public static boolean assertProbeSource() {
        if (!Conf.on(SystemConfig.get().flags, Conf.F_GOOGLE)) {
            restoreProbeSourceIfNeeded();
            return false;
        }
        return applyProbeSource(PROBE_URLS, "百度/QQ", false);
    }

    /**
     * 每 30 分钟重推一次探测源、Google 组件开关和 iAware grace。
     * 只由 SystemHooks 的 60 秒循环调用；不额外创建 wakelock/闹钟。
     */
    public static void reassertPolicy() {
        int flags = SystemConfig.get().flags;
        if (!Conf.on(flags, Conf.F_GOOGLE)) {
            restoreProbeSourceIfNeeded();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastProbeAssertAt == 0 || now - lastProbeAssertAt >= PROBE_REASSERT_MS) {
            assertProbeSource();
        }
        applyPolicyExtras();
        if (Conf.on(flags, Conf.F_KEEPALIVE)) {
            // 对应 HonorSchedulerUnlock 的 tx21 定期重推：不是 TCP 心跳，
            // 只是让 PG 不要把 GMS 重新标成可冻结；这里不反复强制解冻。
            nudgeGmsKeepAlive(false);
        }
    }

    /** 开关关闭时把 PG 的探测 URL 还原，避免“关了 F_GOOGLE 还在骗”。 */
    public static void restoreProbeSourceIfNeeded() {
        if (Conf.on(SystemConfig.get().flags, Conf.F_GOOGLE)) {
            // 1.0.29 的 bug：SystemHooks 每 60 秒无条件调这里，导致刚注入的
            // 百度/QQ 在 60 秒后被还原成原厂 URL。开关还开着时绝不能还原。
            return;
        }
        if (lastProbeSource == null || !lastProbeSource.startsWith("百度")) {
            return;
        }
        restoreProbeSource();
    }

    public static boolean restoreProbeSource() {
        return applyProbeSource(DEFAULT_PROBE_URLS, "默认", true);
    }

    /**
     * 注入/还原探测源的公共路径。注入时顺手踢一脚 PG 的 connected 字段；
     * 还原时清掉 latch，让 PG 下一次探测重新按真实 Google URL 判断。
     */
    private static boolean applyProbeSource(String[] urls, String source, boolean clearLatch) {
        lastProbeAssertAt = SystemClock.elapsedRealtime();
        try {
            if (!setProbeUrls(urls)) {
                lastProbeSource = clearLatch ? "还原失败" : "注入失败";
                lastProbeError = "setPgConfig/setGoogleUrl 不可用";
                DevLog.w("PG probe source " + (clearLatch ? "restore" : "inject") + " failed");
                return false;
            }
            lastProbeSource = source;
            lastProbeError = "";
            if (clearLatch) {
                setPolicyBoolean("mIsConnectedOnce", false);
                DevLog.i("PG probe source restored to stock google URLs");
            } else {
                Status.countGoogle();
                DevLog.event("pg", "probe source -> baidu/qq");
                // 抢在 PG 2 秒后的主动探测之前；PG 自己成功后会补 latch。
                kickConnected(sCl);
            }
            return true;
        } catch (Throwable t) {
            lastProbeSource = clearLatch ? "还原失败" : "注入失败";
            lastProbeError = t.getClass().getSimpleName() + ": " + t.getMessage();
            DevLog.w("PG probe source " + (clearLatch ? "restore" : "inject") + " failed: " + t);
            return false;
        }
    }

    /**
     * 直接调用 PGManagerService.setPgConfig；失败时退回 PGGoogleServicePolicy.setGoogleUrl。
     * 两个都是内存态，重启自动恢复，不写分区。
     */
    private static boolean setProbeUrls(String[] urls) throws Throwable {
        ClassLoader cl = sCl;
        if (cl == null) {
            return false;
        }
        Class<?> svc = XposedHelpers.findClassIfExists(
                "com.android.server.pg.PGManagerService", cl);
        if (svc == null) {
            return false;
        }
        Object inst = pgInstance(svc);
        if (inst == null) {
            return false;
        }
        List<String> list = Arrays.asList(urls);
        Method setCfg = XposedHelpers.findMethodExactIfExists(
                svc, "setPgConfig", int.class, int.class, List.class);
        if (setCfg != null) {
            setCfg.setAccessible(true);
            Object ret = setCfg.invoke(inst, 6, 0, list);
            if (Boolean.TRUE.equals(ret)) {
                return true;
            }
        }
        // setPgConfig 还没 ready 或签名变了：直接调 policy 的 protected setGoogleUrl。
        Object policy = XposedHelpers.getObjectField(inst, "mGoogleServicePolicy");
        if (policy != null) {
            Method setUrl = XposedHelpers.findMethodExactIfExists(
                    policy.getClass(), "setGoogleUrl", List.class);
            if (setUrl != null) {
                setUrl.setAccessible(true);
                setUrl.invoke(policy, list);
                return true;
            }
        }
        return false;
    }

    /** 补 HonorSchedulerUnlock 的两个长期开关：Google 组件启用 + iAware 7 天 grace。 */
    public static void applyPolicyExtras() {
        applyGoogleServiceStatus();
        applyAwareGrace();
    }

    private static void applyGoogleServiceStatus() {
        Context c = Ctx.get();
        if (c == null) {
            googleServiceState = "无 context";
            return;
        }
        try {
            int current = Settings.Secure.getInt(
                    c.getContentResolver(), "google_service_status", -1);
            if (current == 1) {
                googleServiceState = "1";
                return;
            }
            Settings.Secure.putInt(c.getContentResolver(), "google_service_status", 1);
            googleServiceState = "1（已写）";
            DevLog.i("google_service_status -> 1");
        } catch (Throwable t) {
            googleServiceState = "写入失败";
            DevLog.w("set google_service_status failed: " + t);
        }
    }

    private static void applyAwareGrace() {
        try {
            String current = getProp("persist.sys.iaware_google_conn");
            if ("0,1".equals(current)) {
                graceState = "0,1";
                return;
            }
            setProp("persist.sys.iaware_google_conn", "0,1");
            graceState = "0,1（已写）";
            DevLog.i("persist.sys.iaware_google_conn -> 0,1");
        } catch (Throwable t) {
            graceState = "写入失败";
            if (!graceWarned) {
                graceWarned = true;
                DevLog.w("set persist.sys.iaware_google_conn failed（可能需要 root/post-fs-data）: " + t);
            }
        }
    }

    /** android.os.SystemProperties 是 @hide，编译期用反射，避免 android.jar 里没有。 */
    private static String getProp(String key) throws Throwable {
        Class<?> c = Class.forName("android.os.SystemProperties");
        Method m = c.getMethod("get", String.class, String.class);
        Object v = m.invoke(null, key, "");
        return v instanceof String ? (String) v : "";
    }

    private static void setProp(String key, String value) throws Throwable {
        Class<?> c = Class.forName("android.os.SystemProperties");
        Method m = c.getMethod("set", String.class, String.class);
        m.invoke(null, key, value);
    }

    private static void setPolicyBoolean(String field, boolean value) {
        try {
            Object policy = policy();
            if (policy != null) {
                XposedHelpers.setBooleanField(policy, field, value);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object policy() throws Throwable {
        ClassLoader cl = sCl;
        if (cl == null) {
            return null;
        }
        Class<?> svc = XposedHelpers.findClassIfExists(
                "com.android.server.pg.PGManagerService", cl);
        if (svc == null) {
            return null;
        }
        Object inst = pgInstance(svc);
        if (inst == null) {
            return null;
        }
        return XposedHelpers.getObjectField(inst, "mGoogleServicePolicy");
    }

    /** 状态页「荣耀 PG」一行：探测源 + PG 是否认可 + 组件/grace。 */
    public static String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append("探测源 ").append(lastProbeSource == null ? "未知" : lastProbeSource);
        if (lastProbeAssertAt > 0) {
            sb.append(" · 最近注入 ").append(ago(lastProbeAssertAt));
        }
        try {
            Object policy = policy();
            if (policy == null) {
                sb.append(" · PG 未就绪");
            } else {
                boolean ok = XposedHelpers.getBooleanField(
                        policy, "mIsGoogleServerConnectedOK");
                boolean once = XposedHelpers.getBooleanField(
                        policy, "mIsConnectedOnce");
                sb.append(" · PG 认可 ").append(ok ? "是" : "否");
                sb.append(" · latch ").append(once ? "已锁" : "未锁");
            }
        } catch (Throwable t) {
            sb.append(" · PG 状态读取失败");
        }
        sb.append(" · 组件 ").append(googleServiceState);
        sb.append(" · grace ").append(graceState);
        sb.append(" · 冻结保护 ")
                .append(Conf.on(SystemConfig.get().flags, Conf.F_FREEZE) ? "开" : "关");
        if (lastProbeError != null && lastProbeError.length() > 0) {
            sb.append(" · ").append(lastProbeError);
        }
        return sb.toString();
    }

    private static String ago(long elapsedAt) {
        long ms = SystemClock.elapsedRealtime() - elapsedAt;
        if (ms < 60_000L) {
            return "刚刚";
        }
        long min = ms / 60_000L;
        if (min < 60) {
            return min + " 分钟前";
        }
        return (min / 60) + " 小时前";
    }

    /**
     * 让连通性探测永远成功。
     *
     * <p>固件里这个探测只被 {@code PGGoogleServicePolicy$2$1.run()} 调用（每 mCheckDuration 一次），
     * 结果写进 mIsGoogleServerConnectedOK 并 reportGoogleConn。改成 true 不是「伪造一个字段」，
     * 而是让荣耀自己去走「Google 可用」的分支——后续所有降级策略自然不触发。
     */
    private static void hookGoogleConnect(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.pg.PGGoogleServicePolicy", cl);
        if (cls == null) {
            Status.hookMiss("google/isGoogleConnectOK", "PGGoogleServicePolicy 不存在");
            return;
        }
        Method m = XposedHelpers.findMethodExactIfExists(cls, "isGoogleConnectOK");
        if (m == null) {
            Status.hookMiss("google/isGoogleConnectOK", "方法没找到");
            return;
        }
        try {
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!Conf.on(SystemConfig.get().flags, Conf.F_GOOGLE)) {
                            return;
                        }
                        if (!Boolean.TRUE.equals(param.getResult())) {
                            param.setResult(true);
                            Status.countGoogle();
                            DevLog.event("gok", "report Google reachable to PowerGenie");
                        }
                    } catch (Throwable t) {
                        DevLog.e("isGoogleConnectOK hook error", t);
                    }
                }
            });
            Status.hookOk("google/isGoogleConnectOK");
        } catch (Throwable t) {
            Status.hookErr("google/isGoogleConnectOK", t);
        }
    }

    private static void hookKeepAlive(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.pg.PGManagerService", cl);
        if (cls == null) {
            Status.hookMiss("google/keepAlive", "PGManagerService 不存在");
            return;
        }
        Method m = XposedHelpers.findMethodExactIfExists(cls, "notifyGoogleKeepAlive",
                String.class, boolean.class);
        if (m == null) {
            Status.hookMiss("google/keepAlive", "notifyGoogleKeepAlive 没找到");
            return;
        }
        try {
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!Conf.on(SystemConfig.get().flags, Conf.F_KEEPALIVE)) {
                            return;
                        }
                        Object pkgObj = param.args[0];
                        if (!(pkgObj instanceof String)) {
                            return;
                        }
                        String pkg = (String) pkgObj;
                        if ((Protected.isCorePackage(pkg) || (Protected.isDeliveryTarget(pkg) && Window.isOpen(pkg))) && !((Boolean) param.args[1])) {
                            param.args[1] = true;
                            Status.countKeepAlive();
                            DevLog.i("force keep-alive: " + pkg);
                        }
                    } catch (Throwable t) {
                        DevLog.e("keepAlive hook error (allow original)", t);
                    }
                }
            });
            Status.hookOk("google/notifyGoogleKeepAlive");
        } catch (Throwable t) {
            Status.hookErr("google/keepAlive", t);
        }
    }

    /**
     * 实验性：只从 PGManagerService 的冻结批次里剔掉 GMS 自己的冻结操作。
     *
     * <p>不改 Process.setProcessFrozen，也不碰 HnFreezerController；同一批次里的解冻操作、
     * 其他应用/其他 UID 全部原样交给荣耀。这个开关默认关闭，出问题直接关掉即可。
     */
    private static void hookFreeze(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.pg.PGManagerService", cl);
        if (cls == null) {
            Status.hookMiss("freeze@PGManagerService", "PGManagerService 不存在");
            return;
        }
        // 注意：hookAllMethods 在“一个方法都没匹配到”时不会抛异常，
        // 所以必须自己枚举方法计数，否则会把“没装上”误报成 OK（test7 就是这样）。
        int hooked = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"freezeAppProcesses".equals(m.getName())) {
                continue;
            }
            if (m.getParameterTypes().length < 1) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        onPgFreeze(param);
                    }
                });
                hooked++;
            } catch (Throwable t) {
                Status.hookErr("freeze@PGManagerService", t);
            }
        }
        if (hooked == 0) {
            Status.hookMiss("freeze@PGManagerService", "freezeAppProcesses 没找到");
        } else {
            Status.hookOk("freeze@PGManagerService(" + hooked + ")");
        }
    }

    private static void onPgFreeze(XC_MethodHook.MethodHookParam param) {
        try {
            int gmsUid = Protected.gmsUid();
            if (gmsUid <= 0) {
                Context c = Ctx.get();
                if (c != null) {
                    Protected.refresh(c);
                }
                gmsUid = Protected.gmsUid();
            }
            if (gmsUid <= 0) {
                return;
            }
            Object options = findFreezeOptions(param.args);
            if (options == null) {
                return;
            }
            Object rawOps = XposedHelpers.callMethod(options, "ops");
            if (!(rawOps instanceof List)) {
                return;
            }
            @SuppressWarnings("unchecked")
            List<Object> ops = (List<Object>) rawOps;
            // 先只读统计：即使开关关着，也要知道 PG 的批次里到底有没有 GMS。
            int gmsFreezeOps = 0;
            for (Object op : ops) {
                Integer operation = intMethod(op, "operation");
                Integer uid = intMethod(op, "uid");
                if (operation != null && operation == 1 && uid != null && uid == gmsUid) {
                    gmsFreezeOps++;
                }
            }
            if (gmsFreezeOps == 0) {
                return;
            }
            if (!Conf.on(SystemConfig.get().flags, Conf.F_FREEZE)) {
                Status.countFreezeSeen(gmsFreezeOps);
                DevLog.event("freezeSeen", "PG 批次含 GMS 冻结项 x" + gmsFreezeOps + "（保护未开）");
                return;
            }
            int blocked = 0;
            try {
                Iterator<Object> it = ops.iterator();
                while (it.hasNext()) {
                    Object op = it.next();
                    Integer operation = intMethod(op, "operation");
                    Integer uid = intMethod(op, "uid");
                    if (operation != null && operation == 1 && uid != null && uid == gmsUid) {
                        it.remove();
                        blocked++;
                    }
                }
            } catch (Throwable t) {
                DevLog.w("PG freeze 保护失败：ops 列表不可修改（" + t + "）");
                Status.countFreezeSeen(gmsFreezeOps);
                return;
            }
            Status.countFreezeBlock(blocked);
            DevLog.event("freeze", "skip PG freeze: GMS uid=" + gmsUid + " x" + blocked);
        } catch (Throwable t) {
            DevLog.e("PG freeze hook error (allow original)", t);
        }
    }

    /** 当前 GMS 进程列表摘要：用来确认 :persistent（持有 FCM socket）还在不在。 */
    public static String gmsProcessSummary() {
        try {
            List<ActivityManager.RunningAppProcessInfo> ps = gmsProcesses();
            if (ps.isEmpty()) {
                return "0 个（GMS 进程未运行）";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(ps.size()).append(" 个：");
            for (int i = 0; i < ps.size(); i++) {
                if (i > 0) {
                    sb.append(" / ");
                }
                sb.append(ps.get(i).processName);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "读取失败 " + t.getClass().getSimpleName();
        }
    }

    private static Object findFreezeOptions(Object[] args) {
        if (args == null) {
            return null;
        }
        for (Object arg : args) {
            if (arg == null) {
                continue;
            }
            if (arg.getClass().getName().contains("PGFreezeOptions")) {
                return arg;
            }
            try {
                if (XposedHelpers.findMethodExactIfExists(arg.getClass(), "ops") != null) {
                    return arg;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Integer intMethod(Object obj, String name) {
        try {
            Object value = XposedHelpers.callMethod(obj, name);
            return value instanceof Integer ? (Integer) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void hookWakeLockFilter(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.pg.PGGoogleServicePolicy", cl);
        if (cls == null) {
            Status.hookMiss("google/wakeLock", "PGGoogleServicePolicy 不存在");
            return;
        }
        Method m = XposedHelpers.findMethodExactIfExists(cls, "isGmsWakeLockFilterTag",
                int.class, String.class, WorkSource.class);
        if (m == null) {
            Status.hookMiss("google/wakeLock", "isGmsWakeLockFilterTag 没找到");
            return;
        }
        try {
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    // 这个方法只回答一件事：「这个（GMS/GSF 的）wakelock 要不要掐掉」。
                    // 它返回 true 就代表系统要掐；统一改成 false 即可，不用猜参数含义
                    // （固件里第一个 int 其实是 flags，不是 uid）。
                    try {
                        if (!Conf.on(SystemConfig.get().flags, Conf.F_WAKELOCK)) {
                            return;
                        }
                        if (Boolean.TRUE.equals(param.getResult())) {
                            param.setResult(false);
                            Status.countWakelock();
                            DevLog.event("wl", "allow GMS wakelock: " + param.args[1]);
                        }
                    } catch (Throwable t) {
                        DevLog.e("wakeLock hook error (allow original)", t);
                    }
                }
            });
            Status.hookOk("google/isGmsWakeLockFilterTag");
        } catch (Throwable t) {
            Status.hookErr("google/wakeLock", t);
        }
    }
}
