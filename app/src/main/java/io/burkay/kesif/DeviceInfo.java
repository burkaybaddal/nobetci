package io.burkay.kesif;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.telephony.TelephonyManager;

/**
 * Cihaz kimligi / ulke kodu / ADB durumu — TestTools sifresi ve USB klasoru icin.
 *
 * BYD'de TestTools (ADB) ekrani IMEI'den turetilen bir sifreyle acilir; USB kurulum
 * klasoru de "Third Party Apps &lt;ulkeKodu&gt;" seklindedir. Bu sinif ikisini de
 * ekranda gosterir ki telefonda sifre uretmek / USB klasoru adlandirmak kolay olsun.
 */
public final class DeviceInfo {

    private DeviceInfo() {
    }

    public static String imei(Context c) {
        // 1) TelephonyManager (Android 10'da READ_PHONE_STATE gerekir)
        try {
            TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                String v = null;
                if (Build.VERSION.SDK_INT >= 26) v = tm.getImei();
                if (v == null) v = tm.getDeviceId();
                if (v != null && v.length() >= 8) return v;
            }
        } catch (Throwable ignored) {
        }
        // 2) Sistem ozellikleri
        for (String k : new String[]{"gsm.sim.imei", "persist.radio.imei", "gsm.imei",
                "ril.gsm.imei", "ro.ril.oem.imei"}) {
            String v = prop(k);
            if (v != null && v.length() >= 8) return v;
        }
        return null;
    }

    public static String serial() {
        try {
            if (Build.VERSION.SDK_INT >= 26) return Build.getSerial();
        } catch (Throwable ignored) {
        }
        String v = prop("ro.serialno");
        return v == null ? prop("ro.boot.serialno") : v;
    }

    /** "Third Party Apps <kod>" icin ulke kodu. */
    public static String countryCode() {
        for (String k : new String[]{"sys.byd.countrycode", "ro.byd.countrycode",
                "persist.sys.byd.countrycode", "ro.product.locale.region"}) {
            String v = prop(k);
            if (v != null && !v.isEmpty() && !"null".equals(v)) return v;
        }
        return null;
    }

    public static String androidId(Context c) {
        try {
            return Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Throwable t) {
            return null;
        }
    }

    /** adbd 5555'te dinliyor mu (kisa TCP denemesi). */
    public static boolean adbPortOpen() {
        for (String host : new String[]{"127.0.0.1", "192.168.10.10"}) {
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(host, 5555), 800);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** Ekranda gosterilecek ozet. */
    public static String summary(Context c) {
        StringBuilder sb = new StringBuilder();
        String imei = imei(c);
        sb.append("IMEI: ").append(imei == null ? "okunamadi" : imei).append('\n');
        if (imei != null && imei.length() >= 6) {
            sb.append("IMEI son 6 hane: ")
                    .append(imei.substring(imei.length() - 6)).append('\n');
        }
        String cc = countryCode();
        sb.append("Ulke kodu: ").append(cc == null ? "okunamadi" : cc).append('\n');
        if (cc != null) sb.append("USB klasoru: Third Party Apps ").append(cc).append('\n');
        sb.append("Seri no: ").append(String.valueOf(serial())).append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (sdk ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Model: ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append('\n');
        sb.append("adbd 5555: ").append(adbPortOpen() ? "DINLIYOR" : "kapali").append('\n');
        sb.append("BYD TestTools paketi: ")
                .append(BydDevTools.hasBydDevTools(c) ? "var" : "yok");
        return sb.toString();
    }

    /** android.os.SystemProperties (reflection; API 29'da gizli ama erisilebilir). */
    static String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object v = sp.getMethod("get", String.class).invoke(null, key);
            if (v instanceof String) {
                String s = ((String) v).trim();
                if (!s.isEmpty()) return s;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
