package io.burkay.kesif;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {

    private TextView output;
    private final StringBuilder log = new StringBuilder();
    private CameraManager cm;
    private HandlerThread bgThread;
    private Handler bgHandler;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cm = (CameraManager) getSystemService(CAMERA_SERVICE);
        bgThread = new HandlerThread("kesif");
        bgThread.start();
        bgHandler = new Handler(bgThread.getLooper());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        Button scan = new Button(this);
        scan.setText("Tara ve Test Et");
        Button save = new Button(this);
        save.setText("Logu Kaydet");
        bar.addView(scan);
        bar.addView(save);

        ScrollView scroll = new ScrollView(this);
        output = new TextView(this);
        output.setTextSize(11f);
        output.setTextIsSelectable(true);
        scroll.addView(output);

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        scan.setOnClickListener(v -> ensurePermissionAndRun());
        save.setOnClickListener(v -> saveLog());

        ensurePermissionAndRun();
    }

    private void ensurePermissionAndRun() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
        } else {
            runAll();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == 1) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                runAll();
            } else {
                appendLog("Kamera izni verilmedi. Test calistirilamaz.");
            }
        }
    }

    private void appendLog(String line) {
        runOnUiThread(() -> {
            log.append(line).append('\n');
            output.setText(log.toString());
        });
    }

    private void runAll() {
        log.setLength(0);
        runOnUiThread(() -> output.setText(""));
        new Thread(() -> {
            try {
                appendLog("=== BYD KESIF " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(new Date()) + " ===");
                logDeviceInfo();
                logCameras();
                testOpenAll();
            } catch (Throwable t) {
                appendLog("GENEL HATA: " + t);
            }
        }).start();
    }

    private void logDeviceInfo() {
        appendLog("");
        appendLog("== CIHAZ ==");
        appendLog("Uretici/Model: " + Build.MANUFACTURER + " " + Build.MODEL);
        appendLog("Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        appendLog("Islemci cekirdek: " + Runtime.getRuntime().availableProcessors());
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            appendLog(String.format(java.util.Locale.US, "RAM: toplam %.1f GB, bos %.2f GB",
                    mi.totalMem / 1e9, mi.availMem / 1e9));
        } catch (Throwable t) {
            appendLog("RAM okunamadi: " + t);
        }
        try {
            Intent bi;
            if (Build.VERSION.SDK_INT >= 33) {
                bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED), RECEIVER_EXPORTED);
            } else {
                bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            }
            if (bi != null) {
                int t = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
                int lvl = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                appendLog("Pil sicakligi: " + (t / 10.0) + " C, seviye: "
                        + (sc > 0 ? (lvl * 100 / sc) + "%" : "?"));
            }
        } catch (Throwable t) {
            appendLog("Pil bilgisi okunamadi: " + t);
        }
    }

    private void logCameras() {
        appendLog("");
        String[] ids;
        try {
            ids = cm.getCameraIdList();
        } catch (Throwable t) {
            appendLog("Kamera listesi ALINAMADI: " + t);
            appendLog("(Bu, DiLink'in kameralari standart Camera2 API ile acmadigi anlamina gelebilir.)");
            return;
        }
        appendLog("== KAMERALAR: " + ids.length + " adet (standart Camera2 API) ==");
        for (String id : ids) {
            try {
                CameraCharacteristics c = cm.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                String fs = facing == null ? "?" :
                        facing == CameraCharacteristics.LENS_FACING_BACK ? "ARKA" :
                        facing == CameraCharacteristics.LENS_FACING_FRONT ? "ON" : "DIS";
                Size sensor = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
                appendLog("Kamera " + id + " | yon=" + fs + " | sensor=" + (sensor == null ? "?" : sensor.toString()));

                StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    Size[] jpeg = safeSizes(map, ImageFormat.JPEG);
                    Size[] yuv = safeSizes(map, ImageFormat.YUV_420_888);
                    if (jpeg != null && jpeg.length > 0) {
                        appendLog("  JPEG: " + jpeg.length + " cozunurluk, en buyuk=" + maxSize(jpeg));
                    }
                    if (yuv != null && yuv.length > 0) {
                        appendLog("  YUV : " + yuv.length + " cozunurluk, en buyuk=" + maxSize(yuv));
                    }
                }
            } catch (Throwable t) {
                appendLog("Kamera " + id + " bilgisi okunamadi: " + t);
            }
        }
    }

    private Size[] safeSizes(StreamConfigurationMap map, int format) {
        try {
            return map.getOutputSizes(format);
        } catch (Throwable t) {
            return null;
        }
    }

    private Size maxSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return null;
        Size best = sizes[0];
        for (Size s : sizes) {
            if ((long) s.getWidth() * s.getHeight() > (long) best.getWidth() * best.getHeight()) {
                best = s;
            }
        }
        return best;
    }

    private void testOpenAll() {
        appendLog("");
        String[] ids;
        try {
            ids = cm.getCameraIdList();
        } catch (Throwable t) {
            appendLog("Acilma testi atlandi (kamera listesi yok).");
            return;
        }
        if (ids.length == 0) {
            appendLog("Acilma testi atlandi (kamera yok).");
            return;
        }

        appendLog("== " + ids.length + " KAMERAYI AYNI ANDA ACMA TESTI ==");
        final int n = ids.length;
        final CountDownLatch latch = new CountDownLatch(n);
        final Map<String, CameraDevice> opened = Collections.synchronizedMap(new LinkedHashMap<>());
        final Map<String, String> errors = Collections.synchronizedMap(new LinkedHashMap<>());

        for (final String id : ids) {
            try {
                cm.openCamera(id, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(CameraDevice device) {
                        opened.put(id, device);
                        appendLog("  Kamera " + id + ": ACILDI");
                        latch.countDown();
                    }

                    @Override
                    public void onDisconnected(CameraDevice device) {
                        appendLog("  Kamera " + id + ": baglanti kesildi");
                        try { device.close(); } catch (Throwable ignored) { }
                        if (opened.remove(id) == null) latch.countDown();
                    }

                    @Override
                    public void onError(CameraDevice device, int error) {
                        appendLog("  Kamera " + id + ": HATA kod=" + error);
                        try { device.close(); } catch (Throwable ignored) { }
                        errors.put(id, String.valueOf(error));
                        latch.countDown();
                    }
                }, bgHandler);
            } catch (Throwable t) {
                appendLog("  Kamera " + id + " acilamadi: " + t);
                errors.put(id, t.toString());
                latch.countDown();
            }
        }

        try {
            latch.await(8, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }

        int okCount = opened.size();
        appendLog("SONUC: " + okCount + "/" + n + " kamera AYNI ANDA acildi.");
        if (!errors.isEmpty()) {
            appendLog("Acilyamayanlar: " + errors.keySet());
        }

        if (okCount > 0) {
            String first = opened.keySet().iterator().next();
            captureTest(first, opened.get(first));
        }

        bgHandler.postDelayed(() -> {
            for (CameraDevice d : opened.values()) {
                try { d.close(); } catch (Throwable ignored) { }
            }
            appendLog("Kameralar kapatildi. Test bitti.");
        }, 6000);
    }

    private void captureTest(String id, CameraDevice device) {
        try {
            CameraCharacteristics c = cm.getCameraCharacteristics(id);
            StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) {
                appendLog("  Kare testi: stream map yok.");
                return;
            }
            Size[] sizes = safeSizes(map, ImageFormat.JPEG);
            if (sizes == null || sizes.length == 0) {
                appendLog("  Kare testi: JPEG destegi yok.");
                return;
            }
            Size target = pickSize(sizes, 1280, 960);
            final ImageReader reader = ImageReader.newInstance(
                    target.getWidth(), target.getHeight(), ImageFormat.JPEG, 2);

            File dir = new File(getExternalFilesDir(null), "kesif");
            if (!dir.exists()) dir.mkdirs();
            final File outFile = new File(dir, "kamera_" + id + "_" + System.currentTimeMillis() + ".jpg");

            reader.setOnImageAvailableListener(r -> {
                Image img = null;
                try {
                    img = r.acquireNextImage();
                    ByteBuffer buf = img.getPlanes()[0].getBuffer();
                    byte[] bytes = new byte[buf.remaining()];
                    buf.get(bytes);
                    FileOutputStream fos = new FileOutputStream(outFile);
                    fos.write(bytes);
                    fos.close();
                    appendLog("  Kare kaydedildi: " + outFile.getAbsolutePath()
                            + " (" + (bytes.length / 1024) + " KB)");
                } catch (Throwable t) {
                    appendLog("  Kare yazma hatasi: " + t);
                } finally {
                    if (img != null) img.close();
                }
            }, bgHandler);

            final List<android.view.Surface> surfaces = new ArrayList<>();
            surfaces.add(reader.getSurface());

            device.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession session) {
                    try {
                        CaptureRequest.Builder b =
                                device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                        b.addTarget(reader.getSurface());
                        session.capture(b.build(), null, bgHandler);
                        appendLog("  Kare yakalama istendi (kamera " + id + ", " + target + ")");
                    } catch (Throwable t) {
                        appendLog("  Yakalama hatasi: " + t);
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    appendLog("  Oturum kurulamadi (kamera " + id + ")");
                }
            }, bgHandler);
        } catch (Throwable t) {
            appendLog("  captureTest hatasi: " + t);
        }
    }

    private Size pickSize(Size[] sizes, int maxW, int maxH) {
        Size best = null;
        for (Size s : sizes) {
            if (s.getWidth() <= maxW && s.getHeight() <= maxH) {
                if (best == null || (long) s.getWidth() * s.getHeight() > (long) best.getWidth() * best.getHeight()) {
                    best = s;
                }
            }
        }
        return best != null ? best : maxSize(sizes);
    }

    private void saveLog() {
        try {
            File dir = new File(getExternalFilesDir(null), "kesif");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "kesif_log_" + System.currentTimeMillis() + ".txt");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(log.toString().getBytes("UTF-8"));
            fos.close();
            Toast.makeText(this, "Kaydedildi:\n" + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "Kaydetme hatasi: " + t, Toast.LENGTH_LONG).show();
        }
    }
}
