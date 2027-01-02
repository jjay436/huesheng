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
 * 爱奇艺「书目」：只读网页版公开列表接口 pcw-api.iqiyi.com/search/recommend/list。
 *
 * 拿得到的是：片名、竖版海报、时长、上映/更新日期、是否 VIP、简介、网页播放地址（v_xxx.html）。
 * 拿不到的是：能长期使用的稳定流地址 —— 爱奇艺点播的 m3u8 分片要 App 侧签名，
 * 整文件 ts 的票据只有几小时时效。所以播放不内嵌网页（网页版只给试看 6 分钟，等于套壳），
 * 改走「抓源直链 → 自家播放器」：外部工具抓到 .ts?key= 后粘进「直链 +」，原生整集播放。
 */
public final class Iqiyi {

    /** 官方网页版那几档频道，channel_id 是接口里的真号，顺序照官方首页来。 */
    public static final String[][] TABS = {
            {"电影", "1"}, {"电视剧", "2"}, {"短剧", "3"}, {"动漫", "4"},
            {"综艺", "6"}, {"少儿", "15"}, {"纪录片", "16"}
    };

    public static final class Item {
        public String name = "", pic = "", dur = "", period = "", desc = "", play = "";
        public boolean vip = false;
        public int episodes = 0;
    }

    private static final long TTL = 30L * 60L * 1000L;
    private static final Map<String, List<Item>> CACHE = new LinkedHashMap<String, List<Item>>();
    private static final Map<String, Long> AT = new LinkedHashMap<String, Long>();
    private static volatile String lastError = null;

    private Iqiyi() {
    }

    public static String lastError() {
        return lastError;
    }

    public static String chOf(String name) {
        for (String[] t : TABS) if (t[0].equals(name)) return t[1];
        return TABS[0][1];
    }

    /** page 从 1 开始；同一页缓存 30 分钟，来回切频道不重复打接口。 */
    public static List<Item> list(Context c, String ch, int page) {
        final String key = ch + "#" + page;
        synchronized (CACHE) {
            Long at = AT.get(key);
            if (at != null && System.currentTimeMillis() - at < TTL) {
                List<Item> hit = CACHE.get(key);
                if (hit != null && !hit.isEmpty()) return hit;
            }
        }
        List<Item> out = new ArrayList<Item>();
        try {
            String body = httpGet("https://pcw-api.iqiyi.com/search/recommend/list?channel_id=" + ch
                    + "&data_type=1&mode=11&page_id=" + page + "&ret_num=24", 15000);
            JSONObject o = new JSONObject(body);
            JSONObject d = o.optJSONObject("data");
            if (d == null) throw new IllegalStateException("接口没给数据");
            JSONArray arr = d.optJSONArray("list");
            if (arr == null) throw new IllegalStateException("列表是空的");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject v = arr.getJSONObject(i);
                Item it = new Item();
                it.name = v.optString("name");
                it.pic = v.optString("imageUrl");
                it.dur = v.optString("duration");
                it.period = v.optString("period");
                it.desc = v.optString("description");
                it.play = v.optString("playUrl");
                it.vip = v.optInt("payMark", 0) > 0;
                it.episodes = v.optInt("videoCount", 0);
                if (it.name.isEmpty()) continue;
                if (it.play.startsWith("http://")) it.play = "https://" + it.play.substring(7);
                out.add(it);
            }
            if (out.isEmpty()) throw new IllegalStateException("这档暂时没有片子");
            lastError = null;
            synchronized (CACHE) {
                CACHE.put(key, out);
                AT.put(key, System.currentTimeMillis());
            }
        } catch (Throwable e) {
            lastError = "爱奇艺拉取失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return out;
    }

    private static String httpGet(String url, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        c.setRequestProperty("User-Agent", Net.UA);
        c.setRequestProperty("Referer", "https://www.iqiyi.com/");
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        c.setRequestProperty("Accept-Encoding", "gzip");
        InputStream in = c.getInputStream();
        if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0 && bo.size() < 4 * 1024 * 1024) bo.write(buf, 0, n);
        in.close();
        c.disconnect();
        return new String(bo.toByteArray(), "UTF-8");
    }
}
