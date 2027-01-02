package com.jay.qingbo;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 直播节目单（EPG）。
 *
 * <p>站内 m3u 里没有节目单，之前只能写「直播中」占位。这里走 51zmt 的公开 EPG 接口，
 * 按频道名取当天的节目表：CCTV-1综合 → CCTV1，CCTV-5+体育赛事 → CCTV5+，
 * 卫视直接用台名（湖南卫视 / 东方卫视 …），地方台它多半没有，认不出来就返回 null，
 * 界面上继续显示「直播中」，绝不编节目名。
 *
 * <p>策略：主线程只查内存和磁盘（几 KB，够快），联网拉取一律丢后台线程，
 * 拉到了再让调用方重绘一次。
 */
public final class Epg {

    private static final String API = "http://epg.51zmt.top:8000/api/diyp/?ch=";
    /** key = ch|yyyy-MM-dd，值 = 当天节目表，每条是 {标题, 开始, 结束}。 */
    private static final Map<String, List<String[]>> MEM =
            new ConcurrentHashMap<String, List<String[]>>();
    /** 正在拉取的频道，避免同一个台重复请求。 */
    private static final Set<String> BUSY = Collections.synchronizedSet(new HashSet<String>());
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final SimpleDateFormat DAY = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    private static final SimpleDateFormat HM = new SimpleDateFormat("HH:mm", Locale.US);
    /** 磁盘上的节目单超过这个时长就当过期，重新取一次。 */
    private static final long TTL = 6 * 3600 * 1000L;

    private Epg() {
    }

    /** 频道名 → 51zmt 的 ch 参数；认不出来返回 null。 */
    public static String chOf(String name) {
        if (name == null) return null;
        String n = name.trim();
        if (n.isEmpty()) return null;
        String up = n.toUpperCase(Locale.US).replace(" ", "");
        if (up.startsWith("CCTV")) {
            String d = up.substring(4).replace("-", "");
            int i = 0;
            StringBuilder num = new StringBuilder();
            while (i < d.length() && Character.isDigit(d.charAt(i))) {
                num.append(d.charAt(i));
                i++;
            }
            if (num.length() == 0) return null;
            boolean plus = i < d.length() && d.charAt(i) == '+';
            return "CCTV" + num + (plus ? "+" : "");
        }
        // CGTN / 地方台基本没有节目单，别去烦接口
        if (up.startsWith("CGTN")) return null;
        // 北京卫视4K超高清 / 湖南卫视高清 → 去掉画质后缀按基础台名查
        String base = n.replace("超高清", "").replace("高清", "")
                .replace("4K", "").replace("8K", "").replace("频道", "").trim();
        if (base.isEmpty()) return null;
        return base;
    }

    /** 这个台当前在播什么，形如「山水间的家（第五季） 20:21-22:02」；取不到返回 null。 */
    public static String now(Context c, String name) {
        List<String[]> l = slots(c, name);
        if (l == null || l.isEmpty()) return null;
        int cur = nowMin();
        String[] hit = null;
        for (String[] s : l) {
            int a = min(s[1]);
            int b = min(s[2]);
            if (b <= a) b += 24 * 60;            // 跨零点的那一条
            int cc = cur;
            if (cc < a && b > 24 * 60) cc += 24 * 60;
            if (cc >= a && cc < b) {
                hit = s;
                break;
            }
        }
        if (hit == null) return null;
        String t = clean(hit[0]);
        if (t.isEmpty()) return null;
        if (t.contains("未提供节目预告") || t.contains("暂无节目")) return null;
        return t + " " + hit[1] + "-" + hit[2];
    }

    /** 只要节目名，不要时间段。 */
    public static String title(Context c, String name) {
        String s = now(c, name);
        if (s == null) return null;
        int i = s.lastIndexOf(' ');
        return i > 0 ? s.substring(0, i) : s;
    }

    /** 后台把这几个台的节目单拉下来（已有的跳过），拉完在 UI 线程回调一次。 */
    public static void warm(final Context c, List<String> names, int limit, final Runnable done) {
        if (c == null || names == null || names.isEmpty()) return;
        final String day = DAY.format(new Date());
        final List<String> todo = new ArrayList<String>();
        for (String nm : names) {
            if (todo.size() >= limit) break;
            String ch = chOf(nm);
            if (ch == null) continue;
            if (MEM.containsKey(ch + "|" + day)) continue;
            if (!BUSY.add(ch + "|" + day)) continue;
            todo.add(ch);
        }
        if (todo.isEmpty()) {
            for (String nm : names) {
                if (chOf(nm) != null) return;
            }
            return;
        }
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                for (String ch : todo) {
                    try {
                        fetch(c, ch, day);
                    } catch (Exception e) {
                        // 单个台失败就当它没节目单，别影响别的台
                        BUSY.remove(ch + "|" + day);
                    }
                }
                if (done != null) {
                    if (c instanceof android.app.Activity) {
                        ((android.app.Activity) c).runOnUiThread(done);
                    } else {
                        done.run();
                    }
                }
            }
        });
    }

    /** 当天节目表；内存 → 磁盘，都没有返回 null（主线程可调）。 */
    public static List<String[]> slots(Context c, String name) {
        String ch = chOf(name);
        if (ch == null || c == null) return null;
        String day = DAY.format(new Date());
        String key = ch + "|" + day;
        List<String[]> l = MEM.get(key);
        if (l != null) return l;
        File f = fileOf(c, ch, day);
        if (!f.exists() || f.length() <= 0) return null;
        if (System.currentTimeMillis() - f.lastModified() > TTL) return null;
        try {
            byte[] b = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            int off = 0;
            while (off < b.length) {
                int r = in.read(b, off, b.length - off);
                if (r <= 0) break;
                off += r;
            }
            in.close();
            l = parse(new String(b, 0, off, "UTF-8"));
            if (l != null && !l.isEmpty()) {
                MEM.put(key, l);
                return l;
            }
        } catch (Exception e) {
            // 缓存坏了就当没有，下次重新拉
        }
        return null;
    }

    private static void fetch(Context c, String ch, String day) throws Exception {
        String key = ch + "|" + day;
        File f = fileOf(c, ch, day);
        HttpURLConnection conn = null;
        try {
            URL u = new URL(API + android.net.Uri.encode(ch) + "&date=" + day);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Qingbo/3.0");
            conn.setRequestProperty("Accept", "application/json");
            InputStream is = conn.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = is.read(buf)) > 0) bo.write(buf, 0, r);
            is.close();
            String js = bo.toString("UTF-8");
            List<String[]> l = parse(js);
            if (l == null || l.isEmpty()) return;
            MEM.put(key, l);
            try {
                FileOutputStream fo = new FileOutputStream(f);
                fo.write(js.getBytes("UTF-8"));
                fo.close();
            } catch (Exception e) {
                // 写不进磁盘也能用，内存里已经有
            }
        } finally {
            if (conn != null) conn.disconnect();
            BUSY.remove(key);
        }
    }

    /** 解析 51zmt 的 JSON：epg_data 里是 start / end / title。 */
    private static List<String[]> parse(String js) {
        if (js == null) return null;
        int a = js.indexOf('{');
        int b = js.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        try {
            JSONObject root = new JSONObject(js.substring(a, b + 1));
            JSONArray arr = root.optJSONArray("epg_data");
            if (arr == null) return null;
            List<String[]> out = new ArrayList<String[]>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String st = o.optString("start", "");
                String en = o.optString("end", "");
                String t = o.optString("title", "");
                if (st.length() < 4 || en.length() < 4 || t.isEmpty()) continue;
                out.add(new String[]{t, st, en});
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** 节目名去掉 51zmt 自带的「--免费使用」等尾巴，给 UI 直接用。 */
    public static String plain(String t) {
        return clean(t);
    }

    private static String clean(String t) {
        if (t == null) return "";
        String s = t.replace(" --免费使用", "").replace("--免费使用", "").trim();
        int i = s.indexOf(" --");
        if (i > 0) s = s.substring(0, i).trim();
        return s;
    }

    private static File fileOf(Context c, String ch, String day) {
        File dir = new File(c.getCacheDir(), "epg");
        if (!dir.exists()) dir.mkdirs();
        String safe = ch.replace('/', '_').replace('|', '_').replace(':', '_');
        return new File(dir, safe + "_" + day + ".json");
    }

    private static int nowMin() {
        String s = HM.format(new Date());
        return min(s);
    }

    private static int min(String hhmm) {
        if (hhmm == null || hhmm.length() < 4) return 0;
        try {
            int h = Integer.parseInt(hhmm.substring(0, 2));
            int m = Integer.parseInt(hhmm.substring(3, 5));
            return h * 60 + m;
        } catch (Exception e) {
            return 0;
        }
    }
}
