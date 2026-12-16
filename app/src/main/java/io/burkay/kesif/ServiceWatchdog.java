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
                if (!p.getBoolean("aku_guard", true)) {
                    // Aku korumasi ayarlardan kapatildi: bekleme durumunu temizle ve baslat.
                    if (p.getBoolean("aku_low", false)) p.edit().putBoolean("aku_low", false).apply();
                    SentinelService.start(c);
                } else if (p.getBoolean("aku_low", false)) {
                    // Aku korumasi: voltaj hala dusukse baslatma; duzeldiyse devam et.
                    double v = Vehicle.auxVolt(c);
                    if (v > 0 && v < SentinelService.AKU_RESUME_V) {
                        // hala dusuk: bekleme durumunda kal
                    } else {
                        p.edit().putBoolean("aku_low", false).apply();
                        SentinelService.start(c);
                    }
                } else {
                    SentinelService.start(c);
                }
            }
            if (p.getBoolean("adb_helper", false)) {
                AdbHelperService.start(c);
            }
        } catch (Throwable ignored) {
        }
    }
}
