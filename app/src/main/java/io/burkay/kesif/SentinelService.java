package io.burkay.kesif;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.graphics.SurfaceTexture;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Park nobeti: arac kapali/ekran kapali iken ekransiz (encoder yuzeyi) surekli
 * kayit. Segmentler halinde SD karta yazar; 16 GB dolunca en eski silinir.
 * stopWithTask=false + START_STICKY ile uygulama kapansa da yasar.
 */
public class SentinelService extends Service {

    public static final String CHAN = "park";
    public static final String PREF_AUTO = "park_auto";
    private static final long SEG_MS = 60_000L; // her dosya 60 sn
    private static final int W = 640;
    private static final int H = 360;
    private static final int FPS = 8;
    private static final int BITRATE = 1_500_000;

    private volatile boolean running = false;
    private Thread worker;
    private PowerManager.WakeLock lock;

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, SentinelService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void stop(Context c) {
        try {
            c.stopService(new Intent(c, SentinelService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "burkay:park");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(8, buildNotification());
        getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putBoolean(PREF_AUTO, true).apply();
        if (!running) {
            running = true;
            worker = new Thread(this::loop, "park-loop");
            worker.setDaemon(true);
            worker.start();
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(new Intent(this, SentinelService.class));
            else startService(new Intent(this, SentinelService.class));
        } catch (Throwable ignored) {
        }
        super.onTaskRemoved(rootIntent);
    }

    private void loop() {
        log("loop basladi");
        try {
            Cam.ensureOpen();
        } catch (Throwable t) {
            log("ensureOpen hata: " + t);
        }
        String[] cams = {"Arka", "Sol", "Sag", "On"}; // avm kanal 1..4
        while (running) {
            try {
                boolean awake = Mcu.ensureAwake(this);
                boolean open = Cam.ensureOpen();
                log("tur: awake=" + awake + " avmAcik=" + open + " mcu=" + Mcu.read(this)
                        + " (" + Mcu.available(this) + ")");
                if (!open) {
                    Thread.sleep(3000);
                    continue;
                }
                File dir = Store.sub(this, "park");
                long segStart = System.currentTimeMillis();
                String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(segStart));
                SurfaceRecorder[] recs = new SurfaceRecorder[cams.length];
                boolean bound = false;
                for (int ch = 1; ch <= cams.length; ch++) {
                    try {
                        File f = new File(dir, "park_" + cams[ch - 1] + "_" + stamp + ".mp4");
                        SurfaceRecorder r = new SurfaceRecorder(f, W, H, FPS, BITRATE);
                        SurfaceTexture st = r.start();
                        if (st == null) {
                            log("kanal " + ch + " encoder baslamadi");
                            continue;
                        }
                        boolean ok = Cam.avm().addTexture(st, ch);
                        log("kanal " + ch + " addTexture=" + ok);
                        if (ok) {
                            recs[ch - 1] = r;
                            bound = true;
                        } else {
                            r.stop();
                        }
                    } catch (Throwable t) {
                        log("kanal " + ch + " hata: " + t);
                    }
                }
                if (bound) {
                    boolean p = Cam.avm().startPreview();
                    log("startPreview=" + p);
                }
                while (running && (System.currentTimeMillis() - segStart) < SEG_MS) {
                    try {
                        Mcu.ensureAwake(this);
                        Thread.sleep(400);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                for (int i = 0; i < recs.length; i++) {
                    if (recs[i] != null) recs[i].stop();
                }
                StringBuilder sizes = new StringBuilder("boyutlar:");
                for (int ch = 1; ch <= cams.length; ch++) {
                    File f = new File(dir, "park_" + cams[ch - 1] + "_" + stamp + ".mp4");
                    sizes.append(' ').append(cams[ch - 1]).append('=')
                            .append(f.exists() ? (f.length() / 1024) + "KB" : "yok");
                }
                log(sizes.toString());
                Store.trim(dir);
                log("segment bitti");
            } catch (Throwable t) {
                log("tur hata: " + t);
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    private void log(String s) {
        try {
            File dir = Store.sub(this, "park");
            File f = new File(dir, "log.txt");
            if (f.length() > 256 * 1024) f.delete();
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, true);
            String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date())
                    + "  " + s + "\n";
            fos.write(line.getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
        try {
            android.util.Log.d("Sentinel", s);
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHAN, "Park nobeti", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent i = new Intent(this, MainActivity.class);
        int flag = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, flag);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHAN)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Park nobeti kayit aliyor")
                .setContentText("Arac kapali olsa da kameralar kayitta")
                .setOngoing(true)
                .setContentIntent(pi);
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putBoolean(PREF_AUTO, false).apply();
        if (worker != null) {
            try {
                worker.join(1500);
            } catch (InterruptedException ignored) {
            }
        }
        try {
            if (lock != null && lock.isHeld()) lock.release();
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
