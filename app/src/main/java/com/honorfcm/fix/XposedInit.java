package com.honorfcm.fix;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** LSPosed 入口：只往系统框架（system_server）里装。 */
public final class XposedInit implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (lp == null || lp.packageName == null) {
            return;
        }
        if (!"android".equals(lp.packageName)) {
            return;
        }
        try {
            SystemHooks.install(lp.classLoader);
        } catch (Throwable t) {
            DevLog.e("install failed", t);
        }
    }
}
