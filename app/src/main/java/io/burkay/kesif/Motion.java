package io.burkay.kesif;

import android.content.Context;
import android.graphics.Bitmap;

/**
 * Ortak hareket algilama yardimcilari: 3x3 bolge maskesi + gece faktoru.
 * Hem ekranli nobetci (MainActivity) hem park nobeti (SentinelService) kullanir.
 */
public final class Motion {

    private Motion() {
    }

    /** Bolge maskesi (9 bit, satir sirasi: 0=ust-sol .. 8=alt-sag). 511 = tumu acik. */
    public static int zoneMask(Context c) {
        int m = c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getInt("zones", 511);
        return m & 511;
    }

    /** Piksel koordinatindan bolge indeksi (0..8). */
    public static int zoneOf(int x, int y, int w, int h) {
        int zx = w <= 0 ? 0 : Math.min(2, (x * 3) / w);
        int zy = h <= 0 ? 0 : Math.min(2, (y * 3) / h);
        return zy * 3 + zx;
    }

    /** Ortalama parlaklik (0-255); null icin 255 (gece faktoru etkisiz kalir). */
    public static double meanLuma(Bitmap b) {
        if (b == null) return 255;
        long sum = 0;
        int n = 0;
        int w = b.getWidth();
        int h = b.getHeight();
        for (int y = 0; y < h; y += 3) {
            for (int x = 0; x < w; x += 3) {
                int p = b.getPixel(x, y);
                sum += (((p >> 16) & 0xFF) + ((p >> 8) & 0xFF) + (p & 0xFF)) / 3;
                n++;
            }
        }
        return n == 0 ? 255 : sum / (double) n;
    }

    /**
     * Karanlik karelerde sensor gurultusu artar; esik carpani 1.0 (aydinlik)
     * ile 1.7 (cok karanlik) arasinda. Gece yanlis alarmlarini azaltir.
     */
    public static double nightFactor(double luma) {
        if (luma >= 60) return 1.0;
        if (luma <= 20) return 1.7;
        return 1.7 - (luma - 20) * (0.7 / 40.0);
    }

    /** Gece esigi ayari acik mi? (pref night_adapt, varsayilan acik) */
    public static boolean nightOn(Context c) {
        try {
            return c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getBoolean("night_adapt", true);
        } catch (Throwable t) {
            return true;
        }
    }

    /** Bolge maskeli fark skoru (0..1). Kapali bolgeler hesaba katilmaz. */
    public static double diffZoned(Bitmap a, Bitmap b, int mask) {
        if (a == null || b == null) return 0;
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return 1;
        int w = a.getWidth();
        int h = b.getHeight();
        long sum = 0;
        long count = 0;
        for (int y = 0; y < h; y += 2) {
            for (int x = 0; x < w; x += 2) {
                if (mask != 511 && ((mask >> zoneOf(x, y, w, h)) & 1) == 0) continue;
                int p1 = a.getPixel(x, y);
                int p2 = b.getPixel(x, y);
                sum += Math.abs(((p1 >> 16) & 0xFF) - ((p2 >> 16) & 0xFF));
                sum += Math.abs(((p1 >> 8) & 0xFF) - ((p2 >> 8) & 0xFF));
                sum += Math.abs((p1 & 0xFF) - (p2 & 0xFF));
                count += 3;
            }
        }
        return count == 0 ? 0 : (sum / (double) count) / 255.0;
    }
}
