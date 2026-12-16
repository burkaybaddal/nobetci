package io.burkay.kesif;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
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
    private final Bitmap[] prevSnap = new Bitmap[4];
    private volatile long lastPushMs = 0;
    private volatile long lastBeatMs = 0;
    private static volatile String fotoIstek = null;
    private android.content.BroadcastReceiver cmdRx;

    /** Ekran kapaninca oto baslatildi (KeepAliveService); ekran acilinca durur. */
    public static volatile boolean autoStartedByScreen = false;
    /** 12V aku esikleri: altinda park duraklar, duzelince watchdog devam ettirir. */
    public static final double AKU_LOW_V = 11.8;
    public static final double AKU_RESUME_V = 12.3;
    private volatile long liveUntilMs = 0;
    private volatile String liveCam = null;

    /** Telefondan anlik foto istegi (kanal adi: Arka/Sol/Sag/On). */
    public static void requestFoto(String cam) {
        fotoIstek = cam == null ? "On" : cam;
    }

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
        // Telefondan foto/rec komutlari (park nobeti aktifken)
        cmdRx = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent i) {
                if (ControlLoop.CMD_FOTO.equals(i.getAction())) {
                    requestFoto(i.getStringExtra("cam"));
                } else if (ControlLoop.CMD_REC.equals(i.getAction())) {
                    requestFoto("On"); // park modunda rec = anlik foto+video yerine foto
                } else if (ControlLoop.CMD_LIVE.equals(i.getAction())) {
                    liveCam = i.getStringExtra("cam");
                    int sec = i.getIntExtra("sec", 30);
                    liveUntilMs = System.currentTimeMillis() + sec * 1000L;
                }
            }
        };
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(ControlLoop.CMD_FOTO);
            f.addAction(ControlLoop.CMD_REC);
            f.addAction(ControlLoop.CMD_LIVE);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(cmdRx, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(cmdRx, f);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(8, buildNotification());
        getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putBoolean(PREF_AUTO, true).apply();
        WatchdogReceiver.schedule(this);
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
                // 12V aku korumasi: voltaj kritikse akuyu korumak icin kaydi duraklat.
                // Ayarlardan kapatilabilir (aku_guard); kapatilmissa bekleme durumu temizlenir.
                SharedPreferences pr = getSharedPreferences("ayar", Context.MODE_PRIVATE);
                if (pr.getBoolean("aku_guard", true)) {
                    double aku = Vehicle.auxVolt(this);
                    if (aku > 0 && aku < AKU_LOW_V) {
                        log("aku dusuk: " + String.format(Locale.US, "%.1fV", aku) + " -> park duraklatildi");
                        pr.edit().putBoolean("aku_low", true).apply();
                        warnAku(aku);
                        running = false;
                        stopSelf();
                        return;
                    }
                } else if (pr.getBoolean("aku_low", false)) {
                    pr.edit().putBoolean("aku_low", false).apply();
                }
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
                long lastRepair = System.currentTimeMillis();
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
                    try {
                        Thread.sleep(250); // kanallari kademeli bagla (bir kanal ac kalmasin)
                    } catch (InterruptedException ignored) {
                    }
                }
                if (bound) {
                    boolean p = Cam.avm().startPreview();
                    log("startPreview=" + p);
                    AppState.sentryOn = true;
                    AppState.liveCams = 4;
                    try {
                        Thread.sleep(1800);
                    } catch (InterruptedException ignored) {
                    }
                    // Her kameradan gercek (ekransiz GL) JPEG al + hareket algila
                    for (int ch = 1; ch <= cams.length; ch++) {
                        if (recs[ch - 1] == null) continue;
                        File jf = new File(dir, "tmp_motion.jpg");
                        boolean okj = recs[ch - 1].snapshot(jf, 2500);
                        log("foto " + cams[ch - 1] + "=" + okj
                                + (jf.exists() ? (" " + (jf.length() / 1024) + "KB") : ""));
                        if (okj) {
                            try {
                                checkMotion(ch, cams[ch - 1], jf, dir, stamp);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    // 5 dakikada bir canli kanit: bir kamerayi telefona gonder
                    long nowBeat = System.currentTimeMillis();
                    if (nowBeat - lastBeatMs > 300000 && recs[3] != null) {
                        lastBeatMs = nowBeat;
                        File bjf = new File(dir, "canli_" + stamp + ".jpg");
                        if (recs[3].snapshot(bjf, 2500)) {
                            log("canli " + (bjf.length() / 1024) + "KB");
                            pushPhoto(bjf, cams[3], "canli");
                        }
                    }
                }
                int motionIdx = 0;
                long lastMotionMs = 0;
                long lastMcuMs = System.currentTimeMillis();
                int liveIdx = 0;
                long lastLiveMs = 0;
                while (running && (System.currentTimeMillis() - segStart) < SEG_MS) {
                    try {
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - lastMcuMs > 10000) {
                            lastMcuMs = nowMs;
                            Mcu.ensureAwake(this);
                        }
                        String istek = fotoIstek;
                        if (istek != null) {
                            fotoIstek = null;
                            int tch = -1;
                            for (int i = 0; i < cams.length; i++) if (cams[i].equals(istek)) tch = i;
                            if (tch >= 0 && recs[tch] != null) {
                                File jf = new File(dir, "istek_" + cams[tch] + "_"
                                        + System.currentTimeMillis() + ".jpg");
                                if (recs[tch].snapshot(jf, 2500)) {
                                    log("istek foto " + cams[tch] + " " + (jf.length() / 1024) + "KB");
                                    pushPhoto(jf, cams[tch], "istek");
                                }
                            }
                        }
                        // Segment ortasinda kare almayan kanali yeniden bagla
                        if (System.currentTimeMillis() - lastRepair > 12000) {
                            lastRepair = System.currentTimeMillis();
                            boolean repaired = false;
                            for (int i = 0; i < cams.length; i++) {
                                if (recs[i] == null) continue;
                                if (recs[i].frames() >= 3) continue;
                                log("kanal " + (i + 1) + " bos, yeniden baglaniyor");
                                try {
                                    File f2 = new File(dir, "park_" + cams[i] + "_" + stamp + "_r.mp4");
                                    recs[i].stop();
                                    File f = new File(dir, "park_" + cams[i] + "_" + stamp + ".mp4");
                                    if (f.exists() && f.length() < 64 * 1024) f.delete();
                                    SurfaceRecorder r = new SurfaceRecorder(f2, W, H, FPS, BITRATE);
                                    SurfaceTexture st = r.start();
                                    if (st != null && Cam.avm().addTexture(st, i + 1)) {
                                        recs[i] = r;
                                        repaired = true;
                                    } else {
                                        r.stop();
                                        recs[i] = null;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (repaired) Cam.avm().startPreview();
                        }
                        // Segment ici surekli hareket kontrolu: siradaki kamerayi tara.
                        // Boylece segmentin ortasinda gelen kisi de yakalanir.
                        if (nowMs - lastMotionMs > 1500) {
                            lastMotionMs = nowMs;
                            for (int k = 0; k < cams.length; k++) {
                                motionIdx = (motionIdx + 1) % cams.length;
                                if (recs[motionIdx] != null) break;
                            }
                            if (recs[motionIdx] != null) {
                                File mj = new File(dir, "tmp_motion.jpg");
                                if (recs[motionIdx].snapshot(mj, 1500)) {
                                    try {
                                        checkMotion(motionIdx + 1, cams[motionIdx], mj, dir, stamp);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                        // Canli akis (telefondan 'live' komutu): 3 sn'de bir kare gonder
                        if (liveUntilMs > 0 && nowMs < liveUntilMs && nowMs - lastLiveMs > 3000) {
                            lastLiveMs = nowMs;
                            int lch = -1;
                            if (liveCam != null && !"all".equals(liveCam)) {
                                for (int i = 0; i < cams.length; i++) if (cams[i].equals(liveCam)) lch = i;
                            }
                            if (lch < 0 || recs[lch] == null) {
                                for (int k = 0; k < cams.length; k++) {
                                    liveIdx = (liveIdx + 1) % cams.length;
                                    if (recs[liveIdx] != null) {
                                        lch = liveIdx;
                                        break;
                                    }
                                }
                            }
                            if (lch >= 0 && recs[lch] != null) {
                                File lj = new File(dir, "tmp_live.jpg");
                                if (recs[lch].snapshot(lj, 2000)) {
                                    pushPhoto(lj, cams[lch] + " canli", cams[lch], "canli akis", false, 3);
                                    lj.delete();
                                }
                            }
                        }
                        if (liveUntilMs > 0 && nowMs >= liveUntilMs) liveUntilMs = 0;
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

    /** Hassasiyet ayarina gore esik (0.04 cok duyarli .. 0.16 gevsek). */
    private double motionThreshold() {
        int p = getSharedPreferences("ayar", Context.MODE_PRIVATE).getInt("sens", 25);
        return 0.16 - (p / 100.0) * 0.12;
    }

    /**
     * Gercek JPEG karesinden hareket algilar; tetiklenirse dosyayi olay olarak
     * isimlendirip telefona gonderir (ag gec gelirse tekrar dener), degilse
     * gecici dosyayi siler (park dizini cop fotografla dolmasin).
     */
    private void checkMotion(int ch, String cam, File jpg, File dir, String stamp) {
        Bitmap tiny;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 8;
            tiny = BitmapFactory.decodeFile(jpg.getAbsolutePath(), o);
        } catch (Throwable t) {
            jpg.delete();
            return;
        }
        if (tiny == null) {
            jpg.delete();
            return;
        }
        Bitmap prev = prevSnap[ch - 1];
        prevSnap[ch - 1] = tiny;
        if (prev == null) {
            jpg.delete();
            return;
        }

        double d = Motion.diffZoned(prev, tiny, Motion.zoneMask(this));
        long now = System.currentTimeMillis();
        double nf = Motion.nightOn(this) ? Motion.nightFactor(Motion.meanLuma(tiny)) : 1.0;
        double th = motionThreshold() * nf;
        String reason = "skor=" + String.format(Locale.US, "%.3f", d)
                + "/esik=" + String.format(Locale.US, "%.3f", th)
                + (nf > 1.05 ? " gece" : "");
        log("hareket " + cam + " " + reason);
        if (d > th && now - lastPushMs > 60000) {
            lastPushMs = now;
            File olay = new File(dir, "olay_" + cam + "_" + stamp + "_" + now + ".jpg");
            if (!jpg.renameTo(olay)) olay = jpg;
            pushPhoto(olay, cam, reason, true);
        } else {
            jpg.delete();
        }
    }

    private void pushPhoto(File jpg, String cam, String reason) {
        pushPhoto(jpg, cam + " hareket", cam, reason, false, 4);
    }

    private void pushPhoto(File jpg, String cam, String reason, boolean retry) {
        pushPhoto(jpg, cam + " hareket", cam, reason, retry, 4);
    }

    /** retry=true ise ag hatasinda 5 sn bekle + 1 kez daha dene (arac Wi-Fi'i gec acilir). */
    private void pushPhoto(File jpg, String title, String cam, String reason, boolean retry, int prio) {
        SharedPreferences p = getSharedPreferences("ayar", Context.MODE_PRIVATE);
        String topic = p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
        if (topic == null || topic.trim().isEmpty()) return;
        String server = p.getString("ntfy_server", "https://ntfy.sh");
        int attempts = retry ? 2 : 1;
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (attempt > 0) {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException e) {
                    return;
                }
                log("ntfy " + cam + " tekrar deniyor");
            }
            try {
                Ntfy n = new Ntfy(server, topic);
                String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                String r = n.sendPhoto(jpg, title, cam + " | " + reason + " | " + when, prio);
                log("ntfy " + cam + ": " + r);
                if (r != null && r.startsWith("ok")) return;
            } catch (Throwable t) {
                log("ntfy hata: " + t);
            }
        }
    }

    /** Aku koruma uyarisi: telefona mesaj gonder (yerel bildirim park kanalinda zaten gorunur). */
    private void warnAku(double v) {
        try {
            SharedPreferences p = getSharedPreferences("ayar", Context.MODE_PRIVATE);
            String topic = p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (topic == null || topic.trim().isEmpty()) return;
            String server = p.getString("ntfy_server", "https://ntfy.sh");
            final String msg = "12V aku " + String.format(Locale.US, "%.1fV", v)
                    + " (esik " + AKU_LOW_V + "V). Park kaydi duraklatildi; akuyu korumak icin."
                    + " Voltaj " + AKU_RESUME_V + "V ustune cikinca otomatik devam eder.";
            new Thread(() -> {
                try {
                    Ntfy.sendRaw(server, topic, "AKU KORUMA", msg);
                } catch (Throwable ignored) {
                }
            }).start();
        } catch (Throwable ignored) {
        }
    }

    private void log(String s) {        try {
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
        // NOT: PREF_AUTO burada yazilmaz. Kullanici durdurmasi (togglePark) pref'i
        // kendisi yazar; sistem oldururse watchdog PREF_AUTO ile servisi geri getirir.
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
        try {
            if (cmdRx != null) unregisterReceiver(cmdRx);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
