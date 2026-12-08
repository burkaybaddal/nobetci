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
    private static final String[] TAGS = {
            "avm:1", "avm:2", "avm:3", "avm:4", "avm:5",
            "pano_h", "avm:0", "avm:6"
    };

    private final StringBuilder log = new StringBuilder();
    private TextView output;
    private LinearLayout videoBox;
    private ScrollView rootScroll;
    private Handler bg;
    private HandlerThread bgThread;

    private ClassLoader loader;
    private Class<?> avmClass;
    private Class<?> infoClass;
    private Object camera;
    private final List<TextureView> views = new ArrayList<>();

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
        });

        appendLog("=== BYD AVM KESIF v4 " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + " ===");
        appendLog("Model: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + " / API " + android.os.Build.VERSION.SDK_INT);

        resolveLoader();
        if (avmClass == null) {
            appendLog("AVMCamera BULUNAMADI.");
            return;
        }

        resolveInfoClass();
        dumpMethods(AVMCAM, avmClass);
        if (infoClass != null) dumpMethods(BMMINFO, infoClass);

        List<Integer> ids = resolveIds();
        if (ids.isEmpty()) {
            appendLog("Gecerli kamera id bulunamadi.");
            return;
        }
        appendLog("Aday id listesi: " + ids);

        Integer openedId = null;
        for (Integer id : ids) {
            appendLog("--- open(" + id + ") deneniyor ---");
            try {
                Object obj = avmClass.getMethod("open", int.class).invoke(null, id);
                if (obj == null) {
                    appendLog("open(" + id + ") -> null");
                    continue;
                }
                camera = obj;
                openedId = id;
                appendLog("open(" + id + ") -> OK");
                break;
            } catch (Throwable t) {
                appendLog("open(" + id + ") HATA: " + root(t));
            }
        }

        if (camera == null) {
            appendLog("Hicbir kamera acilamadi.");
            return;
        }
        appendLog("Acik kamera id = " + openedId);

        startPreviews();
    }

    private void resolveLoader() {
        ClassLoader parent = getClassLoader();
        appendLog("");
        appendLog("== SINIF YUKLEYICI ==");
        try {
            avmClass = Class.forName(AVMCAM, false, parent);
            loader = parent;
            appendLog("AVMCamera uygulama yukleyicisinde bulundu.");
            return;
        } catch (Throwable t) {
            appendLog("Uygulama yukleyicisi bulamadi: " + root(t));
        }
        for (String jar : JARS) {
            File f = new File(jar);
            appendLog("Jar adayi: " + jar + " var=" + f.exists());
            if (!f.exists()) continue;
            for (String lib : LIBS) {
                try {
                    PathClassLoader pcl = new PathClassLoader(jar, lib, parent);
                    avmClass = Class.forName(AVMCAM, false, pcl);
                    loader = pcl;
                    appendLog("BASARILI: " + jar + " (lib=" + lib + ")");
                    return;
                } catch (Throwable t) {
                    appendLog("  denendi lib=" + lib + " -> " + root(t));
                }
            }
        }
    }

    private void resolveInfoClass() {
        try {
            infoClass = Class.forName(BMMINFO, false, loader);
            appendLog("BmmCameraInfo yuklendi.");
        } catch (Throwable t) {
            infoClass = null;
            appendLog("BmmCameraInfo yuklenemedi: " + root(t));
        }
    }

    private void dumpMethods(String name, Class<?> c) {
        appendLog("");
        appendLog("== " + name + " metodlari ==");
        try {
            for (Method m : c.getDeclaredMethods()) {
                StringBuilder sb = new StringBuilder();
                if (Modifier.isStatic(m.getModifiers())) sb.append("static ");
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
            appendLog("  hata: " + root(t));
        }
    }

    private List<Integer> resolveIds() {
        List<Integer> ids = new ArrayList<>();
        appendLog("");
        appendLog("== KAMERA ID COZUMU ==");

        List<String> tags = new ArrayList<>();
        if (infoClass != null) {
            try {
                Method m = infoClass.getMethod("getValidCameraTag");
                Object r = (Modifier.isStatic(m.getModifiers()))
                        ? m.invoke(null)
                        : m.invoke(infoClass.getDeclaredConstructor().newInstance());
                appendLog("getValidCameraTag() = " + describe(r));
                if (r instanceof Iterable) {
                    for (Object o : (Iterable<?>) r) {
                        if (o != null) tags.add(String.valueOf(o));
                    }
                }
            } catch (Throwable t) {
                appendLog("getValidCameraTag hata: " + root(t));
            }
        }
        for (String t : TAGS) if (!tags.contains(t)) tags.add(t);

        if (infoClass != null) {
            for (String tag : tags) {
                try {
                    Method idm = infoClass.getMethod("getCameraId", String.class);
                    Object r = invokeMaybeStatic(idm, tag);
                    appendLog("BmmCameraInfo.getCameraId(\"" + tag + "\") = " + r);
                    if (r instanceof Number) {
                        int v = ((Number) r).intValue();
                        if (v >= 0 && !ids.contains(v)) ids.add(v);
                    }
                } catch (Throwable t) {
                    appendLog("BmmCameraInfo.getCameraId(\"" + tag + "\") hata: " + root(t));
                }
            }
            for (String tag : tags) {
                try {
                    Method vm = infoClass.getMethod("isValidCamera", String.class);
                    Object r = invokeMaybeStatic(vm, tag);
                    appendLog("BmmCameraInfo.isValidCamera(\"" + tag + "\") = " + r);
                } catch (Throwable t) {
                    appendLog("isValidCamera(\"" + tag + "\") hata: " + root(t));
                }
            }
        }

        if (ids.isEmpty()) {
            try {
                Method m = avmClass.getMethod("getLocalCamera", int.class);
                for (int i = 0; i < 8; i++) {
                    Object r;
                    if (Modifier.isStatic(m.getModifiers())) r = m.invoke(null, i);
                    else {
                        appendLog("getLocalCamera ornek metodu; open olmadan cagrilamaz.");
                        break;
                    }
                    appendLog("AVMCamera.getLocalCamera(" + i + ") = " + describe(r));
                }
            } catch (Throwable t) {
                appendLog("getLocalCamera hata: " + root(t));
            }
        }

        if (ids.isEmpty()) {
            for (int i = 0; i < 8; i++) ids.add(i);
            appendLog("id bulunamadi; 0..7 siralanacak.");
        }
        return ids;
    }

    private Object invokeMaybeStatic(Method m, Object arg) throws Exception {
        if (Modifier.isStatic(m.getModifiers())) return m.invoke(null, arg);
        Object inst = infoClass.getDeclaredConstructor().newInstance();
        return m.invoke(inst, arg);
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
                TextureView tv = new TextureView(this);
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
                appendLog("Log kaydedildi: " + txt.getAbsolutePath());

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
                        appendLog("PNG hata: " + root(t));
                    }
                    toast("Kaydedildi: " + dir.getAbsolutePath());
                }, new Handler(Looper.getMainLooper()));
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
