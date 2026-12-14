package io.burkay.kesif;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Servisler oldurulurse yeniden baslatir (watchdog). */
public class ServiceWatchdog extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        restart(context);
    }

    public static void restart(Context c) {
        try {
            WatchdogReceiver.schedule(c);
        } catch (Throwable ignored) {
        }
        try {
            KeepAliveService.start(c);
        } catch (Throwable ignored) {
        }
        try {
            SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            if (p.getBoolean(SentinelService.PREF_AUTO, false)) {
                SentinelService.start(c);
            }
            if (p.getBoolean("adb_helper", false)) {
                AdbHelperService.start(c);
            }
        } catch (Throwable ignored) {
        }
    }
}
