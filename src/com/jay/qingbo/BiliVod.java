package com.jay.qingbo;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * B 站「视频」（点播，不是直播）：只读公开接口，不带登录态。
 *
 * 取的是官方那套排行榜当首页流（跟官方 App 顶部分区 tab 一一对应），
 * 播放走 x/player/playurl 的 html5 版，拿到的是 mp4，播放时带上 Referer 就够，
 * 不需要 Cookie、不需要签名 —— 实测 200，可 Range 拖动。
 */
public final class BiliVod {

    public static final String REF = "https://www.bilibili.com/";
    public static final String ORIGIN = "https://www.bilibili.com";
    /** 官方 App 顶部那排分区 tab 的同款顺序，只留能出片的。 */
    public static final String[][] TABS = {
            {"推荐", ""}, {"全站", "0"}, {"影视", "181"}, {"动画", "1"}, {"音乐", "3"},
            {"游戏", "4"}, {"知识", "36"}, {"科技", "188"}, {"生活", "160"},
            {"美食", "211"}, {"体育", "234"}, {"鬼畜", "119"}
    };

    public static final class Video {
        public String bvid = "", title = "", pic = "", up = "", pub = "";
        public long play = 0, danmaku = 0;
        public int dur = 0;
    }

    public static final class Part {
        public String title = "";
        /** cid 会超过 int 上限（例如 44922438277），必须用 long，否则拼进 URL 就是错号 → -404。 */
        public long cid = 0;
        public long dur = 0;
    }

    private static final long TTL = 15L * 60L * 1000L;
    private static final Map<String, List<Video>> CACHE = new LinkedHashMap<String, List<Video>>();
    private static final Map<String, Long> AT = new LinkedHashMap<String, Long>();
    private static volatile String lastError = null;

    private BiliVod() {
    }

    public static String lastError() {
        return lastError;
    }

    /** 缓存里现成的（没缓存或过期返回 null），给界面做同步渲染用。 */
    public static List<Video> cached(String rid) {
        synchronized (CACHE) {
            Long at = AT.get(rid);
            if (at == null || System.currentTimeMillis() - at >= TTL) return null;
            List<Video> hit = CACHE.get(rid);
            return hit == null || hit.isEmpty() ? null : hit;
        }
    }

    /** 分区名 → rid。 */
    public static String ridOf(String name) {
        for (String[] t : TABS) if (t[0].equals(name)) return t[1];
        return "0";
    }

    /** 取某个分区的榜单；命中缓存就直接给，避免来回切 tab 重复请求。 */
    public static List<Video> videos(Context c, String rid) {
        if (rid == null || rid.isEmpty()) return rcmd(20);
        synchronized (CACHE) {
            Long at = AT.get(rid);
            if (at != null && System.currentTimeMillis() - at < TTL) {
                List<Video> hit = CACHE.get(rid);
                if (hit != null && !hit.isEmpty()) return hit;
            }
        }
        List<Video> out = new ArrayList<Video>();
        try {
            String body = httpGet("https://api.bilibili.com/x/web-interface/ranking/v2?rid="
                    + rid + "&type=all", 12000);
            JSONObject o = new JSONObject(body);
            if (o.optInt("code", -1) != 0) throw new IllegalStateException("接口返回 " + o.optInt("code"));
            JSONArray arr = o.getJSONObject("data").getJSONArray("list");
            for (int i = 0; i < arr.length() && out.size() < 40; i++) {
                JSONObject v = arr.getJSONObject(i);
                Video it = new Video();
                it.bvid = v.optString("bvid");
                it.title = v.optString("title");
                it.pic = v.optString("pic");
                it.dur = v.optInt("duration", 0);
                it.pub = v.optString("pubdate");
                JSONObject own = v.optJSONObject("owner");
                if (own != null) it.up = own.optString("name");
                JSONObject st = v.optJSONObject("stat");
                if (st != null) {
                    it.play = st.optLong("view", 0);
                    it.danmaku = st.optLong("danmaku", 0);
                }
                if (it.bvid.isEmpty() || it.title.isEmpty()) continue;
                out.add(it);
            }
            if (out.isEmpty()) throw new IllegalStateException("这个分区暂时没有片子");
            lastError = null;
            synchronized (CACHE) {
                CACHE.put(rid, out);
                AT.put(rid, System.currentTimeMillis());
            }
        } catch (Throwable e) {
            lastError = "B 站视频拉取失败：" + msg(e);
        }
        return out;
    }

    /**
     * 官方首页「推荐」流：x/web-interface/wbi/index/top/feed/rcmd，不带签名也能返回 code:0。
     * 这个接口每次给的是新的一批（不是页码），所以「加载更多」= 再拉一批 + 按 bvid 去重。
     */
    public static List<Video> rcmd(int ps) {
        List<Video> out = new ArrayList<Video>();
        try {
            String body = httpGet("https://api.bilibili.com/x/web-interface/wbi/index/top/feed/rcmd"
                    + "?ps=" + ps + "&fresh_type=3", 12000);
            JSONObject o = new JSONObject(body);
            if (o.optInt("code", -1) != 0) throw new IllegalStateException("接口返回 " + o.optInt("code"));
            JSONArray arr = o.getJSONObject("data").optJSONArray("item");
            if (arr == null) throw new IllegalStateException("推荐流是空的");
            for (int i = 0; i < arr.length() && out.size() < ps; i++) {
                JSONObject v = arr.getJSONObject(i);
                if (!"av".equals(v.optString("goto"))) continue;
                Video it = new Video();
                it.bvid = v.optString("bvid");
                it.title = v.optString("title");
                it.pic = v.optString("pic");
                it.dur = v.optInt("duration", 0);
                JSONObject own = v.optJSONObject("owner");
                if (own != null) it.up = own.optString("name");
                JSONObject st = v.optJSONObject("stat");
                if (st != null) {
                    it.play = st.optLong("view", 0);
                    it.danmaku = st.optLong("danmaku", 0);
                }
                if (it.bvid.isEmpty() || it.title.isEmpty()) continue;
                out.add(it);
            }
            lastError = null;
        } catch (Throwable e) {
            lastError = "B 站推荐流拉取失败：" + msg(e);
        }
        return out;
    }

    /** 一部片子有哪些分 P（官方详情页那排选集）。 */
    public static List<Part> parts(String bvid) {
        List<Part> out = new ArrayList<Part>();
        try {
            String body = httpGet("https://api.bilibili.com/x/web-interface/view?bvid=" + bvid, 12000);
            JSONObject o = new JSONObject(body);
            if (o.optInt("code", -1) != 0) throw new IllegalStateException("接口返回 " + o.optInt("code"));
            JSONArray ps = o.getJSONObject("data").getJSONArray("pages");
            for (int i = 0; i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                Part pt = new Part();
                pt.cid = p.optLong("cid", 0);
                pt.title = p.optString("part");
                pt.dur = p.optLong("duration", 0);
                if (pt.cid != 0) out.add(pt);
            }
        } catch (Throwable e) {
            lastError = "取分 P 失败：" + msg(e);
        }
        return out;
    }

    /**
     * 真实播放地址：html5 版给的是 mp4，可直接拖；qn=64 是 720P 档，服务端按账号降级。
     * 三档依次试：先 html5 高清，再 html5 流畅，最后 pc 版（部分片 html5 会被判 -404）。
     */
    public static String playUrl(String bvid, long cid) {
        String[] qs = {
                "bvid=" + bvid + "&cid=" + cid + "&qn=64&platform=html5&high_quality=1",
                "bvid=" + bvid + "&cid=" + cid + "&qn=32&platform=html5",
                "bvid=" + bvid + "&cid=" + cid + "&qn=64&fnval=0&fnver=0&fourk=0&otype=json&platform=pc"
        };
        String[] tag = {"html5-720", "html5-流畅", "pc-720"};
        for (int i = 0; i < qs.length; i++) {
            try {
                String body = httpGet("https://api.bilibili.com/x/player/playurl?" + qs[i], 15000);
                JSONObject o = new JSONObject(body);
                int code = o.optInt("code", -1);
                if (code != 0) {
                    lastError = "接口返回 " + code + "（" + o.optString("message") + "）";
                    continue;
                }
                JSONObject d = o.getJSONObject("data");
                JSONArray durl = d.optJSONArray("durl");
                if (durl != null && durl.length() > 0) {
                    String u = durl.getJSONObject(0).optString("url");
                    if (u != null && !u.isEmpty()) return u;
                }
                JSONObject dash = d.optJSONObject("dash");
                if (dash != null && dash.optJSONArray("video") != null
                        && dash.optJSONArray("video").length() > 0) {
                    String u = dash.optJSONArray("video").getJSONObject(0).optString("baseUrl");
                    if (u != null && !u.isEmpty()) return u;
                }
                lastError = "接口没给地址（" + tag[i] + "）";
            } catch (Throwable e) {
                lastError = "取播放地址失败：" + msg(e);
            }
        }
        return null;
    }

    public static String dur(long sec) {
        if (sec <= 0) return "";
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return h + ":" + two(m) + ":" + two(s);
        return m + ":" + two(s);
    }

    public static String hot(long n) {
        if (n >= 100000000L) return (n / 10000000L / 10.0) + "亿";
        if (n >= 10000L) return (n / 1000L / 10.0) + "万";
        return String.valueOf(n);
    }

    private static String two(long v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    private static String msg(Throwable e) {
        String s = e.getMessage();
        return s == null || s.isEmpty() ? e.getClass().getSimpleName() : s;
    }

    private static String httpGet(String url, int timeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            // B 站接口按 IP 地域判权（海外/代理出口会给 -404 啥都木有），所以这里一律直连，
            // 不跟随「线路」里的代理设置。
            conn = (HttpURLConnection) u.openConnection(java.net.Proxy.NO_PROXY);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", Net.UA);
            conn.setRequestProperty("Referer", REF);
            conn.setRequestProperty("Origin", ORIGIN);
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            int code = conn.getResponseCode();
            if (code / 100 != 2) throw new IllegalStateException("HTTP " + code);
            InputStream in = conn.getInputStream();
            if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) in = new GZIPInputStream(in);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                total += n;
                if (total > 4 * 1024 * 1024) break;
            }
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
