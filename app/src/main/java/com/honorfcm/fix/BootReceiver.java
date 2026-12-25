package com.honorfcm.fix;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机后把上次的配置重新推给 system_server（system_server 自己也会从 /data/system 读）。 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            AppConfig.send(context);
        } catch (Throwable ignored) {
        }
    }
}
