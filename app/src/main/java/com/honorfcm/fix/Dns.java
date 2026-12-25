package com.honorfcm.fix;

import android.net.Network;

import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.concurrent.Callable;

/**
 * 带超时的 DNS 解析。
 *
 * <p>Android 的 {@link Network#getAllByName(String)} 没有调用方超时；网络刚断开/刚切数据时，
 * 它可能卡几十秒甚至更久。看门狗线程一旦卡在 DNS 里，后面的 alt5 诊断、解冻、切网和
 * 强制重启都不会推进，状态页也会长时间停在旧结果。这里把解析放到临时 daemon 线程，
 * 主线程最多等 {@link #TIMEOUT_MS}，超时就按 DNS 失败返回，绝不拖住看门狗。
 */
public final class Dns {

    private static final long TIMEOUT_MS = 4_000L;

    private Dns() {
    }

    /** 通过指定 Network 解析，保证 DNS 走当前实际使用的网络。 */
    public static InetAddress[] allByName(final Network network, final String host) throws Throwable {
        return resolve(new Callable<InetAddress[]>() {
            @Override
            public InetAddress[] call() throws Exception {
                return network.getAllByName(host);
            }
        }, host);
    }

    /** 走系统默认 DNS。 */
    public static InetAddress[] allByName(final String host) throws Throwable {
        return resolve(new Callable<InetAddress[]>() {
            @Override
            public InetAddress[] call() throws Exception {
                return InetAddress.getAllByName(host);
            }
        }, host);
    }

    private static InetAddress[] resolve(Callable<InetAddress[]> task, final String host)
            throws Throwable {
        final InetAddress[][] result = new InetAddress[1][];
        final Throwable[] error = new Throwable[1];
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    result[0] = task.call();
                } catch (Throwable e) {
                    error[0] = e;
                }
            }
        }, "honor-fcmfix-dns");
        t.setDaemon(true);
        t.start();
        try {
            t.join(TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
        if (t.isAlive()) {
            throw new SocketTimeoutException("DNS 解析超时: " + host);
        }
        if (error[0] != null) {
            throw error[0];
        }
        return result[0];
    }
}
