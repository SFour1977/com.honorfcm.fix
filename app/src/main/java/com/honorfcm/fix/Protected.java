package com.honorfcm.fix;

import android.content.Context;
import android.content.pm.PackageManager;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 「谁受保护」：
 * <ul>
 *   <li>{@link #isCoreUid} —— GMS / GSF / Play 商店，永不免冻结（FCM 长连接就在它们身上）；</li>
 *   <li>{@link #isDeliveryTarget} —— 显式放行 + 自动扫描到的 FCM 应用，FCM 广播要能投递到；</li>
 *   <li>{@link #isFreezeProtected} —— core 永久 + 放行应用「投递窗口内」。</li>
 * </ul>
 *
 * <p>按 uid 判断（冻结 / wakelock 都是 uid 维度），包名到 uid 的映射在 refresh 时重建。
 * refresh 会在 PM 没就绪时返回 false（system_server 早期 getPackageManager() 可能是 null）。
 */
public final class Protected {

    private static volatile Set<Integer> coreUids = Collections.emptySet();
    private static volatile Set<String> deliveryPkgs = Collections.emptySet();
    private static volatile Map<String, Integer> pkgUid = Collections.emptyMap();
    private static volatile Map<Integer, String> uidPkg = Collections.emptyMap();
    private static volatile int gmsUid = -1;
    private static volatile String coreDesc = "";
    private static volatile Map<Integer, String> coreNames = Collections.emptyMap();
    private static volatile int lastLogged = -1;

    private Protected() {
    }

    public static synchronized boolean refresh(Context ctx) {
        if (ctx == null) {
            return false;
        }
        PackageManager pm;
        try {
            pm = ctx.getPackageManager();
            if (pm == null) {
                return false;
            }
            // 探针：PM 没 ready 时这里会抛 NPE / NameNotFoundException
            pm.getPackageUid("android", 0);
        } catch (Throwable t) {
            return false;
        }

        try {
            SystemConfig.Config cfg = SystemConfig.get();

            Set<Integer> cores = new HashSet<>();
            StringBuilder desc = new StringBuilder();
            Map<Integer, String> names = new HashMap<>();
            for (String p : Conf.GMS_CORE) {
                try {
                    int u = pm.getPackageUid(p, 0);
                    cores.add(u);
                    names.put(u, shortName(p));
                    if (desc.length() > 0) {
                        desc.append(" / ");
                    }
                    desc.append(u).append('=').append(shortName(p));
                } catch (Throwable ignored) {
                }
            }
            // Gmail 不额外提升为 core UID：按普通 FCM 应用处理，不享受网络/闹钟/force-stop 的特殊保护。

            Set<String> delivery = new LinkedHashSet<>(cfg.allow);
            if (cfg.auto) {
                delivery.addAll(FcmScan.packages(ctx));
            }

            Map<String, Integer> p2u = new HashMap<>();
            Map<Integer, String> u2p = new HashMap<>();
            for (String p : delivery) {
                try {
                    int uid = pm.getPackageUid(p, 0);
                    p2u.put(p, uid);
                    if (!u2p.containsKey(uid)) {
                        u2p.put(uid, p);
                    }
                } catch (Throwable ignored) {
                }
            }

            try {
                gmsUid = pm.getPackageUid("com.google.android.gms", 0);
            } catch (Throwable ignored) {
                gmsUid = -1;
            }

            coreUids = cores;
            coreDesc = desc.toString();
            coreNames = names;
            deliveryPkgs = delivery;
            pkgUid = p2u;
            uidPkg = u2p;
            if (cores.size() != lastLogged) {
                lastLogged = cores.size();
                DevLog.i("protected: core uid=" + cores.size() + " delivery pkg=" + delivery.size()
                        + " (auto=" + cfg.auto + ", allow=" + cfg.allow.size() + ", gmsUid=" + gmsUid + ")");
            }
            return true;
        } catch (Throwable t) {
            DevLog.w("refresh failed: " + t);
            return false;
        }
    }

    public static boolean isCoreUid(int uid) {
        return coreUids.contains(uid) || coreUids.contains(baseUid(uid));
    }

    /**
     * 荣耀给部分进程用了 12800000 偏移的沙箱 uid（实机日志：12810321 对应 10321）。
     * 判断核心 uid 时先归一化，否则会漏掉这些进程。
     */
    public static int baseUid(int uid) {
        if (uid >= 12800000) {
            return uid - 12800000;
        }
        return uid;
    }

    /** 核心 uid 的 uid=包名 映射，用于诊断里核对“到底冻的是谁”。 */
    public static String coreUidDesc() {
        return coreDesc;
    }

    /** 短名（gsf / gms / vending…），未知返回空串。 */
    public static String coreName(int uid) {
        String n = coreNames.get(baseUid(uid));
        return n == null ? "" : n;
    }

    /** 当前 core UID 快照；供防火墙 / Doze 白名单核对，避免直接暴露可变集合。 */
    public static int[] coreUidArray() {
        Set<Integer> snapshot = coreUids;
        int[] out = new int[snapshot.size()];
        int i = 0;
        for (Integer uid : snapshot) {
            if (uid != null) {
                out[i++] = uid;
            }
        }
        return out;
    }

    /** FCM 广播目标：显式放行 + 自动放行。 */
    public static boolean isDeliveryTarget(String pkg) {
        return pkg != null && deliveryPkgs.contains(pkg);
    }

    /**
     * 冻结保护：**只保护 GMS 核心**。
     *
     * <p>1.0.4 连放行应用的 20 秒窗口一起保护，导致 PowerGenie 反复重试冻结、系统被拖住；
     * 而且实测「只保 GMS 核心」就足够让 FCM 长连接活着（开机补投、之后持续可达）。
     * 放行应用不再享受免冻结，靠广播 flag + GMS 拉起就够了。
     */
    public static boolean isFreezeProtected(int uid) {
        return coreUids.contains(uid);
    }

    public static int uidOf(String pkg) {
        Integer uid = pkgUid.get(pkg);
        return uid == null ? -1 : uid;
    }

    public static int gmsUid() {
        return gmsUid;
    }

    /** 兼容旧调用：GMS 核心包（用于 keep-alive / 闹钟这类长期策略）。 */
    public static boolean isCorePackage(String pkg) {
        return pkg != null && Arrays.asList(Conf.GMS_CORE).contains(pkg);
    }

    public static String describe() {
        return "GMS 核心 uid " + coreUids.size() + " 个，放行包 " + deliveryPkgs.size()
                + " 个，gmsUid=" + gmsUid;
    }

    /** 去掉 com.google.android. / com.android. 前缀，只留短名。 */
    private static String shortName(String pkg) {
        if (pkg == null) {
            return "?";
        }
        String p = pkg;
        if (p.startsWith("com.google.android.")) {
            p = p.substring("com.google.android.".length());
        } else if (p.startsWith("com.android.")) {
            p = p.substring("com.android.".length());
        }
        return p;
    }
}
