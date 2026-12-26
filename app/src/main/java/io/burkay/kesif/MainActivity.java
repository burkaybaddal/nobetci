package io.burkay.kesif;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import org.json.JSONObject;

public class MainActivity extends Activity {

    private static final int TILE_COUNT = 4;
    /** avm kanal adlari (index = kanal-1) */
    private static final String[] AVM_NAMES = {"Arka", "Sol", "Sag", "On", "Pano"};
    /** Varsayilan esleme: ekran sirasi On,Sag,Arka,Sol -> avm 4,3,1,2 */
    private static final int[] DEFAULT_MAP = {4, 3, 1, 2};

    private static final int VIDEO_W = 640;
    private static final int VIDEO_H = 360;
    private static final int VIDEO_FPS = 5;
    /** Nobetci acildiktan sonra kayda baslamadan once beklenen sure. */
    private static final int SENTRY_DELAY_MS = 10000;

    private final BydAvm avm = Cam.avm();
    private final TextureView[] views = new TextureView[TILE_COUNT];
    private final TextView[] labels = new TextView[TILE_COUNT];
    private final Bitmap[] prevTiny = new Bitmap[TILE_COUNT];
    private final long[] lastUpdate = new long[TILE_COUNT];
    private final int[] map = new int[TILE_COUNT];
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView statusBar;
    private TextView statusDot;
    private TextView camChip;
    private TextView recChip;
    private final TextView[] liveDots = new TextView[TILE_COUNT];
    private final TextView[] recBadges = new TextView[TILE_COUNT];
    private Button sentryBtn;
    private Button storageBtn;
    private Button parkBtn;
    private Button dashBtn;
    private Button autoParkBtn;
    private Button akuBtn;
    private Button nightBtn;
    private Button diskBtn;
    private Button korumaBtn;
    private Button aiBtn;
    private Button alarmBtn;
    private Button tabNobet;
    private Button tabPark;
    private Button tabAyar;
    private LinearLayout colNobet;
    private LinearLayout colPark;
    private LinearLayout colAyar;
    private ScrollView scNobet;
    private ScrollView scPark;
    private ScrollView scAyar;
    private SeekBar sensBar;
    private EditText topicEdit;
    private EditText serverEdit;
    private EditText cmdKeyEdit;

    private boolean started = false;
    private boolean sentryOn = false;
    private boolean visible = false;
    private boolean explicitStop = false;
    private int eventCount = 0;
    private long lastEventMs = 0;

    private File photoDir;
    private File videoDir;

    private volatile boolean recording = false;
    private volatile String recCam = "";
    private volatile long startMs = 0;
    private volatile boolean netLoopRun = true;
    private volatile long lastCmdSince = 0;
    private volatile String lastCmdId = "";

    private Ntfy ntfy;
    private SharedPreferences prefs;
    private boolean protDialogShowing = false;

    private final Runnable sampleTask = new Runnable() {
        @Override
        public void run() {
            if (!sentryOn) return;
            sampleAndDetect();
            ui.postDelayed(this, 900);
        }
    };

    /** Nobetci acildiktan SENTRY_DELAY_MS sonra kaydi fiilen baslatir. */
    private final Runnable sentryStart = new Runnable() {
        @Override
        public void run() {
            if (!sentryOn) return;
            setStatus("Nobetci aktif (kayit basladi).");
            ui.removeCallbacks(sampleTask);
            ui.post(sampleTask);
        }
    };

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (started) checkLiveness();
            AppState.liveCams = liveCount();
            refreshTiles();
            ui.postDelayed(this, 4000);
        }
    };

    private final Runnable trimTask = new Runnable() {
        @Override
        public void run() {
            Store.trim(photoDir, videoDir);
            ui.postDelayed(this, 60000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("ayar", Context.MODE_PRIVATE);
        loadMap();
        loadNtfy();

        refreshDirs();
        buildUi();
        try {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        } catch (Throwable ignored) {
        }

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 9);
        }
        // SD karta yazmak icin (targetSdk 28 -> legacy storage) runtime izin sart
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.CAMERA}, 10);
        }
        createChannel();
        startKeepAlive();
        startMs = System.currentTimeMillis();
        AppState.resetStart();
        lastCmdSince = startMs / 1000;
        ControlLoop.start(this);
        askProtectionIfNeeded();
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(ControlLoop.CMD_FOTO);
            f.addAction(ControlLoop.CMD_REC);
            f.addAction(ControlLoop.CMD_LIVE);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(cmdReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(cmdReceiver, f);
            }
        } catch (Throwable ignored) {
        }
        ui.postDelayed(watchdog, 4000);
        ui.postDelayed(trimTask, 5000);

        // Onceki oturumda nobetci acik kaldiysa geri yukle (park nobeti degilse)
        if (prefs.getBoolean("sentry_on", false)
                && !prefs.getBoolean(SentinelService.PREF_AUTO, false)) {
            ui.postDelayed(() -> {
                if (!sentryOn) setSentry(true, false);
            }, 2500);
        }
        // Park nobeti aciksa servisi garanti et
        if (prefs.getBoolean(SentinelService.PREF_AUTO, false)) {
            // Surus kaydi acik kalmissa flag'i geri yukle (servis yeni surecteyse)
            if (prefs.getBoolean("dash_on", false)) SentinelService.dashcam = true;
            SentinelService.start(this);
        }
    }

    private void loadMap() {
        boolean bad = false;
        boolean[] seen = new boolean[6];
        for (int i = 0; i < TILE_COUNT; i++) {
            map[i] = prefs.getInt("map_" + i, DEFAULT_MAP[i]);
            if (map[i] < 1 || map[i] > 5) {
                bad = true;
                map[i] = DEFAULT_MAP[i];
                continue;
            }
            if (map[i] <= 4) {
                // Ayni kanal iki kameraya atanirsa PWA'da ayni yon iki kez gorunur
                // ve diger yon (or. Arka) kaybolur; gecersizse varsayilana don.
                if (seen[map[i]]) bad = true;
                else seen[map[i]] = true;
            }
        }
        if (bad) {
            System.arraycopy(DEFAULT_MAP, 0, map, 0, TILE_COUNT);
            saveMap();
            Trace.log(this, "kamera", "kanal eslemesi gecersiz/cift; varsayilan: " + map[0] + "," + map[1] + "," + map[2] + "," + map[3]);
        }
    }

    private void saveMap() {
        SharedPreferences.Editor e = prefs.edit();
        for (int i = 0; i < TILE_COUNT; i++) e.putInt("map_" + i, map[i]);
        e.apply();
    }

    private void loadNtfy() {
        SecretBox.migrate(prefs);
        String srv = Ntfy.fromPrefs(prefs);
        String tp = prefs.getString("ntfy_topic", "");
        if (tp.trim().isEmpty()) tp = Ntfy.DEFAULT_TOPIC;
        prefs.edit().putString("ntfy_server", srv).putString("ntfy_topic", tp).apply();
        ntfy = new Ntfy(srv, tp);
    }

    private void startKeepAlive() {
        try {
            Intent i = new Intent(this, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) {
        }
    }

    /** Kapanmayi onlemek icin erisilebilirlik koruma servisini acar. */
    private void askProtectionIfNeeded() {
        try {
            if (Protection.isEnabled(this)) {
                setStatus("Koruma aktif.");
                return;
            }
            // 1) Kod ile acmayi dene (WRITE_SECURE_SETTINGS ile)
            boolean ok = Protection.enable(this);
            if (ok) {
                setStatus("Koruma otomatik acildi.");
                return;
            }
            // 2) Olmadiysa ayarlara yonlendir (ilk acilista bir kez)
            if (!prefs.getBoolean("koruma_soruldu", false)) {
                prefs.edit().putBoolean("koruma_soruldu", true).apply();
                showProtectionDialog();
            }
        } catch (Throwable ignored) {
        }
    }

    private void showProtectionDialog() {
        try {
            protDialogShowing = true;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Koruma gerekli")
                    .setMessage("Uygulamanin ARAÇ KAPALIYKEN kapanmamasi icin "
                            + "\"Erişilebilirlik\" servisini acmalisin.\n\n"
                            + "Ayarlar > Erişilebilirlik > Nobetci koruma.\n"
                            + "Menu gorunmuyorsa 'Ayarlari ac' dene; olmazsa bu adimi atla.")
                    .setPositiveButton("Ayarlari ac", (d, w) -> {
                        protDialogShowing = false;
                        try {
                            startActivity(new android.content.Intent(
                                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        } catch (Throwable ignored) {
                            askBatteryExemptionIfNeeded();
                        }
                    })
                    .setNegativeButton("Sonra", (d, w) -> {
                        protDialogShowing = false;
                        askBatteryExemptionIfNeeded();
                    })
                    .setOnCancelListener(d -> protDialogShowing = false)
                    .show();
        } catch (Throwable ignored) {
            protDialogShowing = false;
        }
    }

    /**
     * Pil optimizasyonu muafiyeti (Yoldas yardimcisinin da yaptigi ayar).
     * Muafiyet yoksa Android uygulamayi bazi cihazlarda ekran kapaninca
     * uyutabiliyor/oldurebiliyor. Ilk acilista bir kez sorulur.
     */
    private void askBatteryExemptionIfNeeded() {
        try {
            if (Build.VERSION.SDK_INT < 23) return;
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
            if (prefs.getBoolean("pil_soruldu", false)) return;
            prefs.edit().putBoolean("pil_soruldu", true).apply();
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Pil kisitlamasi")
                    .setMessage("Arac kapaninca uygulamanin susmamasi icin Android'in pil "
                            + "optimizasyonundan muaf tutulmasi gerekir.\n\n"
                            + "Acilan ekranda 'Izin ver' / 'Kisitlama yok' secin.")
                    .setPositiveButton("Izin iste", (d, w) -> {
                        try {
                            Intent i = new Intent(android.provider.Settings
                                    .ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                            i.setData(android.net.Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        } catch (Throwable t) {
                            try {
                                startActivity(new Intent(android.provider.Settings
                                        .ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                            } catch (Throwable ignored) {
                            }
                        }
                    })
                    .setNegativeButton("Sonra", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private void doUpdate() {
        setStatus("Guncelleme kontrol ediliyor...");
        Updater.checkAndInstall(this, s -> runOnUiThread(() -> setStatus(s)));
    }

    private void togglePark() {
        boolean auto = prefs.getBoolean(SentinelService.PREF_AUTO, false);
        if (auto && SentinelService.dashcam) {
            // Surus kaydindan park nobetine gec: hareket algilama geri gelir
            SentinelService.dashcam = false;
            prefs.edit().putBoolean("dash_on", false).apply();
            setStatus("Surus kaydindan park nobetine gecildi. Hareket algilama aktif.");
        } else if (auto) {
            SentinelService.stop(this);
            prefs.edit().putBoolean(SentinelService.PREF_AUTO, false).apply();
            setStatus("Park nobeti durduruldu.");
        } else {
            stopAll(); // onizlemeyi birak, kamerayi park nobetine devret
            SentinelService.dashcam = false;
            prefs.edit().putBoolean("dash_on", false)
                    .putBoolean(SentinelService.PREF_AUTO_SCREEN, false).apply();
            SentinelService.autoStartedByScreen = false;
            SentinelService.start(this);
            prefs.edit().putBoolean(SentinelService.PREF_AUTO, true).apply();
            setStatus("Park nobeti acik (ekransiz kayit). Araci birakabilirsin.");
        }
        setParkBtnLook();
        setDashBtnLook();
        refreshTiles();
        sendStatusNow();
    }

    private void toggleDash() {
        boolean auto = prefs.getBoolean(SentinelService.PREF_AUTO, false);
        if (SentinelService.dashcam) {
            SentinelService.stop(this);
            prefs.edit().putBoolean(SentinelService.PREF_AUTO, false).apply();
            prefs.edit().putBoolean("dash_on", false).apply();
            setStatus("Surus kaydi durduruldu.");
        } else if (auto) {
            // Park modundan surus kaydina gec: bildirim/hareket kapanir, kayit sur dizinine
            SentinelService.dashcam = true;
            prefs.edit().putBoolean("dash_on", true).apply();
            setStatus("Park modundan surus kaydina gecildi (bildirimler kapali).");
        } else {
            stopAll();
            SentinelService.dashcam = true;
            prefs.edit().putBoolean("dash_on", true)
                    .putBoolean(SentinelService.PREF_AUTO_SCREEN, false).apply();
            SentinelService.autoStartedByScreen = false;
            SentinelService.start(this);
            prefs.edit().putBoolean(SentinelService.PREF_AUTO, true).apply();
            setStatus("Surus kaydi acik: 4 kamera surekli kayitta, bildirim yok.");
        }
        setDashBtnLook();
        setParkBtnLook();
        refreshTiles();
        sendStatusNow();
    }

    private void diskTest() {
        new Thread(() -> {
            File base = Store.chooseBase(this);
            File test = new File(base, "test_" + System.currentTimeMillis() + ".txt");
            boolean ok;
            String detail;
            try {
                FileOutputStream fos = new FileOutputStream(test);
                fos.write("ok".getBytes("UTF-8"));
                fos.close();
                long len = test.length();
                test.delete();
                ok = len > 0;
                detail = "yazildi " + len + " bayt";
            } catch (Throwable t) {
                ok = false;
                detail = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            final boolean fOk = ok;
            final String head = (ok ? "OK " : "HATA ") + detail + "\n" + base.getAbsolutePath();
            final String basePath = base.getAbsolutePath();
            final String diag = Store.diagnose(this);
            final String parkLog = tailParkLog();
            final String parkFiles = listPark();
            runOnUiThread(() -> {
                setStatus("Disk testi: " + (fOk ? "OK" : "HATA"));
                try {
                    Toast.makeText(this, (fOk ? "Yazilabilir: " : "Yazilamiyor: ") + basePath,
                            Toast.LENGTH_LONG).show();
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("Disk testi")
                            .setMessage(head + "\n\n--- tani ---\n" + diag
                                    + "\n\n--- park dosyalari ---\n" + parkFiles
                                    + "\n--- park log ---\n" + parkLog)
                            .setPositiveButton("Tamam", null)
                            .show();
                } catch (Throwable ignored) {
                }
            });
        }).start();
    }

    private String listPark() {
        try {
            File dir = Store.sub(this, "park");
            File[] fs = dir.listFiles();
            if (fs == null || fs.length == 0) return "(park klasoru bos - kayit yok)";
            java.util.Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            StringBuilder sb = new StringBuilder();
            int n = 0;
            long total = 0;
            for (File f : fs) {
                total += f.length();
                if (n < 12) {
                    sb.append(f.getName()).append("  ").append(Store.human(f.length())).append('\n');
                }
                n++;
            }
            sb.insert(0, "toplam " + n + " dosya, " + Store.human(total) + "\n");
            return sb.toString();
        } catch (Throwable t) {
            return "liste hata: " + t;
        }
    }

    private String tailParkLog() {
        try {
            File f = new File(Store.sub(this, "park"), "log.txt");
            if (!f.exists()) return "(park log yok - Park Nobeti henuz calismadi)";
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            long len = raf.length();
            long from = Math.max(0, len - 4000);
            raf.seek(from);
            byte[] b = new byte[(int) (len - from)];
            raf.readFully(b);
            raf.close();
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return "log okunamadi: " + t;
        }
    }

    /** Kayit klasorlerini (foto/video) guncel depolama birimine gore yeniler. */
    private void refreshDirs() {
        File base = Store.chooseBase(this);
        photoDir = new File(base, "foto");
        videoDir = new File(base, "video");
        if (!photoDir.exists()) photoDir.mkdirs();
        if (!videoDir.exists()) videoDir.mkdirs();
    }

    private void updateStorageBtn() {
        if (storageBtn != null) storageBtn.setText(Store.shortLabel(this));
    }

    private void cycleStorage() {
        final java.util.List<String[]> cands = Store.candidates(this);
        final java.util.List<String> labels = new java.util.ArrayList<>();
        labels.add("Otomatik (SD varsa SD)");
        for (String[] c : cands) labels.add(c[0] + "\n" + c[1]);
        String[] arr = labels.toArray(new String[0]);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Kayit yeri sec")
                .setItems(arr, (d, which) -> {
                    if (which == 0) {
                        Store.setCustomPath(this, "");
                        Store.setStoragePref(this, -1);
                    } else {
                        String path = cands.get(which - 1)[1];
                        Store.setCustomPath(this, path);
                        Store.setStoragePref(this, path.contains("/storage/") ? 1 : 0);
                    }
                    refreshDirs();
                    updateStorageBtn();
                    setStatus("Kayit yeri: " + Store.describe(this));
                    sendStatusNow();
                })
                .setNegativeButton("Iptal", null)
                .show();
    }
    // ---------- durum + uzak komut (ntfy cift yonlu) ----------

    private String ntfyServer() {
        return Ntfy.fromPrefs(prefs);
    }

    private String ntfyTopic() {
        String t = prefs.getString("ntfy_topic", "");
        return t.trim().isEmpty() ? Ntfy.DEFAULT_TOPIC : t;
    }

    /** ControlLoop'tan gelen foto/rec komutlarini (uygulama gorunurklen) isler. */
    private final android.content.BroadcastReceiver cmdReceiver =
            new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ControlLoop.CMD_FOTO.equals(action)) {
                final String cam = intent.getStringExtra("cam");
                if (!started || prefs.getBoolean(SentinelService.PREF_AUTO, false)) return;
                new Thread(() -> {
                    File j = grabToFile(cam == null ? "On" : cam);
                    if (j != null) {
                        Ntfy n = new Ntfy(ntfyServer(), ntfyTopic());
                        String r = n.sendPhoto(j, cam + " foto", "anlik foto", 3);
                        setStatus("Foto: " + r);
                    }
                }).start();
            } else if (ControlLoop.CMD_REC.equals(action)) {
                final String cam = intent.getStringExtra("cam");
                final int sec = intent.getIntExtra("sec", 15);
                if (prefs.getBoolean(SentinelService.PREF_AUTO, false)) return;
                runOnUiThread(() -> {
                    int t = tileForCam(cam == null ? "" : cam);
                    if (t >= 0) startVideo(t, sec);
                });
            } else if (ControlLoop.CMD_LIVE.equals(action)) {
                final String cam = intent.getStringExtra("cam");
                final int sec = intent.getIntExtra("sec", 30);
                if (!started || prefs.getBoolean(SentinelService.PREF_AUTO, false)) return;
                new Thread(() -> liveStream(cam, sec)).start();
            }
        }
    };

    private static String normCam(String s) {
        if (s == null) return "";
        String v = s.trim().toLowerCase(Locale.US);
        v = v.replace('ö', 'o').replace('ü', 'u').replace('ş', 's')
                .replace('ğ', 'g').replace('ı', 'i').replace('ç', 'c');
        return v;
    }

    private int tileForCam(String cam) {
        String c = normCam(cam);
        for (int i = 0; i < TILE_COUNT; i++) {
            if (normCam(AVM_NAMES[map[i] - 1]).equals(c)) return i;
        }
        return -1;
    }

    private File grabToFile(String cam) {
        int t = tileForCam(cam);
        if (t < 0) t = 0;
        Bitmap b = grab(t);
        if (b == null) return null;
        try {
            File f = new File(Store.sub(this, "foto"),
                    "anlik_" + cam + "_" + System.currentTimeMillis() + ".jpg");
            FileOutputStream fos = new FileOutputStream(f);
            b.compress(Bitmap.CompressFormat.JPEG, 85, fos);
            fos.close();
            return f;
        } catch (Throwable e) {
            return null;
        }
    }

    /** Telefondan canli akis: sec suresince ~3 sn'de bir kare gonderir (nobet aktifken). */
    private void liveStream(String cam, int sec) {
        long until = System.currentTimeMillis() + sec * 1000L;
        String[] names = {"Arka", "Sol", "Sag", "On"};
        int idx = 0;
        runOnUiThread(() -> setStatus("Canli akis " + sec + " sn..."));
        while (System.currentTimeMillis() < until && started && !isDestroyed()) {
            String target = cam;
            if (target == null || target.trim().isEmpty() || "all".equalsIgnoreCase(target)) {
                target = names[idx % names.length];
                idx++;
            }
            final String tgt = target;
            File j = grabToFile(tgt);
            if (j != null) {
                try {
                    Ntfy n = new Ntfy(ntfyServer(), ntfyTopic());
                    final String r = n.sendPhoto(j, tgt + " canli", "canli akis", 3);
                    runOnUiThread(() -> setStatus("Canli " + tgt + ": " + r));
                } finally {
                    j.delete();
                }
            }
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                return;
            }
        }
        runOnUiThread(() -> setStatus("Canli akis bitti."));
    }

    private void sendStatusNow() {
        ControlLoop.sendStatusAsync(this);
    }

    private int liveCount() {
        long now = System.currentTimeMillis();
        int n = 0;
        for (int i = 0; i < TILE_COUNT; i++) {
            if (now - lastUpdate[i] < 3000) n++;
        }
        return n;
    }

    private boolean netOnline() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Mobil (hucre) sinyal dBm; yoksa -1. */
    private int mobileRssi() {
        try {
            android.telephony.TelephonyManager tm =
                    (android.telephony.TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return -1;
            android.telephony.SignalStrength ss = null;
            try {
                Object v = tm.getClass().getMethod("getSignalStrength").invoke(tm);
                if (v instanceof android.telephony.SignalStrength) ss = (android.telephony.SignalStrength) v;
            } catch (Throwable ignored) {
            }
            if (ss != null) {
                try {
                    java.lang.reflect.Method m = ss.getClass().getMethod("getCellSignalStrengths");
                    Object list = m.invoke(ss);
                    if (list instanceof Iterable) {
                        for (Object o : (Iterable<?>) list) {
                            try {
                                int dbm = (Integer) o.getClass().getMethod("getDbm").invoke(o);
                                if (dbm < 0) return dbm;
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object d = ss.getClass().getMethod("getDbm").invoke(ss);
                    if (d instanceof Integer && (Integer) d < 0) return (Integer) d;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private String mobileType() {
        try {
            android.telephony.TelephonyManager tm =
                    (android.telephony.TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return "";
            int t = tm.getDataNetworkType();
            switch (t) {
                case 20: return "5G";
                case 13: return "4G";
                case 3:  return "3G";
                case 2:  return "EDGE";
                case 1:  return "GPRS";
                default: return t > 0 ? "mobil" : "";
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));

        // ================= UST BAR: baslik + sekmeler =================
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(android.view.Gravity.CENTER_VERTICAL);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(this, "NOBETCI", 17f, Ui.TEXT, true);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL));
        titleBox.addView(title);
        TextView subtitle = Ui.text(this, "BYD Seal U DM-i", 8.5f, Ui.MUTED, false);
        titleBox.addView(subtitle, margin(0, 1, 0, 0));
        topBar.addView(titleBox, margin(0, 0, 12, 0));

        tabNobet = Ui.button(this, "NOBET", 12f);
        tabPark = Ui.button(this, "PARK", 12f);
        tabAyar = Ui.button(this, "AYARLAR", 12f);
        tabNobet.setPadding(Ui.dp(this, 8), Ui.dp(this, 11), Ui.dp(this, 8), Ui.dp(this, 11));
        tabPark.setPadding(Ui.dp(this, 8), Ui.dp(this, 11), Ui.dp(this, 8), Ui.dp(this, 11));
        tabAyar.setPadding(Ui.dp(this, 8), Ui.dp(this, 11), Ui.dp(this, 8), Ui.dp(this, 11));
        LinearLayout.LayoutParams lpN = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        topBar.addView(tabNobet, lpN);
        LinearLayout.LayoutParams lpP = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpP.leftMargin = Ui.dp(this, 6);
        topBar.addView(tabPark, lpP);
        LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpA.leftMargin = Ui.dp(this, 6);
        topBar.addView(tabAyar, lpA);
        root.addView(topBar, block(0, 0, 0, 8));

        // ================= GOVDE: sol sekmeli kolon + sag panel =================
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        // Sol kolon kaydirilabilir olmali: AYARLAR icerigi kucuk ekranlarda tasarsa
        // alttaki dugmeler (orn. Guncelle) ekran disinda kalmasin.
        FrameLayout left = new FrameLayout(this);
        colNobet = new LinearLayout(this);
        colNobet.setOrientation(LinearLayout.VERTICAL);
        colPark = new LinearLayout(this);
        colPark.setOrientation(LinearLayout.VERTICAL);
        colAyar = new LinearLayout(this);
        colAyar.setOrientation(LinearLayout.VERTICAL);
        scNobet = new ScrollView(this);
        scPark = new ScrollView(this);
        scAyar = new ScrollView(this);
        for (ScrollView sc : new ScrollView[]{scNobet, scPark, scAyar}) {
            sc.setFillViewport(true);
            sc.setVerticalScrollBarEnabled(true);
            sc.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        }
        scNobet.addView(colNobet, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scPark.addView(colPark, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scAyar.addView(colAyar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        left.addView(scNobet, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        left.addView(scPark, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        left.addView(scAyar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ===== SEKME: NOBET (ekranli nobetci modu) =====
        sectionLabel(colNobet, "NOBETCI MODU");
        sentryBtn = Ui.button(this, "", 15f);
        sentryBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14));
        setSentryBtnLook();
        colNobet.addView(sentryBtn, block(0, 0, 0, 6));

        Button start = Ui.button(this, "Baslat", 13f);
        Button stop = Ui.button(this, "Durdur", 13f);
        colNobet.addView(pair(start, stop), block(0, 0, 0, 6));

        Button videoBtn = Ui.button(this, "Video 10sn", 12f);
        colNobet.addView(videoBtn, block(0, 0, 0, 6));

        dashBtn = Ui.button(this, "", 12f);
        dashBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 11), Ui.dp(this, 10), Ui.dp(this, 11));
        setDashBtnLook();
        colNobet.addView(dashBtn, block(0, 0, 0, 6));

        sectionLabel(colNobet, "HASSASIYET");
        sensBar = new SeekBar(this);
        sensBar.setMax(100);
        sensBar.setProgress(prefs.getInt("sens", 25));
        sensBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) prefs.edit().putInt("sens", progress).apply();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        try {
            sensBar.getProgressDrawable().setColorFilter(
                    Ui.ACCENT, android.graphics.PorterDuff.Mode.SRC_IN);
            sensBar.getThumb().setColorFilter(
                    Ui.ACCENT, android.graphics.PorterDuff.Mode.SRC_IN);
        } catch (Throwable ignored) {
        }
        LinearLayout sensRow = new LinearLayout(this);
        sensRow.setOrientation(LinearLayout.HORIZONTAL);
        sensRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        sensRow.addView(sensBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button zoneBtn = Ui.button(this, "Bolge", 11f);
        sensRow.addView(zoneBtn, margin(8, 0, 0, 0));
        colNobet.addView(sensRow, block(0, 0, 0, 6));
        View fillerN = new View(this);
        colNobet.addView(fillerN, new LinearLayout.LayoutParams(1, 0, 1f));

        // ===== SEKME: PARK (arac kapaliyken surekli kayit) =====
        sectionLabel(colPark, "PARK NOBETI");
        parkBtn = Ui.button(this, "", 13f);
        parkBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 11), Ui.dp(this, 10), Ui.dp(this, 11));
        setParkBtnLook();
        colPark.addView(parkBtn, block(0, 0, 0, 6));

        autoParkBtn = Ui.button(this, "", 11f);
        autoParkBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 9), Ui.dp(this, 10), Ui.dp(this, 9));
        setAutoParkBtnLook();
        colPark.addView(autoParkBtn, block(0, 0, 0, 6));

        akuBtn = Ui.button(this, "", 11f);
        akuBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 9), Ui.dp(this, 10), Ui.dp(this, 9));
        setAkuBtnLook();
        colPark.addView(akuBtn, block(0, 0, 0, 6));

        nightBtn = Ui.button(this, "", 11f);
        nightBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 9), Ui.dp(this, 10), Ui.dp(this, 9));
        setNightBtnLook();
        colPark.addView(nightBtn, block(0, 0, 0, 8));

        sectionLabel(colPark, "DEPOLAMA");
        storageBtn = Ui.button(this, "", 10f);
        storageBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        colPark.addView(storageBtn, block(0, 0, 0, 6));

        diskBtn = Ui.button(this, "Disk testi", 12f);
        colPark.addView(diskBtn, block(0, 0, 0, 6));
        Button logShareBtn = Ui.button(this, "Log paylas (arac uzerinden)", 12f);
        logShareBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 11), Ui.dp(this, 10), Ui.dp(this, 11));
        colPark.addView(logShareBtn, block(0, 0, 0, 6));
        logShareBtn.setOnClickListener(v -> shareLog());
        View fillerP = new View(this);
        colPark.addView(fillerP, new LinearLayout.LayoutParams(1, 0, 1f));

        // ===== SEKME: AYARLAR =====
        sectionLabel(colAyar, "NTFY BILDIRIM");
        serverEdit = Ui.input(this, Ntfy.DEFAULT_SERVER, 10f);
        colAyar.addView(serverEdit, block(0, 0, 0, 6));
        topicEdit = Ui.input(this, "ntfy konu", 10f);
        colAyar.addView(topicEdit, block(0, 0, 0, 6));
        cmdKeyEdit = Ui.input(this, "komut anahtari (zorunlu, en az 16 karakter)", 10f);
        cmdKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        colAyar.addView(cmdKeyEdit, block(0, 0, 0, 6));
        Button cmdKeyGenBtn = Ui.button(this, "Yeni anahtar uret (telefona da gir)", 10f);
        colAyar.addView(cmdKeyGenBtn, block(0, 0, 0, 6));
        cmdKeyGenBtn.setOnClickListener(v -> {
            String g = CmdAuth.generateKey();
            cmdKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT);
            cmdKeyEdit.setText(g);
            cmdKeyEdit.setSelection(g.length());
            setStatus("Yeni anahtar uretildi. Telefona aktarmak icin 'Telefonla eslestir (kisa kod)' dugmesine bas.");
        });
        Button pairBtn = Ui.button(this, "Telefonla eslestir (kisa kod)", 11f);
        colAyar.addView(pairBtn, block(0, 0, 0, 6));
        pairBtn.setOnClickListener(v -> pairPhone());
        Button saveBtn = Ui.button(this, "Kaydet", 12f);
        colAyar.addView(saveBtn, block(0, 0, 0, 8));

        sectionLabel(colAyar, "BYD HESABI");
        final EditText bydUserEdit = Ui.input(this, "BYD e-posta", 10f);
        colAyar.addView(bydUserEdit, block(0, 0, 0, 6));
        final EditText bydPassEdit = Ui.input(this, "BYD parola", 10f);
        bydPassEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        colAyar.addView(bydPassEdit, block(0, 0, 0, 6));
        final EditText bydPinEdit = Ui.input(this, "BYD kontrol PIN", 10f);
        bydPinEdit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        colAyar.addView(bydPinEdit, block(0, 0, 0, 6));
        bydUserEdit.setText(SecretBox.get(prefs, "byd_user"));
        bydPassEdit.setText(SecretBox.get(prefs, "byd_pass"));
        bydPinEdit.setText(SecretBox.get(prefs, "byd_pin"));
        Button bydSaveBtn = Ui.button(this, "Kaydet", 12f);
        colAyar.addView(bydSaveBtn, block(0, 0, 0, 6));
        Button bydTestBtn = Ui.button(this, "BYD girisi test et", 11f);
        colAyar.addView(bydTestBtn, block(0, 0, 0, 8));
        bydTestBtn.setOnClickListener(v -> {
            setStatus("BYD girisi deneniyor...");
            new Thread(() -> {
                String r = Byd.vin(this);
                runOnUiThread(() -> {
                    setStatus("BYD testi: " + r);
                    sendStatusNow();
                });
            }, "byd-test").start();
        });

        sectionLabel(colAyar, "SISTEM");
        aiBtn = Ui.button(this, "", 11f);
        colAyar.addView(aiBtn, block(0, 0, 0, 6));
        alarmBtn = Ui.button(this, "", 11f);
        colAyar.addView(alarmBtn, block(0, 0, 0, 6));
        korumaBtn = Ui.button(this, "", 11f);
        colAyar.addView(korumaBtn, block(0, 0, 0, 6));
        Button adbBtn = Ui.button(this, "ADB bagla + kur (tek tus)", 11.5f);
        colAyar.addView(adbBtn, block(0, 0, 0, 6));
        Button sleepBtn = Ui.button(this, "Uyku tanisi (tek tus, ADB)", 11.5f);
        colAyar.addView(sleepBtn, block(0, 0, 0, 6));
        Button keepAwakeBtn = Ui.button(this, "Uyku engelle (ac/kapat)", 11.5f);
        colAyar.addView(keepAwakeBtn, block(0, 0, 0, 6));
        Button autostartBtn = Ui.button(this, "BYD Auto-start ekrani (OFF olmali)", 11.5f);
        colAyar.addView(autostartBtn, block(0, 0, 0, 6));
        Button updateBtn = Ui.button(this, "Guncelle", 12f);
        colAyar.addView(updateBtn, block(0, 0, 0, 6));
        View fillerA = new View(this);
        colAyar.addView(fillerA, new LinearLayout.LayoutParams(1, 0, 1f));

        serverEdit.setText(Ntfy.fromPrefs(prefs));
        String tp = prefs.getString("ntfy_topic", "");
        topicEdit.setText(tp.isEmpty() ? Ntfy.DEFAULT_TOPIC : tp);
        cmdKeyEdit.setText(prefs.getString("cmd_key", ""));

        // ================= SAG PANEL: durum + kameralar =================
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);

        // Durum basligi (kart)
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        Ui.card(header, this, Ui.CARD);
        statusDot = Ui.text(this, "\u25CF", 13f, Ui.MUTED, false);
        header.addView(statusDot, margin(0, 0, 6, 0));
        statusBar = Ui.text(this, "Hazir. Kayit: " + Store.describe(this), 11.5f, Ui.TEXT, false);
        statusBar.setMaxLines(2);
        statusBar.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(statusBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        camChip = Ui.text(this, "KAM 0/4", 11f, Ui.MUTED, true);
        chipBg(camChip, Ui.CARD_HI, Ui.MUTED);
        header.addView(camChip, margin(6, 0, 0, 0));
        recChip = Ui.text(this, " KAYIT ", 10f, 0xFFFFFFFF, true);
        recChip.setVisibility(View.GONE);
        recChip.setBackgroundColor(Ui.REC);
        header.addView(recChip, margin(6, 0, 0, 0));
        right.addView(header, block(0, 0, 0, 8));

        // Kamera izgarasi 2x2
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TILE_COUNT; i++) {
            View tile = makeTile(i);
            (i < 2 ? row1 : row2).addView(tile,
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        grid.addView(row1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        grid.addView(row2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        right.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // (Alt kart kaldirildi: hassasiyet NOBET, ntfy AYARLAR sekmesine tasindi; izgara buyudu)

        body.addView(left, new LinearLayout.LayoutParams(Ui.dp(this, 210), ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        int t = prefs.getInt("ui_tab", 0);
        showTab(t < 0 || t > 2 ? 0 : t);

        tabNobet.setOnClickListener(v -> showTab(0));
        tabPark.setOnClickListener(v -> showTab(1));
        tabAyar.setOnClickListener(v -> showTab(2));
        akuBtn.setOnClickListener(v -> {
            boolean on = !prefs.getBoolean("aku_guard", true);
            prefs.edit().putBoolean("aku_guard", on).apply();
            setAkuBtnLook();
            afterSettingChange("aku_guard", on);
        });
        nightBtn.setOnClickListener(v -> {
            boolean on = !prefs.getBoolean("night_adapt", true);
            prefs.edit().putBoolean("night_adapt", on).apply();
            setNightBtnLook();
            afterSettingChange("night_adapt", on);
        });

        start.setOnClickListener(v -> startAll());
        stop.setOnClickListener(v -> stopAll());
        sentryBtn.setOnClickListener(v -> setSentry(!sentryOn));
        videoBtn.setOnClickListener(v -> startVideo(-1, 10));
        storageBtn.setOnClickListener(v -> cycleStorage());
        parkBtn.setOnClickListener(v -> togglePark());
        dashBtn.setOnClickListener(v -> toggleDash());
        autoParkBtn.setOnClickListener(v -> {
            boolean on = !prefs.getBoolean("auto_park", false);
            prefs.edit().putBoolean("auto_park", on).apply();
            setAutoParkBtnLook();
            if (on) {
                setStatus("Oto park acildi: ekran 90 sn kapali kalirsa park nobeti baslar, acilinca durur.");
            } else {
                setStatus("Oto park kapatildi.");
            }
            sendStatusNow();
        });
        diskBtn.setOnClickListener(v -> diskTest());
        zoneBtn.setOnClickListener(v -> showZoneEditor());
        updateBtn.setOnClickListener(v -> doUpdate());
        adbBtn.setOnClickListener(v -> adbOneTap());
        sleepBtn.setOnClickListener(v -> runAdb("Uyku tanisi toplaniyor (ADB)...", "Uyku tanisi",
                () -> AdbHelper.sleepDiag(this), AdbHelper.sleepDiagFile(this)));
        keepAwakeBtn.setOnClickListener(v -> runAdb("Uyku engelleme degistiriliyor...", "Uyku engelle", () -> {
            boolean want = !KeepAwake.isEnabled(this);
            String r = KeepAwake.setEnabled(this, want);
            ControlLoop.sendStatusAsync(this);
            return r;
        }));
        keepAwakeBtn.setOnLongClickListener(v -> {
            showText("Uyku engelleme", "Durum: " + (KeepAwake.isEnabled(this) ? "ACIK" : "kapali")
                    + "\n" + KeepAwake.summary(this));
            return true;
        });
        autostartBtn.setOnClickListener(v -> {
            String r = BydDevTools.openAutoStart(this);
            setStatus(r.replace('\n', ' '));
            showText("BYD Auto-start", r);
        });
        korumaBtn.setOnClickListener(v -> {
            boolean ok = Protection.enable(this);
            updateKorumaBtn();
            if (ok) {
                setStatus("Koruma acildi (erisilebilirlik).");
            } else {
                boolean opened = Protection.openAccessibilitySettings(this);
                setStatus(opened
                        ? "Erisilebilirlik ekrani acildi: 'Nobetci koruma'yi ac."
                        : "Erisilebilirlik ekrani bulunamadi (menude gizli). ADB: " +
                          (Protection.localAdbOpen() ? "ACIK (otomatik denenebilir)" : "kapali"));
            }
        });
        updateBtn.setOnLongClickListener(v -> {
            String r = Updater.openInstaller(this, Updater.downloadedApk(this));
            setStatus("APK kur: " + r);
            return true;
        });
        adbBtn.setOnLongClickListener(v -> {
            adbMenu();
            return true;
        });
        updateStorageBtn();
        updateKorumaBtn();
        setAiBtnLook();
        setAlarmBtnLook();
        aiBtn.setOnClickListener(v -> {
            boolean on = !prefs.getBoolean("ai_filter", true);
            prefs.edit().putBoolean("ai_filter", on).apply();
            setAiBtnLook();
            setStatus(on
                    ? "AI filtresi acik: insan/arac yoksa bildirim bastirilir."
                    : "AI filtresi kapali: her hareket bildirilir.");
            sendStatusNow();
        });
        alarmBtn.setOnClickListener(v -> {
            boolean on = !prefs.getBoolean("alarm", false);
            prefs.edit().putBoolean("alarm", on).apply();
            setAlarmBtnLook();
            setStatus(on
                    ? "Caydirici alarm acik: hareket olayinda arac sasiyi/korna calar (BYD hesabi gerekli)."
                    : "Caydirici alarm kapali.");
            sendStatusNow();
        });
        saveBtn.setOnClickListener(v -> {
            String sAddr = serverEdit.getText().toString().trim();
            String sTopic = topicEdit.getText().toString().trim();
            if (sAddr.isEmpty()) { sAddr = Ntfy.DEFAULT_SERVER; serverEdit.setText(sAddr); }
            if (sTopic.isEmpty()) { sTopic = Ntfy.DEFAULT_TOPIC; topicEdit.setText(sTopic); }
            sAddr = Ntfy.norm(sAddr);
            serverEdit.setText(sAddr);
            String sKey = cmdKeyEdit.getText().toString().trim();
            cmdKeyEdit.setText(sKey);
            prefs.edit()
                    .putString("ntfy_server", sAddr)
                    .putString("ntfy_topic", sTopic)
                    .apply();
            // Komut anahtari zorunlu: bos veya zayif anahtar kabul edilmez, eski anahtar korunur.
            String keyErr = CmdAuth.setKey(this, sKey);
            if (keyErr != null) {
                cmdKeyEdit.setText(CmdAuth.key(this));
                setStatus("Komut anahtari: " + keyErr + " — eski anahtar korundu.");
                sendStatusNow();
                return;
            }
            cmdKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            loadNtfy();
            lastCmdSince = System.currentTimeMillis() / 1000;
            sendStatusNow();
            setStatus("Kaydedildi. ntfy=" + (ntfy.configured() ? "acik" : "kapali")
                    + " | kayit: " + Store.describe(this));
        });
        bydSaveBtn.setOnClickListener(v -> {
            // Fail-secure: sifreleme/cozme dogrulanmadan hicbir alan yazilmaz; hata olursa eski kayit korunur.
            String err = SecretBox.saveAll(prefs,
                    new String[]{"byd_user", "byd_pass", "byd_pin"},
                    new String[]{bydUserEdit.getText().toString().trim(),
                            bydPassEdit.getText().toString(),
                            bydPinEdit.getText().toString().trim()});
            if (err != null) {
                setStatus("BYD kaydedilemedi: " + err);
                return;
            }
            setStatus("byd kaydedildi (sifreli)");
            sendStatusNow();
        });
    }

    private View makeTile(int idx) {
        FrameLayout box = new FrameLayout(this);
        Ui.clipCard(box, this, Ui.CARD, 12);
        TextureView tv = new TextureView(this);
        views[idx] = tv;
        final int tile = idx;
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                lastUpdate[tile] = System.currentTimeMillis();
                if (avm.isOpen()) bindOne(tile);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
                lastUpdate[tile] = System.currentTimeMillis();
            }
        });

        // Kamera etiketi (sol ust): "ON - avm4"
        TextView label = Ui.text(this, "", 11f, 0xFFFFFFFF, true);
        labels[idx] = label;
        label.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        label.setBackgroundColor(Ui.CHIP_BG);
        updateLabel(idx);

        // Canlilik noktasi (sag ust)
        TextView dot = Ui.text(this, "\u25CF", 12f, 0x55FFFFFF, false);
        liveDots[idx] = dot;
        dot.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));

        // REC rozeti (sag alt)
        TextView rec = Ui.text(this, " REC ", 10f, 0xFFFFFFFF, true);
        recBadges[idx] = rec;
        rec.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
        rec.setBackgroundColor(Ui.REC);
        rec.setVisibility(View.GONE);

        FrameLayout.LayoutParams lpLabel = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP | android.view.Gravity.START);
        lpLabel.topMargin = Ui.dp(this, 8);
        lpLabel.leftMargin = Ui.dp(this, 8);
        FrameLayout.LayoutParams lpDot = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP | android.view.Gravity.END);
        lpDot.topMargin = Ui.dp(this, 8);
        lpDot.rightMargin = Ui.dp(this, 8);
        FrameLayout.LayoutParams lpRec = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM | android.view.Gravity.END);
        lpRec.bottomMargin = Ui.dp(this, 8);
        lpRec.rightMargin = Ui.dp(this, 8);

        box.addView(tv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        box.addView(label, lpLabel);
        box.addView(dot, lpDot);
        box.addView(rec, lpRec);
        box.setPadding(2, 2, 2, 2);
        box.setOnLongClickListener(v -> {
            map[tile] = map[tile] % 5 + 1;
            saveMap();
            updateLabel(tile);
            Toast.makeText(this, "Kanal " + map[tile] + " (" + AVM_NAMES[map[tile] - 1]
                    + "). Once Durdur/Baslat yap.", Toast.LENGTH_SHORT).show();
            return true;
        });
        return box;
    }

    private void updateLabel(int idx) {
        TextView l = labels[idx];
        if (l == null) return;
        l.setText(AVM_NAMES[map[idx] - 1].toUpperCase(Locale.US) + " \u00B7 avm" + map[idx]);
    }

    /** Kamera kutucuklarini gunceller: canli nokta, REC rozeti, ust cip. */
    private void refreshTiles() {
        long now = System.currentTimeMillis();
        int live = 0;
        for (int i = 0; i < TILE_COUNT; i++) {
            boolean fresh = now - lastUpdate[i] < 3000;
            if (fresh) live++;
            if (liveDots[i] != null) {
                liveDots[i].setTextColor(fresh ? Ui.GOOD : 0x55FFFFFF);
            }
            if (recBadges[i] != null) {
                String cam = AVM_NAMES[map[i] - 1];
                boolean show = AppState.recording
                        && (AppState.recCam.isEmpty()
                            || "4 kanal".equals(AppState.recCam)
                            || AppState.recCam.equals(cam));
                recBadges[i].setVisibility(show ? View.VISIBLE : View.GONE);
            }
        }
        if (camChip != null) {
            camChip.setText("KAM " + live + "/" + TILE_COUNT);
            camChip.setTextColor(live >= TILE_COUNT ? Ui.GOOD
                    : live > 0 ? Ui.WARN : Ui.MUTED);
        }
        if (recChip != null) {
            recChip.setVisibility(AppState.recording ? View.VISIBLE : View.GONE);
        }
        if (statusDot != null) {
            statusDot.setTextColor(sentryOn
                    ? (AppState.recording ? Ui.REC : Ui.GOOD)
                    : (prefs.getBoolean(SentinelService.PREF_AUTO, false) ? Ui.WARN : Ui.MUTED));
        }
    }

    // ---- UI yardimcilari ----

    /** Satir ici oge icin: icerik genisligi + dp kenar bosluklari. */
    private LinearLayout.LayoutParams margin(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, l), Ui.dp(this, t), Ui.dp(this, r), Ui.dp(this, b));
        return lp;
    }

    /** Tam genislikli blok icin: eslesen genislik + dp kenar bosluklari. */
    private LinearLayout.LayoutParams block(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, l), Ui.dp(this, t), Ui.dp(this, r), Ui.dp(this, b));
        return lp;
    }

    /** Iki dugmeyi yanyana esit genislikte koyar. */
    private LinearLayout pair(Button a, Button b) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams lpb = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpb.leftMargin = Ui.dp(this, 6);
        row.addView(b, lpb);
        return row;
    }

    private void chipBg(TextView chip, int bg, int fg) {
        chip.setBackgroundColor(bg);
        chip.setTextColor(fg);
        chip.setPadding(Ui.dp(this, 8), Ui.dp(this, 3), Ui.dp(this, 8), Ui.dp(this, 3));
    }

    private void setSentryBtnLook() {
        if (sentryBtn == null) return;
        sentryBtn.setText(sentryOn ? "NOBETCI: ACIK" : "Nobetci: kapali");
        Ui.setToggle(sentryBtn, this, sentryOn, Ui.ACCENT);
    }

    private void setParkBtnLook() {
        if (parkBtn == null) return;
        boolean on = prefs.getBoolean(SentinelService.PREF_AUTO, false);
        if (on && SentinelService.dashcam) {
            parkBtn.setText("PARK: surus kaydinda");
            Ui.setToggle(parkBtn, this, false, Ui.PARK);
        } else {
            parkBtn.setText(on ? "PARK NOBETI: ACIK" : "Park nobeti: kapali");
            Ui.setToggle(parkBtn, this, on, Ui.PARK);
        }
    }

    private void setDashBtnLook() {
        if (dashBtn == null) return;
        boolean on = SentinelService.dashcam;
        dashBtn.setText(on ? "SURUS KAYDI: ACIK" : "Surus kaydi: kapali");
        Ui.setToggle(dashBtn, this, on, Ui.REC);
    }

    private void setAutoParkBtnLook() {
        if (autoParkBtn == null) return;
        boolean on = prefs.getBoolean("auto_park", false);
        autoParkBtn.setText(on ? "OTO PARK: ACIK" : "Oto park: kapali");
        Ui.setToggle(autoParkBtn, this, on, Ui.ACCENT);
    }

    private void setAkuBtnLook() {
        if (akuBtn == null) return;
        boolean on = prefs.getBoolean("aku_guard", true);
        akuBtn.setText(on ? "AKU KORUMASI: ACIK" : "Aku korumasi: kapali");
        Ui.setToggle(akuBtn, this, on, Ui.GOOD);
    }

    private void setNightBtnLook() {
        if (nightBtn == null) return;
        boolean on = prefs.getBoolean("night_adapt", true);
        nightBtn.setText(on ? "GECE ESIGI: ACIK" : "Gece esigi: kapali");
        Ui.setToggle(nightBtn, this, on, Ui.GOOD);
    }

    private void setAiBtnLook() {
        if (aiBtn == null) return;
        boolean on = prefs.getBoolean("ai_filter", true);
        aiBtn.setText(on ? "AI FILTRESI: ACIK" : "AI filtresi: kapali");
        Ui.setToggle(aiBtn, this, on, Ui.GOOD);
    }

    private void setAlarmBtnLook() {
        if (alarmBtn == null) return;
        boolean on = prefs.getBoolean("alarm", false);
        alarmBtn.setText(on ? "CAYDIRICI ALARM: ACIK" : "Caydirici alarm: kapali");
        Ui.setToggle(alarmBtn, this, on, Ui.REC);
    }

    /** Sekme degistirir: ilgili kolonu gosterir, sekme dugmelerini isaretler. */
    private void showTab(int which) {
        if (scNobet == null || scPark == null || scAyar == null) return;
        scNobet.setVisibility(which == 0 ? View.VISIBLE : View.GONE);
        scPark.setVisibility(which == 1 ? View.VISIBLE : View.GONE);
        scAyar.setVisibility(which == 2 ? View.VISIBLE : View.GONE);
        Ui.setToggle(tabNobet, this, which == 0, Ui.ACCENT);
        Ui.setToggle(tabPark, this, which == 1, Ui.ACCENT);
        Ui.setToggle(tabAyar, this, which == 2, Ui.ACCENT);
        prefs.edit().putInt("ui_tab", which).apply();
    }

    /** Kolon icine koyu, kucuk bolum etiketi ekler. */
    private void sectionLabel(LinearLayout col, String s) {
        TextView t = Ui.text(this, s, 9.5f, Ui.MUTED, true);
        col.addView(t, margin(2, 8, 0, 4));
    }

    private void updateKorumaBtn() {
        if (korumaBtn == null) return;
        boolean on = Protection.isEnabled(this);
        korumaBtn.setText(on ? "Koruma: ACIK" : "Koruma: kapali");
        Ui.setToggle(korumaBtn, this, on, Ui.GOOD);
    }

    private void bindOne(int tile) {
        TextureView tv = views[tile];
        if (tv == null || !tv.isAvailable()) return;
        SurfaceTexture st = tv.getSurfaceTexture();
        if (st == null) return;
        try {
            st.setDefaultBufferSize(1280, 720);
        } catch (Throwable ignored) {
        }
        avm.addTexture(st, map[tile]);
    }

    private void setStatus(String s) {
        runOnUiThread(() -> statusBar.setText(s));
    }

    /**
     * Tek tus: ADB'yi arar, araç ekraninda sistemin "USB hata ayiklama anahtarina
     * izin ver" penceresini acar, onaydan sonra erisilebilirlik + pil muafiyeti +
     * sarjda uyanik tutma ayarlarini yazar ve ADB yardimciyi baslatir.
     * Ekstra onay penceresi gostermez; tek gerekli dokunus araç ekranindaki
     * "Her zaman izin ver" + Onayla'dir.
     */
    private void adbOneTap() {
        if (!DeviceInfo.adbPortOpen()) {
            // adbd 5555 dinlemiyorsa izin penceresi hic cikmaz; once TestTools'ta
            // "Wireless adb debug switch" acilmali. Sifreyi uygulama kendisi alir
            // (electro.app.br SIFRE URETICI ~saatlik degisiyor), panoya kopyalar.
            otoTestToolsDialog();
            return;
        }
        Toast.makeText(this, "Araç ekraninda 'Her zaman izin ver' + Onayla'ya basin", Toast.LENGTH_LONG).show();
        runAdb("ADB araniyor; araç ekranindaki izin penceresini onaylayin...", "ADB kurulum",
                () -> AdbHelper.setup(this));
    }

    /**
     * ADB kapalıyken: güncel TestTools şifresini kendisi alır, diyalogda BÜYÜK
     * gösterir, panoya kopyalar; TestTools ekranını kullanıcı butona basınca açar.
     * (Otomatik kapatmıyoruz: kullanıcı şifreyi görüp elle de girebilsin.)
     */
    private void otoTestToolsDialog() {
        setStatus("TestTools şifresi alınıyor...");
        final String[] code = {null};
        final AlertDialog[] dlg = new AlertDialog[1];
        dlg[0] = new AlertDialog.Builder(this)
                .setTitle("ADB kapalı — TestTools şifresi")
                .setMessage("TestTools şifresi alınıyor (electro.app.br)...")
                .setPositiveButton("TestTools ekranını aç", null)
                .setNeutralButton("Kodu yenile", null)
                .setNegativeButton("Kapat", null)
                .create();
        dlg[0].show();
        dlg[0].getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (code[0] == null) {
                Toast.makeText(this, "Şifre henüz gelmedi; 'Kodu yenile'ye bas", Toast.LENGTH_SHORT).show();
                return;
            }
            OtoTestTools.copy(this, code[0]);
            dlg[0].dismiss();
            Trace.log(this, "oto", "TestTools sifresi alindi (" + code[0] + "), ekran: "
                    + BydDevTools.openAdbSettings(this));
        });
        dlg[0].getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            code[0] = null;
            if (dlg[0].isShowing()) dlg[0].setMessage("TestTools şifresi alınıyor (electro.app.br)...");
            setStatus("TestTools şifresi alınıyor...");
            loadOtoCode(code, dlg);
        });
        loadOtoCode(code, dlg);
    }

    /** Diyalog mesajında şifreyi büyük punto ile gösterir (şifre satırı: "ŞİFRE: XXXX"). */
    private void showOtoMessage(AlertDialog d, String msg) {
        try {
            if (d == null || !d.isShowing()) return;
            android.text.SpannableString ss = new android.text.SpannableString(msg);
            int i = msg.indexOf("şifresi:");
            if (i < 0) i = msg.indexOf("Şifre:");
            if (i < 0) i = msg.indexOf("ŞİFRE:");
            if (i >= 0) {
                int end = msg.indexOf('\n', i);
                if (end < 0) end = msg.length();
                ss.setSpan(new android.text.style.RelativeSizeSpan(1.8f), i, end,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ss.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), i, end,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            d.setMessage(ss);
        } catch (Throwable ignored) {
            try {
                d.setMessage(msg);
            } catch (Throwable ignored2) {
            }
        }
    }

    /** Oto TestTools şifresini alır; gelince diyalogda büyük gösterir, panoya kopyalar. */
    private void loadOtoCode(final String[] code, final AlertDialog[] dlg) {
        new Thread(() -> {
            final String c0 = OtoTestTools.fetch(this);
            runOnUiThread(() -> {
                code[0] = c0;
                boolean showing = dlg[0] != null && dlg[0].isShowing();
                boolean copied = showing && c0 != null && OtoTestTools.copy(this, c0);
                if (showing) {
                    showOtoMessage(dlg[0], (copied ? "Panoya kopyalandı.\n" : "") + OtoTestTools.steps(this, c0));
                }
                setStatus(c0 == null ? "TestTools şifresi alınamadı"
                        : "TestTools şifresi hazır: " + c0 + (copied ? " (panoda)" : ""));
                if (c0 == null) {
                    Trace.log(this, "oto", "TestTools sifresi alinamadi: " + OtoTestTools.lastError);
                    Toast.makeText(this, "TestTools şifresi alınamadı: " + OtoTestTools.lastError,
                            Toast.LENGTH_LONG).show();
                } else {
                    Trace.log(this, "oto", "TestTools sifresi alindi (" + c0 + ")");
                }
            });
        }, "oto-code").start();
    }

    /** ADB dugmesi (uzun basma): ne yapmak istedigini sorar. */
    private void adbMenu() {
        final boolean helperOn = prefs.getBoolean("adb_helper", false);
        final java.util.List<String> list = new java.util.ArrayList<>();
        list.add("Baglan + kur (ADB)");
        list.add("Tum adresleri test et (tani)");
        list.add("ADB ayarlarini ac (TestTools)");
        list.add("Diger uygulamalarin uzerinde goster ayari (ADB izni reddedilirse)");
        list.add("Cihaz bilgisi (IMEI / ulke kodu)");
        list.add("ADB tani (bagliyken)");
        list.add("Uyku tanisi (bagliyken)");
        list.add("Uyku engelle (ac/kapat)");
        list.add("BYD Auto-start ekrani (OFF olmali)");
        list.add("BYD HAL kesfi (salt okunur)");
        final java.io.File halFile = new java.io.File(AndroidHal.reportDir(this), "hal_discovery.json");
        if (halFile.isFile()) list.add("HAL raporunu log olarak telefona gonder");
        if (halFile.isFile()) list.add("HAL raporunu Download'a kaydet (dosya)");
        if (helperOn) list.add("ADB yardimciyi kapat");
        final String[] items = list.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle("ADB yardimci")
                .setItems(items, (d, w) -> {
                    String choice = items[w];
                    if (choice.startsWith("Baglan")) {
                        adbOneTap();
                    } else if (choice.startsWith("Tum adresleri")) {
                        runAdb("Adresler test ediliyor...", "ADB adres testi",
                                () -> AdbHelper.probeTable(this));
                    } else if (choice.startsWith("ADB ayarlarini")) {
                        setStatus("ADB ayarlari aciliyor...");
                        showText("ADB ayarlari", BydDevTools.openAdbSettings(this));
                    } else if (choice.startsWith("Diger uygulamalarin")) {
                        String r = BydDevTools.openOverlaySettings(this);
                        setStatus(r.replace('\n', ' '));
                        showText("Overlay ayarlari", r);
                    } else if (choice.startsWith("Cihaz bilgisi")) {
                        showText("Cihaz bilgisi", DeviceInfo.summary(this));
                    } else if (choice.startsWith("ADB tani")) {
                        runAdb("ADB tani...", "ADB tani", () -> AdbHelper.diag(this));
                    } else if (choice.startsWith("Uyku tanisi")) {
                        runAdb("Uyku tanisi toplaniyor (ADB)...", "Uyku tanisi",
                                () -> AdbHelper.sleepDiag(this), AdbHelper.sleepDiagFile(this));
                    } else if (choice.startsWith("Uyku engelle")) {
                        runAdb("Uyku engelleme degistiriliyor...", "Uyku engelle", () -> {
                            boolean want = !KeepAwake.isEnabled(this);
                            String r = KeepAwake.setEnabled(this, want);
                            ControlLoop.sendStatusAsync(this);
                            return r;
                        });
                    } else if (choice.startsWith("BYD Auto-start")) {
                        String r = BydDevTools.openAutoStart(this);
                        setStatus(r.replace('\n', ' '));
                        showText("BYD Auto-start", r);
                    } else if (choice.startsWith("BYD HAL")) {
                        runAdb("BYD HAL kesfi (salt okunur)...", "BYD HAL kesfi",
                                () -> AndroidHal.runAndSave(this), halFile);
                    } else if (choice.startsWith("HAL raporunu Download")) {
                        saveLogToDownloads(halFile, null, "hal_discovery", "application/json", ".json");
                    } else if (choice.startsWith("HAL raporunu")) {
                        try {
                            String body = readLogText(halFile);
                            showLogDialog("HAL raporu (log)", body, body, halFile,
                                    "application/json; charset=utf-8",
                                    "Kopyala ile panoya al; Gonder/Kaydet ile telefona gonder veya Download'a dosya olarak kaydet.");
                        } catch (Throwable t) {
                            showText("HAL raporu", "Rapor okunamadi: " + t.getClass().getSimpleName());
                        }
                    } else {
                            prefs.edit().putBoolean("adb_helper", false).apply();
                            AdbHelper.setHold(this, false);
                            stopService(new Intent(this, AdbHelperService.class));
                            // Yardimci kapatilinca "sarjda ekrani acik tut" ayarini geri al.
                            new Thread(() -> {
                                try {
                                    AdbClient cl = AdbHelper.conn(this);
                                    if (cl != null) {
                                        cl.shell("settings put global stay_on_while_plugged_in 0", 5000);
                                        cl.shell("svc power stayon false", 5000);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }, "adb-stayon-off").start();
                            setStatus("ADB yardimci kapatildi");
                            Toast.makeText(this, "ADB yardimci kapatildi; arka planda ADB denemesi yapilmaz",
                                    Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Kapat", null)
                .show();
    }

    /** Uzun suren islemi arka planda calistirir; hemen durum yazar, sonucu pencerede gosterir. */
    private void runAdb(String progress, String title, java.util.concurrent.Callable<String> job) {
        runAdb(progress, title, job, null);
    }

    /** Ustteki gibi; paylasilabilir bir rapor dosyasi varsa pencerede "JSON paylas" dugmesi ekler. */
    private void runAdb(String progress, String title, java.util.concurrent.Callable<String> job,
                        final java.io.File shareFile) {
        setStatus(progress);
        Toast.makeText(this, progress, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String r;
            try {
                r = job.call();
            } catch (Throwable e) {
                r = "HATA: " + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : " " + e.getMessage());
            }
            final String out = r == null ? "(bos sonuc)" : r;
            runOnUiThread(() -> {
                setStatus(title + ": " + out.replace('\n', ' '));
                updateKorumaBtn();
                if (shareFile != null && shareFile.isFile()) {
                    // Raporu sistem paylasim ekranina vermek yerine uygulama
                    // icinde log olarak goster: tam metin + Kopyala + telefona gonder.
                    String body;
                    try {
                        body = out + "\n\n--- tam rapor (" + shareFile.getName() + ") ---\n"
                                + readLogText(shareFile);
                    } catch (Throwable t) {
                        body = out + "\n\n(rapor okunamadi: " + t.getClass().getSimpleName() + ")";
                    }
                    String preview = body.length() > 200000
                            ? body.substring(0, 200000) + "\n...(kisaltildi; tamami dosyada)"
                            : body;
                    showLogDialog(title, preview, body, shareFile,
                            title.startsWith("Uyku") ? "text/plain; charset=utf-8" : "application/json; charset=utf-8",
                            body.length() > 200000
                                    ? "Metin kisaltildi; dosyanin tamami Gonder/Kaydet (telefon eki veya Download dosyasi) ile alinir."
                                    : "Kopyala ile panoya al; Gonder/Kaydet ile telefona gonder veya Download'a dosya olarak kaydet.");
                } else {
                    showText(title, out);
                }
            });
        }, "adb-ui").start();
    }

    /** Kaydirilabilir, secilebilir metin penceresi. */
    private void showText(String title, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11f);
        tv.setTextIsSelectable(true);
        tv.setPadding(16, 16, 16, 16);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("Kapat", null)
                .setNegativeButton("Kopyala", (d, w) -> copyToClipboard(text, "Metin panoya kopyalandi (" + text.length() + " karakter)"));
        b.show();
    }

    /**
     * Telefonla eslestirme: komut anahtarini 8 karakterlik tek kullanimlik
     * kodla sifreleyip ntfy konusuna "ESLESTIRME" olarak gonderir. Telefondaki
     * PWA ayni kodu girip anahtari cozer; 32 karakterlik anahtar telefona elle
     * yazilmaz. Imza zorunlulugu degismez; yalnizca anahtarin tasinmasi kolaylasir.
     */
    private void pairPhone() {
        String k = cmdKeyEdit.getText().toString().trim();
        if (k.isEmpty() || CmdAuth.weak(k)) {
            k = CmdAuth.generateKey();
            cmdKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT);
            cmdKeyEdit.setText(k);
        }
        // Anahtar zaten kayitliysa nonce defterini bosuna sifirlama.
        if (!k.equals(CmdAuth.key(this))) {
            String err = CmdAuth.setKey(this, k);
            if (err != null) {
                setStatus("Komut anahtari: " + err);
                return;
            }
        }
        final String key = k;
        final String code = Pairing.generateCode();
        final String pretty = code.substring(0, 4) + "-" + code.substring(4);
        final String srv = Ntfy.fromPrefs(prefs);
        String t = prefs.getString("ntfy_topic", "");
        final String tp = t.isEmpty() ? Ntfy.DEFAULT_TOPIC : t;
        final String info = "Telefondaki Nobetci PWA'da Ayarlar > Komut Guvenligi > "
                + "Eslestirme kodu alanina bu 8 haneyi yazip 'Kodu al'a bas.\n\n"
                + "Kod 15 dakika gecerli ve tek kullanimliktir; her denemede yeni kod uretilir. "
                + "Anahtar ntfy'ye sifreli gider.\n\nDurum: ";
        final TextView tv = new TextView(this);
        tv.setTextIsSelectable(true);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextSize(13f);
        int pad = Ui.dp(this, 16);
        tv.setPadding(pad, pad, pad, pad);
        tv.setText("Eslestirme kodu:\n\n    " + pretty + "\n\n" + info + "Telefona gonderiliyor...");
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Telefonla eslestir")
                .setView(tv)
                .setPositiveButton("Kapat", null)
                .setNegativeButton("Kopyala", (d, w) ->
                        copyToClipboard(pretty, "Eslestirme kodu kopyalandi"))
                .create();
        dlg.show();
        Trace.log(this, "eslestirme", "kod uretildi (konu=" + tp + ")");
        new Thread(() -> {
            String res;
            try {
                String blob = Pairing.encode(code, key, tp, System.currentTimeMillis() / 1000);
                res = Ntfy.sendRaw(srv, tp, Pairing.TITLE, blob);
                Trace.log(this, "eslestirme", "ntfy sonucu: " + res);
            } catch (Throwable e) {
                res = "hata: " + e.getClass().getSimpleName();
                Trace.log(this, "eslestirme", "gonderilemedi: " + res);
            }
            final String r = res == null ? "hata: bos yanit" : res;
            final boolean ok = r.startsWith("ok");
            final String durum = ok
                    ? "Gonderildi (" + r + "). Telefonda kodu gir."
                    : "Gonderilemedi: " + r
                      + " — ntfy sunucu/konu ayarini ve aracin internetini kontrol et.";
            runOnUiThread(() -> {
                tv.setText("Eslestirme kodu:\n\n    " + pretty + "\n\n" + info + durum);
                if (ok) setStatus("Eslestirme kodu telefona gonderildi.");
            });
        }, "pair-send").start();
    }

    private void copyToClipboard(String text, String toast) {
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Nobetci", text));
            }
            Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "Kopyalanamadi: " + t.getClass().getSimpleName(), Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Dosyayi ntfy konusuna ek olarak gonderir (telefon bildirimindeki ek
     * baglantisiyla acilir). Web veya sistem paylasim ekrani gerekmez.
     */
    private void sendLogToPhone(final java.io.File f, final String title, final String caption, final String mime) {
        if (f == null || !f.isFile()) {
            Toast.makeText(this, "Gonderilecek dosya yok", Toast.LENGTH_SHORT).show();
            return;
        }
        final String srv = Ntfy.fromPrefs(prefs);
        final String tp = prefs.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
        if (tp == null || tp.trim().isEmpty()) {
            Toast.makeText(this, "ntfy konu adi bos (Ayarlar)", Toast.LENGTH_LONG).show();
            return;
        }
        setStatus("Telefona gonderiliyor: " + f.getName() + "...");
        Toast.makeText(this, "Telefona gonderiliyor...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String r = new Ntfy(srv, tp).sendFile(f, title, caption, 3, mime);
            boolean ok = r != null && r.startsWith("ok");
            Trace.log(this, "paylas", "ntfy " + f.getName() + " (" + Store.human(f.length()) + "): " + r);
            final String res = r;
            runOnUiThread(() -> {
                setStatus("Telefona gonderim: " + (ok ? "OK" : "HATA") + " " + res);
                Toast.makeText(this, ok ? "Telefona gonderildi (" + f.getName() + ")"
                        : "Gonderilemedi: " + res, Toast.LENGTH_LONG).show();
            });
        }, "log-send").start();
    }

    /**
     * Park logunu (durum ozeti + tam log + varsa onceki log) arac uzerinden
     * paylasilabilir/kopyalanabilir hale getirir; Web, ntfy veya ADB gerekmez.
     */
    private void shareLog() {
        setStatus("Log hazirlaniyor...");
        new Thread(() -> {
            String report;
            String err = null;
            final java.io.File snap = new java.io.File(AndroidHal.reportDir(this), "park_log.txt");
            try {
                java.io.File log = new java.io.File(Store.sub(this, "park"), "log.txt");
                java.io.File old = new java.io.File(log.getParentFile(), "log_eski.txt");
                StringBuilder sb = new StringBuilder();
                sb.append("NOBETCI TANI LOGU\n");
                sb.append("tarih: ").append(new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date())).append('\n');
                sb.append("surum: ").append(Diag.appVersion(this)).append('\n');
                sb.append("pid: ").append(android.os.Process.myPid())
                        .append(" uptime=").append(android.os.SystemClock.elapsedRealtime() / 1000).append("sn\n");
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                sb.append("ekran: ").append(pm != null && pm.isInteractive() ? "ACIK" : "kapali").append('\n');
                sb.append("log dosyasi: ").append(log.getAbsolutePath())
                        .append(" (").append(Store.human(log.length())).append(")\n\n");
                sb.append("--- durum / tani ---\n").append(Status.diag(this)).append("\n\n");
                if (old.isFile() && old.length() > 0) {
                    sb.append("--- onceki log (log_eski.txt, ").append(Store.human(old.length())).append(") ---\n")
                            .append(readLogText(old)).append("\n\n");
                }
                sb.append("--- park log (log.txt) ---\n");
                if (log.isFile()) sb.append(readLogText(log));
                else sb.append("(park log yok - Park Nobeti henuz calismadi)\n");
                report = sb.toString();
                java.io.File dir = AndroidHal.reportDir(this);
                if (!dir.exists()) dir.mkdirs();
                java.io.FileOutputStream fos = new java.io.FileOutputStream(snap, false);
                fos.write(report.getBytes("UTF-8"));
                fos.close();
            } catch (Throwable t) {
                err = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : " " + t.getMessage());
                report = "Log hazirlanamadi: " + err;
            }
            final String full = report;
            final String e = err;
            runOnUiThread(() -> {
                setStatus(e == null ? "Log hazir (" + Store.human(full.getBytes().length) + ")"
                        : "Log hatasi: " + e);
                int n = full.length();
                String preview = n > 12000
                        ? "(...ilk " + (n - 12000) + " karakter dosyada; asagida son 12000 karakter...)\n"
                                + full.substring(n - 12000)
                        : full;
                showLogDialog("Park logu", preview, full, e == null && snap.isFile() ? snap : null,
                        "text/plain; charset=utf-8",
                        e == null && snap.isFile()
                                ? "Kopyala ile panoya al; Gonder/Kaydet ile telefona gonder veya Download'a dosya olarak kaydet."
                                : "Log hazirlanamadi: " + e);
            });
        }, "log-share").start();
    }

    private static String readLogText(java.io.File f) throws java.io.IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] b = new byte[(int) Math.min(f.length(), 1024 * 1024L)];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
            return new String(b, 0, off, "UTF-8");
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Log/rapor penceresi: metin goruntusu + Kopyala + (dosya varsa) ntfy ile
     * telefona gonder. Sistem paylasim ekranina (ACTION_SEND) bagimli degildir.
     */
    private void showLogDialog(final String title, final String preview, final String fullText,
                               final java.io.File sendFile, final String mime, final String hint) {
        TextView tv = new TextView(this);
        tv.setText(preview);
        tv.setTextSize(10f);
        tv.setTextIsSelectable(true);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setPadding(16, 16, 16, 16);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title + " (" + Store.human(fullText.getBytes().length) + ")")
                .setView(sv)
                .setPositiveButton("Kapat", null)
                .setNegativeButton("Kopyala",
                        (d, w) -> copyToClipboard(fullText, "Panoya kopyalandi (" + fullText.length() + " karakter)"));
        if (sendFile != null && sendFile.isFile()) {
            final boolean isPark = title.startsWith("Park");
            final boolean isSleep = title.startsWith("Uyku");
            final String baseName = isPark ? "nobetci_log" : (isSleep ? "uyku_tanisi" : "hal_discovery");
            final String sendTitle = isPark ? "TANI LOG" : (isSleep ? "UYKU TANISI" : "HAL RAPORU");
            final String ext = (isPark || isSleep) ? ".txt" : ".json";
            b.setNeutralButton("Gonder/Kaydet", (d, w) -> new AlertDialog.Builder(this)
                    .setTitle("Ne yapilsin?")
                    .setItems(new String[]{"Telefona gonder (ntfy eki)", "Dosyaya kaydet (Download)"}, (dd, which) -> {
                        if (which == 0) {
                            sendLogToPhone(sendFile, sendTitle, hint, mime);
                        } else {
                            saveLogToDownloads(sendFile, fullText, baseName, mime, ext);
                        }
                    })
                    .setNegativeButton("Iptal", null)
                    .show());
        }
        b.setMessage(hint);
        b.show();
    }

    /**
     * Log/raporu kullanicinin gorebilecegi Download klasorune kaydeder.
     * Android 10+ icin MediaStore (izin gerekmez); Android 8-9 icin dogrudan
     * ortak Download klasoru (WRITE_EXTERNAL_STORAGE izni gerekir).
     * Basarili olursa kaydedilen tam yolu dondurur, hata halinde "HATA: ...".
     */
    private String saveLogToDownloads(java.io.File src, String text, String baseName,
                                      String mime, String ext) {
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
        String fileName = baseName + "_" + stamp + ext;
        byte[] data;
        try {
            data = src != null && src.isFile() ? java.nio.file.Files.readAllBytes(src.toPath())
                    : text.getBytes("UTF-8");
        } catch (Throwable t) {
            data = text == null ? new byte[0] : text.getBytes();
        }
        String result;
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            result = saveViaMediaStore(fileName, mime, data);
        } else {
            result = saveToPublicDownloads(fileName, data);
        }
        Trace.log(this, "paylas", "dosya kaydet " + fileName + " -> " + result);
        setStatus("Dosya kaydet: " + result);
        Toast.makeText(this, "Dosya kaydet: " + result, Toast.LENGTH_LONG).show();
        return result;
    }

    private String saveViaMediaStore(String fileName, String mime, byte[] data) {
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, mime == null ? "application/octet-stream" : mime.split(";")[0]);
            cv.put(android.provider.MediaStore.Downloads.IS_PENDING, 1);
            android.content.ContentResolver cr = getContentResolver();
            Uri item = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (item == null) return "HATA: Download kaydi acilamadi";
            try (java.io.OutputStream os = cr.openOutputStream(item)) {
                if (os == null) throw new java.io.IOException("cikis akisi yok");
                os.write(data);
                os.flush();
            }
            cv.clear();
            cv.put(android.provider.MediaStore.Downloads.IS_PENDING, 0);
            cr.update(item, cv, null, null);
            return "Download/" + fileName + " (" + Store.human(data.length) + ")";
        } catch (Throwable t) {
            return "HATA: " + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " " + t.getMessage());
        }
    }

    private String saveToPublicDownloads(String fileName, byte[] data) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23
                    && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 11);
                return "HATA: depolama izni yok; izni verip tekrar dene";
            }
            java.io.File dir = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) return "HATA: Download klasoru bulunamadi";
            if (!dir.exists() && !dir.mkdirs()) return "HATA: Download klasoru olusturulamadi";
            java.io.File out = new java.io.File(dir, fileName);
            java.io.FileOutputStream fos = new java.io.FileOutputStream(out, false);
            try {
                fos.write(data);
                fos.flush();
            } finally {
                fos.close();
            }
            try {
                android.media.MediaScannerConnection.scanFile(this,
                        new String[]{out.getAbsolutePath()}, null, null);
            } catch (Throwable ignored) {
            }
            return out.getAbsolutePath() + " (" + Store.human(data.length) + ")";
        } catch (Throwable t) {
            return "HATA: " + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " " + t.getMessage());
        }
    }

    private void startAll() {
        boolean ok = Cam.ensureOpen();
        if (!BydAvm.ready()) {
            setStatus("Kamera koprusu yuklenemedi: " + BydAvm.status());
            return;
        }
        if (!ok) {
            setStatus("Kamera acilamadi.");
            return;
        }
        started = true;
        explicitStop = false;
        startKeepAlive();
        setStatus("Kamera id=" + avm.id() + " acildi.");

        ui.postDelayed(() -> {
            for (int i = 0; i < TILE_COUNT; i++) bindOne(i);
            boolean s = avm.startPreview();
            setStatus("Kamera id=" + avm.id() + " | preview=" + s
                    + " | " + Store.describe(this));
        }, 700);
    }

    private void checkLiveness() {
        if (!visible) return; // ekran yokken kamerayi kapatip yeniden acma (thrash etme)
        long now = System.currentTimeMillis();
        boolean stale = true;
        for (int i = 0; i < TILE_COUNT; i++) {
            if (now - lastUpdate[i] < 3500) {
                stale = false;
                break;
            }
        }
        if (!stale) return;
        setStatus("Kamera akisi durdu, yeniden aciliyor...");
        new Thread(() -> {
            avm.close();
            if (avm.openFirst()) {
                ui.postDelayed(() -> {
                    for (int i = 0; i < TILE_COUNT; i++) bindOne(i);
                    avm.startPreview();
                    setStatus("Kamera yeniden acildi (id=" + avm.id() + ")");
                }, 400);
            } else {
                setStatus("Kamera yeniden acilamadi (arac uyku/guc).");
            }
        }).start();
    }

    private void stopAll() {
        explicitStop = true;
        setSentry(false);
        recording = false;
        avm.close();
        started = false;
        setStatus("Durduruldu.");
    }

    private void setSentry(boolean on) {
        setSentry(on, true);
    }

    private void setSentry(boolean on, boolean persist) {
        sentryOn = on;
        AppState.sentryOn = on;
        setSentryBtnLook();
        if (persist) {
            prefs.edit().putBoolean("sentry_on", on).apply();
        }
        ui.removeCallbacks(sampleTask);
        ui.removeCallbacks(sentryStart);
        if (on) {
            if (!started) startAll();
            for (int i = 0; i < TILE_COUNT; i++) prevTiny[i] = null;
            lastEventMs = System.currentTimeMillis();
            setStatus("Nobetci " + (SENTRY_DELAY_MS / 1000) + " sn sonra kayda baslayacak...");
            ui.postDelayed(sentryStart, SENTRY_DELAY_MS);
        } else {
            setStatus("Nobetci kapali.");
        }
        sendStatusNow();
    }

    private double threshold() {
        int p = sensBar.getProgress();
        return 0.055 - (p / 100.0) * 0.05;
    }

    /** 3x3 bolge editoru: kapatilan bolgelerdeki hareket sayilmaz (agac/golge vs). */
    private void showZoneEditor() {
        final int[] mask = {Motion.zoneMask(this)};
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(Ui.dp(this, 18), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 2));
        TextView hint = Ui.text(this,
                "Kapali bolgelerdeki hareket SAYILMAZ. Gokyuzu/agac kaynakli yanlis alarm icin ust satiri kapatabilirsin.",
                10f, Ui.MUTED, false);
        hint.setMaxLines(2);
        wrap.addView(hint, margin(0, 0, 0, 8));
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        final Button[][] cells = new Button[3][3];
        for (int r = 0; r < 3; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c2 = 0; c2 < 3; c2++) {
                final int bit = r * 3 + c2;
                Button cell = Ui.button(this, "", 10f);
                cells[r][c2] = cell;
                updateZoneCell(cell, mask[0], bit);
                cell.setOnClickListener(v -> {
                    mask[0] ^= (1 << bit);
                    prefs.edit().putInt("zones", mask[0]).apply();
                    for (int rr = 0; rr < 3; rr++) {
                        for (int cc = 0; cc < 3; cc++) {
                            updateZoneCell(cells[rr][cc], mask[0], rr * 3 + cc);
                        }
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f);
                lp.setMargins(Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2));
                row.addView(cell, lp);
            }
            grid.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        wrap.addView(grid);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Hareket bolgeleri")
                .setView(wrap)
                .setPositiveButton("Tamam", (d, w) -> setStatus("Bolgeler kaydedildi."))
                .setNegativeButton("Tumu acik", (d, w) -> {
                    prefs.edit().putInt("zones", 511).apply();
                    setStatus("Tum bolgeler acik.");
                })
                .show();
    }

    private void updateZoneCell(Button cell, int mask, int bit) {
        boolean on = ((mask >> bit) & 1) != 0;
        cell.setText(on ? "ACIK" : "KAPALI");
        Ui.setToggle(cell, this, on, Ui.GOOD);
    }

    // ================= AYARLAR PANELI =================

    private void showSettings() {
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 4));

        wrap.addView(settingRow("Oto park",
                "Ekran 90 sn kapali kalirsa park nobeti baslar, acilinca durur.",
                "auto_park", false, Ui.ACCENT), margin(0, 0, 0, 6));
        wrap.addView(settingRow("Aku korumasi",
                "12V " + SentinelService.AKU_LOW_V + "V altina duserse kayit durur, akuyu korur.",
                "aku_guard", true, Ui.GOOD), margin(0, 0, 0, 6));
        wrap.addView(settingRow("Gece esigi",
                "Karanlik karelerde hareket esigi otomatik yukselir (yanlis alarm azalir).",
                "night_adapt", true, Ui.GOOD), margin(0, 0, 0, 6));

        // Bolge satiri: sec dugmesi bolge editorunu acar
        LinearLayout zoneRow = new LinearLayout(this);
        zoneRow.setOrientation(LinearLayout.HORIZONTAL);
        zoneRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout zt = new LinearLayout(this);
        zt.setOrientation(LinearLayout.VERTICAL);
        zt.addView(Ui.text(this, "Hareket bolgeleri", 12f, Ui.TEXT, true));
        TextView zd = Ui.text(this, "Yanlis alarm azaltmak icin 3x3 bolge secimi.", 9f, Ui.MUTED, false);
        zd.setMaxLines(2);
        zt.addView(zd);
        zoneRow.addView(zt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button zb = Ui.button(this, "SEC", 10f);
        zb.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            showZoneEditor();
        });
        LinearLayout.LayoutParams zlp = new LinearLayout.LayoutParams(Ui.dp(this, 86), ViewGroup.LayoutParams.WRAP_CONTENT);
        zlp.setMargins(Ui.dp(this, 10), 0, 0, 0);
        zoneRow.addView(zb, zlp);
        wrap.addView(zoneRow, margin(0, 0, 0, 2));

        holder[0] = new AlertDialog.Builder(this)
                .setTitle("Ayarlar")
                .setView(wrap)
                .setPositiveButton("Tamam", (d, w) -> setStatus("Ayarlar kaydedildi."))
                .show();
    }

    /** Ayar satiri: baslik + aciklama + ac/kapa dugmesi. */
    private View settingRow(String title, String desc, final String key, boolean def, int color) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.addView(Ui.text(this, title, 12f, Ui.TEXT, true));
        TextView d = Ui.text(this, desc, 9f, Ui.MUTED, false);
        d.setMaxLines(2);
        txt.addView(d);
        row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final boolean[] on = {prefs.getBoolean(key, def)};
        Button t = Ui.button(this, "", 10f);
        Runnable look = () -> {
            t.setText(on[0] ? "ACIK" : "KAPALI");
            Ui.setToggle(t, this, on[0], color);
        };
        look.run();
        t.setOnClickListener(v -> {
            on[0] = !on[0];
            prefs.edit().putBoolean(key, on[0]).apply();
            look.run();
            afterSettingChange(key, on[0]);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 86), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, 10), 0, 0, 0);
        row.addView(t, lp);
        return row;
    }

    /** Ayar degisince yan etkiler. */
    private void afterSettingChange(String key, boolean on) {
        if ("auto_park".equals(key)) {
            setAutoParkBtnLook();
            setStatus(on ? "Oto park acildi." : "Oto park kapatildi.");
            sendStatusNow();
        } else if ("aku_guard".equals(key)) {
            if (!on) {
                // Koruma kapatildi: bekleme durumunu temizle, park nobeti devam etsin.
                prefs.edit().putBoolean("aku_low", false).apply();
                if (prefs.getBoolean(SentinelService.PREF_AUTO, false)) SentinelService.start(this);
            }
            setStatus(on ? "Aku korumasi acildi." : "Aku korumasi kapatildi.");
        } else if ("night_adapt".equals(key)) {
            setStatus(on ? "Gece esigi acildi." : "Gece esigi kapatildi.");
        }
    }

    private void sampleAndDetect() {
        if (!started) return;
        double worst = 0;
        int worstTile = -1;
        double worstLuma = 255;
        int zoneMask = Motion.zoneMask(this);
        for (int i = 0; i < TILE_COUNT; i++) {
            TextureView tv = views[i];
            if (tv == null || !tv.isAvailable()) continue;
            Bitmap tiny;
            try {
                tiny = tv.getBitmap(48, 27);
            } catch (Throwable t) {
                continue;
            }
            if (tiny == null) continue;
            double d = Motion.diffZoned(prevTiny[i], tiny, zoneMask);
            double lu = Motion.meanLuma(tiny);
            prevTiny[i] = tiny;
            if (d > worst) {
                worst = d;
                worstTile = i;
                worstLuma = lu;
            }
        }
        double th = threshold() * (Motion.nightOn(this) ? Motion.nightFactor(worstLuma) : 1.0);
        if (worst > th) {
            long now = System.currentTimeMillis();
            if (now - lastEventMs > 30000) {
                lastEventMs = now;
                eventCount++;
                final int tile = worstTile;
                String camName = AVM_NAMES[map[tile] - 1];
                String reason = camName + " kamerada hareket (skor="
                        + String.format(Locale.US, "%.3f", worst) + "/esik="
                        + String.format(Locale.US, "%.3f", th) + ")";
                setStatus("OLAY #" + eventCount + ": " + reason);
                captureAndSend(eventCount, tile, reason);
                startVideo(tile, 8);
            }
        }
    }

    private double diff(Bitmap a, Bitmap b) {
        return Motion.diffZoned(a, b, 511);
    }

    private Bitmap grab(int tile) {
        TextureView tv = views[tile];
        if (tv == null || !tv.isAvailable()) return null;
        try {
            return tv.getBitmap(960, 540);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Sadece tetiklenen kameranin karesini kaydeder + uzaktan bildirim. */
    private void captureAndSend(int ev, int tile, String reason) {
        final String cam = AVM_NAMES[map[tile] - 1];
        new Thread(() -> {
            refreshDirs();
            Bitmap bmp = grab(tile);
            File saved = null;
            if (bmp != null) {
                try {
                    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
                    File f = new File(photoDir, cam + "_olay" + ev + "_" + ts + ".jpg");
                    FileOutputStream fos = new FileOutputStream(f);
                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos);
                    fos.close();
                    saved = f;
                    appendEvent(f.getName());
                    Store.trim(photoDir, videoDir);
                } catch (Throwable ignored) {
                }
            }
            // AI insan/arac filtresi: hedef yoksa uzak bildirim + yerel bildirim bastirilir.
            boolean allow = true;
            try {
                if (saved != null && Ai.enabled(MainActivity.this)) {
                    String v = Ai.verdict(MainActivity.this, saved);
                    if (v != null && v.isEmpty()) {
                        allow = false;
                        setStatus("AI: insan/arac yok, bildirim bastirildi (" + cam + ")");
                    } else if (v != null) {
                        setStatus("AI: " + v + " (" + cam + ")");
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!allow) return;
            if (ntfy != null && ntfy.configured()) {
                String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                String cap = "OLAY #" + ev + " | cam=" + cam + " | " + reason + " | " + when;
                String r = saved != null
                        ? ntfy.sendPhoto(saved, cam + " hareket", cap, 4)
                        : ntfy.sendMessage(cam + " hareket", cap, 4);
                setStatus("ntfy: " + shortStr(r));
            }
            notifyEvent(reason);
        }).start();
    }

    /** channel: -1 = tum kanallar, >=0 = sadece o ekran kutlesi. */
    private void startVideo(int tile, int seconds) {
        if (recording) {
            setStatus("Zaten video kaydediliyor.");
            return;
        }
        recording = true;
        recCam = tile < 0 ? "4 kanal" : AVM_NAMES[map[tile] - 1];
        AppState.recording = true;
        AppState.recCam = recCam;
        refreshTiles();
        sendStatusNow();
        new Thread(() -> recordLoop(tile, seconds)).start();
    }

    private void recordLoop(int tile, int seconds) {
        refreshDirs();
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        VideoRecorder[] recs = new VideoRecorder[TILE_COUNT];
        int from = tile < 0 ? 0 : tile;
        int to = tile < 0 ? TILE_COUNT - 1 : tile;
        for (int i = from; i <= to; i++) {
            String cam = AVM_NAMES[map[i] - 1];
            File f = new File(videoDir, cam + "_" + ts + ".mp4");
            recs[i] = new VideoRecorder(f, VIDEO_W, VIDEO_H, VIDEO_FPS, 1_200_000);
            recs[i].start();
        }
        setStatus("Video: " + (tile < 0 ? "4 kanal" : AVM_NAMES[map[tile] - 1])
                + " / " + seconds + "sn");

        long endAt = System.currentTimeMillis() + seconds * 1000L;
        long frameGap = 1000L / VIDEO_FPS;
        while (System.currentTimeMillis() < endAt && recording) {
            long t0 = System.currentTimeMillis();
            for (int i = from; i <= to; i++) {
                Bitmap bmp = null;
                try {
                    TextureView tv = views[i];
                    if (tv != null && tv.isAvailable()) bmp = tv.getBitmap(VIDEO_W, VIDEO_H);
                } catch (Throwable ignored) {
                }
                if (bmp != null) recs[i].addFrame(bmp);
            }
            long spent = System.currentTimeMillis() - t0;
            long sleep = frameGap - spent;
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        int vidOk = 0, vidTotal = 0;
        for (int i = from; i <= to; i++) {
            if (recs[i] == null) continue;
            vidTotal++;
            if (recs[i].stop()) vidOk++;
        }
        AppState.lastRecResult = vidOk > 0
                ? RecOutcome.result(true, vidOk + "/" + vidTotal + " video", "")
                : RecOutcome.result(false, "", "video kaydi tamamlanmadi");
        Diag.event(this, "rec", vidOk > 0 ? "info" : "warn", vidOk > 0 ? "VIDEO_OK" : "VIDEO_FAIL",
                vidOk + "/" + vidTotal);
        recording = false;
        recCam = "";
        AppState.recording = false;
        AppState.recCam = "";
        ui.post(() -> refreshTiles());
        sendStatusNow();
        int deleted = Store.trim(photoDir, videoDir);
        setStatus("Video bitti. Kullanilan=" + Store.human(Store.sizeOf(photoDir) + Store.sizeOf(videoDir))
                + (deleted > 0 ? " | " + deleted + " eski dosya silindi" : ""));
    }

    private void appendEvent(String name) {
        try {
            File f = new File(photoDir, "olaylar.txt");
            FileOutputStream fos = new FileOutputStream(f, true);
            String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                    + "  " + name + "\n";
            fos.write(line.getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(
                    "nobetci", "Nobetci", NotificationManager.IMPORTANCE_HIGH);
            nm.createNotificationChannel(ch);
        }
    }

    private void notifyEvent(String reason) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            Intent i = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, "nobetci")
                    : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle("Aracinizda hareket: " + reason.split(" kamerada")[0])
                    .setContentText(reason)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(1001, b.build());
        } catch (Throwable ignored) {
        }
    }

    private String shortStr(String s) {
        if (s == null) return "";
        return s.length() > 120 ? s.substring(0, 120) + "..." : s;
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        AppState.activityVisible = true;
        // Uzaktan (PWA) degistirilmis olabilecek ayar dugmelerini tazele
        setAiBtnLook();
        setAlarmBtnLook();
        setAkuBtnLook();
        setNightBtnLook();
        if (autoParkBtn != null) setAutoParkBtnLook();
        // Koruma penceresi acikken ust uste pencere acmamak icin onu bekle.
        if (!protDialogShowing) askBatteryExemptionIfNeeded();
    }

    @Override
    protected void onPause() {
        super.onPause();
        visible = false;
        AppState.activityVisible = false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(sampleTask);
        ui.removeCallbacks(sentryStart);
        ui.removeCallbacks(watchdog);
        ui.removeCallbacks(trimTask);
        try {
            unregisterReceiver(cmdReceiver);
        } catch (Throwable ignored) {
        }
        // Kullanici acikca "Durdur" demediyse ya da park nobeti aciksa kamerayi kapatma.
        boolean parkActive = prefs.getBoolean(SentinelService.PREF_AUTO, false);
        if (explicitStop && !parkActive) {
            recording = false;
            AppState.recording = false;
            AppState.recCam = "";
            avm.close();
        }
    }
}
