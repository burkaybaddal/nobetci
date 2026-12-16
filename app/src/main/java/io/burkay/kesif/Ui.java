package io.burkay.kesif;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

/**
 * Koyu tema tasarim sistemi (kod ile UI; XML'siz derleme ile uyumlu).
 * Tum renkler ve bicim buradan gelir; MainActivity yalnizca yerlesim kurar.
 */
public final class Ui {

    // ---- palet ----
    public static final int BG = 0xFF0D1117;        // uygulama arka plani
    public static final int CARD = 0xFF151C25;      // panel zemini
    public static final int CARD_HI = 0xFF1D2632;   // vurgulu panel
    public static final int STROKE = 0xFF2A3442;    // panel cercevesi
    public static final int TEXT = 0xFFEAF0F7;      // ana metin
    public static final int MUTED = 0xFF8D9AAB;     // ikincil metin
    public static final int ACCENT = 0xFFF5A623;    // amber (nobetci)
    public static final int ACCENT_TXT = 0xFF1A1206;
    public static final int PARK = 0xFF35C77B;      // yesil (park nobeti)
    public static final int GOOD = 0xFF35C77B;
    public static final int BAD = 0xFFFF5D5D;
    public static final int WARN = 0xFFFFC44D;
    public static final int REC = 0xFFE5484D;
    public static final int CHIP_BG = 0xCC0D1117;   // kamera etiket zemini

    private Ui() {
    }

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    /** Dolgulu + cerceveli yumusak kose. strokeColor 0 = cerceve yok. */
    public static GradientDrawable round(Context c, int fill, int strokeColor,
                                         float radiusDp, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        if (strokeColor != 0) g.setStroke(dp(c, strokeDp), strokeColor);
        return g;
    }

    /** Dokunma dalga efekti ekler. */
    public static Drawable ripple(Drawable base, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), base, null);
    }

    public static void card(View v, Context c, int fill) {
        v.setBackground(round(c, fill, STROKE, 14, 1));
    }

    /** Tema ile uyumlu dugme. */
    public static Button button(Context c, String text, float sizeSp) {
        Button b = new Button(c);
        b.setText(text);
        b.setTextSize(sizeSp);
        b.setTextColor(TEXT);
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setPadding(dp(c, 10), dp(c, 9), dp(c, 10), dp(c, 9));
        b.setBackground(ripple(round(c, CARD_HI, STROKE, 10, 1), 0x22FFFFFF));
        return b;
    }

    /** Ac/kapa dugmesi: aciksa renkli dolgu, kapaliysa cerceve. */
    public static void setToggle(Button b, Context c, boolean on, int onColor) {
        if (on) {
            b.setBackground(ripple(round(c, onColor, 0, 12, 0), 0x33FFFFFF));
            b.setTextColor(ACCENT_TXT);
        } else {
            b.setBackground(ripple(round(c, CARD_HI, STROKE, 12, 1), 0x22FFFFFF));
            b.setTextColor(TEXT);
        }
    }

    public static TextView text(Context c, String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** Koyu tema giris alani. */
    public static EditText input(Context c, String hint, float sizeSp) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setTextSize(sizeSp);
        e.setTextColor(TEXT);
        e.setHintTextColor(MUTED);
        e.setSingleLine(true);
        e.setMinWidth(0);
        e.setMinHeight(0);
        e.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
        e.setBackground(round(c, CARD_HI, STROKE, 8, 1));
        return e;
    }

    /** Kamera kutusu gibi icerigi kirpabilen yumusak kose kap. */
    public static void clipCard(View v, Context c, int fill, float radiusDp) {
        v.setBackground(round(c, fill, STROKE, radiusDp, 1));
        v.setClipToOutline(true);
    }

    public static int[] margins(int l, int t, int r, int b) {
        return new int[]{l, t, r, b};
    }
}
