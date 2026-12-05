package com.lyl.nojump.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;

/**
 * 排版与配色。
 *
 * 视觉语言取自 HyperExtreme：Material You 动态取色（跟着壁纸走）+ 大圆角分组卡片，
 * 每组上方一行小字标题，行内「图标 / 标题+副标题 / 开关」三段式，卡片外留白、
 * 卡片内分隔线缩进到文字起点。深浅色分别算一套，主色一律来自系统 Monet 令牌，
 * 拿不到就退回品牌绿。
 */
public final class UiKit {
    public static boolean DARK;
    /** 页面底色 */
    public static int BG;
    /** 卡片底色（渐变下端） */
    public static int CARD;
    /** 卡片底色（渐变上端，用来做一点点「玻璃」高光） */
    public static int CARD_HI;
    /** 主文字 */
    public static int INK;
    /** 次级文字 */
    public static int INK2;
    /** 三级文字 / 说明 */
    public static int INK3;
    /** 描边 */
    public static int LINE;
    /** 分隔线（卡片内部） */
    public static int LINE_SOFT;
    /** 灰色轨道 */
    public static int LINE_STRONG;
    /** 主色 */
    public static int ACCENT;
    /** 主色文字（比主色再压一点，保证在白底上够黑） */
    public static int ACCENT_INK;
    /** 主色底纹（12% 左右） */
    public static int ACCENT_SOFT;
    /** 主色上的文字 */
    public static int ON_ACCENT;
    public static int OK;
    public static int OK_SOFT;
    public static int DANGER;
    public static int DANGER_SOFT;
    public static int THUMB_OFF;
    /**
     * 玻璃模式：整页铺了流光背景，卡片改成半透明，让光透上来。
     *
     * 只在 card()/sheetBg() 里读，其余地方（徽章底色、开关轨道）仍然用不透明色 ——
     * 那几个小块一旦半透明，叠在流光上会脏。
     */
    public static boolean GLASS;

    private static int seed = 0;
    private static float density = 2.0f;

    private UiKit() {
    }

    public static void init(Context context) {
        Configuration configuration = context.getResources().getConfiguration();
        DARK = (configuration.uiMode & 48) == 32;
        density = context.getResources().getDisplayMetrics().density;
        int monet = system(500, 0);
        if (monet == 0) {
            monet = 0xff0fa34c;
        }
        seed = monet;
        int deep = mix(monet, -16777216, 0.34f);
        int light = mix(monet, -1, 0.44f);
        if (DARK) {
            BG = mix(0xff0d0e11, monet, 0.06f);
            CARD_HI = mix(0xff1c1e23, monet, 0.05f);
            CARD = 0xff16181c;
            INK = 0xffeef0f4;
            INK2 = 0xffa9b0bd;
            INK3 = 0xff767e8c;
            LINE = 0x1fffffff;
            LINE_SOFT = 0x14ffffff;
            LINE_STRONG = 0x33ffffff;
            ACCENT = light;
            ACCENT_INK = light;
            ACCENT_SOFT = mix(0xff16181c, monet, 0.30f);
            ON_ACCENT = luminance(light) > 0.55d ? -16777216 : -1;
            OK = 0xff7ee2a8;
            OK_SOFT = mix(0xff16181c, 0xff4ade80, 0.22f);
            DANGER = 0xffff9d9a;
            DANGER_SOFT = mix(0xff16181c, 0xffff6b6b, 0.22f);
            THUMB_OFF = 0xff9aa2b1;
        } else {
            BG = mix(0xfff6f7f9, monet, 0.03f);
            CARD_HI = -1;
            CARD = mix(-1, monet, 0.02f);
            INK = mix(0xff14161a, monet, 0.10f);
            INK2 = 0xff5b616d;
            INK3 = 0xff8b919d;
            LINE = 0x11000000;
            LINE_SOFT = 0x0d000000;
            LINE_STRONG = 0x2e000000;
            ACCENT = deep;
            ACCENT_INK = deep;
            ACCENT_SOFT = mix(-1, monet, 0.16f);
            ON_ACCENT = luminance(deep) > 0.55d ? -16777216 : -1;
            OK = 0xff0f9d58;
            OK_SOFT = mix(-1, 0xff22c55e, 0.14f);
            DANGER = 0xffd92d20;
            DANGER_SOFT = mix(-1, 0xffef4444, 0.10f);
            THUMB_OFF = -1;
        }
        // 整页流光背景一旦铺上，卡片就得半透明；这个开关只影响 card()
        GLASS = true;
    }

    /** 系统 Monet 色板；token 名形如 system_accent1_500 */
    private static int system(int i, int i2) {
        try {
            int identifier = android.content.res.Resources.getSystem()
                    .getIdentifier("system_accent" + (i2 + 1) + "_" + i, "color", "android");
            if (identifier != 0) {
                return android.content.res.Resources.getSystem().getColor(identifier, null);
            }
        } catch (Throwable unused) {
        }
        return 0;
    }

    public static int dp(Context context, float f) {
        return (int) ((f * density) + 0.5f);
    }

    public static int px(Context context, float f) {
        return dp(context, f);
    }

    public static int mix(int i, int i2, float f) {
        float f2 = f < 0.0f ? 0.0f : (f > 1.0f ? 1.0f : f);
        float f3 = 1.0f - f2;
        return Color.argb(255,
                (int) ((Color.red(i) * f3) + (Color.red(i2) * f2)),
                (int) ((Color.green(i) * f3) + (Color.green(i2) * f2)),
                (int) ((Color.blue(i) * f3) + (Color.blue(i2) * f2)));
    }

    public static int alpha(int i, float f) {
        return Color.argb((int) (f * 255.0f), Color.red(i), Color.green(i), Color.blue(i));
    }

    public static double luminance(int i) {
        return (((0.2126d * ((double) Color.red(i))) + (0.7152d * ((double) Color.green(i)))) + (0.0722d * ((double) Color.blue(i)))) / 255.0d;
    }

    public static LinearLayout column(Context context) {
        LinearLayout linearLayout = new LinearLayout(context);
        linearLayout.setOrientation(1);
        return linearLayout;
    }

    public static LinearLayout row(Context context) {
        LinearLayout linearLayout = new LinearLayout(context);
        linearLayout.setOrientation(0);
        linearLayout.setGravity(16);
        return linearLayout;
    }

    public static View spacer(Context context, float f) {
        Space space = new Space(context);
        space.setLayoutParams(new LinearLayout.LayoutParams(1, dp(context, f)));
        return space;
    }

    public static View gap(Context context, float f) {
        Space space = new Space(context);
        space.setLayoutParams(new LinearLayout.LayoutParams(dp(context, f), 1));
        return space;
    }

    /** 卡片：竖直渐变 + 1px 描边，圆角 24 */
    public static Drawable card(Context context) {
        return card(context, 24.0f);
    }

    public static Drawable card(Context context, float f) {
        if (GLASS) {
            // 半透明玻璃：上端亮一点、下端实一点，叠在流光背景上能透出底下的光。
            // 透明度别太低 —— 卡片上还有 15sp 正文，太透会跟着光一起「晃」，看久了累。
            GradientDrawable gradientDrawable = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{alpha(CARD_HI, DARK ? 0.72f : 0.76f), alpha(CARD, DARK ? 0.66f : 0.66f)});
            gradientDrawable.setCornerRadius(dp(context, f));
            gradientDrawable.setStroke(Math.max(1, dp(context, 0.8f)),
                    DARK ? 0x1fffffff : 0x66ffffff);
            return gradientDrawable;
        }
        GradientDrawable gradientDrawable = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{CARD_HI, CARD});
        gradientDrawable.setCornerRadius(dp(context, f));
        gradientDrawable.setStroke(Math.max(1, dp(context, 0.7f)), LINE);
        return gradientDrawable;
    }

    public static Drawable tonal(Context context, float f, int i) {
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setColor(i);
        gradientDrawable.setCornerRadius(dp(context, f));
        return gradientDrawable;
    }

    public static Drawable stroke(Context context, float f, int i, int i2) {
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setColor(i);
        gradientDrawable.setCornerRadius(dp(context, f));
        gradientDrawable.setStroke(Math.max(1, dp(context, 0.8f)), i2);
        return gradientDrawable;
    }

    public static Drawable ripple(Drawable drawable, int i) {
        try {
            return new RippleDrawable(ColorStateList.valueOf(i), drawable, null);
        } catch (Throwable unused) {
            return drawable;
        }
    }

    public static TextView text(Context context, CharSequence charSequence, float f, int i, boolean z) {
        TextView textView = new TextView(context);
        textView.setText(charSequence);
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, f);
        textView.setTextColor(i);
        textView.setTypeface(z ? Typeface.create("sans-serif-medium", 0) : Typeface.create("sans-serif", 0));
        textView.setLineSpacing(dp(context, 3.0f), 1.0f);
        textView.setIncludeFontPadding(false);
        return textView;
    }

    /** 页面大标题 */
    public static TextView title(Context context, CharSequence charSequence) {
        TextView textView = text(context, charSequence, 30.0f, INK, true);
        textView.setLetterSpacing(-0.02f);
        return textView;
    }

    /** 分组标题：小字、加粗、次级文字色（照参考应用的分组标签） */
    public static TextView section(Context context, CharSequence charSequence) {
        TextView textView = text(context, charSequence, 13.0f, INK2, true);
        textView.setLetterSpacing(0.01f);
        textView.setPadding(dp(context, 6.0f), 0, 0, 0);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, -2);
        layoutParams.topMargin = dp(context, 24.0f);
        layoutParams.bottomMargin = dp(context, 8.0f);
        textView.setLayoutParams(layoutParams);
        return textView;
    }

    public static View divider(Context context, float f) {
        View view = new View(context);
        view.setBackgroundColor(LINE_SOFT);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, Math.max(1, dp(context, 0.7f)));
        layoutParams.leftMargin = dp(context, f);
        view.setLayoutParams(layoutParams);
        return view;
    }

    /** 图标底板：36dp 圆角方块 + 主色底纹 */
    public static FrameLayout badge(Context context, int i, int i2, int i3) {
        FrameLayout frameLayout = new FrameLayout(context);
        frameLayout.setBackground(tonal(context, 12.0f, i3));
        Glyph glyph = new Glyph(context, i, i2);
        int iDp = dp(context, 19.0f);
        FrameLayout.LayoutParams layoutParams = new FrameLayout.LayoutParams(iDp, iDp, 17);
        frameLayout.addView(glyph, layoutParams);
        frameLayout.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 36.0f), dp(context, 36.0f)));
        return frameLayout;
    }

    /** 纯图标（无底板） */
    public static Glyph glyph(Context context, int i, int i2, float f) {
        Glyph glyph = new Glyph(context, i, i2);
        glyph.setLayoutParams(new LinearLayout.LayoutParams(dp(context, f), dp(context, f)));
        return glyph;
    }

    public static Glyph chevron(Context context) {
        Glyph glyph = new Glyph(context, Glyph.CHEVRON, alpha(INK3, 0.9f));
        glyph.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 15.0f), dp(context, 15.0f)));
        return glyph;
    }

    /** 行内的文字块：主标题 + 可选副标题 */
    public static LinearLayout texts(Context context, CharSequence charSequence, CharSequence charSequence2) {
        LinearLayout linearLayoutColumn = column(context);
        linearLayoutColumn.addView(text(context, charSequence, 15.0f, INK, true));
        if (!TextUtils.isEmpty(charSequence2)) {
            TextView textView = text(context, charSequence2, 11.5f, INK3, false);
            LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
            layoutParams.topMargin = dp(context, 3.0f);
            linearLayoutColumn.addView(textView, layoutParams);
        }
        return linearLayoutColumn;
    }

    /**
     * 标准设置行：图标 / 文字 / 右侧控件。
     * 可点的话自动带水波纹，整行 68dp 高，左右 18dp 内边距。
     */
    public static LinearLayout settingRow(Context context, int i, boolean z, CharSequence charSequence, CharSequence charSequence2, View view) {
        LinearLayout linearLayoutRow = row(context);
        linearLayoutRow.setMinimumHeight(dp(context, 68.0f));
        linearLayoutRow.setPadding(dp(context, 18.0f), dp(context, 12.0f), dp(context, 16.0f), dp(context, 12.0f));
        if (i != 0) {
            linearLayoutRow.addView(badge(context, i, ACCENT_INK, ACCENT_SOFT));
            linearLayoutRow.addView(gap(context, 14.0f));
        }
        linearLayoutRow.addView(texts(context, charSequence, charSequence2), new LinearLayout.LayoutParams(0, -2, 1.0f));
        if (view != null) {
            LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
            layoutParams.leftMargin = dp(context, 12.0f);
            linearLayoutRow.addView(view, layoutParams);
        }
        if (z) {
            linearLayoutRow.setBackground(ripple(tonal(context, 0.0f, 0), alpha(INK, 0.06f)));
        }
        return linearLayoutRow;
    }

    /** 可点行：右侧箭头 */
    public static LinearLayout navRow(Context context, int i, CharSequence charSequence, CharSequence charSequence2) {
        LinearLayout linearLayoutSettingRow = settingRow(context, i, true, charSequence, charSequence2, chevron(context));
        return linearLayoutSettingRow;
    }

    /** 主按钮 / 次按钮 */
    public static TextView button(Context context, CharSequence charSequence, boolean z) {
        TextView textView = text(context, charSequence, 15.0f, z ? ON_ACCENT : INK, true);
        textView.setGravity(17);
        textView.setClickable(true);
        textView.setMinHeight(dp(context, 50.0f));
        textView.setBackground(ripple(tonal(context, 26.0f, z ? ACCENT : mix(CARD, INK, 0.07f)), alpha(z ? ON_ACCENT : INK, 0.16f)));
        return textView;
    }

    /** 危险操作按钮（删除、清空）：浅红底红字，和主按钮一样高，放在同一行里不会矮一截 */
    public static TextView dangerButton(Context context, CharSequence charSequence) {
        TextView textView = text(context, charSequence, 15.0f, DANGER, true);
        textView.setGravity(17);
        textView.setClickable(true);
        textView.setMinHeight(dp(context, 50.0f));
        textView.setBackground(ripple(tonal(context, 26.0f, DANGER_SOFT), alpha(DANGER, 0.16f)));
        return textView;
    }

    /** 小胶囊（版本号之类） */
    public static TextView pill(Context context, CharSequence charSequence, int i, int i2) {
        TextView textView = text(context, charSequence, 11.5f, i2, true);
        textView.setGravity(17);
        textView.setPadding(dp(context, 10.0f), dp(context, 5.0f), dp(context, 10.0f), dp(context, 5.0f));
        textView.setBackground(tonal(context, 20.0f, i));
        return textView;
    }

    /** 键值对：左灰右黑，用于「关于」区 */
    public static TextView value(Context context, CharSequence charSequence) {
        TextView textView = text(context, charSequence, 13.0f, INK2, false);
        textView.setGravity(5);
        return textView;
    }

    public static void press(View view) {
        view.setClickable(true);
        if (view.getBackground() == null) {
            view.setBackground(ripple(tonal(view.getContext(), 0.0f, 0), alpha(INK, 0.06f)));
        }
    }

    public static Drawable sheetBg(Context context) {
        return sheetBg(context, false);
    }

    /**
     * @param roundBottom 横屏时卡片收窄居中、不再贴着屏幕两侧和底边，四角都得圆
     */
    public static Drawable sheetBg(Context context, boolean roundBottom) {
        GradientDrawable gradientDrawable = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{CARD_HI, CARD});
        float fDp = dp(context, 28.0f);
        if (roundBottom) {
            gradientDrawable.setCornerRadius(fDp);
        } else {
            gradientDrawable.setCornerRadii(new float[]{fDp, fDp, fDp, fDp, 0.0f, 0.0f, 0.0f, 0.0f});
        }
        return gradientDrawable;
    }

    public static int screenHeight(Context context) {
        Point point = new Point();
        try {
            ((android.view.WindowManager) context.getSystemService("window")).getDefaultDisplay().getSize(point);
        } catch (Throwable unused) {
        }
        return point.y;
    }

    /** 横屏：宽度大于高度。弹层在横屏下要收窄居中，否则一张卡片横跨整个屏幕 */
    public static boolean isLandscape(Context context) {
        return screenWidth(context) > screenHeight(context);
    }

    public static View handle(Context context) {
        View view = new View(context);
        view.setBackground(tonal(context, 3.0f, alpha(INK3, 0.45f)));
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(dp(context, 34.0f), dp(context, 4.0f));
        layoutParams.gravity = 17;
        layoutParams.topMargin = dp(context, 10.0f);
        layoutParams.bottomMargin = dp(context, 2.0f);
        view.setLayoutParams(layoutParams);
        return view;
    }

    public static int screenWidth(Context context) {
        Point point = new Point();
        try {
            ((android.view.WindowManager) context.getSystemService("window")).getDefaultDisplay().getSize(point);
        } catch (Throwable unused) {
        }
        return point.x;
    }

    public static void center(TextView textView) {
        textView.setGravity(Gravity.CENTER_HORIZONTAL);
    }
}
