package io.burkay.kesif;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

/**
 * AlarmManager tabanli gozcu (Yoldas ile ayni yontem).
 * Her 5 dakikada kendini yeniden kurar ve servisleri yeniden baslatir.
 * Boylece arac kapanip surec oldurulse bile uygulama geri gelir.
 */
public class WatchdogReceiver extends BroadcastReceiver {

    private static final long INTERVAL_MS = 5 * 60 * 1000L;
    private static final int REQ = 31;

    public static void schedule(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(c, WatchdogReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(c, REQ, i, flags);
            long at = SystemClock.elapsedRealtime() + INTERVAL_MS;
            // WAKEUP + allowWhileIdle: cihaz derin uykudayken de calisir.
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        schedule(context);
        ServiceWatchdog.restart(context);
    }
}
