package com.honorfcm.fix;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 扫描声明了 FCM 接收组件（广播 / FirebaseMessagingService）的应用。 */
public final class FcmScan {

    private static volatile boolean warnedNoPm;

    private FcmScan() {
    }

    public static Set<String> packages(Context ctx) {
        Set<String> out = new LinkedHashSet<>();
        if (ctx == null) {
            return out;
        }
        PackageManager pm = ctx.getPackageManager();
        if (pm == null) {
            if (!warnedNoPm) {
                warnedNoPm = true;
                DevLog.w("PackageManager 还是 null，跳过自动扫描（稍后重试）");
            }
            return out;
        }
        try {
            List<ResolveInfo> receivers = pm.queryBroadcastReceivers(
                    new Intent(Conf.FCM_RECEIVE), PackageManager.MATCH_ALL);
            if (receivers != null) {
                for (ResolveInfo ri : receivers) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        out.add(ri.activityInfo.packageName);
                    }
                }
            }
        } catch (Throwable t) {
            DevLog.w("queryBroadcastReceivers failed: " + t);
        }
        try {
            List<ResolveInfo> services = pm.queryIntentServices(
                    new Intent("com.google.firebase.MESSAGING_EVENT"), PackageManager.MATCH_ALL);
            if (services != null) {
                for (ResolveInfo ri : services) {
                    if (ri.serviceInfo != null && ri.serviceInfo.packageName != null) {
                        out.add(ri.serviceInfo.packageName);
                    }
                }
            }
        } catch (Throwable t) {
            DevLog.w("queryIntentServices failed: " + t);
        }
        out.remove("android");
        out.remove(Conf.MODULE_PKG);
        return out;
    }
}
