package com.honorfcm.fix;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Binder;
import android.os.Process;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 拦住 HAware 的 SleepClean 对 GMS/GSF 的 force-stop。
 *
 * <p>SleepClean 走 ActivityManagerService.forceStopPackageAsUser；force-stop 会把进程
 * 标成 stopped 并撤销已有通知，所以只在调用方确实是 com.hihonor.powergenie 时跳过。
 * 用户自己在设置里 force-stop、系统升级、崩溃恢复等其它调用方不受影响。
 * Gmail 不做特殊保护，跟普通 FCM 应用走同一套逻辑。
 */
public final class GmsGuard {

    private static final String GMS = "com.google.android.gms";
    private static final String GSF = "com.google.android.gsf";
    private static final String HAWARE = "com.hihonor.powergenie";

    private static volatile boolean hooked;

    private GmsGuard() {
    }

    public static void install(ClassLoader cl) {
        Class<?> ams = XposedHelpers.findClassIfExists(
                "com.android.server.am.ActivityManagerService", cl);
        if (ams == null) {
            Status.hookMiss("haware@forceStop", "ActivityManagerService 不存在");
            return;
        }
        int count = 0;
        for (final Method m : ams.getDeclaredMethods()) {
            String name = m.getName();
            if (!"forceStopPackageAsUser".equals(name) && !"forceStopPackage".equals(name)) {
                continue;
            }
            if (m.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length < 2 || ps[0] != String.class || ps[1] != int.class) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (!Conf.on(SystemConfig.get().flags, Conf.F_KEEPALIVE)) {
                                return;
                            }
                            if (param.args.length < 2 || !(param.args[0] instanceof String)) {
                                return;
                            }
                            String pkg = (String) param.args[0];
                            if (!GMS.equals(pkg) && !GSF.equals(pkg)) {
                                return;
                            }
                            int callerPid = Binder.getCallingPid();
                            if (callerPid <= 0 || callerPid == Process.myPid()) {
                                return;
                            }
                            if (!isHawareCaller(callerPid)) {
                                return;
                            }
                            param.setResult(null);
                            Status.countHawareGuard();
                            DevLog.w("GmsGuard: block HAware force-stop " + pkg
                                    + " caller=" + callerPid);
                        } catch (Throwable t) {
                            DevLog.e("GmsGuard hook error (allow original)", t);
                        }
                    }
                });
                count++;
            } catch (Throwable t) {
                DevLog.e("GmsGuard hook " + name + " failed", t);
            }
        }
        hooked = count > 0;
        if (hooked) {
            Status.hookOk("haware@forceStop");
            DevLog.i("GmsGuard: hooked " + count + " force-stop entry（GMS/GSF）");
        } else {
            Status.hookMiss("haware@forceStop", "没有找到 force-stop 方法");
            DevLog.w("GmsGuard: 没有找到 force-stop 方法");
        }
    }

    private static boolean isHawareCaller(int pid) {
        String cmdline = readCmdline(pid);
        if (cmdline != null && cmdline.contains(HAWARE)) {
            return true;
        }
        // /proc 读不到时退回 AMS 的进程名；只在 force-stop 时调用，开销可接受。
        try {
            Context c = Ctx.get();
            if (c != null) {
                ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    List<ActivityManager.RunningAppProcessInfo> ps = am.getRunningAppProcesses();
                    if (ps != null) {
                        for (ActivityManager.RunningAppProcessInfo p : ps) {
                            if (p.pid == pid && p.processName != null
                                    && p.processName.contains(HAWARE)) {
                                return true;
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            DevLog.w("GmsGuard: caller lookup failed pid=" + pid + ": " + t);
        }
        return false;
    }

    private static String readCmdline(int pid) {
        FileInputStream in = null;
        try {
            File f = new File("/proc/" + pid + "/cmdline");
            if (!f.exists()) {
                return null;
            }
            in = new FileInputStream(f);
            byte[] buf = new byte[512];
            int n = in.read(buf);
            if (n <= 0) {
                return null;
            }
            String s = new String(buf, 0, n, "UTF-8");
            return s.replace('\0', ' ').trim();
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static String describe() {
        return hooked ? "HAware force-stop GMS/GSF 已拦截" : "未接管";
    }
}

