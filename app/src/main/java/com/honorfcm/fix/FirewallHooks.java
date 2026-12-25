package com.honorfcm.fix;

import android.os.IBinder;
import android.os.SystemClock;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 拦 HAware 给 GMS 核心 UID 下发的 dozable 防火墙 deny 规则。
 *
 * <p>HAware 的 {@code GoogleAppCtrlManager} 不经过 NetworkPolicyManagerService，而是通过
 * {@code INetworkManagementService} 的自定义 binder，把 GMS UID 加到 chain 1（dozable），
 * rule=2（deny）。{@link NetHooks} 只改 NPMS 的 Java 判定，拦不住这条 netd 规则。
 *
 * <p>这里 hook 服务端 {@code NetworkManagementService} 的标准 UID 规则入口，并兼容
 * 荣耀自定义的 {@code setPgFilterCmd}。只把 chain 1 上 core UID 的 deny 改成 allow，
 * 其它 UID、其它链完全不动。
 */
public final class FirewallHooks {

    private static final int CHAIN_DOZABLE = 1;
    private static final int RULE_ALLOW = 1;
    private static final int RULE_DENY = 2;

    private static volatile boolean installed;
    private static volatile boolean hooked;
    private static volatile long lastAllowAt;
    private static volatile String lastError = "";

    private FirewallHooks() {
    }

    public static void install(ClassLoader cl) {
        if (installed) {
            return;
        }
        installed = true;
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.net.NetworkManagementService", cl);
        if (cls == null) {
            Status.hookMiss("firewall@NMService", "NetworkManagementService 不存在");
            DevLog.w("firewall: NetworkManagementService 不存在");
            return;
        }
        int count = 0;
        count += hookUidRule(cls);
        count += hookUidRules(cls);
        count += hookPgFilterCmd(cls);
        hooked = count > 0;
        if (hooked) {
            Status.hookOk("firewall@NMService");
            DevLog.i("firewall hook: " + count + " 个入口，chain 1 core UID 强制 allow");
        } else {
            Status.hookMiss("firewall@NMService", "没有可挂的防火墙方法");
            DevLog.w("firewall: 没有可挂的防火墙方法");
        }
    }

    private static int hookUidRule(Class<?> cls) {
        Method m = XposedHelpers.findMethodExactIfExists(
                cls, "setFirewallUidRule", int.class, int.class, int.class);
        if (m == null) {
            return 0;
        }
        try {
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!Conf.on(SystemConfig.get().flags, Conf.F_NET)) {
                            return;
                        }
                        if (param.args.length < 3
                                || !(param.args[0] instanceof Integer)
                                || !(param.args[1] instanceof Integer)
                                || !(param.args[2] instanceof Integer)) {
                            return;
                        }
                        int chain = (Integer) param.args[0];
                        int uid = (Integer) param.args[1];
                        int rule = (Integer) param.args[2];
                        if (chain == CHAIN_DOZABLE && rule == RULE_DENY && Protected.isCoreUid(uid)) {
                            param.args[2] = RULE_ALLOW;
                            Status.countFirewall();
                            DevLog.event("fw", "chain1 deny -> allow uid=" + uid);
                        }
                    } catch (Throwable t) {
                        DevLog.e("firewall uid rule hook error (allow original)", t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            DevLog.e("firewall hook setFirewallUidRule failed", t);
            return 0;
        }
    }

    private static int hookUidRules(Class<?> cls) {
        Method m = XposedHelpers.findMethodExactIfExists(
                cls, "setFirewallUidRules", int.class, int[].class, int[].class);
        if (m == null) {
            return 0;
        }
        try {
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!Conf.on(SystemConfig.get().flags, Conf.F_NET)) {
                            return;
                        }
                        if (param.args.length < 3
                                || !(param.args[0] instanceof Integer)
                                || !(param.args[1] instanceof int[])
                                || !(param.args[2] instanceof int[])) {
                            return;
                        }
                        int chain = (Integer) param.args[0];
                        if (chain != CHAIN_DOZABLE) {
                            return;
                        }
                        int[] uids = (int[]) param.args[1];
                        int[] rules = (int[]) param.args[2];
                        if (uids == null || rules == null) {
                            return;
                        }
                        int changed = 0;
                        int n = Math.min(uids.length, rules.length);
                        for (int i = 0; i < n; i++) {
                            if (rules[i] == RULE_DENY && Protected.isCoreUid(uids[i])) {
                                rules[i] = RULE_ALLOW;
                                changed++;
                            }
                        }
                        if (changed > 0) {
                            Status.countFirewall(changed);
                            DevLog.event("fw", "chain1 deny -> allow " + changed + " uid");
                        }
                    } catch (Throwable t) {
                        DevLog.e("firewall uid rules hook error (allow original)", t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            DevLog.e("firewall hook setFirewallUidRules failed", t);
            return 0;
        }
    }

    /** 荣耀自定义的 setPgFilterCmd：HAware 的 ActionNet 走 transaction 1111。 */
    private static int hookPgFilterCmd(Class<?> cls) {
        int count = 0;
        for (final Method m : cls.getDeclaredMethods()) {
            if (!"setPgFilterCmd".equals(m.getName())) {
                continue;
            }
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 3 || ps[0] != int.class || ps[1] != int[].class || ps[2] != int[].class) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (!Conf.on(SystemConfig.get().flags, Conf.F_NET)) {
                                return;
                            }
                            if (param.args.length < 3
                                    || !(param.args[0] instanceof Integer)
                                    || !(param.args[1] instanceof int[])
                                    || !(param.args[2] instanceof int[])) {
                                return;
                            }
                            int chain = (Integer) param.args[0];
                            if (chain != CHAIN_DOZABLE) {
                                return;
                            }
                            int[] uids = (int[]) param.args[1];
                            int[] rules = (int[]) param.args[2];
                            if (uids == null || rules == null) {
                                return;
                            }
                            int changed = 0;
                            int n = Math.min(uids.length, rules.length);
                            for (int i = 0; i < n; i++) {
                                if (rules[i] == RULE_DENY && Protected.isCoreUid(uids[i])) {
                                    rules[i] = RULE_ALLOW;
                                    changed++;
                                }
                            }
                            if (changed > 0) {
                                Status.countFirewall(changed);
                                DevLog.event("fw", "setPgFilterCmd deny -> allow " + changed + " uid");
                            }
                        } catch (Throwable t) {
                            DevLog.e("firewall setPgFilterCmd hook error (allow original)", t);
                        }
                    }
                });
                count++;
            } catch (Throwable t) {
                DevLog.e("firewall hook setPgFilterCmd failed", t);
            }
        }
        return count;
    }

    /**
     * 把当前 core UID 的 chain 1 规则显式改回 allow。用于清掉 hook 安装前已经存在的规则，
     * 或 HAware 通过 hook 没覆盖到的路径改回来。每 5 分钟最多一次。
     */
    public static void ensureCoreAllowed() {
        if (!Conf.on(SystemConfig.get().flags, Conf.F_NET)) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastAllowAt != 0 && now - lastAllowAt < 5 * 60 * 1000L) {
            return;
        }
        int[] uids = Protected.coreUidArray();
        if (uids.length == 0) {
            return;
        }
        try {
            Object svc = networkService();
            if (svc == null) {
                lastError = "network_management 未就绪";
                return;
            }
            Class<?> iface = Class.forName("android.os.INetworkManagementService");
            Method setRule = iface.getMethod("setFirewallUidRule",
                    int.class, int.class, int.class);
            int ok = 0;
            for (int uid : uids) {
                try {
                    setRule.invoke(svc, CHAIN_DOZABLE, uid, RULE_ALLOW);
                    ok++;
                } catch (Throwable t) {
                    lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                }
            }
            lastAllowAt = now;
            if (ok > 0) {
                // 成功就把旧错误清掉，否则状态页会一直挂着“network_management 未就绪”。
                if (ok == uids.length) {
                    lastError = "";
                }
                DevLog.i("firewall ensure: chain1 allow " + ok + "/" + uids.length + " core uid");
            } else {
                DevLog.w("firewall ensure failed: " + lastError);
            }
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            DevLog.w("firewall ensure failed: " + lastError);
        }
    }

    private static Object networkService() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method getService = sm.getMethod("getService", String.class);
            IBinder binder = (IBinder) getService.invoke(null, "network_management");
            if (binder == null) {
                return null;
            }
            Class<?> stub = Class.forName("android.os.INetworkManagementService$Stub");
            Method asInterface = stub.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, binder);
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            return null;
        }
    }

    public static String describe() {
        if (!hooked) {
            return "未接管" + (lastError.length() == 0 ? "" : "（" + lastError + "）");
        }
        return "chain1 core UID 已接管"
                + (lastError.length() == 0 ? "" : " · " + lastError);
    }
}
