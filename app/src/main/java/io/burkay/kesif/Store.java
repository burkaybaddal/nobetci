package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Depolama: oncelik cikarilabilir SD kart, 16 GB kota, dolunca en eski silinir.
 * Gercek yazma testi ile birim secilir; kullanici isterse zorlayabilir.
 */
public final class Store {

    public static final long QUOTA_BYTES = 16L * 1024 * 1024 * 1024;

    private static final String PREF = "ayar";
    private static final String KEY_PREF = "storage_pref"; // -1 auto, 0 dahili, 1 SD
    private static final String KEY_PATH = "storage_path"; // mutlak ozel yol

    private Store() {
    }

    public static String customPath(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_PATH, "");
    }

    public static void setCustomPath(Context c, String path) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_PATH, path == null ? "" : path).apply();
    }

    public static int storagePref(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getInt(KEY_PREF, -1);
    }

    public static void setStoragePref(Context c, int v) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putInt(KEY_PREF, v).apply();
    }

    /** Secili kayit kokunu ( .../kayit ) dondurur. */
    public static File chooseBase(Context c) {
        // Kullanici belirli bir yol sectiyse ve yazilabiliyorsa onu kullan.
        String custom = customPath(c);
        if (custom != null && !custom.isEmpty()) {
            File cf = new File(custom);
            if (isUsable(cf)) {
                File root0 = new File(cf, "kayit");
                ensureDir(root0);
                return root0;
            }
        }
        File primary = null;
        File secondary = null;
        File[] dirs = c.getExternalFilesDirs(null);
        if (dirs != null) {
            for (int i = 0; i < dirs.length; i++) {
                File d = dirs[i];
                if (d == null) continue;
                if (i == 0) primary = d;
                else if (secondary == null) secondary = d;
            }
        }
        // getExternalFilesDirs ikinci birimi vermediyse gercek SD koku tara
        if (secondary == null) secondary = scanRemovable(c);

        int pref = storagePref(c);
        File chosen;
        if (pref == 0) chosen = primary;
        else if (pref == 1) chosen = secondary;
        else chosen = secondary; // auto: once cikarilabilir

        if (!isUsable(chosen)) {
            if (isUsable(secondary)) chosen = secondary;
            else if (isUsable(primary)) chosen = primary;
            else chosen = c.getFilesDir();
        }
        if (chosen == null) chosen = c.getFilesDir();

        File root = new File(chosen, "kayit");
        ensureDir(root);
        return root;
    }

    /** Klasorde gercekten yazilabiliyor mu? (canWrite guvenilmez, dosya acip test eder) */
    public static boolean isUsable(File base) {
        if (base == null) return false;
        try {
            if (!base.exists() && !base.mkdirs() && !base.exists()) return false;
            File probe = new File(base, ".w_" + System.currentTimeMillis());
            FileOutputStream fos = new FileOutputStream(probe);
            fos.write(1);
            fos.close();
            probe.delete();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** /storage ve /mnt altindaki cikarilabilir birimlerde yazilabilir klasor arar. */
    public static File scanRemovable(Context c) {
        String pkg = c.getPackageName();
        List<File> vols = new ArrayList<>();
        for (String r : new String[]{"/storage", "/mnt", "/mnt/media_rw"}) {
            File root = new File(r);
            File[] kids = root.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k != null && k.isDirectory()) vols.add(k);
            }
        }
        for (String s : new String[]{"/storage/sdcard1", "/storage/sdcard2", "/mnt/sdcard",
                "/mnt/extsd", "/mnt/external_sd", "/mnt/extSdCard", "/mnt/usb",
                "/storage/usb0", "/storage/usb1", "/storage/usbotg"}) {
            File f = new File(s);
            if (f.isDirectory()) vols.add(f);
        }

        for (File vol : vols) {
            if (vol == null) continue;
            String name = vol.getName();
            if (name.equals("emulated") || name.equals("self") || name.equals("sdcard0")
                    || name.equals("enc_emulated") || name.equals("runtime")) continue;
            String ap = vol.getAbsolutePath();
            if (!looksRemovable(name) && !ap.startsWith("/mnt/")) continue;

            File files = new File(new File(new File(vol, "Android"), "data"), pkg);
            files = new File(files, "files");
            if (isUsable(files)) return files;

            File direct = new File(vol, "NobetciKesif");
            if (isUsable(direct)) return direct;
        }
        return null;
    }

    /** Tani icin tum birimleri (yazilabilirlikleriyle) listeler. */
    public static String volumesInfo() {
        StringBuilder sb = new StringBuilder();
        for (String r : new String[]{"/storage", "/mnt", "/mnt/media_rw"}) {
            sb.append(r).append(":\n");
            File root = new File(r);
            File[] kids = root.listFiles();
            if (kids == null) {
                sb.append("  (okunamadi)\n");
                continue;
            }
            for (File k : kids) {
                if (k == null) continue;
                sb.append("  ").append(k.getName()).append(" w=").append(isUsable(k));
                try {
                    sb.append(" bos=").append(human(k.getUsableSpace()));
                } catch (Throwable ignored) {
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private static boolean looksRemovable(String name) {
        if (name.matches("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$")) return true; // vfat/exfat UUID
        String l = name.toLowerCase(Locale.US);
        return l.contains("sd") || l.contains("ext") || l.contains("usb") || l.contains("mmc");
    }

    /** Aday yazilabilir kokler (etiket + klasor). Secim dialogu icin. */
    public static java.util.List<String[]> candidates(Context c) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        File[] dirs = c.getExternalFilesDirs(null);
        if (dirs != null) {
            for (int i = 0; i < dirs.length; i++) {
                File d = dirs[i];
                if (d == null || !isUsable(d)) continue;
                String tag = (i == 0 ? "Dahili" : "Cikarilabilir " + i);
                String free = "";
                try {
                    free = " (" + human(d.getUsableSpace()) + " bos)";
                } catch (Throwable ignored) {
                }
                out.add(new String[]{tag + free, d.getAbsolutePath()});
            }
        }
        String pkg = c.getPackageName();
        for (String r : new String[]{"/storage", "/mnt", "/mnt/media_rw"}) {
            File root = new File(r);
            File[] kids = root.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k == null) continue;
                String name = k.getName();
                if (name.equals("emulated") || name.equals("self") || name.equals("sdcard0")
                        || name.equals("runtime")) continue;
                if (!looksRemovable(name) && !k.getAbsolutePath().startsWith("/mnt/")) continue;
                File files = new File(new File(new File(k, "Android"), "data"), pkg);
                files = new File(files, "files");
                String path = isUsable(files) ? files.getAbsolutePath()
                        : (isUsable(k) ? k.getAbsolutePath() : null);
                if (path == null) continue;
                String free = "";
                try {
                    free = " (" + human(k.getUsableSpace()) + " bos)";
                } catch (Throwable ignored) {
                }
                out.add(new String[]{name + free, path});
            }
        }
        return out;
    }

    public static String describe(Context c) {
        File base = chooseBase(c);
        int p = storagePref(c);
        String kind = p == -1 ? "auto" : (p == 0 ? "dahili" : "SD");
        return base.getAbsolutePath() + " [" + kind + "]";
    }

    public static long sizeOf(File dir) {
        if (dir == null || !dir.exists()) return 0;
        long total = 0;
        File[] children = dir.listFiles();
        if (children == null) return 0;
        for (File f : children) {
            if (f.isDirectory()) total += sizeOf(f);
            else total += f.length();
        }
        return total;
    }

    public static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }

    /** Kota asilirsa en eski dosyalardan silerek altina iner. */
    public static int trim(File... dirs) {
        long total = 0;
        List<File> files = new ArrayList<>();
        for (File d : dirs) collect(d, files);
        for (File f : files) total += f.length();
        if (total <= QUOTA_BYTES) return 0;

        files.sort(Comparator.comparingLong(File::lastModified));
        int deleted = 0;
        for (File f : files) {
            if (total <= QUOTA_BYTES) break;
            long len = f.length();
            if (f.delete()) {
                total -= len;
                deleted++;
            }
        }
        return deleted;
    }

    private static void collect(File dir, List<File> out) {
        if (dir == null || !dir.exists()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) collect(f, out);
            else out.add(f);
        }
    }

    private static void ensureDir(File d) {
        if (d != null && !d.exists()) d.mkdirs();
    }

    /** chooseBase altinda adli alt klasoru dondurur. */
    public static File sub(Context c, String name) {
        File d = new File(chooseBase(c), name);
        ensureDir(d);
        return d;
    }

    /** Tum aday birimleri ve yazilabilirliklerini metin olarak dondurur (tani icin). */
    public static String diagnose(Context c) {
        StringBuilder sb = new StringBuilder();
        int pref = storagePref(c);
        sb.append("secim=").append(pref == -1 ? "auto" : (pref == 0 ? "dahili" : "SD")).append('\n');
        sb.append("secili=").append(chooseBase(c).getAbsolutePath()).append('\n');
        File[] dirs = c.getExternalFilesDirs(null);
        if (dirs == null || dirs.length == 0) {
            sb.append("getExternalFilesDirs=YOK\n");
        } else {
            for (int i = 0; i < dirs.length; i++) {
                File d = dirs[i];
                sb.append("[").append(i).append("] ")
                        .append(d == null ? "null" : d.getAbsolutePath())
                        .append(d == null ? "" : (" yaz=" + isUsable(d)))
                        .append('\n');
            }
        }
        File scan = scanRemovable(c);
        sb.append("scanRemovable=").append(scan == null ? "yok" : scan.getAbsolutePath()).append('\n');
        File files = c.getFilesDir();
        sb.append("filesDir=").append(files.getAbsolutePath()).append(" yaz=").append(isUsable(files)).append('\n');
        sb.append("--- birimler ---\n").append(volumesInfo());
        return sb.toString();
    }
}
