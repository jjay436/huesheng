package com.jay.qingbo;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 站点解析：搜索 / 详情（线路 + 选集） / 播放页取明文地址。 */
public final class Site {

    public static final class Item {
        public String id, title, sub, poster;
    }

    public static final class Ep {
        public String label, url;
        Ep(String l, String u) { label = l; url = u; }
    }

    public static final class Line {
        public String name;
        public final List<Ep> eps = new ArrayList<>();
    }

    public static final class Detail {
        public String title = "", intro = "", poster = "";
        public final List<Line> lines = new ArrayList<>();
    }

    private static String token = null;

    private Site() {
    }

    /** 站点按 IP 限流时返回的是一张 recaptcha 验证页（访问代码 701），不是内容。 */
    public static boolean blockedPage(String html) {
        return html != null && (html.contains("cdn_recaptcha_token") || html.contains("访问代码:"));
    }

    static String fetch(String path) throws IOException {
        String html = Net.get(Net.BASE + path);
        if (blockedPage(html)) throw new IOException("站点限流");
        return html;
    }

    /** 搜索要带站点令牌，从首页链接里现取。 */
    private static final String FALLBACK_TOKEN = "tt%2Bv6sBDTrhqJ1AvpqlvTQ%3D%3D";

    /** 搜索令牌：主线程只读缓存，真正的抓取放到 warmAll 的后台线程里。 */
    public static synchronized String token() {
        if (token != null) return token;
        if (Looper.myLooper() == Looper.getMainLooper()) return FALLBACK_TOKEN;
        token = FALLBACK_TOKEN;
        try {
            String home = Net.get(Net.BASE + "/");
            Matcher m = Pattern.compile("href=\"/search\\?k=[^\"]*?&(?:amp;)?t=([^\"&]+)\"").matcher(home);
            if (m.find()) token = m.group(1);
        } catch (Throwable ignore) {
        }
        return token;
    }

    public static List<Item> search(String kw) throws IOException {
        String q;
        try {
            q = URLEncoder.encode(kw, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            q = kw;
        }
        String html = Net.get(Net.BASE + "/search?k=" + q + "&t=" + token());
        if (blockedPage(html)) throw new IOException("站点限流");
        List<Item> out = new ArrayList<>();
        String[] blocks = html.split("class=\"search-result-item\"");
        for (int i = 1; i < blocks.length; i++) {
            String b = blocks[i];
            Matcher idm = Pattern.compile("href=\"/detail/(\\d+)\\.html\"").matcher(b);
            Matcher tm = Pattern.compile("class=\"title\">(.*?)</div>", Pattern.DOTALL).matcher(b);
            if (!idm.find() || !tm.find()) continue;
            Item it = new Item();
            it.id = idm.group(1);
            it.title = strip(tm.group(1));
            Matcher pm = Pattern.compile("data-original=\"(/vod1/vod/(?:cover|upload)/[^\"]+)\"").matcher(b);
            if (!pm.find()) {
                pm = Pattern.compile("data-original=\"(/vod1/[^\"]+)\"").matcher(b);
                if (pm.find()) it.poster = pm.group(1);
            } else {
                it.poster = pm.group(1);
            }
            Matcher sm = Pattern.compile("class=\"tags\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(b);
            if (sm.find()) it.sub = strip(sm.group(1));
            if (it.sub == null) it.sub = "";
            out.add(it);
            if (out.size() >= 30) break;
        }
        return out;
    }

    public static Detail detail(String id) throws IOException {
        String html = Net.get(Net.BASE + "/detail/" + id + ".html");
        Detail d = new Detail();

        Matcher t = Pattern.compile("<div class=\"detail-title\">(.*?)</div>", Pattern.DOTALL).matcher(html);
        if (t.find()) {
            Matcher s = Pattern.compile("<strong[^>]*>(.*?)</strong>", Pattern.DOTALL).matcher(t.group(1));
            List<String> cand = new ArrayList<>();
            while (s.find()) cand.add(strip(s.group(1)));
            // 站点在标题里插了假标题（形如 𝕜𝕜𝕪𝕤.𝕔𝕠𝕞），真名是第二个
            for (String c : cand) {
                if (!looksFake(c)) { d.title = c; break; }
            }
            if (d.title.isEmpty() && cand.size() > 1) d.title = cand.get(1);
            if (d.title.isEmpty() && !cand.isEmpty()) d.title = cand.get(0);
        }

        // 详情页里第一张 lazy 图可能是占位 PNG 或社交图标，只认真正的剧照/封面路径
        Matcher pm = Pattern.compile("data-original=\"(/vod1/vod/(?:cover|upload)/[^\"]+)\"").matcher(html);
        if (!pm.find()) pm = Pattern.compile("class=\"lazy[^\"]*\"[^>]*data-original=\"(/vod1/[^\"]+)\"").matcher(html);
        if (pm.find(0)) d.poster = pm.group(1);

        Matcher im = Pattern.compile("class=\"detail-desc[^\"]*\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(html);
        if (im.find()) d.intro = strip(im.group(1));
        if (d.intro.isEmpty()) {
            im = Pattern.compile("class=\"detail-intro[^\"]*\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(html);
            if (im.find()) d.intro = strip(im.group(1));
        }
        if (d.intro.startsWith("暂无简介")) d.intro = "";

        List<String> names = new ArrayList<>();
        Matcher ln = Pattern.compile("<span class=\"source-item-label\">(.*?)</span>", Pattern.DOTALL).matcher(html);
        while (ln.find()) names.add(strip(ln.group(1)));

        String[] boxes = html.split("class=\"episode-list\"");
        for (int i = 1; i < boxes.length; i++) {
            Line line = new Line();
            line.name = (i - 1) < names.size() ? names.get(i - 1) : ("线路" + i);
            Matcher em = Pattern.compile("href=\"(/play/[^\"]+\\.html)\"[^>]*>\\s*<span>(.*?)</span>", Pattern.DOTALL)
                    .matcher(boxes[i]);
            while (em.find()) line.eps.add(new Ep(strip(em.group(2)), Net.BASE + em.group(1)));
            if (!line.eps.isEmpty()) d.lines.add(line);
        }
        return d;
    }

    /** 播放页里 playSource = { src: "..." } 是明文。 */
    public static String resolve(String playUrl) throws IOException {
        // 直链兜底：已经是明文媒体地址就不再过站点解析
        // （爱奇艺抓出来的是整集 .ts?key=…、有些源给 .flv/.mkv，都得原样交给播放器）
        if (playUrl != null
                && (playUrl.contains(".m3u8") || playUrl.contains(".mp4")
                || playUrl.contains(".ts?") || playUrl.contains(".ts#")
                || playUrl.endsWith(".ts") || playUrl.contains(".flv")
                || playUrl.contains(".mkv") || playUrl.contains(".m4a"))) return playUrl;
        String html = Net.get(playUrl, Net.BASE + "/");
        String r = matchSource(html);
        Log.i("qingbo", "resolve " + playUrl + " html=" + (html == null ? -1 : html.length()) + " -> [" + r + "]");
        return r;
    }

    private static String matchSource(String html) {
        if (html == null) return "";
        Matcher m = Pattern.compile("playSource\\s*=\\s*\\{\\s*src\\s*:\\s*[\"']([^\"']*)[\"']").matcher(html);
        if (m.find()) {
            String s = m.group(1).trim();
            if (!s.isEmpty()) return s;
        }
        // src 为空（选集过期/该集下架）时，再从页面里兜一层明文直链
        m = Pattern.compile("https?://[^\"'\\s\\\\]+?\\.m3u8[^\"'\\s\\\\]*").matcher(html);
        if (m.find()) return m.group().trim();
        return "";
    }

    /** 给外部播放器兜底用的候选：同一集不同线路的播放页。 */
    public static Map<String, String> altLines(Detail d, int epIndex) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Line l : d.lines) {
            if (epIndex >= 0 && epIndex < l.eps.size()) out.put(l.name, l.eps.get(epIndex).url);
        }
        return out;
    }



    /**
     * 顶部频道条：顺序和名字照原 App 上方那排 tab 抄（原 App 末尾还有一项"福利"，
     * 是推广位，不搬）。path 为空表示"推荐"首页聚合；韩剧 / 院线上新 在网页端没有独立
     * 频道，用站点自己的专题榜兜住：本周韩剧排行榜、2026 年中国票房（院线片）。
     */
    public static final String[][] TOP_TABS = {
            {"推荐", ""},
            {"Netflix", "/label/netflix.html"},
            {"短剧", "/channel/6.html"},
            {"电影", "/channel/1.html"},
            {"院线上新", "/topic/detail/646-.html"},
            {"剧集", "/channel/2.html"},
            {"韩剧", "/topic/detail/849-.html"},
            {"动漫", "/channel/3.html"},
            {"综艺纪录", "/channel/4.html"},
            {"B站", ""},
            {"爱奇艺", ""},
    };

    /**
     * 推荐页的专题横排：照官方 App 那排「漫威宇宙 / 梦幻迪士尼 / 好莱坞影视」的版式，
     * 每行一个专题 + 右上角「更多」。官方那几个是它自建 IP 专题，网页端拿不到同名专题，
     * 这里换成站点专题列表（topic/home.html）里真实有片、且片量够撑一行的 6 个。
     */
    public static final String[][] HOME_TOPICS = {
            {"豆瓣电影 Top 250", "/topic/detail/1-.html"},
            {"2026 中国票房榜", "/topic/detail/646-.html"},
            {"历届奥斯卡最佳影片", "/topic/detail/119-.html"},
            {"金庸武侠江湖", "/topic/detail/371-.html"},
            {"日漫新番速递", "/topic/detail/881-.html"},
            {"高分纪录片", "/topic/detail/708-.html"},
    };

    /* ================= 动态专题索引（进 App 现去官网取，不写死专题 ID） ================= */

    private static final String TOPIC_KEY = "/__topic_index";     // 专题索引的缓存键（不是真路径）
    private static final long TOPIC_TTL = 3 * 60 * 60 * 1000L;
    private static volatile List<Item> topicIdx;
    private static long topicAt;

    /**
     * 界面线程专用：只吃内存/磁盘缓存，绝不进 topicIndex 那把锁。
     * topicIndex() 是 synchronized，后台预热线程抓官网时会在锁内待好几秒，
     * 主线程一调就干等，首页渲染直接被拖到 ANR（冷启动实测 8 秒 input 超时）。
     */
    private static List<Item> topicIndexUi() {
        if (Looper.myLooper() != Looper.getMainLooper()) return topicIndex();
        List<Item> fast = topicIdx;
        if (fast != null && !fast.isEmpty()) return fast;
        List<Item> c = Cache.read(TOPIC_KEY);
        if (c != null && !c.isEmpty()) {
            topicIdx = c;
            return c;
        }
        return new ArrayList<>();
    }

    /** 官网专题总览的索引：拿到就落盘，3 小时内不重复请求，失败一律用旧缓存。 */
    public static synchronized List<Item> topicIndex() {
        long now = System.currentTimeMillis();
        if (topicIdx != null && now - topicAt < TOPIC_TTL) return topicIdx;
        if (Cache.fresh(TOPIC_KEY)) {
            List<Item> c = Cache.read(TOPIC_KEY);
            if (c != null && !c.isEmpty()) { topicIdx = c; topicAt = now; return c; }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // 主线程只准读缓存，绝不在这里发请求（否则 NetworkOnMainThread 直接抛异常）
            List<Item> c0 = Cache.read(TOPIC_KEY);
            if (c0 != null && !c0.isEmpty()) { topicIdx = c0; topicAt = now; return c0; }
            return new ArrayList<>();
        }
        try {
            List<Item> f = topics();
            if (!f.isEmpty()) {
                Cache.write(TOPIC_KEY, f);
                topicIdx = f;
                topicAt = now;
                return f;
            }
        } catch (Throwable ignore) {
        }
        List<Item> c = Cache.read(TOPIC_KEY);
        if (c != null && !c.isEmpty()) { topicIdx = c; topicAt = now; return c; }
        topicIdx = new ArrayList<>();
        topicAt = now;
        return topicIdx;
    }

    /**
     * 专题名 → 频道。官网新上的专题只要名字带这些词，不用改代码就会自动归到对应分类。
     * 顺序就是优先级，越靠前越先认领。
     */
    private static final String[][] TOPIC_RULES = {
            {"动漫", "日漫", "新番", "动画"},
            {"Netflix", "美剧", "英剧", "日剧", "泰剧"},
            {"韩剧", "韩剧"},
            {"综艺纪录", "综艺", "纪录片"},
            {"短剧", "短剧", "微短剧"},
            {"剧集", "国剧", "TVB", "古装", "年代", "神话", "三国", "聊斋", "大明", "知青",
                    "琼瑶", "武侠", "金庸", "古龙", "楚留香", "陆小凤", "绝代双骄",
                    "倚天", "神雕", "笑傲", "鹿鼎", "射雕", "封禁"},
            {"电影", "电影", "票房", "奥斯卡", "金像奖", "武侠", "悬疑", "恐怖", "动作",
                    "喜剧", "爱情", "科幻", "剧情", "犯罪", "战争", "灾难", "冒险",
                    "西部", "运动", "歌舞", "传记", "历史", "家庭", "儿童", "短片"},
            {"院线上新", "票房"},
            {"推荐", "排行榜", "票房", "Top", "奥斯卡", "金像奖", "必看", "精选", "合集", "片单"},
    };

    /** 取某个频道命中的专题路径，新专题（id 大）排前面，最多 limit 个。 */
    public static String[] topicPathsFor(String name, int limit) {
        String[] keys = null;
        for (String[] r : TOPIC_RULES) {
            if (r[0].equals(name)) {
                keys = Arrays.copyOfRange(r, 1, r.length);
                break;
            }
        }
        if (keys == null) keys = new String[]{name};
        List<Item> all = topicIndexUi();
        final List<Item> hit = new ArrayList<>();
        for (Item t : all) {
            if (t == null || t.title == null) continue;
            for (String k : keys) {
                if (t.title.contains(k)) { hit.add(t); break; }
            }
        }
        Collections.sort(hit, (a, b) -> num(b.id) - num(a.id));
        int n = Math.min(limit, hit.size());
        String[] out = new String[n];
        for (int i = 0; i < n; i++) out[i] = topicPath(hit.get(i).id);
        return out;
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 首页专题横排：从官网专题里动态挑 6 行（原来是写死的 6 个）。 */
    public static String[][] homeTopicRows() {
        String[] keys = null;
        for (String[] r : TOPIC_RULES) if (r[0].equals("推荐")) keys = Arrays.copyOfRange(r, 1, r.length);
        List<Item> all = topicIndexUi();
        final List<Item> hit = new ArrayList<>();
        for (Item t : all) {
            if (t == null || t.title == null) continue;
            if (keys != null) {
                for (String k : keys) if (t.title.contains(k)) { hit.add(t); break; }
            }
        }
        if (hit.size() < 3) return HOME_TOPICS;
        Collections.sort(hit, (a, b) -> num(b.id) - num(a.id));
        int n = Math.min(4, hit.size() / 2);
        List<String[]> out = new ArrayList<>();
        // 先取最新的一批，再补两个稳定的老牌专题，避免全是一年内的新榜
        for (int i = 0; i < n; i++) {
            Item t = hit.get(i);
            out.add(new String[]{t.title, topicPath(t.id)});
        }
        String[][] tail = {
                {"豆瓣电影 Top 250", "/topic/detail/1-.html"},
                {"历届奥斯卡最佳影片", "/topic/detail/119-.html"},
        };
        for (String[] t : tail) {
            boolean dup = false;
            for (String[] x : out) if (x[1].equals(t[1])) dup = true;
            if (!dup && out.size() < 6) out.add(t);
        }
        return out.toArray(new String[0][]);
    }

    /**
     * 短剧：频道页只有 69 部且不翻页，但站点的搜索页支持 &page=N，
     * 用「短剧」关键词翻 8 页能再补 100 多部（按 id 去重后并进同一条链）。
     */
    private static String[] shortDramaChain(String[] base) {
        List<String> out = new ArrayList<>();
        for (String p : base) out.add(p);
        String kw = "短剧";
        try {
            kw = URLEncoder.encode("短剧", "UTF-8");
        } catch (UnsupportedEncodingException ignore) {
        }
        String tk = token();
        for (int p = 1; p <= 8; p++) {
            out.add("/search?k=" + kw + "&page=" + p + "&t=" + tk);
        }
        return out.toArray(new String[0]);
    }

    private static volatile boolean warming;

    /**
     * 开机预热：后台把「首页搜索令牌 + 专题索引」一次拉好，界面永远走缓存。
     * 拉完在主线回调，首页可以把兜底的专题行换成官网最新那几行。
     */
    public static void warmAll(final Runnable done) {
        if (warming) return;
        warming = true;
        new Thread(() -> {
            try {
                token();          // 搜索令牌（首页一次请求）
                topicIndex();     // 专题索引（/topic/home.html 一次请求）
            } catch (Throwable ignore) {
            } finally {
                warming = false;
            }
            if (done != null) {
                new Handler(Looper.getMainLooper()).post(done);
            }
        }, "site-warm").start();
    }

    /** 分类页的数据链：官网动态专题在前，原来写死的链兜底在后。 */
    public static String[] chainDynamic(String name) {
        String[] base = chain(name);
        if ("短剧".equals(name)) return shortDramaChain(base);
        List<String> out = new ArrayList<>();
        if (base.length > 0) out.add(base[0]);
        for (String p : topicPathsFor(name, 8)) if (!out.contains(p)) out.add(p);
        for (String p : base) if (!out.contains(p)) out.add(p);
        return out.toArray(new String[0]);
    }

    /** 发现页三个胶囊用的固定入口。 */
    /**
     * 站点不给分页（频道页 -2 基本是第一页的重复，标签页 -2 直接 404），
     * 所以「更多」用同题材专题/榜单接着往下拼，条数就不再钉死在首页那一屏。
     */
    public static final Map<String, String[]> MORE_PATHS = new LinkedHashMap<String, String[]>();

    static {
        MORE_PATHS.put("全部", new String[]{"/label/new.html", "/topic/detail/850-.html",
                "/topic/detail/854-.html", "/topic/detail/853-.html", "/topic/detail/842-.html"});
        MORE_PATHS.put("电影", new String[]{"/channel/1.html", "/topic/detail/850-.html",
                "/topic/detail/646-.html", "/topic/detail/549-.html"});
        MORE_PATHS.put("剧集", new String[]{"/channel/2.html", "/topic/detail/854-.html",
                "/topic/detail/853-.html", "/topic/detail/845-.html", "/topic/detail/846-.html"});
        MORE_PATHS.put("动漫", new String[]{"/channel/3.html", "/label/new.html"});
        MORE_PATHS.put("综艺纪录", new String[]{"/channel/4.html", "/topic/detail/842-.html",
                "/topic/detail/841-.html"});
        MORE_PATHS.put("短剧", new String[]{"/channel/6.html"});
        MORE_PATHS.put("Netflix", new String[]{"/label/netflix.html"});
        MORE_PATHS.put("院线上新", new String[]{"/topic/detail/646-.html",
                "/topic/detail/549-.html", "/topic/detail/850-.html"});
        MORE_PATHS.put("韩剧", new String[]{"/topic/detail/849-.html"});
    }


    /**
     * 每个频道下面的细分维度：照原 App「筛选」面板里的类型/地区/年份名目整理，
     * 数据用站点自己的专题片单兜住（原 App 走的是签名接口，站点网页只给专题）。
     * 第一项固定是「全部」= 该频道的首屏链，其余按下标取单一专题。
     */
    public static final Map<String, String[][]> SUB_TABS = new LinkedHashMap<String, String[][]>();

    static {
        SUB_TABS.put("电影", new String[][]{
                {"动作", "/topic/detail/786-.html"},
                {"喜剧", "/topic/detail/785-.html"},
                {"爱情", "/topic/detail/787-.html"},
                {"剧情", "/topic/detail/784-.html"},
                {"科幻", "/topic/detail/788-.html"},
                {"悬疑", "/topic/detail/790-.html"},
                {"惊悚", "/topic/detail/791-.html"},
                {"恐怖", "/topic/detail/792-.html"},
                {"犯罪", "/topic/detail/804-.html"},
                {"奇幻", "/topic/detail/806-.html"},
                {"冒险", "/topic/detail/807-.html"},
                {"灾难", "/topic/detail/808-.html"},
                {"战争", "/topic/detail/803-.html"},
                {"历史", "/topic/detail/802-.html"},
                {"传记", "/topic/detail/801-.html"},
                {"武侠", "/topic/detail/810-.html"},
                {"古装", "/topic/detail/811-.html"},
                {"运动", "/topic/detail/812-.html"},
                {"西部", "/topic/detail/805-.html"},
                {"黑色", "/topic/detail/813-.html"},
                {"家庭", "/topic/detail/799-.html"},
                {"儿童", "/topic/detail/800-.html"},
                {"动画", "/topic/detail/789-.html"},
                {"纪录片", "/topic/detail/793-.html"},
                {"短片", "/topic/detail/795-.html"},
                {"音乐", "/topic/detail/797-.html"},
                {"歌舞", "/topic/detail/798-.html"},
                {"情色", "/topic/detail/796-.html"},
                {"豆瓣250", "/topic/detail/1-.html"},
                {"本周电影", "/topic/detail/850-.html"},
                {"奥斯卡", "/topic/detail/119-.html"},
                {"金像奖", "/topic/detail/179-.html"},
        });
        SUB_TABS.put("院线上新", new String[][]{
                {"2027", "/topic/detail/900-.html"},
                {"2026", "/topic/detail/646-.html"},
                {"2025", "/topic/detail/532-.html"},
                {"2024", "/topic/detail/493-.html"},
                {"2023", "/topic/detail/494-.html"},
                {"2022", "/topic/detail/495-.html"},
                {"2021", "/topic/detail/496-.html"},
                {"2020", "/topic/detail/497-.html"},
                {"全球票房", "/topic/detail/549-.html"},
        });
        SUB_TABS.put("剧集", new String[][]{
                {"国剧", "/topic/detail/854-.html"},
                {"美剧", "/topic/detail/853-.html"},
                {"韩剧", "/topic/detail/849-.html"},
                {"日剧", "/topic/detail/846-.html"},
                {"泰剧", "/topic/detail/845-.html"},
                {"英剧", "/topic/detail/848-.html"},
                {"港剧", "/topic/detail/748-.html"},
                {"古装探案", "/topic/detail/749-.html"},
                {"年代剧", "/topic/detail/754-.html"},
                {"TVB宫斗", "/topic/detail/746-.html"},
                {"台湾乡土", "/topic/detail/747-.html"},
                {"神话传说", "/topic/detail/750-.html"},
                {"三国", "/topic/detail/751-.html"},
                {"大明王朝", "/topic/detail/753-.html"},
                {"聊斋", "/topic/detail/752-.html"},
                {"知青岁月", "/topic/detail/755-.html"},
                {"琼瑶", "/topic/detail/379-.html"},
                {"金庸武侠", "/topic/detail/371-.html"},
                {"古龙", "/topic/detail/367-.html"},
                {"封禁下架", "/topic/detail/858-.html"},
        });
        SUB_TABS.put("动漫", new String[][]{
                {"2026.10", "/topic/detail/881-.html"},
                {"2026.07", "/topic/detail/862-.html"},
                {"2026.04", "/topic/detail/818-.html"},
                {"2026.01", "/topic/detail/647-.html"},
                {"2025.10", "/topic/detail/622-.html"},
                {"2025.07", "/topic/detail/619-.html"},
                {"2025.04", "/topic/detail/618-.html"},
                {"2025.01", "/topic/detail/528-.html"},
                {"2024.10", "/topic/detail/527-.html"},
                {"2024.07", "/topic/detail/526-.html"},
                {"2024.04", "/topic/detail/524-.html"},
                {"2024.01", "/topic/detail/487-.html"},
                {"2023.10", "/topic/detail/51-.html"},
                {"2023.07", "/topic/detail/52-.html"},
                {"2023.04", "/topic/detail/53-.html"},
                {"2023.01", "/topic/detail/54-.html"},
        });
        SUB_TABS.put("综艺纪录", new String[][]{
                {"综艺", "/topic/detail/842-.html"},
                {"纪录片", "/topic/detail/841-.html"},
                {"高分纪录片", "/topic/detail/708-.html"},
        });
        SUB_TABS.put("Netflix", new String[][]{
                {"美剧", "/topic/detail/853-.html"},
                {"英剧", "/topic/detail/848-.html"},
                {"韩剧", "/topic/detail/849-.html"},
                {"日剧", "/topic/detail/846-.html"},
                {"泰剧", "/topic/detail/845-.html"},
                {"纪录片", "/topic/detail/841-.html"},
                {"高分纪录片", "/topic/detail/708-.html"},
        });
        SUB_TABS.put("韩剧", new String[][]{
                {"本周韩剧", "/topic/detail/849-.html"},
                {"封禁下架", "/topic/detail/858-.html"},
        });
    }

    /** 频道的细分维度；没有就返回 null，界面不出细分条。 */
    public static String[][] subTabs(String topName) {
        return SUB_TABS.get(topName);
    }


    /** 专题页支持 -N 翻页；频道页和标签页不支持（实测第二页与首页内容完全相同）。 */
    private static final Pattern TOPIC_PATH =
            Pattern.compile("^/topic/detail/(\\d+)-(\\d*)\\.html$");

    /** 专题页的第 page 页；不是专题页返回 null。 */
    public static String topicPage(String path, int page) {
        Matcher m = TOPIC_PATH.matcher(path);
        if (!m.matches()) return null;
        return "/topic/detail/" + m.group(1) + "-" + page + ".html";
    }

    /** 该路径是不是可翻页的专题页，是的话返回当前页码（- 结尾算第 1 页）。 */
    public static int topicPageNo(String path) {
        Matcher m = TOPIC_PATH.matcher(path);
        if (!m.matches()) return -1;
        String n = m.group(2);
        return n.isEmpty() ? 1 : Integer.parseInt(n);
    }

    /** 频道级“全部”往下接时的后备专题队列（就是该频道的细分维度）。 */
    public static String[] deepPool(String topName) {
        String[][] subs = SUB_TABS.get(topName);
        if (subs == null) return new String[0];
        String[] out = new String[subs.length];
        for (int i = 0; i < subs.length; i++) out[i] = subs[i][1];
        return out;
    }

    /** 分类页的数据链：第一个是首屏，后面是滚动到底接着拼的。 */
    public static String[] chain(String name) {
        String[] c = MORE_PATHS.get(name);
        if (c != null && c.length > 0) return c;
        for (String[] t : TOP_TABS) if (t[0].equals(name)) return new String[]{t[1]};
        return new String[]{"/label/new.html"};
    }

    public static final String DISCOVER_UPCOMING = "/topic/detail/646-.html";
    public static final String DISCOVER_NETFLIX = "/label/netflix.html";

    /**
     * 上映表的数据池：站点没有现成的「即将上映」专题，就把近三年的院线年度专题合起来当候选池，
     * 再由上层用详情页的首映日期自己切「即将上映 / 正在热映」两段。合并去重后条目比单一专题多一倍。
     */
    /**
     * 上映表候选池：三个院线专题是「策展种子」，后面再接电影频道首页——
     * 那一页天天在变，新定档的片不用等我们改这张表就会自己进来。
     */
    public static final String[] UPCOMING_SOURCES = {
            "/topic/detail/900-.html",   // 2027 院线
            "/topic/detail/646-.html",   // 2026 院线
            "/topic/detail/532-.html",   // 2025 院线
            "/channel/1.html"            // 电影频道首页：新片自动滚进来
    };

    private static List<Item> upCache;
    private static long upCacheAt;

    /** 候选池缓存 30 分钟：切「即将/热映」或换排序方向时不再重拉页面。 */
    public static synchronized List<Item> upcoming() {
        long now = System.currentTimeMillis();
        if (upCache != null && now - upCacheAt < 30 * 60 * 1000L) return new ArrayList<Item>(upCache);
        Map<String, Item> merged = new LinkedHashMap<String, Item>();
        for (String p : UPCOMING_SOURCES) {
            try {
                for (Item it : list(p)) {
                    if (!merged.containsKey(it.id)) merged.put(it.id, it);
                }
            } catch (Throwable ignore) {
            }
        }
        upCache = new ArrayList<Item>(merged.values());
        // 上限 180：每个条目后面都要抓一次详情页取首映日期，太多会被站点限流，也拖慢第一次「整理」
        if (upCache.size() > 180) upCache = new ArrayList<Item>(upCache.subList(0, 180));
        upCacheAt = now;
        return new ArrayList<Item>(upCache);
    }

    /** 专题合集页里的一条专题（策展片单）。 */
    public static List<Item> topics() throws IOException {
        String html = fetch("/topic/home.html");
        List<Item> out = new ArrayList<>();
        Matcher m = Pattern.compile("<a href=\"/topic/detail/(\\d+)-[^\"]*\"[^>]*>(.*?)</a>", Pattern.DOTALL).matcher(html);
        while (m.find()) {
            String name = "";
            Matcher t = Pattern.compile("class=\"h-item-tit[^\"]*\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(m.group(2));
            if (t.find()) name = strip(t.group(1));
            if (name.isEmpty()) name = strip(m.group(2));
            if (name.isEmpty() || name.length() > 40) continue;
            boolean dup = false;
            for (Item x : out) if (x.id.equals(m.group(1))) dup = true;
            if (dup) continue;
            Item it = new Item();
            it.id = m.group(1);
            it.title = name;
            Matcher pm = Pattern.compile("data-original=\"(/vod1/[^\"]+)\"").matcher(m.group(2));
            if (pm.find()) it.poster = pm.group(1);
            out.add(it);
            if (out.size() >= 120) break;
        }
        return out;
    }

    public static String topicPath(String id) {
        return "/topic/detail/" + id + "-.html";
    }

    // ---------- 榜单海报：榜行只给影片 id，海报要单独取一次详情页 ----------

    private static final Map<String, String> POSTER = new java.util.HashMap<>();
    private static final java.util.Set<String> NO_POSTER = new java.util.HashSet<>();
    private static boolean posterIdxLoaded = false;

    private static File posterIdx() {
        return new File(Cache.subdir("meta"), "posters.idx");
    }

    private static void loadPosterIdx() {
        BufferedReader r = null;
        try {
            File f = posterIdx();
            if (!f.exists()) return;
            r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                int i = line.indexOf('|');
                if (i <= 0 || i + 1 >= line.length()) continue;
                POSTER.put(line.substring(0, i), line.substring(i + 1));
            }
        } catch (Throwable ignore) {
        } finally {
            try { if (r != null) r.close(); } catch (IOException ignore) { }
        }
    }

    private static void appendPosterIdx(String id, String poster) {
        OutputStreamWriter w = null;
        try {
            w = new OutputStreamWriter(new FileOutputStream(posterIdx(), true), "UTF-8");
            w.write(id + "|" + poster + "\n");
        } catch (Throwable ignore) {
        } finally {
            try { if (w != null) w.close(); } catch (IOException ignore) { }
        }
    }

    /** 取某部影片的海报地址；取不到返回空串，并且记住不再重试。 */
    public static String posterOf(String id) {
        if (id == null || id.isEmpty()) return "";
        synchronized (POSTER) {
            String p = POSTER.get(id);
            if (p != null) return p;
            if (NO_POSTER.contains(id)) return "";
            if (!posterIdxLoaded) {
                posterIdxLoaded = true;
                loadPosterIdx();
                p = POSTER.get(id);
                if (p != null) return p;
            }
        }
        return info(id).poster;
    }

    // ---------- 影片元信息：首映日期 / 导演 / 主演（跟海报同一次详情页请求取回） ----------

    public static final class Info {
        public String poster = "", date = "", director = "", actors = "";
        public boolean ok = false;
    }

    private static final Map<String, Info> INFO = new java.util.HashMap<>();
    private static final java.util.Set<String> NO_INFO = new java.util.HashSet<>();
    private static boolean infoIdxLoaded = false;

    private static File infoIdx() {
        return new File(Cache.subdir("meta"), "info.idx");
    }

    private static void loadInfoIdx() {
        BufferedReader r = null;
        try {
            File f = infoIdx();
            if (!f.exists()) return;
            r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String[] a = line.split("\\|", -1);
                if (a.length < 5) continue;
                Info in = new Info();
                in.poster = a[1];
                in.date = a[2];
                in.director = cleanField(a[3]);
                in.actors = cleanField(a[4]);
                in.ok = true;
                INFO.put(a[0], in);
            }
        } catch (Throwable ignore) {
        } finally {
            try { if (r != null) r.close(); } catch (IOException ignore) { }
        }
    }

    /** 老版本缓存里可能残留被截断的 HTML 片段，含这些字符一律丢弃。 */
    private static String cleanField(String s) {
        if (s == null) return "";
        if (s.indexOf('"') >= 0 || s.indexOf('=') >= 0 || s.indexOf('<') >= 0 || s.indexOf('>') >= 0) return "";
        return s;
    }

    private static void appendInfoIdx(String id, Info in) {
        OutputStreamWriter w = null;
        try {
            w = new OutputStreamWriter(new FileOutputStream(infoIdx(), true), "UTF-8");
            w.write(id + "|" + in.poster + "|" + in.date + "|" + in.director + "|" + in.actors + "\n");
        } catch (Throwable ignore) {
        } finally {
            try { if (w != null) w.close(); } catch (IOException ignore) { }
        }
    }

    /** 首映日期 / 导演 / 主演；拿不到返回 ok=false，并记住不再重试。结果落盘，下次开机直接读。 */
    public static Info info(String id) {
        if (id == null || id.isEmpty()) return new Info();
        synchronized (INFO) {
            Info c = INFO.get(id);
            if (c != null) return c;
            if (NO_INFO.contains(id)) return new Info();
            if (!infoIdxLoaded) {
                infoIdxLoaded = true;
                loadInfoIdx();
                c = INFO.get(id);
                if (c != null) return c;
            }
        }
        Info in = null;
        try {
            in = parseInfo(fetch("/detail/" + id + ".html"));
            in.ok = true;
        } catch (Throwable ignore) {
        }
        synchronized (INFO) {
            if (in == null) {
                NO_INFO.add(id);
                return new Info();
            }
            INFO.put(id, in);
            if (!in.poster.isEmpty()) POSTER.put(id, in.poster);
            appendInfoIdx(id, in);
        }
        return in;
    }

    private static Info parseInfo(String html) {
        Info in = new Info();
        Matcher pm = Pattern.compile("data-original=\"(/vod1/vod/(?:cover|upload)/[^\"]+)\"").matcher(html);
        if (pm.find()) in.poster = pm.group(1);
        int k = html.indexOf("首映");
        if (k > 0) {
            Matcher dm = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})")
                    .matcher(html.substring(k, Math.min(html.length(), k + 400)));
            if (dm.find()) in.date = dm.group(1);
        }
        in.director = firstText(html, "导演:");
        in.actors = fewNames(html, "演员:", 3);
        return in;
    }

    /** 「导演:」这类字段后面的第一段纯文本。 */
    private static String firstText(String html, String key) {
        int i = html.indexOf(key);
        if (i < 0) return "";
        String seg = html.substring(i + key.length(), Math.min(html.length(), i + key.length() + 600));
        String[] ls = seg.replaceAll("<[^>]+>", "\n").replace("&nbsp;", " ").split("\n");
        for (String l : ls) {
            String t = l.trim();
            if (t.isEmpty() || t.equals(":") || t.equals("：") || t.equals("/")) continue;
            if (t.length() > 40) return "";
            if (t.indexOf('"') >= 0 || t.indexOf('=') >= 0 || t.indexOf('>') >= 0) return "";
            return t;
        }
        return "";
    }

    /** 演员列表取前 n 个名字，用「、」串起来。 */
    private static String fewNames(String html, String key, int n) {
        int i = html.indexOf(key);
        if (i < 0) return "";
        String seg = html.substring(i + key.length(), Math.min(html.length(), i + key.length() + 2400));
        int stop = seg.indexOf("首映");
        if (stop < 0) stop = seg.indexOf("片长");
        if (stop < 0) stop = seg.indexOf("备注");
        if (stop > 0) seg = seg.substring(0, stop);
        String[] parts = seg.replaceAll("<[^>]+>", "\n").split("[\n/]+");
        StringBuilder sb = new StringBuilder();
        int got = 0;
        for (String p : parts) {
            String t = p.trim();
            if (t.isEmpty() || t.equals(":") || t.equals("：") || t.length() > 20) continue;
            if (t.indexOf('"') >= 0 || t.indexOf('=') >= 0 || t.indexOf('<') >= 0
                    || t.indexOf('>') >= 0) continue;
            if (sb.length() > 0) sb.append("、");
            sb.append(t);
            if (++got >= n) break;
        }
        return sb.toString();
    }

    /** 榜单分组，比如「电影总榜」。 */
    public static final class Rank {
        public String title = "";
        public final List<Item> rows = new ArrayList<>();
    }

    /**
     * 列表页统一解析：频道页（module-item）、标签页（tl-item）、专题页（module-v-box）
     * 里面都是 a.v-item 卡片，所以按"详情链接"切块最稳，三种页面一套解析。
     */
    public static List<Item> list(String path) throws IOException {
        String html = fetch(path);
        List<Item> out = new ArrayList<>();
        Matcher a = Pattern.compile("<a href=\"/detail/(\\d+)\\.html\"[^>]*>").matcher(html);
        List<Integer> ids = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        while (a.find()) {
            ids.add(Integer.parseInt(a.group(1)));
            starts.add(a.end());
        }
        for (int i = 0; i < ids.size(); i++) {
            int s = starts.get(i);
            int e = (i + 1 < starts.size()) ? starts.get(i + 1) : html.length();
            String b = html.substring(s, Math.min(e, s + 4000));
            Item it = new Item();
            it.id = String.valueOf(ids.get(i));
            it.title = pickTitle(b);
            Matcher pm = Pattern.compile("data-original=\"(/vod1/[^\"]+)\"").matcher(b);
            if (pm.find()) it.poster = pm.group(1);
            Matcher bm = Pattern.compile("class=\"v-item-bottom\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(b);
            it.sub = bm.find() ? strip(bm.group(1)) : "";
            if (it.title.isEmpty() || looksFake(it.title)) continue;
            boolean dup = false;
            for (Item x : out) if (x.id.equals(it.id)) dup = true;
            if (dup) continue;
            out.add(it);
            if (out.size() >= 120) break;
        }
        return out;
    }

    /** 列表卡片里的标题被塞了多个，其中隐藏的和域名式的都是干扰项。 */
    private static String pickTitle(String block) {
        Matcher m = Pattern.compile("(<div class=\"v-item-title\"([^>]*)>(.*?)</div>)", Pattern.DOTALL).matcher(block);
        List<String> cand = new ArrayList<>();
        while (m.find()) {
            String attr = m.group(2);
            if (attr != null && attr.contains("display: none")) continue;
            String t = strip(m.group(3));
            if (!t.isEmpty()) cand.add(t);
        }
        for (String c : cand) if (!looksFake(c)) return c;
        if (cand.isEmpty()) {
            // 搜索页卡片没 v-item-title，标题藏在 <div class="title">
            Matcher s2 = Pattern.compile("<div class=\"title\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(block);
            if (s2.find()) {
                String t = strip(s2.group(1));
                if (!t.isEmpty() && !looksFake(t)) return t;
            }
        }
        return cand.isEmpty() ? "" : cand.get(0);
    }

    /** 排行榜：多个榜单分组，每组若干行。 */
    public static List<Rank> ranks() throws IOException {
        String html = fetch("/ranking/index.html");
        List<Rank> out = new ArrayList<>();
        String[] groups = html.split("class=\"rank-item\"");
        for (int i = 1; i < groups.length; i++) {
            String g = groups[i];
            Rank r = new Rank();
            Matcher tm = Pattern.compile("class=\"rank-item-header-title\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(g);
            if (tm.find()) r.title = strip(tm.group(1));
            Matcher rm = Pattern.compile(
                    "href=\"(/detail/\\d+\\.html)\"[^>]*class=\"rank-row\"(.*?)</a>", Pattern.DOTALL).matcher(g);
            while (rm.find()) {
                String row = rm.group(2);
                Item it = new Item();
                it.id = rm.group(1).replaceAll("\\D", "");
                Matcher tt = Pattern.compile("class=\"rank-row-title\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(row);
                Matcher st = Pattern.compile("class=\"rank-row-sub-title\"[^>]*>(.*?)</div>", Pattern.DOTALL).matcher(row);
                if (tt.find()) it.title = strip(tt.group(1));
                if (st.find()) it.sub = strip(st.group(1));
                if (!it.title.isEmpty()) r.rows.add(it);
            }
            if (!r.rows.isEmpty()) out.add(r);
        }
        return out;
    }

    /** 站点插入的假标题：域名点号 + 数学花体字母，正常片名不会长这样。 */
    static boolean looksFake(String s) {
        if (s.isEmpty()) return true;
        if (s.contains(".com") || s.contains(".net") || s.contains(".tv") || s.contains(".cc")) return true;
        int cjk = 0;
        for (char c : s.toCharArray()) if (c >= 0x4e00 && c <= 0x9fff) cjk++;
        return cjk == 0;
    }

    public static String strip(String s) {
        if (s == null) return "";
        s = s.replaceAll("(?s)<[^>]+>", "");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'");
        s = s.replaceAll("[\\s\\u00a0]+", " ").trim();
        s = s.replaceAll("^[\\s/|·、]+", "").replaceAll("[\\s/|·、]+$", "");
        return s;
    }
}
