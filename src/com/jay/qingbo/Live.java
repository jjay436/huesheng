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
            // fanmingming 的 ipv6.m3u 全是 [2409:8087:…] 这种中国移动 IPTV 内网地址，
            // 家宽/别的运营商点开必黑，已换成本地 assets 里实测过的央视补源
            "https://cdn.jsdelivr.net/gh/fanmingming/live@main/tv/m3u/itv.m3u",
            "https://gh-proxy.com/https://raw.githubusercontent.com/fanmingming/live/main/tv/m3u/itv.m3u"
    };

    /** 随包走、不依赖网络的补充清单：官方直连骨干 + 境外/港台精选 + 实测过的央视补源。 */
    private static final String[] ASSETS = {"live_gitv.m3u", "live_prov.m3u", "live_intl.m3u", "live_extra.m3u"};

    /** 官方直连网关（移动 gitv 公共中转）：央视 17 台 + 卫视 31 台，实测单分片 7MB/s。 */
    public static boolean onGitv(String u) {
        return u != null && u.toLowerCase().contains("cmsrict.com/gitv_live");
    }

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
    /** 虚拟分组：所有电视台一把抓，找台时不用先猜它在哪个分类。 */
    public static final String ALL = "全部电台";

    private static final String[] GROUP_ORDER = {
            "央视频道", "卫视频道", "地方频道", "港澳台", "日韩", "国际",
            "体育", "影视", "纪录", "少儿", "B站直播", "其它"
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
            if (!all.isEmpty()) out.add(ALL);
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
                if (ALL.equals(group)) {
                    // 全部电台只收电视台，B 站的直播间在它自己的分类里，别混进来
                    if (!ch.bili()) out.add(ch);
                } else if (group == null || group.equals(ch.group)) {
                    out.add(ch);
                }
            }
        }
        // 多个源并发回来的顺序每次都不一样，排一下台名，CCTV-1/2/3 才固定
        Collections.sort(out, byName());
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
    /** 中国移动魔百和/IPTV 内网专用地址：非移动宽带基本连不上，排到最后再试。 */
    public static boolean iptvOnly(String u) {
        if (u == null) return false;
        String h = u.toLowerCase();
        return h.contains("cmvideo.cn") || h.contains("chinamobile.com")
                || h.contains("2409:") || h.contains("gslbserv.itv");
    }

    /** 单条地址探活：GET 读首字节，比 HEAD 更兼容 IPTV 服务器。 */
    private static boolean probeAlive(String url) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            Proxy p = Net.proxyOrNull();
            conn = p == null ? (HttpURLConnection) u.openConnection() : (HttpURLConnection) u.openConnection(p);
            conn.setConnectTimeout(1200);
            conn.setReadTimeout(1200);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", Net.UA);
            conn.setRequestProperty("Range", "bytes=0-512");
            int code = conn.getResponseCode();
            if (code / 100 != 2 && code / 100 != 3) return false;
            java.io.InputStream in = conn.getInputStream();
            byte[] buf = new byte[4096];
            int n = in.read(buf);
            in.close();
            if (n <= 0) return false;
            String head = new String(buf, 0, n, "UTF-8");
            if (!head.contains("#EXTM3U")) return true;
            // 是播放列表：光能读 m3u8 不算活，必须真拉得到第一个分片
            String seg = null;
            for (String ln : head.split("\n")) {
                ln = ln.trim();
                if (ln.startsWith("http")) {
                    seg = ln;
                    break;
                }
            }
            if (seg == null) return false;
            return segAlive(seg);
        } catch (Throwable t) {
            return false;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    /** 拉一个分片才算真活（很多源 m3u8 能读、分片在内网或早失效）。 */
    private static boolean segAlive(String seg) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(seg);
            Proxy p = Net.proxyOrNull();
            conn = p == null ? (HttpURLConnection) u.openConnection() : (HttpURLConnection) u.openConnection(p);
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(1800);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", Net.UA);
            conn.setRequestProperty("Range", "bytes=0-32768");
            int code = conn.getResponseCode();
            if (code / 100 != 2) return false;
            java.io.InputStream in = conn.getInputStream();
            byte[] buf = new byte[1024];
            int n = in.read(buf);
            in.close();
            return n > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    /**
     * 起播选路：对前 k 个地址并发测速，最快的排第一，IPTV 内网地址一律沉底。
     * 实测下来这一下比"先起播再等 8 秒超时轮换"快得多。
     */
    public static List<String> speedOrder(String name, String cur, int k) {
        List<String> all = altsOf(name);
        if (cur != null && !cur.isEmpty() && !all.contains(cur)) all.add(0, cur);
        if (all.isEmpty()) return all;
        // 先按"是否 IPTV 内网"分组，通吃的公网地址优先参与测速
        List<String> pub = new ArrayList<String>();
        List<String> iptv = new ArrayList<String>();
        for (String u : all) {
            if (iptvOnly(u)) iptv.add(u);
            else pub.add(u);
        }
        List<String> ordered = new ArrayList<String>(pub);
        ordered.addAll(iptv);
        if (ordered.size() < 2) return ordered;
        int n = Math.min(k, ordered.size());
        final Map<String, Long> cost = new HashMap<String, Long>();
        final CountDownLatch cd = new CountDownLatch(n);
        for (int i = 0; i < n; i++) {
            final String u = ordered.get(i);
            Thread t = new Thread() {
                @Override
                public void run() {
                    long t0 = System.currentTimeMillis();
                    boolean ok = probeAlive(u);
                    cost.put(u, ok ? Math.max(1L, System.currentTimeMillis() - t0) : 99999L);
                    cd.countDown();
                }
            };
            t.setDaemon(true);
            t.start();
        }
        try {
            cd.await(1400L, TimeUnit.MILLISECONDS);
        } catch (Throwable ignore) {
        }
        final List<String> head = new ArrayList<String>(ordered.subList(0, n));
        Collections.sort(head, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                long ca = cost.containsKey(a) ? cost.get(a) : 99999L;
                long cb = cost.containsKey(b) ? cost.get(b) : 99999L;
                return ca < cb ? -1 : (ca > cb ? 1 : 0);
            }
        });
        boolean any = false;
        for (String u : head) {
            Long c = cost.get(u);
            if (c != null && c < 99999L) {
                any = true;
                break;
            }
        }
        List<String> out = new ArrayList<String>();
        if (any) out.addAll(head);
        else out.addAll(ordered.subList(0, n));
        for (int i = n; i < ordered.size(); i++) out.add(ordered.get(i));
        Log.i("qingbo", "live pick " + name + " -> " + out.get(0) + " (tested " + n + ")");
        return out;
    }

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
        // 别的源爱在台名后挂画质词（CCTV 1 50 FPS / CCTV 16 4K HEVC），不先剥掉会被
        // CCTV 正则贪婪吃成 CCTV150、CCTV164K，同一个台就分成好几条。
        // 帧率用定长串直接删（"150FPS" 里删掉 "50FPS" 正好剩 CCTV1），
        // 其余后缀循环剥，直到不再变化（4K HEVC 这种叠两层）。
        s = s.replace("50FPS", "").replace("25FPS", "").replace("60FPS", "")
             .replace("30FPS", "").replace("FPS", "");
        String pre;
        do {
            pre = s;
            s = s.replaceAll("(高清版|高清|超清|标清|蓝光|HEVC|H265|H264|AVC|UHD|HDR|4K|8K|FHD|HD|SD|IPV6|IPV4)$", "");
        } while (!s.equals(pre));
        java.util.regex.Matcher m = CCTV.matcher(s);
        if (m.find()) return "CCTV" + m.group(1);
        if (s.length() > 2) {
            s = s.replaceAll("(高清版|高清|超清|标清|蓝光|HEVC|H265|H264|AVC|UHD|HDR|4K|8K|FHD|HD|SD)$", "");
        }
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
    // 键名带版本：之前那批 CCTV 台是被移动内网源误判成「播不了」的，换个键让旧标记整体作废
    private static final String BAD_KEY = "liveBad3";
    private static final long BAD_TTL = 24L * 60L * 60L * 1000L;
    /** key -> "时间戳|地址指纹"。指纹变了（源站换地址/补了新源）就自动作废标记，不必等 24 小时。 */
    private static final Map<String, String> BAD = new LinkedHashMap<String, String>();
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
                String ts = ln.substring(i + 1).trim();
                if (ts.isEmpty()) continue;
                BAD.put(ln.substring(0, i), ts);
            }
        } catch (Throwable t) {
            Log.w("qingbo", "liveBad load fail " + t);
        }
    }

    private static void saveBad(Context c) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : BAD.entrySet()) {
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
        String v = BAD.get(k);
        if (v == null) return false;
        int i = v.indexOf('|');
        String ts = i < 0 ? v : v.substring(0, i);
        String fp = i < 0 ? "" : v.substring(i + 1);
        long at = 0L;
        try {
            at = Long.parseLong(ts);
        } catch (Throwable ignore) {
        }
        // 地址集合换过了：说明源站更新或补了新地址，旧结论作废，让它重新试一次
        String now = fpOf(k);
        if ((!fp.isEmpty() && !fp.equals(now)) || System.currentTimeMillis() - at > BAD_TTL) {
            BAD.remove(k);
            saveBad(c);
            return false;
        }
        return true;
    }

    /** 该台全部备用地址的指纹，用来判断源有没有变。 */
    private static String fpOf(String key) {
        List<String> a = ALTS.get(key);
        if (a == null || a.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String u : a) sb.append(u.hashCode()).append(',');
        return Integer.toHexString(sb.toString().hashCode());
    }

    public static void markBad(Context c, String name) {
        if (c == null || name == null || name.isEmpty()) return;
        loadBad(c);
        String k = normKey(name);
        BAD.put(k, System.currentTimeMillis() + "|" + fpOf(k));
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
        final CountDownLatch latch = new CountDownLatch(src.size());
        // 「平台」组不再取虎牙/斗鱼的一起看轮播：直播里的平台内容只留 B 站直播间（见 syncBili）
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
        // 随包走的清单先顶上：远程源慢的时候（本机实测 10~20 秒才回来），页面不能一直停在
        // 「正在拉取直播源…」。这里先按本地清单垫一版出来，at 归零表示「还不算刷完」，
        // 下次进页面照样会去拉远程。
        List<Ch> local = readAssets(c);
        if (!local.isEmpty() && !ready()) {
            merge(Collections.singletonList(local));
            synchronized (LOCK) {
                at = 0L;
            }
        }

        try {
            latch.await(25, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
        }

        if (parts.isEmpty()) {
            lastError = "所有直播源都拉不到（检查网络或代理）";
            return;
        }

        // 官方直连源插到最前，让它当主地址；网络源全部降级为备用
        if (!local.isEmpty()) parts.add(0, local);

        List<Ch> snapshot;
        synchronized (LOCK) {
            snapshot = new ArrayList<Ch>(TV);
        }
        merge(parts);

        // 结果骤减（通常是对面返了半截文件或空模板）就别覆盖缓存，保住上一版
        int after;
        synchronized (LOCK) {
            after = TV.size();
        }
        if (!snapshot.isEmpty() && after < Math.max(40, snapshot.size() * 6 / 10)) {
            Log.w("qingbo", "live shrink " + snapshot.size() + " -> " + after + "，保留旧缓存");
            merge(Collections.singletonList(snapshot));
            lastError = "直播源这轮取到的频道明显变少，先沿用上一版";
            return;
        }
        lastError = null;
        writeCache(c);
    }

    /** 读随包的 assets 清单（境外/港台精选 + 央视补源）。 */
    private static List<Ch> readAssets(Context c) {
        List<Ch> out = new ArrayList<Ch>();
        for (String name : ASSETS) {
            InputStream is = null;
            try {
                is = c.getAssets().open(name);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                out.addAll(parse(new String(bos.toByteArray(), "UTF-8"), hasIPv6()));
            } catch (Throwable t) {
                Log.w("qingbo", "live asset fail " + name + " / " + t);
            } finally {
                try {
                    if (is != null) is.close();
                } catch (Throwable ignore) {
                }
            }
        }
        Log.i("qingbo", "live asset channels=" + out.size());
        return out;
    }

    /**
     * 验活时把能播的备用地址提到该频道的第一位，下次点开直接起播，
     * 省掉「主地址连不上、干等 8 秒再换」那一下。
     */
    public static void promote(String name, String url) {
        if (name == null || url == null || url.isEmpty()) return;
        synchronized (LOCK) {
            String k = normKey(name);
            List<String> a = ALTS.get(k);
            if (a == null || !a.contains(url) || a.get(0).equals(url)) return;
            a.remove(url);
            a.add(0, url);
            for (int i = 0; i < TV.size(); i++) {
                Ch ch = TV.get(i);
                if (ch.key().equals(k)) {
                    TV.set(i, new Ch(ch.name, ch.group, url, ch.logo, ch.kind, ch.roomId, ch.sub));
                    break;
                }
            }
        }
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
        // 内置清单会直接写 group-title，先按它走，避免 RTHK、阿里郎这类名字里没有地名的台全掉进「其它」
        if (g.contains("港澳台")) return "港澳台";
        if (g.contains("日韩")) return "日韩";
        if (g.contains("国际")) return "国际";
        if (n.contains("凤凰") || n.contains("TVB") || n.contains("翡翠") || n.contains("澳") || n.contains("港")
                || n.contains("台视") || n.contains("中视") || n.contains("华视") || n.contains("RTHK")
                || n.contains("原民") || n.contains("台湾")) return "港澳台";
        if (n.contains("阿里郎") || n.contains("Arirang") || n.contains("朝鲜") || n.contains("KCTV")
                || n.contains("TBS") || n.contains("日本") || n.contains("NHK") || n.contains("Weathernews")
                || n.contains("QVC") || n.contains("韩国") || n.contains("首尔")) return "日韩";
        if (n.contains("CNA") || n.contains("France") || n.contains("DW") || n.contains("Reuters")
                || n.contains("ABC News") || n.contains("NBC") || n.contains("Fox") || n.contains("Bloomberg")
                || n.contains("Euronews") || n.contains("Al Jazeera") || n.contains("Sky News")) return "国际";
        if (n.contains("体育") || g.contains("体育") || n.contains("NBA") || n.contains("足球")) return "体育";
        if (n.contains("电影") || n.contains("影视") || n.contains("剧场") || g.contains("电影")) return "影视";
        if (n.contains("纪录") || n.contains("纪实") || n.contains("探索") || g.contains("纪录")) return "纪录";
        if (n.contains("少儿") || n.contains("卡通") || n.contains("动漫") || g.contains("少儿")) return "少儿";
        if (g.contains("地方") || g.contains("省内") || g.contains("城市")) return "地方频道";
        if (REGION.matcher(n).find() || REGION.matcher(g).find()) return "地方频道";
        return "其它";
    }

    /** 展示名比大小：不带画质词的优先，其次名字更长的（信息更全）。 */
    private static boolean nicer(String a, String b) {
        if (a == null || a.isEmpty()) return false;
        if (b == null || b.isEmpty()) return true;
        boolean dirtyA = a.matches("(?i).*(50 ?FPS|25 ?FPS|60 ?FPS|HEVC|H265|H264|AVC|UHD|4K|8K).*");
        boolean dirtyB = b.matches("(?i).*(50 ?FPS|25 ?FPS|60 ?FPS|HEVC|H265|H264|AVC|UHD|4K|8K).*");
        if (dirtyA != dirtyB) return dirtyB;
        return a.length() > b.length();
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
                } else if (ch.group != null && ch.group.equals(head.get(k).group)
                        && nicer(ch.name, head.get(k).name)) {
                    // 同一个台的几种写法里挑干净的那个当展示名（CCTV-1综合 优于 CCTV 1 50 FPS）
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

    private static int vcode(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void writeCache(Context c) {
        synchronized (LOCK) {
            try {
                File f = new File(c.getFilesDir(), CACHE);
                OutputStream os = new FileOutputStream(f);
                StringBuilder sb = new StringBuilder();
                // 头部带上版本号：换了内置源、发了新包，旧缓存（还是老地址）必须作废
                sb.append("#v").append(vcode(c)).append('#').append(at).append('\n');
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
            if (first == null || !first.startsWith("#v" + vcode(c) + "#")) return;
            long ts = 0;
            try {
                ts = Long.parseLong(first.substring(first.lastIndexOf('#') + 1));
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
                int ra = rankOf(a.name), rb = rankOf(b.name);
                if (ra != rb) return ra < rb ? -1 : 1;
                int na = numOf(a.name), nb = numOf(b.name);
                if (na != nb) return na < nb ? -1 : 1;
                return a.name.compareTo(b.name);
            }
        };
    }

    /** 央视台排最前(1)、CGTN 系列其后(2)，其余按名字(3)。 */
    private static int rankOf(String name) {
        String k = normKey(name);
        if (k != null && k.matches("CCTV\\d{1,3}\\+?")) return 1;
        if (k != null && k.startsWith("CGTN")) return 2;
        return 3;
    }

    /** CCTV 台号，用于 CCTV-1、CCTV-2… 的自然顺序（不然字符串排序会把 CCTV-13 排在 CCTV-1 前面）。 */
    private static int numOf(String name) {
        String k = normKey(name);
        if (k == null) return 999;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("CCTV(\\d{1,3})").matcher(k);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Throwable ignore) {
            }
        }
        return 999;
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
