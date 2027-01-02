package com.jay.qingbo;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** 本地存最近搜索、收藏、观看记录（续播用），只用 SharedPreferences，不引入数据库。 */
public final class Prefs {

    public static final class Hist {
        public String id = "", title = "", line = "", label = "";
        public int index = 0;
        public long pos = 0, ts = 0;
    }

    /** 外链片库的一条：电脑/手机上抓到的直链，粘进来就能播。 */
    public static final class Link {
        public String title = "", url = "", src = "";
        public long ts = 0;
    }

    private static final String NAME = "qingbo";
    private static final int MAX_RECENT = 8;
    private static final int MAX_HIST = 40;

    private Prefs() {
    }

    // ---- 网络代理（可选，形如 127.0.0.1:7890；空表示直连） ----
    public static String proxy(Context c) {
        return sp(c).getString("proxy", "").trim();
    }

    public static void setProxy(Context c, String v) {
        sp(c).edit().putString("proxy", v == null ? "" : v.trim()).apply();
    }

    // ---- 线路：direct=国内直连（默认，等同官方走的国内节点） dns=跟随系统解析 proxy=自定义代理 ----
    public static final String LINE_DIRECT = "direct";
    public static final String LINE_DNS = "dns";
    public static final String LINE_PROXY = "proxy";

    /** 电视模式：0 自动（按系统 UI 模式认）、1 强制电视、2 强制手机。 */
    public static int tvMode(Context c) {
        return sp(c).getInt("tv_mode", 0);
    }

    public static void setTvMode(Context c, int v) {
        sp(c).edit().putInt("tv_mode", v).apply();
        Tv.reset();
    }

    public static String line(Context c) {
        String v = sp(c).getString("line", LINE_DIRECT);
        if (!LINE_DNS.equals(v) && !LINE_PROXY.equals(v)) return LINE_DIRECT;
        return v;
    }

    public static void setLine(Context c, String v) {
        sp(c).edit().putString("line", v == null ? LINE_DIRECT : v).apply();
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // ---- 自定义直播源（一行一个 m3u 地址，空=只用内置） ----
    public static List<String> liveSources(Context c) {
        List<String> out = new ArrayList<>();
        String s = sp(c).getString("live_src", "");
        for (String x : s.split("\n")) {
            x = x.trim();
            if (!x.isEmpty()) out.add(x);
        }
        return out;
    }

    public static void setLiveSources(Context c, List<String> list) {
        List<String> clean = new ArrayList<>();
        if (list != null) {
            for (String x : list) {
                x = x == null ? "" : x.trim();
                if (!x.isEmpty() && !clean.contains(x)) clean.add(x);
            }
        }
        sp(c).edit().putString("live_src", join(clean)).apply();
    }

    /** 直播页只要可播的台（默认关，关着时死台灰显占位）。 */
    public static boolean liveOnlyOk(Context c) {
        return sp(c).getBoolean("live_only_ok", false);
    }

    public static void setLiveOnlyOk(Context c, boolean v) {
        sp(c).edit().putBoolean("live_only_ok", v).apply();
    }

    /** 直播页上次停在哪个分组。 */
    public static String liveGroup(Context c) {
        return sp(c).getString("live_group", "");
    }

    public static void setLiveGroup(Context c, String g) {
        sp(c).edit().putString("live_group", g == null ? "" : g).apply();
    }

    /** 直播页视图：grid=三列宫格（台标大，认台快），list=左分类竖栏 + 右行列表（扫台快）。 */
    public static String liveView(Context c) {
        return "list".equals(sp(c).getString("live_view", "grid")) ? "list" : "grid";
    }

    public static void setLiveView(Context c, String v) {
        sp(c).edit().putString("live_view", "list".equals(v) ? "list" : "grid").apply();
    }

    /** 上次看的台：直播页顶部的「在播预览条」靠它，没看过就不显示这条。 */
    public static String[] liveLast(Context c) {
        String n = sp(c).getString("live_last_name", "");
        String g = sp(c).getString("live_last_group", "");
        String u = sp(c).getString("live_last_url", "");
        if (n.isEmpty() || u.isEmpty()) return null;
        return new String[]{n, g, u};
    }

    public static void setLiveLast(Context c, String name, String group, String url) {
        sp(c).edit()
                .putString("live_last_name", name == null ? "" : name)
                .putString("live_last_group", group == null ? "" : group)
                .putString("live_last_url", url == null ? "" : url)
                .apply();
    }

    // ---- 外链片库（一行一条：标题<TAB>地址<TAB>来源<TAB>时间戳） ----
    private static final int MAX_LINK = 60;

    public static List<Link> links(Context c) {
        List<Link> out = new ArrayList<Link>();
        for (String row : sp(c).getString("links", "").split("\n")) {
            String[] f = row.split("\t");
            if (f.length < 4 || f[1].trim().isEmpty()) continue;
            Link l = new Link();
            l.title = f[0];
            l.url = f[1];
            l.src = f[2];
            try { l.ts = Long.parseLong(f[3]); } catch (Exception ignore) { }
            out.add(l);
        }
        return out;
    }

    /** 同一地址不重复存；新加的放最前。 */
    public static void addLink(Context c, String title, String url, String src) {
        url = url == null ? "" : url.trim();
        if (!url.startsWith("http")) return;
        List<Link> cur = links(c);
        for (int i = 0; i < cur.size(); i++) {
            if (cur.get(i).url.equals(url)) {
                cur.remove(i);
                break;
            }
        }
        Link l = new Link();
        l.url = url;
        l.title = title == null || title.trim().isEmpty() ? hostOf(url) : title.trim();
        l.src = src == null ? "" : src.trim();
        l.ts = System.currentTimeMillis();
        cur.add(0, l);
        while (cur.size() > MAX_LINK) cur.remove(cur.size() - 1);
        saveLinks(c, cur);
    }

    public static void dropLink(Context c, String url) {
        List<Link> cur = links(c);
        for (int i = 0; i < cur.size(); i++) {
            if (cur.get(i).url.equals(url)) {
                cur.remove(i);
                break;
            }
        }
        saveLinks(c, cur);
    }

    public static void clearLinks(Context c) {
        sp(c).edit().putString("links", "").apply();
    }

    private static void saveLinks(Context c, List<Link> list) {
        StringBuilder sb = new StringBuilder();
        for (Link l : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(safe(l.title)).append('\t').append(l.url).append('\t')
                    .append(safe(l.src)).append('\t').append(l.ts);
        }
        sp(c).edit().putString("links", sb.toString()).apply();
    }

    /** 只留主机名，列表里用来看「这条是哪个 CDN」。 */
    public static String hostOf(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            String h = u.getHost();
            return h == null ? url : h;
        } catch (Exception e) {
            return url;
        }
    }

    // ---- 最近搜索 ----
    public static List<String> recent(Context c) {
        List<String> out = new ArrayList<>();
        String s = sp(c).getString("recent", "");
        for (String x : s.split("\n")) if (!x.trim().isEmpty()) out.add(x);
        return out;
    }

    public static void addRecent(Context c, String kw) {
        kw = kw == null ? "" : kw.trim();
        if (kw.isEmpty()) return;
        List<String> cur = recent(c);
        cur.remove(kw);
        cur.add(0, kw);
        while (cur.size() > MAX_RECENT) cur.remove(cur.size() - 1);
        sp(c).edit().putString("recent", join(cur)).apply();
    }

    public static void clearRecent(Context c) {
        sp(c).edit().putString("recent", "").apply();
    }

    // ---- 收藏 ----
    public static List<Site.Item> favs(Context c) {
        List<Site.Item> out = new ArrayList<>();
        for (String row : sp(c).getString("fav", "").split("\n")) {
            String[] f = row.split("\t");
            if (f.length < 2 || f[0].isEmpty()) continue;
            Site.Item it = new Site.Item();
            it.id = f[0];
            it.title = f[1];
            it.sub = f.length > 2 ? f[2] : "";
            out.add(it);
        }
        return out;
    }

    public static boolean isFav(Context c, String id) {
        for (Site.Item it : favs(c)) if (it.id.equals(id)) return true;
        return false;
    }

    /** 返回 true 表示现在已在收藏里。 */
    public static boolean toggleFav(Context c, Site.Item item) {
        List<Site.Item> cur = favs(c);
        for (int i = 0; i < cur.size(); i++) {
            if (cur.get(i).id.equals(item.id)) {
                cur.remove(i);
                saveFavs(c, cur);
                return false;
            }
        }
        cur.add(0, item);
        saveFavs(c, cur);
        return true;
    }

    public static void dropFav(Context c, String id) {
        List<Site.Item> cur = favs(c);
        for (int i = 0; i < cur.size(); i++) {
            if (cur.get(i).id.equals(id)) {
                cur.remove(i);
                break;
            }
        }
        saveFavs(c, cur);
    }

    private static void saveFavs(Context c, List<Site.Item> list) {
        StringBuilder sb = new StringBuilder();
        for (Site.Item it : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(it.id).append('\t').append(safe(it.title)).append('\t').append(safe(it.sub));
        }
        sp(c).edit().putString("fav", sb.toString()).apply();
    }

    // ---- 观看记录 ----
    public static List<Hist> history(Context c) {
        List<Hist> out = new ArrayList<>();
        for (String row : sp(c).getString("hist", "").split("\n")) {
            String[] f = row.split("\t");
            if (f.length < 7) continue;
            Hist h = new Hist();
            h.id = f[0];
            h.title = f[1];
            h.line = f[2];
            try { h.index = Integer.parseInt(f[3]); } catch (Exception ignore) { }
            h.label = f[4];
            try { h.pos = Long.parseLong(f[5]); } catch (Exception ignore) { }
            try { h.ts = Long.parseLong(f[6]); } catch (Exception ignore) { }
            out.add(h);
        }
        return out;
    }

    public static Hist histOf(Context c, String id) {
        for (Hist h : history(c)) if (h.id.equals(id)) return h;
        return null;
    }

    public static void record(final Context c, String id, String title, String line, int index,
                             String label, long pos) {
        List<Hist> cur = history(c);
        Hist h = null;
        for (Hist x : cur) {
            if (x.id.equals(id)) {
                h = x;
                cur.remove(x);
                break;
            }
        }
        if (h == null) h = new Hist();
        h.id = id;
        h.title = title;
        h.line = line;
        h.index = index;
        h.label = label;
        h.pos = pos;
        h.ts = System.currentTimeMillis();
        cur.add(0, h);
        while (cur.size() > MAX_HIST) cur.remove(cur.size() - 1);
        StringBuilder sb = new StringBuilder();
        for (Hist x : cur) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(x.id).append('\t').append(safe(x.title)).append('\t').append(safe(x.line))
                    .append('\t').append(x.index).append('\t').append(safe(x.label))
                    .append('\t').append(x.pos).append('\t').append(x.ts);
        }
        sp(c).edit().putString("hist", sb.toString()).apply();
    }

    public static void dropHist(Context c, String id) {
        List<Hist> cur = history(c);
        for (int i = 0; i < cur.size(); i++) {
            if (cur.get(i).id.equals(id)) {
                cur.remove(i);
                break;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Hist x : cur) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(x.id).append('\t').append(safe(x.title)).append('\t').append(safe(x.line))
                    .append('\t').append(x.index).append('\t').append(safe(x.label))
                    .append('\t').append(x.pos).append('\t').append(x.ts);
        }
        sp(c).edit().putString("hist", sb.toString()).apply();
    }

    private static String safe(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ');
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }
}
