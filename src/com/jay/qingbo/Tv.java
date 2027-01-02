package com.jay.qingbo;

import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;

/**
 * 电视/盒子判定 + 大屏尺寸倍数。同一个 APK 兼顾手机和电视：
 * 手机用现在这套竖屏界面，电视上换成左侧竖栏 + 放大 1.35 倍的大屏界面。
 */
public final class Tv {

    /** 全局尺寸倍数，手机 1，电视 1.35（Ui.dp / Ui.label 会一起乘）。 */
    public static float SCALE = 1f;

    private static Boolean cached;

    private Tv() {
    }

    /** 是不是电视口径。Prefs.tvMode：0 自动、1 强制电视、2 强制手机。 */
    public static boolean on(Context c) {
        if (cached != null) return cached;
        int manual = Prefs.tvMode(c);
        boolean tv;
        if (manual == 1) {
            tv = true;
        } else if (manual == 2) {
            tv = false;
        } else {
            boolean uiTv;
            UiModeManager um = (UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
            int mode = um == null ? Configuration.UI_MODE_TYPE_NORMAL : um.getCurrentModeType();
            uiTv = mode == Configuration.UI_MODE_TYPE_TELEVISION;
            if (!uiTv) {
                // 一堆安卓盒子/投影报的是 NORMAL，靠「有 leanback、没触摸屏」再认一遍
                try {
                    PackageManager pm = c.getPackageManager();
                    uiTv = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                            && !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
                } catch (Throwable ignore) {
                }
            }
            tv = uiTv;
        }
        SCALE = tv ? 1.35f : 1f;
        cached = tv;
        return tv;
    }

    /** 改过「电视模式」开关后调一次，下次判定重新算。 */
    public static void reset() {
        cached = null;
        SCALE = 1f;
    }
}
