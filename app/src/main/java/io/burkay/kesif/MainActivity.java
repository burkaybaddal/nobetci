package io.burkay.kesif;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.PixelCopy;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import dalvik.system.PathClassLoader;

public class MainActivity extends Activity {

    private static final String AVMCAM = "android.hardware.AVMCamera";
    private static final String BMMINFO = "android.hardware.BmmCameraInfo";

    private static final String[] JARS = {
            "/system/framework/bmmcamera.jar",
            "/system_ext/framework/bmmcamera.jar",
            "/vendor/framework/bmmcamera.jar"
    };
    private static final String[] LIBS = {
            "/system/lib64:/vendor/lib64",
            "/vendor/lib64:/system/lib64",
            "/system/lib:/vendor/lib"
    };
    private static final String[] NAMES = {"pano_h", "avm:1", "avm:2", "avm:3", "avm:4", "avm:5"};

    private final StringBuilder log = new StringBuilder();
    private TextView output;
    private LinearLayout videoBox;
    private ScrollView rootScroll;
    private Handler bg;
    private HandlerThread bgThread;

    private ClassLoader loader;
    private Class<?> avmClass;
    private Object camera;
    private final List<TextureView> views = new ArrayList<>();
    private final int[] viewChannels = new int[8];
    private int viewCount = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        bgThread = new HandlerThread("kesif");
        bgThread.start();
        bg = new Handler(bgThread.getLooper());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        Button start = new Button(this);
        start.setText("AVM Baslat");
        Button stop = new Button(this);
        stop.setText("Kapat");
        Button save = new Button(this);
        save.setText("Log+Ekran Kaydet");
        bar.addView(start);
        bar.addView(stop);
        bar.addView(save);

        output = new TextView(this);
        output.setTextSize(10f);
        output.setTextIsSelectable(true);

        videoBox = new LinearLayout(this);
        videoBox.setOrientation(LinearLayout.VERTICAL);

        rootScroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(output, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(videoBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootScroll.addView(content);

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(rootScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        start.setOnClickListener(v -> new Thread(this::probeAll).start());
        stop.setOnClickListener(v -> new Thread(this::closeCamera).start());
        save.setOnClickListener(v -> saveAll());
    }

    private void appendLog(String s) {
        runOnUiThread(() -> {
            log.append(s).append('\n');
            output.setText(log.toString());
        });
    }

    private void probeAll() {
        log.setLength(0);
        runOnUiThread(() -> {
            output.setText("");
            videoBox.removeAllViews();
            views.clear();
            viewCount = 0;
        });

        appendLog("=== BMM/AVM KESIF v3 " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + " ===");
        appendLog("Model: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + " / API " + android.os.Build.VERSION.SDK_INT);

        resolveLoader();

        if (avmClass == null) {
            appendLog("AVMCamera sinifi BULUNAMADI. BMM yolu bu aracta farkli olabilir.");
            return;
        }

        dumpClassMethods(AVMCAM, avmClass);
        try {
            Class<?> info = Class.forName(BMMINFO, false, loader);
            dumpClassMethods(BMMINFO, info);
        } catch (Throwable t) {
            appendLog(BMMINFO + " yuklenemedi: " + t);
        }

        logCameraIds();

        Integer id = firstValidCameraId();
        if (id == null) {
            appendLog("Gecerli kamera id bulunamadi.");
            return;
        }
        appendLog("Kullanilacak kamera id = " + id);

        try {
            Method open = avmClass.getMethod("open", int.class);
            Object obj = open.invoke(null, id);
            if (obj == null) {
                appendLog("AVMCamera.open(" + id + ") -> null");
                return;
            }
            camera = obj;
            appendLog("AVMCamera.open(" + id + ") -> OK");
        } catch (Throwable t) {
            appendLog("open HATA: " + root(t));
            return;
        }

        startPreviews();
    }

    private void resolveLoader() {
        ClassLoader parent = getClassLoader();
        appendLog("");
        appendLog("== SINIF YUKLEYICI ==");
        try {
            avmClass = Class.forName(AVMCAM, false, parent);
            loader = parent;
            appendLog("AVMCamera uygulama yukleyicisiyle gorunuyor (bootclasspath).");
            return;
        } catch (Throwable t) {
            appendLog("Uygulama yukleyicisi bulamadi: " + root(t));
        }
        for (String jar : JARS) {
            File f = new File(jar);
            appendLog("Jar adayi: " + jar + " varMi=" + f.exists());
            if (!f.exists()) continue;
            for (String lib : LIBS) {
                try {
                    PathClassLoader pcl = new PathClassLoader(jar, lib, parent);
                    Class<?> c = Class.forName(AVMCAM, false, pcl);
                    avmClass = c;
                    loader = pcl;
                    appendLog("BASARILI: " + jar + " (lib=" + lib + ")");
                    return;
                } catch (Throwable t) {
                    appendLog("  denendi lib=" + lib + " -> " + root(t));
                }
            }
        }
    }

    private void dumpClassMethods(String name, Class<?> c) {
        appendLog("");
        appendLog("== " + name + " metodlari ==");
        try {
            for (Method m : c.getDeclaredMethods()) {
                StringBuilder sb = new StringBuilder();
                sb.append(Modifier.isStatic(m.getModifiers()) ? "static " : "");
                sb.append(m.getReturnType().getSimpleName()).append(' ').append(m.getName()).append('(');
                Class<?>[] ps = m.getParameterTypes();
                for (int i = 0; i < ps.length; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(ps[i].getSimpleName());
                }
                sb.append(')');
                appendLog("  " + sb);
            }
        } catch (Throwable t) {
            appendLog("  metod listesi hata: " + root(t));
        }
    }

    private void logCameraIds() {
        appendLog("");
        appendLog("== KAMERA ID'LERI ==");
        for (String n : NAMES) {
            try {
                Object r = avmClass.getMethod("getCameraId", String.class).invoke(null, n);
                appendLog("  getCameraId(\"" + n + "\") = " + r);
            } catch (Throwable t) {
                appendLog("  getCameraId(\"" + n + "\") HATA: " + root(t));
            }
        }
        try {
            Method m = avmClass.getMethod("getCameraIdList");
            Object r = m.invoke(null);
            appendLog("  getCameraIdList() = " + describe(r));
            if (r instanceof int[]) {
                StringBuilder sb = new StringBuilder("  int[]: ");
                for (int v : (int[]) r) sb.append(v).append(' ');
                appendLog(sb.toString());
            }
        } catch (Throwable t) {
            appendLog("  getCameraIdList() HATA/yok: " + root(t));
        }
    }

    private Integer firstValidCameraId() {
        try {
            Method m = avmClass.getMethod("getCameraId", String.class);
            for (String n : NAMES) {
                try {
                    Object r = m.invoke(null, n);
                    if (r instanceof Number && ((Number) r).intValue() >= 0) {
                        appendLog("Ilk gecerli: \"" + n + "\" -> " + r);
                        return ((Number) r).intValue();
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                Object r = avmClass.getMethod("getCameraIdList").invoke(null);
                if (r instanceof int[]) {
                    int[] arr = (int[]) r;
                    if (arr.length > 0) return arr[0];
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            appendLog("id cozumu hata: " + root(t));
        }
        return null;
    }

    private void startPreviews() {
        appendLog("");
        appendLog("== 5 KANAL ONIZLEME ==");
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = dm.widthPixels;
        int h = (int) (dm.heightPixels * 0.42f);

        runOnUiThread(() -> {
            for (int ch = 1; ch <= 5; ch++) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                TextView label = new TextView(this);
                label.setText("Kanal " + ch);
                label.setTextSize(12f);
                final TextureView tv = new TextureView(this);
                final int channel = ch;
                tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                    @Override
                    public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                        bg.post(() -> addTexture(channel, st));
                    }

                    @Override
                    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                    }

                    @Override
                    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                        return true;
                    }

                    @Override
                    public void onSurfaceTextureUpdated(SurfaceTexture st) {
                    }
                });
                row.addView(label);
                row.addView(tv, new LinearLayout.LayoutParams(w, h));
                videoBox.addView(row);
                views.add(tv);
            }
        });

        bg.postDelayed(() -> {
            try {
                avmClass.getMethod("startPreview").invoke(camera);
                appendLog("startPreview() OK");
            } catch (Throwable t) {
                appendLog("startPreview HATA: " + root(t));
            }
        }, 1500);
    }

    private void addTexture(int channel, SurfaceTexture st) {
        try {
            st.setDefaultBufferSize(1280, 720);
        } catch (Throwable ignored) {
        }
        try {
            Method m = avmClass.getMethod("addTexture", SurfaceTexture.class, int.class);
            Object r = m.invoke(camera, st, channel);
            appendLog("addTexture(kanal " + channel + ") -> " + r);
        } catch (Throwable t) {
            appendLog("addTexture(kanal " + channel + ") HATA: " + root(t));
        }
    }

    private void closeCamera() {
        if (camera == null) {
            appendLog("Kamera zaten kapali.");
            return;
        }
        try {
            avmClass.getMethod("stopPreview").invoke(camera);
            appendLog("stopPreview OK");
        } catch (Throwable t) {
            appendLog("stopPreview hata: " + root(t));
        }
        try {
            avmClass.getMethod("close").invoke(camera);
            appendLog("close OK");
        } catch (Throwable t) {
            appendLog("close hata: " + root(t));
        }
        camera = null;
    }

    private String describe(Object o) {
        if (o == null) return "null";
        if (o instanceof int[]) {
            StringBuilder sb = new StringBuilder("[");
            for (int v : (int[]) o) sb.append(v).append(' ');
            return sb.append(']').toString();
        }
        if (o instanceof Object[]) {
            StringBuilder sb = new StringBuilder("[");
            for (Object v : (Object[]) o) sb.append(v).append(' ');
            return sb.append(']').toString();
        }
        return String.valueOf(o);
    }

    private String root(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) c = c.getCause();
        return c.getClass().getSimpleName() + ": " + c.getMessage();
    }

    private void saveAll() {
        new Thread(() -> {
            try {
                File dir = new File(getExternalFilesDir(null), "kesif");
                if (!dir.exists()) dir.mkdirs();
                long ts = System.currentTimeMillis();
                File txt = new File(dir, "avm_log_" + ts + ".txt");
                FileOutputStream fos = new FileOutputStream(txt);
                fos.write(log.toString().getBytes("UTF-8"));
                fos.close();

                final Bitmap bmp = Bitmap.createBitmap(
                        Math.max(1, rootScroll.getWidth()), Math.max(1, rootScroll.getHeight()),
                        Bitmap.Config.ARGB_8888);
                final File png = new File(dir, "avm_ekran_" + ts + ".png");
                PixelCopy.request(getWindow(), bmp, result -> {
                    try {
                        if (result == PixelCopy.SUCCESS) {
                            FileOutputStream o = new FileOutputStream(png);
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, o);
                            o.close();
                            appendLog("Ekran kaydedildi: " + png.getAbsolutePath());
                        } else {
                            appendLog("PixelCopy sonuc=" + result);
                        }
                    } catch (Throwable t) {
                        appendLog("PNG kaydetme hata: " + root(t));
                    }
                    toast("Kaydedildi: " + dir.getAbsolutePath());
                }, new Handler(Looper.getMainLooper()));
                appendLog("Log kaydedildi: " + txt.getAbsolutePath());
            } catch (Throwable t) {
                appendLog("Kaydetme hata: " + root(t));
            }
        }).start();
    }

    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        closeCamera();
        if (bgThread != null) bgThread.quitSafely();
    }
}
