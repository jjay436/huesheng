package com.jay.qingbo;

import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ScrollView;

/**
 * 遥控器焦点：把原本「可点」的块变成「可聚焦」，聚焦时套一圈青绿描边并轻微放大。
 * 手机上没有遥控器，这套东西只影响显示不出来的一点点状态色，所以两边共用一份代码。
 */
public final class Focus {

    private static final int TAG_RING = 0x7f0f0001;   // 只在本进程内用的 tag key，不占资源 id

    private Focus() {
    }

    /** 递归把可点视图变成可聚焦，并挂上焦点框。 */
    public static void decorate(View v) {
        if (v == null) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) decorate(g.getChildAt(i));
        }
        if (v.isClickable() && v.isEnabled() && v.getVisibility() == View.VISIBLE) {
            v.setFocusable(true);
            if (v.getTag(TAG_RING) == null) {
                v.setTag(TAG_RING, Boolean.TRUE);
                v.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                    @Override public void onFocusChange(View view, boolean has) {
                        ring(view, has);
                    }
                });
            }
        }
    }

    /** 焦点框 + 轻微放大。用 foreground 画，不动各页自己的背景。 */
    static void ring(View v, boolean on) {
        if (Build.VERSION.SDK_INT >= 23) {
            if (on) {
                GradientDrawable g = new GradientDrawable();
                g.setColor(0x00000000);
                g.setCornerRadius(Ui.dp(v.getContext(), 12));
                g.setStroke(Ui.dp(v.getContext(), 3), Ui.ACCENT);
                v.setForeground(g);
            } else {
                v.setForeground(null);
            }
        }
        v.animate().cancel();
        v.animate().scaleX(on ? 1.04f : 1f).scaleY(on ? 1.04f : 1f).setDuration(120).start();
        // 焦点跑出屏幕时把手边的滚动容器推到它那儿，遥控器一路上下按才跟得上
        if (on) reveal(v);
    }

    private static void reveal(View v) {
        ViewParent p = v.getParent();
        for (int guard = 0; p != null && guard < 8; guard++) {
            if (p instanceof ScrollView) {
                final ScrollView sv = (ScrollView) p;
                final View child = v;
                sv.post(() -> {
                    int top = 0;
                    View c = child;
                    while (c != null && c != sv) {
                        top += c.getTop();
                        if (!(c.getParent() instanceof View)) break;
                        c = (View) c.getParent();
                        if (c == sv) break;
                    }
                    int h = sv.getHeight();
                    int target = top - h / 3;
                    sv.smoothScrollTo(0, Math.max(0, target));
                });
                return;
            }
            if (p instanceof View) p = ((View) p).getParent();
            else return;
        }
    }

    /** 把焦点放到 host 里第一个可聚焦的子孙上。 */
    public static boolean focusFirst(View host) {
        if (host == null) return false;
        decorate(host);
        View f = findFocusable(host);
        return f != null && f.requestFocus();
    }

    private static View findFocusable(View v) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v.isFocusable() && v.isEnabled() && !(v instanceof ViewGroup)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = findFocusable(g.getChildAt(i));
                if (f != null) return f;
            }
        }
        return null;
    }

    /** 容器动态加子视图时自动补焦点框（列表数据是异步填进来的）。 */
    public static void watch(ViewGroup g) {
        if (g == null) return;
        g.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override public void onChildViewAdded(View parent, View child) {
                decorate(child);
            }

            @Override public void onChildViewRemoved(View parent, View child) {
            }
        });
        decorate(g);
    }
}
