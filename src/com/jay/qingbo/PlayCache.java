package com.jay.qingbo;

import android.content.Context;

import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;
import com.google.android.exoplayer2.upstream.cache.LeastRecentlyUsedCacheEvictor;
import com.google.android.exoplayer2.upstream.cache.SimpleCache;

import java.io.File;

/**
 * 播放缓存：原版就是 ExoPlayer + SimpleCache 边下边存（它的 cache/exo-video-cache 就是这么来的），
 * 这里照同一套做：上限 1.2G、满了按最久未用淘汰，二次打开同一集基本秒开，也省流量。
 * 注意：exoplayer-database 模块没打进来，所以用不带 DatabaseProvider 的两参构造（文件索引进 .exo），
 * 和原版落盘的 *.v3.exo 正是同一套结构。
 */
public final class PlayCache {

    private static final long MAX_BYTES = 1200L * 1024 * 1024;
    private static SimpleCache cache;

    private PlayCache() {
    }

    private static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "play");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static synchronized SimpleCache get(Context c) {
        if (cache == null) {
            cache = new SimpleCache(dir(c), new LeastRecentlyUsedCacheEvictor(MAX_BYTES));
        }
        return cache;
    }

    public static CacheDataSource.Factory factory(Context c, DataSource.Factory upstream) {
        return new CacheDataSource.Factory()
                .setCache(get(c))
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }

    public static long bytes(Context c) {
        try {
            return get(c).getCacheSpace();
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void clear(Context c) {
        try {
            if (cache != null) {
                cache.release();
                cache = null;
            }
        } catch (Throwable ignore) {
        }
        del(dir(c));
    }

    private static void del(File f) {
        if (f == null) return;
        if (f.isDirectory()) {
            File[] fs = f.listFiles();
            if (fs != null) for (File x : fs) del(x);
        }
        f.delete();
    }
}
