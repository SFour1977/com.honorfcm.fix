package com.honorfcm.fix;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 不让系统把 GMS 判成「禁止联网 / 后台数据受限」。
 *
 * <p>FCM 长连接断掉不一定是因为进程被冻：{@code NetworkPolicyManagerService} 的
 * {@code isUidNetworkingBlocked(uid, metered)} 一旦对 GMS 返回 true，ConnectivityService 会把
 * 它的网络请求直接判失败，socket 被拆、心跳发不出去。国行策略 / 流量管理都可能把它标成受限。
 *
 * <p>只对 GMS/GSF/Play 核心 uid 返回 false（不拦），其它应用完全走原逻辑。
 */
public final class NetHooks {

    private NetHooks() {
    }

    public static void install(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.server.net.NetworkPolicyManagerService", cl);
        if (cls == null) {
            Status.hookMiss("net@NPMS", "NetworkPolicyManagerService 不存在");
            return;
        }
        int hooked = 0;
        hooked += hookBool(cls, "isUidNetworkingBlocked", new Class<?>[]{int.class, boolean.class});
        hooked += hookBool(cls, "isUidRestrictedOnMeteredNetworks", new Class<?>[]{int.class});
        if (hooked > 0) {
            Status.hookOk("net@NPMS(" + hooked + ")");
        } else {
            Status.hookMiss("net@NPMS", "没有可挂的方法");
        }
    }

    private static int hookBool(Class<?> cls, String name, final Class<?>[] params) {
        Method m = XposedHelpers.findMethodExactIfExists(cls, name, (Object[]) params);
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
                        if (param.args.length == 0 || !(param.args[0] instanceof Integer)) {
                            return;
                        }
                        int uid = (Integer) param.args[0];
                        if (Protected.isCoreUid(uid)) {
                            param.setResult(false);
                            Status.countNet();
                            DevLog.event("net", "allow network for uid=" + uid);
                        }
                    } catch (Throwable t) {
                        DevLog.e("net hook error (allow original)", t);
                    }
                }
            });
            DevLog.i("hooked NPMS#" + name + " params=" + java.util.Arrays.toString(params));
            return 1;
        } catch (Throwable t) {
            DevLog.e("hook NPMS#" + name + " failed", t);
            return 0;
        }
    }
}
