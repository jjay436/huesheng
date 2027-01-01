package com.jay.qingbo;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** 开屏：品牌图铺满（居中裁切），0.8 秒后进首页，不带动画。 */
public class SplashActivity extends Activity {

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable go = new Runnable() {
        @Override public void run() {
            startActivity(new Intent(SplashActivity.this, HomeActivity.class));
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
            finish();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 开屏要铺满整屏，状态栏那一条黑边也不留
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 30) {
            // 内容铺到状态栏底下，否则顶部会留一条状态栏高度的黑边
            getWindow().setDecorFitsSystemWindows(false);
        }
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF12161C);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setImageResource(R.drawable.splash);
        root.addView(iv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        // decor 还没 attach 时 getInsetsController() 会 NPE，必须放在 setContentView 之后
        root.post(new Runnable() {
            @Override public void run() { hideBars(); }
        });
        h.postDelayed(go, 800);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // EMUI 拿到焦点时会把状态栏放回来，这里再收一次
        if (hasFocus) hideBars();
    }

    private void hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            // 关键：内容铺到状态栏/导航栏底下，否则顶部会留一条状态栏高度的黑边
            WindowInsetsController c = null;
            try { c = getWindow().getInsetsController(); } catch (Throwable ignore) { }
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacks(go);
        super.onDestroy();
    }
}
