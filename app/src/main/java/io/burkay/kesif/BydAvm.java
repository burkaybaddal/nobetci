package io.burkay.kesif;

import android.graphics.SurfaceTexture;
import android.view.Surface;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import dalvik.system.PathClassLoader;

/**
 * BYD DiLink AVM kamera koprusu (reflection).
 * Kanıtlanmış yol: bmmcamera.jar -> android.hardware.AVMCamera
 */
public final class BydAvm {

    private static final String AVM_NAME = "android.hardware.AVMCamera";
    private static final String INFO_NAME = "android.hardware.BmmCameraInfo";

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

    public static final String[] TAGS = {"avm:1", "avm:2", "avm:3", "avm:4", "avm:5", "pano_h"};

    private static Class<?> avmClass;
    private static Class<?> infoClass;
    private static String status = "cozulmedi";

    private Object camera;
    private int id = -1;

    public static synchronized String init() {
        if (avmClass != null) return status;
        ClassLoader parent = BydAvm.class.getClassLoader();
        try {
            avmClass = Class.forName(AVM_NAME, false, parent);
            status = "uygulama yukleyicisi";
        } catch (Throwable t) {
            for (String jar : JARS) {
                if (!new File(jar).exists()) continue;
                for (String lib : LIBS) {
                    try {
                        ClassLoader pcl = new PathClassLoader(jar, lib, parent);
                        avmClass = Class.forName(AVM_NAME, false, pcl);
                        status = jar;
                        break;
                    } catch (Throwable ignored) {
                    }
                }
                if (avmClass != null) break;
            }
        }
        if (avmClass != null) {
            try {
                infoClass = Class.forName(INFO_NAME, false, avmClass.getClassLoader());
            } catch (Throwable ignored) {
            }
        }
        if (avmClass == null) status = "AVMCamera bulunamadi";
        return status;
    }

    public static boolean ready() {
        return avmClass != null;
    }

    public static String status() {
        return status;
    }

    private static Object newInfo() {
        if (infoClass == null) return null;
        try {
            return infoClass.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            return null;
        }
    }

    public static int[] resolveIds() {
        List<Integer> ids = new ArrayList<>();
        if (infoClass != null) {
            List<String> tags = new ArrayList<>();
            try {
                Method m = infoClass.getMethod("getValidCameraTag");
                Object inst = Modifier.isStatic(m.getModifiers()) ? null : newInfo();
                Object r = m.invoke(inst);
                if (r instanceof Iterable) {
                    for (Object o : (Iterable<?>) r) {
                        if (o != null) tags.add(String.valueOf(o));
                    }
                }
            } catch (Throwable ignored) {
            }
            for (String t : TAGS) if (!tags.contains(t)) tags.add(t);

            try {
                Method m = infoClass.getMethod("getCameraId", String.class);
                Object inst = Modifier.isStatic(m.getModifiers()) ? null : newInfo();
                for (String tag : tags) {
                    try {
                        Object r = m.invoke(inst, tag);
                        if (r instanceof Number) {
                            int v = ((Number) r).intValue();
                            if (v >= 0 && !ids.contains(v)) ids.add(v);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (ids.isEmpty()) {
            for (int i = 0; i < 6; i++) ids.add(i);
        }
        int[] out = new int[ids.size()];
        for (int i = 0; i < out.length; i++) out[i] = ids.get(i);
        return out;
    }

    /** Ilk acilabilen kamerayi acar (zaten aciksa tekrar acmaz). */
    public boolean openFirst() {
        if (avmClass == null) return false;
        if (camera != null) return true;
        int[] ids = resolveIds();
        for (int candidate : ids) {
            try {
                Object obj = avmClass.getMethod("open", int.class).invoke(null, candidate);
                if (obj != null) {
                    camera = obj;
                    id = candidate;
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public int id() {
        return id;
    }

    public boolean isOpen() {
        return camera != null;
    }

    public boolean addTexture(SurfaceTexture st, int channel) {
        return invokeBool("addTexture", new Class<?>[]{SurfaceTexture.class, int.class},
                new Object[]{st, channel});
    }

    public boolean addSurfacePreview(Surface s, int channel) {
        return invokeBool("setPreviewSurface", new Class<?>[]{Surface.class, int.class},
                new Object[]{s, channel});
    }

    /** Encoder giris yuzeyini kanala baglar (ekransiz kayit icin). Birden cok imza dener. */
    public boolean bindSurface(Surface s, int channel) {
        if (camera == null) return false;
        String[] names = {"setPreviewSurface", "setSurface", "addSurface", "addPreviewSurface",
                "setPreview", "bindSurface"};
        for (String name : names) {
            if (tryInvoke(name, new Class<?>[]{Surface.class, int.class}, new Object[]{s, channel})) return true;
        }
        for (String name : names) {
            if (tryInvoke(name, new Class<?>[]{int.class, Surface.class}, new Object[]{channel, s})) return true;
        }
        return false;
    }

    private boolean tryInvoke(String name, Class<?>[] types, Object[] args) {
        try {
            Object r = avmClass.getMethod(name, types).invoke(camera, args);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean startPreview() {
        if (camera == null) return false;
        try {
            avmClass.getMethod("startPreview").invoke(camera);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean stopPreview() {
        if (camera == null) return false;
        try {
            avmClass.getMethod("stopPreview").invoke(camera);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public void close() {
        if (camera == null) return;
        try {
            avmClass.getMethod("stopPreview").invoke(camera);
        } catch (Throwable ignored) {
        }
        try {
            avmClass.getMethod("close").invoke(camera);
        } catch (Throwable ignored) {
        }
        camera = null;
        id = -1;
    }

    private boolean invokeBool(String name, Class<?>[] types, Object[] args) {
        if (camera == null) return false;
        try {
            Object r = avmClass.getMethod(name, types).invoke(camera, args);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String describe() {
        if (avmClass == null) return "AVMCamera yok";
        StringBuilder sb = new StringBuilder();
        sb.append("sinif=").append(avmClass.getName()).append(" kaynak=").append(status);
        return sb.toString();
    }
}
