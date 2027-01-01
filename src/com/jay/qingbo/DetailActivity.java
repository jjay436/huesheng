package com.jay.qingbo;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** 详情页：头图固定、中间滚动、底部一个主按钮。 */
public class DetailActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Site.Detail detail;
    private String id, titleIn, subIn, autoLine;
    private int lineIndex = 0, curEp = 0, autoEp = -1;
    private long autoPos = 0;
    private LinearLayout lineBar, llEps;
    private TextView tvTitle, tvMeta, tvIntro, tvStatus, tvEpCount, btnMain, btnFav, btnPlay;
    private ImageView ivCover, ivHead;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Net.applyProxy(Prefs.proxy(this));
        Net.installTrustAll();
        setContentView(R.layout.activity_detail);

        id = getIntent().getStringExtra("id");
        titleIn = getIntent().getStringExtra("title");
        subIn = getIntent().getStringExtra("sub");
        autoLine = getIntent().getStringExtra("line");
        autoEp = getIntent().getIntExtra("epIndex", -1);
        autoPos = getIntent().getLongExtra("pos", 0);

        ivCover = findViewById(R.id.iv_cover);
        ivHead = findViewById(R.id.iv_head);
        tvTitle = findViewById(R.id.tv_title);
        tvMeta = findViewById(R.id.tv_meta);
        tvIntro = findViewById(R.id.tv_intro);
        tvStatus = findViewById(R.id.tv_status);
        tvEpCount = findViewById(R.id.tv_ep_count);
        btnMain = findViewById(R.id.btn_main);
        btnFav = findViewById(R.id.btn_fav);
        btnPlay = findViewById(R.id.btn_play);
        lineBar = findViewById(R.id.ll_lines);
        llEps = findViewById(R.id.ll_eps);

        tvTitle.setText(titleIn == null ? "" : titleIn);
        tvMeta.setText(subIn == null ? "" : subIn);
        tvStatus.setText("正在取线路…");
        Bitmap ph = Poster.of(this, titleIn == null ? "" : titleIn, "");
        ivCover.setImageBitmap(ph);
        ivHead.setImageBitmap(ph);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        btnFav.setOnClickListener(v -> toggleFav());
        btnPlay.setOnClickListener(v -> startPlay(curEp));
        btnMain.setOnClickListener(v -> startPlay(curEp));

        refreshFav();
        new Thread(() -> {
            Site.Detail d = null;
            String err = null;
            try {
                d = Site.detail(id);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final Site.Detail fd = d;
            final String fe = err;
            ui.post(() -> onDetail(fd, fe));
        }).start();
    }

    private void onDetail(Site.Detail d, String err) {
        if (d == null) {
            tvStatus.setText("打开失败：" + err);
            btnMain.setText("重试");
            btnMain.setOnClickListener(v -> recreate());
            return;
        }
        detail = d;
        if (d.title != null && !d.title.isEmpty()) {
            tvTitle.setText(d.title);
            Bitmap ph = Poster.of(this, d.title, "");
            if (d.poster == null || d.poster.isEmpty()) {
                ivCover.setImageBitmap(ph);
                ivHead.setImageBitmap(ph);
            } else {
                Covers.load(this, ivCover, d.poster, d.title, "");
                Covers.loadHead(this, ivHead, d.poster, d.title);
            }
        }
        tvIntro.setText(d.intro == null || d.intro.isEmpty() ? "这个片源没写简介。" : d.intro);
        tvStatus.setText(d.lines.isEmpty() ? "没解析到线路，可能已下架" : ("共 " + d.lines.size() + " 条线路"));
        tvMeta.setText(subIn == null || subIn.isEmpty() ? "点击线路切换片源" : subIn);

        if (autoLine != null) {
            for (int i = 0; i < d.lines.size(); i++) {
                if (d.lines.get(i).name.equals(autoLine)) {
                    lineIndex = i;
                    break;
                }
            }
        }
        if (autoEp >= 0 && !d.lines.isEmpty()) {
            curEp = Math.min(autoEp, d.lines.get(lineIndex).eps.size() - 1);
            curEp = Math.max(curEp, 0);
        }
        buildLines();
        if (Covers.failed(d.poster)) grabFrame();   // 有真海报就不用抽帧，省流量
        if (autoEp >= 0) startPlay(curEp);
    }

    /** 后台静音解一帧存到 cover_frames/&lt;id&gt;.jpg，下次列表页就直接用这张真实画面。 */
    private void grabFrame() {
        if (detail == null || detail.lines.isEmpty()) return;
        Site.Line l = detail.lines.get(lineIndex);
        if (l.eps.isEmpty()) return;
        FrameCover.ensure(this, id, l.eps.get(0).url, () -> {
            Bitmap b = FrameCover.cached(this, id);
            if (b != null) {
                ivCover.setImageBitmap(b);
                ivHead.setImageBitmap(b);
            }
        });
    }

    private void buildLines() {
        lineBar.removeAllViews();
        for (int i = 0; i < detail.lines.size(); i++) {
            final int idx = i;
            Site.Line l = detail.lines.get(i);
            TextView t = Ui.label(this, l.name + " · " + l.eps.size() + "集", 12,
                    idx == lineIndex ? Color.WHITE : 0xFFB9B9BE, false);
            t.setGravity(Gravity.CENTER);
            Ui.padding(t, this, 14, 8, 14, 8);
            t.setBackground(idx == lineIndex ? Ui.round(this, Ui.ACCENT, 16) : Ui.round(this, Ui.CARD2, 16));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Ui.dp(this, 8);
            t.setLayoutParams(lp);
            t.setOnClickListener(v -> {
                lineIndex = idx;
                curEp = 0;
                buildLines();
            });
            lineBar.addView(t);
        }
        buildEps();
    }

    private void buildEps() {
        llEps.removeAllViews();
        if (detail == null || detail.lines.isEmpty()) {
            tvEpCount.setText("");
            btnMain.setText("暂无剧集");
            return;
        }
        final Site.Line line = detail.lines.get(lineIndex);
        tvEpCount.setText("共 " + line.eps.size() + " 集");
        btnMain.setText("播放第 " + (curEp + 1) + " 集");

        int per = 5, i = 0;
        LinearLayout row = null;
        for (; i < line.eps.size(); i++) {
            if (i % per == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                rp.topMargin = i == 0 ? 0 : Ui.dp(this, 8);
                llEps.addView(row, rp);
            }
            final int idx = i;
            String label = line.eps.get(i).label;
            String num = label.replaceAll("[^0-9]", "");
            TextView t = Ui.label(this, num.isEmpty() ? label : num, 13,
                    idx == curEp ? Color.WHITE : 0xFFD8D8DE, false);
            if (idx == curEp) {
                t.setBackground(Ui.round(this, Ui.ACCENT, 10));
                t.setTypeface(null, android.graphics.Typeface.BOLD);
            } else {
                t.setBackground(Ui.round(this, Ui.CARD2, 10));
            }
            t.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1f);
            if (i % per != per - 1) lp.rightMargin = Ui.dp(this, 8);
            t.setLayoutParams(lp);
            t.setOnClickListener(v -> {
                curEp = idx;
                buildEps();
                startPlay(idx);
            });
            row.addView(t);
        }
    }

    private void startPlay(int idx) {
        if (detail == null || detail.lines.isEmpty()) return;
        Site.Line line = detail.lines.get(lineIndex);
        if (line.eps.isEmpty()) return;
        idx = Math.max(0, Math.min(idx, line.eps.size() - 1));
        Site.Ep e = line.eps.get(idx);
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra("play", e.url);
        it.putExtra("id", id);
        it.putExtra("title", detail.title);
        it.putExtra("label", e.label);
        it.putExtra("line", line.name);
        it.putExtra("epIndex", idx);
        it.putExtra("pos", idx == curEp ? autoPos : 0L);
        String[] urls = new String[line.eps.size()];
        String[] labels = new String[line.eps.size()];
        for (int k = 0; k < line.eps.size(); k++) {
            urls[k] = line.eps.get(k).url;
            labels[k] = line.eps.get(k).label;
        }
        it.putExtra("eps", urls);
        it.putExtra("labels", labels);
        String[] als = new String[detail.lines.size()];
        for (int k = 0; k < detail.lines.size(); k++) als[k] = detail.lines.get(k).name;
        it.putExtra("altNames", als);
        it.putExtra("sub", subIn == null ? "" : subIn);
        startActivity(it);
    }

    private void refreshFav() {
        boolean fav = Prefs.isFav(this, id == null ? "" : id);
        btnFav.setText(fav ? "已收藏" : "收藏");
        btnFav.setTextColor(fav ? Ui.ACCENT : 0xFFB9B9BE);
    }

    private void toggleFav() {
        Site.Item it = new Site.Item();
        it.id = id;
        it.title = detail != null && detail.title != null && !detail.title.isEmpty() ? detail.title : titleIn;
        it.sub = subIn == null ? "" : subIn;
        boolean now = Prefs.toggleFav(this, it);
        Toast.makeText(this, now ? "已加入收藏" : "已取消收藏", Toast.LENGTH_SHORT).show();
        refreshFav();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshFav();
    }
}
