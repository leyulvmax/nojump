package com.lyl.nojump.ui;

import android.content.Context;
import android.widget.ScrollView;

/**
 * 带滚动回调的 ScrollView。
 *
 * 顶部大标题要跟着滚动收缩，需要知道 scrollY。`View.setOnScrollChangeListener`
 * 是 API 23 才有的，自己重写 onScrollChanged 更稳，也不用管版本。
 */
public final class PageScroll extends ScrollView {

    public interface OnScroll {
        void onScroll(int y);
    }

    private OnScroll listener;

    public PageScroll(Context context) {
        super(context);
    }

    public void setOnScroll(OnScroll onScroll) {
        this.listener = onScroll;
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        if (this.listener != null && t != oldt) {
            this.listener.onScroll(t);
        }
    }
}
