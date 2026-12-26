package io.burkay.kesif;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * ADB YARDIMCISI (Yoldas yardimcisinin esdegeri).
 * Araçta "Wireless adb debug" acik ve bir kez "Her zaman izin ver" verildikten
 * sonra sunlari yapar:
 *  - Erisilebilirlik (koruma) servisini menuye girmeden acar
 *  - APK'yi sessizce kurar (pm install -r)
 *  - Uygulama olduruyse yeniden baslatir (ayri surecte, AdbHelperService)
 */
public final class AdbHelper {

    static final String PKG = "io.burkay.kesif";
    private static final int T = 6000;

    /** Son calisan ADB adresi ("host:port") — hizli yol icin kaydedilir. */
    static final String PREF_ENDPOINT = "adb_endpoint";
    /**
     * true iken arka plandaki ADB izleyicisi (AdbHelperService) baglanti denemez.
     * Aracta "ADB'ye izin ver / bu cihaza guven" penceresi her baglanti
     * denemesinde acildigi icin, onay beklenmeye baslandiginda otomatik denemeler
     * duraklatilir; kullanici menuden "Baglan + kur (ADB)" deyince temizlenir.
     */
    static final String PREF_HOLD = "adb_hold";
    /** Onay penceresi beklenmeye baslandigi an (hold suresi icin). */
    static final String PREF_HOLD_MS = "adb_hold_ms";
    /**
     * Onay beklenirken arka plan denemeleri bu sure boyunca duraklatilir; sure
     * dolunca bir kez yeniden denenir (kullanici araç ekraninda onaylamis olabilir).
     * Boylece hold sonsuza kadar kalip ADB yolunu kilitlemez.
     */
    static final long HOLD_RETRY_MS = 10 * 60 * 1000L;

    static boolean onHold(Context c) {
        android.content.SharedPreferences p = prefs(c);
        if (p == null || !p.getBoolean(PREF_HOLD, false)) return false;
        long ms = p.getLong(PREF_HOLD_MS, 0L);
        if (ms > 0L && System.currentTimeMillis() - ms >= HOLD_RETRY_MS) return false;
        return true;
    }

    /** Kalan hold suresi (ms); hold yoksa 0. */
    static long holdRemainingMs(Context c) {
        android.content.SharedPreferences p = prefs(c);
        if (p == null || !p.getBoolean(PREF_HOLD, false)) return 0L;
        long ms = p.getLong(PREF_HOLD_MS, 0L);
        if (ms <= 0L) return HOLD_RETRY_MS;
        long left = HOLD_RETRY_MS - (System.currentTimeMillis() - ms);
        return Math.max(0L, left);
    }

    static void setHold(Context c, boolean hold) {
        android.content.SharedPreferences p = prefs(c);
        if (p == null) return;
        if (hold) p.edit().putBoolean(PREF_HOLD, true).putLong(PREF_HOLD_MS, System.currentTimeMillis()).apply();
        else p.edit().putBoolean(PREF_HOLD, false).remove(PREF_HOLD_MS).apply();
    }

    /** Onay beklenirken bekleme nedenini kisa metinle dondurur. */
    static String holdLabel(Context c) {
        long left = holdRemainingMs(c);
        if (!onHold(c)) return "";
        return "onay bekleniyor (" + Math.max(1, left / 60000L) + "dk)";
    }

    private static AdbClient client;
    private static volatile String lastAdbStatus = "baglanti yok";
    private static boolean pendingApproval;
    private static String bestStatus;

    private AdbHelper() {
    }

    private static android.content.SharedPreferences prefs(Context c) {
        if (c == null) return null;
        return c.getApplicationContext()
                .getSharedPreferences("ayar", android.content.Context.MODE_PRIVATE);
    }

    public static String accessibilityComponent() {
        return PKG + "/" + KeepAccessibility.class.getName();
    }

    /** Kayitli son calisan ADB adresi ("host:port"); yoksa bos. */
    public static String endpoint(Context c) {
        android.content.SharedPreferences p = prefs(c);
        String e = p == null ? null : p.getString(PREF_ENDPOINT, "");
        return e == null ? "" : e;
    }

    /**
     * Baglanti kurar. Strateji (hizli -> yavas):
     *  1. Son calisan adres (kayitli) - genelde 1 sn icinde biter.
     *  2. Bilinen adresler x 5555.
     *  3. Bilinen adresler x diger bilinen ADB portlari.
     *  4. LISTEN eden az sayida ek port.
     * "Onay bekleniyor" durumunda diger adreslere gecilmez: aractaki onay
     * penceresi acik kalir, baska adresi taramak onu oldurur.
     */
    public static synchronized AdbClient conn(Context c) {
        if (client != null) {
            if (client.connected() && client.ping()) return client;
            client.close();
            client = null;
        }
        AdbKey key = AdbKey.get(c);
        if (key == null) {
            lastAdbStatus = "RSA anahtari uretilemedi";
            return null;
        }
        pendingApproval = false;
        bestStatus = null;
        lastAdbStatus = "baglanti yok";

        // 1) Son calisan adres.
        android.content.SharedPreferences p = prefs(c);
        String cached = p == null ? null : p.getString(PREF_ENDPOINT, null);
        if (cached != null) {
            int ci = cached.lastIndexOf(':');
            if (ci > 0) {
                AdbClient cl = tryConnect(c, key, cached.substring(0, ci),
                        cached.substring(ci + 1), 2500);
                if (cl != null) return cl;
                if (pendingApproval) return finishFailed();
            }
        }

        java.util.List<String> hs = hosts(c);

        // 2) Bilinen adresler x 5555 (bilinen tek gercek ADB portlari).
        for (String host : hs) {
            AdbClient cl = tryConnect(c, key, host, "5555", 1500);
            if (cl != null) return cl;
            if (pendingApproval) return finishFailed();
        }

        // 3) Bilinen adresler x diger bilinen portlar.
        for (int port : new int[]{5556, 5557, 5558, 5037}) {
            for (String host : hs) {
                AdbClient cl = tryConnect(c, key, host, String.valueOf(port), 1200);
                if (cl != null) return cl;
                if (pendingApproval) return finishFailed();
            }
        }

        // 4) Son care: gercekten LISTEN eden az sayida ek port.
        for (int port : listeningPorts()) {
            if (port == 5555 || (port >= 5556 && port <= 5558) || port == 5037) continue;
            for (String host : hs) {
                AdbClient cl = tryConnect(c, key, host, String.valueOf(port), 800);
                if (cl != null) return cl;
                if (pendingApproval) return finishFailed();
            }
        }
        return finishFailed();
    }

    private static AdbClient finishFailed() {
        if (bestStatus != null) lastAdbStatus = bestStatus;
        return null;
    }

    /** Tek adres dener; basarirsa istemciyi ve adresi kaydeder. */
    private static AdbClient tryConnect(Context c, AdbKey key,
                                        String host, String portStr, int timeoutMs) {
        int port;
        try {
            port = Integer.parseInt(portStr.trim());
        } catch (Throwable t) {
            return null;
        }
        AdbClient cl = new AdbClient();
        if (cl.connect(key, host, port, timeoutMs)) {
            client = cl;
            lastAdbStatus = "bagli " + host + ":" + port;
            // Onay bir kez verildiyse bekleyen hold bayatlamistir; temizle.
            setHold(c, false);
            try {
                android.content.SharedPreferences p = prefs(c);
                if (p != null) p.edit().putString(PREF_ENDPOINT, host + ":" + port).apply();
            } catch (Throwable ignored) {
            }
            return cl;
        }
        String s = cl.status();
        cl.close();
        if (s != null && (s.contains("onay") || s.contains("izin"))) {
            pendingApproval = true;
            bestStatus = s + " (" + host + ":" + port + ")";
            if (!onHold(c)) {
                Trace.log(c, "adb", "onay bekleniyor; arka plan ADB denemeleri duraklatildi "
                        + "(menuden 'Baglan + kur (ADB)' ile yeniden denenir)");
            }
            setHold(c, true);
        } else if (s != null && (preferStatus(s) || bestStatus == null)) {
            bestStatus = s;
        }
        return null;
    }

    /** Denenecek adresler (aracin Wi-Fi IP'si, yerel IP'ler, loopback). */
    static java.util.List<String> hosts(Context c) {
        java.util.List<String> hosts = new java.util.ArrayList<>();
        // 1) Aracin gercek Wi-Fi IP'si (adbd burada dinler; 192.168.10.10)
        String wifi = c == null ? null : wifiIp(c);
        if (wifi != null) hosts.add(wifi);
        // 2) Loopback (bazi surumlerde burada da dinler)
        if (!hosts.contains("127.0.0.1")) hosts.add("127.0.0.1");
        // 3) Bilinen arac IP'si (wlan0'a atanmamis olsa da dene)
        if (!hosts.contains("192.168.10.10")) hosts.add("192.168.10.10");
        // 4) Tum yerel IPv4'ler
        for (String ip : localIps()) if (!hosts.contains(ip)) hosts.add(ip);
        return hosts;
    }

    /** Denenecek portlar (tarama/tani icin): bilinenler once, sonra LISTEN edenler. */
    static java.util.List<Integer> ports() {
        java.util.LinkedHashSet<Integer> ports = new java.util.LinkedHashSet<>();
        ports.add(5555);
        ports.add(5037);
        ports.add(5556);
        ports.add(5557);
        ports.add(5558);
        ports.addAll(listeningPorts());
        return new java.util.ArrayList<>(ports);
    }

    /**
     * Her adres/port icin ne oldugunu tek tek yazar: TCP acik mi, el sikisma oldu mu,
     * onay mi bekleniyor. "Baglanmiyor" durumunda nedeni dogrudan bu tablo verir.
     * Tarama sinirlidir: once son calisan adres, sonra bilinen kombinasyonlar.
     */
    public static String probeTable(Context c) {
        setHold(c, false);
        StringBuilder sb = new StringBuilder();
        AdbKey key = AdbKey.get(c);
        if (key == null) return "RSA anahtari uretilemedi";
        sb.append("wifi=").append(wifiIp(c)).append("  sdk=")
                .append(android.os.Build.VERSION.SDK_INT).append('\n');
        sb.append("adbd 5555: ")
                .append(DeviceInfo.adbPortOpen() ? "DINLIYOR" : "kapali").append('\n');
        android.content.SharedPreferences p = prefs(c);
        if (p != null) {
            String ep = p.getString(PREF_ENDPOINT, null);
            if (ep != null) sb.append("son adres: ").append(ep).append('\n');
        }
        sb.append('\n');

        // Sinirli kombinasyon listesi: cached + hosts x bilinen portlar.
        java.util.LinkedHashSet<String> combos = new java.util.LinkedHashSet<>();
        if (p != null) {
            String ep = p.getString(PREF_ENDPOINT, null);
            if (ep != null) combos.add(ep);
        }
        java.util.List<Integer> ps = new java.util.ArrayList<>();
        ps.add(5555);
        ps.add(5556);
        ps.add(5557);
        ps.add(5558);
        ps.add(5037);
        for (String host : hosts(c)) {
            for (int port : ps) combos.add(host + ":" + port);
        }

        int open = 0;
        int probed = 0;
        int maxProbes = 30;
        for (String combo : combos) {
            if (probed >= maxProbes) break;
            probed++;
            int ci = combo.lastIndexOf(':');
            String host = combo.substring(0, ci);
            int port = Integer.parseInt(combo.substring(ci + 1));
            String tcp;
            boolean tcpOk = false;
            long t0 = System.currentTimeMillis();
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(host, port), 400);
                tcpOk = true;
                tcp = "TCP acik";
            } catch (Throwable e) {
                tcp = "TCP yok (" + e.getClass().getSimpleName() + ")";
            }
            long dt = System.currentTimeMillis() - t0;
            String hans = "-";
            if (tcpOk) {
                open++;
                AdbClient cl = new AdbClient();
                boolean ok = cl.connect(key, host, port, 4000);
                hans = ok ? "BAGLANDI" : cl.status();
                cl.close();
            }
            sb.append(host).append(':').append(port).append("  ")
                    .append(tcp).append(" (").append(dt).append("ms)  ")
                    .append(hans).append('\n');
        }
        if (open == 0) {
            sb.append("\nHicbir port acik degil. TestTools'ta 'Wireless adb debug switch' ")
                    .append("acik degil ya da adbd durmus olabilir.");
        }
        return sb.toString();
    }

    /** "onay bekleniyor" gibi kullaniciya anlamli durumlari one cikar. */
    private static boolean preferStatus(String s) {
        return s != null && (s.contains("onay") || s.contains("izin"));
    }

    public static String lastStatus() {
        return lastAdbStatus;
    }

    /** Wi-Fi IP'si (WifiManager). */
    private static String wifiIp(Context c) {
        try {
            android.net.wifi.WifiManager wm =
                    (android.net.wifi.WifiManager) c.getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return null;
            int ip = wm.getConnectionInfo().getIpAddress();
            if (ip == 0) return null;
            return (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "."
                    + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Cihazin tum yerel IPv4 adresleri (wlan0 vb.). */
    private static java.util.List<String> localIps() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            java.util.Enumeration<java.net.NetworkInterface> en =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    java.net.InetAddress a = as.nextElement();
                    if (a instanceof java.net.Inet4Address) {
                        String ip = a.getHostAddress();
                        if (ip != null && !out.contains(ip)) out.add(ip);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** Test icin: hangi IP'ler ve portlar var. */
    public static String probeInfo() {
        return probeInfo(null);
    }

    public static String probeInfo(Context c) {
        StringBuilder sb = new StringBuilder();
        String wifi = c == null ? null : wifiIp(c);
        if (wifi != null) sb.append("wifi=").append(wifi).append(' ');
        sb.append("IP'ler: ");
        java.util.List<String> ips = localIps();
        if (ips.isEmpty()) sb.append("(yok) ");
        for (String h : ips) sb.append(h).append(' ');
        sb.append("| portlar: ");
        java.util.List<Integer> ps = listeningPorts();
        // Android 10'da /proc/net/tcp uygulamalara kapali olabilir; bu adbd'nin
        // kapali oldugu anlamina gelmez. Asil olcut asagidaki 5555 TCP denemesidir.
        if (ps.isEmpty()) sb.append("(okunamadi; Android 10'da normal) ");
        for (int p : ps) sb.append(p).append(' ');
        return sb.toString().trim();
    }

    /**
     * /proc/net/tcp{,6}'den LISTEN eden portlari okur.
     * Adres filtresi YOK: adbd 0.0.0.0, 127.0.0.1 veya dogrudan wlan IP'sinde
     * dinleyebilir; hangisi olursa olsun portu denemek gerekir.
     */
    private static java.util.List<Integer> listeningPorts() {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (String path : new String[]{"/proc/net/tcp", "/proc/net/tcp6"}) {
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.FileReader(path));
                String line;
                boolean header = true;
                while ((line = r.readLine()) != null) {
                    if (header) {
                        header = false;
                        continue;
                    }
                    String[] f = line.trim().split("\\s+");
                    if (f.length < 4) continue;
                    // f[1] = local hex addr:port, f[3] = state (0A = LISTEN)
                    if (!"0A".equalsIgnoreCase(f[3])) continue;
                    String[] ap = f[1].split(":");
                    if (ap.length != 2) continue;
                    try {
                        int port = Integer.parseInt(ap[1], 16);
                        if (port > 1024 && port != 5037 && !out.contains(port)) out.add(port);
                    } catch (Throwable ignored) {
                    }
                }
                r.close();
            } catch (Throwable ignored) {
                // Android 10+ bazi surumlerde /proc/net/tcp kapali olabilir.
            }
        }
        return out;
    }

    public static synchronized String status(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return "ADB: baglanti yok (" + lastAdbStatus + ")";
        String who = cl.shellLine("echo ok", T);
        return "ADB: bagli " + cl.host() + ":" + cl.port() + (who != null ? "" : " (yanit yok)");
    }

    /**
     * Acik bir ADB baglantisi uzerinden kalici ayarlari tazeler:
     * erisilebilirlik servisi + pil optimizasyonu muafiyeti (deviceidle whitelist).
     * Yoldas yardimcisinin "erisilebilirlik + pil muafiyeti" bakiminin esdegeri.
     */
    public static boolean enforceKeepAlive(AdbClient cl) {
        if (cl == null) return false;
        try {
            String comp = accessibilityComponent();
            String cur = cl.shellLine("settings get secure enabled_accessibility_services", T);
            if (cur == null || "null".equals(cur.trim())) cur = "";
            cur = cur.trim();
            if (!cur.contains(comp)) {
                String neu = cur.isEmpty() ? comp : (cur.endsWith(":") ? cur + comp : cur + ":" + comp);
                cl.shell("settings put secure enabled_accessibility_services '" + neu + "'", T);
            }
            cl.shell("settings put secure accessibility_enabled 1", T);
            cl.shell("dumpsys deviceidle whitelist +" + PKG, T);
            // Uygulamanin arka planda calismasina izin ver. Arac kendi LTE
            // internetini kullaniyor; Wi-Fi ayarlarina dokunulmaz.
            cl.shell("cmd appops set " + PKG + " RUN_IN_BACKGROUND allow", T);
            cl.shell("cmd appops set " + PKG + " RUN_ANY_IN_BACKGROUND allow", T);
            // Arac kapaninca head unit uykuya geciyor (ekran kapanmadan proses
            // olduruluyor, alarm calismiyor). Sarjdayken ekrani/CPU'yu acik tut:
            // Yoldas yardimcisinin "CPU ve Wi-Fi destegi"nin ADB karsiligi.
            // Kullanici ADB baglantisini kesince/geri alinca ayar tekrar yazilir.
            cl.shell("settings put global stay_on_while_plugged_in 7", T);
            cl.shell("svc power stayon true", T);
            String list = cl.shellLine("settings get secure enabled_accessibility_services", T);
            return list != null && list.contains(KeepAccessibility.class.getName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Erisilebilirligi ADB ile acar. Basariliysa true. */
    public static boolean enableAccessibility(Context c) {
        return enforceKeepAlive(conn(c));
    }

    /** Paket kurulu mu / surum kodu. */
    public static int installedVersion(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return -1;
        String out = cl.shellLine("dumpsys package " + PKG + " | grep -m1 versionCode", T);
        if (out == null) return -1;
        int i = out.indexOf("versionCode=");
        if (i < 0) return -1;
        try {
            String s = out.substring(i + 12).trim();
            int sp = s.indexOf(' ');
            if (sp > 0) s = s.substring(0, sp);
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * APK'yi sessizce kurar.
     *
     * Once /data/local/tmp'ye ikili-guvenli "exec:" ile aktarilir (adb install
     * gibi). Bu yol erisim izni gerektirmez ve FUSE kisitlarindan etkilenmez.
     * Aktarim olmazsa uygulamanin dis klasorune (sdcard) dusulur.
     */
    public static String installApk(Context c, File apk) {
        if (apk == null || !apk.exists()) return "APK yok";
        AdbClient cl = conn(c);
        if (cl == null) return "ADB baglanti yok";

        String remote = "/data/local/tmp/nobetci_update.apk";
        cl.shell("rm -f " + remote, T);
        boolean pushed = cl.push(apk, remote, 180000);

        if (!pushed) {
            // Yedek yol: uygulama dis klasoru (WRITE_EXTERNAL_STORAGE gerekmez).
            try {
                File dir = c.getExternalFilesDir(null);
                if (dir != null) {
                    File dst = new File(dir, "nobetci_update.apk");
                    copy(apk, dst);
                    cl.shell("chmod 644 '" + dst.getAbsolutePath() + "'", T);
                    remote = dst.getAbsolutePath();
                    pushed = true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (!pushed) return "APK aktarilamadi (push basarisiz)";

        String out = cl.shell("pm install -r -t '" + remote + "'", 240000);
        cl.shell("rm -f '" + remote + "'", T);
        String res = out == null ? "yanit yok" : out.trim();
        if (res.contains("Success")) {
            return "Kurulum basarili (sessiz)";
        }
        if (res.isEmpty()) res = "bos yanit";
        return "Kurulum: " + (res.length() > 200 ? res.substring(0, 200) : res);
    }

    /** Ana surec (io.burkay.kesif), yardimci surec (:adb) HARIC calisiyor mu? */
    public static boolean mainRunning(AdbClient cl) {
        if (cl == null) return false;
        String p = cl.shellLine("ps -A -o NAME | grep -x " + PKG, T);
        return p != null && !p.trim().isEmpty();
    }

    public static boolean running(Context c) {
        return mainRunning(conn(c));
    }

    /**
     * Ekran/arac uykudaysa ADB shell uzerinden uyandirmayi dener (Yoldas'in
     * "arac internetsiz kalinca uyandirma" davranisinin karsiligi). Ekran
     * zaten aciksa dokunmaz; sonucu true/false dondurur.
     */
    public static boolean wakeVehicle(AdbClient cl) {
        if (cl == null) return false;
        try {
            String w = cl.shellLine("dumpsys power | grep -m1 'mWakefulness='", T);
            if (w != null && w.contains("Awake")) return false;
            cl.shell("input keyevent KEYCODE_WAKEUP", T);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Uygulamayi baslatir; gerekirse once ekrani uyandirir. */
    public static boolean startApp(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return false;
        wakeVehicle(cl);
        cl.shell("am start -n " + PKG + "/.MainActivity", T);
        return true;
    }

    /**
     * Ayri surecte calisan izleyiciyi baslatir. Boylece ana surec oldurulse bile
     * (Yoldas yardimcisi gibi) uygulamayi yeniden baslatabilir.
     */
    public static void startWatcher(Context c) {
        try {
            c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .edit().putBoolean("adb_helper", true).apply();
        } catch (Throwable ignored) {
        }
        AdbHelperService.start(c);
        // Erisilebilirlik ve pil muafiyeti (bir kez)
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                enableAccessibility(app);
                AdbClient cl = conn(app);
                if (cl != null) cl.shell("dumpsys deviceidle whitelist +" + PKG, T);
            } catch (Throwable ignored) {
            }
        }, "adb-setup").start();
    }

    /** Tek tusla tum kurulum: ADB + erisilebilirlik + izleyici. */
    public static String setup(Context c) {
        setHold(c, false);
        AdbClient cl = conn(c);
        if (cl == null) {
            Trace.log(c, "adb", "kurulum basarisiz: " + lastAdbStatus);
            StringBuilder sb = new StringBuilder("ADB YOK: ");
            sb.append(lastAdbStatus).append('\n');
            if (!DeviceInfo.adbPortOpen()) {
                sb.append("adbd 5555 KAPALI: arac ekraninda TestTools > ")
                        .append("'Wireless adb debug switch' acilmali ")
                        .append("(reboot'tan sonra kapanabilir).\n")
                        .append("TestTools sifresi IMEI son 6 hane DEGILDIR: ")
                        .append("telefondan electro.app.br/usb > SIFRE URETICI'ye ")
                        .append("IMEI son 6 hane girip cikan sifreyi araca yaz ")
                        .append("(USB kurulum sifresi ayri: BYD6125F).\n");
            }
            sb.append(probeInfo(c));
            return sb.toString();
        }
        boolean acc = enableAccessibility(c);
        cl.shell("dumpsys deviceidle whitelist +" + PKG, T);
        startWatcher(c);
        try {
            KeepAwake.autoEnable(c);
        } catch (Throwable ignored) {
        }
        String ver = cl.shellLine("getprop ro.build.version.sdk", T);
        String stay = cl.shellLine("settings get global stay_on_while_plugged_in", T);
        Trace.log(c, "adb", "bagli " + cl.host() + ":" + cl.port()
                + " erisilebilirlik=" + (acc ? "ACIK" : "kapali")
                + " stay_on=" + (stay == null ? "?" : stay.trim()));
        return "ADB BAGLI " + cl.host() + ":" + cl.port()
                + " sdk=" + (ver == null ? "?" : ver)
                + " erisilebilirlik=" + (acc ? "ACIK" : "kapali")
                + " stay_on=" + (stay == null ? "?" : stay.trim())
                + " izleyici=ACIK";
    }

    /** Cihazda dogrulama icin ayrintili tani ciktisi. */
    public static String diag(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("probe: ").append(probeInfo(c)).append('\n');
        AdbClient cl = conn(c);
        if (cl == null) {
            sb.append("baglanti: YOK -> ").append(lastAdbStatus);
            return sb.toString();
        }
        sb.append("baglanti: ").append(cl.host()).append(':').append(cl.port()).append('\n');
        sb.append("id: ").append(cl.shellLine("id", T)).append('\n');
        sb.append("sdk: ").append(cl.shellLine("getprop ro.build.version.sdk", T)).append('\n');
        sb.append("marka: ").append(cl.shellLine("getprop ro.product.brand", T))
                .append(' ').append(cl.shellLine("getprop ro.product.model", T)).append('\n');
        sb.append("erisilebilirlik: ").append(
                cl.shellLine("settings get secure enabled_accessibility_services", T)).append('\n');
        sb.append("ana surec: ").append(mainRunning(cl) ? "CALISIYOR" : "YOK").append('\n');
        sb.append("surum: ").append(installedVersion(c)).append('\n');
        sb.append("--- ADB TANI (salt okunur) ---\n");
        sb.append(AdbDiagnostics.collect(cmd -> cl.shellLine(cmd, T)).toText());
        return sb.toString();
    }

    /**
     * Uyku tanisi: arac kilitlendikten sonra neden sustugunu ayirt etmek icin
     * tek tusla salt-okunur ADB komutlarini calistirir (Suspend / Reboot /
     * Olduruldu). Onceki boot_id prefs'te saklanir; degismisse reboot raporlanir.
     */
    /** Uyku tanisi raporunun yazildigi ve telefona ek olarak gonderilen dosya. */
    public static File sleepDiagFile(Context c) {
        return new File(AndroidHal.reportDir(c), "uyku_tanisi.txt");
    }

    public static String sleepDiag(Context c) {
        AdbClient cl = conn(c);
        String rep;
        if (cl == null) {
            StringBuilder nb = new StringBuilder(SleepDiag.collect(null, null));
            nb.append("\nson baglanti durumu: ").append(lastAdbStatus);
            if (!DeviceInfo.adbPortOpen()) {
                nb.append("\nNOT: adbd 5555 KAPALI (dinlemiyor). Arac ekraninda TestTools > ")
                        .append("'Wireless adb debug switch' acilmali (reboot'tan sonra kapanabilir). ")
                        .append("TestTools sifresi (IMEI son 6 hane DEGIL, electro.app.br/usb > "
                                + "SIFRE URETICI): ")
                        .append(DeviceInfo.testToolsPasswordHint(c));
            }
            nb.append("\n--- UYGULAMA UYKU GUNLUGU ---\n").append(SleepWatch.summary(c))
                    .append("\nbaglanti: yok");
            rep = nb.toString();
        } else {
            final String[] boot = {null};
            SleepDiag.Shell sh = cmd -> {
                String r = cl.shell(cmd, 8000);
                if (cmd.startsWith("cat /proc/sys/kernel/random/boot_id") && r != null && !r.trim().isEmpty()) {
                    boot[0] = r.trim();
                }
                return r;
            };
            String prev = null;
            try {
                prev = c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getString("sleepdiag_boot_id", null);
            } catch (Throwable ignored) {
            }
            rep = SleepDiag.collect(sh, prev);
            try {
                if (boot[0] != null && !boot[0].isEmpty()) {
                    c.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
                            .putString("sleepdiag_boot_id", boot[0]).apply();
                }
            } catch (Throwable ignored) {
            }
            rep = rep + "\n--- UYGULAMA UYKU GUNLUGU ---\n" + SleepWatch.summary(c)
                    + "\nbaglanti: " + cl.host() + ":" + cl.port();
        }
        // Raporu dosyaya yaz ve telefona otomatik gonder (ozet + tam ek):
        // kullanici ekran goruntusu cekmek zorunda kalmaz.
        return rep + "\n" + saveAndSendSleep(c, rep);
    }

    /** Uyku tanisi raporunu diag/uyku_tanisi.txt'ye yazar; ntfy'ye ozet + ek olarak yollar. */
    private static String saveAndSendSleep(Context c, String full) {
        try {
            File f = sleepDiagFile(c);
            File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(full.getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable t) {
            return "telefona gonderim: rapor dosyasi yazilamadi (" + t.getClass().getSimpleName() + ")";
        }
        try {
            android.content.SharedPreferences p = prefs(c);
            String tp = p == null ? null : p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (tp == null || tp.trim().isEmpty()) return "telefona gonderim: ntfy konu adi bos (Ayarlar)";
            String srv = Ntfy.fromPrefs(p);
            String body = full.length() > 3500
                    ? full.substring(0, 3500) + "\n...(kisaltildi; tamami ekte)"
                    : full;
            String r1 = Ntfy.sendRaw(srv, tp, "UYKU TANISI", body);
            String r2 = new Ntfy(srv, tp).sendFile(sleepDiagFile(c), "UYKU RAPORU",
                    "Nobetci uyku tanisi tam rapor (salt okunur)", 3, "text/plain");
            Trace.log(c, "uyku", "tani telefona: ozet=" + r1 + " ek=" + r2);
            boolean ok = r1 != null && r1.startsWith("ok") && r2 != null && r2.startsWith("ok");
            return "telefona gonderim: " + (ok ? "gonderildi" : "hata")
                    + " (ozet: " + r1 + ", ek: " + r2 + ")";
        } catch (Throwable t) {
            return "telefona gonderim: hata " + t.getClass().getSimpleName();
        }
    }

    /**
     * Plan4 Asama 1: ADB shell uzerinden yalnizca salt-okunur tani komutlari
     * calistirir (firmware, BYD servisleri/paketleri, uygulamanin BYDAUTO
     * izinleri). ADB yoksa 'ADB YOK' veya 'ADB TANI: shell=YOK' doner.
     */
    public static String shellDiag(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) {
            return AdbDiagnostics.collect(null).toText() + "\nson baglanti durumu: " + lastAdbStatus;
        }
        AdbDiagnostics.Report r = AdbDiagnostics.collect(cmd -> cl.shellLine(cmd, T));
        return r.toText() + "\nbaglanti: " + cl.host() + ":" + cl.port();
    }

    private static void copy(File src, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        byte[] b = new byte[32768];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        out.close();
        in.close();
    }
}
