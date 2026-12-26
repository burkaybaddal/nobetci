package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.PowerManager;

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
            SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            o.put("t", "st");
            o.put("up", (now - AppState.startMs) / 1000);
            o.put("sentry", AppState.sentryOn
                    || pr.getBoolean("sentry_on", false));
            o.put("rec", AppState.recording);
            o.put("recCam", AppState.recCam);
            o.put("started", Cam.avm().isOpen());
            o.put("cams", AppState.liveCams);
            // Arac kendi LTE internetini kullanir; WiFi alanlari gonderilmez.
            o.put("net", netOnline(c));
            File base = Store.chooseBase(c);
            o.put("used", Store.sizeOf(new File(base, "park")) + Store.sizeOf(new File(base, "video")) + Store.sizeOf(new File(base, "foto")) + Store.sizeOf(new File(base, "sur")));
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
            o.put("dash", SentinelService.dashcam);
            o.put("apark", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("auto_park", false));
            o.put("akuLow", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("aku_low", false));
            o.put("akuGuard", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("aku_guard", true));
            o.put("nightAdapt", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("night_adapt", true));
            o.put("hq", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("hq", true));
            boolean bydBroken = SecretBox.broken(pr, "byd_user") || SecretBox.broken(pr, "byd_pass")
                    || SecretBox.broken(pr, "byd_pin");
            o.put("byd", !bydBroken && !SecretBox.get(pr, "byd_user").isEmpty());
            o.put("bydErr", bydBroken ? "decrypt" : (SecretBox.present(pr, "byd_user") ? "" : "none"));
            o.put("akuState", pr.getString("aku_state", "UNKNOWN"));
            o.put("cmdKey", CmdAuth.provisioned(c));
            o.put("ver", Diag.appVersion(c));
            o.put("cmdLast", pr.getString("cmd_last", ""));
            o.put("recRes", AppState.lastRecResult);
            o.put("camOk", Cam.avm().isOpen());
            o.put("wdRestart", pr.getInt("wd_restarts", 0));
            o.put("alarm", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("alarm", false));
            o.put("ai", pr.getBoolean("ai_filter", true));
            // --- teshis: arac kapaninca neden susuldugunu telefonda gormek icin ---
            o.put("scr", pm != null && pm.isInteractive());
            o.put("batt", pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName()));
            o.put("adbHelper", pr.getBoolean("adb_helper", false));
            o.put("acc", Protection.isEnabled(c));
            try {
                o.put("adbHold", AdbHelper.onHold(c));
                o.put("adbHoldLeft", AdbHelper.holdRemainingMs(c) / 1000);
                o.put("adbEndp", AdbHelper.endpoint(c));
                o.put("adbLast", Diag.clean(AdbHelper.lastStatus()));
                o.put("oto", Diag.clean(pr.getString("oto_last", "")));
            } catch (Throwable ignored) {
            }
            o.put("sdk", Build.VERSION.SDK_INT);
            // --- uyku: suspend / reboot / surec yeniden baslamasi ---
            o.put("ds", SleepWatch.deepSleepMs() / 1000);
            o.put("dsCnt", pr.getInt("sleep_cnt", 0));
            o.put("dsGap", pr.getLong("sleep_last_gap_s", 0));
            long sleepWakeMs = pr.getLong("sleep_last_wake_ms", 0);
            o.put("dsWakeAgo", sleepWakeMs > 0 ? (now - sleepWakeMs) / 1000 : -1);
            o.put("bootCnt", pr.getInt("boot_cnt", 0));
            o.put("procCnt", pr.getInt("proc_restart_cnt", 0));
            o.put("procGap", pr.getLong("proc_gap_s", 0));
            o.put("stream", ControlLoop.streamAlive());
            o.put("hb", ControlLoop.heartbeatAlive());
            o.put("streamIdle", ControlLoop.streamIdleSec());
            long okMs = Math.max(ControlLoop.lastStatusOkMs(), pr.getLong("status_ok_ms", 0));
            long failMs = pr.getLong("status_fail_ms", 0);
            o.put("statAgo", okMs > 0 ? (now - okMs) / 1000 : -1);
            o.put("statFailAgo", failMs > 0 ? (now - failMs) / 1000 : -1);
            o.put("statRes", pr.getString("status_last", ""));
            o.put("streamRes", pr.getString("stream_last", ""));
            // --- uyku engelleme (AP hold + HAL keep-awake) ---
            o.put("kaOn", pr.getBoolean(KeepAwake.PREF_ON, false));
            o.put("kaAp", pr.getString(KeepAwake.PREF_AP, "yok"));
            o.put("kaHal", pr.getString(KeepAwake.PREF_HAL, "yok"));
            long kaMs = pr.getLong(KeepAwake.PREF_LAST, 0);
            o.put("kaAgo", kaMs > 0 ? (now - kaMs) / 1000 : -1);
            o.put("kaCnt", pr.getInt(KeepAwake.PREF_CNT, 0));
            String hd = pr.getString(KeepAwake.PREF_HAL, "");
            o.put("kaRes", hd.length() > 160 ? hd.substring(0, 160) : hd);
            long halTs = pr.getLong("hal_ts", 0);
            o.put("halAgo", halTs > 0 ? (now - halTs) / 1000 : -1);
            o.put("halFound", pr.getInt("hal_found", 0));
            o.put("halRead", pr.getInt("hal_read", 0));
            o.put("halDenied", pr.getInt("hal_denied", 0));
            String hs = pr.getString("hal_summary", "");
            int nl = hs.indexOf('\n');
            o.put("halRes", nl >= 0 ? hs.substring(0, nl) : hs);
            o.put("ts", now / 1000);
            return o.toString();
        } catch (Throwable t) {
            return "{\"t\":\"st\"}";
        }
    }

    public static String diag(Context c) {
        StringBuilder sb = new StringBuilder();
        long now = System.currentTimeMillis();
        long up = (now - AppState.startMs) / 1000;
        SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        long okMs = Math.max(ControlLoop.lastStatusOkMs(), pr.getLong("status_ok_ms", 0));
        long failMs = pr.getLong("status_fail_ms", 0);
        sb.append("ust=").append(up / 60).append("dk ");
        sb.append("sentry=").append(AppState.sentryOn ? "ACIK" : "kapali")
                .append(" park=").append(pr.getBoolean(SentinelService.PREF_AUTO, false) ? "ACIK" : "kapali")
                .append(" avm=").append(Cam.avm().isOpen())
                .append(" koruma=").append(Protection.isEnabled(c) ? "ACIK" : "kapali")
                .append(" adb5555=").append(Protection.localAdbOpen() ? "ACIK" : "kapali")
                .append(" yer=").append(Store.describe(c)).append('\n');
        sb.append("ekran=").append(pm != null && pm.isInteractive() ? "ACIK" : "kapali")
                .append(" pilMuaf=").append(pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName()) ? "EVET" : "HAYIR")
                .append(" adbYardimci=").append(pr.getBoolean("adb_helper", false) ? "ACIK" : "kapali")
                .append(" sdk=").append(Build.VERSION.SDK_INT).append('\n');
        sb.append("uyku: ").append(SleepWatch.summary(c)).append('\n');
        sb.append("uykuengel: ").append(KeepAwake.isEnabled(c) ? "ACIK" : "kapali")
                .append(" | ").append(KeepAwake.summary(c)).append('\n');
        sb.append("akis=").append(ControlLoop.streamAlive() ? "canli" : "YOK")
                .append(" hb=").append(ControlLoop.heartbeatAlive() ? "canli" : "YOK")
                .append(" streamIdle=").append(ControlLoop.streamIdleSec()).append("sn")
                .append(" sonDurum=").append(okMs > 0 ? ((now - okMs) / 1000) + "sn once" : "hic")
                .append(" sonHata=").append(failMs > 0 ? ((now - failMs) / 1000) + "sn once" : "yok")
                .append(" sonuc=").append(pr.getString("status_last", ""))
                .append(" streamSon=").append(pr.getString("stream_last", "")).append('\n');
        sb.append("byd: ").append(Vehicle.probe(c))
                .append(" | soc=").append(Vehicle.soc(c))
                .append(" 12V=").append(Vehicle.auxVolt(c))
                .append(" km=").append(Vehicle.range(c)).append('\n');
        long halTs = pr.getLong("hal_ts", 0);
        String halSummary = pr.getString("hal_summary", "");
        if (halTs > 0 && !halSummary.isEmpty()) {
            sb.append("--- HAL kesfi (")
                    .append(halTs > 0 ? ((now - halTs) / 1000) + "sn once" : "hic")
                    .append(", izin_taklidi=YOK) ---\n")
                    .append(halSummary).append('\n');
        } else {
            sb.append("--- HAL kesfi: henuz yapilmadi ---\n");
        }
        sb.append("--- dosyalar ---\n").append(listPark(c)).append('\n');
        String ev = Diag.tail(c, 1200);
        if (!ev.isEmpty()) sb.append("--- olaylar (son) ---\n").append(ev).append('\n');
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
