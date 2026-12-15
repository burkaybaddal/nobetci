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
                "ril.gsm.imei", "ro.ril.oem.imei", "persist.vendor.radio.imei",
                "ro.vendor.ril.oem.imei", "ro.ril.oem.imei1", "ril.gsm.imei1"}) {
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

    /**
     * adbd 5555'te dinliyor mu (kisa TCP denemesi).
     *
     * Onemli duzeltme: eskiden yalniz 127.0.0.1 ve 192.168.10.10 deneniyordu.
     * Bu araçta adbd yalniz Wi-Fi arayuzunde (or. 10.113.198.103) dinliyor; bu
     * yuzden "adbd 5555: kapali" yaziyordu. Artik gercek yerel IP'ler de denenir.
     */
    public static boolean adbPortOpen(Context c) {
        for (String host : adbHosts(c)) {
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(host, 5555), 700);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** adbd'nin dinleyebilecegi adresler: gercek yerel IP'ler + loopback. */
    private static java.util.List<String> adbHosts(Context c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String wifi = AdbHelper.wifiAddress(c);
        if (wifi != null) out.add(wifi);
        for (String ip : AdbHelper.localAddresses()) {
            if (!out.contains(ip)) out.add(ip);
        }
        if (!out.contains("127.0.0.1")) out.add("127.0.0.1");
        return out;
    }

    /** Ekranda gosterilecek ozet. */
    public static String summary(Context c) {
        StringBuilder sb = new StringBuilder();
        String imei = imei(c);
        sb.append("IMEI: ").append(imei == null ? "okunamadi" : imei).append('\n');
        if (imei != null && imei.length() >= 6) {
            sb.append("IMEI son 6 hane: ")
                    .append(imei.substring(imei.length() - 6)).append('\n');
        } else {
            sb.append("IMEI icin: Ayarlar > Sistem > Hakkinda ")
                    .append("(Android 10 IMEI'yi uygulamaya vermez)\n");
        }
        String cc = countryCode();
        sb.append("Ulke kodu: ").append(cc == null ? "okunamadi" : cc).append('\n');
        if (cc != null) sb.append("USB klasoru: Third Party Apps ").append(cc).append('\n');
        sb.append("Seri no: ").append(String.valueOf(serial())).append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (sdk ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Model: ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append('\n');
        sb.append("adbd 5555: ").append(adbPortOpen(c) ? "DINLIYOR" : "kapali").append('\n');
        sb.append("ADB kimlik dogrulama: ")
                .append("secure=").append(String.valueOf(prop("ro.adb.secure")))
                .append("  debuggable=").append(String.valueOf(prop("ro.debuggable")))
                .append('\n');
        sb.append("Son ADB durumu: ").append(AdbHelper.lastStatus()).append('\n');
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
