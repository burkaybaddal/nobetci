package io.burkay.kesif;

import android.Manifest;
import android.app.Activity;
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
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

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

    private final BydAvm avm = new BydAvm();
    private final TextureView[] views = new TextureView[TILE_COUNT];
    private final TextView[] labels = new TextView[TILE_COUNT];
    private final Bitmap[] prevTiny = new Bitmap[TILE_COUNT];
    private final long[] lastUpdate = new long[TILE_COUNT];
    private final int[] map = new int[TILE_COUNT];
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView statusBar;
    private Button sentryBtn;
    private Button storageBtn;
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
        createChannel();
        startKeepAlive();
        ui.postDelayed(watchdog, 4000);
        ui.postDelayed(trimTask, 5000);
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

    /** Kayit klasorlerini (foto/video) guncel depolama birimine gore yeniler. */
    private void refreshDirs() {
        File base = Store.chooseBase(this);
        photoDir = new File(base, "foto");
        videoDir = new File(base, "video");
        if (!photoDir.exists()) photoDir.mkdirs();
        if (!videoDir.exists()) videoDir.mkdirs();
    }

    private void updateStorageBtn() {
        int p = Store.storagePref(this);
        String t = p == -1 ? "Yer: auto" : (p == 0 ? "Yer: dahili" : "Yer: SD");
        if (storageBtn != null) storageBtn.setText(t);
    }

    private void cycleStorage() {
        int p = Store.storagePref(this);
        int np = p == -1 ? 0 : (p == 0 ? 1 : -1);
        Store.setStoragePref(this, np);
        refreshDirs();
        updateStorageBtn();
        setStatus("Kayit yeri: " + Store.describe(this));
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
        sentryBtn.setText("Nobetci: KAPALI");
        Button videoBtn = new Button(this);
        videoBtn.setText("Video 10sn");
        storageBtn = new Button(this);
        storageBtn.setTextSize(10f);
        bar.addView(start);
        bar.addView(stop);
        bar.addView(sentryBtn);
        bar.addView(videoBtn);
        bar.addView(storageBtn);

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
        updateStorageBtn();
        saveBtn.setOnClickListener(v -> {
            prefs.edit()
                    .putString("ntfy_server", serverEdit.getText().toString().trim())
                    .putString("ntfy_topic", topicEdit.getText().toString().trim())
                    .apply();
            loadNtfy();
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

    private void startAll() {
        String init = BydAvm.init();
        if (!BydAvm.ready()) {
            setStatus("Kamera koprusu yuklenemedi: " + init);
            return;
        }
        if (!avm.openFirst()) {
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
        sentryOn = on;
        sentryBtn.setText(on ? "Nobetci: ACIK" : "Nobetci: KAPALI");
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
            if (now - lastEventMs > 5000) {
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
    }

    @Override
    protected void onPause() {
        super.onPause();
        visible = false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(sampleTask);
        ui.removeCallbacks(sentryStart);
        ui.removeCallbacks(watchdog);
        ui.removeCallbacks(trimTask);
        // Kullanici acikca "Durdur" demediyse kamerayi kapatma; servis sureci ayakta tutar.
        if (explicitStop) {
            recording = false;
            avm.close();
        }
    }
}
