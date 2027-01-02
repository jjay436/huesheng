package com.jay.qingbo;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.view.ViewGroup;
import android.util.Log;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.Tracks;
import com.google.android.exoplayer2.text.Cue;
import com.google.android.exoplayer2.text.CueGroup;
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;
import com.google.android.exoplayer2.audio.AudioRendererEventListener;
import com.google.android.exoplayer2.audio.AudioSink;
import com.google.android.exoplayer2.mediacodec.MediaCodecInfo;
import com.google.android.exoplayer2.mediacodec.MediaCodecSelector;
import com.google.android.exoplayer2.mediacodec.MediaCodecUtil;
import com.google.android.exoplayer2.util.MimeTypes;
import com.google.android.exoplayer2.video.VideoSize;

/** 播放页：16:9 画面 + 控制条 + 底部横滑选集，参照腾讯视频。 */
public class PlayerActivity extends Activity {

    private ExoPlayer player;
    private SurfaceView surface;
    private View videoFrame, topBar, root;
    private LinearLayout sheet;
    private SeekBar seek;
    private ImageButton playBtn;
    private TextView tvTitle, tvTop, tvTip, tvCur, tvDur, btnSpeed;
    private LinearLayout llEps, controls, epsBar;
    /** 小屏画面下方原来是一大片黑，改成一条「好片推荐」横排（跟官方详情页下方那排同位置）。 */
    private LinearLayout recWrap;
    /** 直播小屏时画面下方那块：原来是留黑的推荐区，改成同组频道的台标选择条。 */
    private LinearLayout pickWrap;
    private LinearLayout pickRows;
    private TextView pickHeadSub;
    /** 节目单浮层：真节目表（51zmt），让人知道这个台今天都排了什么。 */
    private FrameLayout epgPanel;
    private LinearLayout epgList;
    private ScrollView epgSv;
    private View epgCurRow;
    private TextView epgHead;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String[] eps = new String[0];
    private String[] labels = new String[0];
    private String[] altNames = new String[0];
    private String id = "", titleIn = "", lineName = "", subIn = "";
    /** 部分直链要带 Referer 才给播，其它片源不用。 */
    private String ref = null;
    private String origin = null;
    private String uaExtra = null;
    private int index = 0;
    private String playUrl, realUrl;
    private Site.Detail detailCache;
    private boolean switchingLine;
    /** 直播：直接把频道的直链交给播放器，不走站点解析，也没有选集。 */
    private boolean liveIn = false;
    // ---- 电视式切台：同一分组里按列表顺序切上一个 / 下一个，原地换流不退出页面 ----
    private View chRow;
    private TextView btnPrev, btnNext, tvCh;
    private String groupIn = "";
    private java.util.List<Live.Ch> chList = null;
    private int chIdx = -1;
    /** 电视式换台浮层：中央台标小格，点了原地换台，不退出播放页。 */
    private FrameLayout chPanel;
    private boolean chPanelLand;
    // 聚合站的短链（r.jdshipin.com/xxx 这种）不带 .m3u8，靠后缀分不出是 HLS 还是 mp4；
    // 直播里先按普通文件播，报「解析不了」再换 HLS 重试一次
    private boolean hlsRetry;
    private com.google.android.exoplayer2.upstream.DataSource.Factory lastDs;
    private LinearLayout chPanelGrid;
    /** 约左下角那条 OSD：切台时闪一下「台名 · 第 N 台」，2.6 秒自己淡出。 */
    private TextView osd;
    private String[] liveAlt = new String[0];
    private final java.util.HashSet<String> triedLive = new java.util.HashSet<String>();
    /** B 站直播间 id：地址会过期，播不动就按它重取一次。 */
    private int biliRoom = 0;
    private boolean biliRetried = false;
    private long startPos = 0;
    /** 抓源工具给的总时长（整集 TS 不带索引，ExoPlayer 自己算不出来，没有它就显示 --:-- 也拖不动）。 */
    private long durHintMs = 0;
    private boolean dragging = false, resolving = false, full = false;
    private int errRetried = 0;
    private float aspect = 9f / 16f;
    /** 全屏时是否按原始比例留黑边（false=铺满裁切） */
    private boolean fitVideo = true;
    private TextView btnRatio;
    private TextView btnLine;
    /** 自动切线路时记下已经试过的线路，别原地打转 */
    private final java.util.HashSet<String> triedLines = new java.util.HashSet<String>();
    private boolean autoSwitching = false;
    /** 长按线路胶囊的测速结果（按可用+耗时排好序） */
    private java.util.List<Integer> probeOrder = null;
    private boolean[] probeOK = null;
    private long[] probeMs = null;
    private long probeAt = 0;
    private boolean probeBusy = false;
    private TextView tvSub, btnSub;
    private boolean subAvail = false, subEnabled = true;
    private final float[] speeds = {1f, 1.25f, 1.5f, 2f};
    private int speedIdx = 0;

    // ---- 手势（国产播放器那套：左半屏上下=亮度，右半屏上下=音量，横滑=快进） ----
    private static final int MODE_NONE = 0, MODE_BRIGHT = 1, MODE_VOLUME = 2, MODE_SEEK = 3;
    private GestureDetector gd;
    private int touchMode = MODE_NONE;
    private float downX, downY, startBright;
    private int startVolume;
    private long seekTarget;
    private AudioManager am;
    private int maxVolume = 15;
    private View hud;
    private TextView tvHud;
    private ProgressBar hudBar;
    private int seekSpanMs = 15 * 60 * 1000;

    private final Runnable hudHide = new Runnable() {
        @Override public void run() {
            if (hud != null) hud.setVisibility(View.GONE);
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (player != null) {
                long dur = player.getDuration();
                if (dur <= 0) dur = durHintMs;   // 整集 TS 没索引时用抓源给的长度，进度条和总时长才有意义
                if (dur > 0 && !dragging) {
                    seek.setMax((int) Math.min(dur, Integer.MAX_VALUE));
                    seek.setProgress((int) Math.min(player.getCurrentPosition(), dur));
                }
                tvCur.setText(liveIn ? "LIVE" : fmt(player.getCurrentPosition()));
                tvDur.setText(liveIn ? "直播" : (dur > 0 ? fmt(dur) : "--:--"));
            }
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 电视口径：播放页一律横屏。真机电视本来就横着，手机开「强制电视界面」时靠这句把屏转过来，
        // 否则会留在竖屏、画面只占中间一条。
        if (Tv.on(this)) setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        Net.applyProxy(Prefs.proxy(this));
        Net.installTrustAll();
        setContentView(R.layout.activity_player);

        surface = findViewById(R.id.surface);
        videoFrame = findViewById(R.id.video_frame);
        seek = findViewById(R.id.seek);
        playBtn = findViewById(R.id.btn_play);
        tvTitle = findViewById(R.id.tv_title);
        tvTop = findViewById(R.id.tv_top);
        tvTip = findViewById(R.id.tv_tip);
        tvCur = findViewById(R.id.tv_cur);
        tvDur = findViewById(R.id.tv_dur);
        btnSpeed = findViewById(R.id.btn_speed);
        btnRatio = findViewById(R.id.btn_ratio);
        btnRatio.setOnClickListener(v -> {
            fitVideo = !fitVideo;
            btnRatio.setText(fitVideo ? "适应" : "铺满");
            Toast.makeText(this, fitVideo ? "已按原始比例显示（留黑边）" : "已铺满屏幕（上下裁切）", Toast.LENGTH_SHORT).show();
            applyVideoSize();
        });
        llEps = findViewById(R.id.ll_eps);
        controls = findViewById(R.id.controls);
        epsBar = findViewById(R.id.eps_bar);
        root = findViewById(R.id.player_root);
        sheet = (LinearLayout) findViewById(R.id.sheet);
        topBar = findViewById(R.id.top_bar);
        hud = findViewById(R.id.hud);
        tvHud = findViewById(R.id.tv_hud);
        hudBar = findViewById(R.id.hud_bar);
        tvSub = findViewById(R.id.tv_sub);
        btnSub = findViewById(R.id.btn_sub);
        btnSub.setOnClickListener(v -> {
            subEnabled = !subEnabled;
            btnSub.setText(subEnabled ? "字幕 开" : "字幕 关");
            if (!subEnabled) tvSub.setText("");
        });
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) maxVolume = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        root.setFitsSystemWindows(false);
        root.setPadding(0, statusBarH(), 0, 0);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        playUrl = getIntent().getStringExtra("play");
        eps = getIntent().getStringArrayExtra("eps");
        labels = getIntent().getStringArrayExtra("labels");
        if (eps == null) eps = new String[0];
        if (labels == null) labels = new String[0];
        index = getIntent().getIntExtra("epIndex", 0);
        id = nz(getIntent().getStringExtra("id"));
        titleIn = nz(getIntent().getStringExtra("title"));
        lineName = nz(getIntent().getStringExtra("line"));
        subIn = nz(getIntent().getStringExtra("sub"));
        startPos = getIntent().getLongExtra("pos", 0);
        ref = getIntent().getStringExtra("ref");
        origin = getIntent().getStringExtra("origin");
        uaExtra = getIntent().getStringExtra("ua");
        String[] alt = getIntent().getStringArrayExtra("altNames");
        if (alt != null) altNames = alt;
        liveIn = getIntent().getBooleanExtra("live", false);
        String[] liveAlts = getIntent().getStringArrayExtra("alts");
        if (liveAlts != null) liveAlt = liveAlts;
        biliRoom = getIntent().getIntExtra("bili", 0);
        String gp = getIntent().getStringExtra("group");
        if (gp != null) groupIn = gp;

        // 抓源工具投递入口：huisheng://play?u=<URL 编码后的直链>&t=<标题>
        // 只认 http(s)，别的应用借道也放不出本地文件，安全面无增加。
        android.net.Uri du = getIntent().getData();
        if (du != null && "huisheng".equals(du.getScheme())) {
            String u = du.getQueryParameter("u");
            if (u != null && (u.startsWith("http://") || u.startsWith("https://"))) {
                playUrl = u;
                id = "ext:" + Integer.toHexString(u.hashCode());
                lineName = "抓源";
                liveIn = false;
                eps = new String[]{u};
                labels = new String[]{"整集"};
                index = 0;
            }
            String dt = du.getQueryParameter("t");
            if (dt != null && !dt.trim().isEmpty()) titleIn = dt;
            try {
                String dd = du.getQueryParameter("d");
                if (dd != null && !dd.trim().isEmpty()) {
                    long sec = Long.parseLong(dd.trim());
                    if (sec > 0) durHintMs = sec * 1000L;
                }
            } catch (Throwable ignore) {
            }
        }

        applyVideoSize();
        sheet.post(this::applyVideoSize);
        buildEpsBar();
        if (sheet != null) {
            LinearLayout.LayoutParams recLp = new LinearLayout.LayoutParams(-1, 0);
            recLp.weight = 1f;
            if (liveIn) {
                // 电视口径：小屏时下方别留黑，直接给同组台标做快选，点哪个原地换哪个
                pickWrap = buildChannelPicker();
                sheet.addView(pickWrap, recLp);
            } else {
                sheet.addView(buildRecommend(), recLp);
            }
        }
        updateTitle();
        refreshLineChip();
        // 电视直播的口径：点台进来就横屏全屏，别先给半屏画面再让用户按放大
        if (liveIn || Tv.on(this)) ui.postDelayed(this::toggleFull, 280);

        findViewById(R.id.btn_back).setOnClickListener(v -> onBackPressed());
        findViewById(R.id.btn_ext).setOnClickListener(v -> openExternal());
        findViewById(R.id.btn_full).setOnClickListener(v -> toggleFull());
        // 换线路挪到选集条左侧，点它弹线路列表（原地切，不跳回详情页）
        chRow = findViewById(R.id.ch_row);
        btnPrev = findViewById(R.id.btn_prev);
        btnNext = findViewById(R.id.btn_next);
        tvCh = findViewById(R.id.tv_ch);
        if (btnPrev != null) btnPrev.setOnClickListener(v -> switchCh(-1));
        if (btnNext != null) btnNext.setOnClickListener(v -> switchCh(1));
        // 电视软件的口径：点中间那颗「第 N / 总数」就弹台标墙，比一个个按 ◀▶ 快得多
        if (tvCh != null) tvCh.setOnClickListener(v -> showChPanel());
        if (chRow != null) chRow.setOnLongClickListener(v -> { showChPanel(); return true; });
        if (liveIn) loadChannelSiblings();
        btnLine = findViewById(R.id.btn_line);
        btnLine.setOnClickListener(v -> pickLine());
        btnLine.setOnLongClickListener(v -> { pickLineWithProbe(); return true; });
        refreshLineChip();
        if (liveIn) {
            // 直播没有选集、也没有"线路"概念（同名频道不同源由播放器自己切）：
            // 选集条和线路胶囊一起收掉，进度条锁死，那颗「选集」改成「节目单」——电视软件都有这口。
            epsBar.setVisibility(View.GONE);
            btnLine.setVisibility(View.GONE);
            TextView be = findViewById(R.id.btn_eps);
            be.setText("节目单");
            be.setVisibility(View.VISIBLE);
            be.setOnTouchListener((v, ev) -> {
                android.util.Log.i("qingbo", "eps touch act=" + ev.getAction() + " y=" + ev.getY());
                return false;
            });
            seek.setEnabled(false);
            tvDur.setText("直播");
        }

        playBtn.setOnClickListener(v -> {
            if (player == null) {
                resolutionAndPlay();
                return;
            }
            if (player.isPlaying()) {
                player.pause();
            } else {
                player.play();
            }
        });

        findViewById(R.id.btn_eps).setOnClickListener(v -> {
            android.util.Log.i("qingbo", "eps click live=" + liveIn);
            if (liveIn) {
                showEpgPanel();
                return;
            }
            if (llEps.getChildCount() > 0) {
                HorizontalScrollView hsv = (HorizontalScrollView) llEps.getParent();
                View cur = llEps.getChildAt(Math.min(index, llEps.getChildCount() - 1));
                hsv.smoothScrollTo(Math.max(0, cur.getLeft() - Ui.dp(this, 40)), 0);
            }
        });

        btnSpeed.setOnClickListener(v -> {
            speedIdx = (speedIdx + 1) % speeds.length;
            btnSpeed.setText("倍速 " + trim(speeds[speedIdx]) + "x");
            if (player != null) player.setPlaybackSpeed(speeds[speedIdx]);
        });

        setupGestures();

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) tvCur.setText(fmt(p));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                dragging = false;
                if (player != null && sb.getProgress() > 0) player.seekTo(sb.getProgress());
                tvCur.setText(fmt(sb.getProgress()));
            }
        });

        resolutionAndPlay();
        ui.postDelayed(ticker, 500);
        // 进来先给 3.5 秒看一眼片名/返回键，之后自动收起，画面不再被标题条压住
        videoFrame.post(() -> showControls(true));
    }

    // ================= 手势层 =================

    /** 单击=显示/收起控制条，双击=播放/暂停，左半屏上下滑=亮度，右半屏上下滑=音量，横滑=快进。 */
    private void setupGestures() {
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop() * 2;
        gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                boolean showing = topBar.getVisibility() == View.VISIBLE
                        || (full && controls.getVisibility() == View.VISIBLE);
                showControls(!showing);
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                // 全屏时控制条是收起来的：长按画面直接出节目单（这个台今天都排了什么），
                // 换台靠小屏下方的台标快选区、全屏的 ◀▶ 和左右滑，别都挤在长按上
                if (liveIn) showEpgPanel();
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                if (player == null) return true;
                if (player.isPlaying()) {
                    player.pause();
                    flashHud("❚❚  已暂停", -1);
                } else {
                    player.play();
                    flashHud("▶  继续播放", -1);
                }
                return true;
            }
        });

        // 手势挂在画面外层：挂在 SurfaceView 上时，点画面唤不出控制条（收起来就再也调不出来）
        videoFrame.setOnTouchListener((v, ev) -> {
            gd.onTouchEvent(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = ev.getY();
                    touchMode = MODE_NONE;
                    startBright = currentBrightness();
                    startVolume = am == null ? 0 : am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    long anyDur = player == null ? 0 : player.getDuration();
                    if (anyDur <= 0) anyDur = durHintMs;   // 整集 TS 没索引，用抓源的 d 兜底
                    if (anyDur > 0) seekSpanMs = (int) Math.min(anyDur, 15 * 60 * 1000L);
                    break;

                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    if (touchMode == MODE_NONE) {
                        if (Math.abs(dx) < slop && Math.abs(dy) < slop) break;
                        if (Math.abs(dx) > Math.abs(dy)) {
                            touchMode = MODE_SEEK;
                        } else {
                            touchMode = downX < v.getWidth() / 2f ? MODE_BRIGHT : MODE_VOLUME;
                        }
                    }
                    // 竖屏画面只有两百来 dp，用屏高的七成做行程，手感才不至于一划到底
                    float unit = Math.max(v.getHeight() * 0.7f, Ui.dp(this, 260));
                    if (touchMode == MODE_BRIGHT) {
                        float nb = clamp(startBright - dy / unit, 0.03f, 1f);
                        setBrightness(nb);
                        flashHud("☀  亮度 " + Math.round(nb * 100) + "%", Math.round(nb * 100));
                    } else if (touchMode == MODE_VOLUME) {
                        if (am == null) break;
                        float nv = clamp(startVolume - dy / unit * maxVolume, 0f, maxVolume);
                        int iv = Math.round(nv);
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, iv, 0);
                        int pct = Math.round(iv * 100f / maxVolume);
                        flashHud((iv == 0 ? "🔇" : "🔊") + "  音量 " + pct + "%", pct);
                    } else if (touchMode == MODE_SEEK) {
                        long dur = player == null ? 0 : player.getDuration();
                        if (dur <= 0) dur = durHintMs;
                        if (dur <= 0) break;
                        long cur = player.getCurrentPosition();
                        long delta = (long) (dx / (float) Math.max(1, v.getWidth()) * seekSpanMs);
                        seekTarget = clamp(cur + delta, 0, dur);
                        flashHud(fmt(seekTarget) + "  /  " + fmt(dur),
                                (int) (seekTarget * 100 / dur));
                    }
                    break;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (touchMode == MODE_SEEK && player != null) {
                        long dur = player.getDuration();
                        if (dur <= 0) dur = durHintMs;
                        if (dur > 0) {
                            player.seekTo(clamp(seekTarget, 0, dur));
                            tvCur.setText(fmt(seekTarget));
                        }
                    }
                    if (touchMode != MODE_NONE) hideHudSoon();
                    touchMode = MODE_NONE;
                    break;
            }
            return true;
        });
    }

    private void flashHud(String text, int progress) {
        if (hud == null || tvHud == null) return;
        tvHud.setText(text);
        if (hudBar != null) {
            hudBar.setVisibility(progress < 0 ? View.GONE : View.VISIBLE);
            if (progress >= 0) hudBar.setProgress(Math.max(0, Math.min(100, progress)));
        }
        hud.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hudHide);
        ui.postDelayed(hudHide, 1100);
    }

    private void hideHudSoon() {
        ui.removeCallbacks(hudHide);
        ui.postDelayed(hudHide, 900);
    }

    /** 本项目没有 PlayerView，ExoPlayer 给的字幕 cue 要自己画到画面底部。 */
    private void renderCues(java.util.List<Cue> cues) {
        if (tvSub == null) return;
        if (!subEnabled || cues == null || cues.isEmpty()) {
            tvSub.setText("");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (Cue c : cues) {
            if (c.text == null) continue;
            String s = c.text.toString().replaceAll("<[^>]*>", "").trim();
            if (s.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        tvSub.setText(sb);
    }

    private void setSubBottomMargin(int dp) {
        if (tvSub == null) return;
        ViewGroup.LayoutParams lp = tvSub.getLayoutParams();
        if (lp instanceof FrameLayout.LayoutParams) {
            ((FrameLayout.LayoutParams) lp).bottomMargin = Ui.dp(this, dp);
            tvSub.setLayoutParams(lp);
        }
    }

    private float currentBrightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b < 0) {
            try {
                b = android.provider.Settings.System.getInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f;
            } catch (Exception e) {
                b = 0.5f;
            }
        }
        return clamp(b, 0.03f, 1f);
    }

    private void setBrightness(float v) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = clamp(v, 0.03f, 1f);
        getWindow().setAttributes(lp);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static long clamp(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private void updateTitle() {
        String lab = index < labels.length ? labels[index] : "";
        String t = titleIn + (lab.isEmpty() ? "" : " · " + lab);
        if (liveIn) {
            // 直播页标题第二段给当前节目（51zmt 节目单），没有节目单才退回「直播」
            String ep = Epg.title(this, titleIn);
            t = titleIn + " · " + (ep == null ? "直播" : ep);
        }
        tvTitle.setText(t);
        tvTop.setText(t);
    }

    private void buildEpsBar() {
        llEps.removeAllViews();
        for (int i = 0; i < eps.length; i++) {
            final int idx = i;
            String num = i < labels.length ? labels[i].replaceAll("[^0-9]", "") : String.valueOf(i + 1);
            TextView t = Ui.label(this, num.isEmpty() ? String.valueOf(i + 1) : num, 12,
                    idx == index ? android.graphics.Color.WHITE : 0xFFC9C9CE, false);
            t.setGravity(android.view.Gravity.CENTER);
            t.setBackground(idx == index ? Ui.round(this, Ui.ACCENT, 8) : Ui.round(this, Ui.CARD2, 8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 34));
            lp.rightMargin = Ui.dp(this, 8);
            t.setLayoutParams(lp);
            t.setOnClickListener(v -> {
                index = idx;
                triedLines.clear();
                probeOrder = null;
                probeOK = null;
                probeMs = null;
                probeAt = 0;
                playUrl = eps[index];
                startPos = 0;
                updateTitle();
                buildEpsBar();
                resolutionAndPlay();
            });
            llEps.addView(t);
        }
    }

    private int statusBarH() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        int h = id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 24);
        return h;
    }

    private void applyVideoSize() {
        if (videoFrame == null) return;
        int vw = root != null ? root.getWidth() : 0;
        int vh = root != null ? root.getHeight() : 0;
        if (vw <= 0 || vh <= 0) {         // 还没量到就用屏幕尺寸兜底
            vw = getResources().getDisplayMetrics().widthPixels;
            vh = getResources().getDisplayMetrics().heightPixels;
        }
        ViewGroup.LayoutParams lp = videoFrame.getLayoutParams();
        if (full) {
            // 全屏必须按视频真实宽高比排画面：适应=整幅可见留黑边，铺满=等比例放大后裁切，
            // 不能直接把 16:9 拉满到 2453x1133 这种更宽的屏幕（会横向拉伸、人物变扁）。
            float ra = aspect <= 0.01f ? 9f / 16f : aspect;   // 高/宽
            float va = 1f / ra;                              // 宽/高
            float screenRatio = (float) vw / vh;
            if (fitVideo) {
                if (screenRatio > va) { lp.height = vh; lp.width = Math.round(vh * va); }
                else { lp.width = vw; lp.height = Math.round(vw / va); }
            } else {
                if (screenRatio > va) { lp.width = vw; lp.height = Math.round(vw / va); }
                else { lp.height = vh; lp.width = Math.round(vh * va); }
            }
            if (lp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER;
            }
        } else {
            if (lp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) lp).gravity = android.view.Gravity.TOP;
            }
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            // 画面按 16:9 定死，下方面板吃满剩下的高度（面板里是推荐流，
            // 不再反过来压画面，避免画面越来越小）
            int h = (int) (vw * aspect);
            int maxH = (int) (vh * 0.45f);
            if (h > maxH) h = maxH;
            if (h < Ui.dp(this, 160)) h = Ui.dp(this, 160);
            lp.height = h;
        }
        videoFrame.setLayoutParams(lp);
        // 竖屏时控制面板紧贴画面下沿（不再贴屏幕底，避免中间一大片死黑）；
        // 全屏时面板改成叠在画面底部的半透明控制条。
        if (sheet != null) {
            ViewGroup.LayoutParams raw = sheet.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) raw;
                slp.gravity = full ? android.view.Gravity.BOTTOM : android.view.Gravity.TOP;
                slp.topMargin = full ? 0 : lp.height;
                slp.height = full ? ViewGroup.LayoutParams.WRAP_CONTENT
                        : (vh - lp.height - (root == null ? 0 : root.getPaddingTop()));
                sheet.setLayoutParams(slp);
            }
        }
        videoFrame.requestLayout();
    }

    private void applyImmersive(boolean on) {
        View d = getWindow().getDecorView();
        if (on) {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } else {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    private final Runnable hideTask = new Runnable() {
        @Override public void run() {
            // 片名条、控制条、选集/线路条一起收：画面下方不再常挂「线路·秒播」，看着像片源很少
            topBar.setVisibility(View.GONE);
            controls.setVisibility(View.GONE);
            if (epsBar != null && !liveIn) epsBar.setVisibility(View.GONE);
        }
    };

    /** 点一下画面唤出，3.5 秒后整组收起；竖屏同样收（跟官方内嵌播放器一个行为）。 */
    private void showControls(boolean show) {
        ui.removeCallbacks(hideTask);
        topBar.setVisibility(show ? View.VISIBLE : View.GONE);
        controls.setVisibility(show ? View.VISIBLE : View.GONE);
        if (epsBar != null && !liveIn) epsBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            if (Tv.on(this)) Focus.focusFirst(controls);
            ui.postDelayed(hideTask, 6000);
        }
    }

    /** 竖屏小屏下方原来一大片黑，改成可滚的推荐区（跟官方「好片推荐」一样的样式，多组填满）。 */
    private static final String[][] REC_GROUPS = {
            {"好片推荐", "/label/new.html"},
            {"热门电影", "/channel/1.html"},
            {"热播剧集", "/channel/2.html"},
            {"综艺动漫", "/channel/3.html"},
    };

    /** 小屏时画面下方的频道快选区：当前这一组全部台，横滑点选原地换台。 */
    private LinearLayout buildChannelPicker() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(0xFF0B0B0D);
        wrap.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), 0, Ui.dp(this, 8));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView hd = Ui.label(this, "频道", 15, Ui.TEXT, true);
        head.addView(hd);
        TextView sub = Ui.label(this, groupIn.isEmpty() ? "" : (" · " + groupIn), 11, Ui.DIM, false);
        head.addView(sub);
        head.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        // 这块原本只是「点台标换台」的说明字，改成能点的「节目单 ›」：
        // 电视软件里看节目单是高频动作，放在台标墙标题行比藏控制条里好找
        TextView tip = Ui.label(this, "节目单 ›", 11, CY, true);
        tip.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4));
        tip.setOnClickListener(v -> showEpgPanel());
        head.addView(tip);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.rightMargin = Ui.dp(this, 16);
        hp.bottomMargin = Ui.dp(this, 8);
        wrap.addView(head, hp);

        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        epgSv = new ScrollView(this);
        ScrollView sv = epgSv;
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(rows, new FrameLayout.LayoutParams(-1, -2));
        wrap.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        pickRows = rows;
        pickHeadSub = sub;
        fillChannelPicker();
        return wrap;
    }

    /** 把当前组的台画进快选区，当前台青绿高亮；台多时分两行横滑，别挤成一条细线。 */
    private void fillChannelPicker() {
        if (pickRows == null) return;
        pickRows.removeAllViews();
        if (pickHeadSub != null) {
            pickHeadSub.setText(chList == null || chList.isEmpty()
                    ? "" : (" · " + (groupIn.isEmpty() ? "全部" : groupIn) + " " + chList.size() + " 台"));
        }
        if (chList == null || chList.isEmpty()) return;
        int perRow = 6;
        int total = Math.min(chList.size(), 48);
        LinearLayout row = null;
        for (int i = 0; i < total; i++) {
            final int idx = i;
            final Live.Ch ch = chList.get(i);
            if (i % perRow == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = Ui.dp(this, 8);
                rlp.rightMargin = Ui.dp(this, 16);
                pickRows.addView(row, rlp);
            }
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            boolean on = idx == chIdx;
            FrameLayout lb = Logos.box(this, ch, 44, 10, tintOf(ch.name), 13, 0xFFEFEFF4, true);
            if (on) {
                // 当前台加一圈青绿，一眼看出你现在在哪个台
                GradientDrawable gd = new GradientDrawable();
                gd.setColor(tintOf(ch.name));
                gd.setCornerRadius(Ui.dp(this, 10));
                gd.setStroke(Ui.dp(this, 2), 0xFF41E4E0);
                lb.setBackground(gd);
            }
            cell.addView(lb, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 40)));
            TextView nm = Ui.label(this, ch.name, 9, on ? 0xFF41E4E0 : Ui.DIM, on);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            nm.setGravity(android.view.Gravity.CENTER);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(Ui.dp(this, 56), -2);
            np.topMargin = Ui.dp(this, 4);
            cell.addView(nm, np);
            cell.setOnClickListener(v -> switchTo(idx));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.dp(this, 56), -2);
            row.addView(cell, cp);
        }
    }

    private View buildRecommend() {
        recWrap = new LinearLayout(this);
        recWrap.setOrientation(LinearLayout.VERTICAL);
        recWrap.setBackgroundColor(0xFF0B0B0D);
        recWrap.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 6));

        LinearLayout groups = new LinearLayout(this);
        groups.setOrientation(LinearLayout.VERTICAL);
        // 先把 4 个组的骨架一次性建好，数据到了只往组里塞卡片：
        // 边测量边 addView 会让第一组被压扁（标题只剩半行）
        java.util.List<LinearLayout> slots = new java.util.ArrayList<>();
        java.util.List<View> boxes = new java.util.ArrayList<>();
        for (String[] g : REC_GROUPS) {
            LinearLayout[] slot = new LinearLayout[1];
            View box = recGroupShell(g[0], slot);
            slots.add(slot[0]);
            boxes.add(box);
            groups.addView(box);
        }
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(groups, new FrameLayout.LayoutParams(-1, -2));
        recWrap.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        loadRecommend(slots, boxes);
        return recWrap;
    }

    private void loadRecommend(final java.util.List<LinearLayout> slots, final java.util.List<View> boxes) {
        new Thread(() -> {
            for (int gi = 0; gi < REC_GROUPS.length; gi++) {
                final int k = gi;
                java.util.List<Site.Item> got = null;
                try {
                    java.util.List<Site.Item> r = Site.list(REC_GROUPS[k][1]);
                    if (r != null && !r.isEmpty()) got = r;
                    android.util.Log.i("qingbo", "rec " + REC_GROUPS[k][0] + " n="
                            + (r == null ? -1 : r.size()));
                } catch (Throwable e) {
                    android.util.Log.i("qingbo", "rec " + REC_GROUPS[k][0] + " fail " + e);
                }
                final java.util.List<Site.Item> fg = new java.util.ArrayList<>();
                if (got != null) {
                    for (Site.Item it : got) {
                        if (it.id != null && it.id.equals(id)) continue;
                        fg.add(it);
                        if (fg.size() >= 10) break;
                    }
                }
                ui.post(() -> {
                    if (fg.isEmpty()) {
                        boxes.get(k).setVisibility(View.GONE);
                        return;
                    }
                    fillRecGroup(slots.get(k), fg);
                });
            }
        }, "rec").start();
    }

    /** 一组推荐的骨架：标题 + 空的横滑容器（返回整块，slot[0] 是放卡片的那一行）。 */
    private View recGroupShell(String heading, LinearLayout[] slot) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), 0, Ui.dp(this, 4));

        TextView hd = Ui.label(this, heading, 15, Ui.TEXT, true);
        hd.setPadding(0, 0, 0, Ui.dp(this, 8));
        box.addView(hd);

        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.addView(ll, new FrameLayout.LayoutParams(-2, -2));
        box.addView(hsv);
        slot[0] = ll;
        return box;
    }

    /** 往一组里塞横滑海报卡，点开直接进详情页。 */
    private void fillRecGroup(LinearLayout ll, java.util.List<Site.Item> items) {
        int w = Ui.dp(this, 96);
        int gap = Ui.dp(this, 10);
        for (final Site.Item it : items) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Covers.load(this, iv, it.id, it.poster, it.title, it.sub);
            card.addView(iv, new LinearLayout.LayoutParams(w, (int) (w * 1.42f)));
            TextView t = Ui.label(this, it.title, 11, 0xFFDCDCE2, false);
            t.setMaxLines(1);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(w, -2);
            tlp.topMargin = Ui.dp(this, 5);
            card.addView(t, tlp);
            card.setOnClickListener(v -> {
                Intent i = new Intent(this, DetailActivity.class);
                i.putExtra("id", it.id);
                i.putExtra("title", it.title);
                i.putExtra("sub", it.sub);
                i.putExtra("poster", it.poster);
                startActivity(i);
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(w, -2);
            clp.rightMargin = gap;
            ll.addView(card, clp);
        }
    }

    private void toggleFull() {
        if (Tv.on(this)) full = true;   // 电视上不存在「小屏」，任何一次切换都回到全屏
        else full = !full;
        hideEpgPanel();
        if (full) {
            sheet.setBackgroundColor(0x00000000);
            if (recWrap != null) recWrap.setVisibility(View.GONE);
            if (pickWrap != null) pickWrap.setVisibility(View.GONE);
            controls.setBackgroundColor(0xB3000000);
            controls.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 12));
            tvTitle.setVisibility(View.GONE);
            topBar.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 16), 0);
            setSeekTopMargin(4);
            epsBar.setVisibility(View.GONE);
            // 直播全屏也要留「节目单」这口，电视软件里全屏也点得到节目单
            findViewById(R.id.btn_eps).setVisibility(liveIn ? View.VISIBLE : View.GONE);
            root.setPadding(0, 0, 0, 0);
            applyImmersive(true);
            // 手机上靠转屏进全屏；电视/强电视模式也必须显式锁横屏，不能指望设备自然是横的
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            btnRatio.setVisibility(View.VISIBLE);
            btnRatio.setText(fitVideo ? "适应" : "铺满");
            setSubBottomMargin(92);
            showControls(true);
        } else {
            ui.removeCallbacks(hideTask);
            sheet.setBackgroundColor(0xFF0B0B0D);
            if (recWrap != null) recWrap.setVisibility(View.VISIBLE);
            if (pickWrap != null) pickWrap.setVisibility(View.VISIBLE);
            controls.setBackgroundColor(0xFF0B0B0D);
            controls.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 8));
            tvTitle.setVisibility(View.VISIBLE);
            topBar.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 12), 0);
            setSeekTopMargin(18);
            epsBar.setVisibility(View.VISIBLE);
            findViewById(R.id.btn_eps).setVisibility(View.VISIBLE);
            root.setPadding(0, statusBarH(), 0, 0);
            applyImmersive(false);
            setRequestedOrientation(Tv.on(this)
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            btnRatio.setVisibility(View.GONE);
            setSubBottomMargin(10);
            showControls(true);
        }
        videoFrame.post(this::applyVideoSize);
        videoFrame.postDelayed(this::applyVideoSize, 350);   // 旋转完成后再量一次，避免半屏/留黑边
    }

    private void setSeekTopMargin(int dp) {
        ViewGroup.LayoutParams lp = seek.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).topMargin = Ui.dp(this, dp);
            seek.setLayoutParams(lp);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        // 物理旋转会和「全屏」标记脱节：横屏就当全屏、竖屏就当小屏，
        // 否则横屏时按返回会直接退出播放页，而不是回到小屏
        if (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE && !full) {
            full = true;
            applyImmersive(true);
            showControls(true);
        } else if (cfg.orientation == Configuration.ORIENTATION_PORTRAIT && full) {
            full = false;
            applyImmersive(false);
        }
        videoFrame.post(this::applyVideoSize);
    }

    /** 遥控器：控制条收着时上下换台 / 左右快进快退（直播时左右调音量）/ OK 唤控制条 / 长按 OK 出节目单。 */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        final int k = e.getKeyCode();
        final int act = e.getAction();
        final boolean ctrls = controls != null && controls.getVisibility() == View.VISIBLE;
        if (act == android.view.KeyEvent.ACTION_DOWN) {
            if (k == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    || k == android.view.KeyEvent.KEYCODE_MEDIA_PLAY
                    || k == android.view.KeyEvent.KEYCODE_MEDIA_PAUSE) {
                if (player != null) {
                    if (player.isPlaying()) player.pause();
                    else player.play();
                    flashHud(player.isPlaying() ? "▶  继续播放" : "❚❚  已暂停", 1200);
                }
                return true;
            }
            if (!ctrls) {
                if (k == android.view.KeyEvent.KEYCODE_DPAD_UP) {
                    if (liveIn) {
                        switchCh(-1);
                        return true;
                    }
                } else if (k == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (liveIn) {
                        switchCh(1);
                        return true;
                    }
                } else if (k == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                    nudge(-1);
                    return true;
                } else if (k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
                    nudge(1);
                    return true;
                } else if (k == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                        || k == android.view.KeyEvent.KEYCODE_ENTER
                        || k == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    if (e.getRepeatCount() >= 1 && liveIn) {
                        showEpgPanel();          // 长按 OK：节目单
                        return true;
                    }
                    showControls(true);
                    return true;
                }
            } else {
                View f = getCurrentFocus();
                if (f == null || !f.isShown()) {
                    Focus.decorate(controls);
                    if (Focus.focusFirst(controls)) return true;
                }
            }
        }
        return super.dispatchKeyEvent(e);
    }

    /** 直播：左右=音量；点播：左右=快退/快进 15 秒。 */
    private void nudge(int dir) {
        if (liveIn) {
            if (am == null) return;
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int to = Math.max(0, Math.min(maxVolume, cur + dir));
            if (to == cur) return;
            am.setStreamVolume(AudioManager.STREAM_MUSIC, to, 0);
            flashHud("音量 " + (to * 100 / Math.max(1, maxVolume)) + "%", 1000);
            return;
        }
        if (player == null) return;
        long dur = player.getDuration();
        if (dur <= 0) dur = durHintMs;
        if (dur <= 0) return;
        long t = player.getCurrentPosition() + dir * 15000L;
        if (t < 0) t = 0;
        if (t > dur) t = dur;
        player.seekTo(t);
        if (tvCur != null) tvCur.setText(fmt(t));
        flashHud((dir > 0 ? "▶▶ " : "◀◀ ") + fmt(t), 1000);
    }

    @Override
    public void onBackPressed() {
        // 浮层开着时，返回键先关浮层，不要一按就退播放页
        if (epgOn()) {
            hideEpgPanel();
            return;
        }
        if (chPanelOn()) {
            hideChPanel();
            return;
        }
        boolean land = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (full || land) {
            if (!full) full = true;   // 状态先补正，toggleFull 才会走「退出全屏」这一支
            toggleFull();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && full) applyImmersive(true);
    }

    /** 把同组频道取出来（B 站直播按分区组取，普通台按分组取），顺便定位当前台。 */
    private void loadChannelSiblings() {
        if (chRow != null) chRow.setVisibility(View.VISIBLE);
        new Thread(() -> {
            java.util.List<Live.Ch> list;
            if (groupIn.startsWith("B站")) list = Live.biliChannels(groupIn);
            else if (groupIn.isEmpty()) list = Live.channels();
            else list = Live.groupChannels(groupIn);
            final java.util.List<Live.Ch> got = list == null ? new java.util.ArrayList<Live.Ch>()
                    : new java.util.ArrayList<Live.Ch>(list);
            ui.post(() -> {
                chList = got;
                chIdx = -1;
                for (int i = 0; i < chList.size(); i++) {
                    if (chList.get(i).name.equals(titleIn)) {
                        chIdx = i;
                        break;
                    }
                }
                updateChLabel();
                if (pickWrap != null) fillChannelPicker();
            });
        }).start();
    }

    private void updateChLabel() {
        if (tvCh == null) return;
        if (chList == null || chList.isEmpty()) {
            tvCh.setText("单台");
            return;
        }
        int i = chIdx < 0 ? 1 : chIdx + 1;
        // 全屏时这行只剩它当入口：写成「换台 3/60」，一眼看得出能点
        tvCh.setText("换台 " + i + "/" + chList.size());
    }

    /** dir=-1 上一个台，dir=+1 下一个台；到头发了就从另一头接上（电视那套循环切）。 */
    private void switchCh(int dir) {
        if (!liveIn) return;
        if (chList == null || chList.size() < 2) {
            toastTip("这一组只有一个台");
            return;
        }
        final int n = chList.size();
        int i = chIdx < 0 ? 0 : (chIdx + dir + n) % n;
        switchTo(i);
    }

    /** 换到列表里第 i 个台：◀▶、台标墙、点台都走这里，切台逻辑只有一份。 */
    private void switchTo(int i) {
        if (!liveIn) return;
        if (chList == null || chList.isEmpty()) return;
        final int n = chList.size();
        i = ((i % n) + n) % n;
        final Live.Ch t = chList.get(i);
        chIdx = i;
        titleIn = t.name;
        updateTitle();
        if (epgOn()) fillEpgPanel();
        Epg.warm(this, java.util.Collections.singletonList(t.name), 1, new Runnable() {
            @Override
            public void run() {
                updateTitle();
                if (epgOn()) fillEpgPanel();
            }
        });
        updateChLabel();
        flashOsd(t.name + " · 第 " + (i + 1) + " 台");
        if (chPanelOn()) fillChPanel();
        if (pickWrap != null) fillChannelPicker();
        tvTip.setText("切到「" + t.name + "」…");
        if (player != null) {
            player.release();
            player = null;
        }
        if (t.bili()) {
            final int room = t.roomId;
            new Thread(() -> {
                final String u = Bili.playUrl(room);
                ui.post(() -> {
                    if (u == null || u.isEmpty()) {
                        tvTip.setText("这个直播间取不到地址，再切下一个");
                        return;
                    }
                    playUrl = u;
                    biliRoom = room;
                    startPlay(u);
                });
            }).start();
            return;
        }
        java.util.List<String> alts = Live.altsOf(t.name);
        String u = (alts == null || alts.isEmpty()) ? t.url : alts.get(0);
        if (u == null || u.isEmpty()) {
            tvTip.setText("这个台没有可用地址");
            return;
        }
        playUrl = u;
        // 换台也算「上次看到这里」：回直播页顶部预览条跟着换，不会永远停在第一次点开那个台
        Prefs.setLiveLast(this, t.name, t.group, u);
        startPlay(u);
    }

    private void toastTip(String msg) {
        tvTip.setText(msg);
    }

    // ================= 电视式换台浮层 =================

    private boolean chPanelOn() {
        return chPanel != null && chPanel.getVisibility() == View.VISIBLE;
    }

    // ===== 节目单（真数据，51zmt）：电视软件里点「节目单」就能看到这个台今天都排了什么 =====
    private static final int CY = 0xFF41E4E0;

    private boolean epgOn() {
        return epgPanel != null && epgPanel.getVisibility() == View.VISIBLE;
    }

    private void showEpgPanel() {
        if (!liveIn) return;
        if (osd != null) {
            osd.animate().cancel();
            osd.setVisibility(View.GONE);
        }
        if (epgPanel == null) buildEpgPanel();
        fillEpgPanel();
        epgPanel.setVisibility(View.VISIBLE);
        showControls(false);
        scrollEpgToNow();
    }

    /** 一打开就停在「正在播」那一档：等浮层可见、排完版再滚，不然 getTop 还是 0。 */
    private void scrollEpgToNow() {
        if (epgSv == null || epgCurRow == null) return;
        epgSv.postDelayed(new Runnable() {
            @Override public void run() {
                if (!epgOn()) return;
                int top = epgCurRow.getTop();
                if (top > 0) epgSv.scrollTo(0, Math.max(0, top - Ui.dp(PlayerActivity.this, 6)));
            }
        }, 220);
    }

    private void hideEpgPanel() {
        if (epgPanel != null) epgPanel.setVisibility(View.GONE);
    }

    private void buildEpgPanel() {
        epgPanel = new FrameLayout(this);
        epgPanel.setBackgroundColor(0x99000000);
        epgPanel.setOnClickListener(v -> hideEpgPanel());

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 10));
        card.setBackground(Ui.round(this, 0xF214161A, 16));
        card.setOnClickListener(v -> { });

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView ti = Ui.label(this, "节目单", 15, Ui.TEXT, true);
        head.addView(ti, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView cls = Ui.label(this, "×", 20, 0xFFBFBFC6, false);
        cls.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 6), 0);
        cls.setOnClickListener(v -> hideEpgPanel());
        head.addView(cls);
        card.addView(head, new LinearLayout.LayoutParams(-1, -2));

        epgHead = Ui.label(this, "", 11, Ui.DIM, false);
        epgHead.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 8));
        card.addView(epgHead, new LinearLayout.LayoutParams(-1, -2));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        epgList = new LinearLayout(this);
        epgList.setOrientation(LinearLayout.VERTICAL);
        sv.addView(epgList, new LinearLayout.LayoutParams(-1, -2));
        int h = Math.min(Ui.dp(this, 430), (int) (getResources().getDisplayMetrics().heightPixels * 0.52f));
        card.addView(sv, new LinearLayout.LayoutParams(-1, h));

        TextView tip = Ui.label(this, "节目表来自 51zmt · 该频道现在是直播流，播过的档看不了回放", 10, Ui.DIM, false);
        tip.setGravity(android.view.Gravity.CENTER);
        tip.setPadding(0, Ui.dp(this, 8), 0, 0);
        card.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-1, -2);
        clp.gravity = android.view.Gravity.CENTER;
        clp.leftMargin = Ui.dp(this, 18);
        clp.rightMargin = Ui.dp(this, 18);
        epgPanel.addView(card, clp);
        epgPanel.setVisibility(View.GONE);
        FrameLayout pr = findViewById(R.id.player_root);
        if (pr != null) pr.addView(epgPanel, new FrameLayout.LayoutParams(-1, -1));
    }

    private void fillEpgPanel() {
        if (epgList == null) return;
        epgList.removeAllViews();
        final String chName = titleIn;
        if (epgHead != null) epgHead.setText(chName + " · 今天");
        java.util.List<String[]> list = Epg.slots(this, chName);
        if (list == null || list.isEmpty()) {
            TextView w = Ui.label(this, "正在拉节目表…", 12, Ui.DIM, false);
            w.setGravity(android.view.Gravity.CENTER);
            w.setPadding(0, Ui.dp(this, 26), 0, Ui.dp(this, 26));
            epgList.addView(w, new LinearLayout.LayoutParams(-1, -2));
            // 缓存里没有就先拉一次，回来了再刷；拉不到就照实说没有节目单
            Epg.warm(this, java.util.Collections.singletonList(chName), 1, new Runnable() {
                @Override
                public void run() {
                    if (epgOn() && chName.equals(titleIn)) fillEpgPanel();
                }
            });
            return;
        }
        int nowMin = nowMinutes();
        View curRow = null;
        for (int i = 0; i < list.size(); i++) {
            String[] s = list.get(i);
            if (s == null || s.length < 3) continue;
            // Epg.slots 的元素顺序是 {节目名, 开始, 结束}
            int st = mins(s[1]);
            int en = mins(s[2]);
            if (en <= st) en += 24 * 60;
            boolean on = nowMin >= st && nowMin < en;
            boolean past = !on && nowMin >= st;
            // 播完的档看不了回放，列出来只会让人一直往下翻，直接从「正在播」开列
            boolean future = nowMin < st;
            if (!on && !future) continue;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 10), Ui.dp(this, 11));
            row.setBackground(Ui.round(this, on ? 0x33E0F7F5 : Ui.CARD2, 10));

            TextView t1 = Ui.label(this, s[1], 11, on ? CY : (past ? Ui.SUB : Ui.DIM), false);
            t1.setWidth(Ui.dp(this, 46));
            row.addView(t1, new LinearLayout.LayoutParams(Ui.dp(this, 46), -2));

            TextView t2 = Ui.label(this, Epg.plain(s[0]), 13, on ? CY : (past ? 0xFF8E8E96 : 0xFFEFEFF4), on || on);
            t2.setMaxLines(1);
            t2.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1f);
            lp2.leftMargin = Ui.dp(this, 10);
            lp2.rightMargin = Ui.dp(this, 8);
            row.addView(t2, lp2);

            String tag = on ? "正在播" : (past ? "已播完" : s[2] + " 起");
            TextView t3 = Ui.label(this, tag, 10, on ? CY : (past ? Ui.DIM : 0xFF9CE3DE), false);
            t3.setBackground(Ui.round(this, on ? 0x3341E4E0 : Ui.NAV, 8));
            t3.setPadding(Ui.dp(this, 8), Ui.dp(this, 3), Ui.dp(this, 8), Ui.dp(this, 3));
            row.addView(t3);

            if (on && curRow == null) curRow = row;
            final boolean isPast = past;
            final String pname = Epg.plain(s[0]);
            row.setOnClickListener(v -> {
                if (isPast) toastTip("「" + pname + "」已经播完，这个频道只能看直播");
                else hideEpgPanel();
            });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.topMargin = Ui.dp(this, 6);
            epgList.addView(row, rlp);
        }
        epgCurRow = curRow;
        if (epgList.getChildCount() == 0) {
            TextView w = Ui.label(this, "今天的节目都播完了，明天再来", 12, Ui.DIM, false);
            w.setGravity(android.view.Gravity.CENTER);
            w.setPadding(0, Ui.dp(this, 26), 0, Ui.dp(this, 26));
            epgList.addView(w, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private int nowMinutes() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
    }

    /** "20:21" → 1221；解析不了返回 -1。 */
    private int mins(String hhmm) {
        if (hhmm == null) return -1;
        int p = hhmm.indexOf(':');
        if (p <= 0) return -1;
        try {
            int h = Integer.parseInt(hhmm.substring(0, p).trim());
            int m = Integer.parseInt(hhmm.substring(p + 1).trim());
            return h * 60 + m;
        } catch (Exception e) {
            return -1;
        }
    }

    private void showChPanel() {
        if (!liveIn) return;
        if (chList == null || chList.size() < 2) {
            toastTip("这一组只有一个台");
            return;
        }
        // 台标墙一开就把 OSD 收起来：左下那条小字正好压在卡片左边缘下面，露半截更难看
        if (osd != null) {
            osd.animate().cancel();
            osd.setVisibility(View.GONE);
        }
        // 竖屏/横屏两套密度和留白，转屏后必须重建，不然卡片还是老尺寸
        boolean landNow = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        if (chPanel != null && chPanelLand != landNow) {
            FrameLayout pr0 = findViewById(R.id.player_root);
            if (pr0 != null) pr0.removeView(chPanel);
            chPanel = null;
        }
        if (chPanel == null) buildChPanel();
        fillChPanel();
        chPanel.setVisibility(View.VISIBLE);
        showControls(false);
    }

    private void hideChPanel() {
        if (chPanel != null) chPanel.setVisibility(View.GONE);
    }

    /** 中央那块「换台」卡片：三列台标墙，点了原地换台，浮层不关，方便连着往下翻。 */
    private void buildChPanel() {
        chPanel = new FrameLayout(this);
        chPanel.setBackgroundColor(0x99000000);
        chPanel.setOnClickListener(v -> hideChPanel());

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 10));
        card.setBackground(Ui.round(this, 0xF214161A, 16));
        card.setOnClickListener(v -> { });

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView ti = Ui.label(this, "换台", 14, Ui.TEXT, true);
        head.addView(ti, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView cls = Ui.label(this, "×", 20, 0xFFBFBFC6, false);
        cls.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 6), 0);
        cls.setOnClickListener(v -> hideChPanel());
        head.addView(cls);
        card.addView(head, new LinearLayout.LayoutParams(-1, -2));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        chPanelGrid = new LinearLayout(this);
        chPanelGrid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, -2);
        gp.topMargin = Ui.dp(this, 2);
        sv.addView(chPanelGrid, gp);
        // 横屏（全屏）时屏幕矮、宽：卡片放宽、列表给到 72% 屏高，纵屏保持原样
        boolean landNow = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        chPanelLand = landNow;
        int h = Math.min(Ui.dp(this, 420), (int) (getResources().getDisplayMetrics().heightPixels
                * (landNow ? 0.72f : 0.46f)));
        card.addView(sv, new LinearLayout.LayoutParams(-1, h));

        TextView tip = Ui.label(this, "点台标原地换台 · 全屏也点「换台」呼出 · 长按画面看节目单", 10, Ui.DIM, false);
        tip.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2);
        tp.topMargin = Ui.dp(this, 8);
        card.addView(tip, tp);

        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-1, -2,
                android.view.Gravity.CENTER);
        // 横屏改成「两边百分比留白 + 上限宽度」，否则 800dp 宽的卡片上三列台标会拉成大方块
        cp.leftMargin = Ui.dp(this, landNow ? 60 : 26);
        cp.rightMargin = Ui.dp(this, landNow ? 60 : 26);
        chPanel.addView(card, cp);
        chPanel.setVisibility(View.GONE);

        FrameLayout pr = findViewById(R.id.player_root);
        if (pr != null) pr.addView(chPanel, new FrameLayout.LayoutParams(-1, -1));
    }

    private void fillChPanel() {
        if (chPanelGrid == null || chList == null) return;
        chPanelGrid.removeAllViews();
        // 全屏（横屏）铺 6 列，跟电视软件的频道墙一个密度；竖屏保持 3 列
        final int cols = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? 6 : 3;
        LinearLayout row = null;
        for (int i = 0; i < chList.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                rp.topMargin = Ui.dp(this, 6);
                chPanelGrid.addView(row, rp);
            }
            final int idx = i;
            final Live.Ch ch = chList.get(i);
            final boolean on = i == chIdx;

            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 5));
            cell.setBackground(Ui.round(this, on ? 0x3341E4E0 : Ui.CARD2, 10));

            FrameLayout lb = Logos.box(this, ch, 42, 8, tintOf(ch.name), 13,
                    on ? 0xFF41E4E0 : 0xFFEFEFF4, true);
            if (on) lb.setBackground(Ui.stroke(this, 0x3341E4E0, 0xFF41E4E0, 8, 1));
            cell.addView(lb, new LinearLayout.LayoutParams(-1, Ui.dp(this, 42)));

            TextView nm = Ui.label(this, ch.name, 9,
                    on ? 0xFF41E4E0 : 0xFFBFBFC6, on);
            nm.setGravity(android.view.Gravity.CENTER);
            nm.setSingleLine(true);
            nm.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2);
            np.topMargin = Ui.dp(this, 3);
            cell.addView(nm, np);

            // 点台标：原地换台，换完把台标墙收掉，别让人再点一次 × 才看见画面
            cell.setOnClickListener(v -> {
                switchTo(idx);
                hideChPanel();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i % cols != 0) lp.leftMargin = Ui.dp(this, 6);
            row.addView(cell, lp);
        }
        int rest = (cols - chList.size() % cols) % cols;
        for (int i = 0; i < rest; i++) {
            View blank = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
            lp.leftMargin = Ui.dp(this, 6);
            row.addView(blank, lp);
        }
        // 遥控器：台标墙的格子要能走方向键，打开时焦点直接落在当前台上
        if (Tv.on(this)) {
            Focus.watch(chPanelGrid);
            final int focusIdx = chIdx;
            chPanelGrid.post(() -> {
                View r = chPanelGrid.getChildAt(focusIdx / cols);
                if (r instanceof android.view.ViewGroup) {
                    android.view.ViewGroup rg = (android.view.ViewGroup) r;
                    int idxInRow = focusIdx % cols;
                    if (idxInRow < rg.getChildCount()) rg.getChildAt(idxInRow).requestFocus();
                }
            });
        }
        // 当前台那颗滚到能看见的位置：切到第 60 台的台标墙不该还停在第一行
        final int sel = chIdx;
        if (sel > 0) {
            final ScrollView sv = (ScrollView) chPanelGrid.getParent();
            sv.post(() -> {
                View cell = chPanelGrid.getChildAt(sel / cols);
                if (cell != null) sv.smoothScrollTo(0, Math.max(0, cell.getTop() - Ui.dp(this, 12)));
            });
        }
    }

    /** 左下角 OSD：台名 + 序号，闪 2.6 秒自己淡出，不挡画面。 */
    private void flashOsd(String txt) {
        if (videoFrame == null) return;
        if (osd == null) {
            osd = Ui.label(this, "", 11, 0xF2FFFFFF, false);
            osd.setPadding(Ui.dp(this, 8), Ui.dp(this, 5), Ui.dp(this, 8), Ui.dp(this, 5));
            osd.setBackground(Ui.round(this, 0x99000000, 7));
            osd.setVisibility(View.GONE);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                    android.view.Gravity.START | android.view.Gravity.BOTTOM);
            lp.leftMargin = Ui.dp(this, 10);
            lp.bottomMargin = Ui.dp(this, 10);
            ((FrameLayout) videoFrame).addView(osd, lp);
        }
        osd.setText(txt);
        osd.setVisibility(View.VISIBLE);
        osd.setAlpha(1f);
        osd.animate().cancel();
        osd.animate().alpha(0f).setStartDelay(2600).setDuration(420).start();
    }

    private String abbr(String name) {
        if (name == null || name.isEmpty()) return "TV";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)CCTV[- ]?(\\d+\\+?)").matcher(name);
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

    /** 播放页 -> 明文 m3u8，再交给 ExoPlayer。 */
    private void resolutionAndPlay() {
        if (resolving) return;
        if (liveIn) {
            // 直播源就是直链，跳过站点解析，省掉一次网络往返
            if (player != null) {
                player.release();
                player = null;
            }
            tvTip.setText("正在连接直播…");
            startPlay(playUrl);
            return;
        }
        resolving = true;
        tvTip.setText("解析线路…");
        if (player != null) {
            player.release();
            player = null;
        }
        final String target = playUrl;
        new Thread(() -> {
            String r = null;
            String err = null;
            try {
                r = Site.resolve(target);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fr = r;
            final String fe = err;
            ui.post(() -> {
                resolving = false;
                if (fe != null) {
                    tvTip.setText(friendly(fe));
                    if (errRetried < 1) {
                        errRetried++;
                        tvTip.setText(friendly(fe) + "\n再自动试一次…");
                        ui.postDelayed(this::resolutionAndPlay, 1200);
                    } else {
                        autoSwitchLine("这条线路解析不出来");
                    }
                    return;
                }
                if (fr == null || fr.isEmpty()) {
                    autoSwitchLine("这条线路没给直连地址");
                    return;
                }
                realUrl = fr;
                startPlay(fr);
            });
        }).start();
    }

    /** 选集条左边那颗胶囊，实时显示正在播的线路名。 */
    private void refreshLineChip() {
        if (btnLine == null) return;
        String n = lineName == null || lineName.isEmpty() ? "线路" : lineName;
        if (altNames.length > 1) {
            btnLine.setText("线路·" + n);
            btnLine.setAlpha(1f);
        } else {
            btnLine.setText(n);
            btnLine.setAlpha(0.55f);
        }
    }

    /** 线路故障自动切换：报错/取不到地址时，按线路顺序自动试下一条，成功就原地续播。 */
    private void autoSwitchLine(String why) {
        if (liveIn) {
            autoSwitchLive(why);
            return;
        }
        if (altNames.length <= 1) {
            tvTip.setText(why + "\n换条线路或点右上角外部播放");
            return;
        }
        triedLines.add(lineName);
        String next = null;
        for (String n : altNames) {
            if (!n.equals(lineName) && !triedLines.contains(n)) { next = n; break; }
        }
        if (next == null) {
            tvTip.setText("这 " + altNames.length + " 条线路都试过了，都播不了\n点右上角外部播放试试");
            return;
        }
        tvTip.setText(why + "，自动换到 " + next + " …");
        Toast.makeText(this, "线路故障，自动切到 " + next, Toast.LENGTH_SHORT).show();
        switchToLine(next, true);
    }

    /** 直播断源：同名频道在别的 m3u 里还有地址就自动换上去，用户不用回列表重选。 */
    private void autoSwitchLive(String why) {
        triedLive.add(playUrl);
        String next = null;
        for (String u : liveAlt) {
            if (u != null && !u.isEmpty() && !triedLive.contains(u)) {
                next = u;
                break;
            }
        }
        if (next == null) {
            // B 站：备用地址没有，但直播间还在，按 roomId 重取一次新地址（老的过期了）
            if (biliRoom > 0 && !biliRetried) {
                biliRetried = true;
                tvTip.setText(why + "，重新取一次 B 站直播地址…");
                new Thread(() -> {
                    String fresh = null;
                    try {
                        fresh = Bili.playUrl(biliRoom);
                    } catch (Throwable ignore) {
                    }
                    final String f = fresh;
                    ui.post(() -> {
                        if (f == null || f.isEmpty() || triedLive.contains(f)) {
                            tvTip.setText(why + "\n这个直播间暂时取不到地址\n点右上角外部播放试试");
                            return;
                        }
                        triedLive.add(f);
                        playUrl = f;
                        if (player != null) {
                            player.release();
                            player = null;
                        }
                        startPlay(f);
                    });
                }).start();
                return;
            }
            // 所有备用地址都试过了：记一笔，台列表里会给这个台盖「播不了」，24 小时后自动过期重试
            Live.markBad(this, titleIn);
            tvTip.setText(why + "\n这个频道的备用源都试过了，列表里已给它标上「播不了」\n点右上角外部播放试试");
            return;
        }
        tvTip.setText(why + "，自动换备用源…");
        Toast.makeText(this, "这条源播不了，自动换备用源", Toast.LENGTH_SHORT).show();
        playUrl = next;
        if (player != null) {
            player.release();
            player = null;
        }
        startPlay(next);
    }

    /** 长按胶囊：并行测这部剧每条线路（都用当前这一集），按"能不能用 + 多久"排序再列出来。 */
    private void pickLineWithProbe() {
        if (probeBusy) {
            Toast.makeText(this, "正在测速，稍等一下…", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean fresh = probeOrder != null && probeOK != null
                && System.currentTimeMillis() - probeAt < 120000;
        if (detailCache != null && !detailCache.lines.isEmpty() && fresh) {
            showLineSheet();
            return;
        }
        probeBusy = true;
        Toast.makeText(this, "正在测各条线路的速度…", Toast.LENGTH_SHORT).show();
        if (detailCache != null && !detailCache.lines.isEmpty()) {
            probeAll();
            return;
        }
        tvTip.setText("正在取线路…");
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
            ui.post(() -> {
                if (fd == null || fd.lines.isEmpty()) {
                    probeBusy = false;
                    tvTip.setText("取线路失败：" + (fe == null ? "站点没响应" : fe));
                    return;
                }
                detailCache = fd;
                probeAll();
            });
        }).start();
    }

    private void probeAll() {
        final Site.Detail d = detailCache;
        final int n = d.lines.size();
        final boolean[] ok = new boolean[n];
        final long[] ms = new long[n];
        final int epIdx = index;
        new Thread(() -> {
            java.util.concurrent.ExecutorService ex =
                    java.util.concurrent.Executors.newFixedThreadPool(4);
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(n);
            for (int i = 0; i < n; i++) {
                final int k = i;
                ex.execute(() -> {
                    long t0 = System.currentTimeMillis();
                    try {
                        Site.Line l = d.lines.get(k);
                        if (!l.eps.isEmpty()) {
                            int e = Math.max(0, Math.min(epIdx, l.eps.size() - 1));
                            String u = Site.resolve(l.eps.get(e).url);
                            ok[k] = u != null && !u.isEmpty();
                        }
                    } catch (Throwable t) {
                        ok[k] = false;
                    }
                    ms[k] = System.currentTimeMillis() - t0;
                    latch.countDown();
                });
            }
            try {
                latch.await(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception ignore) {
            }
            ex.shutdownNow();
            java.util.List<Integer> order = new java.util.ArrayList<Integer>();
            for (int i = 0; i < n; i++) order.add(i);
            java.util.Collections.sort(order, (x, y) -> {
                if (ok[x] != ok[y]) return ok[x] ? -1 : 1;
                return Long.compare(ms[x], ms[y]);
            });
            probeOK = ok;
            probeMs = ms;
            probeOrder = order;
            probeAt = System.currentTimeMillis();
            ui.post(() -> {
                probeBusy = false;
                showLineSheet();
            });
        }).start();
    }

    /** 线路列表：测过速就按速度排，用当前片源原名，不改名。 */
    private void showLineSheet() {
        Site.Detail d = detailCache;
        if (d == null || d.lines.isEmpty()) {
            pickLine();
            return;
        }
        java.util.List<Integer> order = probeOrder;
        if (order == null || order.size() != d.lines.size()) {
            order = new java.util.ArrayList<Integer>();
            for (int i = 0; i < d.lines.size(); i++) order.add(i);
            probeOK = null;
            probeMs = null;
        }
        final String[] names = new String[order.size()];
        String[] items = new String[order.size()];
        int cur = 0;
        for (int i = 0; i < order.size(); i++) {
            int k = order.get(i);
            Site.Line l = d.lines.get(k);
            names[i] = l.name;
            StringBuilder tag = new StringBuilder();
            if (probeOK != null && k < probeOK.length) {
                tag.append(probeOK[k] ? " · " + probeMs[k] + "ms" : " · 不可用");
            }
            if (l.name.equals(lineName)) tag.append(" · 正在播");
            items[i] = l.name + tag;
            if (l.name.equals(lineName)) cur = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("换线路（已测速）")
                .setSingleChoiceItems(items, cur, (dg, w) -> {
                    dg.dismiss();
                    if (names[w].equals(lineName)) return;
                    switchToLine(names[w]);
                })
                .show();
    }

    /** 换线路：片源名照上游原名列出（秒播/4K/大陆专用/SLL线路…），换过去仍停在当前这一集。 */
    private void pickLine() {
        int cur = 0;
        for (int i = 0; i < altNames.length; i++) {
            if (altNames[i].equals(lineName)) { cur = i; break; }
        }
        String[] items = new String[altNames.length];
        for (int i = 0; i < altNames.length; i++) {
            items[i] = altNames[i] + (altNames[i].equals(lineName) ? "（正在播）" : "");
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("换线路")
                .setSingleChoiceItems(items, cur, (d, w) -> {
                    d.dismiss();
                    if (altNames[w].equals(lineName)) return;
                    switchToLine(altNames[w]);
                })
                .show();
    }

    /** 原地换线路：先试解析新线路，能用才切；不能用就留在原线路继续播。 */
    private void switchToLine(final String name) {
        switchToLine(name, false);
    }

    private void switchToLine(final String name, final boolean auto) {
        if (switchingLine) return;
        if (!auto) triedLines.clear();
        long raw = player != null ? player.getCurrentPosition() : startPos;
        if (raw < 0) raw = 0;
        final long pos = raw;
        if (detailCache == null || detailCache.lines.isEmpty()) {
            switchingLine = true;
            tvTip.setText("正在找线路…");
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
                ui.post(() -> {
                    switchingLine = false;
                    if (fd == null) {
                        tvTip.setText("换线路失败：" + (fe == null ? "站点没响应" : fe));
                        return;
                    }
                    detailCache = fd;
                    probeAndSwitch(name, pos, auto);
                });
            }).start();
            return;
        }
        probeAndSwitch(name, pos, auto);
    }

    /** 先解析候选线路的直连地址，成功才真正切过去（失败不影响正在播的画面）。 */
    private void probeAndSwitch(final String name, final long pos, final boolean auto) {
        Site.Line target = null;
        for (Site.Line l : detailCache.lines) {
            if (l.name.equals(name)) {
                target = l;
                break;
            }
        }
        if (target == null || target.eps.isEmpty()) {
            triedLines.add(name);
            autoSwitchLine(name + " 这条线路没有剧集");
            return;
        }
        final Site.Line line = target;
        final int idx = Math.max(0, Math.min(index, line.eps.size() - 1));
        switchingLine = true;
        tvTip.setText((auto ? "自动切到 " : "正在试 ") + name + " …");
        new Thread(() -> {
            String r = null;
            String err = null;
            try {
                r = Site.resolve(line.eps.get(idx).url);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fr = r;
            final String fe = err;
            ui.post(() -> {
                switchingLine = false;
                if (fr == null || fr.isEmpty()) {
                    Log.w("qingbo", "switch failed " + name + " / " + fe);
                    // 手动点的线路坏了也照样往下自动找，别把用户卡在坏线路上
                    triedLines.add(name);
                    autoSwitchLine(name + " 这条线路取不到地址");
                    return;
                }
                commitLine(name, line, idx, pos);
                Toast.makeText(this, auto ? "已自动切到 " + name : "已换到 " + name, Toast.LENGTH_SHORT).show();
                if (player != null) {
                    player.release();
                    player = null;
                }
                startPlay(fr);
            });
        }).start();
    }

    private void commitLine(String name, Site.Line line, int idx, long pos) {
        probeOrder = null;
        probeOK = null;
        probeMs = null;
        probeAt = 0;
        eps = new String[line.eps.size()];
        labels = new String[line.eps.size()];
        for (int i = 0; i < line.eps.size(); i++) {
            eps[i] = line.eps.get(i).url;
            labels[i] = line.eps.get(i).label;
        }
        lineName = name;
        index = idx;
        playUrl = eps[index];
        startPos = pos;
        errRetried = 0;
        updateTitle();
        buildEpsBar();
        refreshLineChip();
    }

    private void startPlay(String url) {
        Log.i("qingbo", "startPlay url=" + url + " line=" + lineName + " live=" + liveIn);
        trustAll();
        // 提速第一刀：超时别开得太松。点播给宽一点扛突发，直播必须快失败快换源。
        int connMs = liveIn ? 8000 : 12000;
        int readMs = liveIn ? 15000 : 20000;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Net.UA)
                .setConnectTimeoutMs(connMs)
                .setReadTimeoutMs(readMs)
                .setAllowCrossProtocolRedirects(true);
        if ((ref != null && !ref.isEmpty()) || (origin != null && !origin.isEmpty())) {
            java.util.Map<String, String> h = new java.util.HashMap<String, String>();
            if (ref != null && !ref.isEmpty()) h.put("Referer", ref);
            if (origin != null && !origin.isEmpty()) h.put("Origin", origin);
            http.setDefaultRequestProperties(h);
        }
        if (uaExtra != null && !uaExtra.isEmpty()) {
            http.setUserAgent(uaExtra);
        }
        // 站点的 HLS 走网关自签证书，系统信任链不认，
        // 所以这里必须显式走 HlsMediaSource，且媒体请求放行该证书，否则 m3u8 会被当普通文件读。
        // 外面再套一层 SimpleCache（边下边存，1.2G LRU），和原版 exo-video-cache 一个路子。
        // 直播例外：边看边写盘只会白占空间，直接裸请求，少一层 IO 也就快一点。
        com.google.android.exoplayer2.upstream.DataSource.Factory ds =
                liveIn ? http : PlayCache.factory(this, http);
        MediaSource ms;
        if (url.contains(".m3u8")) {
            ms = new HlsMediaSource.Factory(ds).createMediaSource(MediaItem.fromUri(url));
        } else {
            ms = new ProgressiveMediaSource.Factory(ds).createMediaSource(MediaItem.fromUri(url));
        }
        lastDs = ds;
        hlsRetry = url.contains(".m3u8");

        // 提速第二刀：缓冲窗口收紧。默认要攒 2.5 秒才起播，这里直播 0.8 秒、点播 2 秒就出画面。
        com.google.android.exoplayer2.DefaultLoadControl lc =
                new com.google.android.exoplayer2.DefaultLoadControl.Builder()
                        .setBufferDurationsMs(liveIn ? 6000 : 12000,
                                liveIn ? 30000 : 45000,
                                liveIn ? 800 : 2000,
                                liveIn ? 2000 : 4000)
                        .setTargetBufferBytes(liveIn ? 8 * 1024 * 1024 : 24 * 1024 * 1024)
                        .build();
        player = new ExoPlayer.Builder(this).setLoadControl(lc)
                .setRenderersFactory(new Mp2Factory(this)).build();
        // 音频属性必须显式声明并接管音频焦点：否则别家 App 在后台播的时候我们照样出声，
        // 用户在首页/后台听到声音却找不到是哪个视频。带上焦点后，别的 App 一播我们就自动让路。
        player.setAudioAttributes(new com.google.android.exoplayer2.audio.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(), true);
        player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
        player.setVideoSurfaceView(surface);
        player.setPlaybackSpeed(speeds[speedIdx]);

        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_BUFFERING) tvTip.setText("缓冲中…");
                else if (state == Player.STATE_READY) tvTip.setText("");
                else if (state == Player.STATE_ENDED) {
                    tvTip.setText("这一集播完了");
                    if (index + 1 < eps.length) {
                        index++;
                        triedLines.clear();
                        playUrl = eps[index];
                        startPos = 0;
                        updateTitle();
                        buildEpsBar();
                        resolutionAndPlay();
                    }
                }
            }

            @Override public void onRenderedFirstFrame() { tvTip.setText(""); }

            @Override public void onCues(CueGroup cueGroup) {
                renderCues(cueGroup.cues);
            }

            @Override public void onTracksChanged(Tracks tracks) {
                boolean has = false;
                for (Tracks.Group g : tracks.getGroups()) {
                    if (g.getType() != C.TRACK_TYPE_TEXT) continue;
                    for (int i = 0; i < g.length; i++) {
                        com.google.android.exoplayer2.Format f = g.getTrackFormat(i);
                        String mime = f.sampleMimeType == null ? "" : f.sampleMimeType;
                        Log.i("qingbo", "SUB# " + i + " lang=" + f.language + " label=" + f.label
                                + " mime=" + mime + " selected=" + g.isTrackSelected(i));
                        // HLS 自带的 cea-608 是个空伪轨，不能拿它当"有字幕"
                        if (mime.startsWith("application/cea") || mime.startsWith("text/cea")) continue;
                        has = true;
                    }
                }
                Log.i("qingbo", "SUB available=" + has);
                subAvail = has;
                if (btnSub != null) btnSub.setVisibility(has ? View.VISIBLE : View.GONE);
            }

            @Override public void onIsPlayingChanged(boolean playing) {
                playBtn.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
                // 之前被标过「播不了」的台这会儿播出来了，把标记撤掉
                if (playing && liveIn && !titleIn.isEmpty() && Live.isBad(PlayerActivity.this, titleIn)) {
                    Live.clearBad(PlayerActivity.this, titleIn);
                }
            }

            @Override public void onVideoSizeChanged(VideoSize vs) {
                if (vs.width <= 0 || vs.height <= 0) return;
                aspect = (float) vs.height / vs.width;
                applyVideoSize();
            }

            @Override public void onPlayerError(PlaybackException e) {
                Throwable c = e.getCause();
                String why = c == null ? e.getErrorCodeName() : c.getClass().getSimpleName();
                Log.w("qingbo", "play err " + e.getErrorCodeName() + " / " + why + " / " + url
                        + (c == null ? "" : " / " + c.getMessage()));
                playBtn.setImageResource(R.drawable.ic_play);
                // 短链直播源：先按普通文件播必然报解析错，这里改成 HLS 再试一次，别急着标「播不了」
                if (liveIn && !hlsRetry && lastDs != null && url != null && !url.contains(".m3u8")) {
                    hlsRetry = true;
                    Log.i("qingbo", "retry as hls " + url);
                    player.setMediaSource(new HlsMediaSource.Factory(lastDs)
                            .createMediaSource(MediaItem.fromUri(url)));
                    player.prepare();
                    player.setPlayWhenReady(true);
                    return;
                }
                autoSwitchLine("播放出错（" + e.getErrorCodeName() + "）");
            }
        });
        player.setMediaSource(ms);
        player.prepare();
        if (startPos > 0) player.seekTo(startPos);
        player.setPlayWhenReady(true);
        playBtn.setImageResource(R.drawable.ic_pause);
        saveHist();
    }

    /**
     * 港澳台的伴音是 MPEG-1 Layer II（audio/mpeg-L2）。手机系统只登记了 MP3 解码器，
     * 而 Google 的 MP3 核解不了 Layer II（实测 configure 后第一帧就抛 IllegalStateException），
     * 所以「有画面没声音」。这里自带一个纯 Java 的 Layer II 解码器（jlayer，随包打进 libs/jlayer.jar），
     * 把 ExoPlayer 抽出来的 MP2 帧解成 PCM，直接写进自己的 AudioTrack，绕开系统解码器。
     */
    private static final class Mp2Renderer extends com.google.android.exoplayer2.BaseRenderer {
        private static final int QUEUE_MAX = 60;
        private final java.util.concurrent.LinkedBlockingQueue<byte[]> queue =
                new java.util.concurrent.LinkedBlockingQueue<byte[]>();
        private final com.google.android.exoplayer2.decoder.DecoderInputBuffer inBuf =
                new com.google.android.exoplayer2.decoder.DecoderInputBuffer(
                        com.google.android.exoplayer2.decoder.DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
        private volatile boolean running = false;
        private Thread worker;
        private android.media.AudioTrack track;
        private int sampleRate = 48000;
        private int channels = 2;
        private boolean inputEnded = false;

        private final android.content.Context appCtx;

        Mp2Renderer(android.content.Context c) {
            super(C.TRACK_TYPE_AUDIO);
            this.appCtx = c == null ? null : c.getApplicationContext();
        }

        private static boolean isMp2(com.google.android.exoplayer2.Format f) {
            return f.sampleMimeType != null && f.sampleMimeType.equals(MimeTypes.AUDIO_MPEG_L2);
        }

        @Override public String getName() { return "Mp2Renderer"; }

        @Override public int supportsFormat(com.google.android.exoplayer2.Format f) {
            return isMp2(f) ? C.FORMAT_HANDLED : C.FORMAT_UNSUPPORTED_TYPE;
        }

        @Override protected void onStreamChanged(com.google.android.exoplayer2.Format[] formats,
                long startPositionUs, long offsetUs) {
            if (formats != null && formats.length > 0 && formats[0] != null) {
                if (formats[0].sampleRate > 0) sampleRate = formats[0].sampleRate;
                if (formats[0].channelCount > 0) channels = formats[0].channelCount;
            }
        }

        @Override protected void onPositionReset(long positionUs, boolean joining) {
            queue.clear();
            inputEnded = false;
            if (track != null) {
                try { track.pause(); track.flush(); } catch (Throwable ignored) { }
            }
        }

        @Override protected void onEnabled(boolean joining, boolean mayRenderStartOfStream) {
            ensureTrack();
            // 解码线程在 enable 阶段就起来：等 onStarted 再起会因为队列先被填满而永远等不到启动
            startWorker();
            if (track != null) { try { track.play(); } catch (Throwable ignored) { } }
        }

        @Override protected void onStarted() {
            ensureTrack();
            if (track != null) { try { track.play(); } catch (Throwable ignored) { } }
            startWorker();
        }

        @Override protected void onStopped() {
            if (track != null) { try { track.pause(); } catch (Throwable ignored) { } }
            stopWorker();
        }

        @Override protected void onDisabled() {
            stopWorker();
            releaseTrack();
        }

        @Override public void render(long positionUs, long elapsedRealtimeUs)
                throws com.google.android.exoplayer2.ExoPlaybackException {
            if (queue.size() >= QUEUE_MAX) return;
            for (int i = 0; i < QUEUE_MAX * 2 && queue.size() < QUEUE_MAX; i++) {
                inBuf.clear();
                int r = readSource(getFormatHolder(), inBuf, 0);
                if (r == C.RESULT_FORMAT_READ) {
                    com.google.android.exoplayer2.Format f = getFormatHolder().format;
                    if (f != null && f.sampleRate > 0 && f.channelCount > 0
                            && (f.sampleRate != sampleRate || f.channelCount != channels)) {
                        sampleRate = f.sampleRate;
                        channels = f.channelCount;
                        restartTrack();
                    }
                } else if (r == C.RESULT_BUFFER_READ) {
                    // 关键：readSource 交回来的是「写模式」buffer（position=已写字节数），
                    // 必须先 flip 成读模式，否则 remaining() 恒为 0，样本被整包丢掉 = 有画面没声音
                    inBuf.flip();
                    java.nio.ByteBuffer d = inBuf.data;
                    if (d != null && d.remaining() > 0 && track != null) {
                        byte[] arr = new byte[d.remaining()];
                        d.get(arr);
                        queue.offer(arr);
                    }
                    if (inBuf.isEndOfStream()) { inputEnded = true; break; }
                } else {
                    break;
                }
            }
        }

        @Override public boolean isReady() {
            // 永远 ready：音频进度交给系统 AudioTrack 自己按采样率走，
            // 一旦因为我们队列满而返回 false，播放器会等音频就绪，整条流就卡住不再启动
            return true;
        }

        @Override public boolean isEnded() { return inputEnded && queue.isEmpty(); }

        private synchronized void ensureTrack() {
            if (track != null) return;
            int sr = sampleRate > 0 ? sampleRate : 48000;
            int ch = channels >= 2 ? 2 : 1;
            int mask = ch == 2 ? android.media.AudioFormat.CHANNEL_OUT_STEREO
                    : android.media.AudioFormat.CHANNEL_OUT_MONO;
            int min = android.media.AudioTrack.getMinBufferSize(sr, mask,
                    android.media.AudioFormat.ENCODING_PCM_16BIT);
            int bytes = Math.max(min * 2, sr * 2 * ch * 2);
            try {
                track = new android.media.AudioTrack.Builder()
                        .setAudioAttributes(new android.media.AudioAttributes.Builder()
                                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAudioFormat(new android.media.AudioFormat.Builder()
                                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(mask)
                                .build())
                        .setBufferSizeInBytes(bytes)
                        .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                        .build();
            } catch (Throwable t) {
                track = null;
            }
        }

        private synchronized void releaseTrack() {
            if (track == null) return;
            try { track.pause(); track.flush(); } catch (Throwable ignored) { }
            try { track.release(); } catch (Throwable ignored) { }
            track = null;
        }

        private void restartTrack() {
            stopWorker();
            releaseTrack();
            ensureTrack();
            if (track != null) { try { track.play(); } catch (Throwable ignored) { } }
            startWorker();
        }

        private synchronized void startWorker() {
            if (worker != null || track == null) return;
            running = true;
            worker = new Thread(new Runnable() { @Override public void run() { decodeLoop(); } }, "mp2-audio");
            worker.setPriority(Thread.NORM_PRIORITY + 1);
            worker.start();
        }

        private synchronized void stopWorker() {
            running = false;
            Thread t = worker;
            worker = null;
            if (t != null) {
                try { t.interrupt(); } catch (Throwable ignored) { }
                try { t.join(600); } catch (Throwable ignored) { }
            }
        }

        private void decodeLoop() {
            javazoom.jl.decoder.Bitstream bs = null;
            int frames = 0;
            int wrote = 0;
            try {
                if (appCtx != null) {
                    javazoom.jl.decoder.JavaLayerUtils.setHook(
                            new javazoom.jl.decoder.JavaLayerHook() {
                                @Override public java.io.InputStream getResourceAsStream(String n) {
                                    try {
                                        return appCtx.getAssets().open("jl/" + n);
                                    } catch (Throwable t) {
                                        return null;
                                    }
                                }
                            });
                }
                bs = new javazoom.jl.decoder.Bitstream(new QueueIn());
                javazoom.jl.decoder.Decoder dec = new javazoom.jl.decoder.Decoder();
                javazoom.jl.decoder.SampleBuffer sb =
                        new javazoom.jl.decoder.SampleBuffer(sampleRate, channels >= 2 ? 2 : 1);
                dec.setOutputBuffer(sb);
                while (running) {
                    javazoom.jl.decoder.Header h = bs.readFrame();
                    if (h == null) break;
                    dec.decodeFrame(h, bs);
                    int n = sb.getBufferLength();
                    short[] buf = sb.getBuffer();
                    if (n > 0 && track != null) {
                        int w = track.write(buf, 0, Math.min(n, buf.length));
                        if (w < 0) break;
                        wrote += w;
                    }
                    frames++;
                    sb.clear_buffer();
                    bs.closeFrame();
                }
            } catch (Throwable ignored) {
            } finally {
                if (bs != null) { try { bs.close(); } catch (Throwable ignored) { } }
            }
        }

        /** 把队列里的 MP2 帧拼成一条连续字节流喂给 jlayer。 */
        private final class QueueIn extends java.io.InputStream {
            private byte[] cur;
            private int pos;

            @Override public int read() {
                if (!fill()) return -1;
                return cur[pos++] & 0xff;
            }

            @Override public int read(byte[] b, int off, int len) {
                if (len == 0) return 0;
                if (!fill()) return -1;
                int n = Math.min(len, cur.length - pos);
                System.arraycopy(cur, pos, b, off, n);
                pos += n;
                return n;
            }

            private boolean fill() {
                while (cur == null || pos >= cur.length) {
                    try {
                        byte[] nxt = queue.poll(120, java.util.concurrent.TimeUnit.MILLISECONDS);
                        if (nxt != null) { cur = nxt; pos = 0; return true; }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                    if (!running) return false;
                }
                return true;
            }
        }
    }

    private static final class Mp2Factory extends com.google.android.exoplayer2.DefaultRenderersFactory {
        Mp2Factory(android.content.Context c) { super(c); }

        @Override
        protected void buildAudioRenderers(android.content.Context ctx, int mode,
                MediaCodecSelector sel, boolean fallback, AudioSink sink, android.os.Handler h,
                AudioRendererEventListener l, java.util.ArrayList<com.google.android.exoplayer2.Renderer> out) {
            // 自己解 MP2 的渲染器优先；AAC / MP3 这类照旧交给 ExoPlayer 标准解码器。
            out.add(new Mp2Renderer(ctx));
            super.buildAudioRenderers(ctx, mode, sel, fallback, sink, h, l, out);
        }
    }

    /** 视频 CDN 走自签证书，只在本进程放行，不影响系统其它请求。 */
    private static boolean sslReady = false;
    private static void trustAll() {
        if (sslReady) return;
        sslReady = true;
        try {
            javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLS");
            sc.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
                public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) { }
                public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) { }
                public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                    return new java.security.cert.X509Certificate[0];
                }
            }}, new java.security.SecureRandom());
            javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(sc.getSocketFactory());
            javax.net.ssl.HttpsURLConnection.setDefaultHostnameVerifier(
                    new javax.net.ssl.HostnameVerifier() {
                        public boolean verify(String h, javax.net.ssl.SSLSession s) { return true; }
                    });
        } catch (Throwable e) {
            Log.w("qingbo", "trustAll failed " + e);
        }
    }

    private void saveHist() {        long pos = 0;
        if (player != null) pos = player.getCurrentPosition();
        if (pos <= 0) pos = startPos;
        String lab = index < labels.length ? labels[index] : "";
        Prefs.record(this, id, titleIn, lineName, index, lab, pos);
    }

    private void openExternal() {
        if (realUrl == null || realUrl.isEmpty()) {
            Toast.makeText(this, "还没拿到可用地址", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse(realUrl), "video/*");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(Intent.createChooser(i, "用哪个播放器打开"));
        } catch (Exception e) {
            Toast.makeText(this, "没有能接这个链接的播放器", Toast.LENGTH_SHORT).show();
        }
    }

    private void clearTip() { tvTip.setText(""); }

    @Override
    protected void onPause() {
        super.onPause();
        saveHist();
        if (player != null) player.pause();
    }

    /** 退到后台/被其它页面盖住一律静音停住，绝不留一条「看不见的声音」在后台跑。 */
    @Override
    protected void onStop() {
        super.onStop();
        if (player != null && !isChangingConfigurations()) {
            player.pause();
            player.setPlayWhenReady(false);
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(ticker);
        saveHist();
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }

    /** 把底层网络异常翻译成人话，别把 failed to connect 丢给用户。 */
    private static String friendly(String raw) {
        String m = raw == null ? "" : raw.toLowerCase();
        if (m.contains("failed to connect") || m.contains("timeout") || m.contains("timed out")
                || m.contains("unknownhost") || m.contains("econnrefused") || m.contains("network is unreachable")
                || m.contains("站点限流")) {
            return "连不上站点，多半是当前网络被站点限速/掐断\n点「重试」，或换手机流量再看";
        }
        if (m.contains("ssl") || m.contains("certificate")) {
            return "证书握手失败，稍后重试或点右上角外部播放";
        }
        return "线路解析失败：" + raw;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String trim(float v) {
        return v == (int) v ? String.valueOf((int) v) : String.valueOf(v);
    }

    private static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        return String.format("%02d:%02d", s / 60, s % 60);
    }
}
