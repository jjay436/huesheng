package com.jay.qingbo;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 直播源：拉多条 m3u、解析、合并去重、断源自动切备用。
 *
 * 设计口径：
 * - 内置源只放"公开维护、能在手机网络直连"的 m3u 地址，失效不影响 App 启动（有缓存兜底）。
 * - 同一频道在多个源里出现时，不合并成一个，而是按出现顺序记成一串备用地址；
 *   播放页播不动就自动下一条，用户感觉不到"换台失败"。
 * - IPv6 字面量地址在本机没有公网 IPv6 时直接丢弃，避免列表里一半频道点了没反应。
 */
public final class Live {

    /** 一个直播频道。m3u 频道 url 就是直链；B 站频道 url 为空，点开时才按 roomId 换地址。 */
    public static final class Ch {
        public final String name;
        public final String group;
        public final String url;
        public final String logo;
        /** m3u / bili */
        public final String kind;
        public final int roomId;
        /** 台标上那撮小字（B 站在线人气），电视台为空。 */
        public final String sub;

        public Ch(String name, String group, String url, String logo) {
            this(name, group, url, logo, "m3u", 0, "");
        }

        public Ch(String name, String group, String url, String logo,
                  String kind, int roomId, String sub) {
            this.name = name == null ? "" : name.trim();
            this.group = group == null ? "其它" : group.trim();
            this.url = url == null ? "" : url.trim();
            this.logo = logo == null ? "" : logo.trim();
            this.kind = kind == null ? "m3u" : kind;
            this.roomId = roomId;
            this.sub = sub == null ? "" : sub.trim();
        }

        public boolean bili() {
            return "bili".equals(kind);
        }

        /** 跨源合并用的 key：B 站按 roomId 唯一，绝不跟同名电视台并到一起。 */
        public String key() {
            return bili() ? "BILI:" + roomId : normKey(name);
        }
    }

    /**
     * 内置源：GitHub raw 在国内手机网络基本连不上（443 直接超时，ICMP 却能通），
     * 所以同一份 m3u 按"先快后慢"排几路镜像，能拿到哪条算哪条；末尾留原址兜底（挂代理时可用）。
     */
    public static final String[] BUILTIN = {
            "https://cdn.jsdelivr.net/gh/vbskycn/iptv@master/tv/iptv4.m3u",
            "https://gh-proxy.com/https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u",
            "https://ghproxy.net/https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u",
            "https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u",
            "https://cdn.jsdelivr.net/gh/fanmingming/live@main/tv/m3u/ipv6.m3u"
    };

    /**
     * 平台类「一起看」轮播源：虎牙 / 斗鱼把一批电影、剧集、动漫做成 24 小时轮播台。
     * 这两个文件每条都是 302 跳转地址（跟到底就是 flv/hls 直播流），ExoPlayer 能直接跟。
     * 只取 group-title=「一起看」的那些，各留 PLATFORM_KEEP 条，避免一次塞进来上千个。
     */
    private static final String[] PLATFORM = {
            "https://peterhchina.github.io/iptv/huyayqk.m3u",
            "https://peterhchina.github.io/iptv/douyuyqk.m3u"
    };
    private static final int PLATFORM_KEEP = 12;

    private static final String CACHE = "live_source.cache";
    private static final long TTL = 6L * 60L * 60L * 1000L;
    private static final String[] GROUP_ORDER = {
            "央视频道", "卫视频道", "地方频道", "港澳台", "体育", "影视", "纪录", "少儿", "平台", "其它"
    };

    /**
     * 有的源（guovin/iptv-api 之类）会把「更新时间」做成一条频道挂在最前面，名字就是纯时间戳，
     * 不做过滤的话它会冒充电视台混进「其它」组，点开必定播不出来。
     */
    private static final Pattern TS_NAME =
            Pattern.compile("^\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}([ T]\\d{1,2}:\\d{2}(:\\d{2})?)?$");
    /** 元数据型 group-title：更新时间、公告、支持作者、加群之类，整条丢掉。 */
    private static final Pattern META_GROUP = Pattern.compile("更新|公告|作者|二维码|群|订阅");
    /**
     * 省市名：外置清单（guovin 之类的聚合源）里大量「江苏频道 / 上海频道 / 湖州公共」这类地方台，
     * 名字里既没有「地方」也没有「城市」，以前全落进「其它」一桶；这里按省市名兜回「地方频道」。
     * 卫视、港澳台、体育在前面已经判过了，所以不会把「北京卫视」「广东体育」抢过来。
     */
    private static final Pattern REGION = Pattern.compile(
            "北京|上海|天津|重庆|河北|山西|辽宁|吉林|黑龙江|江苏|浙江|安徽|福建|江西|山东|河南|湖北|湖南"
                    + "|广东|广西|海南|四川|贵州|云南|西藏|陕西|甘肃|青海|宁夏|新疆|内蒙古|延边|深圳|广州|珠海"
                    + "|杭州|宁波|温州|南京|苏州|无锡|常州|徐州|南通|扬州|成都|绵阳|宜宾|武汉|宜昌|襄阳|长沙"
                    + "|郑州|洛阳|济南|青岛|烟台|潍坊|临沂|大连|沈阳|鞍山|长春|哈尔滨|大庆|西安|宝鸡|咸阳"
                    + "|合肥|芜湖|福州|厦门|泉州|南昌|赣州|南宁|桂林|柳州|昆明|大理|贵阳|遵义|兰州|太原"
                    + "|石家庄|唐山|保定|呼和浩特|包头|银川|西宁|拉萨|乌鲁木齐|湖州|嘉兴|绍兴|金华|台州"
                    + "|丽水|衢州|舟山|宿迁|淮安|盐城|连云港|泰州|镇江|荥经|西峰|龙游|遂昌|庆元|邢台|黄山");

    private static final Object LOCK = new Object();
    /** m3u 合并出来的电视台。 */
    private static final List<Ch> TV = new ArrayList<Ch>();
    /** B 站直播间，跟在电视台后面。 */
    private static final List<Ch> BLIST = new ArrayList<Ch>();
    private static final Map<String, List<String>> ALTS = new LinkedHashMap<String, List<String>>();
    private static volatile long at = 0L;
    private static volatile String lastError = null;

    private Live() {
    }

    // ---------------- 对外 ----------------

    public static boolean ready() {
        synchronized (LOCK) {
            return !TV.isEmpty();
        }
    }

    /** B 站房间是否已经拉到了（独立于电视台，供首页「B站」分类用）。 */
    public static boolean biliReady() {
        synchronized (LOCK) {
            return !BLIST.isEmpty();
        }
    }

    public static String lastError() {
        return lastError;
    }

    public static List<Ch> channels() {
        synchronized (LOCK) {
            return allLocked();
        }
    }

    public static List<String> groups() {
        List<String> out = new ArrayList<String>();
        synchronized (LOCK) {
            List<Ch> all = new ArrayList<Ch>(TV);
            for (String g : GROUP_ORDER) {
                for (Ch ch : all) {
                    if (g.equals(ch.group)) {
                        out.add(g);
                        break;
                    }
                }
            }
            for (Ch ch : all) {
                if (!out.contains(ch.group)) out.add(ch.group);
            }
        }
        return out;
    }

    public static List<Ch> groupChannels(String group) {
        List<Ch> out = new ArrayList<Ch>();
        synchronized (LOCK) {
            for (Ch ch : TV) {
                if (group == null || group.equals(ch.group)) out.add(ch);
            }
        }
        return out;
    }

    /** B 站分组（按房间表里的分区出现顺序），与电视台分组完全分开。 */
    public static List<String> biliGroups() {
        List<String> out = new ArrayList<String>();
        synchronized (LOCK) {
            for (Ch ch : BLIST) {
                if (!out.contains(ch.group)) out.add(ch.group);
            }
        }
        return out;
    }

    /** 某个 B 站分区里的全部直播间。 */
    public static List<Ch> biliChannels(String group) {
        List<Ch> out = new ArrayList<Ch>();
        synchronized (LOCK) {
            for (Ch ch : BLIST) {
                if (group == null || group.equals(ch.group)) out.add(ch);
            }
        }
        return out;
    }

    /** 电视台在前、B 站分组在后；调用方必须已经持有 LOCK。 */
    private static List<Ch> allLocked() {
        List<Ch> out = new ArrayList<Ch>(TV.size() + BLIST.size());
        out.addAll(TV);
        out.addAll(BLIST);
        return out;
    }

    /**
     * B 站房间表变了就调一次：把直播间拍平成频道，接在电视台后面。
     * 直播间地址带 expires，所以这里只存 roomId，点开时再换地址。
     */
    public static void syncBili() {
        List<Ch> out = new ArrayList<Ch>();
        Map<Integer, List<Bili.Room>> rooms = Bili.rooms();
        for (Map.Entry<Integer, List<Bili.Room>> e : rooms.entrySet()) {
            String g = "B站·" + Bili.areaName(e.getKey());
            List<Bili.Room> v = e.getValue();
            if (v == null) continue;
            for (Bili.Room r : v) {
                String nm = clip(r.label(), 14);
                if (nm.isEmpty()) continue;
                out.add(new Ch(nm, g, "", r.cover, "bili", r.roomId, r.sub));
            }
        }
        synchronized (LOCK) {
            BLIST.clear();
            BLIST.addAll(out);
        }
        Log.i("qingbo", "live bili channels=" + out.size());
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }

    /** 同名频道的全部可用地址，第一条是主地址；主地址坏了按顺序往下试。 */
    public static List<String> altsOf(String name) {
        synchronized (LOCK) {
            List<String> v = ALTS.get(normKey(name));
            return v == null ? new ArrayList<String>() : new ArrayList<String>(v);
        }
    }

    /**
     * 跨源对齐用的归一化 key。
     * 同一家电视台在不同 m3u 里写法差得远（CCTV1 / CCTV-1 / CCTV-1综合 / CCTV-1 高清），
     * 不归一化就会被当成不同频道，所谓"多源备用"也就串不起来。
     */
    public static String normKey(String name) {
        String s = name == null ? "" : name.trim().toUpperCase();
        s = s.replace(" ", "").replace("\u3000", "").replace("-", "").replace("_", "");
        java.util.regex.Matcher m = CCTV.matcher(s);
        if (m.find()) return "CCTV" + m.group(1);
        s = s.replaceAll("(高清|超清|标清|蓝光|高清版|HDR|4K|8K|FHD|HD|SD|IPV6|IPV4)$", "");
        return s;
    }

    private static final java.util.regex.Pattern CCTV =
            java.util.regex.Pattern.compile("CCTV(\\d+\\+?)");

    /** 有缓存且没过期就直接用，过期也先用着，后台再刷。 */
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
                refresh(app);
            } catch (Throwable t) {
                Log.w("qingbo", "live load failed " + t);
            }
            if (done != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(done);
            }
        }).start();
    }

    // ---------------- 探源 ----------------

    /**
     * 「源 +」保存前先探一次：能解析出几台就返回几台，取不到返回 -1（原因写进 msg[0]）。
     * 只做一次普通 GET + 解析，不写缓存、不动现有列表。
     */
    public static int probe(String url, String[] msg) {
        try {
            String body = httpGet(url, 12000);
            List<Ch> one = parse(body, hasIPv6());
            if (msg != null && msg.length > 0) msg[0] = null;
            return one.size();
        } catch (Throwable t) {
            if (msg != null && msg.length > 0) {
                String s = t.getMessage();
                msg[0] = s == null || s.isEmpty() ? t.getClass().getSimpleName() : s;
            }
            Log.w("qingbo", "live probe fail " + url + " / " + t);
            return -1;
        }
    }

    // ---------------- 可用性 ----------------

    /**
     * 播不出来的台：某个频道在本机把全部备用地址都试过还是失败，就记一笔，列表里标「播不了」。
     * 24 小时后自动过期重试（源站修好了还能自己恢复）；播成功一次就立刻清掉。
     */
    private static final String BAD_KEY = "liveBad";
    private static final long BAD_TTL = 24L * 60L * 60L * 1000L;
    private static final Map<String, Long> BAD = new LinkedHashMap<String, Long>();
    private static volatile boolean badLoaded = false;

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("qingbo", Context.MODE_PRIVATE);
    }

    private static void loadBad(Context c) {
        if (badLoaded || c == null) return;
        badLoaded = true;
        try {
            String s = sp(c).getString(BAD_KEY, "");
            if (s == null || s.isEmpty()) return;
            for (String ln : s.split("\n")) {
                int i = ln.lastIndexOf('\t');
                if (i <= 0) continue;
                try {
                    BAD.put(ln.substring(0, i), Long.parseLong(ln.substring(i + 1)));
                } catch (Throwable ignore) {
                }
            }
        } catch (Throwable t) {
            Log.w("qingbo", "liveBad load fail " + t);
        }
    }

    private static void saveBad(Context c) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Long> e : BAD.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('\t').append(e.getValue());
        }
        try {
            sp(c).edit().putString(BAD_KEY, sb.toString()).apply();
        } catch (Throwable t) {
            Log.w("qingbo", "liveBad save fail " + t);
        }
    }

    public static boolean isBad(Context c, String name) {
        if (name == null || name.isEmpty()) return false;
        loadBad(c);
        String k = normKey(name);
        Long at = BAD.get(k);
        if (at == null) return false;
        if (System.currentTimeMillis() - at > BAD_TTL) {
            BAD.remove(k);
            saveBad(c);
            return false;
        }
        return true;
    }

    public static void markBad(Context c, String name) {
        if (c == null || name == null || name.isEmpty()) return;
        loadBad(c);
        BAD.put(normKey(name), System.currentTimeMillis());
        saveBad(c);
        Log.i("qingbo", "live bad mark " + name);
    }

    public static void clearBad(Context c, String name) {
        if (c == null || name == null || name.isEmpty()) return;
        loadBad(c);
        if (BAD.remove(normKey(name)) != null) {
            saveBad(c);
            Log.i("qingbo", "live bad clear " + name);
        }
    }

    /**
     * 探一条流地址是否活着：先 HEAD（最省流量），有的流服务器不认 HEAD（405/501）就用 GET 只读开头一段。
     * 返回 1 表示这条地址能取到内容。
     */
    public static int ping(String url) {
        if (url == null || url.isEmpty()) return 0;
        int head = pingReq(url, true);
        if (head > 0) return 1;
        if (head == -2) return 1;      // 2xx/3xx 但没内容（HEAD 正常返回）
        return pingReq(url, false) > 0 ? 1 : 0;
    }

    /** 返回 1=有响应体、-2=响应正常但无 body、0=失败。 */
    private static int pingReq(String url, boolean head) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            Proxy p = Net.proxyOrNull();
            conn = p == null ? (HttpURLConnection) u.openConnection() : (HttpURLConnection) u.openConnection(p);
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(3500);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod(head ? "HEAD" : "GET");
            conn.setRequestProperty("User-Agent", Net.UA);
            int code = conn.getResponseCode();
            if (code / 100 == 2 || code / 100 == 3) {
                if (head) return -2;
                java.io.InputStream in = conn.getInputStream();
                byte[] buf = new byte[64];
                int n = in.read(buf);
                in.close();
                return n > 0 ? 1 : -2;
            }
            if (head && (code == 405 || code == 501 || code == 403)) return 0;   // 交给 GET 再试
            return 0;
        } catch (Throwable t) {
            return 0;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    // ---------------- 拉源 ----------------

    private static void refresh(Context c) {
        List<String> src = new ArrayList<String>();
        for (String s : BUILTIN) src.add(s);
        for (String s : Prefs.liveSources(c)) {
            if (s != null && !s.trim().isEmpty() && !src.contains(s.trim())) src.add(s.trim());
        }

        final boolean v6 = hasIPv6();
        final List<List<Ch>> parts = Collections.synchronizedList(new ArrayList<List<Ch>>());
        final List<Ch> plat = Collections.synchronizedList(new ArrayList<Ch>());
        final CountDownLatch latch = new CountDownLatch(src.size() + PLATFORM.length);
        // 平台类「一起看」源跟电视台同一批并发去拉，单独归到「平台」组，不混进电视台那 9 组
        for (final String s : PLATFORM) {
            new Thread(() -> {
                try {
                    String body = httpGet(s, 15000);
                    plat.addAll(parsePlatform(body));
                } catch (Throwable t) {
                    Log.w("qingbo", "live plat fail " + s + " / " + t);
                } finally {
                    latch.countDown();
                }
            }).start();
        }
        for (final String s : src) {
            new Thread(() -> {
                try {
                    String body = httpGet(s, 15000);
                    List<Ch> one = parse(body, v6);
                    if (!one.isEmpty()) parts.add(one);
                } catch (Throwable t) {
                    Log.w("qingbo", "live src fail " + s + " / " + t);
                } finally {
                    latch.countDown();
                }
            }).start();
        }
        try {
            latch.await(25, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }

        if (parts.isEmpty() && plat.isEmpty()) {
            lastError = "所有直播源都拉不到（检查网络或代理）";
            return;
        }
        if (!parts.isEmpty()) merge(parts);
        else merge(new ArrayList<List<Ch>>());
        appendPlatform(plat);
        lastError = null;
        writeCache(c);
    }

    /**
     * 解析平台「一起看」源：只要 group-title 是「一起看」的那些，名字前挂平台名，
     * 每个源最多留 PLATFORM_KEEP 条，全部落到「平台」组。
     */
    private static List<Ch> parsePlatform(String body) {
        List<Ch> out = new ArrayList<Ch>();
        if (body == null || body.isEmpty()) return out;
        String[] lines = body.split("\r?\n");
        String meta = null;
        for (int i = 0; i < lines.length && out.size() < PLATFORM_KEEP; i++) {
            String ln = lines[i] == null ? "" : lines[i].trim();
            if (ln.isEmpty()) continue;
            if (ln.startsWith("#EXTINF")) {
                meta = ln;
                continue;
            }
            if (ln.startsWith("#")) continue;
            if (meta == null) continue;
            String url = ln;
            String extinf = meta;
            meta = null;
            if (!(url.startsWith("http://") || url.startsWith("https://"))) continue;
            String g = attr(extinf, "group-title");
            if (g == null || !g.contains("一起看")) continue;
            String name = afterComma(extinf);
            if (name.isEmpty()) name = attr(extinf, "tvg-name");
            if (name.isEmpty()) continue;
            if (TS_NAME.matcher(name).matches()) continue;
            String tag = url.contains("douyu") ? "斗鱼" : (url.contains("huya") ? "虎牙" : "一起看");
            out.add(new Ch(tag + "·" + name, "平台", url, attr(extinf, "tvg-logo")));
        }
        return out;
    }

    /** 把平台频道并进电视台列表末尾（同名去重），分组固定「平台」。 */
    private static void appendPlatform(List<Ch> plat) {
        if (plat == null || plat.isEmpty()) return;
        synchronized (LOCK) {
            Map<String, Ch> seen = new LinkedHashMap<String, Ch>();
            for (Ch ch : TV) seen.put(ch.key(), ch);
            for (Ch ch : plat) {
                String k = ch.key();
                if (k.isEmpty() || seen.containsKey(k)) continue;
                seen.put(k, ch);
                TV.add(ch);
                List<String> a = new ArrayList<String>();
                if (!ch.url.isEmpty()) a.add(ch.url);
                ALTS.put(k, a);
            }
        }
        Log.i("qingbo", "live platform added=" + plat.size());
    }

    /** 解析 m3u：只认 http/https，rtp/rtmp/udp 这类内网组播地址手机播不了。 */
    private static List<Ch> parse(String body, boolean v6) {
        List<Ch> out = new ArrayList<Ch>();
        if (body == null || body.isEmpty()) return out;
        String[] lines = body.split("\r?\n");
        String meta = null;
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i] == null ? "" : lines[i].trim();
            if (ln.isEmpty()) continue;
            if (ln.startsWith("#EXTINF")) {
                meta = ln;
                continue;
            }
            if (ln.startsWith("#")) continue;
            if (meta == null) continue;
            String url = ln;
            String extinf = meta;
            meta = null;
            if (!(url.startsWith("http://") || url.startsWith("https://"))) continue;
            if (!v6 && url.contains("://[")) continue;
            String name = afterComma(extinf);
            if (name.isEmpty()) name = attr(extinf, "tvg-name");
            if (name.isEmpty()) continue;
            if (name.contains("支持作者") || name.contains("更新时间") || name.contains("公告")) continue;
            if (TS_NAME.matcher(name).matches()) continue;
            String logo = attr(extinf, "tvg-logo");
            String g = attr(extinf, "group-title");
            if (g != null && META_GROUP.matcher(g).find()) continue;
            out.add(new Ch(name, tidyGroup(g, name), url, logo));
        }
        return out;
    }

    private static String afterComma(String extinf) {
        int i = extinf.lastIndexOf(',');
        if (i < 0 || i == extinf.length() - 1) return "";
        return extinf.substring(i + 1).trim();
    }

    private static String attr(String extinf, String key) {
        String k = key + "=\"";
        int i = extinf.indexOf(k);
        if (i < 0) return "";
        int s = i + k.length();
        int e = extinf.indexOf('"', s);
        if (e <= s) return "";
        return extinf.substring(s, e).trim();
    }

    /** 源里 group-title 五花八门，这里统一归到 9 个固定分组，方便上面那排胶囊排版。 */
    private static String tidyGroup(String raw, String name) {
        String g = raw == null ? "" : raw;
        String n = name == null ? "" : name;
        if (n.contains("CCTV") || n.contains("央视") || n.contains("CGTN") || g.contains("央视")) return "央视频道";
        if (n.contains("卫视") || g.contains("卫视")) return "卫视频道";
        if (n.contains("凤凰") || n.contains("TVB") || n.contains("翡翠") || n.contains("澳") || n.contains("港") || n.contains("台视") || n.contains("中视") || n.contains("华视")) return "港澳台";
        if (n.contains("体育") || g.contains("体育") || n.contains("NBA") || n.contains("足球")) return "体育";
        if (n.contains("电影") || n.contains("影视") || n.contains("剧场") || g.contains("电影")) return "影视";
        if (n.contains("纪录") || n.contains("纪实") || n.contains("探索") || g.contains("纪录")) return "纪录";
        if (n.contains("少儿") || n.contains("卡通") || n.contains("动漫") || g.contains("少儿")) return "少儿";
        if (g.contains("地方") || g.contains("省内") || g.contains("城市")) return "地方频道";
        if (REGION.matcher(n).find() || REGION.matcher(g).find()) return "地方频道";
        return "其它";
    }

    private static void merge(List<List<Ch>> parts) {
        // key -> 代表条目（名字/分组/台标取最先出现的那条），key -> 全部地址
        final Map<String, Ch> head = new LinkedHashMap<String, Ch>();
        final Map<String, List<String>> alts = new LinkedHashMap<String, List<String>>();
        for (List<Ch> part : parts) {
            for (Ch ch : part) {
                String k = ch.key();
                if (k.isEmpty()) continue;
                List<String> a = alts.get(k);
                if (a == null) {
                    a = new ArrayList<String>();
                    alts.put(k, a);
                    head.put(k, ch);
                }
                if (!ch.url.isEmpty() && !a.contains(ch.url)) a.add(ch.url);
            }
        }

        final List<Ch> merged = new ArrayList<Ch>();
        for (Map.Entry<String, List<String>> e : alts.entrySet()) {
            List<String> a = e.getValue();
            Ch base = head.get(e.getKey());
            if (a.isEmpty()) {
                merged.add(new Ch(base.name, base.group, base.url, base.logo,
                        base.kind, base.roomId, base.sub));
                continue;
            }
            // IPv4 优先：带方括号的 IPv6 地址在没有公网 IPv6 的网络上一点就 400，
            // 把它排到后面，主地址尽量给一条普通 IPv4。
            List<String> v4 = new ArrayList<String>();
            List<String> v6 = new ArrayList<String>();
            for (String u : a) {
                if (u.contains("://[")) v6.add(u);
                else v4.add(u);
            }
            List<String> ordered = new ArrayList<String>(v4);
            ordered.addAll(v6);
            a.clear();
            a.addAll(ordered);
            merged.add(new Ch(base.name, base.group, a.get(0), base.logo,
                    base.kind, base.roomId, base.sub));
        }

        synchronized (LOCK) {
            TV.clear();
            TV.addAll(merged);
            ALTS.clear();
            ALTS.putAll(alts);
            at = System.currentTimeMillis();
        }
        Log.i("qingbo", "live merged channels=" + merged.size() + " groups=" + groups().size());
    }

    // ---------------- 缓存 ----------------

    private static void writeCache(Context c) {
        synchronized (LOCK) {
            try {
                File f = new File(c.getFilesDir(), CACHE);
                OutputStream os = new FileOutputStream(f);
                StringBuilder sb = new StringBuilder();
                sb.append("#").append(at).append('\n');
                for (Ch ch : TV) {
                    sb.append(esc(ch.group)).append('\t').append(esc(ch.name)).append('\t')
                            .append(esc(ch.url)).append('\t').append(esc(ch.logo)).append('\n');
                }
                os.write(sb.toString().getBytes("UTF-8"));
                os.close();
            } catch (Throwable t) {
                Log.w("qingbo", "live cache write fail " + t);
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
            long ts = 0;
            try {
                ts = Long.parseLong(first.substring(1));
            } catch (Throwable ignore) {
            }
            List<Ch> one = new ArrayList<Ch>();
            String ln;
            while ((ln = r.readLine()) != null) {
                String[] p = ln.split("\t", -1);
                if (p.length < 4) continue;
                Ch ch = new Ch(unesc(p[1]), unesc(p[0]), unesc(p[2]), unesc(p[3]));
                if (ch.name.isEmpty() || ch.url.isEmpty()) continue;
                one.add(ch);
            }
            if (one.isEmpty()) return;
            merge(Collections.singletonList(one));
            synchronized (LOCK) {
                at = ts;
            }
        } catch (Throwable t) {
            Log.w("qingbo", "live cache read fail " + t);
        } finally {
            try {
                if (r != null) r.close();
            } catch (Throwable ignore) {
            }
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\t", " ").replace("\n", " ").replace("\r", " ");
    }

    private static String unesc(String s) {
        return s == null ? "" : s;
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
                if (total > 8 * 1024 * 1024) break;
            }
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 本机有没有公网 IPv6：没有就别把 [2409:...] 这类频道列出来骗人点。 */
    private static boolean hasIPv6() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    InetAddress a = as.nextElement();
                    if (a instanceof Inet6Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    /** 分组排序（给 UI 用）。 */
    public static Comparator<Ch> byName() {
        return new Comparator<Ch>() {
            @Override
            public int compare(Ch a, Ch b) {
                return a.name.compareTo(b.name);
            }
        };
    }

    /** 有没有 Inet4 地址（用于判断 IPv4 源是否有戏）。 */
    public static boolean hasIPv4() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    if (as.nextElement() instanceof Inet4Address) return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return true;
    }
}
