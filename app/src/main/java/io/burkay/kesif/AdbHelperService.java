package io.burkay.kesif;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * Ayri surecte (:adb) calisan ADB bekcisi.
 *
 * Onemli: ana surec oldurulunce ayni surecteki bir thread de olur; bu yuzden
 * "olunce yeniden baslat" ancak ayri surecte anlamlidir. Bu servis ADB baglantisini
 * korur ve ana surec (io.burkay.kesif) yoksa MainActivity'yi yeniden baslatir.
 * 10 dakikada en fazla 6 deneme.
 */
public class AdbHelperService extends Service {

    private static final String CHAN = "adbhelper";
    private static final int NOTI = 8;
    private volatile boolean loopRun = false;

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, AdbHelperService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTI, buildNotification());
        startLoop();
        return START_STICKY;
    }

    private synchronized void startLoop() {
        if (loopRun) return;
        loopRun = true;
        final Context app = getApplicationContext();
        Thread t = new Thread(() -> {
            int attempts = 0;
            long windowStart = System.currentTimeMillis();
            // Ust uste basarisizlikta geri cekilme: 45sn -> 2dk -> 5dk -> 15dk.
            // Bunu yapmazsak bekci her turda tarama yapar ve kilitleri tutar.
            int consecFails = 0;
            long retryAfter = 0;
            boolean wasConnected = false;
            while (true) {
                try {
                    Thread.sleep(45000);
                } catch (InterruptedException e) {
                    break;
                }
                if (System.currentTimeMillis() < retryAfter) continue;
                // Aracta "ADB'ye izin ver" penceresi her denemede acilir; onay
                // beklenmeye basladiysa kullanici menuden yeniden baglanana kadar
                // arka planda deneme yapma (aracin uyarisini tekrarlamamak icin).
                if (AdbHelper.onHold(app)) continue;
                try {
                    AdbClient cl = AdbHelper.conn(app);
                    if (cl == null) {
                        wasConnected = false;
                        consecFails++;
                        long cool = 90000L * (1L << Math.min(consecFails - 1, 4));
                        retryAfter = System.currentTimeMillis() + Math.min(cool, 900000L);
                        continue;
                    }
                    consecFails = 0;
                    retryAfter = 0;
                    // Baglanti yeni kurulduysa uyku engellemeyi kendiliginden ac
                    // (kullanici ayni surecte kapatirsa tekrar zorla acilmaz).
                    if (!wasConnected) {
                        wasConnected = true;
                        try {
                            KeepAwake.autoEnable(app);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (System.currentTimeMillis() - windowStart > 600000L) {
                        windowStart = System.currentTimeMillis();
                        attempts = 0;
                        // Her 10 dk penceresinde erisilebilirlik + pil muafiyetini tazele
                        // (sistem ayarlari sifirlanmissa geri gelir).
                        AdbHelper.enforceKeepAlive(cl);
                    }
                    if (!AdbHelper.mainRunning(cl) && attempts < 6) {
                        attempts++;
                        AdbHelper.startApp(app);
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "adb-watcher");
        t.setDaemon(true);
        t.start();
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHAN, "Nobetci ADB yardimci", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
        Intent i = new Intent(this, MainActivity.class);
        int flag = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, flag);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHAN)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Nobetci ADB yardimci")
                .setContentText("Uygulama bekcisi calisiyor")
                .setOngoing(true)
                .setContentIntent(pi);
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
