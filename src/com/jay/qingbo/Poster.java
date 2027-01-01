package com.jay.qingbo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;

/**
 * 站点封面图对所有第三方客户端都返回 403，拿不到真海报；这里按片名在本地画一张
 * 渐变色海报（大号片名 + 底部集数角标），零网络请求、观感统一，也不会有张冠李戴。
 * wide() 是首页顶部大图用的横版，同一套画法，字号与留白按横图重排。
 */
public final class Poster {

    private static final Map<String, Bitmap> CACHE = new LinkedHashMap<String, Bitmap>(48, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) {
            return size() > 48;
        }
    };

    private Poster() {
    }

    public static Bitmap of(Context c, String title, String badge) {
        int w = Ui.dp(c, 132);
        int h = Ui.dp(c, 188);
        return cached(c, w, h, title, badge, false);
    }

    /** 横版大图（首页轮播 / 发现页头图）。 */
    public static Bitmap wide(Context c, String title, String badge) {
        int w = Ui.dp(c, 360);
        int h = Ui.dp(c, 200);
        return cached(c, w, h, title, badge, true);
    }

    private static Bitmap cached(Context c, int w, int h, String title, String badge, boolean wide) {
        String key = (wide ? "W|" : "P|") + title + "|" + badge + "|" + w + "x" + h;
        synchronized (CACHE) {
            Bitmap b = CACHE.get(key);
            if (b != null) return b;
        }
        Bitmap b = draw(c, w, h, title == null ? "" : title, badge, wide);
        synchronized (CACHE) {
            CACHE.put(key, b);
        }
        return b;
    }

    private static Bitmap draw(Context c, int w, int h, String title, String badge, boolean wide) {
        int seed = Math.abs(title.hashCode());
        float hue = seed % 360;
        int dark = Color.HSVToColor(new float[]{hue, 0.60f, 0.42f});
        int deep = Color.HSVToColor(new float[]{((hue + 42) % 360), 0.72f, 0.10f});

        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bm);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, w * 0.6f, h, dark, deep, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, p);
        p.setShader(null);

        p.setColor(0x22FFFFFF);
        cv.drawCircle(w * 0.78f, h * 0.18f, w * 0.55f, p);
        p.setColor(0x1A000000);
        cv.drawCircle(w * 0.18f, h * 0.86f, w * 0.62f, p);

        p.setColor(0x0DFFFFFF);
        p.setStrokeWidth(Math.max(1f, w / 90f));
        for (int i = -h; i < w; i += w / 7) cv.drawLine(i, h, i + h, 0, p);

        // 片名不画进图里（会和卡片下面的标题重复、也会撞角标），只放一个很淡的播放标记。
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) * (wide ? 0.10f : 0.16f);
        Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
        g.setStyle(Paint.Style.STROKE);
        g.setStrokeWidth(Math.max(1.6f, r / 6f));
        g.setColor(0x33FFFFFF);
        cv.drawCircle(cx, cy, r, g);
        Path tri = new Path();
        tri.moveTo(cx - r * 0.28f, cy - r * 0.42f);
        tri.lineTo(cx + r * 0.52f, cy);
        tri.lineTo(cx - r * 0.28f, cy + r * 0.42f);
        tri.close();
        g.setStyle(Paint.Style.FILL);
        cv.drawPath(tri, g);

        if (!wide && badge != null && !badge.isEmpty()) {
            String bd = badge.length() > 6 ? badge.substring(0, 6) + "…" : badge;
            Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
            bp.setTextSize(w / 11.0f);
            float tw = bp.measureText(bd);
            float bh = bp.getTextSize() * 1.9f;
            float bw = tw + bh * 0.8f;
            float bx = w - bw - w / 16f, by = h - bh - w / 16f;
            bp.setColor(0xB3000000);
            cv.drawRoundRect(bx, by, bx + bw, by + bh, bh / 2, bh / 2, bp);
            bp.setColor(Color.WHITE);
            cv.drawText(bd, bx + bh * 0.4f, by + bh * 0.72f, bp);
        }
        return bm;
    }

    private static List<String> wrap(String s, int per, int max) {
        List<String> out = new ArrayList<>();
        String t = s.trim();
        if (t.isEmpty()) {
            out.add("未知片名");
            return out;
        }
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            line.append(t.charAt(i));
            if (line.length() >= per) {
                out.add(line.toString());
                line.setLength(0);
                if (out.size() == max) return out;
            }
        }
        if (line.length() > 0 && out.size() < max) out.add(line.toString());
        return out;
    }
}
