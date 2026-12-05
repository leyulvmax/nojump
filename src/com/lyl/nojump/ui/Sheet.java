package com.lyl.nojump.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 底部弹层。参考应用里所有二三级界面都是「从底下推上来的一张圆角卡片」，
 * 不是系统 AlertDialog。这里用一个透明窗口的 Dialog 手工搭同样的结构：
 * 抓手条 / 标题 / 说明 / 内容 / 两个按钮。
 */
public final class Sheet extends Dialog {
    private final LinearLayout card;
    private final LinearLayout buttonRow;
    private final boolean centered;
    private TextView subtitle;
    private ScrollView lastScroll;
    private boolean hasButton;

    private Sheet(Context context, boolean zCentered) {
        super(context);
        this.centered = zCentered;
        requestWindowFeature(1);
        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0));
            window.addFlags(2);
            window.setDimAmount(0.42f);
            window.setGravity(zCentered ? Gravity.CENTER : Gravity.BOTTOM);
            window.setLayout(-1, -2);
        }
        FrameLayout frameLayout = new FrameLayout(context);
        // 居中卡片左右留白，窗口本身仍是通栏的，免得窄屏上卡片被挤成一条
        int iDp = UiKit.dp(context, zCentered ? 26.0f : 10.0f);
        frameLayout.setPadding(iDp, 0, iDp, 0);
        this.card = UiKit.column(context);
        // 居中的卡片不贴底，四个角都得圆；底部弹层只有上半截圆角
        this.card.setBackground(zCentered ? UiKit.sheetBg(context, true) : UiKit.sheetBg(context));
        if (!zCentered) {
            this.card.addView(UiKit.handle(context));
        }
        this.buttonRow = UiKit.row(context);
        this.buttonRow.setPadding(UiKit.dp(context, 16.0f), UiKit.dp(context, 8.0f), UiKit.dp(context, 16.0f), UiKit.dp(context, 16.0f));
        frameLayout.addView(this.card, new FrameLayout.LayoutParams(-1, -2, zCentered ? Gravity.CENTER : Gravity.BOTTOM));
        setContentView(frameLayout);
        frameLayout.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets windowInsets) {
                // 居中卡片离底边很远，不用躲导航栏；只有贴底的弹层需要
                if (Sheet.this.centered) {
                    return windowInsets;
                }
                int iBottom = 0;
                try {
                    iBottom = windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                } catch (Throwable unused) {
                    iBottom = windowInsets.getSystemWindowInsetBottom();
                }
                ViewGroup.LayoutParams layoutParams = view.getLayoutParams();
                if (layoutParams instanceof FrameLayout.LayoutParams) {
                    ((FrameLayout.LayoutParams) layoutParams).bottomMargin = UiKit.dp(Sheet.this.getContext(), 8.0f) + iBottom;
                    view.setLayoutParams(layoutParams);
                }
                return windowInsets;
            }
        });
    }

    public static Sheet make(Context context, CharSequence charSequence, CharSequence charSequence2) {
        return titled(new Sheet(context, false), context, charSequence, charSequence2);
    }

    /** 居中卡片：规则详情这类「看一眼再决定」的窗口，不需要从底下推上来 */
    public static Sheet center(Context context, CharSequence charSequence, CharSequence charSequence2) {
        return titled(new Sheet(context, true), context, charSequence, charSequence2);
    }

    private static Sheet titled(Sheet sheet, Context context, CharSequence charSequence, CharSequence charSequence2) {
        LinearLayout linearLayoutColumn = UiKit.column(context);
        linearLayoutColumn.setPadding(UiKit.dp(context, 22.0f), UiKit.dp(context, 12.0f), UiKit.dp(context, 22.0f), 0);
        TextView textView = UiKit.text(context, charSequence, 19.0f, UiKit.INK, true);
        linearLayoutColumn.addView(textView);
        TextView textView2 = UiKit.text(context, charSequence2, 12.5f, UiKit.INK3, false);
        if (charSequence2 == null || charSequence2.length() == 0) {
            textView2.setVisibility(8);
        }
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, -2);
        layoutParams.topMargin = UiKit.dp(context, 6.0f);
        linearLayoutColumn.addView(textView2, layoutParams);
        sheet.subtitle = textView2;
        sheet.card.addView(linearLayoutColumn);
        return sheet;
    }

    /** 内容区：自动套一层可滚动的容器，超过半屏就能滑 */
    public Sheet content(View view) {
        ScrollView scrollView = new ScrollView(getContext());
        scrollView.setFillViewport(false);
        scrollView.addView(view);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, -2);
        layoutParams.topMargin = UiKit.dp(getContext(), 12.0f);
        this.card.addView(scrollView, layoutParams);
        return this;
    }

    public Sheet content(View view, int i) {
        ScrollView scrollView = new ScrollView(getContext());
        scrollView.addView(view);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, i);
        layoutParams.topMargin = UiKit.dp(getContext(), 12.0f);
        this.card.addView(scrollView, layoutParams);
        this.lastScroll = scrollView;
        return this;
    }

    /** 内容区的滚动容器：折叠/展开之后要按新内容重新算高度 */
    public ScrollView scroll() {
        return this.lastScroll;
    }

    public Sheet buttons(CharSequence charSequence, final Runnable runnable, CharSequence charSequence2, final Runnable runnable2) {
        return buttons(charSequence, runnable, charSequence2, runnable2, false);
    }

    /**
     * @param zDanger 右按钮换成危险样式（浅红底红字），删除、清空这类操作用它 ——
     *                和「取消」并排时颜色就能说明后果，不用再读一遍文案
     */
    public Sheet buttons(CharSequence charSequence, final Runnable runnable, CharSequence charSequence2, final Runnable runnable2, boolean zDanger) {
        if (!this.hasButton) {
            this.card.addView(this.buttonRow);
            this.hasButton = true;
        }
        this.buttonRow.removeAllViews();
        Context context = getContext();
        TextView textViewButton = UiKit.button(context, charSequence, false);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(0, -2, 1.0f);
        layoutParams.rightMargin = UiKit.dp(context, 10.0f);
        textViewButton.setLayoutParams(layoutParams);
        textViewButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                Sheet.this.dismiss();
                if (runnable != null) {
                    runnable.run();
                }
            }
        });
        this.buttonRow.addView(textViewButton);
        if (charSequence2 != null) {
            TextView textViewButton2 = zDanger ? UiKit.dangerButton(context, charSequence2) : UiKit.button(context, charSequence2, true);
            textViewButton2.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
            textViewButton2.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    Sheet.this.dismiss();
                    if (runnable2 != null) {
                        runnable2.run();
                    }
                }
            });
            this.buttonRow.addView(textViewButton2);
        }
        return this;
    }

    public Sheet cancelable(boolean z) {
        setCanceledOnTouchOutside(z);
        return this;
    }

    /** show() 会重置窗口参数，所以这里再压一次宽度，保证卡片是通栏的 */
    @Override
    protected void onStart() {
        super.onStart();
        Window window = getWindow();
        if (window != null) {
            window.setLayout(-1, -2);
            window.setGravity(this.centered ? Gravity.CENTER : Gravity.BOTTOM);
        }
    }

    /** 空状态用：一行灰字，居中 */
    public static LinearLayout empty(Context context, String str) {
        LinearLayout linearLayout = UiKit.column(context);
        linearLayout.setPadding(UiKit.dp(context, 18.0f), UiKit.dp(context, 20.0f), UiKit.dp(context, 18.0f), UiKit.dp(context, 20.0f));
        TextView textView = UiKit.text(context, str, 12.5f, UiKit.INK3, false);
        textView.setGravity(17);
        linearLayout.addView(textView);
        return linearLayout;
    }
}
