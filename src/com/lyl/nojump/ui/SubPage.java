package com.lyl.nojump.ui;

import android.app.Activity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 二级页：整页盖住主界面、从右滑入，自带「返回 / 标题 / 右上角动作」顶栏。
 *
 * 这个包的清单是二进制重打包的，新增 Activity 要改 AXML，所以二级页都是同一棵 View 树里的
 * 一个子层，而不是真的起 Activity —— 视觉上和跳页一致，返回键由宿主 Activity 统一收（closeTop）。
 *
 * 规则页、诊断页、名单页都用它，省得每处再抄一遍顶栏和进出场动画。
 */
public final class SubPage extends LinearLayout {

    private final Activity act;
    private final FrameLayout host;
    private final LinearLayout bar;
    private final LinearLayout body;
    private boolean closing;
    private Runnable onClose;

    private SubPage(Activity activity, FrameLayout frameLayout, int iTop, int iBottom) {
        super(activity);
        this.act = activity;
        this.host = frameLayout;
        setOrientation(VERTICAL);
        setBackgroundColor(UiKit.BG);
        // 吃掉落在页面上的点击，别穿到下面的主界面
        setClickable(true);
        setPadding(0, iTop, 0, iBottom);

        this.bar = UiKit.row(activity);
        this.bar.setMinimumHeight(UiKit.dp(activity, 54.0f));
        this.bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        this.bar.setPadding(UiKit.dp(activity, 14.0f), 0, UiKit.dp(activity, 14.0f), 0);
        addView(this.bar, new LinearLayout.LayoutParams(-1, -2));

        this.body = UiKit.column(activity);
        addView(this.body, new LinearLayout.LayoutParams(-1, 0, 1.0f));
    }

    /**
     * 建页并滑入。subtitle 传 null 就不占位。
     */
    public static SubPage open(Activity activity, FrameLayout frameLayout, int iTop, int iBottom,
                               CharSequence charSequence, CharSequence subtitle) {
        SubPage subPage = new SubPage(activity, frameLayout, iTop, iBottom);

        FrameLayout back = new FrameLayout(activity);
        back.setBackground(UiKit.ripple(UiKit.tonal(activity, 20.0f, 0), UiKit.alpha(UiKit.INK, 0.06f)));
        Glyph glyph = new Glyph(activity, Glyph.CHEVRON, UiKit.INK);
        glyph.setScaleX(-1.0f);
        back.addView(glyph, new FrameLayout.LayoutParams(
                UiKit.dp(activity, 19.0f), UiKit.dp(activity, 19.0f), 17));
        LinearLayout.LayoutParams layoutParamsBack = new LinearLayout.LayoutParams(
                UiKit.dp(activity, 40.0f), UiKit.dp(activity, 40.0f));
        layoutParamsBack.rightMargin = UiKit.dp(activity, 12.0f);
        subPage.bar.addView(back, layoutParamsBack);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                subPage.close();
            }
        });

        TextView textViewTitle = UiKit.text(activity, charSequence, 20.0f, UiKit.INK, true);
        textViewTitle.setSingleLine(true);
        subPage.bar.addView(textViewTitle, new LinearLayout.LayoutParams(0, -2, 1.0f));

        if (subtitle != null && subtitle.length() > 0) {
            TextView textViewSub = UiKit.text(activity, subtitle, 12.5f, UiKit.INK3, false);
            LinearLayout.LayoutParams layoutParamsSub = new LinearLayout.LayoutParams(-1, -2);
            layoutParamsSub.leftMargin = UiKit.dp(activity, 24.0f);
            layoutParamsSub.rightMargin = UiKit.dp(activity, 24.0f);
            subPage.body.addView(textViewSub, layoutParamsSub);
        }

        frameLayout.addView(subPage, new FrameLayout.LayoutParams(-1, -1));
        subPage.setTranslationX(activity.getResources().getDisplayMetrics().widthPixels);
        subPage.animate().translationX(0.0f).setDuration(220L)
                .setInterpolator(new DecelerateInterpolator()).start();
        return subPage;
    }

    /** 顶栏右侧文字动作。从左到右按调用顺序排 */
    public SubPage action(CharSequence charSequence, int iColor, boolean zBold, final Runnable runnable) {
        TextView textView = UiKit.text(this.act, charSequence, 14.5f, iColor, zBold);
        textView.setPadding(UiKit.dp(this.act, 13.0f), UiKit.dp(this.act, 9.0f),
                UiKit.dp(this.act, 4.0f), UiKit.dp(this.act, 9.0f));
        textView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (runnable != null) {
                    runnable.run();
                }
            }
        });
        this.bar.addView(textView);
        return this;
    }

    /** 内容区（顶栏和副标题下面那一块，已经是 weight=1 的容器） */
    public LinearLayout body() {
        return this.body;
    }

    public void onClose(Runnable runnable) {
        this.onClose = runnable;
    }

    public boolean isClosing() {
        return this.closing;
    }

    /** 收起：右滑出去再摘掉。重复调用只会走一次 */
    public void close() {
        if (this.closing) {
            return;
        }
        this.closing = true;
        hideKeyboard();
        animate().cancel();
        animate().translationX(this.act.getResources().getDisplayMetrics().widthPixels).alpha(0.5f)
                .setDuration(190L).setInterpolator(new DecelerateInterpolator(1.7f))
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        detach();
                    }
                }).start();
        // 动画被打断（比如界面被系统收走）时 withEndAction 不一定跑，兜一层
        postDelayed(new Runnable() {
            @Override
            public void run() {
                detach();
            }
        }, 260L);
    }

    private void detach() {
        if (getParent() == this.host) {
            this.host.removeView(this);
        }
        Runnable runnable = this.onClose;
        this.onClose = null;
        if (runnable != null) {
            runnable.run();
        }
    }

    private void hideKeyboard() {
        try {
            InputMethodManager inputMethodManager =
                    (InputMethodManager) this.act.getSystemService(Activity.INPUT_METHOD_SERVICE);
            View view = this.act.getCurrentFocus();
            if (inputMethodManager != null && view != null) {
                inputMethodManager.hideSoftInputFromWindow(view.getWindowToken(), 0);
            }
        } catch (Throwable unused) {
        }
    }

    /**
     * 返回键：关掉最上面那一层。二级页上再叠三层（诊断 → 详情）也按顺序退。
     * 返回 true 表示这次返回被吃掉了。
     */
    public static boolean closeTop(FrameLayout frameLayout) {
        if (frameLayout == null) {
            return false;
        }
        for (int i = frameLayout.getChildCount() - 1; i >= 0; i--) {
            View view = frameLayout.getChildAt(i);
            if (view instanceof SubPage && !((SubPage) view).isClosing()) {
                ((SubPage) view).close();
                return true;
            }
        }
        return false;
    }
}
