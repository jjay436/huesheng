package com.jay.qingbo;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * B 站直播（公开直播间，不登录）。
 *
 * 只干三件事：
 * 1. 拉分区表（parent_area_id -> 名字），名字全用接口给的，不写死；
 * 2. 按分区拉在线房间（按人气排），每个分区一页；
 * 3. 按 roomId 换一条能播的地址（hls/ts 优先，其次 fmp4，最后 flv）。
 *
 * 注意两点：
 * - 播放地址带 expires，约 6 小时就失效，所以地址不落盘，播放失败按 roomId 重取；
 * - 直链防盗链卡 UA（不带浏览器 UA 直接 403），所以请求头统一带 UA + Referer。
 */
public final class Bili {

    public static final String REF = "https://live.bilibili.com/";
    public static final String ORIGIN = "https://live.bilibili.com";

    private static final String API = "https://api.live.bilibili.com";
    /** 进程内固定的一枚 buvid3：接口对"完全没 cookie"的请求风控更凶。 */
    private static final String COOKIE = "buvid3="
            + java.util.UUID.randomUUID().toString().replace("-", "").toUpperCase() + "infoc";
    private static final String CACHE = "bili.cache";
    private static final long TTL = 20L * 60L * 1000L;
    /** 主分区最多拉几个：太多会把直播宫格堆成一大坨，也容易被风控。 */
    private static final int MAX_AREA = 8;
    private static final int PER_AREA = 30;

    public static final class Area {
        public final int id;
        public final String name;

        Area(int id, String name) {
            this.id = id;
            this.name = (name == null || name.trim().isEmpty()) ? "B站" : name.trim();
        }
    }

    public static final class Room {
        public final int roomId;
        public final String title;
        public final String uname;
        public final String cover;
        public final String sub;
        public final String area;

        Room(int roomId, String title, String uname, String cover, String sub, String area) {
            this.roomId = roomId;
            this.title = title == null ? "" : title.trim();
            this.uname = uname == null ? "" : uname.trim();
            this.cover = cover == null ? "" : cover.trim();
            this.sub = sub == null ? "" : sub.trim();
            this.area = area == null ? "" : area.trim();
        }

        /** 台标下那行字：主播名优先，没有就用房间标题。 */
        public String label() {
            if (!uname.isEmpty()) return uname;
            return title;
        }
    }

    private static final Object LOCK = new Object();
    private static final List<Area> AREAS = new ArrayList<Area>();
    private static final Map<Integer, List<Room>> ROOMS = new LinkedHashMap<Integer, List<Room>>();
    private static volatile long at = 0L;
    private static volatile String lastError = null;

    private Bili() {
    }

    // ---------------- 对外 ----------------

    public static boolean ready() {
        synchronized (LOCK) {
            return !ROOMS.isEmpty();
        }
    }

    public static String lastError() {
        return lastError;
    }

    public static List<Area> areas() {
        synchronized (LOCK) {
            return new ArrayList<Area>(AREAS);
        }
    }

    /** 按分区顺序拍平的房间表；分区名跟着一起给，UI 用来做分组。 */
    public static Map<Integer, List<Room>> rooms() {
        synchronized (LOCK) {
            Map<Integer, List<Room>> out = new LinkedHashMap<Integer, List<Room>>();
            for (Map.Entry<Integer, List<Room>> e : ROOMS.entrySet()) {
                out.put(e.getKey(), new ArrayList<Room>(e.getValue()));
            }
            return out;
        }
    }

    public static String areaName(int id) {
        synchronized (LOCK) {
            for (Area a : AREAS) {
                if (a.id == id) return a.name;
            }
        }
        return "B站";
    }

    public static int count() {
        synchronized (LOCK) {
            int n = 0;
            for (List<Room> v : ROOMS.values()) n += v.size();
            return n;
        }
    }

    public static void loadIfNeeded(Context c, Runnable done) {
        if (ready() && System.currentTimeMillis() - at < TTL) {
            if (done != null) done.run();
            return;
        }
        load(c, done);
    }

    public static void load(final Context c, final Runnable done) {
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                if (!ready()) readCache(app);
                refresh(app, !ready());
            } catch (Throwable t) {
                Log.w("qingbo", "bili load fail " + t);
            }
            if (done != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(done);
            }
        }).start();
    }

    // ---------------- 拉数据 ----------------

    private static void refresh(Context c, boolean firstTime) {
        if (AREAS.isEmpty()) fetchAreas();
        List<Area> use = new ArrayList<Area>();
        synchronized (LOCK) {
            for (Area a : AREAS) {
                if (use.size() >= MAX_AREA) break;
                use.add(a);
            }
        }
        if (use.isEmpty()) {
            lastError = "B 站分区拉不到（检查网络或代理）";
            return;
        }

        final Map<Integer, List<Room>> got =
                Collections.synchronizedMap(new LinkedHashMap<Integer, List<Room>>());
        final CountDownLatch latch = new CountDownLatch(use.size());
        for (final Area a : use) {
            new Thread(() -> {
                try {
                    List<Room> one = fetchRooms(a.id);
                    if (!one.isEmpty()) got.put(a.id, one);
                } catch (Throwable t) {
                    Log.w("qingbo", "bili rooms fail " + a.id + " / " + t);
                } finally {
                    latch.countDown();
                }
            }).start();
        }
        try {
            latch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }

        if (got.isEmpty()) {
            lastError = "B 站直播间拉不到（检查网络或代理）";
            return;
        }
        synchronized (LOCK) {
            ROOMS.clear();
            ROOMS.putAll(got);
            at = System.currentTimeMillis();
        }
        lastError = null;
        writeCache(c);
        Log.i("qingbo", "bili rooms=" + count() + " areas=" + got.size());
    }

    private static void fetchAreas() {
        try {
            String body = httpGet(API + "/room/v1/Area/getList?need_web_tid=true", 8000);
            JSONObject o = new JSONObject(body);
            if (o.optInt("code", -1) != 0) return;
            JSONArray arr = o.optJSONArray("data");
            if (arr == null) return;
            List<Area> out = new ArrayList<Area>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null) continue;
                int id = a.optInt("id", 0);
                String nm = a.optString("name", "");
                if (id > 0 && !nm.trim().isEmpty()) out.add(new Area(id, nm));
            }
            if (out.isEmpty()) return;
            synchronized (LOCK) {
                AREAS.clear();
                AREAS.addAll(out);
            }
        } catch (Throwable t) {
            Log.w("qingbo", "bili area list fail " + t);
        }
    }

    private static List<Room> fetchRooms(int pid) throws Exception {
        String u = API + "/room/v1/area/getRoomList?platform=web&parent_area_id=" + pid
                + "&area_id=0&sort_type=online&page_no=1&page_size=" + PER_AREA;
        String body = httpGet(u, 8000);
        List<Room> out = new ArrayList<Room>();
        JSONObject o = new JSONObject(body);
        if (o.optInt("code", -1) != 0) return out;
        JSONArray arr = o.optJSONArray("data");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject r = arr.optJSONObject(i);
            if (r == null) continue;
            int rid = r.optInt("roomid", 0);
            if (rid <= 0) continue;
            String title = r.optString("title", "");
            String uname = r.optString("uname", "");
            String cover = r.optString("cover", "");
            if (cover.isEmpty()) cover = r.optString("user_cover", "");
            String area = r.optString("parent_name", "");
            if (area.isEmpty()) area = r.optString("area_name", "");
            out.add(new Room(rid, title, uname, cover, hot(r.optLong("online", 0)), area));
        }
        return out;
    }

    /** 直播间地址：v2 接口给 hls/ts（ExoPlayer 最稳）；v2 不给就退老接口拿 flv。 */
    public static String playUrl(int roomId) {
        String u = playUrlV2(roomId);
        if (u != null && !u.isEmpty()) return u;
        String f = playUrlV1(roomId);
        if (f != null && !f.isEmpty()) return f;
        Log.w("qingbo", "bili playUrl give up room=" + roomId);
        return null;
    }

    private static String playUrlV2(int roomId) {
        try {
            String u = API + "/xlive/web-room/v2/index/getRoomPlayInfo?room_id=" + roomId
                    + "&protocol=0,1&format=0,1,2&codec=0,1&qn=10000&platform=web&ptype=8";
            JSONObject o = new JSONObject(httpGet(u, 8000));
            int code = o.optInt("code", -1);
            if (code != 0) {
                Log.w("qingbo", "bili v2 code=" + code + " msg=" + o.optString("message", "")
                        + " room=" + roomId);
                return null;
            }
            JSONObject d = o.optJSONObject("data");
            JSONObject pi = d == null ? null : d.optJSONObject("playurl_info");
            JSONObject pu = pi == null ? null : pi.optJSONObject("playurl");
            JSONArray streams = pu == null ? null : pu.optJSONArray("stream");
            if (streams == null) {
                Log.w("qingbo", "bili v2 no stream room=" + roomId
                        + " live=" + (d == null ? "?" : d.optInt("live_status", -1)));
                return null;
            }

            String url = pick(streams, "http_hls", "ts", "avc");
            if (url == null) url = pick(streams, "http_hls", "fmp4", "avc");
            if (url == null) url = pick(streams, "http_stream", "flv", "avc");
            if (url == null) url = pick(streams, "http_hls", "ts", "hevc");
            if (url == null) Log.w("qingbo", "bili v2 no usable codec room=" + roomId);
            return url;
        } catch (Throwable t) {
            Log.w("qingbo", "bili v2 fail " + roomId + " / " + t);
            return null;
        }
    }

    /** 老接口：给的是 flv 直链（ExoPlayer 走 Progressive 也能播），当作兜底。 */
    private static String playUrlV1(int roomId) {
        try {
            String u = API + "/room/v1/Room/playUrl?cid=" + roomId + "&quality=4&platform=web";
            JSONObject o = new JSONObject(httpGet(u, 8000));
            int code = o.optInt("code", -1);
            if (code != 0) {
                Log.w("qingbo", "bili v1 code=" + code + " msg=" + o.optString("message", "")
                        + " room=" + roomId);
                return null;
            }
            JSONObject d = o.optJSONObject("data");
            JSONArray durl = d == null ? null : d.optJSONArray("durl");
            if (durl == null || durl.length() == 0) return null;
            JSONObject d0 = durl.optJSONObject(0);
            String url = d0 == null ? "" : d0.optString("url", "");
            if (!url.startsWith("http")) return null;
            Log.i("qingbo", "bili v1 flv room=" + roomId);
            return url;
        } catch (Throwable t) {
            Log.w("qingbo", "bili v1 fail " + roomId + " / " + t);
            return null;
        }
    }

    private static String pick(JSONArray streams, String proto, String format, String codec) {
        for (int i = 0; i < streams.length(); i++) {
            JSONObject s = streams.optJSONObject(i);
            if (s == null || !proto.equals(s.optString("protocol_name", ""))) continue;
            JSONArray fmts = s.optJSONArray("format");
            if (fmts == null) continue;
            for (int j = 0; j < fmts.length(); j++) {
                JSONObject f = fmts.optJSONObject(j);
                if (f == null || !format.equals(f.optString("format_name", ""))) continue;
                JSONArray codecs = f.optJSONArray("codec");
                if (codecs == null) continue;
                for (int k = 0; k < codecs.length(); k++) {
                    JSONObject c = codecs.optJSONObject(k);
                    if (c == null || !codec.equals(c.optString("codec_name", ""))) continue;
                    String base = c.optString("base_url", "");
                    if (base.isEmpty()) continue;
                    JSONArray ui = c.optJSONArray("url_info");
                    if (ui == null || ui.length() == 0) continue;
                    JSONObject u0 = ui.optJSONObject(0);
                    if (u0 == null) continue;
                    String full = u0.optString("host", "") + base + u0.optString("extra", "");
                    if (full.startsWith("http")) return full;
                }
            }
        }
        return null;
    }

    private static String hot(long n) {
        if (n <= 0) return "";
        if (n < 10000) return String.valueOf(n);
        return String.format(Locale.US, "%.1f万", n / 10000.0);
    }

    // ---------------- 缓存 ----------------

    private static void writeCache(Context c) {
        synchronized (LOCK) {
            try {
                File f = new File(c.getFilesDir(), CACHE);
                OutputStream os = new FileOutputStream(f);
                StringBuilder sb = new StringBuilder();
                sb.append("#").append(at).append('\n');
                for (Area a : AREAS) {
                    sb.append('A').append('\t').append(a.id).append('\t').append(esc(a.name)).append('\n');
                }
                for (Map.Entry<Integer, List<Room>> e : ROOMS.entrySet()) {
                    for (Room r : e.getValue()) {
                        sb.append('R').append('\t').append(r.roomId).append('\t').append(e.getKey()).append('\t')
                                .append(esc(r.uname)).append('\t').append(esc(r.title)).append('\t')
                                .append(esc(r.sub)).append('\t').append(esc(r.cover)).append('\t')
                                .append(esc(r.area)).append('\n');
                    }
                }
                os.write(sb.toString().getBytes("UTF-8"));
                os.close();
            } catch (Throwable t) {
                Log.w("qingbo", "bili cache write fail " + t);
            }
        }
    }

    private static void readCache(Context c) {
        BufferedReader r = null;
        try {
            File f = new File(c.getFilesDir(), CACHE);
            if (!f.exists()) return;
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String first = r.readLine();
            if (first == null || !first.startsWith("#")) return;
            long ts = 0L;
            try {
                ts = Long.parseLong(first.substring(1));
            } catch (Throwable ignore) {
            }
            List<Area> areas = new ArrayList<Area>();
            Map<Integer, List<Room>> rooms = new LinkedHashMap<Integer, List<Room>>();
            String ln;
            while ((ln = r.readLine()) != null) {
                String[] p = ln.split("\t", -1);
                if (p.length < 3) continue;
                if ("A".equals(p[0])) {
                    int id = 0;
                    try {
                        id = Integer.parseInt(p[1]);
                    } catch (Throwable ignore) {
                    }
                    if (id > 0) areas.add(new Area(id, p[2]));
                } else if ("R".equals(p[0]) && p.length >= 8) {
                    int rid = 0, pid = 0;
                    try {
                        rid = Integer.parseInt(p[1]);
                        pid = Integer.parseInt(p[2]);
                    } catch (Throwable ignore) {
                    }
                    if (rid <= 0 || pid <= 0) continue;
                    List<Room> v = rooms.get(pid);
                    if (v == null) {
                        v = new ArrayList<Room>();
                        rooms.put(pid, v);
                    }
                    v.add(new Room(rid, p[4], p[3], p[6], p[5], p[7]));
                }
            }
            if (rooms.isEmpty()) return;
            synchronized (LOCK) {
                if (!areas.isEmpty()) {
                    AREAS.clear();
                    AREAS.addAll(areas);
                }
                ROOMS.clear();
                ROOMS.putAll(rooms);
                at = ts;
            }
        } catch (Throwable t) {
            Log.w("qingbo", "bili cache read fail " + t);
        } finally {
            try {
                if (r != null) r.close();
            } catch (Throwable ignore) {
            }
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\t", " ").replace("\n", " ").replace("\r", " ");
    }

    // ---------------- 网络 ----------------

    private static String httpGet(String url, int timeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            Proxy p = Net.proxyOrNull();
            conn = p == null ? (HttpURLConnection) u.openConnection() : (HttpURLConnection) u.openConnection(p);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", Net.UA);
            conn.setRequestProperty("Referer", REF);
            conn.setRequestProperty("Origin", ORIGIN);
            conn.setRequestProperty("Cookie", COOKIE);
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
