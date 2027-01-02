package com.jay.qingbo;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.LruCache;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 首帧封面：进详情页时用一个静音播放器解出第一帧，存到 files/cover_frames/&lt;id&gt;.jpg。
 * 站点自己的海报图床对我们 403（第三方客户端拿不到白名单），所以用真实画面当封面，
 * 列表页、详情页优先用这张图，没有才退回手绘渐变。只抽一次，失败记 DEAD 不再重试。
 */
public final class FrameCover {

    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(24) {
        @Override protected int sizeOf(String k, Bitmap b) { return 1; }
    };
    private static final Set<String> DEAD = Collections.synchronizedSet(new HashSet<String>());
    private static boolean busy = false;

    private FrameCover() {
    }

    public static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "cover_frames");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File file(Context c, String id) {
        return new File(dir(c), id + ".jpg");
    }

    /** 已经抽过的首帧图，没有就返回 null。 */
    public static Bitmap cached(Context c, String id) {
        if (id == null || id.isEmpty()) return null;
        Bitmap m = MEM.get(id);
        if (m != null) return m;
        try {
            File f = file(c, id);
            if (!f.exists() || f.length() < 1024) return null;
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b != null) MEM.put(id, b);
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 有缓存直接回调；没有就在后台播一帧存下来，好了再回调（onReady 可能为 null）。 */
    public static void ensure(final Activity act, final String id, final String playUrl, final Runnable onReady) {
        if (act == null || id == null || id.isEmpty() || playUrl == null || playUrl.isEmpty()) return;
        if (cached(act, id) != null) {
            if (onReady != null) onReady.run();
            return;
        }
        if (busy || DEAD.contains(id)) return;
        busy = true;
        final Context app = act.getApplicationContext();
        new Thread(() -> {
            String url = null;
            try {
                boolean direct = playUrl.contains(".m3u8") || playUrl.contains(".mp4");
                url = direct ? playUrl : Site.resolve(playUrl);
            } catch (Throwable t) {
            }
            final String fu = url;
            UI.post(() -> {
                if (fu == null || fu.isEmpty()) {
                    DEAD.add(id);
                    busy = false;
                    return;
                }
                try {
                    new Job(act, app, id, fu, onReady).start();
                } catch (Throwable t) {
                    DEAD.add(id);
                    busy = false;
                }
            });
        }).start();
    }

    private static final android.os.Handler UI = new android.os.Handler(android.os.Looper.getMainLooper());

    private static final class Job implements Player.Listener {

        final Activity act;
        final Context app;
        final String id;
        final Runnable onReady;
        final FrameLayout host;
        final TextureView tv;
        final ExoPlayer p;
        boolean done = false;
        android.os.Handler h = UI;

        Job(Activity act, Context app, String id, String url, Runnable onReady) {
            this.act = act;
            this.app = app;
            this.id = id;
            this.onReady = onReady;
            host = new FrameLayout(act);
            host.setAlpha(0.05f);
            tv = new TextureView(act);
            host.addView(tv, new FrameLayout.LayoutParams(Ui.dp(act, 320), Ui.dp(act, 180)));

            DefaultTrackSelector ts = new DefaultTrackSelector(act);
            ts.setParameters(ts.buildUponParameters().setMaxVideoSize(640, 360).build());
            p = new ExoPlayer.Builder(act).setTrackSelector(ts).build();

            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                    .setUserAgent(Net.UA)
                    .setConnectTimeoutMs(15000)
                    .setReadTimeoutMs(20000)
                    .setAllowCrossProtocolRedirects(true);
            DataSource.Factory f = PlayCache.factory(app, http);
            MediaSource ms = url.contains(".m3u8")
                    ? new HlsMediaSource.Factory(f).createMediaSource(MediaItem.fromUri(url))
                    : new ProgressiveMediaSource.Factory(f).createMediaSource(MediaItem.fromUri(url));
            msRef = ms;
        }

        MediaSource msRef;

        void start() {
            // 页面已经关了就别再开一个静音播放器在后台偷偷拉流
            if (act.isFinishing() || act.isDestroyed()) {
                release();
                return;
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(act, 320), Ui.dp(act, 180));
            act.addContentView(host, lp);
            p.setVideoTextureView(tv);
            p.setVolume(0f);
            p.addListener(this);
            p.setMediaSource(msRef);
            p.prepare();
            p.setPlayWhenReady(true);
            h.postDelayed(failR, 15000);
            h.postDelayed(guardR, 400);
        }

        /** 抽帧是临时任务：一离开页面立刻收摊，不留后台在跑的播放实例。 */
        final Runnable guardR = new Runnable() {
            @Override public void run() {
                if (done) return;
                if (act.isFinishing() || act.isDestroyed()) {
                    fail();
                    return;
                }
                h.postDelayed(this, 400);
            }
        };

        private final Runnable failR = () -> fail();

        @Override public void onRenderedFirstFrame() {
            capture();
        }

        @Override public void onPlayerError(PlaybackException e) {
            fail();
        }

        void capture() {
            if (done) return;
            done = true;
            Bitmap b = null;
            try {
                b = tv.getBitmap(480, 270);
            } catch (Throwable t) {
            }
            if (b != null) save(app, id, b);
            release();
            if (b != null && onReady != null) {
                try {
                    onReady.run();
                } catch (Throwable ignore) {
                }
            }
        }

        void fail() {
            if (done) return;
            done = true;
            DEAD.add(id);
            release();
        }

        void release() {
            try { h.removeCallbacks(guardR); } catch (Throwable ignore) { }
            try { h.removeCallbacks(failR); } catch (Throwable ignore) { }
            try {
                p.removeListener(this);
                p.release();
            } catch (Throwable ignore) {
            }
            try {
                ViewGroup vg = (ViewGroup) host.getParent();
                if (vg != null) vg.removeView(host);
            } catch (Throwable ignore) {
            }
            busy = false;
        }

        static void save(Context c, String id, Bitmap b) {
            try {
                File f = file(c, id);
                FileOutputStream fo = new FileOutputStream(f);
                b.compress(Bitmap.CompressFormat.JPEG, 86, fo);
                fo.close();
                MEM.put(id, b);
            } catch (Throwable t) {
            }
        }
    }
}
