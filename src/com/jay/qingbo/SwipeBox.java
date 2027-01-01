package com.jay.qingbo;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;

/**
 * 内容区容器：横向快滑左右切顶部分类，纵向手势照旧交给里面的 ScrollView。
 * 手指落在横滑列表（每日推荐这类 HorizontalScrollView）上时不抢，优先让列表自己滚。
 */
public class SwipeBox extends FrameLayout {

    /** dir = 1 下一类，-1 上一类。 */
    public interface Listener {
        void onSwipe(int dir);
    }

    private Listener listener;
    private float downX, downY, lastX;
    private boolean horiz;
    private final int slop;

    public SwipeBox(Context c) {
        super(c);
        slop = Math.round(22 * getResources().getDisplayMetrics().density);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                lastX = downX;
                horiz = false;
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                    // 落在横滑列表上：列表还能往这个方向滚就先让列表滚，滚到头才切分类
                    HorizontalScrollView row = hScrollAt(e.getX(), e.getY());
                    if (row != null) {
                        boolean canGo = dx < 0 ? row.canScrollHorizontally(1) : row.canScrollHorizontally(-1);
                        if (canGo) return false;
                    }
                    horiz = true;
                    lastX = e.getX();
                    return true;
                }
                break;
            }
            default:
                break;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!horiz) return false;
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE) lastX = e.getX();
        if (e.getActionMasked() == MotionEvent.ACTION_UP
                || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            float dx = lastX - downX;
            horiz = false;
            if (Math.abs(dx) > slop * 2.2f && listener != null) {
                listener.onSwipe(dx < 0 ? 1 : -1);
                return true;
            }
            return false;
        }
        return true;
    }

    /** 触点所在链路上的横滑容器（没有就返回 null）。 */
    private HorizontalScrollView hScrollAt(float x, float y) {
        View v = hit(this, x, y);
        while (v != null && v != this) {
            if (v instanceof HorizontalScrollView) return (HorizontalScrollView) v;
            Object p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return null;
    }

    private View hit(ViewGroup g, float x, float y) {
        for (int i = g.getChildCount() - 1; i >= 0; i--) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            float cx = x + g.getScrollX() - c.getLeft();
            float cy = y + g.getScrollY() - c.getTop();
            if (cx < 0 || cy < 0 || cx >= c.getWidth() || cy >= c.getHeight()) continue;
            if (c instanceof ViewGroup) {
                View deeper = hit((ViewGroup) c, cx, cy);
                if (deeper != null) return deeper;
            }
            return c;
        }
        return null;
    }
}
