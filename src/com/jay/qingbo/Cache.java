package com.jay.qingbo;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * 列表页离线快照：站点会按 IP 限流（返回"访问代码 701"的验证页），
 * 所以每次成功拿到的列表都落盘一份，限流时直接读旧快照，不至于整页空白。
 */
final class Cache {

    private static final long TTL = 3 * 60 * 60 * 1000L; // 3 小时内不重复请求站点
    private static Context ctx;

    private Cache() {
    }

    static void init(Context c) {
        ctx = c.getApplicationContext();
    }

    /** 给别的模块用的通用缓存子目录（如榜单海报索引）。 */
    static File subdir(String name) {
        File d = new File(ctx.getCacheDir(), name);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File dir() {
        File d = new File(ctx.getCacheDir(), "lists");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File file(String path) {
        return new File(dir(), Integer.toHexString(path.hashCode()) + ".lst");
    }

    /** 快照是否还新鲜。 */
    static boolean fresh(String path) {
        File f = file(path);
        return f.exists() && System.currentTimeMillis() - f.lastModified() < TTL;
    }

    static List<Site.Item> read(String path) {
        File f = file(path);
        if (!f.exists()) return readAsset(path);
        try {
            return parse(new FileInputStream(f));
        } catch (Throwable ignore) {
            return null;
        }
    }

    /** 装机自带一份快照：首开或站点限流时也有内容，不至于是白板。 */
    private static List<Site.Item> readAsset(String path) {
        java.io.InputStream in = null;
        try {
            in = ctx.getAssets().open("seed/" + Integer.toHexString(path.hashCode()) + ".lst");
            return parse(in);
        } catch (Throwable ignore) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignore) {
            }
        }
    }

    private static List<Site.Item> parse(java.io.InputStream in) throws java.io.IOException {
        List<Site.Item> out = new ArrayList<>();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String line;
        while ((line = r.readLine()) != null) {
            String[] p = line.split("\t", -1);
            if (p.length < 4 || p[0].isEmpty()) continue;
            Site.Item it = new Site.Item();
            it.id = p[0];
            it.title = p[1];
            it.sub = p[2];
            it.poster = p[3];
            out.add(it);
        }
        return out;
    }

    static void write(String path, List<Site.Item> items) {
        if (items == null || items.isEmpty()) return;
        File tmp = new File(dir(), Integer.toHexString(path.hashCode()) + ".tmp");
        OutputStreamWriter w = null;
        try {
            w = new OutputStreamWriter(new java.io.FileOutputStream(tmp), "UTF-8");
            for (Site.Item it : items) {
                w.write(one(it.id) + "\t" + one(it.title) + "\t" + one(it.sub) + "\t" + one(it.poster) + "\n");
            }
            w.close();
            w = null;
            File f = file(path);
            if (f.exists()) f.delete();
            tmp.renameTo(f);
        } catch (Throwable ignore) {
        } finally {
            try {
                if (w != null) w.close();
            } catch (Throwable ignore) {
            }
        }
    }

    private static String one(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
