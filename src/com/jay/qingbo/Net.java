package com.jay.qingbo;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.cert.X509Certificate;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 极简 HTTP 客户端：上游是普通 HTML，抓下来自己解析即可。
 *
 * 线路说明：同一站点在多个机房都有落点，调度会把域名解到不同机房，某些出口经常不通。
 * 这里先按落点直连（手写 Host/SNI），连不上逐个换下一个，全挂再退回系统 DNS 的普通请求。
 */
public final class Net {

    static {
        // 站点首字节其实很快（同机实测：复用连接 90ms，新建 TLS 要 0.7~2.5s），
        // 慢在每条请求都重新握手。把连接池放宽、复用时间拉长，长连接就能一直留着用。
        try {
            System.setProperty("http.keepAlive", "true");
            System.setProperty("http.maxConnections", "8");
            System.setProperty("http.keepAliveDuration", "60000");
        } catch (Throwable ignore) {
        }
    }

    public static final String HOST = Cfg.HOST_NAME;
    public static final String BASE = Cfg.BASE_URL;
    /** 最近一次取图时的 HTTP 状态码（0 = 连不上/超时），用来区分"这个地址真的没图"和"这次网络抖了"。 */
    private static volatile int imgCode = 0;
    public static int lastImgCode() { return imgCode; }
    /** 上次成功的资源域序号，下次先试它，避免每次都从第一个域开始白等。 */
    private static volatile int resPref = 0;

    public static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/131.0.0.0 Mobile Safari/537.36";

    /**
     * 节点池：同一站点在两套机房都有落点，链路会间歇性掐掉某一批 IP，
     * 所以两类都放进来轮着试。
     */
    private static final String[] DOMESTIC = Cfg.NODES;

    private static volatile int ipCursor = 0;

    /**
     * 走哪条路：0=还没定，1=域名直连（系统 DNS / 手机侧 Clash 之类），2=写死 IP 直连。
     * 手机上走域名这条路（系统里挂着 VPN/代理时由它分流），写死 IP 反而会被分到不通的节点上，
     * 所以先用域名，失败了再退回来，把结果记下来。
     */
    private static volatile int routeMode = 0;
    /**
     * 域名这条路刚失败的时刻。60 秒内不再先试域名、直接走 IP 落点，
     * 否则每个请求都要先白等一次连接超时，列表和详情就会一顿一顿地慢。
     */
    private static volatile long domainFailAt = 0;
    private static volatile boolean domestic = true;
    private static volatile boolean trustInstalled = false;
    private static volatile SSLSocketFactory looseFactory = null;
    private static java.net.Proxy proxy = null;   // 「我的-线路-自定义代理」填的出口

    private Net() {
    }

    // ---------------- 线路开关 ----------------

    public static void setDomestic(boolean v) {
        domestic = v;
    }

    public static boolean domestic() {
        return domestic;
    }

    public static String lastIp() {
        return DOMESTIC[ipCursor];
    }

    /** 传 "host:port" 或 "http://host:port"；空串=直连。 */
    public static void applyProxy(String v) {
        proxy = null;
        if (v == null) return;
        String t = v.trim();
        if (t.isEmpty()) return;
        if (t.startsWith("http://")) t = t.substring(7);
        if (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        int i = t.lastIndexOf(':');
        if (i <= 0 || i == t.length() - 1) return;
        try {
            String host = t.substring(0, i);
            int port = Integer.parseInt(t.substring(i + 1));
            proxy = new java.net.Proxy(java.net.Proxy.Type.HTTP, new java.net.InetSocketAddress(host, port));
        } catch (Throwable ignore) {
        }
    }

    public static boolean hasProxy() {
        return proxy != null;
    }

    /** 给直播源这类"非站点"请求复用同一个出口代理。 */
    public static java.net.Proxy proxyOrNull() {
        return proxy;
    }

    /** 一键把「线路」设置应用到网络层。 */
    public static void applyLine(String mode, String proxyValue) {
        boolean isProxy = "proxy".equals(mode) && proxyValue != null && !proxyValue.trim().isEmpty();
        applyProxy(isProxy ? proxyValue : null);
        setDomestic(!"dns".equals(mode) && !isProxy);
    }

    /** 流媒体服务器是 IP + 证书主机名对不上，Android 默认会拒；这里整体放宽。 */
    public static synchronized void installTrustAll() {
        if (trustInstalled) return;
        try {
            SSLSocketFactory f = loose();
            javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(f);
            javax.net.ssl.HttpsURLConnection.setDefaultHostnameVerifier((host, session) -> true);
            trustInstalled = true;
        } catch (Throwable ignore) {
        }
    }

    private static synchronized SSLSocketFactory loose() {
        if (looseFactory != null) return looseFactory;
        try {
            TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tm, new java.security.SecureRandom());
            looseFactory = ctx.getSocketFactory();
        } catch (Throwable t) {
            looseFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        }
        return looseFactory;
    }

    // ---------------- 对外接口 ----------------

    /**
     * 启动时先在后台开一条到站点的连接：把 DNS 与 TLS 握手这些固定开销挪到开屏那两秒里，
     * 首屏几个列表请求回来时就能直接复用这条连接。
     */
    public static void warmUp() {
        try {
            new Thread(() -> {
                try { getPlain(BASE + "/", BASE + "/"); } catch (Throwable ignore) { }
            }, "net-warm").start();
        } catch (Throwable ignore) {
        }
    }

    public static String get(String url) throws IOException {
        return get(url, BASE + "/");
    }

    public static String get(String url, String referer) throws IOException {
        String path = pathOf(url);
        if (proxy == null && path != null) {
            // 先走域名（和官方 App 一致，手机上有 VPN/Clash 时这条路才通）
            boolean domainCool = System.currentTimeMillis() - domainFailAt < 60000L;
            if (routeMode != 2 && !domainCool) {
                try {
                    String ok = getPlain(BASE + path, referer);
                    routeMode = 1;
                    domainFailAt = 0;
                    return ok;
                } catch (IOException e) {
                    domainFailAt = System.currentTimeMillis();
                    if (routeMode == 1) routeMode = 0;
                }
            }
            if (domestic) {
                try {
                    String ok = siteGet(path, referer);
                    routeMode = 2;
                    return ok;
                } catch (IOException e) {
                    routeMode = 0;
                    throw e;
                }
            }
            return getPlain(BASE + path, referer);
        }
        return getPlain(url, referer);
    }

    /** 封面/海报的资源域（主域对同一路径回 403，图片要走这几个域）。 */
    private static final String[] RES = Cfg.RES_HOSTS;

    /**
     * 各资源域实测可用的 IP 落点：家用宽带对国内边缘节点的图床会 RST/503，
     * 而站点主域走的是写死 IP 的境外落点，所以图片也按同样的思路直连 IP + 手写 SNI/Host。
     */
    private static final String[][] RES_IP = Cfg.RES_NODES;

    /** 取一张资源图：先按落点直连，再走系统 DNS，最后用 DoH 解出来的 IPv4 兜底。 */
    private static byte[] imageHost(String host, int idx, String path) {
        // 手机挂着 Clash/VPN 时，域名这条路（由它分流）通常能通，写死 IP 会落到不通的节点
        if (routeMode != 2) {
            byte[] pb = imageBytesPlain("https://" + host + path);
            if (pb != null && pb.length > 1024) {
                routeMode = 1;
                return pb;
            }
        }
        String[] ips = RES_IP[idx];
        for (int i = 0; i < ips.length; i++) {
            try {
                Resp r = rawHost(ips[i], host, path, BASE + "/");
                imgCode = r.code;
                if (r.code == 200 && r.body.length > 1024) {
                    routeMode = 2;
                    return r.body;
                }
            } catch (IOException e) {
            }
        }
        byte[] b = imageBytesPlain("https://" + host + path);
        if (b != null && b.length > 1024) return b;
        for (String ip : dohA(host)) {
            try {
                Resp r = rawHost(ip, host, path, BASE + "/");
                if (r.code == 200 && r.body.length > 1024) return r.body;
            } catch (IOException ignore) {
            }
        }
        return null;
    }

    /** 用阿里/Cloudflare 的 DoH 拿 IPv4：DNS 被污染时还能拿到真落点。 */
    private static java.util.List<String> dohA(String host) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String[] eps = {
                "https://223.5.5.5/resolve?name=" + host + "&type=A",
                "https://1.1.1.1/dns-query?name=" + host + "&type=A"
        };
        for (String ep : eps) {
            byte[] b = imageBytesPlain(ep);
            if (b == null || b.length == 0) continue;
            try {
                String js = new String(b, "UTF-8");
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\"data\"\\s*:\\s*\"(\\d+\\.\\d+\\.\\d+\\.\\d+)\"").matcher(js);
                while (m.find()) {
                    String ip = m.group(1);
                    if (!out.contains(ip)) out.add(ip);
                }
            } catch (Throwable ignore) {
            }
            if (!out.isEmpty()) return out;
        }
        return out;
    }

    public static Bitmap image(String url, int maxW) {
        if (url == null || url.isEmpty()) return null;
        if (url.startsWith("//")) url = "https:" + url;
        if (url.startsWith("/")) {
            for (int k = 0; k < RES.length; k++) {
                int i = (resPref + k) % RES.length;
                byte[] b = imageHost(RES[i], i, url);
                if (b != null && b.length > 1024) {
                    Bitmap bm = decode(b, maxW);
                    if (bm != null) {
                        resPref = i;
                        return bm;
                    }
                }
            }
            url = BASE + url;
        }
        byte[] data = null;
        String path = pathOf(url);
        if (routeMode != 2) data = imageBytesPlain(url);
        if (data == null && proxy == null && domestic && path != null) {
            for (int k = 0; k < DOMESTIC.length && data == null; k++) {
                int idx = (ipCursor + k) % DOMESTIC.length;
                try {
                    Resp r = raw(DOMESTIC[idx], path, BASE + "/");
                    if (r.code == 200) data = r.body;
                } catch (IOException ignore) {
                }
            }
        }
        if (data == null) data = imageBytesPlain(url);
        if (data == null || data.length == 0) return null;
        return decode(data, maxW);
    }

    private static Bitmap decode(byte[] data, int maxW) {
        if (data == null || data.length == 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0) return null;
            int sample = 1;
            while (maxW > 0 && o.outWidth / (sample * 2) >= maxW) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 国内直连 ----------------

    /** 只认本站 URL，返回 path?query；其它域名返回 null 交给普通请求。 */
    private static String pathOf(String url) {
        if (url == null) return null;
        String t = url;
        if (t.startsWith(BASE)) t = t.substring(BASE.length());
        else if (t.startsWith("https://" + HOST)) t = t.substring(("https://" + HOST).length());
        else if (t.startsWith("http://" + HOST)) t = t.substring(("http://" + HOST).length());
        else return null;
        if (!t.startsWith("/")) t = "/" + t;
        return t;
    }

    private static String siteGet(String path, String referer) throws IOException {
        String cur = path;
        IOException last = null;
        for (int hop = 0; hop < 4; hop++) {
            Resp r = null;
            last = null;
            for (int k = 0; k < DOMESTIC.length && r == null; k++) {
                int idx = (ipCursor + k) % DOMESTIC.length;
                try {
                    Resp cand = raw(DOMESTIC[idx], cur, referer);
                    if (cand.code == 200 || (cand.code >= 300 && cand.code < 400)) {
                        ipCursor = idx;
                        r = cand;
                    } else {
                        last = new IOException("HTTP " + cand.code);
                    }
                } catch (IOException e) {
                    last = e;
                }
            }
            if (r == null) {
                // 国内节点全挂：退回系统解析（4G/其他宽带通常能通），仍不行才算失败
                return getPlain(BASE + cur, referer);
            }
            if (r.code == 200) return r.text();
            String loc = r.header("location");
            if (loc == null) throw new IOException("重定向没有 Location");
            String next = pathOf(loc.startsWith("http") ? loc : BASE + (loc.startsWith("/") ? "" : "/") + loc);
            if (next == null) throw new IOException("重定向到站外：" + loc);
            cur = next;
        }
        throw new IOException("重定向层数过多");
    }

    /** 手写一条 TLS 请求：目标 IP + SNI/Host 都必须给（网关按 Host 路由）。 */
    private static Resp raw(String ip, String path, String referer) throws IOException {
        return rawHost(ip, HOST, path, referer);
    }

    /** 同上，但 SNI/Host 可指定，图床这类独立域名靠它绕开坏 DNS。 */
    private static Resp rawHost(String ip, String host, String path, String referer) throws IOException {
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(ip, 443), 5000);
            raw.setSoTimeout(12000);
            raw.setTcpNoDelay(true);
            SSLSocket s = (SSLSocket) loose().createSocket(raw, host, 443, true);
            s.setSoTimeout(12000);
            s.startHandshake();
            StringBuilder h = new StringBuilder();
            h.append("GET ").append(path).append(" HTTP/1.1\r\n");
            h.append("Host: ").append(host).append("\r\n");
            h.append("User-Agent: ").append(UA).append("\r\n");
            h.append("Accept: text/html,application/xhtml+xml,image/avif,image/webp,image/*,*/*;q=0.8\r\n");
            h.append("Accept-Language: zh-CN,zh;q=0.9\r\n");
            h.append("Accept-Encoding: gzip\r\n");
            h.append("Referer: ").append(referer == null || referer.isEmpty() ? BASE + "/" : referer).append("\r\n");
            h.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(h.toString().getBytes("UTF-8"));
            out.flush();
            Resp r = readResp(s.getInputStream());
            try { s.close(); } catch (Exception ignore) { }
            return r;
        } finally {
            try { raw.close(); } catch (Exception ignore) { }
        }
    }

    private static final class Resp {
        int code;
        String[] heads;          // "name: value"
        byte[] body = new byte[0];

        String header(String name) {
            for (String h : heads) {
                int i = h.indexOf(':');
                if (i > 0 && h.substring(0, i).trim().equalsIgnoreCase(name)) return h.substring(i + 1).trim();
            }
            return null;
        }

        String text() throws IOException {
            return new String(body, "UTF-8");
        }
    }

    private static Resp readResp(InputStream in) throws IOException {
        Resp r = new Resp();
        String status = readLine(in);
        if (status == null) throw new IOException("空响应");
        String[] sp = status.split(" ");
        if (sp.length < 2) throw new IOException("响应异常：" + status);
        try { r.code = Integer.parseInt(sp[1].trim()); } catch (Exception e) { throw new IOException("响应异常：" + status); }
        java.util.List<String> hs = new java.util.ArrayList<>();
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) hs.add(line);
        r.heads = hs.toArray(new String[0]);
        boolean chunked = false;
        String ce = r.header("content-encoding");
        for (String h : r.heads) {
            if (h.toLowerCase().startsWith("transfer-encoding:") && h.toLowerCase().contains("chunked")) chunked = true;
        }
        byte[] body = chunked ? readChunked(in) : readToEnd(in);
        if (ce != null && ce.toLowerCase().contains("gzip")) {
            try {
                GZIPInputStream gz = new GZIPInputStream(new java.io.ByteArrayInputStream(body));
                body = readToEnd(gz);
            } catch (Exception ignore) {
            }
        }
        r.body = body;
        return r;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') bo.write(c);
            if (bo.size() > 8192) break;
        }
        if (c == -1 && bo.size() == 0) return null;
        return bo.toString("UTF-8");
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) break;
            sizeLine = sizeLine.trim();
            int semi = sizeLine.indexOf(';');
            if (semi > 0) sizeLine = sizeLine.substring(0, semi);
            if (sizeLine.isEmpty()) continue;
            int n;
            try { n = Integer.parseInt(sizeLine, 16); } catch (Exception e) { break; }
            if (n <= 0) break;
            byte[] buf = new byte[n];
            int off = 0;
            while (off < n) {
                int got = in.read(buf, off, n - off);
                if (got <= 0) break;
                off += got;
            }
            bo.write(buf, 0, off);
            readLine(in); // 尾随 CRLF
        }
        return bo.toByteArray();
    }

    private static byte[] readToEnd(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    // ---------------- 普通线路（系统 DNS / 代理） ----------------

    private static String getPlain(String url, String referer) throws IOException {
        String cur = url;
        for (int hop = 0; hop < 5; hop++) {
            URL u = new URL(cur);
            HttpURLConnection c = (HttpURLConnection) (proxy == null ? u.openConnection() : u.openConnection(proxy));
            c.setRequestMethod("GET");
            c.setConnectTimeout(4000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            c.setRequestProperty("Referer", referer);
            c.setRequestProperty("Accept-Encoding", "gzip");
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("重定向没有 Location");
                cur = loc.startsWith("http") ? loc : new URL(new URL(cur), loc).toString();
                continue;
            }
            if (code != 200) {
                try {
                    InputStream es = c.getErrorStream();
                    if (es != null) es.close();
                } catch (Exception ignore) {
                }
                c.disconnect();
                throw new IOException("HTTP " + code);
            }
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
            String body = new String(readToEnd(in), "UTF-8");
            // 这里绝对不能 disconnect：一断连接就得重新 DNS + TLS 握手（0.7~2.5s），
            // 读干并关闭输入流即可，连接会回到池里给下一条请求复用（首字节 90ms 级）。
            return body;
        }
        throw new IOException("重定向层数过多");
    }

    private static byte[] imageBytesPlain(String url) {
        try {
            HttpURLConnection c = (HttpURLConnection) (proxy == null ? new URL(url).openConnection()
                    : new URL(url).openConnection(proxy));
            c.setConnectTimeout(12000);
            c.setReadTimeout(18000);
            c.setRequestProperty("User-Agent", UA);
            // Referer 只对本站图床有效，别家图床塞错 Referer 会直接 403
            if (url != null && (url.contains(HOST) || url.startsWith(BASE))) {
                c.setRequestProperty("Referer", BASE + "/");
            }
            if (c.getResponseCode() != 200) return null;
            return readToEnd(c.getInputStream());
        } catch (Throwable t) {
            return null;
        }
    }
}
