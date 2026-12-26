package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Aracin derin uykuya (STR) girmesini engellemeye calisir. Iki ayri yol dener:
 *
 *  1) AP hold: ADB shell (uid 2000) ile vendor.peripheral.shutdown_critical_list
 *     listesine kendi tokenimizi ekler ve vendor.peripheral.nobetci.state=ONLINE yapar.
 *     ADB yardimcisi (adb_helper) acik ve arac wireless ADB'si yetkiliyse calisir.
 *     Script ciktisi teshis icin saklanir (hangi adimda reddedildigi gorunur).
 *  2) BYD HAL keep-awake: GERCEK uygulama Context'i ile denenir, IZIN TAKLIDI YOKTUR.
 *     Sirasiyla: BYDAutoPowerDevice (MCU hold + wakeUpMcu), BYDAutoSpecialDevice
 *     (sentry 1901/1902 ve DiLink4 0x2EA0 cifti), BYDAutoPanoramaDevice (work mode),
 *     BYDAutoDeviceManager.setInt(...), getSystemService("auto").setInt(...).
 *     Her cagrinin gercek sonucu (OK / rc / izin yok) ozete yazilir.
 *
 * Kullanici kapaliysa (keep_awake_on=false) hicbir sey yapilmaz. Acikken 5 sn'de bir
 * tazelenir. 12V aku dusukse (aku_low veya voltaj < AkuGuard.LOW_V) guvenlik icin
 * otomatik kapatilir ve telefona UYKU ENGEL bildirimi gonderilir.
 */
public final class KeepAwake {

    static final String P = "ayar";
    static final String PREF_ON = "keep_awake_on";
    static final String PREF_AP = "ka_ap";
    static final String PREF_AP_OUT = "ka_ap_out";
    static final String PREF_HAL = "ka_hal";
    static final String PREF_HELD = "ka_held";
    static final String PREF_MSG = "ka_msg";
    static final String PREF_LAST = "ka_last_ms";
    static final String PREF_CNT = "ka_cnt";

    static final String TOKEN = "nobetci";
    static final String PROP_LIST = "vendor.peripheral.shutdown_critical_list";
    static final String PROP_STATE = "vendor.peripheral.nobetci.state";
    static final String AP_OK = "OK";
    static final String AP_NO = "yok";
    static final String AP_NO_ADB = "ADB yok";
    static final String AP_NO_APPROVAL = "ADB onay bekliyor";

    static final String POWER_CLS = "android.hardware.bydauto.power.BYDAutoPowerDevice";
    static final String[] SPECIAL_CLS = {
            "android.hardware.bydauto.special.BYDAutoSpecialDevice",
            "android.hardware.special.BYDAutoSpecialDevice"
    };
    static final String PANO_CLS = "android.hardware.bydauto.panorama.BYDAutoPanoramaDevice";
    static final String MGR_CLS = "android.hardware.bydauto.BYDAutoDeviceManager";
    static final int FEAT_POWER_HOLD = -1442840502;
    static final int FEAT_SENTRY_ENTER = 1901;
    static final int FEAT_SENTRY_STATE = 1902;
    static final int FEAT_SENTRY_ENTER_D4 = 782237711;
    static final int FEAT_SENTRY_STATE_D4 = 782237728;
    static final int FEAT_PANO_WORK = 1306529812;
    static final int DEV_POWER = 1005;
    static final int DEV_SPECIAL = 1049;
    static final int DEV_PANO = 1031;

    static final long TICK_MS = 5000L;
    static final long AP_CHECK_MS = 10000L;
    static final long AP_RETRY_MS = 30000L;
    static final long HAL_REFRESH_MS = 15000L;
    static final long HAL_RETRY_MS = 60000L;

    private static volatile boolean started = false;
    private static volatile boolean apOk = false;
    private static volatile boolean halOk = false;
    private static volatile long lastAdbTryMs = 0;
    private static volatile long lastHalTryMs = 0;
    private static volatile boolean released = true;

    private KeepAwake() {
    }

    /** KeepAliveService baslarken bir kez cagirir; dongu 5 sn'de bir calisir. */
    public static void start(Context c) {
        if (c == null || started) return;
        started = true;
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        Thread t = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    tick(app);
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(TICK_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "keep-awake");
        t.setDaemon(true);
        t.start();
    }

    public static boolean isEnabled(Context c) {
        return c != null && c.getSharedPreferences(P, Context.MODE_PRIVATE)
                .getBoolean(PREF_ON, false);
    }

    /** En az bir yol (AP hold veya HAL) gercekten tutuldu mu? (ACK dogrulugu icin) */
    public static boolean isActive(Context c) {
        if (c == null) return false;
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        return activeFrom(pr.getString(PREF_AP, AP_NO), pr.getString(PREF_HELD, ""));
    }

    static boolean activeFrom(String ap, String held) {
        return AP_OK.equals(ap) || (held != null && !held.trim().isEmpty());
    }

    /** Dongu turu: acikken tazele, kapaliyken bir kez birak. */
    static synchronized void tick(Context c) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        if (!pr.getBoolean(PREF_ON, false)) {
            if (!released) {
                String sum = releaseAll(c, pr);
                released = true;
                Trace.log(c, "uykuengel", "birakildi: " + sum);
            }
            return;
        }
        released = false;
        String low = akuLowReason(c, pr);
        if (low != null) {
            pr.edit().putBoolean(PREF_ON, false).apply();
            String sum = releaseAll(c, pr);
            released = true;
            String msg = "Otomatik kapatildi: " + low + " | birakma: " + sum;
            save(c, pr, AP_NO, "kapali", msg);
            Trace.log(c, "uykuengel", msg);
            Diag.event(c, "uykuengel", "warn", "AKU_DUSUK", Diag.clean(msg));
            notifyNow(c, msg);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastAdbTryMs >= AP_CHECK_MS) {
            doAp(c, pr);
        }
        long gap = halOk ? HAL_REFRESH_MS : HAL_RETRY_MS;
        if (now - lastHalTryMs >= gap) {
            doHal(c, pr, true);
        }
    }

    /**
     * ADB baglantisi kurulunca uyku engellemeyi kendiliginden acar.
     * Kapaliyken (veya hic acilmamisken) cagrilir; zaten aciksa dokunmaz.
     * Kullanici ayni surecte kapatirsa tekrar zorla acmamak icin yalniz
     * baglanti yeni kuruldugunda cagrilir.
     */
    public static synchronized boolean autoEnable(Context c) {
        if (c == null) return false;
        if (isEnabled(c)) return false;
        String sum = setEnabled(c, true);
        Trace.log(c, "uykuengel", "ADB bagli: otomatik ACIK | " + sum.replace('\n', ' '));
        return true;
    }

    /** Anahtar durumunu degistirir, hemen uygular/birakir ve ozet dondurur. */
    public static synchronized String setEnabled(Context c, boolean on) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        pr.edit().putBoolean(PREF_ON, on).apply();
        start(c);
        String sum;
        if (on) {
            released = false;
            lastAdbTryMs = 0;
            lastHalTryMs = 0;
            sum = applyNow(c);
        } else {
            sum = releaseNow(c);
        }
        Trace.log(c, "uykuengel", (on ? "ACIK" : "KAPALI") + ": " + sum.replace('\n', ' '));
        Diag.event(c, "uykuengel", "info", on ? "AC" : "KAPAT", Diag.clean(sum));
        notifyNow(c, (on ? "ACIK" : "KAPALI") + " | " + sum);
        return sum;
    }

    /** Hemen bir tur uygular (dongu de bunu kullanir). */
    public static synchronized String applyNow(Context c) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        if (!pr.getBoolean(PREF_ON, false)) {
            return "kapali";
        }
        String low = akuLowReason(c, pr);
        if (low != null) {
            pr.edit().putBoolean(PREF_ON, false).apply();
            String sum = releaseAll(c, pr);
            released = true;
            String msg = "Otomatik kapatildi: " + low + " | birakma: " + sum;
            save(c, pr, AP_NO, "kapali", msg);
            notifyNow(c, msg);
            return msg;
        }
        doAp(c, pr);
        doHal(c, pr, true);
        return summary(c);
    }

    /** Acikken birakir; kapaliyken de cagrilabilir (idempotent). */
    public static synchronized String releaseNow(Context c) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        String sum = releaseAll(c, pr);
        released = true;
        Trace.log(c, "uykuengel", "birakildi: " + sum.replace('\n', ' '));
        Diag.event(c, "uykuengel", "info", "BIRAK", Diag.clean(sum));
        notifyNow(c, "KAPALI | " + sum);
        return sum;
    }

    /** Kisa ozet (telefon/UI icin). */
    public static String summary(Context c) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        String ap = pr.getString(PREF_AP, AP_NO);
        String out = pr.getString(PREF_AP_OUT, "");
        String mk = markerOf(out);
        String hal = pr.getString(PREF_HAL, "yok");
        return "ap=" + ap + (mk.isEmpty() ? "" : "(" + mk + ")") + " | hal=" + hal;
    }

    /** AP script ciktisindan kisa neden etiketi. */
    static String markerOf(String out) {
        if (out == null || out.trim().isEmpty()) return "";
        String s = out.replace('\r', ' ').replace('\n', ' ');
        String[] markers = {"BAD_LIST", "BAD_STATE_CHECK", "BAD_STATE", "BAD_TOKEN", "APPLIED",
                "setprop: failed", "Failed to set property", "Permission denied"};
        for (String m : markers) {
            if (s.contains(m)) return m;
        }
        s = s.replaceAll("\\s+", " ").trim();
        if (s.contains("BEFORE=") || s.contains("STATE=") || s.contains("AFTER=")) {
            return "ayrinti"; // script calisti ama beklenen sonuc yok
        }
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    static String condense(String out) {
        if (out == null) return "";
        String s = out.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return s.length() > 220 ? s.substring(0, 220) : s;
    }

    // ------------------------------------------------------------------ AP hold

    static String applyScript() {
        return "P=" + PROP_LIST + "; S=" + PROP_STATE + "; T=" + TOKEN + "; "
                + "CUR=$(getprop $P); echo \"BEFORE=$CUR\"; "
                + "case \" $CUR \" in *\" $T \"*) ;; *) setprop $P \"${CUR:+$CUR }$T\" || { echo BAD_LIST; exit 2; };; esac; "
                + "setprop $S ONLINE || { echo BAD_STATE; exit 3; }; "
                + "[ \"$(getprop $S)\" = ONLINE ] || { echo BAD_STATE_CHECK; exit 4; }; "
                + "NEW=$(getprop $P); echo \"AFTER=$NEW\"; "
                + "case \" $NEW \" in *\" $T \"*) echo APPLIED;; *) echo BAD_TOKEN; exit 5;; esac";
    }

    static String checkScript() {
        return "P=" + PROP_LIST + "; S=" + PROP_STATE + "; T=" + TOKEN + "; "
                + "SV=$(getprop $S); LV=$(getprop $P); echo \"STATE=$SV\"; "
                + "if [ \"$SV\" = ONLINE ]; then "
                + "case \" $LV \" in *\" $T \"*) echo OK;; *) echo NO;; esac; "
                + "else echo NO; fi";
    }

    static String releaseScript() {
        return "P=" + PROP_LIST + "; S=" + PROP_STATE + "; T=" + TOKEN + "; "
                + "setprop $S OFFLINE; CUR=$(getprop $P); NEW=\"\"; "
                + "for t in $CUR; do [ \"$t\" = \"$T\" ] || NEW=\"${NEW:+$NEW }$t\"; done; "
                + "[ \"$NEW\" = \"$CUR\" ] || setprop $P \"$NEW\"; "
                + "NOW=$(getprop $P); echo \"STATE=$(getprop $S)\"; echo \"LIST=$NOW\"; "
                + "case \" $NOW \" in *\" $T \"*) echo BAD_TOKEN; exit 5;; *) echo RELEASED;; esac";
    }

    /** ADB shell ciktisinda tam satir olarak OK var mi? (checkScript sonucu) */
    static boolean checkOk(String out) {
        if (out == null) return false;
        for (String l : out.split("\\r?\\n")) {
            if ("OK".equals(l.trim())) return true;
        }
        return false;
    }

    static boolean applied(String out) {
        return out != null && out.contains("APPLIED");
    }

    static boolean releasedOut(String out) {
        return out != null && out.contains("RELEASED");
    }

    private static void doAp(Context c, SharedPreferences pr) {
        long now = System.currentTimeMillis();
        // Basarisizlikta daha uzun bekle (adres taramasi / onay penceresi tetiklememek icin).
        lastAdbTryMs = now + (AP_RETRY_MS - AP_CHECK_MS);
        boolean allowAdb = pr.getBoolean("adb_helper", false) || AP_OK.equals(pr.getString(PREF_AP, ""));
        if (!allowAdb) {
            apOk = false;
            pr.edit().putString(PREF_AP, AP_NO_ADB).putString(PREF_AP_OUT, "adb_helper kapali").apply();
            return;
        }
        if (AdbHelper.onHold(c)) {
            // RSA onayi araç ekraninda bekleniyor: onay penceresini tekrarlamamak
            // icin suresi dolana kadar bekle (AdbHelper.HOLD_RETRY_MS sonra yeniden dener).
            apOk = false;
            pr.edit().putString(PREF_AP, AP_NO_APPROVAL)
                    .putString(PREF_AP_OUT, AdbHelper.holdLabel(c)).apply();
            return;
        }
        AdbClient cl;
        try {
            cl = AdbHelper.conn(c);
        } catch (Throwable t) {
            cl = null;
        }
        if (cl == null) {
            apOk = false;
            String st = AdbHelper.lastStatus();
            boolean wait = st != null && (st.contains("onay") || st.contains("izin"));
            // Neden kisa ozete yazilsin: adbd 5555 reboot sonrasi kapanabiliyor;
            // ozet "ap=ADB yok(adbd kapali; TestTools > Wireless adb debug switch)" desin.
            String why = DeviceInfo.adbPortOpen() ? condense(st)
                    : "adbd 5555 kapali; TestTools > Wireless adb debug switch";
            pr.edit().putString(PREF_AP, wait ? AP_NO_APPROVAL : AP_NO_ADB)
                    .putString(PREF_AP_OUT, wait ? condense(st) : why).apply();
            return;
        }
        // ADB gercekten calisiyor: uyku engelleme icin yardimciyi kalici ac
        // (watchdog servisi ayakta tutsun, boylece surec yeniden baslasa da yol acik kalsin).
        if (!pr.getBoolean("adb_helper", false) || AdbHelper.onHold(c)) {
            pr.edit().putBoolean("adb_helper", true).apply();
            AdbHelperService.start(c);
        }
        lastAdbTryMs = System.currentTimeMillis();
        try {
            String chk = cl.shell(checkScript(), 5000);
            if (checkOk(chk)) {
                apOk = true;
                pr.edit().putString(PREF_AP, AP_OK).putString(PREF_AP_OUT, "").apply();
                return;
            }
            String out = cl.shell(applyScript(), 6000);
            boolean ok = applied(out);
            apOk = ok;
            pr.edit().putString(PREF_AP, ok ? AP_OK : AP_NO)
                    .putString(PREF_AP_OUT, condense(out)).apply();
            if (ok) {
                pr.edit().putInt(PREF_CNT, pr.getInt(PREF_CNT, 0) + 1).apply();
            } else {
                lastAdbTryMs = System.currentTimeMillis() + (AP_RETRY_MS - AP_CHECK_MS);
            }
            pr.edit().putLong(PREF_LAST, System.currentTimeMillis()).apply();
        } catch (Throwable t) {
            apOk = false;
            pr.edit().putString(PREF_AP, AP_NO)
                    .putString(PREF_AP_OUT, "hata:" + t.getClass().getSimpleName()).apply();
            lastAdbTryMs = System.currentTimeMillis() + (AP_RETRY_MS - AP_CHECK_MS);
        }
    }

    private static void doApRelease(Context c, SharedPreferences pr, Report r) {
        boolean allowAdb = pr.getBoolean("adb_helper", false) || AP_OK.equals(pr.getString(PREF_AP, ""));
        if (!allowAdb || AdbHelper.onHold(c)) {
            r.add("ap", AP_NO_ADB);
            return;
        }
        try {
            AdbClient cl = AdbHelper.conn(c);
            if (cl == null) {
                r.add("ap", AP_NO_ADB);
                return;
            }
            String out = cl.shell(releaseScript(), 6000);
            r.add("ap", releasedOut(out) ? "birakildi" : "birakilamadi");
        } catch (Throwable t) {
            r.add("ap", "hata:" + t.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------ HAL

    private static final class R {
        final boolean ok;
        final String msg;

        R(boolean ok, String msg) {
            this.ok = ok;
            this.msg = msg;
        }
    }

    private static final class Report {
        final StringBuilder sb = new StringBuilder();
        final Set<String> okKeys = new LinkedHashSet<>();

        void add(String k, String v) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(k).append('=').append(v == null ? "" : v);
        }

        void ok(String key) {
            okKeys.add(key);
        }

        String text() {
            return sb.toString();
        }
    }

    private static Context realCtx(Context c) {
        try {
            Context app = c.getApplicationContext();
            return app != null ? app : c;
        } catch (Throwable t) {
            return c;
        }
    }

    private static Class<?> loadCls(String name) {
        try {
            ClassLoader cl = KeepAwake.class.getClassLoader();
            if (cl != null) return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
        }
        try {
            return Class.forName(name, false, ClassLoader.getSystemClassLoader());
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String shortErr(Throwable t) {
        Throwable x = t;
        if (x instanceof InvocationTargetException && x.getCause() != null) x = x.getCause();
        String n = x.getClass().getSimpleName();
        String m = x.getMessage();
        boolean perm = (x instanceof SecurityException)
                || (m != null && (m.contains("PERMISSION_DENIED") || m.contains("permission") || m.contains("Permission")));
        if (perm) return "izin yok";
        if (x instanceof NoSuchMethodException) return "metod yok";
        if (x instanceof ClassNotFoundException) return "sinif yok";
        String s = "hata:" + n;
        return s;
    }

    private static Object getInstance(Class<?> k, Context real) throws Throwable {
        Method gi = BydHalDiscovery.findGetInstance(k);
        if (gi == null) throw new NoSuchMethodException("getInstance");
        try {
            if (BydHalDiscovery.getInstanceUsesContext(gi)) return gi.invoke(null, real);
            return gi.invoke(null);
        } catch (InvocationTargetException e) {
            throw e.getTargetException() != null ? e.getTargetException() : e;
        }
    }

    /**
     * BYD HAL sonucu: yalniz 0 basaridir. Pozitif degerler de hata kodudur
     * (Overdrive writeConfirmed yalniz code==0 kabul eder); void/cagri sonucu
     * dogrulanamadigi icin "yanit yok" sayilir ve tutulmus sayilmaz.
     */
    private static R rcResult(Object res) {
        if (res == null) return new R(false, "yanit yok");
        if (res instanceof Boolean) {
            return ((Boolean) res) ? new R(true, "OK") : new R(false, "false");
        }
        if (res instanceof Number) {
            int rc = ((Number) res).intValue();
            return rc == 0 ? new R(true, "OK") : new R(false, rc > 0 ? "rc:" + rc : String.valueOf(rc));
        }
        return new R(false, "yanit yok");
    }

    private static int deviceType(Object dev, int fallback) {
        try {
            Method m = dev.getClass().getMethod("getType");
            Object v = m.invoke(dev);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        try {
            Method m = dev.getClass().getMethod("getDevicetype");
            Object v = m.invoke(dev);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /** BYD HAL'e set(int[]{feature}, BYDAutoEventValue{intValue}) cagrisi. */
    private static R halWrite(Object dev, int feature, int value) {
        try {
            Class<?> evCls = loadCls("android.hardware.bydauto.BYDAutoEventValue");
            if (evCls == null) return new R(false, "eventvalue yok");
            Object ev = evCls.getConstructor().newInstance();
            try {
                evCls.getField("intValue").setInt(ev, value);
            } catch (NoSuchFieldException nf) {
                try {
                    Method s = evCls.getMethod("setIntValue", int.class);
                    s.invoke(ev, value);
                } catch (Throwable t) {
                    return new R(false, "intValue yok");
                }
            }
            Method set = dev.getClass().getMethod("set", int[].class, evCls);
            Object res = set.invoke(dev, new int[]{feature}, ev);
            return rcResult(res);
        } catch (Throwable t) {
            return new R(false, shortErr(t));
        }
    }

    /** Eski usul 3 int'li set(deviceType, featureId, value) varsa dener. */
    private static R halWrite3(Object dev, int fallbackType, int feature, int value) {
        Method m;
        try {
            m = dev.getClass().getMethod("set", int.class, int.class, int.class);
        } catch (NoSuchMethodException e) {
            return null;
        } catch (Throwable t) {
            return new R(false, shortErr(t));
        }
        try {
            Object res = m.invoke(dev, deviceType(dev, fallbackType), feature, value);
            return rcResult(res);
        } catch (Throwable t) {
            return new R(false, shortErr(t));
        }
    }

    private static R setIntOn(Object target, int devType, int feature, int value) {
        try {
            Method m = target.getClass().getMethod("setInt", int.class, int.class, int.class);
            Object res = m.invoke(target, devType, feature, value);
            return rcResult(res);
        } catch (Throwable t) {
            return new R(false, shortErr(t));
        }
    }

    private static final int[] SP_IDS = {FEAT_SENTRY_ENTER, FEAT_SENTRY_STATE, FEAT_SENTRY_ENTER_D4, FEAT_SENTRY_STATE_D4};
    private static final String[] SP_NAMES = {"1901", "1902", "2EA00F", "2EA020"};

    private static int spVal(int i, boolean hold) {
        if (i == 0) return hold ? 1 : 0;   // 1901
        if (i == 1) return hold ? 1 : 2;   // 1902
        if (i == 2) return hold ? 1 : 0;   // 0x2EA0000F
        return hold ? 1 : 2;               // 0x2EA00020
    }

    private static Object resolveDev(String[] clsNames, Context real, String key, Report r) {
        for (String cn : clsNames) {
            Class<?> k = loadCls(cn);
            if (k == null) continue;
            try {
                Object dev = getInstance(k, real);
                if (dev != null) return dev;
            } catch (Throwable t) {
                r.add(key, "getInstance " + shortErr(t));
                return null;
            }
        }
        return null;
    }

    private static void probePower(Context real, boolean hold, Report r) {
        Class<?> k = loadCls(POWER_CLS);
        if (k == null) {
            r.add("pwr", "sinif yok");
            return;
        }
        Object dev;
        try {
            dev = getInstance(k, real);
        } catch (Throwable t) {
            r.add("pwr", "getInstance " + shortErr(t));
            return;
        }
        if (dev == null) {
            r.add("pwr", "getInstance null");
            return;
        }
        R w = halWrite(dev, FEAT_POWER_HOLD, hold ? 1 : 0);
        R w3 = halWrite3(dev, DEV_POWER, FEAT_POWER_HOLD, hold ? 1 : 0);
        if (w3 != null && (!w.ok && w3.ok)) w = w3;
        StringBuilder s = new StringBuilder(w.msg);
        if (!w.ok && w3 != null) s.append("/3int=").append(w3.msg);
        if (hold && w.ok) {
            try {
                Method wake = dev.getClass().getMethod("wakeUpMcu");
                Object wr = wake.invoke(dev);
                R wrc = rcResult(wr);
                s.append(" wake=").append(wrc.msg);
            } catch (Throwable t) {
                s.append(" wake=").append(shortErr(t));
            }
            r.ok("pwr");
        }
        r.add("pwr", s.toString());
    }

    private static void probeSpecial(Context real, boolean hold, Report r) {
        Object dev = resolveDev(SPECIAL_CLS, real, "sp", r);
        if (dev == null) {
            if (r.sb.indexOf("sp=") < 0) r.add("sp", "sinif yok");
            return;
        }
        boolean any = false;
        for (int i = 0; i < SP_IDS.length; i++) {
            R x = halWrite(dev, SP_IDS[i], spVal(i, hold));
            r.add("sp" + SP_NAMES[i], x.msg);
            if (x.ok) any = true;
        }
        R x3 = halWrite3(dev, DEV_SPECIAL, FEAT_SENTRY_ENTER, hold ? 1 : 0);
        if (x3 != null) {
            r.add("sp3", x3.msg);
            if (x3.ok) any = true;
        }
        if (any) r.ok("sp");
    }

    private static void probePano(Context real, boolean hold, Report r) {
        Class<?> k = loadCls(PANO_CLS);
        if (k == null) {
            r.add("pano", "sinif yok");
            return;
        }
        Object dev;
        try {
            dev = getInstance(k, real);
        } catch (Throwable t) {
            r.add("pano", "getInstance " + shortErr(t));
            return;
        }
        if (dev == null) {
            r.add("pano", "getInstance null");
            return;
        }
        R x = halWrite(dev, FEAT_PANO_WORK, hold ? 1 : 0);
        r.add("pano", x.msg);
        if (x.ok) r.ok("pano");
    }

    private static void probeManager(Context real, boolean hold, Report r) {
        Class<?> k = loadCls(MGR_CLS);
        if (k == null) {
            r.add("mgr", "sinif yok");
            return;
        }
        Object mgr;
        try {
            mgr = getInstance(k, real);
        } catch (Throwable t) {
            r.add("mgr", "getInstance " + shortErr(t));
            return;
        }
        if (mgr == null) {
            r.add("mgr", "getInstance null");
            return;
        }
        boolean any = false;
        // power hold
        R a = setIntOn(mgr, DEV_POWER, FEAT_POWER_HOLD, hold ? 1 : 0);
        r.add("mgrP", a.msg);
        if (a.ok) any = true;
        // special cifti
        for (int i = 0; i < 2; i++) {
            R b = setIntOn(mgr, DEV_SPECIAL, SP_IDS[i], spVal(i, hold));
            r.add("mgrS" + SP_NAMES[i], b.msg);
            if (b.ok) any = true;
        }
        // panorama work mode
        R c = setIntOn(mgr, DEV_PANO, FEAT_PANO_WORK, hold ? 1 : 0);
        r.add("mgrPano", c.msg);
        if (c.ok) any = true;
        if (any) r.ok("mgr");
    }

    private static void probeAuto(Context real, boolean hold, Report r) {
        Object auto;
        try {
            auto = real.getSystemService("auto");
        } catch (Throwable t) {
            r.add("auto", "hata:" + t.getClass().getSimpleName());
            return;
        }
        if (auto == null) {
            r.add("auto", "servis yok");
            return;
        }
        boolean any = false;
        R a = setIntOn(auto, DEV_POWER, FEAT_POWER_HOLD, hold ? 1 : 0);
        r.add("autoP", a.msg);
        if (a.ok) any = true;
        for (int i = 0; i < 2; i++) {
            R b = setIntOn(auto, DEV_SPECIAL, SP_IDS[i], spVal(i, hold));
            r.add("autoS" + SP_NAMES[i], b.msg);
            if (b.ok) any = true;
        }
        R c = setIntOn(auto, DEV_PANO, FEAT_PANO_WORK, hold ? 1 : 0);
        r.add("autoPano", c.msg);
        if (c.ok) any = true;
        if (any) r.ok("auto");
    }

    /** Hold: tum adaylari dener, gercek sonuclari tek satir ozet olarak dondurur. */
    private static String halHold(Context c, boolean[] okOut, String[] keysOut) {
        Context real = realCtx(c);
        Report r = new Report();
        probePower(real, true, r);
        probeSpecial(real, true, r);
        probePano(real, true, r);
        probeManager(real, true, r);
        probeAuto(real, true, r);
        if (okOut != null && okOut.length > 0) okOut[0] = !r.okKeys.isEmpty();
        if (keysOut != null && keysOut.length > 0) keysOut[0] = join(r.okKeys);
        return r.text();
    }

    /** Release: yalniz daha once basariyla tutulan yollari birakir (kubra yazma yok). */
    private static String halRelease(Context c, Set<String> held) {
        if (held.isEmpty()) return "birakildi";
        Context real = realCtx(c);
        Report r = new Report();
        if (held.contains("pwr")) {
            Class<?> k = loadCls(POWER_CLS);
            if (k != null) {
                try {
                    Object dev = getInstance(k, real);
                    if (dev != null) {
                        R x = halWrite(dev, FEAT_POWER_HOLD, 0);
                        r.add("pwr", x.msg);
                    }
                } catch (Throwable t) {
                    r.add("pwr", shortErr(t));
                }
            }
        }
        if (held.contains("sp")) {
            Object dev = resolveDev(SPECIAL_CLS, real, "sp", r);
            if (dev != null) {
                for (int i = 0; i < SP_IDS.length; i++) halWrite(dev, SP_IDS[i], spVal(i, false));
                halWrite3(dev, DEV_SPECIAL, FEAT_SENTRY_ENTER, 0);
                r.add("sp", "birakildi");
            }
        }
        if (held.contains("pano")) {
            Class<?> k = loadCls(PANO_CLS);
            if (k != null) {
                try {
                    Object dev = getInstance(k, real);
                    if (dev != null) {
                        R x = halWrite(dev, FEAT_PANO_WORK, 0);
                        r.add("pano", x.msg);
                    }
                } catch (Throwable t) {
                    r.add("pano", shortErr(t));
                }
            }
        }
        if (held.contains("mgr")) {
            Class<?> k = loadCls(MGR_CLS);
            if (k != null) {
                try {
                    Object mgr = getInstance(k, real);
                    if (mgr != null) {
                        setIntOn(mgr, DEV_POWER, FEAT_POWER_HOLD, 0);
                        for (int i = 0; i < 2; i++) setIntOn(mgr, DEV_SPECIAL, SP_IDS[i], spVal(i, false));
                        setIntOn(mgr, DEV_PANO, FEAT_PANO_WORK, 0);
                        r.add("mgr", "birakildi");
                    }
                } catch (Throwable t) {
                    r.add("mgr", shortErr(t));
                }
            }
        }
        if (held.contains("auto")) {
            try {
                Object auto = real.getSystemService("auto");
                if (auto != null) {
                    setIntOn(auto, DEV_POWER, FEAT_POWER_HOLD, 0);
                    for (int i = 0; i < 2; i++) setIntOn(auto, DEV_SPECIAL, SP_IDS[i], spVal(i, false));
                    setIntOn(auto, DEV_PANO, FEAT_PANO_WORK, 0);
                    r.add("auto", "birakildi");
                }
            } catch (Throwable t) {
                r.add("auto", shortErr(t));
            }
        }
        return r.text();
    }

    private static String join(Set<String> s) {
        StringBuilder sb = new StringBuilder();
        for (String x : s) {
            if (sb.length() > 0) sb.append(',');
            sb.append(x);
        }
        return sb.toString();
    }

    private static Set<String> split(String s) {
        Set<String> out = new LinkedHashSet<>();
        if (s == null) return out;
        for (String p : s.split(",")) {
            if (p != null && !p.trim().isEmpty()) out.add(p.trim());
        }
        return out;
    }

    private static void doHal(Context c, SharedPreferences pr, boolean hold) {
        lastHalTryMs = System.currentTimeMillis();
        boolean[] ok = new boolean[]{false};
        String[] keys = new String[]{""};
        String s = halHold(c, ok, keys);
        halOk = ok[0];
        Set<String> prev = split(pr.getString(PREF_HELD, ""));
        if (hold && ok[0]) {
            prev.addAll(split(keys[0]));
        }
        pr.edit().putString(PREF_HAL, cap(s, 500))
                .putString(PREF_HELD, join(prev))
                .putLong(PREF_LAST, System.currentTimeMillis()).apply();
    }

    private static String cap(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }

    // ------------------------------------------------------------------ ortak

    /** 12V aku dusuk mu? Dusukse neden metni, degilse null. */
    static String akuLowReason(Context c, SharedPreferences pr) {
        if (pr != null && pr.getBoolean("aku_low", false)) return "aku_low";
        try {
            double v = Vehicle.auxVolt(c);
            if (AkuGuard.valid(v) && v < AkuGuard.LOW_V) {
                return String.format(Locale.US, "12V=%.1fV", v);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Test edilebilir karar: voltaj 12V icin dusuk sayilir mi? */
    static boolean isAkuLow(double v) {
        return AkuGuard.valid(v) && v < AkuGuard.LOW_V;
    }

    private static String releaseAll(Context c, SharedPreferences pr) {
        Report r = new Report();
        doApRelease(c, pr, r);
        Set<String> held = split(pr.getString(PREF_HELD, ""));
        String hal = halRelease(c, held);
        if (!"birakildi".equals(hal)) r.add("hal", hal);
        halOk = false;
        pr.edit().putString(PREF_AP, AP_NO).putString(PREF_HAL, "kapali")
                .putString(PREF_HELD, "").apply();
        return r.text();
    }

    private static void save(Context c, SharedPreferences pr, String ap, String hal, String msg) {
        pr.edit().putString(PREF_AP, ap).putString(PREF_HAL, hal).putString(PREF_MSG, msg)
                .putLong(PREF_LAST, System.currentTimeMillis()).apply();
    }

    static void notifyNow(Context c, String msg) {
        try {
            SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
            String srv = Ntfy.fromPrefs(pr);
            String tp = pr.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            Ntfy.sendRaw(srv, tp, "UYKU ENGEL", msg);
        } catch (Throwable ignored) {
        }
    }
}
