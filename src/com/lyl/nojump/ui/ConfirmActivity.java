package com.lyl.nojump.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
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
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.lyl.nojump.core.K;
import com.lyl.nojump.core.Rules;
import com.lyl.nojump.core.TokenRegistry;
import com.lyl.nojump.data.RulesRepo;
import java.util.ArrayList;
import java.util.List;

/**
 * 确认弹层（版式照最新示意图重做）。
 *
 * 结构从上到下：
 * 1. 头部：盾牌 + 「应用跳转拦截」+ 右上角关闭
 * 2. 应用卡：来源图标 → 目标图标，图标下方是应用名，卡片底部一行「目标 Activity / 域名」
 * 3. 主问题：「是否允许此次跳转？」+ 一行「A 正在尝试打开 B」
 * 4. 两个决定按钮：阻止本次（红） / 允许本次（绿），选中态是实心底色
 * 5. 「保存为规则（推荐）」+ 开关
 * 6. 开关打开后才展开「规则作用范围」的三个选项（渐进式，默认不占地方）
 * 7. 一行说明 + 底部固定的 取消 / 确定
 *
 * 交互口径：两个大按钮只是「这一次怎么办」，确定才真正执行 —— 所以确定键的文案会跟着
 * 选择变成「确定放行 / 确定拦截」。开关打开时，这次的选择会顺带写成规则，
 * 规则方向跟按钮走：选允许就存放行规则，选阻止就存拦截规则。
 *
 * 高度控制：内容区包在限高 ScrollView 里，头部和底部按钮固定在卡片上不参与滚动。
 *
 * 动效：窗口本身不参与系统转场（启动 Intent 带 NO_ANIMATION），入场出场全靠自己画。
 */
public class ConfirmActivity extends Activity {
    /** 入场 / 退场时长，M3 emphasized 曲线的观感最接近系统底部弹层 */
    private static final long IN_MS = 280L;
    private static final long OUT_MS = 200L;
    private static final PathInterpolator EASE_IN = new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    private static final PathInterpolator EASE_OUT = new PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f);
    /** 卡片初始位置：先放到屏幕外，等 post 里量到真实高度再滑上来，首帧不会闪 */
    private static final float OFFSCREEN = 4096.0f;

    /** 规则作用范围：只对这一个目标页面 / 这两个应用之间的所有跳转 / 这个应用的任何跳转 */
    private static final int SCOPE_PAGE = 0;
    private static final int SCOPE_APP = 1;
    private static final int SCOPE_ANY = 2;

    private String token = "";
    private String callerPkg = "";
    private String targetPkg = "";
    /** 目标不唯一时的称呼（例如「浏览器」）：多候选跳转没有确定的包名可显示 */
    private String targetLabel = "";
    /** 只用于显示图标/名称的实际目标包：多候选（选择器）时取系统默认浏览器，不参与记规则 */
    private String targetShowPkg = "";
    private String uriForScheme = "";
    private String host = "";
    private String act = "";
    private int mode = 1;
    /** 一次性询问：不显示「记住选择」，也不给规则作用范围（增强模式下微信自己点小程序） */
    private boolean oneShot;
    /** 判定原因：决定标题怎么写（例如内部另开窗口时目标名要加后缀） */
    private String reason = "";
    private LinearLayout sheet;
    private View scrim;
    /** 横屏：卡片收窄居中、行高压缩、去掉抓手，全部靠这一处判断 */
    private boolean land;
    private ImageView callerIcon;
    private ImageView targetIcon;
    /** 已经在退场动画里了：挡住重复的确定/取消，也保证 close() 只跑一次 */
    private boolean leaving;

    /** 当前这一次选的是不是「阻止」。默认允许 —— 大多数跳转都是用户自己想跳 */
    private boolean blocked;
    private Choice blockChoice;
    private Choice allowChoice;
    private TextView okButton;
    private Toggle saveToggle;
    private LinearLayout scopeCard;
    private TextView noteText;
    private int scope = SCOPE_PAGE;
    /** 展开/收起的高度动画，连着点开关时要能被下一次打断 */
    private ValueAnimator scopeAnim;
    private final List<FrameLayout> scopeDots = new ArrayList<FrameLayout>();
    private final List<Integer> scopeFlags = new ArrayList<Integer>();

    /** 一个决定按钮：红/绿的整块，选中时填实心色 */
    private static final class Choice {
        LinearLayout box;
        boolean block;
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

    // ───────────────────────────── 布局 ─────────────────────────────

    /** 横屏对话框宽度：以前上限 680dp，在 6.9 英寸横屏（约 869dp）上占到 78%，像横幅不像弹窗 */
    private int landSheetWidth() {
        return Math.min(UiKit.screenWidth(this) - UiKit.dp(this, 48.0f), UiKit.dp(this, 540.0f));
    }

    private View build() {
        this.land = UiKit.isLandscape(this);
        FrameLayout root = new FrameLayout(this);

        // 遮罩自己画：窗口 dim 是一下子黑到底的，跟卡片一起淡入才像系统弹层
        this.scrim = new View(this);
        this.scrim.setBackgroundColor(0x73000000);
        this.scrim.setAlpha(0.0f);
        this.scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                toastIgnored();
                doCancel();
            }
        });
        root.addView(this.scrim, new FrameLayout.LayoutParams(-1, -1));

        // 竖屏是贴底的底部弹层；横屏改成一张居中的对话框。
        // 屏幕本来就横过来、上下只有 360dp，再贴着底边只剩一条窄横幅，
        // 上面一大片空遮罩，看着最别扭 —— 居中反而更像一个正常的弹窗。
        int sheetWidth = this.land ? landSheetWidth() : -1;
        int sheetGravity = this.land ? Gravity.CENTER : Gravity.BOTTOM;

        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.setBackground(UiKit.sheetBg(this, this.land));
        this.sheet = linearLayoutColumn;
        root.addView(linearLayoutColumn, new FrameLayout.LayoutParams(sheetWidth, -2, sheetGravity));
        // 先藏到屏幕外：布局完成之前的那一帧不能露出半张卡片
        linearLayoutColumn.setTranslationY(OFFSCREEN);
        if (!this.land) {
            linearLayoutColumn.addView(UiKit.handle(this));
        }
        linearLayoutColumn.addView(header());

        MaxScrollView scrollView = new MaxScrollView(this, maxContentHeight());
        scrollView.setFillViewport(false);
        scrollView.setVerticalScrollBarEnabled(false);
        LinearLayout linearLayoutContent = UiKit.column(this);
        scrollView.addView(linearLayoutContent, new FrameLayout.LayoutParams(-1, -2));
        linearLayoutColumn.addView(scrollView, new LinearLayout.LayoutParams(-1, -2));

        // 横屏可用高度太矮，单列排下来一路往下滚；拆成左右两栏：
        // 左边「谁要跳到谁」，右边「这次怎么处理」。竖屏仍是一列到底。
        LinearLayout colApp = linearLayoutContent;
        LinearLayout colAct = linearLayoutContent;
        if (this.land) {
            LinearLayout linearLayoutRow = UiKit.row(this);
            linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), 0, UiKit.dp(this, 18.0f), 0);
            LinearLayout colLeft = UiKit.column(this);
            LinearLayout colRight = UiKit.column(this);
            LinearLayout.LayoutParams lpLeft = new LinearLayout.LayoutParams(0, -2, 1.0f);
            lpLeft.rightMargin = UiKit.dp(this, 16.0f);
            linearLayoutRow.addView(colLeft, lpLeft);
            linearLayoutRow.addView(colRight, new LinearLayout.LayoutParams(0, -2, 1.0f));
            linearLayoutContent.addView(linearLayoutRow);
            colApp = colLeft;
            colAct = colRight;
        }
        // 横屏两栏自己带着边距，栏内各块不再额外留左右边
        int iCardSide = this.land ? 0 : 16;
        int iTextSide = this.land ? 0 : 22;

        // 1) 应用卡
        LinearLayout.LayoutParams lpCard = new LinearLayout.LayoutParams(-1, -2);
        lpCard.leftMargin = UiKit.dp(this, iCardSide);
        lpCard.rightMargin = UiKit.dp(this, iCardSide);
        lpCard.topMargin = UiKit.dp(this, 4.0f);
        colApp.addView(appCard(), lpCard);

        // 2) 主问题
        TextView textViewAsk = UiKit.text(this, "是否允许此次跳转？", this.land ? 16.5f : 18.5f, UiKit.INK, true);
        textViewAsk.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lpAsk = new LinearLayout.LayoutParams(-1, -2);
        lpAsk.topMargin = UiKit.dp(this, this.land ? 10.0f : 12.0f);
        lpAsk.leftMargin = UiKit.dp(this, iTextSide);
        lpAsk.rightMargin = UiKit.dp(this, iTextSide);
        colApp.addView(textViewAsk, lpAsk);

        // 3) A 正在尝试打开 B（两个应用名加粗）
        String strCaller = "“" + label(this.callerPkg) + "”";
        String strTarget = "“" + targetName() + "”";
        SpannableString spannableString = new SpannableString(strCaller + " 正在尝试打开 " + strTarget);
        spannableString.setSpan(new StyleSpan(1), 0, strCaller.length(), 33);
        spannableString.setSpan(new StyleSpan(1), strCaller.length() + " 正在尝试打开 ".length(),
                spannableString.length(), 33);
        TextView textViewSub = UiKit.text(this, spannableString, 13.0f, UiKit.INK2, false);
        textViewSub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lpSub = new LinearLayout.LayoutParams(-1, -2);
        lpSub.topMargin = UiKit.dp(this, 5.0f);
        lpSub.leftMargin = UiKit.dp(this, iTextSide);
        lpSub.rightMargin = UiKit.dp(this, iTextSide);
        colApp.addView(textViewSub, lpSub);

        // 4) 阻止本次 / 允许本次
        LinearLayout linearLayoutDecision = UiKit.row(this);
        this.blockChoice = choice(true);
        this.allowChoice = choice(false);
        LinearLayout.LayoutParams lpBlock = new LinearLayout.LayoutParams(0, UiKit.dp(this, 46.0f), 1.0f);
        lpBlock.rightMargin = UiKit.dp(this, 10.0f);
        linearLayoutDecision.addView(this.blockChoice.box, lpBlock);
        linearLayoutDecision.addView(this.allowChoice.box,
                new LinearLayout.LayoutParams(0, UiKit.dp(this, 46.0f), 1.0f));
        paintChoices();
        LinearLayout.LayoutParams lpDecision = new LinearLayout.LayoutParams(-1, -2);
        lpDecision.topMargin = UiKit.dp(this, this.land ? 0.0f : 12.0f);
        lpDecision.leftMargin = UiKit.dp(this, iCardSide);
        lpDecision.rightMargin = UiKit.dp(this, iCardSide);
        colAct.addView(linearLayoutDecision, lpDecision);

        // 5) 保存为规则：来源和目标都得能落到规则里才给这个开关
        //    一次性询问（增强模式下微信自己点小程序）不给 —— 那条规则会连带影响外部唤起
        boolean ruleable = !this.oneShot && this.targetPkg != null && this.targetPkg.length() > 0 && callerUsable();
        if (ruleable) {
            LinearLayout.LayoutParams lpSave = new LinearLayout.LayoutParams(-1, -2);
            lpSave.topMargin = UiKit.dp(this, this.land ? 8.0f : 10.0f);
            colAct.addView(saveRow(), lpSave);

            // 6) 规则作用范围（默认收起，开关打开才出现）
            LinearLayout.LayoutParams lpScope = new LinearLayout.LayoutParams(-1, -2);
            lpScope.topMargin = UiKit.dp(this, 6.0f);
            lpScope.leftMargin = UiKit.dp(this, iCardSide);
            lpScope.rightMargin = UiKit.dp(this, iCardSide);
            colAct.addView(scopeBlock(), lpScope);
            this.scopeCard.setVisibility(View.GONE);
        }

        // 7) 说明
        LinearLayout linearLayoutNote = UiKit.row(this);
        linearLayoutNote.addView(UiKit.glyph(this, Glyph.INFO, UiKit.INK3, 14.0f));
        String strNote = this.oneShot ? "增强模式：微信里每次打开小程序都会问，不存成规则。"
                : ruleable ? "当前选择仅对本次生效，不会保存规则。"
                : (this.targetPkg == null || this.targetPkg.length() == 0
                        ? "由系统决定用哪个应用打开，这一次不记规则。"
                        : "来源包名未知，这一次不记规则。");
        this.noteText = UiKit.text(this, strNote, 11.5f, UiKit.INK3, false);
        LinearLayout.LayoutParams lpNoteText = new LinearLayout.LayoutParams(0, -2, 1.0f);
        lpNoteText.leftMargin = UiKit.dp(this, 7.0f);
        linearLayoutNote.addView(this.noteText, lpNoteText);
        LinearLayout.LayoutParams lpNote = new LinearLayout.LayoutParams(-1, -2);
        lpNote.topMargin = UiKit.dp(this, 8.0f);
        lpNote.bottomMargin = UiKit.dp(this, 4.0f);
        lpNote.leftMargin = UiKit.dp(this, this.land ? 0.0f : 20.0f);
        lpNote.rightMargin = UiKit.dp(this, this.land ? 0.0f : 20.0f);
        colAct.addView(linearLayoutNote, lpNote);

        // 底部按钮固定在卡片上，不跟着内容滚
        LinearLayout linearLayoutButtons = UiKit.row(this);
        if (this.land) {
            linearLayoutButtons.setGravity(Gravity.CENTER);
        }
        LinearLayout.LayoutParams lpButtons = new LinearLayout.LayoutParams(-1, -2);
        lpButtons.topMargin = UiKit.dp(this, this.land ? 12.0f : 14.0f);
        lpButtons.leftMargin = UiKit.dp(this, 16.0f);
        lpButtons.rightMargin = UiKit.dp(this, 16.0f);
        linearLayoutColumn.addView(linearLayoutButtons, lpButtons);
        TextView textViewCancel = UiKit.button(this, "取消", false);
        // 横屏对话框两个按钮各拉一半会空得厉害，改成固定宽居中
        LinearLayout.LayoutParams lpCancel = this.land
                ? new LinearLayout.LayoutParams(UiKit.dp(this, 150.0f), -2)
                : new LinearLayout.LayoutParams(0, -2, 1.0f);
        lpCancel.rightMargin = UiKit.dp(this, 10.0f);
        textViewCancel.setLayoutParams(lpCancel);
        textViewCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                doCancel();
            }
        });
        this.okButton = UiKit.button(this, this.blocked ? "确定拦截" : "确定放行", true);
        this.okButton.setLayoutParams(this.land
                ? new LinearLayout.LayoutParams(UiKit.dp(this, 150.0f), -2)
                : new LinearLayout.LayoutParams(0, -2, 1.0f));
        this.okButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                doConfirm();
            }
        });
        linearLayoutButtons.addView(textViewCancel);
        linearLayoutButtons.addView(this.okButton);

        linearLayoutColumn.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets windowInsets) {
                int iBottom;
                try {
                    iBottom = windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                } catch (Throwable unused) {
                    iBottom = windowInsets.getSystemWindowInsetBottom();
                }
                // 竖屏卡片贴着屏幕底边，得自己躲开导航栏；
                // 横屏是居中对话框，导航栏在侧边，底部只要一点内边距。
                int base = 14;
                ConfirmActivity.this.sheet.setPadding(0, 0, 0,
                        UiKit.dp(ConfirmActivity.this, base) + Math.max(0, iBottom));
                return windowInsets;
            }
        });
        linearLayoutColumn.requestApplyInsets();
        return root;
    }

    /** 头部：盾牌 + 标题 + 关闭。固定不滚动 */
    private View header() {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(UiKit.dp(this, 20.0f), UiKit.dp(this, 12.0f),
                UiKit.dp(this, 12.0f), UiKit.dp(this, 2.0f));
        linearLayoutRow.addView(UiKit.glyph(this, Glyph.SHIELD, UiKit.ACCENT, 20.0f));
        TextView textViewTitle = UiKit.text(this, "应用跳转拦截", 16.0f, UiKit.INK, true);
        LinearLayout.LayoutParams lpTitle = new LinearLayout.LayoutParams(0, -2, 1.0f);
        lpTitle.leftMargin = UiKit.dp(this, 9.0f);
        linearLayoutRow.addView(textViewTitle, lpTitle);

        FrameLayout frameLayoutClose = new FrameLayout(this);
        frameLayoutClose.setBackground(UiKit.ripple(UiKit.tonal(this, 18.0f, 0),
                UiKit.alpha(UiKit.INK, 0.07f)));
        frameLayoutClose.addView(new Glyph(this, Glyph.CLOSE, UiKit.INK3),
                new FrameLayout.LayoutParams(UiKit.dp(this, 15.0f), UiKit.dp(this, 15.0f), 17));
        frameLayoutClose.setLayoutParams(new LinearLayout.LayoutParams(UiKit.dp(this, 36.0f), UiKit.dp(this, 36.0f)));
        frameLayoutClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                doCancel();
            }
        });
        linearLayoutRow.addView(frameLayoutClose);
        return linearLayoutRow;
    }

    /** 应用卡：来源 → 目标，名称在图下，底部一行「目标 Activity / 域名」 */
    private View appCard() {
        LinearLayout linearLayoutCard = UiKit.column(this);
        linearLayoutCard.setBackground(UiKit.tonal(this, 20.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.05f)));
        linearLayoutCard.setPadding(UiKit.dp(this, 12.0f), UiKit.dp(this, this.land ? 8.0f : 10.0f),
                UiKit.dp(this, 12.0f), UiKit.dp(this, 9.0f));

        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setGravity(Gravity.CENTER);
        linearLayoutRow.addView(appTile(true));
        LinearLayout.LayoutParams lpArrow = new LinearLayout.LayoutParams(
                UiKit.dp(this, 17.0f), UiKit.dp(this, 17.0f));
        lpArrow.leftMargin = UiKit.dp(this, 16.0f);
        lpArrow.rightMargin = UiKit.dp(this, 16.0f);
        linearLayoutRow.addView(new Glyph(this, Glyph.ARROW, UiKit.INK3), lpArrow);
        linearLayoutRow.addView(appTile(false));
        linearLayoutCard.addView(linearLayoutRow);

        // 目标页面 / 域名：判断「这个跳转靠不靠谱」最直接的信息，各占一行免得挤成省略号
        int iSheetWidth = this.land ? landSheetWidth() : UiKit.screenWidth(this);
        int iMaxWidth = Math.max(UiKit.dp(this, 140.0f), iSheetWidth - UiKit.dp(this, 72.0f));
        LinearLayout linearLayoutChips = UiKit.column(this);
        linearLayoutChips.setGravity(Gravity.CENTER_HORIZONTAL);
        // 多候选（选择器）时 decision.act 是系统的 ResolverActivity —— 既不体现真正要打开
        // 哪个应用，又写得像技术参数；卡片已经显示默认浏览器图标/名称，这一行只在有具体
        // 目标页面时才有意义。
        if (this.act != null && this.act.length() > 0 && !isResolverAct()) {
            linearLayoutChips.addView(chip("目标 Activity: " + Rules.actClassName(this.act), iMaxWidth));
        }
        if (this.host != null && this.host.length() > 0 && !"*".equals(this.host)) {
            TextView textViewHost = chip("域名: " + this.host, iMaxWidth);
            LinearLayout.LayoutParams lpHost = new LinearLayout.LayoutParams(-2, -2);
            lpHost.topMargin = UiKit.dp(this, 5.0f);
            linearLayoutChips.addView(textViewHost, lpHost);
        }
        if (linearLayoutChips.getChildCount() > 0) {
            LinearLayout.LayoutParams lpChips = new LinearLayout.LayoutParams(-1, -2);
            lpChips.topMargin = UiKit.dp(this, 7.0f);
            linearLayoutCard.addView(linearLayoutChips, lpChips);
        }
        return linearLayoutCard;
    }

    /** 一个应用图块：图标 + 名称，图标先占位，真图由后台线程贴上来 */
    private View appTile(boolean z) {
        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.setGravity(Gravity.CENTER_HORIZONTAL);
        int iSize = UiKit.dp(this, this.land ? 34.0f : 40.0f);
        FrameLayout frameLayout = new FrameLayout(this);
        ImageView imageView = new ImageView(this);
        imageView.setBackground(UiKit.tonal(this, 12.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.08f)));
        frameLayout.addView(imageView, new FrameLayout.LayoutParams(-1, -1));
        linearLayoutColumn.addView(frameLayout, new LinearLayout.LayoutParams(iSize, iSize));
        if (z) {
            this.callerIcon = imageView;
        } else {
            this.targetIcon = imageView;
        }

        TextView textViewName = UiKit.text(this, z ? label(this.callerPkg) : targetName(),
                10.5f, UiKit.INK2, false);
        textViewName.setSingleLine(true);
        textViewName.setEllipsize(TextUtils.TruncateAt.END);
        textViewName.setGravity(Gravity.CENTER);
        textViewName.setMaxWidth(UiKit.dp(this, this.land ? 80.0f : 96.0f));
        LinearLayout.LayoutParams lpName = new LinearLayout.LayoutParams(-2, -2);
        lpName.topMargin = UiKit.dp(this, 4.0f);
        linearLayoutColumn.addView(textViewName, lpName);
        return linearLayoutColumn;
    }

    private TextView chip(String str, int i) {
        TextView textView = UiKit.text(this, str, 10.5f, UiKit.INK2, false);
        textView.setGravity(Gravity.CENTER);
        textView.setSingleLine(true);
        textView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        textView.setMaxWidth(i);
        textView.setPadding(UiKit.dp(this, 11.0f), UiKit.dp(this, 3.0f),
                UiKit.dp(this, 11.0f), UiKit.dp(this, 3.0f));
        textView.setBackground(UiKit.tonal(this, 20.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.07f)));
        return textView;
    }

    /** 「保存为规则（推荐）」：图标 + 标题 + 说明 + 开关，整行可点 */
    private View saveRow() {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(UiKit.dp(this, this.land ? 0.0f : 20.0f), UiKit.dp(this, 4.0f),
                UiKit.dp(this, this.land ? 0.0f : 20.0f), UiKit.dp(this, 2.0f));
        linearLayoutRow.addView(UiKit.glyph(this, Glyph.BOOKMARK, UiKit.ACCENT, 18.0f));

        LinearLayout linearLayoutTexts = UiKit.column(this);
        LinearLayout linearLayoutTitleRow = UiKit.row(this);
        linearLayoutTitleRow.addView(UiKit.text(this, "保存为规则", 15.0f, UiKit.INK, true));
        TextView textViewTag = UiKit.pill(this, "推荐", UiKit.ACCENT_SOFT, UiKit.ACCENT_INK);
        textViewTag.setTextSize(10.0f);
        LinearLayout.LayoutParams lpTag = new LinearLayout.LayoutParams(-2, -2);
        lpTag.leftMargin = UiKit.dp(this, 6.0f);
        linearLayoutTitleRow.addView(textViewTag, lpTag);
        linearLayoutTexts.addView(linearLayoutTitleRow);
        TextView textViewSub = UiKit.text(this, "下次遇到相同跳转时将自动处理", 11.5f, UiKit.INK3, false);
        LinearLayout.LayoutParams lpSub = new LinearLayout.LayoutParams(-2, -2);
        lpSub.topMargin = UiKit.dp(this, 3.0f);
        linearLayoutTexts.addView(textViewSub, lpSub);
        LinearLayout.LayoutParams lpTexts = new LinearLayout.LayoutParams(0, -2, 1.0f);
        lpTexts.leftMargin = UiKit.dp(this, 11.0f);
        linearLayoutRow.addView(linearLayoutTexts, lpTexts);

        this.saveToggle = new Toggle(this);
        this.saveToggle.setChecked(false, false);
        this.saveToggle.setOnChangeListener(new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                setSaving(z);
            }
        });
        LinearLayout.LayoutParams lpToggle = new LinearLayout.LayoutParams(
                UiKit.dp(this, 50.0f), UiKit.dp(this, 38.0f));
        lpToggle.leftMargin = UiKit.dp(this, 10.0f);
        linearLayoutRow.addView(this.saveToggle, lpToggle);

        // 点整行也能开，不必精确点到那个小开关
        linearLayoutRow.setClickable(true);
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                setSaving(!saveToggle.isChecked());
            }
        });
        return linearLayoutRow;
    }

    /** 规则作用范围：三个单选，默认收起 */
    private View scopeBlock() {
        LinearLayout linearLayoutCard = UiKit.column(this);
        linearLayoutCard.setBackground(UiKit.tonal(this, 18.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.045f)));
        linearLayoutCard.setPadding(UiKit.dp(this, 4.0f), UiKit.dp(this, this.land ? 9.0f : 12.0f),
                UiKit.dp(this, 4.0f), UiKit.dp(this, this.land ? 6.0f : 8.0f));
        TextView textViewTitle = UiKit.text(this, "规则作用范围", 12.5f, UiKit.INK2, true);
        textViewTitle.setPadding(UiKit.dp(this, 14.0f), 0, 0, UiKit.dp(this, 2.0f));
        linearLayoutCard.addView(textViewTitle);
        this.scopeCard = linearLayoutCard;

        String strCallerName = label(this.callerPkg);
        String strTargetName = targetName();
        // 这个名字给「相同应用之间」那一项用：目标是微信，就别写成「微信（小程序）」——
        // 用户选这一项的意思是「这个应用以后跳微信都拦」，跟小程序不是一回事。
        String strTargetAppName = label(this.targetPkg);
        if (strTargetAppName == null || strTargetAppName.length() == 0) {
            strTargetAppName = strTargetName;
        }
        boolean zHasAct = this.act != null && this.act.length() > 0;
        if (zHasAct) {
            // 小程序那些入口页 / 代理页会被折成一条通配，说清楚它是「只拦小程序」，
            // 免得用户以为把微信整个应用都拦了。
            String strPageSub = com.lyl.nojump.core.Rules.isMiniProgramAct(this.act)
                    ? "只拦「" + strTargetAppName + "」里的小程序页面，微信其它页面不受影响"
                    : "只对「" + strTargetName + "」的 " + Rules.shortAct(this.act) + " 生效";
            addScopeRow(linearLayoutCard, SCOPE_PAGE, "仅相同目标页面", strPageSub);
            linearLayoutCard.addView(UiKit.divider(this, 45.0f));
        }
        // 「相同应用之间的所有跳转」只在跨应用时才有意义。
        // 来源和目标都是酷安时，它退化成「酷安内部所有跳转都拦」—— 任何应用都不会
        // 「唤起自己」，用户选它只会把自己点广告之外的正常翻页也一起拦掉，所以直接不显示。
        boolean zSameApp = this.callerPkg != null && this.callerPkg.equals(this.targetPkg);
        if (!zSameApp) {
            addScopeRow(linearLayoutCard, SCOPE_APP, "相同应用之间的所有跳转",
                    "从「" + strCallerName + "」跳到「" + strTargetAppName + "」的所有页面都拦");
            linearLayoutCard.addView(UiKit.divider(this, 45.0f));
        }
        addScopeRow(linearLayoutCard, SCOPE_ANY, "该应用以后跳转到任何应用",
                "「" + strCallerName + "」的跳转一律自动处理");

        // 没有明确的 Activity 时第一项不存在：同包落到「该应用以后跳转到任何应用」
        // （第二项已被隐藏），跨应用仍是「相同应用之间的所有跳转」。
        this.scope = zHasAct ? SCOPE_PAGE : (zSameApp ? SCOPE_ANY : SCOPE_APP);
        paintDots();
        return linearLayoutCard;
    }

    private void addScopeRow(LinearLayout linearLayoutParent, final int iWhich, String strTitle, String strSub) {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(UiKit.dp(this, 10.0f), UiKit.dp(this, this.land ? 5.0f : 7.0f),
                UiKit.dp(this, 10.0f), UiKit.dp(this, this.land ? 5.0f : 7.0f));
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 14.0f, 0),
                UiKit.alpha(UiKit.INK, 0.05f)));
        FrameLayout frameLayoutDot = new FrameLayout(this);
        linearLayoutRow.addView(frameLayoutDot,
                new LinearLayout.LayoutParams(UiKit.dp(this, 19.0f), UiKit.dp(this, 19.0f)));

        LinearLayout linearLayoutTexts = UiKit.column(this);
        linearLayoutTexts.addView(UiKit.text(this, strTitle, this.land ? 13.0f : 13.5f, UiKit.INK, true));
        TextView textViewSub = UiKit.text(this, strSub, 11.0f, UiKit.INK3, false);
        LinearLayout.LayoutParams lpSub = new LinearLayout.LayoutParams(-1, -2);
        lpSub.topMargin = UiKit.dp(this, 2.0f);
        linearLayoutTexts.addView(textViewSub, lpSub);
        LinearLayout.LayoutParams lpTexts = new LinearLayout.LayoutParams(0, -2, 1.0f);
        lpTexts.leftMargin = UiKit.dp(this, 12.0f);
        linearLayoutRow.addView(linearLayoutTexts, lpTexts);

        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (ConfirmActivity.this.scope == iWhich) {
                    return;
                }
                ConfirmActivity.this.scope = iWhich;
                paintDots();
            }
        });
        linearLayoutParent.addView(linearLayoutRow, new LinearLayout.LayoutParams(-1, -2));
        this.scopeDots.add(frameLayoutDot);
        this.scopeFlags.add(Integer.valueOf(iWhich));
    }

    /** 单选圆点：选中是实心主色 + 白点，未选中是空心描边 */
    private void paintDots() {
        for (int i = 0; i < this.scopeDots.size(); i++) {
            FrameLayout frameLayout = this.scopeDots.get(i);
            boolean z = this.scopeFlags.get(i).intValue() == this.scope;
            frameLayout.removeAllViews();
            if (z) {
                frameLayout.setBackground(UiKit.tonal(this, 9.5f, UiKit.ACCENT));
                View viewDot = new View(this);
                viewDot.setBackground(UiKit.tonal(this, 3.0f, UiKit.ON_ACCENT));
                frameLayout.addView(viewDot,
                        new FrameLayout.LayoutParams(UiKit.dp(this, 7.0f), UiKit.dp(this, 7.0f), 17));
            } else {
                frameLayout.setBackground(UiKit.stroke(this, 9.5f, 0, UiKit.LINE_STRONG));
            }
        }
    }

    /** 开关变化：展开/收起规则作用范围，并改掉底部那行说明 */
    private void setSaving(boolean z) {
        if (this.saveToggle != null && this.saveToggle.isChecked() != z) {
            this.saveToggle.setChecked(z, true);
        }
        if (this.noteText != null) {
            this.noteText.setText(z
                    ? "将保存为规则，可在「规则」页停用或删除。"
                    : "当前选择仅对本次生效，不会保存规则。");
        }
        animateScope(z);
    }

    /**
     * 规则作用范围的展开/收起。
     *
     * 卡片是 wrap_content 的底部弹层，直接切 visibility 会让整张卡片瞬间长高一截，
     * 看着像闪了一下。这里先按内容量出目标高度，再把高度从 0 逐帧放到目标值，
     * 父容器跟着重排，卡片就是「长高」而不是「跳高」；收起反过来放到 0 再隐藏。
     */
    private void animateScope(final boolean z) {
        final LinearLayout linearLayoutCard = this.scopeCard;
        if (linearLayoutCard == null) {
            return;
        }
        if (this.scopeAnim != null) {
            this.scopeAnim.cancel();
            this.scopeAnim = null;
        }
        final ViewGroup.LayoutParams layoutParams = linearLayoutCard.getLayoutParams();
        int iStart = layoutParams.height > 0 ? layoutParams.height : linearLayoutCard.getHeight();
        if (z) {
            int iWidth = linearLayoutCard.getWidth();
            if (iWidth <= 0) {
                iWidth = Math.max(UiKit.dp(this, 200.0f),
                        this.sheet.getWidth() - UiKit.dp(this, 32.0f));
            }
            linearLayoutCard.setVisibility(View.VISIBLE);
            linearLayoutCard.measure(View.MeasureSpec.makeMeasureSpec(iWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int iTarget = linearLayoutCard.getMeasuredHeight();
            if (iTarget <= 0) {
                layoutParams.height = -2;
                linearLayoutCard.setLayoutParams(layoutParams);
                return;
            }
            layoutParams.height = Math.max(0, iStart);
            linearLayoutCard.setLayoutParams(layoutParams);
            linearLayoutCard.setAlpha(0.0f);
            linearLayoutCard.animate().alpha(1.0f).setDuration(200L).start();
            runScopeAnim(linearLayoutCard, layoutParams, Math.max(0, iStart), iTarget, false);
            return;
        }
        if (iStart <= 0) {
            layoutParams.height = -2;
            linearLayoutCard.setLayoutParams(layoutParams);
            linearLayoutCard.setVisibility(View.GONE);
            return;
        }
        runScopeAnim(linearLayoutCard, layoutParams, iStart, 0, true);
    }

    private void runScopeAnim(final LinearLayout linearLayoutCard, final ViewGroup.LayoutParams layoutParams,
            int iFrom, int iTo, final boolean zHide) {
        ValueAnimator valueAnimator = ValueAnimator.ofInt(iFrom, iTo);
        this.scopeAnim = valueAnimator;
        valueAnimator.setDuration(zHide ? 180L : 240L);
        valueAnimator.setInterpolator(new DecelerateInterpolator());
        valueAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator valueAnimator2) {
                layoutParams.height = ((Integer) valueAnimator2.getAnimatedValue()).intValue();
                linearLayoutCard.setLayoutParams(layoutParams);
            }
        });
        valueAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animator) {
                if (ConfirmActivity.this.scopeAnim == animator) {
                    ConfirmActivity.this.scopeAnim = null;
                }
                // 收尾回到 wrap_content，之后内容或字体变了还能自适应
                layoutParams.height = -2;
                linearLayoutCard.setLayoutParams(layoutParams);
                if (zHide) {
                    linearLayoutCard.setVisibility(View.GONE);
                }
            }
        });
        valueAnimator.start();
    }

    // ───────────────────────────── 决定按钮 ─────────────────────────────

    private Choice choice(boolean z) {
        final Choice choice = new Choice();
        choice.block = z;
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(0);
        linearLayout.setGravity(17);
        linearLayout.setClickable(true);
        choice.box = linearLayout;
        linearLayout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (ConfirmActivity.this.blocked == choice.block) {
                    return;
                }
                ConfirmActivity.this.blocked = choice.block;
                paintChoices();
                if (ConfirmActivity.this.okButton != null) {
                    ConfirmActivity.this.okButton.setText(choice.block ? "确定拦截" : "确定放行");
                }
            }
        });
        return choice;
    }

    private void paintChoices() {
        paintChoice(this.blockChoice, this.blocked);
        paintChoice(this.allowChoice, !this.blocked);
    }

    /**
     * 未选中：浅色底 + 同色细描边 + 彩色文字
     * 选中：整块填实心色 + 高对比文字，一眼能看出这次选的是哪边
     */
    private void paintChoice(Choice choice, boolean z) {
        if (choice == null) {
            return;
        }
        int iColor = choice.block ? UiKit.DANGER : UiKit.OK;
        int iSoft = choice.block ? UiKit.DANGER_SOFT : UiKit.OK_SOFT;
        int iOn = UiKit.luminance(iColor) > 0.55d ? 0xff14161a : 0xffffffff;
        choice.box.removeAllViews();
        choice.box.setBackground(UiKit.ripple(
                z ? UiKit.tonal(this, 17.0f, iColor)
                        : UiKit.stroke(this, 17.0f, iSoft, UiKit.alpha(iColor, 0.34f)),
                UiKit.alpha(z ? iOn : iColor, 0.16f)));
        Glyph glyph = new Glyph(this, choice.block ? Glyph.BAN : Glyph.CHECK, z ? iOn : iColor);
        LinearLayout.LayoutParams lpGlyph = new LinearLayout.LayoutParams(
                UiKit.dp(this, 17.0f), UiKit.dp(this, 17.0f));
        lpGlyph.rightMargin = UiKit.dp(this, 7.0f);
        choice.box.addView(glyph, lpGlyph);
        choice.box.addView(UiKit.text(this, choice.block ? "阻止本次" : "允许本次", 15.0f,
                z ? iOn : iColor, true));
    }

    // ───────────────────────────── 数据 ─────────────────────────────

    /** 内容区最多能占多高：留够抓手、头部和底部按钮 */
    private int maxContentHeight() {
        int iScreenHeight = UiKit.screenHeight(this);
        if (iScreenHeight <= 0) {
            iScreenHeight = getResources().getDisplayMetrics().heightPixels;
        }
        if (this.land) {
            // 居中对话框：上下各留 16dp，再扣掉头部（约 50dp）和底部按钮（约 58dp）
            int iReserved = UiKit.dp(this, 32.0f + 50.0f + 58.0f);
            return Math.max(UiKit.dp(this, 160.0f), iScreenHeight - iReserved);
        }
        int iReserved = UiKit.dp(this, 16.0f + 46.0f + 72.0f);
        return Math.max(UiKit.dp(this, 200.0f), (int) (iScreenHeight * 0.86f) - iReserved);
    }

    private Drawable iconOf(String str) {
        try {
            return getPackageManager().getApplicationIcon(str);
        } catch (Throwable unused) {
            return null;
        }
    }

    /**
     * 多候选（chooser-view）时目标包名为空：系统侧已经把「默认浏览器」（ROLE_BROWSER
     * 持有者）通过 EXTRA_TARGET_DISPLAY_PKG 带过来了，这里拿它显示图标和真实应用名
     * （如 Via）。否则卡片上是一个空白方块 + 泛称「浏览器」，和实际打开的应用对不上。
     * 只用于显示，targetPkg 仍为空，所以「保存为规则」不出现、也不会把默认浏览器硬记成规则目标。
     */
    private void resolveTargetDisplay() {
        if (this.targetPkg != null && this.targetPkg.length() > 0) {
            this.targetShowPkg = this.targetPkg;
            return;
        }
        try {
            if (this.targetShowPkg != null && this.targetShowPkg.length() > 0) {
                String lbl = label(this.targetShowPkg);
                if (lbl != null && lbl.length() > 0 && !lbl.equals(this.targetShowPkg)) {
                    this.targetLabel = lbl;
                }
            }
        } catch (Throwable unused) {
        }
    }

    /** decision.act 是不是系统选择器（多候选时由框架填进来的 ResolverActivity / ChooserActivity） */
    private boolean isResolverAct() {
        try {
            if (this.targetPkg != null && this.targetPkg.length() > 0) {
                return false;
            }
            String act = this.act == null ? "" : this.act;
            return act.endsWith("ResolverActivity") || act.endsWith("ChooserActivity")
                    || act.contains("intentresolver");
        } catch (Throwable unused) {
            return false;
        }
    }

    private void loadIcons() {
        final String strCaller = this.callerPkg;
        final String strTarget = this.targetShowPkg != null && this.targetShowPkg.length() > 0
                ? this.targetShowPkg : this.targetPkg;
        final boolean zGeneric = strTarget == null || strTarget.length() == 0;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                final Drawable drawableCaller = iconOf(strCaller);
                Drawable targetIcon = iconOf(strTarget);
                if (targetIcon == null && zGeneric) {
                    // 多候选又没有默认应用可显示（例如没有浏览器角色持有者）：
                    // 给通用应用图标占位，别在卡片上留一个空白方块。
                    try {
                        targetIcon = getPackageManager().getDefaultActivityIcon();
                    } catch (Throwable unused) {
                    }
                }
                final Drawable drawableTarget = targetIcon;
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

    // ───────────────────────────── 动效 ─────────────────────────────

    /** 入场：卡片从下往上推，遮罩同步淡入 */
    private void playIn() {
        if (this.leaving) {
            return;
        }
        if (this.land) {
            // 居中对话框：从 90% 放大到 100% 并淡入，比"从屏幕底下滑上来"自然
            this.sheet.setTranslationY(0.0f);
            this.sheet.setAlpha(0.0f);
            this.sheet.setScaleX(0.90f);
            this.sheet.setScaleY(0.90f);
            this.sheet.animate().alpha(1.0f).scaleX(1.0f).scaleY(1.0f)
                    .setDuration(220L).setInterpolator(EASE_OUT).start();
            this.scrim.animate().alpha(1.0f).setDuration(180L).start();
            return;
        }
        int iHeight = this.sheet.getHeight();
        if (iHeight <= 0) {
            this.sheet.setTranslationY(0.0f);
            this.scrim.setAlpha(1.0f);
            return;
        }
        this.sheet.setTranslationY(iHeight + UiKit.dp(this, 16.0f));
        // 遮罩先压到一个中间值再淡入到底：窗口的第一帧画出来时，底下还是用户刚才那个页面
        // （广告落地页往往是白的），从 0 开始淡入就会先露一帧白。先给 0.55 再补到 1，
        // 观感仍是淡入，但第一帧就已经是「压暗的旧页面」，不会闪。
        this.scrim.setAlpha(0.55f);
        this.sheet.animate().translationY(0.0f).setDuration(IN_MS).setInterpolator(EASE_IN).start();
        this.scrim.animate().alpha(1.0f).setDuration(IN_MS - 60).start();
    }

    /** 退场：卡片滑回屏幕下方，遮罩淡出，动画结束才真正 finish */
    private void dismiss() {
        if (this.leaving) {
            return;
        }
        this.leaving = true;
        if (this.land) {
            this.sheet.animate().alpha(0.0f).scaleX(0.92f).scaleY(0.92f)
                    .setDuration(OUT_MS - 40).setInterpolator(EASE_OUT)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            close();
                        }
                    }).start();
            this.scrim.animate().alpha(0.0f).setDuration(OUT_MS - 60).start();
            return;
        }
        int iHeight = this.sheet.getHeight();
        this.sheet.animate()
                .translationY(iHeight > 0 ? iHeight + UiKit.dp(this, 24.0f) : UiKit.dp(this, 480.0f))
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

    // ───────────────────────────── 执行 ─────────────────────────────

    /** 「确定放行 / 确定拦截」：按当前选择执行，开关打开时顺带写规则 */
    private void doConfirm() {
        if (this.leaving) {
            return;
        }
        boolean zAllow = !this.blocked;
        boolean zSave = this.saveToggle != null && this.saveToggle.isChecked();
        if (zSave) {
            if (this.scope == SCOPE_ANY) {
                if (callerUsable()) {
                    RulesRepo.setAllow(this, this.callerPkg, true, zAllow ? "caller" : "deny");
                    toast(zAllow ? "已放行，以后这个应用发起的跳转不再询问"
                            : "已拦截，以后这个应用发起的跳转一律拦截");
                } else {
                    toast(zAllow ? "来源包名未知，本次放行但不记规则" : "来源包名未知，本次拦截但不记规则");
                }
            } else {
                addRule(zAllow);
            }
        } else if (!zAllow) {
            toast("已拦截本次跳转");
        }
        if (zAllow) {
            proceed();
        } else {
            // 用户明确不跳：这条登记过的请求作废，别留到过期前还能被别的路径重放
            discardToken();
            dismiss();
        }
    }

    /** 取消 = 既不跳转也不记规则，直接关掉 */
    private void doCancel() {
        if (this.leaving) {
            return;
        }
        discardToken();
        dismiss();
    }

    /**
     * 作废这次登记（token → 原始请求）。
     *
     * 只在「确定不放行」的路径上调用。放行那一侧不能提前删 —— 真正取出并消费
     * 它的是 system_server 里对 BridgeActivity 那次启动的拦截，时序上晚于这里。
     */
    private void discardToken() {
        try {
            TokenRegistry.discard(this.token);
        } catch (Throwable unused) {
        }
    }

    /**
     * 点空白遮罩关掉时补一句「没打开」。
     *
     * 这一条是最容易手滑的出口：弹层是压暗旧界面盖上来的，上面的列表还看得见，
     * 用户以为还在原来那页，照着刚才图标的位置又点一下 —— 落点正好是卡片上方的
     * 空白遮罩，等于点了「取消」。以前这里什么都不说，界面退回去之后既没打开目标
     * 也没有任何提示，用户只会觉得「刚才那次询问根本没弹」。
     *
     * 用 Application context 发：Activity 的窗口 200ms 后就退场了，跟着 Activity
     * 走的 toast 会被一起收掉。
     */
    private void toastIgnored() {
        try {
            Toast.makeText(getApplicationContext(),
                    "已忽略，没有打开「" + targetName() + "」", Toast.LENGTH_SHORT).show();
        } catch (Throwable unused) {
        }
    }

    /** 来源包名可用（"uid:xxxx" 是拿不到包名时的兜底，写进名单永远不命中） */
    private boolean callerUsable() {
        return this.callerPkg != null && !this.callerPkg.isEmpty() && !this.callerPkg.startsWith("uid:");
    }

    private boolean ruleTargetUsable() {
        return callerUsable() && this.targetPkg != null && !this.targetPkg.isEmpty();
    }

    /** 记住这次的选择：方向跟按钮走，粒度看「规则作用范围」 */
    private void addRule(boolean z) {
        if (!ruleTargetUsable()) {
            // 来源包拿不到时（Binder 里只有一个 uid），写出来的规则永远匹配不上，
            // 用户会以为「点过记住却没生效」。这里直接说清楚。
            toast(z ? "来源包名未知，本次放行但不记规则" : "来源包名未知，本次拦截但不记规则");
            return;
        }
        RulesRepo.addRule(this, this.callerPkg, this.targetPkg, "*", scopeAct(), z);
        toast(z ? "已放行，以后这个跳转不再询问" : "已拦截，以后这个跳转不再询问");
    }

    /** 规则粒度：具体目标页面 or 整个应用 */
    private String scopeAct() {
        if (this.scope == SCOPE_PAGE && this.act != null && this.act.length() > 0) {
            // 小程序那一堆代理页/容器页意义相同，存成一个通配，微信换通道也不会漏
            return com.lyl.nojump.core.Rules.canonicalAct(this.act);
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
        // 增强模式下「应用在自己内部另开一个窗口」：目标和来源是同一个应用，
        // 照直写就成了「酷狗 正在尝试打开 酷狗」，读起来像莫名其妙的自指。
        if ("inner-window".equals(this.reason)) {
            return label(this.targetPkg) + "（新窗口）";
        }
        // 广告 SDK 的激励视频 / 插屏页同样落在宿主自己的包里，写「酷安」会让人
        // 以为是要打开酷安本身。点明是广告页，用户才知道这一下会盖掉当前内容。
        if ("ad-activity".equals(this.reason)) {
            return label(this.targetPkg) + "（广告页）";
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
        } catch (android.content.ActivityNotFoundException anf) {
            // 重放这一跳被系统解析拒绝（例如原 Intent 的限制标志让目标解析为空）：
            // token 已经在重放里消费掉，再用 NEW_TASK 起 Bridge 只会弹出「跳转已失效」，
            // 还会把系统的 ActivityNotFoundException 盖掉。这里直接收尾并说明没打开。
            Log.w(K.TAG, "放行失败：系统没有可打开的目标", anf);
            discardToken();
            toast("没有可打开的应用");
        } catch (Throwable th) {
            Log.w(K.TAG, "放行首次失败，改用 NEW_TASK 重试", th);
            try {
                Intent intent2 = new Intent(intent);
                intent2.addFlags(402653184);
                startActivity(intent2);
            } catch (Throwable th2) {
                Log.e(K.TAG, "放行失败", th2);
                // 两次都没发出去：这条请求永远不会被消费，直接作废，别留在表里
                discardToken();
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
            this.oneShot = intent.getBooleanExtra(K.EXTRA_ONESHOT, false);
            this.reason = safe(intent.getStringExtra(K.EXTRA_REASON));
            this.uriForScheme = safe(intent.getStringExtra(K.EXTRA_URI));
            this.targetShowPkg = safe(intent.getStringExtra(K.EXTRA_TARGET_DISPLAY_PKG));
            long j = intent.getLongExtra(K.EXTRA_T0, 0L);
            resolveTargetDisplay();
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
            this.sheet.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    try {
                        ConfirmActivity.this.sheet.getViewTreeObserver().removeOnPreDrawListener(this);
                    } catch (Throwable unused) {
                    }
                    playIn();
                    return true;
                }
            });
            loadIcons();
        } catch (Throwable th) {
            Log.e(K.TAG, "ConfirmActivity 初始化失败", th);
            finish();
        }
    }
}
