package io.burkay.kesif;

import android.content.Context;

import java.lang.reflect.Method;

/**
 * BYD "auto" sistem servisi uzerinden MCU uyandirma.
 * Arac kilitli/uykuda iken kameralarin guc almasini saglar.
 */
public final class Mcu {

    private static final int SVC_KEY = 1005;
    private static final int READ_TOKEN = -1728053245;  // 0x99000003
    private static final int WAKE_TOKEN = -1442840502;  // 0xAA00000A

    private static Object auto;
    private static Method getInt;
    private static Method setInt;
    private static boolean tried = false;

    private Mcu() {
    }

    private static synchronized void init(Context c) {
        if (tried) return;
        tried = true;
        try {
            auto = c.getApplicationContext().getSystemService("auto");
            if (auto != null) {
                getInt = auto.getClass().getMethod("getInt", int.class, int.class);
                setInt = auto.getClass().getMethod("setInt", int.class, int.class, int.class);
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean available(Context c) {
        init(c);
        return auto != null && getInt != null && setInt != null;
    }

    public static int read(Context c) {
        init(c);
        if (auto == null || getInt == null) return -1;
        try {
            Object r = getInt.invoke(auto, SVC_KEY, READ_TOKEN);
            return ((Number) r).intValue();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** MCU hazirsa true; 0 ise uyandirma gonderir ve hazir sayar. */
    public static boolean ensureAwake(Context c) {
        init(c);
        if (auto == null || getInt == null || setInt == null) return false;
        int s = read(c);
        if (s == 1 || s == 10) return true;
        if (s != 0) return false;
        try {
            Object r = setInt.invoke(auto, SVC_KEY, WAKE_TOKEN, 1);
            int code = r instanceof Number ? ((Number) r).intValue() : 0;
            return code == 0;
        } catch (Throwable t) {
            return false;
        }
    }
}
