package io.burkay.kesif;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int CH_COUNT = 4;
    private static final String[] CH_NAMES = {"1 On", "2 Sag", "3 Arka", "4 Sol"};

    private final BydAvm avm = new BydAvm();
    private final TextureView[] views = new TextureView[CH_COUNT];
    private final Bitmap[] prevTiny = new Bitmap[CH_COUNT];
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView statusBar;
    private LinearLayout grid;
    private Button sentryBtn;
    private SeekBar sensBar;
    private boolean started = false;
    private boolean sentryOn = false;
    private int eventCount = 0;
    private long lastEventMs = 0;
    private File outDir;

    private final Runnable sampleTask = new Runnable() {
        @Override
        public void run() {
            if (!sentryOn) return;
            sampleAndDetect();
            ui.postDelayed(this, 900);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        outDir = new File(getExternalFilesDir(null), "nobetci");
        if (!outDir.exists()) outDir.mkdirs();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        Button start = new Button(this);
        start.setText("Baslat");
        Button stop = new Button(this);
        stop.setText("Durdur");
        sentryBtn = new Button(this);
        sentryBtn.setText("Nobetci: KAPALI");
        Button snap = new Button(this);
        snap.setText("Kare Al");
        bar.addView(start);
        bar.addView(stop);
        bar.addView(sentryBtn);
        bar.addView(snap);

        statusBar = new TextView(this);
        statusBar.setTextSize(11f);
        statusBar.setText("Hazir. Baslat'a dokun.");
        statusBar.setPadding(12, 6, 12, 6);

        LinearLayout sensRow = new LinearLayout(this);
        sensRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView sensLabel = new TextView(this);
        sensLabel.setText("Hassasiyet: ");
        sensLabel.setTextSize(12f);
        sensBar = new SeekBar(this);
        sensBar.setMax(100);
        sensBar.setProgress(25);
        sensRow.addView(sensLabel);
        sensRow.addView(sensBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < CH_COUNT; i++) {
            View tile = makeTile(i);
            ((LinearLayout) (i < 2 ? row1 : row2)).addView(tile,
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        grid.addView(row1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        grid.addView(row2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(grid);

        root.addView(bar);
        root.addView(statusBar);
        root.addView(sensRow);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        start.setOnClickListener(v -> startAll());
        stop.setOnClickListener(v -> stopAll());
        snap.setOnClickListener(v -> captureAll("elle"));
        sentryBtn.setOnClickListener(v -> toggleSentry());

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 9);
        }
        createChannel();
    }

    private View makeTile(int idx) {
        FrameLayout box = new FrameLayout(this);

        TextureView tv = new TextureView(this);
        views[idx] = tv;
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                if (!avm.isOpen()) return;
                boolean ok = avm.addTexture(st, idx + 1);
                setStatus("Kanal " + (idx + 1) + " baglandi=" + ok);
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
            }
        });

        TextView label = new TextView(this);
        label.setText(CH_NAMES[idx]);
        label.setTextSize(12f);
        label.setPadding(8, 4, 8, 4);
        label.setTextColor(0xFFFFFFFF);

        box.addView(tv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        box.addView(label);
        box.setPadding(2, 2, 2, 2);
        box.setOnClickListener(v -> openFullscreen(idx));
        return box;
    }

    private void openFullscreen(int idx) {
        TextureView src = views[idx];
        if (src == null || src.getSurfaceTexture() == null) return;
        setStatus("Tam ekran: " + CH_NAMES[idx] + " (demo)");
    }

    private void setStatus(String s) {
        runOnUiThread(() -> statusBar.setText(s));
    }

    private void startAll() {
        if (started) return;
        String init = BydAvm.init();
        if (!BydAvm.ready()) {
            setStatus("Kamera koprusu yuklenemedi: " + init);
            return;
        }
        boolean ok = avm.openFirst();
        if (!ok) {
            setStatus("Kamera acilamadi. id denemesi basarisiz.");
            return;
        }
        started = true;
        setStatus("Kamera id=" + avm.id() + " acildi. Kanallar baglaniyor...");

        ui.postDelayed(() -> {
            rebindTextures();
            boolean s = avm.startPreview();
            setStatus("Kamera id=" + avm.id() + " | preview=" + s + " | kayit klasoru: " + outDir);
        }, 800);
    }

    private void rebindTextures() {
        if (!avm.isOpen()) return;
        for (int i = 0; i < CH_COUNT; i++) {
            TextureView tv = views[i];
            if (tv == null || !tv.isAvailable()) continue;
            SurfaceTexture st = tv.getSurfaceTexture();
            if (st == null) continue;
            try {
                st.setDefaultBufferSize(1280, 720);
            } catch (Throwable ignored) {
            }
            boolean ok = avm.addTexture(st, i + 1);
            setStatus("Kanal " + (i + 1) + " baglandi=" + ok);
        }
    }

    private void stopAll() {
        setSentry(false);
        avm.close();
        started = false;
        setStatus("Durduruldu.");
    }

    private void toggleSentry() {
        setSentry(!sentryOn);
    }

    private void setSentry(boolean on) {
        sentryOn = on;
        sentryBtn.setText(on ? "Nobetci: ACIK" : "Nobetci: KAPALI");
        if (on) {
            if (!started) startAll();
            for (int i = 0; i < CH_COUNT; i++) prevTiny[i] = null;
            ui.removeCallbacks(sampleTask);
            ui.postDelayed(sampleTask, 1200);
            setStatus("Nobetci aktif. Hareket bekleniyor...");
        } else {
            ui.removeCallbacks(sampleTask);
        }
    }

    private double threshold() {
        int p = sensBar.getProgress();
        return 0.055 - (p / 100.0) * 0.05; // %25 -> ~0.042
    }

    private void sampleAndDetect() {
        if (!started) return;
        double worst = 0;
        int worstCh = -1;
        for (int i = 0; i < CH_COUNT; i++) {
            TextureView tv = views[i];
            if (tv == null || !tv.isAvailable()) continue;
            Bitmap tiny;
            try {
                tiny = tv.getBitmap(48, 27);
            } catch (Throwable t) {
                continue;
            }
            if (tiny == null) continue;
            Bitmap prev = prevTiny[i];
            double d = diff(prev, tiny);
            prevTiny[i] = tiny;
            if (d > worst) {
                worst = d;
                worstCh = i;
            }
        }
        if (worst > threshold()) {
            long now = System.currentTimeMillis();
            if (now - lastEventMs > 5000) {
                lastEventMs = now;
                eventCount++;
                String reason = "Hareket (kanal " + (worstCh + 1) + ", skor=" + String.format(Locale.US, "%.3f", worst) + ")";
                setStatus("OLAY #" + eventCount + ": " + reason);
                captureAll("olay" + eventCount);
                notifyEvent(reason);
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
        if (count == 0) return 0;
        return (sum / (double) count) / 255.0;
    }

    private void captureAll(String tag) {
        for (int i = 0; i < CH_COUNT; i++) {
            final int ch = i;
            TextureView tv = views[i];
            if (tv == null || !tv.isAvailable()) continue;
            Bitmap bmp;
            try {
                bmp = tv.getBitmap(960, 540);
            } catch (Throwable t) {
                continue;
            }
            if (bmp == null) continue;
            final Bitmap out = bmp;
            new Thread(() -> saveJpeg(out, ch, tag)).start();
        }
    }

    private void saveJpeg(Bitmap bmp, int ch, String tag) {
        try {
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
            File f = new File(outDir, "k" + (ch + 1) + "_" + tag + "_" + ts + ".jpg");
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos);
            fos.close();
            appendEvent(f.getName());
            runOnUiThread(() -> Toast.makeText(this, "Kaydedildi: " + f.getName(), Toast.LENGTH_SHORT).show());
        } catch (Throwable t) {
            runOnUiThread(() -> Toast.makeText(this, "Kayit hata: " + t, Toast.LENGTH_SHORT).show());
        }
    }

    private void appendEvent(String name) {
        try {
            File f = new File(outDir, "olaylar.txt");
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
                    .setContentTitle("Aracinizda hareket algilandi")
                    .setContentText(reason)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(1001, b.build());
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(sampleTask);
        avm.close();
    }
}
