package com.honorfcm.fix;

/** 模块与系统框架两侧共用的常量 / 位开关 / FCM 判定。 */
public final class Conf {

    public static final String MODULE_PKG = "com.honorfcm.fix";
    public static final String TAG = "HonorFcmFix";

    // 模块 App <-> system_server 的两条消息
    public static final String ACTION_CONFIG = "com.honorfcm.fix.action.CONFIG";
    public static final String ACTION_STATUS_REQ = "com.honorfcm.fix.action.STATUS_REQ";
    public static final String ACTION_PROBE = "com.honorfcm.fix.action.PROBE";   // 手动探测 mtalk
    public static final String ACTION_NET_SWITCH_REQUEST = "com.honorfcm.fix.action.NET_SWITCH_REQUEST";
    public static final String ACTION_WAKE = "com.honorfcm.fix.action.WAKE";     // 长连接缺失时的定时唤醒
    public static final String ACTION_STATUS = "com.honorfcm.fix.action.STATUS";

    public static final String EXTRA_ALLOW = "allow";       // ArrayList<String>
    public static final String EXTRA_AUTO = "auto";         // boolean
    public static final String EXTRA_FLAGS = "flags";       // int
    public static final String EXTRA_NET_KIND = "net_kind"; // String: wifi / data
    public static final String EXTRA_WAKE_TOKEN = "wake_token"; // String：只接受本进程生成的定时唤醒

    /** 只给 system_server 用的签名级权限：第三方 App 不能伪造切网请求。 */
    public static final String PERM_NET_SWITCH = "com.honorfcm.fix.permission.NET_SWITCH";

    public static final String EXTRA_REPORT = "report";     // String（多行）
    public static final String EXTRA_VERSION = "version";   // String
    public static final String EXTRA_DIAG = "diagnostic";   // boolean：完整诊断（含最近 200 行日志）
    public static final String EXTRA_HISTORY = "history";   // String：最近 FCM 广播记录的 JSON

    // 功能位
    public static final int F_BROADCAST = 1;          // FCM 广播放行到 stopped 应用
    public static final int F_WAKELOCK = 1 << 2;      // 不掐 GMS/GSF 的 wakelock
    public static final int F_KEEPALIVE = 1 << 3;     // 强制 Google keep-alive
    public static final int F_ALARM = 1 << 4;         // 不放缓 GMS 的闹钟
    public static final int F_GOOGLE = 1 << 5;        // 让系统认为 Google 可达（关掉会恢复 Honor 的降级）
    public static final int F_NET = 1 << 7;           // 不让系统把 GMS 判成禁止联网 / 后台数据受限
    public static final int F_WATCH = 1 << 9;         // FCM 链路看门狗：定期探测 mtalk 可达性（只记录）
    public static final int F_WATCH_FIX = 1 << 10;    // 看门狗异常时自动恢复：失败切网 / 长连接缺失先保活再切网（默认关）
    /**
     * 实验性冻结保护：只跳过 PGManagerService 冻结批次里 com.google.android.gms 的冻结项。
     *
     * <p>默认关闭。历史上大范围拦截冻结会让荣耀冻结状态机失稳，所以这里仅作为可回退的实验开关，
     * 不碰 Process.setProcessFrozen、不碰 HnFreezerController，也不保护 GSF / Play 商店。
     */
    public static final int F_FREEZE = 1 << 11;
    /**
     * 默认全开这七项。
     *
     * <p>历史上那些大范围冻结拦截（1.0.2–1.0.9 的 Process.setProcessFrozen hook、曾经的服务启动拦截）
     * 都已移除：实机证明它们会让荣耀冻结状态机失稳（输入法调不出、相册/微信分身无响应）。
     * 这里只保留不碰冻结状态机的策略项；F_WATCH_FIX 与 F_FREEZE 默认关，需要用户自己打开。
     */
    public static final int F_DEFAULT = F_BROADCAST | F_WAKELOCK | F_KEEPALIVE
            | F_ALARM | F_GOOGLE | F_NET | F_WATCH;
    public static final int F_ALL = F_DEFAULT | F_WATCH_FIX | F_FREEZE;

    /** 模块 App 的只读配置 provider（system_server 直接拉，不靠广播鉴权）。 */
    public static final String PROVIDER_URI = "content://com.honorfcm.fix.config/config";

    /** 国行 MagicOS 上需要一直保持可用的 Google 核心包（按重要性排序）。 */
    public static final String[] GMS_CORE = {
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.android.vending",
            "com.google.android.gsf.login",
            "com.google.android.backuptransport",
            "com.google.android.configupdater",
            "com.google.android.syncadapters.contacts",
            "com.google.android.syncadapters.calendar",
            "com.google.android.partnersetup",
            "com.google.android.ext.shared",
            "com.google.android.ext.services",
    };

    /** GMS 投递 FCM 用的广播 action（应用侧注册的 action 也以它为后缀）。 */
    public static final String FCM_RECEIVE = "com.google.android.c2dm.intent.RECEIVE";

    /** system_server 侧持久化配置（system_server 自己能读写，App 通过广播更新）。 */
    public static final String SYS_CONF = "/data/system/honor_fcmfix.conf";

    private Conf() {
    }

    public static boolean on(int flags, int bit) {
        return (flags & bit) != 0;
    }

    /** 与 fcmfix 一致的判定：兼容 com.google.android.c2dm.intent.RECEIVE 与 <pkg>.android.c2dm.intent.RECEIVE。 */
    public static boolean isFcmAction(String action) {
        if (action == null) {
            return false;
        }
        return action.endsWith(".android.c2dm.intent.RECEIVE")
                || "com.google.firebase.MESSAGING_EVENT".equals(action)
                || "com.google.firebase.INSTANCE_ID_EVENT".equals(action);
    }

    public static boolean isFcmIntent(android.content.Intent intent) {
        return intent != null && isFcmAction(intent.getAction());
    }

    /** 广播的目标包：优先显式组件，其次 setPackage。 */
    public static String targetPackage(android.content.Intent intent) {
        if (intent == null) {
            return null;
        }
        if (intent.getComponent() != null) {
            return intent.getComponent().getPackageName();
        }
        return intent.getPackage();
    }
}
