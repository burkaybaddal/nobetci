package io.burkay.kesif;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Depolama: oncelik SD kart, 16 GB kota, dolunca en eski silinir. */
public final class Store {

    public static final long QUOTA_BYTES = 16L * 1024 * 1024 * 1024;

    private Store() {
    }

    public static File chooseBase(Context c) {
        File[] dirs = c.getExternalFilesDirs(null);
        File primary = null;
        File secondary = null;
        List<File> candidates = new ArrayList<>();
        if (dirs != null) {
            for (File d : dirs) {
                if (d == null) continue;
                candidates.add(d);
                if (primary == null) primary = d;
                // harici (cikarilabilir) genelde index>0 ve farkli kok
                if (secondary == null && primary != null && !d.getAbsolutePath().equals(primary.getAbsolutePath())) {
                    secondary = d;
                }
            }
        }
        File base = null;
        if (secondary != null && secondary.canWrite()) base = secondary;
        else if (primary != null && primary.canWrite()) base = primary;
        else base = c.getFilesDir();

        File root = new File(base, "kayit");
        if (!root.exists()) root.mkdirs();
        return root;
    }

    public static String describe(Context c) {
        File base = chooseBase(c);
        return base.getAbsolutePath();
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
        if (bytes < 1024L * 1024) return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(java.util.Locale.US, "%.2f GB", bytes / 1073741824.0);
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

    public static File sub(Context c, String name) {
        File d = new File(chooseBase(c), name);
        if (!d.exists()) d.mkdirs();
        return d;
    }
}
