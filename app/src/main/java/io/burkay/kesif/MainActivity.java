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
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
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
    private Button sentryBtn;
    private Button storageBtn;
    private Button parkBtn;
    private Button diskBtn;
    private Button korumaBtn;
    private SeekBar sensBar;
    private EditText topicEdit;
    private EditText serverEdit;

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
            SentinelService.start(this);
        }
    }

    private void loadMap() {
        for (int i = 0; i < TILE_COUNT; i++) {
            map[i] = prefs.getInt("map_" + i, DEFAULT_MAP[i]);
            if (map[i] < 1 || map[i] > 5) map[i] = DEFAULT_MAP[i];
        }
    }

    private void saveMap() {
        SharedPreferences.Editor e = prefs.edit();
        for (int i = 0; i < TILE_COUNT; i++) e.putInt("map_" + i, map[i]);
        e.apply();
    }

    private void loadNtfy() {
        ntfy = new Ntfy(prefs.getString("ntfy_server", "https://ntfy.sh"),
                prefs.getString("ntfy_topic", ""));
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
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Koruma gerekli")
                    .setMessage("Uygulamanin ARAÇ KAPALIYKEN kapanmamasi icin "
                            + "\"Erişilebilirlik\" servisini acmalisin.\n\n"
                            + "Ayarlar > Erişilebilirlik > Nobetci koruma.\n"
                            + "Menu gorunmuyorsa 'Ayarlari ac' dene; olmazsa bu adimi atla.")
                    .setPositiveButton("Ayarlari ac", (d, w) -> {
                        try {
                            startActivity(new android.content.Intent(
                                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        } catch (Throwable ignored) {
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

    private void togglePark() {        boolean auto = prefs.getBoolean(SentinelService.PREF_AUTO, false);
        if (auto) {
            SentinelService.stop(this);
            prefs.edit().putBoolean(SentinelService.PREF_AUTO, false).apply();
            parkBtn.setText("Park Nobeti: KAPALI");
            setStatus("Park nobeti durduruldu.");
        } else {
            stopAll(); // onizlemeyi birak, kamerayi park nobetine devret
            SentinelService.start(this);
            prefs.edit().putBoolean(SentinelService.PREF_AUTO, true).apply();
            parkBtn.setText("Park Nobeti: ACIK");
            setStatus("Park nobeti acik (ekransiz kayit). Araci birakabilirsin.");
        }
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
        return prefs.getString("ntfy_server", "https://ntfy.sh");
    }

    private String ntfyTopic() {
        return prefs.getString("ntfy_topic", "");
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

    private void sendStatusNow() {
        ControlLoop.sendStatus();
    }

    private int liveCount() {
        long now = System.currentTimeMillis();
        int n = 0;
        for (int i = 0; i < TILE_COUNT; i++) {
            if (now - lastUpdate[i] < 3000) n++;
        }
        return n;
    }

    private int wifiRssi() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return -127;
            WifiInfo wi = wm.getConnectionInfo();
            return wi == null ? -127 : wi.getRssi();
        } catch (Throwable t) {
            return -127;
        }
    }

    private boolean wifiConnected() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return false;
            WifiInfo wi = wm.getConnectionInfo();
            return wi != null && wi.getNetworkId() != -1;
        } catch (Throwable t) {
            return false;
        }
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

        LinearLayout bar = new LinearLayout(this);
        Button start = new Button(this);
        start.setText("Baslat");
        Button stop = new Button(this);
        stop.setText("Durdur");
        sentryBtn = new Button(this);
        sentryBtn.setText(prefs.getBoolean("sentry_on", false)
                ? "Nobetci: ACIK" : "Nobetci: KAPALI");
        Button videoBtn = new Button(this);
        videoBtn.setText("Video 10sn");
        storageBtn = new Button(this);
        storageBtn.setTextSize(10f);
        parkBtn = new Button(this);
        parkBtn.setTextSize(10f);
        parkBtn.setText(prefs.getBoolean(SentinelService.PREF_AUTO, false)
                ? "Park Nobeti: ACIK" : "Park Nobeti: KAPALI");
        diskBtn = new Button(this);
        diskBtn.setText("Disk testi");
        diskBtn.setTextSize(10f);
        Button updateBtn = new Button(this);
        updateBtn.setText("Guncelle");
        updateBtn.setTextSize(10f);
        korumaBtn = new Button(this);
        korumaBtn.setText(Protection.isEnabled(this) ? "Koruma: ACIK" : "Koruma: kapali");
        korumaBtn.setTextSize(10f);
        Button adbBtn = new Button(this);
        adbBtn.setText("ADB yardimci");
        adbBtn.setTextSize(10f);
        bar.addView(start);
        bar.addView(stop);
        bar.addView(sentryBtn);
        bar.addView(videoBtn);
        bar.addView(storageBtn);
        bar.addView(parkBtn);
        bar.addView(diskBtn);
        bar.addView(updateBtn);
        bar.addView(korumaBtn);
        bar.addView(adbBtn);

        statusBar = new TextView(this);
        statusBar.setTextSize(11f);
        statusBar.setText("Hazir. Kayit: " + Store.describe(this));
        statusBar.setPadding(12, 4, 12, 4);

        LinearLayout sensRow = new LinearLayout(this);
        TextView sensLabel = new TextView(this);
        sensLabel.setText("Hassasiyet");
        sensLabel.setTextSize(12f);
        sensBar = new SeekBar(this);
        sensBar.setMax(100);
        sensBar.setProgress(25);
        sensRow.addView(sensLabel);
        sensRow.addView(sensBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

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

        LinearLayout tgRow = new LinearLayout(this);
        tgRow.setOrientation(LinearLayout.HORIZONTAL);
        serverEdit = new EditText(this);
        serverEdit.setHint("https://ntfy.sh");
        serverEdit.setTextSize(9f);
        serverEdit.setSingleLine(true);
        serverEdit.setInputType(InputType.TYPE_CLASS_TEXT);
        topicEdit = new EditText(this);
        topicEdit.setHint("ntfy konu (opsiyonel)");
        topicEdit.setTextSize(10f);
        topicEdit.setSingleLine(true);
        topicEdit.setInputType(InputType.TYPE_CLASS_TEXT);
        serverEdit.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.35f));
        topicEdit.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.65f));
        Button saveBtn = new Button(this);
        saveBtn.setText("Kaydet");
        tgRow.addView(serverEdit);
        tgRow.addView(topicEdit);
        tgRow.addView(saveBtn);

        String srv = prefs.getString("ntfy_server", "");
        serverEdit.setText(srv.isEmpty() ? "https://ntfy.sh" : srv);
        topicEdit.setText(prefs.getString("ntfy_topic", ""));

        root.addView(bar);
        root.addView(statusBar);
        root.addView(sensRow);
        root.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(tgRow);
        setContentView(root);

        start.setOnClickListener(v -> startAll());
        stop.setOnClickListener(v -> stopAll());
        sentryBtn.setOnClickListener(v -> setSentry(!sentryOn));
        videoBtn.setOnClickListener(v -> startVideo(-1, 10));
        storageBtn.setOnClickListener(v -> cycleStorage());
        parkBtn.setOnClickListener(v -> togglePark());
        diskBtn.setOnClickListener(v -> diskTest());
        updateBtn.setOnClickListener(v -> doUpdate());
        adbBtn.setOnClickListener(v -> adbMenu());
        korumaBtn.setOnClickListener(v -> {
            boolean ok = Protection.enable(this);
            korumaBtn.setText(Protection.isEnabled(this) ? "Koruma: ACIK" : "Koruma: kapali");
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
        saveBtn.setOnClickListener(v -> {
            prefs.edit()
                    .putString("ntfy_server", serverEdit.getText().toString().trim())
                    .putString("ntfy_topic", topicEdit.getText().toString().trim())
                    .apply();
            loadNtfy();
            lastCmdSince = System.currentTimeMillis() / 1000;
            sendStatusNow();
            setStatus("Kaydedildi. ntfy=" + (ntfy.configured() ? "acik" : "kapali")
                    + " | kayit: " + Store.describe(this));
        });
    }

    private View makeTile(int idx) {
        FrameLayout box = new FrameLayout(this);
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

        TextView label = new TextView(this);
        labels[idx] = label;
        label.setTextSize(11f);
        label.setPadding(8, 2, 8, 2);
        label.setTextColor(0xFFFFFFFF);
        updateLabel(idx);

        box.addView(tv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        box.addView(label);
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
        l.setText(AVM_NAMES[map[idx] - 1] + " (avm:" + map[idx] + ")");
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

    /** ADB dugmesi: ne yapmak istedigini sorar (tek tusla sessizce beklemek yerine). */
    private void adbMenu() {
        final String[] items = {
                "Baglan + kur (ADB)",
                "Tum adresleri test et (tani)",
                "ADB ayarlarini ac (TestTools)",
                "Cihaz bilgisi (IMEI / ulke kodu)",
                "ADB tani (bagliyken)",
        };
        new AlertDialog.Builder(this)
                .setTitle("ADB yardimci")
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0:
                            runAdb("ADB araniyor...", "ADB kurulum",
                                    () -> AdbHelper.setup(this));
                            break;
                        case 1:
                            runAdb("Adresler test ediliyor...", "ADB adres testi",
                                    () -> AdbHelper.probeTable(this));
                            break;
                        case 2:
                            setStatus("ADB ayarlari aciliyor...");
                            showText("ADB ayarlari", BydDevTools.openAdbSettings(this));
                            break;
                        case 3:
                            showText("Cihaz bilgisi", DeviceInfo.summary(this));
                            break;
                        default:
                            runAdb("ADB tani...", "ADB tani", () -> AdbHelper.diag(this));
                            break;
                    }
                })
                .setNegativeButton("Kapat", null)
                .show();
    }

    /** Uzun suren islemi arka planda calistirir; hemen durum yazar, sonucu pencerede gosterir. */
    private void runAdb(String progress, String title, java.util.concurrent.Callable<String> job) {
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
                if (korumaBtn != null) {
                    korumaBtn.setText(Protection.isEnabled(this) ? "Koruma: ACIK" : "Koruma: kapali");
                }
                showText(title, out);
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
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("Kapat", null)
                .show();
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
        sentryBtn.setText(on ? "Nobetci: ACIK" : "Nobetci: KAPALI");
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

    private void sampleAndDetect() {
        if (!started) return;
        double worst = 0;
        int worstTile = -1;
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
            double d = diff(prevTiny[i], tiny);
            prevTiny[i] = tiny;
            if (d > worst) {
                worst = d;
                worstTile = i;
            }
        }
        if (worst > threshold()) {
            long now = System.currentTimeMillis();
            if (now - lastEventMs > 30000) {
                lastEventMs = now;
                eventCount++;
                final int tile = worstTile;
                String camName = AVM_NAMES[map[tile] - 1];
                String reason = camName + " kamerada hareket (skor="
                        + String.format(Locale.US, "%.3f", worst) + ")";
                setStatus("OLAY #" + eventCount + ": " + reason);
                captureAndSend(eventCount, tile, reason);
                startVideo(tile, 8);
            }
        }
    }

    private double diff(Bitmap a, Bitmap b) {
        if (a == null || b == null) return 0;
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return 1;
        int w = a.getWidth();
        int h = a.getHeight();
        long sum = 0;
        int count = 0;
        for (int y = 0; y < h; y += 2) {
            for (int x = 0; x < w; x += 2) {
                int p1 = a.getPixel(x, y);
                int p2 = b.getPixel(x, y);
                sum += Math.abs(((p1 >> 16) & 0xFF) - ((p2 >> 16) & 0xFF));
                sum += Math.abs(((p1 >> 8) & 0xFF) - ((p2 >> 8) & 0xFF));
                sum += Math.abs((p1 & 0xFF) - (p2 & 0xFF));
                count += 3;
            }
        }
        return count == 0 ? 0 : (sum / (double) count) / 255.0;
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
        for (int i = from; i <= to; i++) {
            if (recs[i] != null) recs[i].stop();
        }
        recording = false;
        recCam = "";
        AppState.recording = false;
        AppState.recCam = "";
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
            avm.close();
        }
    }
}
