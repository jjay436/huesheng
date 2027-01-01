package com.jay.qingbo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 封面加载：优先用站点上游给的真海报（列表页 data-original，形如 /vod1/vod/cover/...）。
 * 上游图床对非站点直连的请求会回 403（我们是第三方客户端，拿不到白名单），
 * 所以取不到时立刻退回本地手绘海报，保证不出现空图、也不会张冠李戴。
 */
public final class Covers {

    private static final ExecutorService POOL = Executors.newFixedThreadPool(5);
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(60) {
        @Override protected int sizeOf(String k, Bitmap b) { return 1; }
    };
    /** 记录哪些封面地址直连一定拿不到，避免每次滚动都白跑一次网络。 */
    private static final java.util.Set<String> DEAD = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    private Covers() {
    }

    /** 带 id 的版本：有上游真海报就用真海报；没有才退到首帧抽帧图，再没有就是渐变。 */
    public static void load(Context c, ImageView iv, String id, String poster, String title, String badge) {
        boolean has = poster != null && !poster.isEmpty() && !DEAD.contains(poster);
        if (!has) {
            Bitmap f = FrameCover.cached(c, id);
            if (f != null) {
                iv.setTag(null);
                iv.setImageBitmap(f);
                return;
            }
        }
        load(c, iv, poster, title, badge);
    }

    /** 海报地址是不是已经被证明取不到（403/404）。 */
    public static boolean failed(String poster) {
        return poster == null || poster.isEmpty() || DEAD.contains(poster);
    }

    public static void load(Context c, ImageView iv, String poster, String title, String badge) {
        final String key = poster == null ? "" : poster;
        Bitmap mem = MEM.get(key + "|" + title);
        if (mem != null) {
            iv.setImageBitmap(mem);
            return;
        }
        iv.setImageBitmap(Poster.of(c, title == null ? "" : title, badge));
        if (key.isEmpty() || DEAD.contains(key)) return;
        final Context app = c.getApplicationContext();
        final String tag = key + "|" + title + "|" + (badge == null ? "" : badge);
        iv.setTag(tag);
        POOL.execute(() -> {
            Bitmap b = diskGet(app, key, title);
            if (b == null) {
                b = Net.image(key, 360);
                if (b == null) {
                    int code = Net.lastImgCode();
                    if (code >= 400 && code < 500) DEAD.add(key);
                } else {
                    diskPut(app, key, title, b);
                }
            }
            if (b == null) return;
            final Bitmap fb = b;
            MEM.put(key + "|" + title, fb);
            UI.post(() -> {
                Object t = iv.getTag();
                if (t != null && t.equals(tag)) iv.setImageBitmap(fb);
            });
        });
    }

    /** 横版大图：占位用横版渐变，取到上游真图后按 720px 替换。 */
    public static void loadWide(Context c, ImageView iv, String poster, String title, String badge) {
        final String key = poster == null ? "" : poster;
        Bitmap mem = MEM.get(key + "|wide|" + title);
        if (mem != null) {
            iv.setImageBitmap(mem);
            return;
        }
        iv.setImageBitmap(Poster.wide(c, title == null ? "" : title, badge));
        if (key.isEmpty() || DEAD.contains(key)) return;
        final Context app = c.getApplicationContext();
        final String tag = key + "|wide|" + title;
        iv.setTag(tag);
        POOL.execute(() -> {
            Bitmap b = diskGet(app, key, title, "w");
            if (b == null) {
                b = Net.image(key, 720);
                if (b == null) {
                    int code = Net.lastImgCode();
                    if (code >= 400 && code < 500) DEAD.add(key);
                    return;
                }
                diskPut(app, key, title, "w", b);
            }
            MEM.put(key + "|wide|" + title, b);
            final Bitmap fb = b;
            UI.post(() -> {
                Object t = iv.getTag();
                if (t != null && t.equals(tag)) iv.setImageBitmap(fb);
            });
        });
    }

    private static String name(String key, String title) {
        return name(key, title, "");
    }

    private static String name(String key, String title, String variant) {
        return Integer.toHexString((key + "|" + title + "|" + variant).hashCode());
    }

    private static Bitmap diskGet(Context c, String key, String title) {
        return diskGet(c, key, title, "");
    }

    private static Bitmap diskGet(Context c, String key, String title, String variant) {
        try {
            File f = new File(dir(c), name(key, title, variant) + ".img");
            if (!f.exists() || f.length() == 0) {
                return null;
            }
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void diskPut(Context c, String key, String title, Bitmap b) {
        diskPut(c, key, title, "", b);
    }

    private static void diskPut(Context c, String key, String title, String variant, Bitmap b) {
        try {
            File f = new File(dir(c), name(key, title, variant) + ".img");
            FileOutputStream fo = new FileOutputStream(f);
            b.compress(Bitmap.CompressFormat.JPEG, 88, fo);
            fo.close();
        } catch (Throwable e) {
        }
    }

    /** 封面落到私有目录（不是 cacheDir）：系统清缓存、存储紧张都不会被回收，重启还在。 */
    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "covers");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 详情页大图：同样的地址，宽度放宽。 */
    public static void loadHead(Context c, ImageView iv, String poster, String title) {
        final String key = poster == null ? "" : poster;
        Bitmap mem = MEM.get(key + "|head|" + title);
        if (mem != null) {
            iv.setImageBitmap(mem);
            return;
        }
        if (key.isEmpty() || DEAD.contains(key)) return;
        final String tag = key + "|head|" + title;
        iv.setTag(tag);
        final Context app = c.getApplicationContext();
        POOL.execute(() -> {
            Bitmap small = diskGet(app, key, title);
            if (small != null) {
                final Bitmap sb = small;
                UI.post(() -> {
                    Object t = iv.getTag();
                    if (t != null && t.equals(tag)) iv.setImageBitmap(sb);
                });
            }
            Bitmap b = diskGet(app, key, title, "h");
            if (b == null) {
                b = Net.image(key, 1080);
                if (b == null) {
                    int code = Net.lastImgCode();
                    if (code >= 400 && code < 500) DEAD.add(key);
                    return;
                }
                diskPut(app, key, title, "h", b);
            }
            MEM.put(key + "|head|" + title, b);
            final Bitmap fb = b;
            UI.post(() -> {
                Object t = iv.getTag();
                if (t != null && t.equals(tag)) iv.setImageBitmap(fb);
            });
        });
    }

    /** 清缓存用：内存里的位图一起丢掉。 */
    public static void clearMem() {
        MEM.evictAll();
        DEAD.clear();
    }

    static byte[] readAll(InputStream in) throws Exception {        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }
}
