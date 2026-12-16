package io.burkay.kesif;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Telefona gonderilen durum/tani icerigi (Activity'den bagimsiz). */
public final class Status {

    private Status() {
    }

    public static String json(Context c) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "st");
            o.put("up", (System.currentTimeMillis() - AppState.startMs) / 1000);
            o.put("sentry", AppState.sentryOn
                    || c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                        .getBoolean("sentry_on", false));
            o.put("rec", AppState.recording);
            o.put("recCam", AppState.recCam);
            o.put("started", Cam.avm().isOpen());
            o.put("cams", AppState.liveCams);
            o.put("wifi", wifiRssi(c));
            o.put("wifiOn", wifiConnected(c));
            o.put("net", netOnline(c));
            File base = Store.chooseBase(c);
            o.put("used", Store.sizeOf(new File(base, "park")) + Store.sizeOf(new File(base, "video")) + Store.sizeOf(new File(base, "foto")));
            o.put("loc", base.getAbsolutePath().contains("emulated") || base.getAbsolutePath().startsWith("/mnt")
                    ? "dahili" : "SD");
            o.put("locPath", base.getAbsolutePath());
            o.put("soc", Vehicle.soc(c));
            o.put("aux", Vehicle.auxVolt(c));
            o.put("range", Vehicle.range(c));
            o.put("chgmin", Vehicle.chargeRestMin(c));
            o.put("mob", -1);
            o.put("mobNet", "");
            o.put("park", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean(SentinelService.PREF_AUTO, false));
            o.put("apark", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("auto_park", false));
            o.put("akuLow", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("aku_low", false));
            o.put("akuGuard", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("aku_guard", true));
            o.put("nightAdapt", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("night_adapt", true));
            o.put("ts", System.currentTimeMillis() / 1000);
            return o.toString();
        } catch (Throwable t) {
            return "{\"t\":\"st\"}";
        }
    }

    public static String diag(Context c) {
        StringBuilder sb = new StringBuilder();
        long up = (System.currentTimeMillis() - AppState.startMs) / 1000;
        sb.append("ust=").append(up / 60).append("dk ");
        sb.append("sentry=").append(AppState.sentryOn ? "ACIK" : "kapali")
                .append(" park=").append(c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                        .getBoolean(SentinelService.PREF_AUTO, false) ? "ACIK" : "kapali")
                .append(" avm=").append(Cam.avm().isOpen())
                .append(" koruma=").append(Protection.isEnabled(c) ? "ACIK" : "kapali")
                .append(" adb5555=").append(Protection.localAdbOpen() ? "ACIK" : "kapali")
                .append(" yer=").append(Store.describe(c)).append('\n');
        sb.append("byd: ").append(Vehicle.probe(c))
                .append(" | soc=").append(Vehicle.soc(c))
                .append(" 12V=").append(Vehicle.auxVolt(c))
                .append(" km=").append(Vehicle.range(c)).append('\n');
        sb.append("--- dosyalar ---\n").append(listPark(c)).append('\n');
        sb.append("--- log (son) ---\n").append(tailParkLog(c));
        return sb.toString();
    }

    private static String listPark(Context c) {
        try {
            File dir = Store.sub(c, "park");
            File[] fs = dir.listFiles();
            if (fs == null || fs.length == 0) return "(park klasoru bos - kayit yok)";
            java.util.Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            StringBuilder sb = new StringBuilder();
            int n = 0;
            long total = 0;
            for (File f : fs) {
                total += f.length();
                if (n < 12) sb.append(f.getName()).append("  ").append(Store.human(f.length())).append('\n');
                n++;
            }
            sb.insert(0, "toplam " + n + " dosya, " + Store.human(total) + "\n");
            return sb.toString();
        } catch (Throwable t) {
            return "liste hata: " + t;
        }
    }

    private static String tailParkLog(Context c) {
        try {
            File f = new File(Store.sub(c, "park"), "log.txt");
            if (!f.exists()) return "(park log yok - Park Nobeti henuz calismadi)";
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            long len = raf.length();
            long from = Math.max(0, len - 4000);
            raf.seek(from);
            byte[] b = new byte[(int) (len - from)];
            raf.readFully(b);
            raf.close();
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return "log okunamadi: " + t;
        }
    }

    private static int wifiRssi(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return -127;
            WifiInfo wi = wm.getConnectionInfo();
            return wi == null ? -127 : wi.getRssi();
        } catch (Throwable t) {
            return -127;
        }
    }

    private static boolean wifiConnected(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return false;
            WifiInfo wi = wm.getConnectionInfo();
            return wi != null && wi.getNetworkId() != -1;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean netOnline(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable t) {
            return false;
        }
    }
}
