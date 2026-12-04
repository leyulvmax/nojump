package com.lyl.nojump.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.lyl.nojump.core.K;
import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.RulesRepo;

/**
 * 确认弹层。版式照参考应用：从底部推上来的圆角卡片 —— 抓手条、两个应用图标夹一个箭头、
 * 居中的一句话、一组圆角复选项、两个按钮。
 *
 * 高度控制：内容区包在一个限高的 ScrollView 里，按钮固定在卡片底部不参与滚动。
 * 这样无论 URI 多长、页面多长，卡片都不会顶到状态栏去。
 *
 * 动效：窗口本身不参与系统转场（启动 Intent 带 NO_ANIMATION），入场出场全靠这里自己画，
 * 卡片从屏幕外推上来、退场再滑下去。系统转场要等 App 切换动画跑完才亮窗，那才是「点了半天
 * 才弹出来」的真正原因；自己画就只等一次布局。
 *
 * 首帧只做布局：应用图标（要读 PMS + 解码）放到后台线程，回来了再贴上去。
 * 布局本身很便宜，卡片能立刻开始滑，用户看到的是动画在动，而不是白等。
 */
public class ConfirmActivity extends Activity {
    /** 入场 / 退场时长，M3 emphasized 曲线的观感最接近系统底部弹层 */
    private static final long IN_MS = 280L;
    private static final long OUT_MS = 200L;
    private static final PathInterpolator EASE_IN = new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    private static final PathInterpolator EASE_OUT = new PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f);
    /** 卡片初始位置：先放到屏幕外，等 post 里量到真实高度再滑上来，首帧不会闪 */
    private static final float OFFSCREEN = 4096.0f;

    private CheckItem rememberBox;
    private CheckItem denyBox;
    private CheckItem pageOnlyBox;
    private CheckItem allowAllBox;
    private String token = "";
    private String callerPkg = "";
    private String targetPkg = "";
    /** 目标不唯一时的称呼（例如「浏览器」）：多候选跳转没有确定的包名可显示 */
    private String targetLabel = "";
    private String host = "";
    private String act = "";
    private int mode = 1;
    private LinearLayout container;
    private LinearLayout sheet;
    private View scrim;
    /** 横屏：卡片收窄居中、行高压缩、去掉抓手，全部靠这一处判断 */
    private boolean land;
    private ImageView callerIcon;
    private ImageView targetIcon;
    /** 已经在退场动画里了：挡住重复的确定/取消，也保证 close() 只跑一次 */
    private boolean leaving;

    /** 一行可勾选项：圆角方框 + 标题 + 说明 */
    private static final class CheckItem {
        FrameLayout box;
        boolean checked;
        String title;
        String sub;

        CheckItem() {
        }
    }

    /** 只限制最大高度，内容少时仍然按内容高度走 */
    private static final class MaxScrollView extends ScrollView {
        private final int maxHeight;

        MaxScrollView(Context context, int i) {
            super(context);
            this.maxHeight = i;
        }

        @Override
        protected void onMeasure(int i, int i2) {
            int size = MeasureSpec.getSize(i2);
            if (size > this.maxHeight) {
                i2 = MeasureSpec.makeMeasureSpec(this.maxHeight, MeasureSpec.AT_MOST);
            }
            super.onMeasure(i, i2);
        }
    }

    private CheckItem checkRow(String str, String str2) {
        final CheckItem checkItem = new CheckItem();
        checkItem.title = str;
        checkItem.sub = str2;
        LinearLayout linearLayoutRow = UiKit.row(this);
        // 横屏可用高度只有 390dp 上下，四行勾选压一压正好能一屏排完，省得来回滚
        linearLayoutRow.setMinimumHeight(UiKit.dp(this, this.land ? 46.0f : 54.0f));
        linearLayoutRow.setPadding(UiKit.dp(this, 14.0f), UiKit.dp(this, this.land ? 7.0f : 10.0f),
                UiKit.dp(this, 14.0f), UiKit.dp(this, this.land ? 7.0f : 10.0f));
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 16.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.045f)), UiKit.alpha(UiKit.INK, 0.05f)));
        FrameLayout frameLayout = new FrameLayout(this);
        linearLayoutRow.addView(frameLayout, new LinearLayout.LayoutParams(UiKit.dp(this, 22.0f), UiKit.dp(this, 22.0f)));
        LinearLayout.LayoutParams layoutParamsText = new LinearLayout.LayoutParams(0, -2, 1.0f);
        layoutParamsText.leftMargin = UiKit.dp(this, 13.0f);
        linearLayoutRow.addView(UiKit.texts(this, str, str2), layoutParamsText);
        checkItem.box = frameLayout;
        paintBox(checkItem);
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                setChecked(checkItem, !checkItem.checked);
            }
        });
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, -2);
        layoutParams.topMargin = UiKit.dp(this, 8.0f);
        this.container.addView(linearLayoutRow, layoutParams);
        return checkItem;
    }

    private void paintBox(CheckItem checkItem) {
        checkItem.box.removeAllViews();
        if (checkItem.checked) {
            checkItem.box.setBackground(UiKit.tonal(this, 7.0f, UiKit.ACCENT));
            Glyph glyph = new Glyph(this, Glyph.CHECK, UiKit.ON_ACCENT);
            checkItem.box.addView(glyph, new FrameLayout.LayoutParams(UiKit.dp(this, 14.0f), UiKit.dp(this, 14.0f), 17));
        } else {
            checkItem.box.setBackground(UiKit.stroke(this, 7.0f, 0, UiKit.LINE_STRONG));
        }
    }

    /** 勾选互斥：这四个都是「记住这次选择」，同时勾两个语义上是矛盾的 */
    private void setChecked(CheckItem checkItem, boolean z) {
        checkItem.checked = z;
        paintBox(checkItem);
        if (!z) {
            return;
        }
        CheckItem[] checkItemArr = {this.rememberBox, this.denyBox, this.pageOnlyBox, this.allowAllBox};
        for (CheckItem checkItem2 : checkItemArr) {
            if (checkItem2 != null && checkItem2 != checkItem && checkItem2.checked) {
                checkItem2.checked = false;
                paintBox(checkItem2);
            }
        }
    }

    private View build() {
        this.land = UiKit.isLandscape(this);
        boolean land = this.land;
        FrameLayout root = new FrameLayout(this);

        // 遮罩自己画：窗口 dim 是一下子黑到底的，跟卡片一起淡入才像系统弹层
        this.scrim = new View(this);
        this.scrim.setBackgroundColor(0x73000000);
        this.scrim.setAlpha(0.0f);
        this.scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                doCancel();
            }
        });
        root.addView(this.scrim, new FrameLayout.LayoutParams(-1, -1));

        // 横屏不要铺满整屏：宽度 560dp 封顶、两侧至少留 24dp、水平居中。
        // 否则一张卡片横跨 2400px，一句话被拉到几十个字宽，重点全散了。
        int sheetWidth = land
                ? Math.min(UiKit.screenWidth(this) - UiKit.dp(this, 48.0f), UiKit.dp(this, 560.0f))
                : -1;
        int sheetGravity = land ? (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL) : Gravity.BOTTOM;

        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.setBackground(UiKit.sheetBg(this, land));
        this.sheet = linearLayoutColumn;
        FrameLayout.LayoutParams layoutParamsSheet = new FrameLayout.LayoutParams(sheetWidth, -2, sheetGravity);
        root.addView(linearLayoutColumn, layoutParamsSheet);
        // 先藏到屏幕外：布局完成之前的那一帧不能露出半张卡片
        linearLayoutColumn.setTranslationY(OFFSCREEN);
        if (!land) {
            // 横屏高度本来就紧，抓手占的那点空间不如留给勾选项
            linearLayoutColumn.addView(UiKit.handle(this));
        }

        ScrollView scrollView = new MaxScrollView(this, maxContentHeight());
        scrollView.setFillViewport(false);
        scrollView.setVerticalScrollBarEnabled(false);
        LinearLayout linearLayoutContent = UiKit.column(this);
        this.container = linearLayoutContent;

        // 横屏纵向只有 400dp 出头，四行勾选竖着排必然被裁。
        // 改成两栏：左边「谁要打开谁」，右边四个选项，高度一下省掉一大半。
        LinearLayout infoCol = linearLayoutContent;
        LinearLayout splitRow = null;
        if (land) {
            splitRow = UiKit.row(this);
            splitRow.setGravity(Gravity.CENTER_VERTICAL);
            infoCol = UiKit.column(this);
            infoCol.setGravity(Gravity.CENTER_HORIZONTAL);
            splitRow.addView(infoCol, new LinearLayout.LayoutParams(0, -2, 1.0f));
            linearLayoutContent.addView(splitRow, new LinearLayout.LayoutParams(-1, -2));
        }
        scrollView.addView(linearLayoutContent, new FrameLayout.LayoutParams(-1, -2));
        linearLayoutColumn.addView(scrollView, new LinearLayout.LayoutParams(-1, -2));

        // 两个应用图标 + 箭头
        LinearLayout linearLayoutIconRow = UiKit.row(this);
        linearLayoutIconRow.setGravity(Gravity.CENTER);
        linearLayoutIconRow.addView(appIcon(true));
        LinearLayout.LayoutParams layoutParamsArrow = new LinearLayout.LayoutParams(UiKit.dp(this, 20.0f), UiKit.dp(this, 20.0f));
        layoutParamsArrow.leftMargin = UiKit.dp(this, 12.0f);
        layoutParamsArrow.rightMargin = UiKit.dp(this, 12.0f);
        linearLayoutIconRow.addView(new Glyph(this, Glyph.ARROW, UiKit.INK3), layoutParamsArrow);
        linearLayoutIconRow.addView(appIcon(false));
        LinearLayout.LayoutParams layoutParamsIconRow = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsIconRow.topMargin = UiKit.dp(this, 10.0f);
        infoCol.addView(linearLayoutIconRow, layoutParamsIconRow);

        String str = "“" + label(this.callerPkg) + "”";
        SpannableString spannableString = new SpannableString(str + " 想要打开 " + ("“" + targetName() + "”"));
        spannableString.setSpan(new StyleSpan(1), 0, str.length(), 33);
        spannableString.setSpan(new StyleSpan(1), str.length() + " 想要打开 ".length(), spannableString.length(), 33);
        TextView textViewText = UiKit.text(this, spannableString, 16.0f, UiKit.INK, false);
        textViewText.setGravity(Gravity.CENTER);
        textViewText.setLineSpacing(UiKit.dp(this, 5.0f), 1.0f);
        LinearLayout.LayoutParams layoutParamsTitle = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsTitle.topMargin = UiKit.dp(this, 12.0f);
        layoutParamsTitle.leftMargin = UiKit.dp(this, 22.0f);
        layoutParamsTitle.rightMargin = UiKit.dp(this, 22.0f);
        infoCol.addView(textViewText, layoutParamsTitle);

        // 目标域名 / 页面：判断「这个跳转靠不靠谱」最直接的信息
        // 横屏卡片收窄，两个 chip 横排只能各分到 100dp，18 个字符必然截成
        // 「MMFra...ctivity」；竖排各占一行，宽度翻倍就能整段显示
        LinearLayout linearLayoutChips = land ? UiKit.column(this) : UiKit.row(this);
        linearLayoutChips.setGravity(Gravity.CENTER);
        int iMaxWidth = (int) (UiKit.screenWidth(this) * 0.4f);
        if (land) {
            iMaxWidth = Math.min(iMaxWidth, (int) (sheetWidth * 0.38f));
        }
        if (this.host != null && this.host.length() > 0 && !"*".equals(this.host)) {
            linearLayoutChips.addView(chip(this.host, iMaxWidth));
        }
        if (this.act != null && this.act.length() > 0) {
            if (land) {
                LinearLayout.LayoutParams lpChip = new LinearLayout.LayoutParams(-2, -2);
                lpChip.topMargin = UiKit.dp(this, 6.0f);
                linearLayoutChips.addView(chip(Rules.shortAct(this.act), iMaxWidth), lpChip);
            } else {
                if (linearLayoutChips.getChildCount() > 0) {
                    linearLayoutChips.addView(UiKit.gap(this, 8.0f));
                }
                linearLayoutChips.addView(chip(Rules.shortAct(this.act), iMaxWidth));
            }
        }
        if (linearLayoutChips.getChildCount() > 0) {
            LinearLayout.LayoutParams layoutParamsChips = new LinearLayout.LayoutParams(-1, -2);
            layoutParamsChips.topMargin = UiKit.dp(this, 10.0f);
            layoutParamsChips.leftMargin = UiKit.dp(this, 22.0f);
            layoutParamsChips.rightMargin = UiKit.dp(this, 22.0f);
            infoCol.addView(linearLayoutChips, layoutParamsChips);
        }

        LinearLayout linearLayoutOptions = UiKit.column(this);
        if (splitRow != null) {
            // 右栏：选项自己排，不需要竖屏那 14dp 的顶部空档
            LinearLayout.LayoutParams lpOpts = new LinearLayout.LayoutParams(0, -2, 1.15f);
            lpOpts.leftMargin = UiKit.dp(this, 10.0f);
            splitRow.addView(linearLayoutOptions, lpOpts);
        } else {
            LinearLayout.LayoutParams layoutParamsOptions = new LinearLayout.LayoutParams(-1, -2);
            layoutParamsOptions.topMargin = UiKit.dp(this, 14.0f);
            layoutParamsOptions.leftMargin = UiKit.dp(this, 16.0f);
            layoutParamsOptions.rightMargin = UiKit.dp(this, 16.0f);
            linearLayoutContent.addView(linearLayoutOptions, layoutParamsOptions);
        }
        this.container = linearLayoutOptions;

        // 目标不唯一（多个应用都能接，实际由系统选择器决定）时不提供「记住」：
        // 记下来的规则只能落到「选择器」这个中转应用头上，写了也永远不生效，
        // 反而让用户以为点过记住。这种跳转只做一次性询问。
        boolean ruleable = this.targetPkg != null && this.targetPkg.length() > 0;
        if (ruleable) {
            this.rememberBox = checkRow("以后允许该应用跳转至此应用", "这个跳转以后不再询问");
            // 具体页面：只有 Intent 指了明确的 Activity 才谈得上「只拦这一页」
            if (this.act != null && this.act.length() > 0) {
                this.pageOnlyBox = checkRow("只对这个页面生效", "该应用的其他跳转照旧询问");
            }
        }
        // 「这个应用以后随便跳」只取决于发起方，目标没解析出来（跳浏览器这类多候选）时
        // 照样能记，所以放在 ruleable 判断外面 —— 这正是最需要它的场景。
        if (callerUsable()) {
            this.allowAllBox = checkRow("允许该应用跳转至任何应用", "以后这个应用发起的跳转都不再询问");
        }
        if (ruleable) {
            // 拒绝放最后：四个选项里只有它是「勾了就拦掉」，离确定键远一点，免得误触
            this.denyBox = checkRow("以后禁止该应用跳转至此应用", "勾上后这一次也直接拦掉，不再询问");
        }
        TextView textViewHint = UiKit.text(this, this.allowAllBox != null
                ? "都不勾 = 只对这一次生效"
                : (ruleable ? "两个都不勾 = 只对这一次生效"
                        : "打开方式由系统选择器决定，这一次不记规则"), 11.5f, UiKit.INK3, false);
        textViewHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams layoutParamsHint = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsHint.topMargin = UiKit.dp(this, 12.0f);
        layoutParamsHint.bottomMargin = UiKit.dp(this, 4.0f);
        if (splitRow != null) {
            // 横屏时提示横跨两栏放在下面，别挤进右栏
            layoutParamsHint.leftMargin = UiKit.dp(this, 16.0f);
            layoutParamsHint.rightMargin = UiKit.dp(this, 16.0f);
            linearLayoutContent.addView(textViewHint, layoutParamsHint);
        } else {
            this.container.addView(textViewHint, layoutParamsHint);
        }

        // 按钮固定在卡片底部，不跟着内容滚
        LinearLayout linearLayoutButtons = UiKit.row(this);
        LinearLayout.LayoutParams layoutParamsButtons = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsButtons.topMargin = UiKit.dp(this, 14.0f);
        layoutParamsButtons.leftMargin = UiKit.dp(this, 16.0f);
        layoutParamsButtons.rightMargin = UiKit.dp(this, 16.0f);
        linearLayoutColumn.addView(linearLayoutButtons, layoutParamsButtons);
        TextView textViewCancel = UiKit.button(this, "取消", false);
        LinearLayout.LayoutParams layoutParamsCancel = new LinearLayout.LayoutParams(0, -2, 1.0f);
        layoutParamsCancel.rightMargin = UiKit.dp(this, 10.0f);
        textViewCancel.setLayoutParams(layoutParamsCancel);
        textViewCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                doCancel();
            }
        });
        TextView textViewOk = UiKit.button(this, "确定", true);
        textViewOk.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        textViewOk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                doConfirm();
            }
        });
        linearLayoutButtons.addView(textViewCancel);
        linearLayoutButtons.addView(textViewOk);

        linearLayoutColumn.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets windowInsets) {
                int iBottom;
                try {
                    iBottom = windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                } catch (Throwable unused) {
                    iBottom = windowInsets.getSystemWindowInsetBottom();
                }
                // 横屏导航栏多半在侧边，navigationBars().bottom 是 0，靠自己留白，
                // 否则四角圆角的卡片底部会贴着屏幕边缘，看着很挤
                int base = ConfirmActivity.this.land ? 22 : 14;
                ConfirmActivity.this.sheet.setPadding(0, 0, 0,
                        UiKit.dp(ConfirmActivity.this, base) + Math.max(0, iBottom));
                return windowInsets;
            }
        });
        linearLayoutColumn.requestApplyInsets();
        return root;
    }

    /** 内容区最多能占多高：留够状态栏、抓手和底部按钮 */
    private int maxContentHeight() {
        int screenHeight = 800;
        try {
            android.graphics.Point point = new android.graphics.Point();
            ((WindowManager) getSystemService("window")).getDefaultDisplay().getSize(point);
            screenHeight = point.y;
        } catch (Throwable unused) {
        }
        int reserved = UiKit.dp(this, 16.0f + 78.0f + 40.0f);
        // 勾选项从 2 个加到 4 个，内容区相应放宽一点；竖屏上限仍是 0.72 屏高，
        // 超出的部分由 ScrollView 滚，不会再出现「弹窗占满整屏」那种情况。
        //
        // 横屏是另一回事：高度只剩 390dp 左右，再按 0.72 压就只剩一屏半行勾选项，
        // 用户得在四条选项里滚来滚去。宽度已经收窄了，高度就尽量给满。
        float ratio = this.land ? 0.96f : 0.72f;
        return Math.max(UiKit.dp(this, 220.0f), (int) (screenHeight * ratio) - reserved);
    }

    private TextView chip(String str, int i) {
        TextView textView = UiKit.pill(this, str, UiKit.mix(UiKit.CARD, UiKit.INK, 0.06f), UiKit.INK2);
        textView.setTextSize(11.0f);
        textView.setSingleLine(true);
        textView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        textView.setMaxWidth(i);
        return textView;
    }

    /**
     * 图标先占位，真正的图标从后台线程贴上来。
     * getApplicationIcon 是同步的 PMS 调用 + 解码，跑在主线程上就是白白拖后第一帧。
     */
    private View appIcon(boolean z) {
        FrameLayout frameLayout = new FrameLayout(this);
        ImageView imageView = new ImageView(this);
        imageView.setBackground(UiKit.tonal(this, 12.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.08f)));
        frameLayout.addView(imageView, new FrameLayout.LayoutParams(-1, -1));
        if (z) {
            this.callerIcon = imageView;
        } else {
            this.targetIcon = imageView;
        }
        frameLayout.setLayoutParams(new LinearLayout.LayoutParams(UiKit.dp(this, 44.0f), UiKit.dp(this, 44.0f)));
        return frameLayout;
    }

    private Drawable iconOf(String str) {
        try {
            return getPackageManager().getApplicationIcon(str);
        } catch (Throwable unused) {
            return null;
        }
    }

    private void loadIcons() {
        final String strCaller = this.callerPkg;
        final String strTarget = this.targetPkg;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                final Drawable drawableCaller = iconOf(strCaller);
                final Drawable drawableTarget = iconOf(strTarget);
                if (drawableCaller == null && drawableTarget == null) {
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        put(drawableCaller, ConfirmActivity.this.callerIcon);
                        put(drawableTarget, ConfirmActivity.this.targetIcon);
                    }
                });
            }
        }, "confirm-icons");
        thread.setDaemon(true);
        thread.start();
    }

    private void put(Drawable drawable, ImageView imageView) {
        if (drawable == null || imageView == null) {
            return;
        }
        imageView.setImageDrawable(drawable);
        imageView.setBackground(null);
    }

    /** 入场：卡片从下往上推，遮罩同步淡入 */
    private void playIn() {
        if (this.leaving) {
            return;
        }
        int height = this.sheet.getHeight();
        if (height <= 0) {
            this.sheet.setTranslationY(0.0f);
            this.scrim.setAlpha(1.0f);
            return;
        }
        this.sheet.setTranslationY(height + UiKit.dp(this, 16.0f));
        this.sheet.animate().translationY(0.0f).setDuration(IN_MS).setInterpolator(EASE_IN).start();
        this.scrim.animate().alpha(1.0f).setDuration(IN_MS - 60).start();
    }

    /** 退场：卡片滑回屏幕下方，遮罩淡出，动画结束才真正 finish */
    private void dismiss() {
        if (this.leaving) {
            return;
        }
        this.leaving = true;
        int height = this.sheet.getHeight();
        this.sheet.animate()
                .translationY(height > 0 ? height + UiKit.dp(this, 24.0f) : UiKit.dp(this, 480.0f))
                .setDuration(OUT_MS)
                .setInterpolator(EASE_OUT)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        close();
                    }
                })
                .start();
        this.scrim.animate().alpha(0.0f).setDuration(OUT_MS - 40).start();
    }

    @Override
    public void onBackPressed() {
        doCancel();
    }

    /**
     * 关闭确认框。
     *
     * 它跑在独立任务里（taskAffinity + NEW_TASK），只 finish() 会留下一个空任务，
     * 返回键/最近任务会莫名多一层。所以是任务根就整个移除；万一某些机型把它塞进了
     * 调用方的任务（isTaskRoot=false），就退回普通 finish()，绝不动别人的任务。
     */
    private void close() {
        try {
            if (isTaskRoot()) {
                finishAndRemoveTask();
                return;
            }
        } catch (Throwable unused) {
        }
        finish();
    }

    /** 「确定」：只有勾了「以后允许该应用跳转至此应用」（或只对页面）才放行 */
    private void doConfirm() {
        if (this.leaving) {
            return;
        }
        if (denyChecked()) {
            // 勾了「以后禁止该应用跳转至此应用」：这一次也不放行 —— 勾选本身就是拒绝的意思，
            // 记下规则并直接结束，不再走 bridge 重放。
            addRule(false);
            toast("已拦截，以后这个跳转也不再询问");
            dismiss();
            return;
        }
        if (allowAllChecked()) {
            addCallerAllow();
            proceed();
            return;
        }
        if (allowChecked() || pageOnlyChecked()) {
            addRule(true);
        }
        proceed();
    }

    private void doCancel() {
        if (this.leaving) {
            return;
        }
        if (denyChecked() || (!allowChecked() && pageOnlyChecked())) {
            addRule(false);
            toast("已记住：以后拦截这个跳转");
        } else if (allowChecked() || allowAllChecked()) {
            // 勾的是放行类选项却点了取消：尊重这一次的取消，但不留规则
            toast("这一次已取消（以后仍会询问）");
        }
        dismiss();
    }

    private boolean allowChecked() {
        return this.rememberBox != null && this.rememberBox.checked;
    }

    private boolean denyChecked() {
        return this.denyBox != null && this.denyBox.checked;
    }

    private boolean pageOnlyChecked() {
        return this.pageOnlyBox != null && this.pageOnlyBox.checked;
    }

    private boolean allowAllChecked() {
        return this.allowAllBox != null && this.allowAllBox.checked;
    }

    /** 来源包名可用（"uid:xxxx" 是拿不到包名时的兜底，写进名单永远不命中） */
    private boolean callerUsable() {
        return this.callerPkg != null && !this.callerPkg.isEmpty() && !this.callerPkg.startsWith("uid:");
    }

    /** 把这个应用整包放进放行名单：以后它发起的任何跳转都不再询问 */
    private void addCallerAllow() {
        if (!callerUsable()) {
            toast("来源包名未知，本次放行但不记规则");
            return;
        }
        RulesRepo.setAllow(this, this.callerPkg, true, "caller");
    }

    /** 记住的方向只有两种：允许 / 拒绝 */
    private void addRule(boolean z) {
        if (!ruleTargetUsable()) {
            // 来源包拿不到时（Binder 里只有一个 uid），写出来的规则永远匹配不上，
            // 用户会以为「点过记住却没生效」。这里直接说清楚。
            toast(z ? "来源包名未知，本次放行但不记规则" : "来源包名未知，本次拦截但不记规则");
            return;
        }
        RulesRepo.addRule(this, this.callerPkg, this.targetPkg, this.hostForNewRule(), this.scopeAct(), z);
    }

    private boolean ruleTargetUsable() {
        if (this.callerPkg == null || this.callerPkg.isEmpty()) {
            return false;
        }
        if (this.callerPkg.startsWith("uid:")) {
            return false;
        }
        return this.targetPkg != null && !this.targetPkg.isEmpty();
    }

    /**
     * 弹窗里建的规则一律按「整个应用」记（host = "*"）。
     *
     * 之前这里是沿用当前跳转的域名，于是同一个应用换个 URL 就不命中，
     * 用户看到的现象就是「明明点了记住，下次照样问」。要收窄粒度就用
     * 「只对这个页面生效」，那一条走 Activity 维度。
     */
    private String hostForNewRule() {
        return "*";
    }

    /** 记住的作用范围：具体页面 or 整个应用 */
    private String scopeAct() {
        if (this.pageOnlyBox != null && this.pageOnlyBox.checked && this.act != null && this.act.length() > 0) {
            return this.act;
        }
        return "*";
    }

    private String label(String str) {
        try {
            PackageManager packageManager = getPackageManager();
            return packageManager.getApplicationLabel(packageManager.getApplicationInfo(str, 0)).toString();
        } catch (Throwable unused) {
            return str;
        }
    }

    /**
     * 目标那一侧的显示名。
     *
     * 多候选（「用哪个浏览器打开」）时没有确定的包名 —— 系统选择器会替用户挑，
     * 这时用 hook 传过来的称呼（浏览器 / 应用商店 / 图片查看器…），
     * 不能直接拿空包名去查，否则标题会变成「想要打开 ""」。
     */
    private String targetName() {
        if (this.targetLabel != null && this.targetLabel.length() > 0) {
            return this.targetLabel;
        }
        if (this.targetPkg == null || this.targetPkg.length() == 0) {
            return "其他应用";
        }
        return label(this.targetPkg);
    }

    /**
     * 放行：立刻把 bridge 拉起来，让目标应用在我们退场动画的后面开始启动。
     * 卡片滑下去的这 200ms 正好盖住目标应用的冷启动，观感上「点完就直接到了」。
     */
    private void proceed() {
        Intent intent = new Intent(K.ACTION_RESOLVE);
        intent.setPackage(K.OWN);
        intent.setClassName(K.OWN, K.BRIDGE);
        intent.putExtra(K.EXTRA_TOKEN, this.token);
        intent.addFlags(65536);
        try {
            startActivity(intent);
        } catch (Throwable th) {
            Log.w(K.TAG, "放行首次失败，改用 NEW_TASK 重试", th);
            try {
                Intent intent2 = new Intent(intent);
                intent2.addFlags(402653184);
                startActivity(intent2);
            } catch (Throwable th2) {
                Log.e(K.TAG, "放行失败", th2);
                // 系统拒绝时把原因也带出来，不然只知道是个 SecurityException 没法查
                String strMsg = th2.getMessage();
                if (strMsg != null && strMsg.length() > 90) {
                    strMsg = strMsg.substring(0, 90) + "…";
                }
                toast("跳转失败：" + th2.getClass().getSimpleName() + (strMsg == null ? "" : " " + strMsg));
            }
        }
        dismiss();
    }

    private static String safe(String str) {
        return str == null ? "" : str;
    }

    private void toast(String str) {
        try {
            Toast.makeText(this, str, 0).show();
        } catch (Throwable unused) {
        }
    }

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        // 确认框跑在独立任务里，关掉之后主界面会 onResume。那一下不是「打开 App」，
        // 别拿更新卡片糊上来 —— 打个标记让主界面跳过这次自检。
        MainActivity.suppressNextResume = true;
        try {
            Intent intent = getIntent();
            this.token = safe(intent.getStringExtra(K.EXTRA_TOKEN));
            this.callerPkg = safe(intent.getStringExtra(K.EXTRA_CALLER_PKG));
            this.targetPkg = safe(intent.getStringExtra(K.EXTRA_TARGET_PKG));
            this.targetLabel = safe(intent.getStringExtra(K.EXTRA_TARGET_LABEL));
            this.host = safe(intent.getStringExtra(K.EXTRA_HOST));
            this.act = safe(intent.getStringExtra(K.EXTRA_ACT));
            this.mode = intent.getIntExtra(K.EXTRA_MODE, 1);
            long j = intent.getLongExtra(K.EXTRA_T0, 0L);
            UiKit.init(this);
            WindowManager.LayoutParams attributes = getWindow().getAttributes();
            // 遮罩由 scrim 自己淡入，窗口不要自己压黑
            attributes.dimAmount = 0.0f;
            attributes.gravity = Gravity.BOTTOM;
            attributes.width = -1;
            attributes.height = -1;
            getWindow().setAttributes(attributes);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            getWindow().setBackgroundDrawable(new ColorDrawable(0));
            try {
                getWindow().setNavigationBarColor(0);
            } catch (Throwable unused) {
            }
            try {
                getWindow().setStatusBarColor(0);
            } catch (Throwable unused2) {
            }
            try {
                getWindow().setNavigationBarContrastEnforced(false);
            } catch (Throwable unused3) {
            }
            try {
                getWindow().setStatusBarContrastEnforced(false);
            } catch (Throwable unused4) {
            }
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    getWindow().setDecorFitsSystemWindows(false);
                } catch (Throwable unused5) {
                }
                try {
                    WindowInsetsController insetsController = getWindow().getInsetsController();
                    if (insetsController != null) {
                        insetsController.setSystemBarsAppearance(0, 24);
                    }
                } catch (Throwable unused6) {
                }
            }
            if (this.mode == 2) {
                String strPage = (this.act == null || this.act.isEmpty()) ? "" : " · " + Rules.shortAct(this.act);
                toast("已拦截：" + label(this.callerPkg) + " → " + targetName() + strPage);
                close();
                return;
            }
            setContentView(build());
            if (j > 0) {
                Log.i(K.TAG, "确认框已创建：系统发起后 " + (SystemClock.elapsedRealtime() - j) + "ms");
            }
            this.sheet.post(new Runnable() {
                @Override
                public void run() {
                    playIn();
                }
            });
            loadIcons();
        } catch (Throwable th) {
            Log.e(K.TAG, "ConfirmActivity 初始化失败", th);
            finish();
        }
    }
}
