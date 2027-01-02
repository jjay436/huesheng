package com.jay.qingbo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 主界面：顶栏 品牌 + 搜索框，下面一排可横滑的频道 tab，
 * 首页是「顶部大图轮播 + 每日推荐横排 + 分段横排」，底部 4 个 tab：首页 / 发现 / 看啥片 / 我的。
 *
 * 只搬结构，不搬推广：原 App 首页那面 5×5 广告图标墙、开屏轮播广告、底栏"游戏"（博彩小游戏）
 * 一律不做；原 App 顶部 tab 末尾的"福利"也不做。
 */
public class HomeActivity extends Activity {


    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    /** 封面图专用池：宫格里几十上百张图不能跟取播地址、拉列表抢同一批线程。 */
    private final ExecutorService imgPool = Executors.newFixedThreadPool(6);
    /** B 站取地址在飞，防连点重复开页。 */
    private boolean biliPicking;
    /** 直播页的重绘入口（分组切换/探测出结果后局部刷新用）。 */
    private Runnable livePaint;
    /** 本次进程已经探过的台名，探过就不再重复探，避免来回切分组时反复扫地址。 */
    private final java.util.Set<String> livePinged = new java.util.HashSet<String>();
    /** 可用性探测在飞。 */
    private boolean livePingBusy;
    /** 本次进程最多探多少个台，防止几百条地址把流量和时间都吃光。 */
    private int livePingBudget = 60;
    /** 上映表：true = 只看即将上映（默认），false = 正在热映。 */
    private boolean upSoon = true;
    /** 上映表排序方向：true = 按上映时间正序（最早的先），false = 倒序（最新的先）。 */
    private boolean upAsc = true;
    private final Map<String, List<Site.Item>> cache = new HashMap<String, List<Site.Item>>();
    private final Map<String, List<Site.Rank>> rankCache = new HashMap<String, List<Site.Rank>>();

    private FrameLayout root;
    private FrameLayout contentBox;
    private FrameLayout overlay;
    private LinearLayout tabBar;
    private HorizontalScrollView tabScroll;
    private HorizontalScrollView subScroll;
    private LinearLayout subRow;
    private int subIdx = 0;   // 0=全部，其余下标对应 Site.subTabs

    private LinearLayout homeCol;      // 首页滚动内容
    private ScrollView homeScroll;
    private LinearLayout discCol;      // 发现
    private LinearLayout feedCol;      // 看啥片
    private LinearLayout mineCol;      // 我的
    private LinearLayout mineHead;
    private LinearLayout favCount;
    private LinearLayout liveCol;      // 直播（底栏最后一位）
    private ScrollView liveScroll;

    private int page = 0;              // 0 首页 1 发现 2 看啥片 3 我的 4 直播
    private int topTab = 0;
    private int discTab = 0;
    private int feedTab = 0;
    private int seq = 0;

    private final TextView[] tabLabels = new TextView[10];
    /** 底栏顺序 → 页面索引：首页 0 / 发现 1 / 看啥片 2 / 直播 3 / 我的 4（我的固定最右）。 */
    private static final int[] NAV_PAGE = {0, 1, 2, 3, 4};
    /** 底栏顺序 → 图标：0 房子 / 1 菱形 / 2 点赞 / 4 电视 / 3 人。 */
    private static final int[] NAV_ICO = {0, 1, 2, 4, 3};
    /** 首页「B站」分类里当前选中的分区。 */
    private String biliGroup;
    private final LinearLayout[] navItems = new LinearLayout[5];
    private final Ico[] navIco = new Ico[5];
    private final TextView[] navLabel = new TextView[5];

    private ScrollView feedScroll;
    private ScrollView discScroll;
    private Feed feed;
    private Runnable heroTick;

    private TextView limitTip;
    private Runnable limitRetry;
    private int limitTries = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Net.applyLine(Prefs.line(this), Prefs.proxy(this));
        Net.installTrustAll();
        Net.warmUp();                 // 开屏这几秒先把到站点的长连接握好，首屏请求直接复用
        Cache.init(this);
        Site.warmAll(() -> runOnUiThread(this::refreshTopicRows));
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, 0);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        setContentView(root);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(Ui.BG);
        root.addView(shell, new FrameLayout.LayoutParams(-1, -1));

        shell.addView(buildTopBar());
        shell.addView(buildTabBar());

        SwipeBox box = new SwipeBox(this);
        contentBox = box;
        box.setListener(dir -> { if (page == 0) switchTop(dir); });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, 0, 1);
        shell.addView(contentBox, clp);

        shell.addView(buildNav());

        limitTip = Ui.label(this, "站点暂时限流，正在自动重试…", 12, 0xFFFFFFFF, false);
        limitTip.setGravity(Gravity.CENTER);
        Ui.padding(limitTip, this, 14, 8, 14, 8);
        limitTip.setBackground(Ui.round(this, 0xFF2A2A2E, 18));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2);
        tlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tlp.bottomMargin = Ui.dp(this, 92);
        limitTip.setLayoutParams(tlp);
        limitTip.setVisibility(View.GONE);
        root.addView(limitTip);

        overlay = new FrameLayout(this);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        buildHomeView();
        buildDiscView();
        buildFeedView();
        buildLiveView();      // 排在「我的」之前：contentBox 子 view 索引必须等于页面索引
        buildMineView();
        applyIntent(getIntent());
        syncTabStyle();
        scrollTabIntoView(topTab);

        if (b == null && getIntent().getStringExtra("kw") != null) openSearch(getIntent().getStringExtra("kw"));
    }

    /** 调试/外部入口：--ei page 0..4 --ei tab 0..9 --es kw 关键词。 */
    private void applyIntent(Intent in) {
        int tb = in.getIntExtra("tab", -1);
        if (tb >= 0 && tb < Site.TOP_TABS.length) topTab = tb;
        int pg = in.getIntExtra("page", 0);
        if (pg < 0 || pg > 4) pg = 0;
        if (in.getIntExtra("disc", -1) >= 0) discTab = Math.max(0, Math.min(4, in.getIntExtra("disc", 0)));
        setPage(pg);
    }

    // ===================== 顶栏 / tab / 底栏 =====================

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.BG);
        Ui.padding(bar, this, 14, 10, 14, 8);

        TextView logo = Ui.label(this, "汇声", 19, Ui.TEXT, true);
        logo.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        bar.addView(logo);

        LinearLayout field = new LinearLayout(this);
        field.setOrientation(LinearLayout.HORIZONTAL);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(Ui.round(this, 0xFF1B1B1F, 16));
        Ui.padding(field, this, 12, 0, 10, 0);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, Ui.dp(this, 32), 1);
        flp.leftMargin = Ui.dp(this, 12);
        bar.addView(field, flp);
        TextView hint = Ui.label(this, "搜索您想看的影片", 13, 0xFF7C7C82, false);
        field.addView(hint, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView mag = new ImageView(this);
        mag.setImageResource(R.drawable.ic_search);
        field.addView(mag, new LinearLayout.LayoutParams(Ui.dp(this, 15), Ui.dp(this, 15)));
        field.setOnClickListener(v -> openSearch(""));
        return bar;
    }

    private View buildTabBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(Ui.BG);

        tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabBar.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        tabScroll.addView(tabBar, new HorizontalScrollView.LayoutParams(-2, -1));
        wrap.addView(tabScroll, new LinearLayout.LayoutParams(-1, Ui.dp(this, 38)));

        subScroll = new HorizontalScrollView(this);
        subScroll.setHorizontalScrollBarEnabled(false);
        subScroll.setVisibility(View.GONE);
        subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        subRow.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 10));
        subScroll.addView(subRow, new HorizontalScrollView.LayoutParams(-2, -1));
        wrap.addView(subScroll, new LinearLayout.LayoutParams(-1, Ui.dp(this, 40)));

        for (int i = 0; i < Site.TOP_TABS.length; i++) {
            final int idx = i;
            TextView t = Ui.label(this, Site.TOP_TABS[i][0], 15, 0xFFB6B6BC, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Ui.dp(this, 22);
            t.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            t.setOnClickListener(v -> {
                if (topTab == idx && page == 0) return;
                topTab = idx;
                subIdx = 0;
                setPage(0);
                renderSub();
                renderHome();
                syncTabStyle();
                scrollTabIntoView(idx);
            });
            tabLabels[i] = t;
            tabBar.addView(t, lp);
        }
        return wrap;
    }

    private View buildNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(0xFF0B0B0D);
        nav.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 16));
        String[] names = {"首页", "发现", "看啥片", "直播", "我的"};
        for (int i = 0; i < 5; i++) {
            final int idx = NAV_PAGE[i];
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            Ico ic = new Ico(this, NAV_ICO[i]);
            item.addView(ic, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
            TextView lb = Ui.label(this, names[i], 10, Ui.SUB, false);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-2, -2);
            llp.topMargin = Ui.dp(this, 3);
            item.addView(lb, llp);
            item.setOnClickListener(v -> setPage(idx));
            navItems[i] = item;
            navIco[i] = ic;
            navLabel[i] = lb;
            nav.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        }
        return nav;
    }

    /** 底栏小图标：自家画的，不用图片资源。 */
    static class Ico extends View {
        private final int type;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean on;

        Ico(Context c, int type) {
            super(c);
            this.type = type;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void setOn(boolean b) {
            on = b;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            float u = Math.min(w, h) / 24f;
            p.setColor(on ? Ui.ACCENT : 0xFF9A9AA0);
            p.setStrokeWidth(1.9f * u);
            cv.save();
            cv.translate(w / 2f - 12 * u, h / 2f - 12 * u);
            Path pa = new Path();
            if (type == 0) {                       // 首页：房子
                pa.moveTo(3 * u, 10 * u);
                pa.lineTo(12 * u, 3 * u);
                pa.lineTo(21 * u, 10 * u);
                pa.lineTo(21 * u, 20 * u);
                pa.lineTo(3 * u, 20 * u);
                pa.close();
                cv.drawPath(pa, p);
            } else if (type == 1) {                // 发现：菱形
                pa.moveTo(12 * u, 2.5f * u);
                pa.lineTo(21.5f * u, 12 * u);
                pa.lineTo(12 * u, 21.5f * u);
                pa.lineTo(2.5f * u, 12 * u);
                pa.close();
                cv.drawPath(pa, p);
                p.setStyle(Paint.Style.FILL);
                p.setAlpha(on ? 255 : 90);
                cv.drawCircle(12 * u, 12 * u, 2.6f * u, p);
                p.setStyle(Paint.Style.STROKE);
                p.setAlpha(255);
            } else if (type == 2) {                // 看啥片：点赞
                pa.moveTo(4 * u, 10 * u);
                pa.lineTo(8 * u, 10 * u);
                pa.lineTo(8 * u, 21 * u);
                pa.lineTo(4 * u, 21 * u);
                pa.close();
                cv.drawPath(pa, p);
                Path pb = new Path();
                pb.moveTo(10 * u, 10 * u);
                pb.lineTo(13 * u, 3 * u);
                pb.quadTo(15.5f * u, 4 * u, 15.5f * u, 7 * u);
                pb.lineTo(15.5f * u, 9 * u);
                pb.lineTo(20 * u, 9 * u);
                pb.lineTo(20 * u, 18 * u);
                pb.lineTo(15.5f * u, 21 * u);
                pb.lineTo(10 * u, 21 * u);
                pb.close();
                cv.drawPath(pb, p);
            } else if (type == 3) {                // 我的：人
                cv.drawCircle(12 * u, 8 * u, 4 * u, p);
                RectF r = new RectF(4 * u, 15 * u, 20 * u, 27 * u);
                cv.drawArc(r, 180, 180, false, p);
            } else {                               // 直播：电视 + 播放三角
                RectF r = new RectF(3 * u, 5 * u, 21 * u, 17.5f * u);
                cv.drawRoundRect(r, 2.2f * u, 2.2f * u, p);
                Path pv = new Path();
                pv.moveTo(8.6f * u, 2 * u);
                pv.lineTo(12 * u, 5 * u);
                pv.lineTo(15.4f * u, 2 * u);
                cv.drawPath(pv, p);
                cv.drawLine(9.5f * u, 20.5f * u, 14.5f * u, 20.5f * u, p);
                Path tr = new Path();
                tr.moveTo(10.2f * u, 8.6f * u);
                tr.lineTo(15.4f * u, 11.2f * u);
                tr.lineTo(10.2f * u, 13.8f * u);
                tr.close();
                p.setStyle(Paint.Style.FILL);
                cv.drawPath(tr, p);
                p.setStyle(Paint.Style.STROKE);
            }
            cv.restore();
        }
    }

    // ===================== 页面骨架 =====================

    private void buildHomeView() {
        homeScroll = new ScrollView(this);
        homeScroll.setVerticalScrollBarEnabled(false);
        homeCol = new LinearLayout(this);
        homeCol.setOrientation(LinearLayout.VERTICAL);
        homeCol.setPadding(0, 0, 0, Ui.dp(this, 18));
        homeScroll.addView(homeCol, new ScrollView.LayoutParams(-1, -2));
        homeScroll.setOnScrollChangeListener((v, sx, sy, osx, osy) -> maybeMore());
        contentBox.addView(homeScroll, new FrameLayout.LayoutParams(-1, -1));
    }

    private void buildDiscView() {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        discCol = new LinearLayout(this);
        discCol.setOrientation(LinearLayout.VERTICAL);
        sv.setOnScrollChangeListener((v, sx, sy, osx, osy) -> maybeMore());
        discScroll = sv;
        sv.addView(discCol, new ScrollView.LayoutParams(-1, -2));
        contentBox.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        renderDisc();
    }

    private void buildFeedView() {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        feedCol = new LinearLayout(this);
        feedCol.setOrientation(LinearLayout.VERTICAL);
        sv.setOnScrollChangeListener((v, sx, sy, osx, osy) -> maybeMore());
        feedScroll = sv;
        sv.addView(feedCol, new ScrollView.LayoutParams(-1, -2));
        contentBox.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        renderFeed();
    }

    private void buildMineView() {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        mineCol = new LinearLayout(this);
        mineCol.setOrientation(LinearLayout.VERTICAL);
        sv.addView(mineCol, new ScrollView.LayoutParams(-1, -2));
        contentBox.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        renderMine();
    }

    /** 底栏最后一位：直播。同一套分组胶囊 + 台标宫格，进页时才画。 */
    private void buildLiveView() {
        liveScroll = new ScrollView(this);
        liveScroll.setVerticalScrollBarEnabled(false);
        liveCol = new LinearLayout(this);
        liveCol.setOrientation(LinearLayout.VERTICAL);
        liveCol.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 18));
        liveScroll.addView(liveCol, new ScrollView.LayoutParams(-1, -2));
        contentBox.addView(liveScroll, new FrameLayout.LayoutParams(-1, -1));
    }

    private void setPage(int p) {
        page = p;
        if (subScroll != null && p != 0) subScroll.setVisibility(View.GONE);
        for (int i = 0; i < 5; i++) {
            boolean on = NAV_PAGE[i] == p;
            contentBox.getChildAt(i).setVisibility(i == p ? View.VISIBLE : View.GONE);
            navIco[i].setOn(on);
            navLabel[i].setTextColor(on ? Ui.ACCENT : Ui.SUB);
        }
        tabScroll.setVisibility(p == 0 ? View.VISIBLE : View.GONE);
        if (p == 0) {
            renderSub();
            renderHome();
            syncTabStyle();
        } else {
            stopHero();
            if (p == 1) renderDisc();
            if (p == 2) renderFeed();
            if (p == 3) liveBoard(liveCol);
            if (p == 4) renderMine();
        }
    }

    /** 左右滑动切顶部分类：dir=1 下一类，-1 上一类。 */
    private void switchTop(int dir) {
        int n = Site.TOP_TABS.length;
        int t = topTab + dir;
        if (t < 0 || t >= n) return;
        topTab = t;
        subIdx = 0;
        renderSub();
        renderHome();
        syncTabStyle();
        scrollTabIntoView(t);
    }

    /** 顶部 tab 条滚到当前项（布局还没量完时先 post，否则 getLeft() 全是 0 不会滚）。 */
    private void scrollTabIntoView(int t) {
        if (tabScroll == null || t < 0 || t >= tabLabels.length) return;
        final int tt = t;
        tabScroll.post(() -> {
            TextView v = tabLabels[tt];
            if (v == null) return;
            tabScroll.smoothScrollTo(Math.max(0, v.getLeft() - Ui.dp(this, 60)), 0);
        });
    }

    private void syncTabStyle() {
        for (int i = 0; i < tabLabels.length; i++) {
            if (tabLabels[i] == null) continue;
            boolean on = i == topTab;
            tabLabels[i].setTextColor(on ? Ui.ACCENT : 0xFFB6B6BC);
            tabLabels[i].setTypeface(Typeface.create(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL));
        }
    }

    // ===================== 数据 =====================

    private List<Site.Item> cached(String path) {
        synchronized (cache) {
            return cache.get(path);
        }
    }

    private void load(final String path, final Loader cb) {
        load(path, cb, false);
    }

    private void load(final String path, final Loader cb, final boolean force) {
        List<Site.Item> mem = cached(path);
        if (mem != null) {
            cb.done(mem);
            return;
        }
        // 先用装机自带/上次的快照秒出画面，网络结果回来再刷新（站点会限流，不能干等）
        List<Site.Item> snap = Cache.read(path);
        boolean haveSnap = snap != null && !snap.isEmpty();
        if (haveSnap) cb.done(snap);
        if (haveSnap && !force && Cache.fresh(path)) {
            synchronized (cache) {
                cache.put(path, snap);
            }
            return;
        }
        final boolean seeded = haveSnap;
        final int my = ++seq;
        pool.execute(() -> {
            List<Site.Item> r = null;
            boolean limited = false;
            try {
                r = Site.list(path);
                Cache.write(path, r);
            } catch (Throwable t) {
                limited = String.valueOf(t.getMessage()).contains("限流");
            }
            if (my < seq - 2) return;
            if (r == null || r.isEmpty()) {
                if (limited && !seeded) ui.post(this::showLimited);
                return;
            }
            synchronized (cache) {
                cache.put(path, r);
            }
            final List<Site.Item> fr = r;
            final boolean fl = limited;
            ui.post(() -> {
                cb.done(fr);
                if (fl) showLimited();
                else if (limitTip != null && limitTip.getVisibility() == View.VISIBLE) clearLimitTip();
            });
        });
    }

    private void showLimited() {
        if (limitTip == null) return;
        limitTip.setVisibility(View.VISIBLE);
        limitTip.setText("站点暂时限流，正在自动重试…");
        if (limitRetry != null) ui.removeCallbacks(limitRetry);
        if (limitTries >= 8) {
            limitTip.setText("站点暂时限流，稍后点一下刷新");
            limitTip.setOnClickListener(v -> retryNow());
            return;
        }
        limitRetry = () -> {
            limitTries++;
            retryNow();
        };
        ui.postDelayed(limitRetry, 20000);
    }

    private void retryNow() {
        synchronized (cache) {
            cache.clear();
        }
        if (topTab >= 0 && topTab < Site.TOP_TABS.length) cache.remove(Site.TOP_TABS[topTab][1]);
        if (limitTip != null) limitTip.setVisibility(View.GONE);
        seq++;
        if (page == 0) renderHome();
        else if (page == 1) renderDisc();
        else if (page == 2) renderFeed();
    }

    private void clearLimitTip() {
        limitTries = 0;
        if (limitRetry != null) ui.removeCallbacks(limitRetry);
        if (limitTip != null) {
            limitTip.setOnClickListener(null);
            limitTip.setVisibility(View.GONE);
        }
    }

    private interface Loader {
        void done(List<Site.Item> items);
    }

    /** 一屏数据 + 继续往下拼的状态（站点不给分页，只能换同题材的源接着拼）。 */
    private interface Cond {
        boolean ok();
    }

    private static final class Feed {
        static final int MAX_ITEMS = 1200;   // 单页最多堆这么多，防止无限滑
        static final int MAX_PAGES = 10;     // 每个专题最多翻 10 页（一页 48 条）
        LinearLayout box;
        TextView count;
        TextView foot;
        ScrollView scroll;
        java.util.ArrayList<String> chain = new java.util.ArrayList<>();
        java.util.Set<String> used = new java.util.HashSet<>();
        String[] pool = new String[0];
        int poolIdx = 0;
        int cols = 3;
        int idx = 0;
        int seen = 0;
        int lastSize = 0;
        boolean loading = false;
        java.util.Set<String> ids = new java.util.HashSet<>();
        Cond valid;
    }

    // ===================== 直播（发现页内，方案 B） =====================

    /** 分组胶囊 + 三列台标宫格。首次进来只拉一次源，之后走 6 小时缓存。 */
    private void liveBoard(final LinearLayout body) {
        body.removeAllViews();
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        body.addView(col, new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout pills = new LinearLayout(this);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(pills, new FrameLayout.LayoutParams(-2, -1));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.topMargin = Ui.dp(this, 6);
        col.addView(hs, hp);

        final LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, -2);
        gp.topMargin = Ui.dp(this, 10);
        col.addView(grid, gp);

        final String[] cur = {Prefs.liveGroup(this)};
        final Runnable[] paint = new Runnable[1];
        paint[0] = () -> {
            pills.removeAllViews();
            grid.removeAllViews();
            List<String> gs = Live.groups();
            if (gs.isEmpty()) {
                pills.addView(srcPill(), new LinearLayout.LayoutParams(-2, -2));
                liveTip(grid, Live.ready() ? "这个源解析出来是空的" : "正在拉取直播源…");
                return;
            }
            if (cur[0] == null || !gs.contains(cur[0])) cur[0] = gs.get(0);

            final TextView[] keep = new TextView[1];
            for (final String g : gs) {
                boolean on = g.equals(cur[0]);
                TextView t = Ui.label(this, g, 14, on ? Ui.TEXT : 0xFFBFBFC6, on);
                t.setPadding(Ui.dp(this, 13), Ui.dp(this, 7), Ui.dp(this, 13), Ui.dp(this, 7));
                t.setBackground(Ui.round(this, on ? 0x3DFFFFFF : 0x14FFFFFF, 14));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = Ui.dp(this, 7);
                t.setOnClickListener(v -> {
                    cur[0] = g;
                    Prefs.setLiveGroup(this, g);
                    paint[0].run();
                });
                pills.addView(t, lp);
                if (on) keep[0] = t;
            }
            TextView more = srcPill();
            pills.addView(more, new LinearLayout.LayoutParams(-2, -2));
            // 重绘后胶囊会回到最左，把当前分组那颗重新滚出来
            if (keep[0] != null && hs != null) {
                final TextView kt = keep[0];
                hs.post(() -> hs.smoothScrollTo(Math.max(0, kt.getLeft() - Ui.dp(this, 12)), 0));
            }

            List<Live.Ch> list = Live.groupChannels(cur[0]);
            if (list.isEmpty()) {
                liveTip(grid, "这个分组没有频道");
                return;
            }
            LinearLayout row = null;
            for (int i = 0; i < list.size(); i++) {
                if (i % 3 == 0) {
                    row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                    rp.bottomMargin = Ui.dp(this, 8);
                    grid.addView(row, rp);
                }
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (i % 3 != 0) cp.leftMargin = Ui.dp(this, 8);
                row.addView(liveCell(list.get(i)), cp);
            }
            int rest = (3 - list.size() % 3) % 3;
            for (int i = 0; i < rest; i++) {
                View blank = new View(this);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, 1, 1f);
                cp.leftMargin = Ui.dp(this, 8);
                row.addView(blank, cp);
            }
            // 画完顺手验一下最前面那几个没验过的台：地址死了就把格子标灰，不用等用户点到才发现
            probeTop(list, 6);
        };

        livePaint = paint[0];
        paint[0].run();
        Live.loadIfNeeded(this, new Runnable() {
            @Override
            public void run() {
                if (!Live.ready()) {
                    grid.removeAllViews();
                    liveTip(grid, Live.lastError() == null ? "直播源是空的，点「源 +」换一个地址" : Live.lastError());
                    return;
                }
                paint[0].run();
            }
        });
    }

    /**
     * 首页「B站」分类：分区胶囊 + 三列直播间宫格。
     * 跟电视台完全分开，各拉各的、各画各的。
     */
    private void biliBoard(final LinearLayout body) {
        body.removeAllViews();
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 18));
        body.addView(col, new LinearLayout.LayoutParams(-1, -2));

        // 顶部一条统计：B 站直播页也是先给「正在直播 N 人」这类信息，再往下才是分区和卡片
        final TextView stat = Ui.label(this, "正在拉取 B 站直播间…", 13, Ui.TEXT, true);
        col.addView(stat);

        final LinearLayout pills = new LinearLayout(this);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        final HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(pills, new FrameLayout.LayoutParams(-2, -1));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.topMargin = Ui.dp(this, 10);
        col.addView(hs, hlp);

        final LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, -2);
        gp.topMargin = Ui.dp(this, 12);
        col.addView(grid, gp);

        final Runnable[] paint = new Runnable[1];
        paint[0] = () -> {
            pills.removeAllViews();
            grid.removeAllViews();
            List<String> gs = Live.biliGroups();
            if (gs.isEmpty()) {
                stat.setText("B 站直播间");
                liveTip(grid, Bili.lastError() == null ? "正在拉取 B 站直播间…" : Bili.lastError());
                return;
            }
            if (biliGroup == null || !gs.contains(biliGroup)) biliGroup = gs.get(0);
            List<Live.Ch> list = Live.biliChannels(biliGroup);
            stat.setText(list.size() + " 个直播间正在播 · " + gs.size() + " 个分区");

            // 分区胶囊：选中态用主题橙红实心，跟 B 站那排分类 tab 一个位置、一个作用
            final TextView[] keep = new TextView[1];
            for (final String g : gs) {
                boolean on = g.equals(biliGroup);
                String shown = g.replace("B站·", "");   // 胶囊只留分区名，不重复写「B站·」
                TextView t = Ui.label(this, shown, 14, on ? 0xFF141418 : 0xFFBFBFC6, on);
                t.setPadding(Ui.dp(this, 13), Ui.dp(this, 6), Ui.dp(this, 13), Ui.dp(this, 6));
                t.setBackground(Ui.round(this, on ? 0xFFF2622E : 0xFF1B1B1F, 15));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = Ui.dp(this, 8);
                t.setOnClickListener(v -> {
                    biliGroup = g;
                    paint[0].run();
                });
                pills.addView(t, lp);
                if (on) keep[0] = t;
            }
            if (keep[0] != null) {
                final TextView kt = keep[0];
                hs.post(() -> hs.smoothScrollTo(Math.max(0, kt.getLeft() - Ui.dp(this, 12)), 0));
            }

            if (list.isEmpty()) {
                liveTip(grid, "这个分区现在没人在播");
                return;
            }
            // 双列大卡：跟 B 站直播页一致（16:9 封面 + 左下人气 + 右下分区 + 标题 + 主播行）
            int gap = Ui.dp(this, 10);
            int w = (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 28) - gap) / 2;
            LinearLayout row = null;
            for (int i = 0; i < list.size(); i++) {
                if (i % 2 == 0) {
                    row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                    rp.bottomMargin = Ui.dp(this, 16);
                    grid.addView(row, rp);
                }
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(w, -2);
                if (i % 2 == 0) cp.rightMargin = gap;
                row.addView(biliCard(list.get(i), w), cp);
            }
        };

        paint[0].run();
        Bili.loadIfNeeded(this, new Runnable() {
            @Override
            public void run() {
                Live.syncBili();
                paint[0].run();
            }
        });
    }

    /** 一张 B 站直播卡：16:9 封面 + 左下人气 + 右下分区 + 标题 + 主播行。 */
    private View biliCard(final Live.Ch ch, int w) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);

        FrameLayout box = new FrameLayout(this);
        TextView ph = Ui.label(this, abbr(ch.name), 18, 0xFFEFEFF4, true);
        ph.setGravity(Gravity.CENTER);
        ph.setBackground(Ui.round(this, tintOf(ch.name), 10));
        box.addView(ph, new FrameLayout.LayoutParams(-1, -1));
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setVisibility(View.GONE);
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));

        if (ch.sub != null && !ch.sub.isEmpty()) {
            TextView hot = Ui.label(this, "人气 " + ch.sub, 10, 0xF2FFFFFF, false);
            hot.setPadding(Ui.dp(this, 5), Ui.dp(this, 1), Ui.dp(this, 5), Ui.dp(this, 1));
            hot.setBackground(Ui.round(this, 0x66000000, 6));
            FrameLayout.LayoutParams hp =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.BOTTOM);
            hp.leftMargin = Ui.dp(this, 5);
            hp.bottomMargin = Ui.dp(this, 5);
            box.addView(hot, hp);
        }
        final String area = ch.group == null ? "" : ch.group.replace("B站·", "");
        if (!area.isEmpty()) {
            TextView tag = Ui.label(this, area, 10, 0xF2FFFFFF, false);
            tag.setPadding(Ui.dp(this, 5), Ui.dp(this, 1), Ui.dp(this, 5), Ui.dp(this, 1));
            tag.setBackground(Ui.round(this, 0x66000000, 6));
            FrameLayout.LayoutParams tp =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.BOTTOM);
            tp.rightMargin = Ui.dp(this, 5);
            tp.bottomMargin = Ui.dp(this, 5);
            box.addView(tag, tp);
        }
        cell.addView(box, new LinearLayout.LayoutParams(-1, w * 9 / 16));

        TextView title = Ui.label(this, ch.name, 13, Ui.TEXT, true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = Ui.dp(this, 7);
        cell.addView(title, tlp);

        TextView up = Ui.label(this, "B站直播" + (area.isEmpty() ? "" : " · " + area), 11, Ui.DIM, false);
        up.setMaxLines(1);
        up.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-1, -2);
        ulp.topMargin = Ui.dp(this, 3);
        cell.addView(up, ulp);

        cell.setOnClickListener(v -> playLive(ch));

        if (ch.logo != null && !ch.logo.isEmpty()) {
            imgPool.execute(() -> {
                Bitmap b = null;
                try {
                    b = Net.image(ch.logo, w);
                } catch (Throwable ignore) {
                }
                final Bitmap fb = b;
                if (fb == null) return;
                runOnUiThread(() -> {
                    iv.setImageBitmap(fb);
                    iv.setVisibility(View.VISIBLE);
                });
            });
        }
        return cell;
    }

    /** 首页「B站」分类的页面骨架：头卡（说明）+ 分区宫格，整块塞进首页的滚动容器。 */
    private void renderBiliHome() {
        homeCol.removeAllViews();
        stopHero();
        feed = null;                       // 别让首页滚动触发站点列表的「加载更多」
        if (homeScroll != null) homeScroll.post(() -> homeScroll.scrollTo(0, 0));
        biliBoard(homeCol);
    }

    /** 分组行末尾那颗「源 +」：随时能换/加自定义 m3u，哪怕当前一条源都没拉到。 */
    private TextView srcPill() {
        TextView more = Ui.label(this, "源 +", 14, Ui.ACCENT, true);
        more.setPadding(Ui.dp(this, 13), Ui.dp(this, 7), Ui.dp(this, 13), Ui.dp(this, 7));
        more.setBackground(Ui.round(this, 0x1FFFFFFF, 14));
        more.setOnClickListener(v -> editLiveSource());
        return more;
    }

    private void liveTip(LinearLayout grid, String msg) {        TextView t = Ui.label(this, msg, 14, Ui.SUB, false);
        t.setPadding(Ui.dp(this, 4), Ui.dp(this, 22), Ui.dp(this, 4), Ui.dp(this, 22));
        grid.addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    /** 直播页局部重绘（探测出结果后刷新格子）。 */
    private void redrawLive() {
        Runnable r = livePaint;
        if (r != null) r.run();
    }

    /**
     * 首屏轻探测：从当前分组里挑几个还没验过的台，先探它的主地址；
     * 主地址不通再把该频道的备用地址挨个试，全都不通才标「播不了」——不会误杀只是主源挂了的台。
     * 每次只探一小批、全程有总量预算，避免几百条地址一起扫把手机流量和时间吃光。
     */
    private void probeTop(final List<Live.Ch> list, final int limit) {
        if (livePingBusy || livePingBudget <= 0 || list == null || list.isEmpty()) return;
        final List<Live.Ch> todo = new ArrayList<Live.Ch>();
        for (Live.Ch ch : list) {
            if (todo.size() >= limit || todo.size() >= livePingBudget) break;
            if (ch.bili()) continue;
            if (ch.url == null || ch.url.isEmpty()) continue;
            if (livePinged.contains(ch.name)) continue;
            if (Live.isBad(this, ch.name)) {
                livePinged.add(ch.name);
                continue;
            }
            todo.add(ch);
        }
        if (todo.isEmpty()) return;
        livePingBusy = true;
        new Thread(() -> {
            boolean changed = false;
            for (Live.Ch ch : todo) {
                livePinged.add(ch.name);
                livePingBudget--;
                if (Live.ping(ch.url) == 1) continue;
                boolean alive = false;
                List<String> alt = Live.altsOf(ch.name);
                for (String u : alt) {
                    if (u == null || u.equals(ch.url)) continue;
                    if (livePingBudget <= 0) break;
                    livePingBudget--;
                    if (Live.ping(u) == 1) {
                        alive = true;
                        break;
                    }
                }
                if (!alive) {
                    Live.markBad(this, ch.name);
                    changed = true;
                }
                if (livePingBudget <= 0) break;
            }
            final boolean dirty = changed;
            livePingBusy = false;
            if (dirty) ui.post(this::redrawLive);
        }, "live-ping").start();
    }

    /** 单个台：台标 + 名称，点一下进直播播放。 */
    private View liveCell(final Live.Ch ch) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(Ui.dp(this, 5), Ui.dp(this, 5), Ui.dp(this, 5), Ui.dp(this, 7));
        cell.setBackground(Ui.round(this, Ui.CARD, 12));

        FrameLayout box = new FrameLayout(this);
        TextView ph = Ui.label(this, abbr(ch.name), 17, 0xFFEFEFF4, true);
        ph.setGravity(Gravity.CENTER);
        ph.setBackground(Ui.round(this, tintOf(ch.name), 9));
        box.addView(ph, new FrameLayout.LayoutParams(-1, -1));
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setVisibility(View.GONE);
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        // 本机实测这个台所有备用地址都播不出来：盖一层暗罩 + 左下角「播不了」，别让用户白点
        if (!ch.bili() && Live.isBad(this, ch.name)) {
            View mask = new View(this);
            mask.setBackground(Ui.round(this, 0x99000000, 9));
            box.addView(mask, new FrameLayout.LayoutParams(-1, -1));
            TextView off = Ui.label(this, "播不了", 9, 0xF2FFFFFF, true);
            off.setPadding(Ui.dp(this, 5), Ui.dp(this, 1), Ui.dp(this, 5), Ui.dp(this, 1));
            off.setBackground(Ui.round(this, 0xCCFF3B30, 6));
            FrameLayout.LayoutParams op =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.BOTTOM);
            op.leftMargin = Ui.dp(this, 4);
            op.bottomMargin = Ui.dp(this, 4);
            box.addView(off, op);
        }
        // B 站直播间：右上角挂在线人气
        if (ch.sub != null && !ch.sub.isEmpty()) {
            TextView tag = Ui.label(this, ch.sub, 9, 0xF2FFFFFF, false);
            tag.setPadding(Ui.dp(this, 4), Ui.dp(this, 1), Ui.dp(this, 4), Ui.dp(this, 1));
            tag.setBackground(Ui.round(this, 0x66000000, 6));
            FrameLayout.LayoutParams tp =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.TOP);
            tp.topMargin = Ui.dp(this, 4);
            tp.rightMargin = Ui.dp(this, 4);
            box.addView(tag, tp);
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 66));
        cell.addView(box, bp);

        TextView nm = Ui.label(this, ch.name, 11, Ui.SUB, false);
        nm.setGravity(Gravity.CENTER);
        nm.setSingleLine(true);
        nm.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2);
        np.topMargin = Ui.dp(this, 5);
        cell.addView(nm, np);

        cell.setOnClickListener(v -> playLive(ch));

        if (ch.logo != null && !ch.logo.isEmpty()) {
            imgPool.execute(() -> {
                Bitmap b = null;
                try {
                    b = Net.image(ch.logo, Ui.dp(this, 140));
                } catch (Throwable ignore) {
                }
                final Bitmap fb = b;
                if (fb == null) return;
                runOnUiThread(() -> {
                    iv.setImageBitmap(fb);
                    iv.setVisibility(View.VISIBLE);
                });
            });
        }
        return cell;
    }

    /** 起播：把同名频道的其它源地址一起带进播放页，播不动自动换下一条。 */
    private void playLive(final Live.Ch ch) {
        if (ch.bili()) {
            // 直播间地址带 expires，不存列表里，点开才换一条新的
            if (biliPicking) return;
            biliPicking = true;
            toast("正在获取「" + ch.name + "」的直播地址…");
            new Thread(() -> {
                final String u = Bili.playUrl(ch.roomId);
                ui.post(() -> {
                    biliPicking = false;
                    if (u == null || u.isEmpty()) {
                        toast("这个直播间现在取不到地址，换一个试试");
                        return;
                    }
                    openLive(ch, u);
                });
            }, "bili-url").start();
            return;
        }
        openLive(ch, ch.url);
    }

    private void openLive(Live.Ch ch, String url) {
        List<String> alt = Live.altsOf(ch.name);
        if (alt.isEmpty()) alt.add(url);
        Intent in = new Intent(this, PlayerActivity.class);
        in.putExtra("play", url);
        in.putExtra("title", ch.name);
        in.putExtra("live", true);
        in.putExtra("line", ch.bili() ? "B站直播" : "直播");
        in.putExtra("alts", alt.toArray(new String[0]));
        if (ch.bili()) {
            in.putExtra("bili", ch.roomId);
            in.putExtra("ref", Bili.REF);
            in.putExtra("origin", Bili.ORIGIN);
        }
        startActivity(in);
    }

    /** 「源 +」：自定义 m3u 地址，一行一个，留空则只用内置源。 */
    private void editLiveSource() {
        final EditText et = new EditText(this);
        et.setTextColor(Ui.TEXT);
        et.setTextSize(13);
        et.setHint("https://.../xxx.m3u  一行一个");
        et.setHintTextColor(Ui.DIM);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        StringBuilder sb = new StringBuilder();
        for (String s : Prefs.liveSources(this)) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        et.setText(sb.toString());
        int pad = Ui.dp(this, 16);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(this, 8), pad, 0);

        // 推荐源只做可点建议、不塞进内置源：guovin/iptv-api 频道最多，但里面链接失效得比较厉害，
        // 混进内置列表会往「其它」组塞一堆播不出来的台，还拖慢首次拉源。
        final String rec = "https://guovin.github.io/iptv-api/result.m3u";
        TextView tip = Ui.label(this, "推荐源（频道多、部分链接会失效）：点这里填入 guovin", 12, Ui.DIM, false);
        tip.setPadding(0, 0, 0, Ui.dp(this, 6));
        tip.setOnClickListener(v -> {
            String cur = et.getText().toString().trim();
            if (!cur.contains(rec)) {
                et.setText(cur.isEmpty() ? rec : cur + "\n" + rec);
                et.setSelection(et.getText().length());
            }
        });
        box.addView(tip, new LinearLayout.LayoutParams(-1, -2));
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));

        new AlertDialog.Builder(this)
                .setTitle("自定义直播源")
                .setView(box)
                .setPositiveButton("保存并刷新", (d, w) -> {
                    final List<String> list = new ArrayList<>();
                    for (String x : et.getText().toString().split("\n")) {
                        x = x.trim();
                        if (!x.isEmpty()) list.add(x);
                    }
                    // 只探新加的地址，老源不重复探；没有新增（或只是删源）就直接刷。
                    final List<String> old = Prefs.liveSources(this);
                    final List<String> add = new ArrayList<>();
                    for (String x : list) {
                        if (!old.contains(x)) add.add(x);
                    }
                    if (add.isEmpty()) {
                        Prefs.setLiveSources(this, list);
                        toast("正在刷新直播源…");
                        Live.load(this, () -> setDisc(4));
                        return;
                    }
                    toast("正在检测新源…");
                    new Thread(() -> {
                        int ok = 0, chans = 0, fail = 0;
                        String badUrl = null, badWhy = null;
                        for (String u : add) {
                            String[] msg = new String[1];
                            int n = Live.probe(u, msg);
                            if (n > 0) {
                                ok++;
                                chans += n;
                            } else {
                                fail++;
                                if (badUrl == null) {
                                    badUrl = u;
                                    badWhy = n == 0
                                            ? "地址能下载，但解析不到可用频道（可能是纯 IPv6 源，或清单格式不认识）"
                                            : msg[0];
                                }
                            }
                        }
                        final int okF = ok, chF = chans, failF = fail;
                        final String badF = badUrl, whyF = badWhy;
                        ui.post(() -> {
                            if (okF == 0) {
                                new AlertDialog.Builder(this)
                                        .setTitle("源不可用")
                                        .setMessage(badF + "\n\n原因：" + whyF
                                                + "\n\n这条没有写进配置，原来的源保持不变。")
                                        .setPositiveButton("知道了", null)
                                        .show();
                                return;
                            }
                            Prefs.setLiveSources(this, list);
                            String t = "已加入 " + okF + " 条源（" + chF + " 台），正在刷新…";
                            if (failF > 0) t = "已加入 " + okF + " 条源（" + chF + " 台），另有 "
                                    + failF + " 条没测通，正在刷新…";
                            toast(t);
                            Live.load(this, () -> setDisc(4));
                        });
                    }, "live-probe").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String abbr(String name) {
        if (name == null || name.isEmpty()) return "TV";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)CCTV[- ]?(\\d+\\+?)").matcher(name);
        if (m.find()) return "C" + m.group(1);
        String s = name.replaceAll("[^0-9A-Za-z\\u4e00-\\u9fa5]", "");
        if (s.isEmpty()) return "TV";
        return s.length() > 2 ? s.substring(0, 2) : s;
    }

    private int tintOf(String name) {
        int[] pal = {0xFF243040, 0xFF33261F, 0xFF1F3330, 0xFF2C2440, 0xFF3A2A2A, 0xFF20303A};
        int h = name == null ? 0 : name.hashCode();
        return pal[Math.abs(h) % pal.length];
    }

    private void setDisc(int idx) {
        page = 1;
        discTab = idx;
        setPage(1);
    }

    private void toast(String msg) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void mountFeed(LinearLayout holder, ScrollView sc, String title, String[] chain,
                           String[] deep, int cols, Cond valid) {
        final Feed f = new Feed();
        String[] base = chain == null || chain.length == 0 ? new String[]{"/label/new.html"} : chain;
        for (String p : base) {
            if (f.used.add(p)) f.chain.add(p);
        }
        f.pool = deep == null ? new String[0] : deep;
        f.cols = cols;
        f.scroll = sc;
        f.valid = valid;
        f.box = new LinearLayout(this);
        f.box.setOrientation(LinearLayout.VERTICAL);

        holder.removeAllViews();
        if (title != null) {
            LinearLayout hr = new LinearLayout(this);
            hr.setOrientation(LinearLayout.HORIZONTAL);
            hr.setGravity(Gravity.CENTER_VERTICAL);
            hr.setPadding(Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 10));
            hr.addView(Ui.label(this, title, 20, Ui.TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
            f.count = Ui.label(this, "", 12, Ui.DIM, false);
            hr.addView(f.count);
            holder.addView(hr);
        }
        holder.addView(f.box);
        f.foot = Ui.label(this, "", 12, Ui.DIM, false);
        f.foot.setGravity(Gravity.CENTER);
        f.foot.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 18));
        holder.addView(f.foot);
        feed = f;
        appendChunk(f, true);
    }

    private void appendChunk(final Feed f, final boolean first) {
        if (f == null || f.loading) return;
        if (f.seen >= Feed.MAX_ITEMS) {
            if (f.foot != null) f.foot.setText("没有更多了");
            return;
        }
        if (f.idx >= f.chain.size() && !grow(f)) {
            if (f.foot != null) f.foot.setText("没有更多了");
            return;
        }
        if (f.idx >= f.chain.size()) return;
        final int expect = f.idx;
        final String path = f.chain.get(expect);
        f.loading = true;
        if (f.foot != null) f.foot.setText("正在加载…");
        if (first) {
            load(path, items -> land(f, expect, items));
            return;
        }
        pool.execute(() -> {
            try {
                Thread.sleep(400);            // 连续换源时歇一下，别触发站点限速
            } catch (InterruptedException ignore) {
            }
            List<Site.Item> r;
            try {
                r = Site.list(path);
                Cache.write(path, r);
            } catch (Throwable t) {
                r = Cache.read(path);
                if (r == null) r = new ArrayList<Site.Item>();
            }
            final List<Site.Item> fr = r;
            ui.post(() -> land(f, expect, fr));
        });
    }

    /**
     * 数据链走完以后继续往下接：先把还能翻页的专题翻到下一页（满页才翻，尾页就停），
     * 再从这个频道的后备专题队列里按顺序补，补完才是真的没有了。
     */
    private boolean grow(Feed f) {
        int last = f.chain.size() - 1;
        if (last >= 0) {
            String path = f.chain.get(last);
            int pg = Site.topicPageNo(path);
            if (pg >= 1 && pg < Feed.MAX_PAGES && f.lastSize >= 40) {
                String next = Site.topicPage(path, pg + 1);
                if (next != null && f.used.add(next)) {
                    f.chain.add(next);
                    return true;
                }
            }
        }
        while (f.poolIdx < f.pool.length) {
            String p = f.pool[f.poolIdx++];
            if (f.used.add(p)) {
                f.chain.add(p);
                return true;
            }
        }
        return false;
    }

    /** 后面还有没有内容：够数、没到底，或者还能续链。 */
    private boolean hasMore(Feed f) {
        if (f.seen >= Feed.MAX_ITEMS) return false;
        if (f.idx < f.chain.size()) return true;
        int last = f.chain.size() - 1;
        if (last >= 0) {
            int pg = Site.topicPageNo(f.chain.get(last));
            if (pg >= 1 && pg < Feed.MAX_PAGES && f.lastSize >= 40) return true;
        }
        return f.poolIdx < f.pool.length;
    }

    private void land(Feed f, int expect, List<Site.Item> items) {
        if (f == null || f.idx != expect) return;
        f.loading = false;
        List<Site.Item> fresh = new ArrayList<>();
        for (Site.Item it : items) {
            if (it.id == null || f.ids.add(it.id)) fresh.add(it);
        }
        if (!fresh.isEmpty()) {
            f.box.addView(f.cols == 0 ? feedGrid(fresh) : grid(fresh, f.cols));
            f.seen += fresh.size();
            if (f.count != null) f.count.setText(f.seen + " 部");
        }
        f.lastSize = fresh.size();
        f.idx = expect + 1;
        if (f.foot != null) f.foot.setText(hasMore(f) ? "继续上滑加载更多" : "没有更多了");
    }

    private void maybeMore() {
        final Feed f = feed;
        if (f == null || f.loading || f.scroll == null) return;
        if (f.valid != null && !f.valid.ok()) return;
        View child = f.scroll.getChildAt(0);
        if (child == null || child.getHeight() == 0) return;
        int bottom = f.scroll.getScrollY() + f.scroll.getHeight();
        if (bottom >= child.getHeight() - Ui.dp(this, 420)) appendChunk(f, false);
    }

    // ===================== 首页 =====================

    /** 分类页二级细分条：全部 + 该频道的类型/地区/年份维度。 */
    private void renderSub() {
        if (subRow == null || subScroll == null) return;
        subRow.removeAllViews();
        String name = (topTab >= 0 && topTab < Site.TOP_TABS.length) ? Site.TOP_TABS[topTab][0] : "";
        String[][] subs = Site.subTabs(name);
        if (page != 0 || subs == null || subs.length == 0) {
            subScroll.setVisibility(View.GONE);
            return;
        }
        subScroll.setVisibility(View.VISIBLE);
        final int total = subs.length + 1;
        if (subIdx >= total) subIdx = 0;
        for (int i = 0; i < total; i++) {
            final int idx = i;
            String text = i == 0 ? "全部" : subs[i - 1][0];
            boolean on = subIdx == i;
            TextView chip = Ui.label(this, text, 13, on ? 0xFF141418 : 0xFFB6B6BC, on);
            chip.setGravity(Gravity.CENTER);
            Ui.padding(chip, this, 13, 6, 13, 6);
            chip.setBackground(Ui.round(this, on ? 0xFFF2622E : 0xFF1B1B1F, 14));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
            clp.rightMargin = Ui.dp(this, 8);
            chip.setOnClickListener(v -> {
                if (subIdx == idx) return;
                subIdx = idx;
                renderSub();
                renderHome();
            });
            subRow.addView(chip, clp);
        }
        if (subIdx > 0) subScroll.post(() -> subScroll.smoothScrollTo(
                Math.max(0, subRow.getChildAt(subIdx).getLeft() - Ui.dp(this, 60)), 0));
        else subScroll.post(() -> subScroll.scrollTo(0, 0));
    }

    /** 每次渲染首页都让顶部 tab 条回到当前项，避免出现"内容在 Netflix、tab 条却停在电影"的错位。 */
    private void renderHome() {
        scrollTabIntoView(topTab);
        homeCol.removeAllViews();
        stopHero();
        if (topTab == 0) {
            renderHomeFeed();
            return;
        }
        final String name = Site.TOP_TABS[topTab][0];
        if ("B站".equals(name)) {
            renderBiliHome();
            return;
        }
        final int tabNow = topTab;
        final int subNow = subIdx;
        if (homeScroll != null) homeScroll.post(() -> homeScroll.scrollTo(0, 0));
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        homeCol.addView(holder);
        String[][] subs = Site.subTabs(name);
        String title = name;
        String[] chain = Site.chainDynamic(name);
        String[] deep = Site.deepPool(name);
        if (subs != null && subIdx > 0 && subIdx <= subs.length) {
            title = name + " · " + subs[subIdx - 1][0];
            chain = new String[]{subs[subIdx - 1][1]};
            deep = new String[0];   // 细分只在本专题里翻页，不串别的题材
        }
        mountFeed(holder, homeScroll, title, chain, deep, 3,
                () -> page == 0 && topTab == tabNow && subIdx == subNow);
    }

    private int indexOf(String name) {
        for (int i = 0; i < Site.TOP_TABS.length; i++) if (Site.TOP_TABS[i][0].equals(name)) return i;
        return -1;
    }

    /** 首页「推荐」：轮播 + 三个横排分段。 */
    private void renderHomeFeed() {
        final LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        homeCol.addView(holder);
        loading(holder);
        load("/label/new.html", fresh -> {
            if (page != 0 || topTab != 0) return;
            holder.removeAllViews();
            holder.addView(hero(fresh));
            holder.addView(sectionHead("每日推荐", () -> openBoard("每日推荐", fresh)));
            holder.addView(hScroll(fresh));
            topicRowsBox = new LinearLayout(this);
            topicRowsBox.setOrientation(LinearLayout.VERTICAL);
            holder.addView(topicRowsBox);
            addTopicRows(topicRowsBox);
            load("/channel/1.html", movie -> {
                if (page != 0 || topTab != 0) return;
                holder.addView(sectionHead("本周热播", () -> openBoard("本周热播", movie)));
                holder.addView(hScroll(movie));
                load("/channel/2.html", tv -> {
                    if (page != 0 || topTab != 0) return;
                    holder.addView(sectionHead("高分剧集", () -> openBoard("高分剧集", tv)));
                    holder.addView(hScroll(tv));
                });
            });
        });
    }

    /**
     * 专题横排：先按固定顺序把空槽位挂上去，再各自并发拉数据填进去，
     * 这样首屏不会因为等 6 个专题页串行加载而白屏，行序也不会乱。
     */
    private LinearLayout topicRowsBox;

    /** 专题索引预热完成后，把兜底那几行换成官网当前的专题。 */
    private void refreshTopicRows() {
        if (topicRowsBox == null || page != 0 || topTab != 0) return;
        if (Site.homeTopicRows() == Site.HOME_TOPICS) return; // 还是兜底就没必要重画
        topicRowsBox.removeAllViews();
        addTopicRows(topicRowsBox);
    }

    private void addTopicRows(final LinearLayout holder) {
        for (final String[] t : Site.homeTopicRows()) {
            final String name = t[0];
            final LinearLayout slot = new LinearLayout(this);
            slot.setOrientation(LinearLayout.VERTICAL);
            slot.setVisibility(View.GONE);
            holder.addView(slot);
            load(t[1], list -> {
                if (page != 0 || topTab != 0) return;
                if (list == null || list.isEmpty()) { slot.setVisibility(View.GONE); return; }
                slot.removeAllViews();
                slot.addView(sectionHead(name, () -> openBoard(name, list)));
                slot.addView(hScroll(list));
                slot.setVisibility(View.VISIBLE);
            });
        }
    }

    private View loading(LinearLayout parent) {
        TextView t = Ui.label(this, "加载中…", 13, Ui.DIM, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, 48), 0, Ui.dp(this, 48));
        parent.addView(t);
        return t;
    }

    /** 顶部大图轮播：原 App 这里放广告，我们用站内最新更新做推荐位。 */
    private View hero(List<Site.Item> items) {
        FrameLayout box = new FrameLayout(this);
        box.setLayoutParams(new LinearLayout.LayoutParams(-1, Ui.dp(this, 196)));

        if (items.isEmpty()) {
            box.setBackgroundColor(Ui.CARD);
            return box;
        }
        final List<Site.Item> slide = new ArrayList<>();
        for (int i = 0; i < items.size() && slide.size() < 5; i++) slide.add(items.get(i));

        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));

        View scrim = new View(this);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xFF000000, 0xCC000000, 0x00000000});
        scrim.setBackground(g);
        box.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        final TextView title = Ui.label(this, "", 18, Ui.TEXT, true);
        title.setMaxLines(2);
        title.setShadowLayer(8f, 0, 2f, 0xCC000000);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, -2);
        tlp.leftMargin = Ui.dp(this, 14);
        tlp.rightMargin = Ui.dp(this, 14);
        tlp.bottomMargin = Ui.dp(this, 40);
        tlp.gravity = Gravity.BOTTOM;
        box.addView(title, tlp);

        final TextView sub = Ui.label(this, "", 11, 0xFFB9B9BE, false);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-2, -2);
        slp.leftMargin = Ui.dp(this, 14);
        slp.bottomMargin = Ui.dp(this, 24);
        slp.gravity = Gravity.BOTTOM;
        box.addView(sub, slp);

        final LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(-1, -2);
        dlp.bottomMargin = Ui.dp(this, 10);
        dlp.gravity = Gravity.BOTTOM;
        box.addView(dots, dlp);
        final List<View> dotViews = new ArrayList<>();
        for (int i = 0; i < slide.size(); i++) {
            View d = new View(this);
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(Ui.dp(this, i == 0 ? 6 : 5), Ui.dp(this, i == 0 ? 6 : 5));
            pl.leftMargin = Ui.dp(this, 3);
            pl.rightMargin = Ui.dp(this, 3);
            d.setBackground(Ui.round(this, i == 0 ? Ui.TEXT : 0x66FFFFFF, 3));
            dotViews.add(d);
            dots.addView(d, pl);
        }

        final int[] cur = {0};
        final Runnable show = () -> {
            Site.Item it = slide.get(cur[0]);
            Covers.loadWide(HomeActivity.this, iv, it.poster, it.title, it.sub);
            title.setText(it.title);
            sub.setText(empty(it.sub) ? "汇声 · 正在热播" : it.sub);
            for (int i = 0; i < dotViews.size(); i++) {
                ViewGroup.LayoutParams lp = dotViews.get(i).getLayoutParams();
                int s = Ui.dp(HomeActivity.this, i == cur[0] ? 6 : 5);
                lp.width = s;
                lp.height = s;
                dotViews.get(i).setLayoutParams(lp);
                dotViews.get(i).setBackground(Ui.round(HomeActivity.this, i == cur[0] ? Ui.TEXT : 0x66FFFFFF, 3));
            }
            box.setTag(it);
        };
        show.run();

        heroTick = () -> {
            if (page != 0 || topTab != 0) return;
            cur[0] = (cur[0] + 1) % slide.size();
            show.run();
            ui.postDelayed(heroTick, 4500);
        };
        // 手指按住暂停自动翻页，松手重新计时
        final Runnable arm = () -> {
            if (heroTick == null) return;
            ui.removeCallbacks(heroTick);
            ui.postDelayed(heroTick, 4500);
        };
        final float[] downX = {0f};
        final float[] downY = {0f};
        final boolean[] drag = {false};
        final int slop = Ui.dp(this, 8);
        final int thr = Ui.dp(this, 56);
        box.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX[0] = e.getX();
                    downY[0] = e.getY();
                    drag[0] = false;
                    if (heroTick != null) ui.removeCallbacks(heroTick);
                    // 先占住横向手势，免得外层 SwipeBox 把滑动当成「切顶部分类」
                    if (box.getParent() != null) box.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getX() - downX[0];
                    float dy = e.getY() - downY[0];
                    if (!drag[0] && Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) {
                        // 竖滑：交还给外层 ScrollView 翻页
                        if (box.getParent() != null) box.getParent().requestDisallowInterceptTouchEvent(false);
                        return false;
                    }
                    if (!drag[0] && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                        drag[0] = true;
                        iv.setAlpha(0.62f);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    float dx = e.getX() - downX[0];
                    iv.setAlpha(1f);
                    if (drag[0] && Math.abs(dx) > thr) {
                        int n = slide.size();
                        cur[0] = dx < 0 ? (cur[0] + 1) % n : (cur[0] - 1 + n) % n;
                        show.run();
                    } else if (!drag[0]) {
                        Object t = box.getTag();
                        if (t instanceof Site.Item) open((Site.Item) t);
                    }
                    if (box.getParent() != null) box.getParent().requestDisallowInterceptTouchEvent(false);
                    arm.run();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    drag[0] = false;
                    iv.setAlpha(1f);
                    if (box.getParent() != null) box.getParent().requestDisallowInterceptTouchEvent(false);
                    arm.run();
                    return true;
                default:
                    return false;
            }
        });
        ui.postDelayed(heroTick, 4500);
        return box;
    }

    private void stopHero() {
        if (heroTick != null) {
            ui.removeCallbacks(heroTick);
            heroTick = null;
        }
    }

    private View sectionHead(String text, Runnable more) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 10));
        TextView t = Ui.label(this, text, 17, Ui.TEXT, true);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView m = Ui.label(this, "更多 ›", 12, Ui.DIM, false);
        m.setOnClickListener(v -> more.run());
        row.addView(m);
        return row;
    }

    private View hScroll(List<Site.Item> items) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 6), 0);
        for (Site.Item it : items) row.addView(smallCard(it));
        hs.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
        return hs;
    }

    private View smallCard(Site.Item it) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 104), -2);
        lp.rightMargin = Ui.dp(this, 8);
        c.setLayoutParams(lp);

        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        c.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 104), Ui.dp(this, 148)));
        Covers.load(this, iv, it.id, it.poster, it.title, it.sub);

        TextView t = Ui.label(this, it.title, 12, Ui.TEXT, false);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = Ui.dp(this, 6);
        c.addView(t, tlp);

        TextView s = Ui.label(this, it.sub, 10, Ui.DIM, false);
        s.setMaxLines(1);
        c.addView(s);

        c.setOnClickListener(v -> open(it));
        return c;
    }

    private View head(String name, int count) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 10));
        row.addView(Ui.label(this, name, 20, Ui.TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(Ui.label(this, count + " 部", 12, Ui.DIM, false));
        return row;
    }

    private View grid(List<Site.Item> items, int cols) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 8));
        int gap = Ui.dp(this, 8);
        int w = (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 28) - gap * (cols - 1)) / cols;
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = Ui.dp(this, 12);
                col.addView(row, rlp);
            }
            View card = gridCard(items.get(i), w);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(w, -2);
            if (i % cols != cols - 1) clp.rightMargin = gap;
            row.addView(card, clp);
        }
        return col;
    }

    private View gridCard(Site.Item it, int w) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        c.addView(iv, new LinearLayout.LayoutParams(w, (int) (w * 1.42f)));
        Covers.load(this, iv, it.id, it.poster, it.title, it.sub);

        TextView t = Ui.label(this, it.title, 12, Ui.TEXT, false);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = Ui.dp(this, 5);
        c.addView(t, tlp);
        TextView s = Ui.label(this, it.sub, 10, Ui.DIM, false);
        s.setMaxLines(1);
        c.addView(s);
        c.setOnClickListener(v -> open(it));
        return c;
    }

    // ===================== 发现 =====================

    private void renderDisc() {
        if (discCol == null) return;
        discCol.removeAllViews();

        FrameLayout head = new FrameLayout(this);
        head.setBackground(gradientBox());
        discCol.addView(head, new LinearLayout.LayoutParams(-1, Ui.dp(this, 154)));

        if (discTab < 0 || discTab > 3) discTab = 0;   // 直播胶囊已从发现页去掉，索引只留 0~3
        String[] en = {"NOW SHOWING", "NETFLIX", "COLLECTIONS", "RANKING"};
        TextView word = Ui.label(this, en[discTab], 26, 0x1FFFFFFF, true);
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(-2, -2);
        wlp.leftMargin = Ui.dp(this, 16);
        wlp.topMargin = Ui.dp(this, 18);
        head.addView(word, wlp);

        LinearLayout pills = new LinearLayout(this);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        pills.setGravity(Gravity.CENTER_VERTICAL);
        pills.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), Ui.dp(this, 10));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-1, -2);
        plp.gravity = Gravity.BOTTOM;
        head.addView(pills, plp);

        String[] names = {"上映表", "Netflix", "专题", "排行榜"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = Ui.label(this, names[i], 15, idx == discTab ? Ui.TEXT : 0xFFD0D0D6, idx == discTab);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            t.setGravity(Gravity.CENTER);
            if (idx == discTab) t.setBackground(Ui.round(this, 0x3DFFFFFF, 14));
            t.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            t.setOnClickListener(v -> {
                discTab = idx;
                renderDisc();
            });
            pills.addView(t, lp);
        }

        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        discCol.addView(body, new LinearLayout.LayoutParams(-1, -2));
        loading(body);
        if (discScroll != null) discScroll.post(() -> discScroll.scrollTo(0, 0));

        if (discTab == 0) {                       // 上映表：按首映日期排月份
            upcomingBoard(body);
            return;
        }
        if (discTab == 2) {                       // 专题：两列海报卡
            topicBoard(body);
            return;
        }
        if (discTab == 3) {                       // 排行榜：二级榜单 + 封面行
            rankBoard(body);
            return;
        }
        final int wantTab = discTab;
        mountFeed(body, discScroll, "Netflix", Site.chainDynamic("Netflix"),
                Site.deepPool("Netflix"), 2,
                () -> page == 1 && discTab == wantTab);
    }

    // ---------- 上映表：先取全量，再按首映月份分组（首映日期落盘，第二次进来秒开） ----------

    private void upcomingBoard(final LinearLayout body) {
        final TextView hint = Ui.label(this, "正在整理上映日期…", 13, Ui.SUB, false);
        hint.setPadding(Ui.dp(this, 14), Ui.dp(this, 42), Ui.dp(this, 14), 0);
        ui.post(() -> {
            if (page != 1 || discTab != 0) return;
            body.removeAllViews();
            body.addView(upSwitch());
            body.addView(hint);
        });
        pool.execute(() -> {
            List<Site.Item> items;
            try {
                items = Site.upcoming();
            } catch (Throwable t) {
                items = new ArrayList<Site.Item>();
            }
            final List<Site.Item> fits = items;
            if (fits.isEmpty()) {
                ui.post(() -> {
                    if (page != 1 || discTab != 0) return;
                    body.removeAllViews();
                    body.addView(upSwitch());
                    loading(body);
                });
                return;
            }
            final Map<String, String> dates = new HashMap<>();
            final int total = fits.size();
            final java.util.concurrent.atomic.AtomicInteger done =
                    new java.util.concurrent.atomic.AtomicInteger();
            ExecutorService meta = Executors.newFixedThreadPool(10);
            for (final Site.Item it : fits) {
                meta.execute(() -> {
                    Site.Info f = Site.info(it.id);
                    if (f.date != null && !f.date.isEmpty()) {
                        synchronized (dates) {
                            dates.put(it.id, f.date);
                        }
                    }
                    int n = done.incrementAndGet();
                    if (n % 8 == 0 && n < total) {
                        ui.post(() -> {
                            if (page != 1 || discTab != 0) return;
                            hint.setText("正在整理上映日期… " + n + "/" + total);
                        });
                    }
                });
            }
            meta.shutdown();
            try {
                meta.awaitTermination(90, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Throwable ignore) {
            }
            ui.post(() -> {
                if (page != 1 || discTab != 0) return;
                drawUpcoming(body, fits, dates);
            });
        });
    }

    /** 上映表顶部：即将上映 / 正在热映 二级分段，右端是排序方向按钮。 */
    private View upSwitch() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 2));

        String[] names = {"即将上映", "正在热映"};
        for (int i = 0; i < names.length; i++) {
            final boolean soon = i == 0;
            boolean on = upSoon == soon;
            TextView t = Ui.label(this, names[i], 14, on ? Ui.TEXT : 0xFF9A9AA2, on);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6));
            t.setBackground(Ui.round(this, on ? 0x33FF8A3D : 0x14FFFFFF, 15));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Ui.dp(this, 8);
            t.setOnClickListener(v -> {
                if (upSoon == soon) return;
                upSoon = soon;
                upAsc = soon;          // 即将上映按「最近的先到」，热映按「最新的在上」
                renderDisc();
            });
            row.addView(t, lp);
        }
        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView sort = Ui.label(this, upAsc ? "按上映时间 ↑" : "按上映时间 ↓", 12, Ui.ACCENT, true);
        sort.setPadding(Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5));
        sort.setBackground(Ui.round(this, 0x1FFFFFFF, 13));
        sort.setOnClickListener(v -> {
            upAsc = !upAsc;
            renderDisc();
        });
        row.addView(sort);
        return row;
    }

    /** 今天 yyyy-MM-dd，用来判断一部片是待映还是在映。 */
    private String todayStr() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
    }

    /** "2026-08-14" → "2026-08"；没有日期给个兜底段名。 */
    private String monthOf(String d) {
        return (d != null && d.length() >= 7) ? d.substring(0, 7) : "日期待定";
    }

    /** 距今天多少天：正数=还有 N 天，0=今天，负数=已上映 N 天，MIN_VALUE=不知道。 */
    private int daysFromToday(String d) {
        if (d == null || d.length() < 10) return Integer.MIN_VALUE;
        try {
            java.text.SimpleDateFormat f =
                    new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
            long a = f.parse(d).getTime();
            long b = f.parse(todayStr()).getTime();
            return (int) Math.round((a - b) / 86400000.0);
        } catch (Throwable t) {
            return Integer.MIN_VALUE;
        }
    }

    private void drawUpcoming(LinearLayout body, List<Site.Item> items, Map<String, String> dates) {
        body.removeAllViews();
        body.addView(upSwitch());

        String today = todayStr();
        List<Site.Item> soon = new ArrayList<>();
        List<Site.Item> shown = new ArrayList<>();
        List<Site.Item> undated = new ArrayList<>();
        for (Site.Item it : items) {
            String d = dates.get(it.id);
            if (d == null || d.length() < 10) {
                undated.add(it);
                continue;
            }
            if (d.compareTo(today) >= 0) {
                soon.add(it);                       // 还没上：进「即将上映」
            } else if (daysFromToday(d) > -120) {
                shown.add(it);                      // 只把近 120 天内上过的算「正在热映」，更早的不往里塞
            }
        }

        final List<Site.Item> pool = upSoon ? soon : shown;
        final boolean asc = upAsc;
        pool.sort((a, b) -> {
            String da = dates.get(a.id) == null ? "" : dates.get(a.id);
            String db = dates.get(b.id) == null ? "" : dates.get(b.id);
            return asc ? da.compareTo(db) : db.compareTo(da);
        });
        body.addView(head((upSoon ? "即将上映" : "正在热映") + " · 院线", pool.size()));

        // 按月分段：pool 已经按上映时间排过，这里只负责在月份切换处插一条月份条
        String cur = null;
        List<Site.Item> month = new ArrayList<>();
        for (Site.Item it : pool) {
            String k = monthOf(dates.get(it.id));
            if (cur == null) cur = k;
            if (!k.equals(cur)) {
                body.addView(monthLabel(cur, month.size()));
                addDatedRows(body, month, dates);
                month = new ArrayList<>();
                cur = k;
            }
            month.add(it);
        }
        if (!month.isEmpty()) {
            body.addView(monthLabel(cur, month.size()));
            addDatedRows(body, month, dates);
        }
        // 站点没写首映日期的片子只可能在「即将上映」里当补充，免得待映片漏掉
        if (upSoon && !undated.isEmpty()) {
            body.addView(monthLabel("日期待定", undated.size()));
            addDatedRows(body, undated, dates);
        }
        if (pool.isEmpty() && (!upSoon || undated.isEmpty())) {
            TextView e = Ui.label(this, upSoon ? "暂时没有标了上映日期的待映片" : "暂时没有在映片", 13, Ui.SUB, false);
            e.setGravity(Gravity.CENTER);
            e.setPadding(0, Ui.dp(this, 46), 0, 0);
            body.addView(e);
        }
    }

    private void addDatedRows(LinearLayout body, List<Site.Item> items, Map<String, String> dates) {
        int gap = Ui.dp(this, 10);
        int w = (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 28) - gap) / 2;
        int i = 0;
        while (i < items.size()) {
            // 同一首映日的放进一小段，日期写在段标题上（卡片里不再叠日期角标）
            String day = safeDate(dates.get(items.get(i).id));
            List<Site.Item> same = new ArrayList<>();
            while (i < items.size() && safeDate(dates.get(items.get(i).id)).equals(day)) {
                same.add(items.get(i));
                i++;
            }
            if (!day.isEmpty()) body.addView(dayLabel(day, same.size()));
            for (int k = 0; k < same.size(); k += 2) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.leftMargin = Ui.dp(this, 14);
                rlp.rightMargin = Ui.dp(this, 14);
                rlp.bottomMargin = Ui.dp(this, 12);
                body.addView(row, rlp);
                for (int m = k; m < Math.min(k + 2, same.size()); m++) {
                    Site.Item it = same.get(m);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(w, -2);
                    if (m == k) clp.rightMargin = gap;
                    row.addView(datedCard(it, w, dates.get(it.id)), clp);
                }
            }
        }
    }

    private String safeDate(String d) {
        return d != null && d.length() >= 10 ? d : "";
    }

    /** 「● 03月18日　还有 75 天　　1 部」：上映日期做成段标题，海报和片名上不再压任何日期。 */
    private View dayLabel(String date, int count) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 4));

        View mark = new View(this);
        mark.setBackground(Ui.round(this, Ui.ACCENT, 3));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(Ui.dp(this, 6), Ui.dp(this, 6));
        mlp.rightMargin = Ui.dp(this, 7);
        box.addView(mark, mlp);

        String text = date.length() >= 10
                ? (date.substring(5, 7) + "月" + date.substring(8, 10) + "日") : "日期待定";
        box.addView(Ui.label(this, text, 14, Ui.TEXT, true));

        int dn = daysFromToday(date);
        if (dn != Integer.MIN_VALUE) {
            String cd = dn > 0 ? ("还有 " + dn + " 天") : (dn == 0 ? "今天上映" : ("已上映 " + (-dn) + " 天"));
            TextView cdv = Ui.label(this, cd, 11, dn > 0 ? Ui.ACCENT : Ui.DIM, dn > 0);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
            clp.leftMargin = Ui.dp(this, 8);
            box.addView(cdv, clp);
        }
        box.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        box.addView(Ui.label(this, count + " 部", 11, Ui.DIM, false));
        return box;
    }

    /** 「2026-08」→「● 2026年8月　2 部」。 */
    private View monthLabel(String ym, int count) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 8));
        TextView dot = Ui.label(this, "●", 10, Ui.ACCENT, true);
        box.addView(dot);
        String text = ym;
        if (ym != null && ym.length() == 7 && ym.charAt(4) == '-') {
            text = ym.substring(0, 4) + "年" + Integer.parseInt(ym.substring(5)) + "月";
        }
        TextView t = Ui.label(this, text, 17, Ui.TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1);
        tlp.leftMargin = Ui.dp(this, 7);
        box.addView(t, tlp);
        box.addView(Ui.label(this, count + " 部", 11, Ui.DIM, false));
        return box;
    }

    /** 带首映日期角标的海报卡。 */
    /** 海报卡：状态条压在海报下沿，片名单独一行——日期已在段标题上，卡片里不再挂角标。 */
    private View datedCard(final Site.Item it, int w, String date) {
        FrameLayout box = new FrameLayout(this);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        int ph = (int) (w * 1.42f);
        // 海报和状态条单独一层：状态条压在海报下沿，不能落到卡片底部把片名盖住
        FrameLayout pf = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        pf.addView(iv, new FrameLayout.LayoutParams(w, ph));
        Covers.load(this, iv, it.id, it.poster, it.title, it.sub);
        if (!empty(it.sub)) {
            TextView st = Ui.label(this, it.sub, 10, 0xFFFFFFFF, false);
            st.setMaxLines(1);
            st.setEllipsize(android.text.TextUtils.TruncateAt.END);
            st.setBackgroundColor(0x99000000);
            st.setPadding(Ui.dp(this, 6), Ui.dp(this, 3), Ui.dp(this, 6), Ui.dp(this, 3));
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-1, -2);
            slp.gravity = Gravity.BOTTOM;
            pf.addView(st, slp);
        }
        c.addView(pf, new LinearLayout.LayoutParams(w, ph));
        box.addView(c, new FrameLayout.LayoutParams(w, -2));
        TextView t = Ui.label(this, it.title, 12, 0xFFDCDCE2, false);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = Ui.dp(this, 5);
        c.addView(t, tlp);
        box.setOnClickListener(v -> open(it));
        return box;
    }

    // ---------- 专题：两列海报卡（分批加载，避免一次塞上百个 ImageView） ----------

    private static final int TOPIC_STEP = 24;

    private void topicBoard(final LinearLayout body) {
        pool.execute(() -> {
            List<Site.Item> tops;
            try {
                tops = Site.topics();
            } catch (Throwable t) {
                tops = new ArrayList<Site.Item>();
            }
            final List<Site.Item> ft = tops;
            ui.post(() -> {
                if (page != 1 || discTab != 2) return;
                body.removeAllViews();
                if (ft.isEmpty()) {
                    loading(body);
                    return;
                }
                body.addView(head("专题合集", ft.size()));
                final LinearLayout gridBox = new LinearLayout(this);
                gridBox.setOrientation(LinearLayout.VERTICAL);
                body.addView(gridBox);
                final LinearLayout foot = new LinearLayout(this);
                foot.setOrientation(LinearLayout.VERTICAL);
                body.addView(foot);

                final int[] shown = {0};
                final Runnable[] fill = new Runnable[1];
                fill[0] = () -> {
                    int from = shown[0];
                    int to = Math.min(ft.size(), from + TOPIC_STEP);
                    addTopicCards(gridBox, ft, from, to);
                    shown[0] = to;
                    foot.removeAllViews();
                    if (shown[0] < ft.size()) {
                        TextView more = Ui.label(this,
                                "继续加载（还有 " + (ft.size() - shown[0]) + " 个专题）", 13, Ui.ACCENT, true);
                        more.setGravity(Gravity.CENTER);
                        more.setBackground(Ui.round(this, Ui.CARD2, 16));
                        more.setPadding(0, Ui.dp(this, 9), 0, Ui.dp(this, 9));
                        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
                        mlp.leftMargin = Ui.dp(this, 14);
                        mlp.rightMargin = Ui.dp(this, 14);
                        mlp.topMargin = Ui.dp(this, 4);
                        mlp.bottomMargin = Ui.dp(this, 14);
                        more.setOnClickListener(v -> fill[0].run());
                        foot.addView(more, mlp);
                    }
                };
                fill[0].run();
            });
        });
    }

    private void addTopicCards(LinearLayout box, List<Site.Item> items, int from, int to) {
        int gap = Ui.dp(this, 10);
        int w = (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 28) - gap) / 2;
        LinearLayout row = null;
        for (int i = from; i < to; i++) {
            if ((i - from) % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.leftMargin = Ui.dp(this, 14);
                rlp.rightMargin = Ui.dp(this, 14);
                rlp.bottomMargin = Ui.dp(this, 12);
                box.addView(row, rlp);
            }
            View card = topicCard(items.get(i), w);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(w, -2);
            if ((i - from) % 2 == 0) clp.rightMargin = gap;
            row.addView(card, clp);
        }
    }

    private View topicCard(final Site.Item it, int w) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        c.addView(iv, new LinearLayout.LayoutParams(w, (int) (w * 0.56f)));
        Covers.load(this, iv, it.id, it.poster, it.title, "");
        TextView t = Ui.label(this, it.title, 12, 0xFFDCDCE2, false);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = Ui.dp(this, 5);
        c.addView(t, tlp);
        c.setOnClickListener(v -> openBoard(it.title, Site.topicPath(it.id)));
        return c;
    }

    // ---------- 排行榜：二级榜单横滑 + 封面行 ----------

    private void rankBoard(final LinearLayout body) {
        pool.execute(() -> {
            List<Site.Rank> rs;
            try {
                rs = Site.ranks();
            } catch (Throwable t) {
                rs = new ArrayList<Site.Rank>();
            }
            final List<Site.Rank> fr = rs;
            ui.post(() -> {
                if (page != 1 || discTab != 3) return;
                drawRank(body, fr, 0);
            });
        });
    }

    private void drawRank(final LinearLayout body, final List<Site.Rank> rs, final int idx) {
        body.removeAllViews();
        if (rs.isEmpty()) {
            loading(body);
            return;
        }
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 6));
        for (int i = 0; i < rs.size(); i++) {
            final int k = i;
            TextView t = Ui.label(this, rs.get(i).title, 13, k == idx ? Ui.TEXT : Ui.SUB, k == idx);
            if (k == idx) t.setBackground(Ui.round(this, Ui.ACCENT, 16));
            t.setPadding(Ui.dp(this, 12), Ui.dp(this, 7), Ui.dp(this, 12), Ui.dp(this, 7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Ui.dp(this, 7);
            t.setOnClickListener(v -> drawRank(body, rs, k));
            tabs.addView(t, lp);
        }
        hsv.addView(tabs, new FrameLayout.LayoutParams(-2, -2));
        body.addView(hsv, new LinearLayout.LayoutParams(-1, -2));

        Site.Rank r = rs.get(Math.max(0, Math.min(idx, rs.size() - 1)));
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        body.addView(list);
        int cap = Math.min(r.rows.size(), 20);
        for (int i = 0; i < cap; i++) list.addView(rankItem(i + 1, r.rows.get(i)));
    }

    private View rankItem(final int no, final Site.Item it) {
        FrameLayout card = new FrameLayout(this);
        card.setBackground(Ui.round(this, Ui.CARD, 12));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.leftMargin = Ui.dp(this, 14);
        clp.rightMargin = Ui.dp(this, 14);
        clp.bottomMargin = Ui.dp(this, 9);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 9), Ui.dp(this, 9), Ui.dp(this, 9), Ui.dp(this, 9));

        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        row.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 62), Ui.dp(this, 86)));
        Covers.load(this, iv, it.id, "", it.title, it.sub);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
        cp.leftMargin = Ui.dp(this, 10);
        cp.rightMargin = Ui.dp(this, 34);
        TextView t = Ui.label(this, it.title, 15, Ui.TEXT, true);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(t);
        if (!empty(it.sub)) {
            TextView s = Ui.label(this, it.sub, 11, Ui.DIM, false);
            s.setMaxLines(2);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.topMargin = Ui.dp(this, 4);
            col.addView(s, slp);
        }
        final TextView meta = Ui.label(this, "", 11, Ui.DIM, false);
        meta.setMaxLines(1);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        meta.setVisibility(View.GONE);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = Ui.dp(this, 4);
        col.addView(meta, mlp);
        row.addView(col, cp);
        card.addView(row, new FrameLayout.LayoutParams(-1, -2));

        TextView badge = Ui.label(this, no < 10 ? "0" + no : String.valueOf(no), 11, 0xFFFFFFFF, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Ui.round(this, no <= 3 ? Ui.ACCENT : 0x77000000, 6));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 21));
        blp.gravity = Gravity.TOP | Gravity.RIGHT;
        blp.topMargin = Ui.dp(this, 9);
        blp.rightMargin = Ui.dp(this, 9);
        card.addView(badge, blp);

        card.setOnClickListener(v -> open(it));

        // 榜行只给影片 id：一次详情页请求同时补「海报 + 首映年 + 导演 / 主演」，落盘后不再请求
        pool.execute(() -> {
            final Site.Info f = Site.info(it.id);
            ui.post(() -> {
                if (!f.poster.isEmpty()) Covers.load(this, iv, it.id, f.poster, it.title, it.sub);
                String line = metaLine(f);
                if (!line.isEmpty()) {
                    meta.setText(line);
                    meta.setVisibility(View.VISIBLE);
                }
            });
        });
        return card;
    }

    /** 「2025 · 饺子 · 吕艳婷、囧森瑟夫」，缺哪段跳哪段。 */
    private static String metaLine(Site.Info f) {
        StringBuilder sb = new StringBuilder();
        if (f != null && f.date != null && f.date.length() >= 4) sb.append(f.date, 0, 4);
        if (f != null && !empty(f.director)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(f.director);
        }
        if (f != null && !empty(f.actors)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(f.actors);
        }
        return sb.toString();
    }

    private GradientDrawable gradientBox() {
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF3A0E16, 0xFF12060A, 0xFF08080A});
    }

    private View wideRow(final Site.Item it, int badgeNo) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        row.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 66), Ui.dp(this, 94)));
        Covers.load(this, iv, it.id, it.poster, it.title, it.sub);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1);
        clp.leftMargin = Ui.dp(this, 12);
        row.addView(col, clp);
        TextView t = Ui.label(this, it.title, 15, Ui.TEXT, false);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(t);
        TextView s = Ui.label(this, empty(it.sub) ? "汇声" : it.sub, 11, Ui.DIM, false);
        s.setMaxLines(1);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.topMargin = Ui.dp(this, 4);
        col.addView(s, slp);
        row.setOnClickListener(v -> open(it));
        return row;
    }

    // ===================== 看啥片 =====================

    private void renderFeed() {
        if (feedCol == null) return;
        feedCol.removeAllViews();
        TextView t = Ui.label(this, "热门分类", 20, Ui.TEXT, true);
        t.setPadding(Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 8));
        feedCol.addView(t);

        String[] names = {"全部", "电影", "剧集", "动漫", "综艺", "短剧", "Netflix"};
        String[] paths = {"/label/new.html", "/channel/1.html", "/channel/2.html", "/channel/3.html",
                "/channel/4.html", "/channel/6.html", "/label/netflix.html"};
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout pills = new LinearLayout(this);
        pills.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 6), Ui.dp(this, 6));
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            final int sel = feedTab;
            TextView p = Ui.label(this, names[i], 13, idx == sel ? Ui.TEXT : 0xFFC9C9CF, idx == sel);
            p.setBackground(idx == sel ? Ui.round(this, Ui.ACCENT, 15) : Ui.round(this, 0xFF25252A, 15));
            p.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Ui.dp(this, 8);
            p.setOnClickListener(v -> {
                feedTab = idx;
                renderFeed();
            });
            pills.addView(p, lp);
        }
        hs.addView(pills, new HorizontalScrollView.LayoutParams(-2, -2));
        LinearLayout.LayoutParams hsp = new LinearLayout.LayoutParams(-1, -2);
        hsp.bottomMargin = Ui.dp(this, 10);
        feedCol.addView(hs, hsp);

        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        feedCol.addView(body);
        loading(body);
        if (feedScroll != null) feedScroll.post(() -> feedScroll.scrollTo(0, 0));
        final int feedNow = Math.max(0, Math.min(paths.length - 1, feedTab));
        String[] chain = Site.chainDynamic(names[feedNow]);
        if (chain.length == 1) chain = new String[]{paths[feedNow]};
        mountFeed(body, feedScroll, null, chain, Site.deepPool(names[feedNow]), 0,
                () -> page == 2 && feedTab == feedNow);
    }

    private View feedGrid(List<Site.Item> items) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 10));
        int gap = Ui.dp(this, 10);
        int w = (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 28) - gap) / 2;
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = Ui.dp(this, 16);
                col.addView(row, rlp);
            }
            Site.Item it = items.get(i);
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            c.addView(iv, new LinearLayout.LayoutParams(w, (int) (w * 1.42f)));
            Covers.load(this, iv, it.id, it.poster, it.title, it.sub);

            TextView t = Ui.label(this, it.title, 13, Ui.TEXT, false);
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
            tlp.topMargin = Ui.dp(this, 6);
            c.addView(t, tlp);

            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.HORIZONTAL);
            meta.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = Ui.dp(this, 4);
            c.addView(meta, mlp);
            ImageView dot = new ImageView(this);
            dot.setImageResource(R.drawable.ic_play);
            meta.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 10), Ui.dp(this, 10)));
            TextView m = Ui.label(this, "汇声  " + (empty(it.sub) ? "热播中" : it.sub), 10, Ui.DIM, false);
            LinearLayout.LayoutParams mllp = new LinearLayout.LayoutParams(-2, -2);
            mllp.leftMargin = Ui.dp(this, 4);
            meta.addView(m, mllp);

            c.setOnClickListener(v -> open(it));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(w, -2);
            if (i % 2 == 0) clp.rightMargin = gap;
            row.addView(c, clp);
        }
        return col;
    }

    // ===================== 我的 =====================

    private void renderMine() {
        if (mineCol == null) return;
        mineCol.removeAllViews();

        LinearLayout prof = new LinearLayout(this);
        prof.setOrientation(LinearLayout.HORIZONTAL);
        prof.setGravity(Gravity.CENTER_VERTICAL);
        prof.setPadding(Ui.dp(this, 16), Ui.dp(this, 22), Ui.dp(this, 16), Ui.dp(this, 18));
        Ico av = new Ico(this, 3);
        av.setOn(true);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.round(this, 0xFF23232A, 28));
        box.addView(av, new FrameLayout.LayoutParams(-1, -1));
        prof.addView(box, new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1);
        clp.leftMargin = Ui.dp(this, 14);
        prof.addView(col, clp);
        col.addView(Ui.label(this, "本机影库", 17, Ui.TEXT, true));
        TextView s = Ui.label(this, "不需要注册，收藏和记录只存在本机", 11, Ui.DIM, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.topMargin = Ui.dp(this, 4);
        col.addView(s, slp);
        mineCol.addView(prof);

        LinearLayout cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        cards.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        final int nFav = Prefs.favs(this).size();
        final int nHist = Prefs.history(this).size();
        cards.addView(statCard("我的收藏", nFav, () -> openBoard("我的收藏", Prefs.favs(this))));
        View gap = new View(this);
        cards.addView(gap, new LinearLayout.LayoutParams(Ui.dp(this, 10), 1));
        cards.addView(statCard("观影历史", nHist, () -> openHistory()));
        mineCol.addView(cards);

        mineCol.addView(spacer(14));
        mineCol.addView(settingRow("清理播放缓存", playCacheSize(), () -> {
            PlayCache.clear(this);
            renderMine();
            android.widget.Toast.makeText(this, "播放缓存已清空", android.widget.Toast.LENGTH_SHORT).show();
        }));
        mineCol.addView(settingRow("清除图片缓存", cacheSize(), () -> {
            clearCovers();
            renderMine();
        }));
        mineCol.addView(settingRow("关于汇声", "v" + version(), () -> toastAbout()));
        mineCol.addView(settingRow("线路", lineName(), () -> pickLine()));

        TextView foot = Ui.label(this, "汇声 · 内容来自公开片源 · 不含任何推广位", 10, 0xFF5A5A60, false);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, Ui.dp(this, 28), 0, Ui.dp(this, 20));
        mineCol.addView(foot);
    }

    private String lineName() {
        String mode = Prefs.line(this);
        if (Prefs.LINE_DNS.equals(mode)) return "普通解析";
        if (Prefs.LINE_PROXY.equals(mode)) {
            String px = Prefs.proxy(this);
            return px.isEmpty() ? "代理（未填地址）" : px;
        }
        return "国内直连 · " + Net.lastIp();
    }

    /** 三档线路：国内直连（官方同款节点）/ 普通解析 / 自定义代理。 */
    private void pickLine() {
        String mode = Prefs.line(this);
        int cur = Prefs.LINE_DNS.equals(mode) ? 1 : Prefs.LINE_PROXY.equals(mode) ? 2 : 0;
        String[] items = {"国内直连（推荐）", "普通解析（跟随系统 DNS）", "自定义代理"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("线路")
                .setSingleChoiceItems(items, cur, (d, w) -> {
                    d.dismiss();
                    if (w == 0) {
                        Prefs.setLine(this, Prefs.LINE_DIRECT);
                        Net.applyLine(Prefs.LINE_DIRECT, null);
                        renderMine();
                    } else if (w == 1) {
                        Prefs.setLine(this, Prefs.LINE_DNS);
                        Net.applyLine(Prefs.LINE_DNS, null);
                        renderMine();
                    } else {
                        Prefs.setLine(this, Prefs.LINE_PROXY);
                        editProxy();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 走代理：填一个能出去的 HTTP 代理（host:port）。 */
    private void editProxy() {
        final EditText et = new EditText(this);
        et.setHint("例如 192.168.1.100:7890");
        et.setText(Prefs.proxy(this));
        et.setSingleLine(true);
        et.setTextColor(Ui.TEXT);
        et.setHintTextColor(Ui.DIM);
        et.setPadding(Ui.dp(this, 20), Ui.dp(this, 10), Ui.dp(this, 20), Ui.dp(this, 4));
        new android.app.AlertDialog.Builder(this)
                .setTitle("自定义代理")
                .setMessage("填一个能出去的 HTTP 代理，取片会全部走它；清空则回到国内直连。")
                .setView(et)
                .setPositiveButton("保存", (d, w) -> {
                    Prefs.setProxy(this, et.getText().toString());
                    Net.applyLine(Prefs.line(this), Prefs.proxy(this));
                    renderMine();
                    android.widget.Toast.makeText(this, "已保存，返回重进即生效", android.widget.Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private View statCard(String name, int n, Runnable onTap) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setBackground(Ui.round(this, Ui.CARD, 14));
        c.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 16));
        TextView num = Ui.label(this, String.valueOf(n), 20, Ui.TEXT, true);
        num.setGravity(Gravity.CENTER);
        c.addView(num, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Ui.dp(this, 4);
        TextView nm = Ui.label(this, name, 12, Ui.SUB, false);
        nm.setGravity(Gravity.CENTER);
        c.addView(nm, new LinearLayout.LayoutParams(-1, -2));
        c.setOnClickListener(v -> onTap.run());
        c.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        return c;
    }

    private View settingRow(String name, String value, Runnable onTap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 15), Ui.dp(this, 16), Ui.dp(this, 15));
        row.addView(Ui.label(this, name, 15, Ui.TEXT, false), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(Ui.label(this, value, 12, Ui.DIM, false));
        row.setOnClickListener(v -> onTap.run());
        return row;
    }

    private View spacer(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dp(this, h)));
        return v;
    }

    // ===================== 二级面板（更多 / 专题 / 收藏 / 历史） =====================

    private void openBoard(String title, String path) {
        final FrameLayout panel = boardShell(title);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(body, new ScrollView.LayoutParams(-1, -2));
        panel.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        // 原来这里只塞本次抓到的 48 条就结束；改成走可续链的 loader：
        // 专题页实测支持 -2- / -3- 翻页（每页 48 条互不重复），所以「更多」现在能一直翻到底。
        mountFeed(body, sv, title, new String[]{path}, new String[0], 3, () -> true);
        // 关键：这个面板的 ScrollView 是新造的，不挂滚动监听就永远只停在第一页 48 条。
        sv.setOnScrollChangeListener((v, sx, sy, osx, osy) -> maybeMore());
    }

    private void openBoard(String title, List<Site.Item> items) {
        final FrameLayout panel = boardShell(title);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(body, new ScrollView.LayoutParams(-1, -2));
        panel.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        if (items.isEmpty()) {
            TextView t = Ui.label(this, "这里还没有内容", 13, Ui.DIM, false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Ui.dp(this, 60), 0, 0);
            body.addView(t);
        } else {
            body.addView(head(title, items.size()));
            body.addView(grid(items, 3));
        }
    }

    private void openHistory() {
        List<Prefs.Hist> hs = Prefs.history(this);
        List<Site.Item> items = new ArrayList<>();
        for (Prefs.Hist h : hs) {
            Site.Item it = new Site.Item();
            it.id = h.id;
            it.title = h.title;
            it.sub = h.label == null || h.label.isEmpty() ? "上次看到 " + (h.index + 1) + " 集" : h.label;
            items.add(it);
        }
        openBoard("观影历史", items);
    }

    private FrameLayout boardShell(String title) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Ui.BG);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 8));
        TextView back = Ui.label(this, "‹", 26, Ui.TEXT, false);
        back.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 10), 0);
        back.setOnClickListener(v -> closeTop());
        bar.addView(back);
        bar.addView(Ui.label(this, title, 16, Ui.TEXT, true));
        panel.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout host = new FrameLayout(this);
        panel.addView(host, new LinearLayout.LayoutParams(-1, 0, 1));
        overlay.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        return host;
    }

    private void closeTop() {
        if (overlay.getChildCount() > 0) overlay.removeViewAt(overlay.getChildCount() - 1);
    }

    // ===================== 搜索 =====================

    private void openSearch(String kw) {
        final FrameLayout panel = new FrameLayout(this);
        panel.setBackgroundColor(Ui.BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        panel.addView(col, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 8));
        TextView back = Ui.label(this, "‹", 26, Ui.TEXT, false);
        back.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 8), 0);
        back.setOnClickListener(v -> {
            hideIme();
            closeTop();
        });
        bar.addView(back);

        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("搜索您想看的影片");
        et.setHintTextColor(0xFF7C7C82);
        et.setTextColor(Ui.TEXT);
        et.setTextSize(14);
        et.setBackground(Ui.round(this, 0xFF1B1B1F, 16));
        et.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        et.setText(kw);
        bar.addView(et, new LinearLayout.LayoutParams(0, Ui.dp(this, 34), 1));

        TextView go = Ui.label(this, "搜索", 14, Ui.ACCENT, true);
        go.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 4), 0);
        bar.addView(go);
        col.addView(bar);

        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(body, new ScrollView.LayoutParams(-1, -2));
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        final Runnable showRecent = () -> {
            body.removeAllViews();
            List<String> rs = Prefs.recent(this);
            body.addView(head(rs.isEmpty() ? "搜索历史为空" : "最近搜索", rs.size()));
            if (rs.isEmpty()) return;
            LinearLayout wrapRow = new LinearLayout(this);
            wrapRow.setOrientation(LinearLayout.VERTICAL);
            wrapRow.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
            LinearLayout line = null;
            for (int i = 0; i < rs.size(); i++) {
                if (i % 3 == 0) {
                    line = new LinearLayout(this);
                    line.setOrientation(LinearLayout.HORIZONTAL);
                    wrapRow.addView(line, new LinearLayout.LayoutParams(-1, -2));
                }
                final String k = rs.get(i);
                TextView c = Ui.label(this, k, 12, 0xFFC9C9CF, false);
                c.setBackground(Ui.round(this, 0xFF25252A, 15));
                c.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = Ui.dp(this, 8);
                lp.bottomMargin = Ui.dp(this, 8);
                c.setOnClickListener(v -> {
                    et.setText(k);
                    et.setSelection(k.length());
                    doSearch(et.getText().toString(), body);
                });
                line.addView(c, lp);
            }
            body.addView(wrapRow);
        };

        final Runnable submit = () -> {
            hideIme();
            doSearch(et.getText().toString(), body);
        };
        et.setOnEditorActionListener((v, actionId, event) -> {
            submit.run();
            return true;
        });
        go.setOnClickListener(v -> submit.run());

        overlay.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        showRecent.run();
        et.postDelayed(() -> {
            et.requestFocus();
            InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            im.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
        }, 120);
    }

    private void doSearch(final String kw, final LinearLayout body) {
        final String q = kw == null ? "" : kw.trim();
        if (q.isEmpty()) return;
        Prefs.addRecent(this, q);
        body.removeAllViews();
        loading(body);
        pool.execute(() -> {
            List<Site.Item> r;
            try {
                r = Site.search(q);
            } catch (Throwable t) {
                r = new ArrayList<Site.Item>();
            }
            final List<Site.Item> fr = r;
            ui.post(() -> {
                body.removeAllViews();
                if (fr.isEmpty()) {
                    body.addView(head("没有找到「" + q + "」", 0));
                    return;
                }
                body.addView(head("「" + q + "」共 " + fr.size() + " 个结果", fr.size()));
                body.addView(grid(fr, 3));
            });
        });
    }

    private void hideIme() {
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (getCurrentFocus() != null) im.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
    }

    // ===================== 杂项 =====================

    private void open(Site.Item it) {
        Intent i = new Intent(this, DetailActivity.class);
        i.putExtra("id", it.id);
        i.putExtra("title", it.title);
        i.putExtra("sub", it.sub);
        i.putExtra("poster", it.poster);
        startActivity(i);
    }

    private static boolean empty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "1.5";
        }
    }

    private String cacheSize() {
        long n = 0;
        java.io.File d = Covers.dir(this);
        if (d.exists()) {
            java.io.File[] fs = d.listFiles();
            if (fs != null) for (java.io.File f : fs) n += f.length();
        }
        return n > 0 ? (n / 1024 / 1024) + " MB" : "0 MB";
    }

    private void clearCovers() {
        java.io.File d = Covers.dir(this);
        if (d.exists()) {
            java.io.File[] fs = d.listFiles();
            if (fs != null) for (java.io.File f : fs) f.delete();
        }
        Covers.clearMem();
        java.io.File fd = FrameCover.dir(this);
        java.io.File[] fs2 = fd.listFiles();
        if (fs2 != null) for (java.io.File f : fs2) f.delete();
    }

    private String playCacheSize() {
        long n = PlayCache.bytes(this);
        if (n <= 0) return "0 MB";
        if (n >= 1024L * 1024 * 1024) return String.format(java.util.Locale.US, "%.1f GB", n / 1073741824.0);
        return (n / 1024 / 1024) + " MB";
    }

    private void toastAbout() {
        android.widget.Toast.makeText(this, "汇声 v" + version() + " · 自己写的壳，不含推广位", android.widget.Toast.LENGTH_SHORT).show();
    }


    @Override
    protected void onNewIntent(Intent in) {
        super.onNewIntent(in);
        setIntent(in);
        applyIntent(in);
        if (in.getStringExtra("kw") != null) openSearch(in.getStringExtra("kw"));
    }

    @Override
    public void onBackPressed() {
        if (overlay.getChildCount() > 0) {
            hideIme();
            closeTop();
            return;
        }
        if (page != 0) {
            setPage(0);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (page == 3) renderMine();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopHero();
    }
}
