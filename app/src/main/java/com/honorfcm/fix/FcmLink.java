package com.honorfcm.fix;

import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.FileReader;
import java.net.InetAddress;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * FCM 长连接状态：直接看内核里的 TCP 表，统计 GMS 到 mtalk 的 ESTABLISHED 连接。
 *
 * <p>为什么值得做：{@link Watchdog} 的 TCP 探测只能证明「这台机器现在能连上 mtalk」，
 * 但 GMS 的长连接可能早就断了（一个临时探测会新建一条连接，看着通，实际推送还是不来）。
 * /proc/net/tcp 里能看到真正属于 GMS uid 的已建立连接，这才是「FCM 连接在不在」的直接证据。
 *
 * <p>端口口径：
 * <ul>
 *   <li>5228/5229/5230 是 FCM 的主/备端口，直接统计；</li>
 *   <li>443 是受限网络下常见的 HTTPS 回退端口，但 GMS 的普通 Gmail/HTTPS 连接也走 443，
 *       所以必须把远端地址和 GCM 域名（mtalk/alt1~alt8）的解析结果比对，不能只按端口统计。</li>
 * </ul>
 *
 * <p>读不到（SELinux / 新内核隐藏）不算错误，只降级成「未知」，绝不影响探测本身。
 */
public final class FcmLink {

    /**
     * GCM/FCM 的正式域名和备用域名。GCM Diagnostics 里实际显示过
     * alt2 / alt5 / alt7 这类备用端点；443 回退必须同时认这些地址，
     * 否则会把备用端点上的长连接误判成「未发现」。
     */
    private static final String[] GCM_HOSTS = {
            "mtalk.google.com",
            "alt1-mtalk.google.com",
            "alt2-mtalk.google.com",
            "alt3-mtalk.google.com",
            "alt4-mtalk.google.com",
            "alt5-mtalk.google.com",
            "alt6-mtalk.google.com",
            "alt7-mtalk.google.com",
            "alt8-mtalk.google.com"
    };
    /** GCM/FCM 主端口；443 单独按 GCM 远端地址匹配。 */
    private static final int[] GCM_PORTS = {5228, 5229, 5230};
    private static final String[] TABLES = {"/proc/net/tcp", "/proc/net/tcp6"};
    private static final long ADDRESS_TTL_MS = 10 * 60 * 1000L;
    private static final Object ADDRESS_LOCK = new Object();

    private static volatile Set<String> mtalkAddresses = new HashSet<>();
    private static volatile long mtalkAddressesAt;

    public static final class State {
        public int established;
        public int gmsOwned;
        /** GMS 持有的全部 ESTABLISHED（不分端口），用来区分“没连接”和“连接在别的端口上”。 */
        public int gmsAll;
        /** GMS 持有的 ESTABLISHED 远端端口分布，只保留前几个，避免诊断行太长。 */
        public final java.util.LinkedHashMap<Integer, Integer> gmsPorts =
                new java.util.LinkedHashMap<>();
        /** 其中由 GMS 沙箱 uid（12810320）持有的条数。 */
        public int gmsSandbox;
        public int gmsUid = -1;
        public int via443;
        /**
         * GMS 持有的 443 连接里，远端 IP 没命中 mtalk 地址表的条数。
         *
         * <p>443 回退要靠 DNS 解析 mtalk 地址表，VPN 下解析失败时表是空的，
         * 这些连接就一条都不计入 —— 于是「明明连着」被当成「没连」，
         * 进而触发切网甚至杀 GMS。这里单独计数，供恢复逻辑降级判断。
         */
        public int gms443;
        public boolean readable;
        public String error = "";

        public String text() {
            if (!readable) {
                return "读不到 /proc/net（" + error + "），只能看探测结果";
            }
            if (established == 0) {
                String base = "未发现 GMS↔GCM 长连接";
                if (gmsAll > 0) {
                    base += "（GMS 其他 ESTABLISHED " + gmsAll + " 条：" + portsText() + "）";
                }
                return base;
            }
            String base;
            if (gmsUid <= 0) {
                base = established + " 条 ESTABLISHED（GMS uid 未知，未按 uid 过滤）";
            } else {
                base = established + " 条 ESTABLISHED（GMS 持有 " + gmsOwned + " 条）";
                if (gmsSandbox > 0) {
                    base += "，其中沙箱 12810320 持有 " + gmsSandbox + " 条";
                }
            }
            if (via443 > 0) {
                base += "，含 443 回退 " + via443 + " 条";
            }
            if (gms443 > 0) {
                base += "，另有 " + gms443 + " 条 443 未验证";
            }
            return base;
        }

        public String portsText() {
            StringBuilder sb = new StringBuilder();
            for (java.util.Map.Entry<Integer, Integer> e : gmsPorts.entrySet()) {
                if (sb.length() > 0) {
                    sb.append(" / ");
                }
                sb.append(e.getKey()).append('×').append(e.getValue());
            }
            return sb.length() == 0 ? "端口未知" : sb.toString();
        }
    }

    private FcmLink() {
    }

    public static State scan() {
        State s = new State();
        ensureMtalkAddresses();
        int gmsUid = Protected.gmsUid();
        s.gmsUid = gmsUid;
        for (String table : TABLES) {
            try {
                count(table, gmsUid, s);
                s.readable = true;
            } catch (Throwable t) {
                if (!s.readable) {
                    s.error = t.getClass().getSimpleName()
                            + (t.getMessage() == null ? "" : (" " + t.getMessage()));
                }
            }
        }
        return s;
    }

    private static void count(String path, int gmsUid, State s) throws Throwable {
        boolean ipv6 = path.endsWith("tcp6");
        BufferedReader r = new BufferedReader(new FileReader(path));
        try {
            String line = r.readLine();  // 表头
            while ((line = r.readLine()) != null) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 4) {
                    continue;
                }
                if (!"01".equals(f[3])) {      // 01 = TCP_ESTABLISHED
                    continue;
                }
                int colon = f[2].lastIndexOf(':');
                if (colon <= 0) {
                    continue;
                }
                int port;
                try {
                    port = Integer.parseInt(f[2].substring(colon + 1), 16);
                } catch (NumberFormatException e) {
                    continue;
                }
                boolean gcmPort = isGcmPort(port);
                int ownerUid = -1;
                if (gmsUid > 0 && f.length > 7) {
                    try {
                        ownerUid = Integer.parseInt(f[7]);
                    } catch (NumberFormatException ignored) {
                        ownerUid = -1;
                    }
                }
                // 注意：GMS 还有一个沙箱进程，uid 是 12810320（base = 10320）。
                // 只按 == gmsUid 过滤会漏掉它的 socket —— 之前整夜「GMS 0 条连接」
                // 很可能就是这么来的。这里按 baseUid 归一化后再比。
                boolean mine = ownerUid > 0
                        && (ownerUid == gmsUid || Protected.baseUid(ownerUid) == gmsUid);
                if (mine && ownerUid != gmsUid) {
                    s.gmsSandbox++;
                }
                if (mine) {
                    // 先记 GMS 的全部连接：万一连接落在非 5228/5229/5230/443 的端口，
                    // 也能在诊断里看到「不是没连、而是没被计入」。
                    s.gmsAll++;
                    if (s.gmsPorts.size() < 4 || s.gmsPorts.containsKey(port)) {
                        Integer c = s.gmsPorts.get(port);
                        s.gmsPorts.put(port, c == null ? 1 : c + 1);
                    }
                }
                boolean mtalk443 = false;
                boolean otherPort = false;
                if (!gcmPort) {
                    if (port != 443) {
                        otherPort = true;
                    } else {
                        InetAddress remote = parseAddress(f[2].substring(0, colon), ipv6);
                        mtalk443 = remote != null && isMtalkAddress(remote);
                        if (!mtalk443 && mine) {
                            // 443 但 IP 没在 mtalk 表里：可能是地址表为空（VPN 下 DNS 解析失败），
                            // 也可能是普通 HTTPS。单独计，别让它直接变成“没连”。
                            s.gms443++;
                        }
                    }
                }
                if (otherPort) {
                    continue;
                }
                if (!gcmPort && !mtalk443) {
                    // 443 未验证：不计入 established（保持原判定口径），只进 gms443 存疑计数
                    continue;
                }
                s.established++;
                if (mtalk443) {
                    s.via443++;
                }
                if (mine) {
                    s.gmsOwned++;
                }
            }
        } finally {
            try {
                r.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isGcmPort(int port) {
        for (int p : GCM_PORTS) {
            if (p == port) {
                return true;
            }
        }
        return false;
    }

    /**
     * mtalk 的 443 回退连接必须匹配远端地址，避免把普通 Gmail HTTPS 连接误算成长连接。
     *
     * <p>DNS 结果缓存 10 分钟；解析失败时保留上一次结果，不让网络抖动把 443 检测打回零。
     */
    private static void ensureMtalkAddresses() {
        long now = SystemClock.elapsedRealtime();
        if (!mtalkAddresses.isEmpty() && now - mtalkAddressesAt < ADDRESS_TTL_MS) {
            return;
        }
        synchronized (ADDRESS_LOCK) {
            if (!mtalkAddresses.isEmpty() && now - mtalkAddressesAt < ADDRESS_TTL_MS) {
                return;
            }
            try {
                Set<String> next = new HashSet<>();
                for (String host : GCM_HOSTS) {
                    try {
                        InetAddress[] all = Dns.allByName(host);
                        for (InetAddress a : all) {
                            if (a != null) {
                                next.add(hostKey(a));
                            }
                        }
                    } catch (Throwable ignored) {
                        // 某个备用域名解析失败不影响其它域名。
                    }
                }
                if (!next.isEmpty()) {
                    mtalkAddresses = next;
                }
                // 不论成功失败都记一次时间：DNS 被墙/断网时不要每轮扫描都重新解析，
                // 否则 6 个域名 × 每次最长 4 秒，会把看门狗拖成几十秒起步。
                mtalkAddressesAt = now;
            } catch (Throwable ignored) {
                // 解析失败就保留旧缓存；没有旧缓存时 443 会暂时按未知处理。
            }
        }
    }

    private static boolean isMtalkAddress(InetAddress remote) {
        Set<String> addresses = mtalkAddresses;
        return !addresses.isEmpty() && addresses.contains(hostKey(remote));
    }

    private static String hostKey(InetAddress address) {
        String host = address.getHostAddress();
        int scope = host.indexOf('%');
        if (scope >= 0) {
            host = host.substring(0, scope);
        }
        return host.toLowerCase(Locale.US);
    }

    /**
     * 解析 /proc/net/tcp{,6} 的地址字段。Linux 每 32 位按本机序打印，
     * 所以每个 4 字节块要按小端还原；tcp6 的 IPv4-mapped 地址再转回 4 字节。
     */
    private static InetAddress parseAddress(String hex, boolean ipv6) {
        try {
            if (!ipv6) {
                if (hex.length() != 8) {
                    return null;
                }
                int v = Integer.parseUnsignedInt(hex, 16);
                byte[] raw = new byte[]{
                        (byte) (v & 0xff),
                        (byte) ((v >>> 8) & 0xff),
                        (byte) ((v >>> 16) & 0xff),
                        (byte) ((v >>> 24) & 0xff)
                };
                return InetAddress.getByAddress(raw);
            }
            if (hex.length() != 32) {
                return null;
            }
            byte[] raw = new byte[16];
            for (int i = 0; i < 4; i++) {
                int v = (int) Long.parseLong(hex.substring(i * 8, (i + 1) * 8), 16);
                raw[i * 4] = (byte) (v & 0xff);
                raw[i * 4 + 1] = (byte) ((v >>> 8) & 0xff);
                raw[i * 4 + 2] = (byte) ((v >>> 16) & 0xff);
                raw[i * 4 + 3] = (byte) ((v >>> 24) & 0xff);
            }
            if (isV4Mapped(raw)) {
                byte[] v4 = new byte[]{raw[12], raw[13], raw[14], raw[15]};
                return InetAddress.getByAddress(v4);
            }
            return InetAddress.getByAddress(raw);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isV4Mapped(byte[] raw) {
        if (raw.length != 16) {
            return false;
        }
        for (int i = 0; i < 10; i++) {
            if (raw[i] != 0) {
                return false;
            }
        }
        return raw[10] == (byte) 0xff && raw[11] == (byte) 0xff;
    }
}
