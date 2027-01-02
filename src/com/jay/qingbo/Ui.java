package com.jay.qingbo;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.TextView;

/** 全 App 统一的尺寸与配色，页面里不要再写死颜色。 */
public final class Ui {

    public static final int BG = 0xFF000000;
    public static final int CARD = 0xFF14161A;
    public static final int CARD2 = 0xFF1E1E22;
    public static final int NAV = 0xFF0B0B0D;
    public static final int ACCENT = 0xFFFF5B1F;
    public static final int TEXT = 0xFFFFFFFF;
    public static final int SUB = 0xFF8A8A90;
    public static final int DIM = 0xFF6E6E75;

    private Ui() {
    }

    public static int dp(Context c, float v) {
        return (int) (v * Tv.SCALE * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 字号也要跟着电视放大，sp 不能只靠 dp 那套。 */
    public static int sp(Context c, float v) {
        return (int) (v * Tv.SCALE + 0.5f);
    }

    public static GradientDrawable round(Context c, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable stroke(Context c, int fill, int stroke, float radiusDp, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(dp(c, strokeDp), stroke);
        return g;
    }

    public static TextView label(Context c, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(Math.max(1, sp(c, sp)));
        t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    public static void padding(View v, Context c, float l, float t, float r, float b) {
        v.setPadding(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
    }
}
