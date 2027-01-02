package com.jay.qingbo;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * 官方网页播放：爱奇艺这类「列表能拿、流地址拿不到稳定直链」的站点，
 * 点开片子就用系统 WebView 打开它的官方 H5 播放页，登录态、会员、清晰度全按官方来，
 * 相当于把官方网页版套进我们自己的壳里，顶部保留返回键和片名。
 */
public class WebActivity extends Activity {

    private WebView web;
    private TextView tvTitle;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        final String url = getIntent().getStringExtra("url");
        final String title = getIntent().getStringExtra("title");

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        WebSettings st = web.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setDatabaseEnabled(true);
        st.setLoadsImagesAutomatically(true);
        st.setMediaPlaybackRequiresUserGesture(false);
        st.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        st.setUserAgentString(Net.UA);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-1, Ui.dp(this, 2), Gravity.TOP);
        blp.topMargin = Ui.dp(this, 48);
        root.addView(bar, blp);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) {
                bar.setProgress(p);
                bar.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
            }
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(0xF00B0B0D);
        top.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 12), 0);
        TextView back = Ui.label(this, "‹", 26, 0xFFFFFFFF, false);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> {
            if (web != null && web.canGoBack()) web.goBack();
            else finish();
        });
        top.addView(back, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 44)));
        tvTitle = Ui.label(this, title == null ? "爱奇艺" : title, 13, 0xFFFFFFFF, true);
        tvTitle.setMaxLines(1);
        tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(tvTitle, new LinearLayout.LayoutParams(0, -2, 1));

        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, Ui.dp(this, 44), Gravity.TOP);
        tlp.topMargin = Ui.dp(this, 0);
        root.addView(top, tlp);

        // 状态栏下留白，别让标题压在时间上
        root.setFitsSystemWindows(true);
        setContentView(root);
        if (url != null && !url.isEmpty()) web.loadUrl(url);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            try {
                ((ViewGroup) web.getParent()).removeView(web);
                web.stopLoading();
                web.destroy();
            } catch (Throwable ignore) {
            }
            web = null;
        }
        super.onDestroy();
    }
}
