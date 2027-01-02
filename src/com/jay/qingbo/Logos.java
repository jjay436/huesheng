package com.jay.qingbo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 频道台标：内置一套 PNG 放在 assets/logos（map.tsv 记台名→文件名），
 * 内置没有的再退回 m3u 里的 tvg-logo 网络图，两者都拿不到就显示首字块。
 * 台标只在本地读，不走外网，断网也是齐的。
 */
public final class Logos {

    /** ch.logo 用这个前缀表示「内置台标」。 */
    public static final String PREFIX = "asset:";

    private static HashMap<String, String> map;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(48) {
        @Override protected int sizeOf(String k, Bitmap b) {
            return Math.max(1, b.getByteCount() / 1024);
        }
    };

    private Logos() {
    }

    /** 按台名查内置台标，返回 "logos/xxx.png"，没有就是 null。 */
    public static synchronized String assetFor(Context c, String name) {
        if (map == null) {
            HashMap<String, String> m = new HashMap<>();
            try {
                InputStream in = c.getAssets().open("logos/map.tsv");
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(in, "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) {
                    int i = line.indexOf('\t');
                    if (i > 0) {
                        String k = line.substring(0, i).trim();
                        String v = line.substring(i + 1).trim();
                        if (!k.isEmpty() && !v.isEmpty()) m.put(k, "logos/" + v + ".png");
                    }
                }
                r.close();
            } catch (Throwable ignore) {
            }
            map = m;
        }
        return map.get(name == null ? "" : name.trim());
    }

    /** 台标位图：内置的从 assets 读，网络的走 Net.image，结果进内存缓存。 */
    public static Bitmap get(Context c, String logo, int px) {
        if (logo == null || logo.isEmpty()) return null;
        Bitmap b = CACHE.get(logo);
        if (b != null) return b;
        try {
            if (logo.startsWith(PREFIX)) {
                InputStream in = c.getAssets().open(logo.substring(PREFIX.length()));
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                b = decode(bo.toByteArray(), px);
            } else {
                b = Net.image(logo, px);
            }
        } catch (Throwable ignore) {
        }
        if (b != null) CACHE.put(logo, b);
        return b;
    }

    private static Bitmap decode(byte[] data, int maxW) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int s = 1;
            while (maxW > 0 && o.outWidth / (s * 2) >= maxW) s *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = s;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 台标盒子：底是首字块，台标读到就盖上去（读不到就一直是首字块，不会空着）。 */
    public static FrameLayout box(Context c, Live.Ch ch, float sizeDp, float radiusDp,
                                  int tint, float sp, int textColor, boolean bold) {
        FrameLayout box = new FrameLayout(c);
        TextView ph = Ui.label(c, abbr(ch.name), sp, textColor, bold);
        ph.setGravity(Gravity.CENTER);
        ph.setBackground(Ui.round(c, tint, radiusDp));
        box.addView(ph, new FrameLayout.LayoutParams(-1, -1));

        String lg = ch.logo;
        if ((lg == null || lg.isEmpty()) && !ch.bili()) {
            String a = assetFor(c, ch.name);
            if (a != null) lg = PREFIX + a;
        }
        if (lg == null || lg.isEmpty()) return box;

        final ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = Ui.dp(c, sizeDp >= 40 ? 3 : 1);
        iv.setPadding(pad, pad, pad, pad);
        iv.setVisibility(View.GONE);
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));

        final Context app = c.getApplicationContext() == null ? c : c.getApplicationContext();
        final String logo = lg;
        final int px = Ui.dp(c, sizeDp);
        // 内置台标就是几十 KB 的小 PNG，直接在 UI 线程解出来贴上：
        // 走线程池的话，宫格这种每次刷新都重建的列表会一直停在「加载中」，看起来就是没台标
        if (logo.startsWith(PREFIX)) {
            Bitmap b = get(app, logo, px);
            if (b != null) {
                iv.setImageBitmap(b);
                iv.setVisibility(View.VISIBLE);
                ph.setVisibility(View.GONE);
                return box;
            }
        }
        POOL.execute(new Runnable() {
            @Override public void run() {
                final Bitmap b = get(app, logo, px);
                if (b == null) return;
                UI.post(new Runnable() {
                    @Override public void run() {
                        iv.setImageBitmap(b);
                        iv.setVisibility(View.VISIBLE);
                        ph.setVisibility(View.GONE);
                    }
                });
            }
        });
        return box;
    }

    /** 台名首字：CCTV-6 电影 → C6，湖南卫视 → 湖南，其余取前两字。 */
    public static String abbr(String name) {
        if (name == null || name.isEmpty()) return "TV";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(?i)CCTV[- ]?(\\d+\\+?)").matcher(name);
        if (m.find()) return "C" + m.group(1);
        String s = name.replaceAll("[^0-9A-Za-z\\u4e00-\\u9fa5]", "");
        if (s.isEmpty()) return "TV";
        return s.length() > 2 ? s.substring(0, 2) : s;
    }
}
