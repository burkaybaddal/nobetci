package io.burkay.kesif;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * KORUMA SERVISI (Yoldas yontemi) + Oto TestTools doldurma.
 *
 * Android, erisilebilirlik servislerini kullanici kapatmadikca OLDURMEZ ve
 * surec canli tutulur. Ayrica erisilebilirlik acikken (ADB ile bir kez acilir):
 *  - BYD dogrulama ekranindaki sifre alanini uygulamanin kendisinin aldigi guncel
 *    TestTools sifresiyle doldurur ve gri (Cin karakterli) dugmeye basar;
 *  - TestTools'ta "Wireless adb debug switch" + "Debug mode when USB is connected"
 *    anahtarlarini acar;
 *  - ADB'nin "USB hata ayiklamasina izin verilsin mi?" penceresinde "Bu ayardan
 *    her zaman izin ver" kutusunu isaretleyip "Izin Ver"e basar;
 *  - ardindan ADB kurulumunu (erisilebilirlik + stay_on + izleyici) tetikler.
 * Erisilebilirlik kapaliyken bu otomasyon calismaz; kullanici yalnizca panoya
 * kopyalanan kodu yapistirir.
 */
public class KeepAccessibility extends AccessibilityService {

    private static final String TAG = "KeepAccess";
    private long lastScan;
    private long lastBoxClick;
    private long lastAllowClick;
    private long lastSetText;
    private long lastGreyClick;
    private String lastWritten;
    private long lastSwitchClick;
    private long lastSetup;
    private String code;
    private long codeAt;
    private boolean fetching;
    private long fetchTried;

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        Log.d(TAG, "baglandi");
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                        | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
                info.notificationTimeout = 150;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) {
        }
        try {
            ServiceWatchdog.restart(this, "erisim");
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        long now = System.currentTimeMillis();
        if (now - lastScan < 600) return;
        lastScan = now;
        try {
            scan(now);
        } catch (Throwable t) {
            Log.d(TAG, "scan: " + t.getClass().getSimpleName());
        }
    }

    @Override
    public void onInterrupt() {
    }

    private static final class Node {
        AccessibilityNodeInfo n;
        String pkg;
        String cls;
        String txt;
        String desc;
        boolean clickable;
        boolean checkable;
        boolean checked;
        boolean editable;
    }

    private List<Node> collect(boolean[] bydDev) {
        List<Node> out = new ArrayList<>();
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            AccessibilityNodeInfo a = getRootInActiveWindow();
            if (a != null) roots.add(a);
        } catch (Throwable ignored) {
        }
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                for (AccessibilityWindowInfo w : ws) {
                    if (w == null) continue;
                    try {
                        AccessibilityNodeInfo r = w.getRoot();
                        if (r != null) roots.add(r);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (AccessibilityNodeInfo r : roots) walk(r, out, 0, bydDev);
        return out;
    }

    private void walk(AccessibilityNodeInfo n, List<Node> out, int depth, boolean[] bydDev) {
        if (n == null || depth > 40 || out.size() > 400) return;
        try {
            Node x = new Node();
            x.n = n;
            CharSequence p = n.getPackageName();
            x.pkg = p == null ? "" : p.toString();
            CharSequence c = n.getClassName();
            x.cls = c == null ? "" : c.toString();
            CharSequence t = n.getText();
            x.txt = t == null ? "" : t.toString();
            CharSequence d = n.getContentDescription();
            x.desc = d == null ? "" : d.toString();
            x.clickable = n.isClickable();
            x.checkable = n.isCheckable();
            x.checked = n.isChecked();
            x.editable = n.isEditable();
            if (x.pkg.contains("byddevelopment")) bydDev[0] = true;
            out.add(x);
            int cnt = n.getChildCount();
            for (int i = 0; i < cnt; i++) {
                AccessibilityNodeInfo ch = null;
                try {
                    ch = n.getChild(i);
                } catch (Throwable ignored) {
                }
                if (ch != null) walk(ch, out, depth + 1, bydDev);
            }
        } catch (Throwable ignored) {
        }
    }

    private static long lastNtfyAt;

    /**
     * Oto olayini not eder: dosya logu + prefs ("oto_last", durum JSON'da) ve
     * en fazla 15 sn'de bir ntfy'ye "OTO" olayi (uzaktan teshis icin).
     */
    static void note(Context c, String msg) {
        if (c == null) return;
        try {
            Trace.log(c, "oto", msg);
        } catch (Throwable ignored) {
        }
        try {
            final Context app = c.getApplicationContext();
            android.content.SharedPreferences pr = app.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date())
                    + " " + msg;
            pr.edit().putString("oto_last", line.length() > 150 ? line.substring(0, 150) : line).apply();
            boolean send;
            synchronized (KeepAccessibility.class) {
                long now = System.currentTimeMillis();
                send = now - lastNtfyAt > 15000;
                if (send) lastNtfyAt = now;
            }
            if (send) {
                final String srv = Ntfy.fromPrefs(pr);
                final String tp = pr.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
                final String body = Diag.clean(msg);
                new Thread(() -> {
                    try {
                        Ntfy.sendRaw(srv, tp, "OTO", body);
                    } catch (Throwable ignored) {
                    }
                }, "oto-ntfy").start();
            }
        } catch (Throwable ignored) {
        }
    }

    private void scan(long now) {
        boolean[] bydDev = {false};
        List<Node> nodes = collect(bydDev);
        if (nodes.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (Node x : nodes) sb.append(x.txt).append(' ').append(x.desc).append(' ');
        String text = sb.toString().toLowerCase(new Locale("tr", "TR"));
        String self = getPackageName();
        boolean ownOnly = true;
        for (Node x : nodes) {
            if (!x.pkg.isEmpty() && !x.pkg.equals(self)) {
                ownOnly = false;
                break;
            }
        }
        if (ownOnly) return;

        // 1) ADB RSA izin penceresi
        boolean rsa = text.contains("usb hata") || text.contains("usb debug")
                || text.contains("hata ayıklamasına izin") || text.contains("hata ayiklamasina izin")
                || (text.contains("rsa") && text.contains("parmak"));
        if (rsa) {
            handleRsa(nodes, now);
            return;
        }

        // 2) TestTools ekrani (anahtarlar)
        if (text.contains("wireless adb") || text.contains("debug mode when usb")) {
            handleTestTools(nodes, now);
            return;
        }

        // 3) BYD dogrulama ekrani (IMEI + sifre alani)
        Node edit = null;
        for (Node x : nodes) {
            if (x.editable && x.cls.contains("EditText") && !x.pkg.equals(self)) {
                edit = x;
                break;
            }
        }
        boolean verify = edit != null && (bydDev[0] || text.contains("imei"));
        if (verify) handleVerify(nodes, edit, now);
    }

    private void handleRsa(List<Node> nodes, long now) {
        Node box = null;
        Node allow = null;
        for (Node x : nodes) {
            if (x.checkable) {
                if (box == null && (x.txt.toLowerCase(new Locale("tr", "TR")).contains("her zaman")
                        || x.desc.toLowerCase(new Locale("tr", "TR")).contains("her zaman"))) {
                    box = x;
                } else if (box == null) {
                    box = x;
                }
            }
            if (x.clickable) {
                String t = (x.txt + " " + x.desc).trim().toUpperCase(new Locale("tr", "TR"));
                if (t.equals("İZİN VER") || t.equals("IZIN VER") || t.equals("ALLOW")
                        || t.equals("ONAYLA") || t.equals("İZİN VER ") || t.equals("ONAYLA ")) {
                    allow = x;
                }
            }
        }
        if (box != null && !box.checked) {
            if (now - lastBoxClick > 1500) {
                lastBoxClick = now;
                boolean ok = box.n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                note(this, "RSA 'Her zaman izin ver' tiklandi: " + ok);
            }
            return;
        }
        if (allow != null && now - lastAllowClick > 2500) {
            lastAllowClick = now;
            boolean ok = allow.n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            note(this, "RSA 'Izin Ver' tiklandi: " + ok);
            scheduleSetup(1800);
        }
    }

    private void handleTestTools(List<Node> nodes, long now) {
        if (now - lastSwitchClick < 2500) return;
        boolean clicked = false;
        for (Node x : nodes) {
            if (!x.checkable) continue;
            String label = (x.txt + " " + x.desc).toLowerCase(new Locale("en", "US"));
            boolean want = label.contains("wireless adb") || label.contains("debug mode when usb");
            if (!want || x.checked) continue;
            lastSwitchClick = now;
            clicked = true;
            boolean ok = x.n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            note(this, "TestTools anahtari acildi (" + ok + "): " + label);
        }
        if (clicked) scheduleSetup(2500);
    }

    private void handleVerify(List<Node> nodes, Node edit, long now) {
        String c0 = currentCode(now);
        if (c0 == null) return;
        String cur = edit.txt == null ? "" : edit.txt;
        if (!cur.toUpperCase(new Locale("en", "US")).contains(c0.toUpperCase(new Locale("en", "US")))) {
            // Ayni kodu bir kez yaz: kullanici alani silip elle yazmak isterse
            // otomatik doldurma onun uzerine yazmasin (manuel giris serbest kalsin).
            if (c0.equals(lastWritten)) return;
            if (now - lastSetText < 1500) return;
            lastSetText = now;
            lastWritten = c0;
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, c0);
            boolean ok = edit.n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
            note(this, "TestTools kodu alana yazildi: " + ok + " kod=" + c0);
            return;
        }
        // Kod alanda: gri (Cin karakterli) dugmeye bas (yoksa ilk Button)
        if (now - lastGreyClick < 4000) return;
        Node grey = null;
        for (Node x : nodes) {
            if (x == edit || x.editable || !x.clickable) continue;
            String t = x.txt == null ? "" : x.txt.trim();
            if (t.matches(".*[\\u4e00-\\u9fff].*")) {
                grey = x;
                break;
            }
        }
        if (grey == null) {
            for (Node x : nodes) {
                if (x == edit || x.editable || !x.clickable) continue;
                if (x.cls.contains("Button")) {
                    grey = x;
                    break;
                }
            }
        }
        if (grey != null) {
            lastGreyClick = now;
            boolean ok = grey.n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            note(this, "TestTools gri dugme tiklandi: " + ok + " (" + grey.txt + ")");
            scheduleSetup(2500);
        }
    }

    /** Guncel TestTools sifresi; yoksa/3 dk gectiyse arka planda electro'dan alir. */
    private String currentCode(long now) {
        if (code != null && now - codeAt < 3 * 60 * 1000L) return code;
        if (!fetching && now - fetchTried > 1500) {
            fetching = true;
            fetchTried = now;
            final Context app = getApplicationContext();
            new Thread(() -> {
                String c0 = OtoTestTools.fetch(app);
                synchronized (KeepAccessibility.this) {
                    if (c0 != null) {
                        code = c0;
                        codeAt = System.currentTimeMillis();
                    }
                    fetching = false;
                }
                if (c0 != null) note(app, "TestTools sifresi electro'dan alindi");
            }, "oto-code").start();
        }
        return code;
    }

    /** Kisa sure sonra ADB kurulumunu dener (RSA penceresi bu servis tarafindan onaylanir). */
    private void scheduleSetup(long delayMs) {
        long now = System.currentTimeMillis();
        if (now - lastSetup < 6000) return;
        lastSetup = now;
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                Thread.sleep(delayMs);
            } catch (Throwable ignored) {
            }
            try {
                AdbHelper.setHold(app, false);
                String r = AdbHelper.setup(app);
                note(app, "ADB otomatik kurulum: "
                        + (r == null ? "?" : r.replace('\n', ' ')));
            } catch (Throwable t) {
                note(app, "ADB otomatik kurulum hata: " + t.getClass().getSimpleName());
            }
        }, "oto-setup").start();
    }
}
