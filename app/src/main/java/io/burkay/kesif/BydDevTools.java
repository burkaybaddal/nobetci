package io.burkay.kesif;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

/**
 * BYD gelistirici/test ekranlarini acma yardimcisi.
 *
 * Neden gerekli: TestTools / ADB ayarlari uygulama menusunde yok; gizli muehendislik
 * menusunden, IMEI'den turetilen bir sifreyle aciliyor. Bu sinif bilinen tum
 * giris noktalarini sirayla dener ve hangisinin gercekten acildigini bildirir.
 *
 * Kaynak: wheregoes/byd-dolphin-hacking (MIT) — BydDevelopmentTools manifesti:
 *   com.byd.byddevelopmenttools / .ADBSettingsActivity
 *       action android.byd.intent.action.ADB_SETTINGS
 *   com.byd.byddevelopmenttools / .DevelopmentSettingsActivity
 *       action android.byd.intent.action.DEVELOPMENT_SETTINGS
 */
public final class BydDevTools {

    private BydDevTools() {
    }

    /** package, activity, action (null = yok), label */
    private static final String[][] TARGETS = {
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.ADBSettingsActivity",
                    "android.byd.intent.action.ADB_SETTINGS", "TestTools / ADB ayarlari"},
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.DevelopmentSettingsActivity",
                    "android.byd.intent.action.DEVELOPMENT_SETTINGS", "Gelistirici ayarlari"},
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.VerificationActivity",
                    "android.byd.intent.action.INPUT_CODE_VERIFICATION", "Dogrulama (sifre) ekrani"},
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.JumpActivity",
                    "android.byd.intent.action.VERIFICATION", "Dogrulama girisi"},
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.MainActivity", null,
                    "BYD gelistirici araclari"},
    };

    /** Bilinen tum giris noktalarini dener; ilk acilanin adini dondurur. */
    public static String openAdbSettings(Context c) {
        StringBuilder log = new StringBuilder();
        // 1) BYD'ye ozel aktiviteler (menude gizli olan TestTools/ADB ekrani)
        for (String[] t : TARGETS) {
            String r = tryStart(c, t[0], t[1], t[2]);
            if (r == null) {
                markSeen(c, t[2]);
                return t[3] + " acildi";
            }
            log.append(t[3]).append(": ").append(r).append('\n');
        }
        // 2) Standart Android gelistirici secenekleri (USB hata ayiklama anahtari)
        String[] actions = {
                Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                "android.settings.DEVICE_INFO_SETTINGS",
                Settings.ACTION_SETTINGS,
        };
        for (String a : actions) {
            try {
                Intent i = new Intent(a);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return "Android ayarlari acildi (" + a + ")";
            } catch (Throwable e) {
                log.append(a).append(": ").append(e.getClass().getSimpleName()).append('\n');
            }
        }
        // 3) Uygulama detay ekrani (izinler / otomatik baslatma)
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return "Uygulama ayarlari acildi";
        } catch (Throwable e) {
            log.append("app details: ").append(e.getClass().getSimpleName()).append('\n');
        }
        return "Hicbir ayar ekrani acilamadi:\n" + log;
    }

    /** Paket/aktivite kurulu mu? (menu ipucu icin) */
    public static boolean hasBydDevTools(Context c) {
        return installed(c, "com.byd.byddevelopmenttools");
    }

    private static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** activity acilirsa null, acilmazsa hata metni dondurur. */
    private static String tryStart(Context c, String pkg, String cls, String action) {
        try {
            if (!installed(c, pkg)) return "paket yok";
            Intent i = new Intent();
            if (action != null) i.setAction(action);
            i.setComponent(new ComponentName(pkg, cls));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return null;
        } catch (Throwable e) {
            return e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + shortMsg(e.getMessage()));
        }
    }

    private static String shortMsg(String m) {
        m = m.replace('\n', ' ');
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    /** Hangi giris noktasi denendi (tani icin saklanir). */
    private static void markSeen(Context c, String action) {
        try {
            c.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
                    .putString("adb_open_action", String.valueOf(action)).apply();
        } catch (Throwable ignored) {
        }
    }
}
