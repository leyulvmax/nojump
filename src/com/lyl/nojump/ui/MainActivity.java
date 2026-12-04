package com.lyl.nojump.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.lyl.nojump.core.HookStatus;
import com.lyl.nojump.core.Rules;
import com.lyl.nojump.core.UpdateChecker;
import com.lyl.nojump.data.LiveSync;
import com.lyl.nojump.data.RuleFile;
import com.lyl.nojump.data.RulesRepo;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 主界面。排版参照 HyperExtreme：顶部大标题 + 状态卡，下面按「分组标题 + 大圆角卡片」
 * 一节一节往下堆，每行是「图标 / 标题+副标题 / 右侧开关或箭头」。
 *
 * 底栏是四条目的浮动胶囊（主页 / 功能 / 设置 / 关于），选中项用浅灰胶囊托住图标和文字。
 * 四个页面各带一个 ScrollView，一次建好只切可见性，滚动位置和控件引用都不会丢。
 */
public class MainActivity extends Activity {
    private static final int TAB_HOME = 0;
    private static final int TAB_FUNC = 1;
    private static final int TAB_SET = 2;
    private static final int TAB_ABOUT = 3;
    private static final String[] TAB_LABELS = {"主页", "功能", "设置", "关于"};
    private static final int[] TAB_ICONS = {Glyph.HOME, Glyph.SLIDERS, Glyph.HEX, Glyph.INFO};
    /** 规则文件选择器：都用 SAF，不碰存储权限，也不用管各家 ROM 的分区差异 */
    private static final int REQ_EXPORT = 0x51;
    private static final int REQ_IMPORT = 0x52;

    /** 捐赠链接：填好之后「打开爱发电 / 打开 Ko-fi」才会跳转 */
    private static final String DONATE_AFDIAN = "https://afdian.com/a/leyulv";
    private static final String DONATE_KOFI = "";
    /** 收款二维码：放进 assets/donate_qr.png 就会自动显示 */
    private static final String DONATE_QR_ASSET = "donate_qr.png";

    private Toggle enableSwitch;
    private Toggle keepLogSwitch;
    private Toggle logOnlySwitch;
    private Toggle wakepathSwitch;
    private Toggle sysAppSwitch;
    private Toggle paySwitch;
    private Toggle extrasSwitch;
    private LinearLayout logBox;
    private boolean logExpanded = true;
    private Rules rules;
    private LinearLayout rulesBox;
    private LinearLayout statusBox;
    private TextView allowSub;
    private TextView denySub;
    private TextView ruleCountView;

    private final LinearLayout[] pages = new LinearLayout[4];
    private final ScrollView[] scrolls = new ScrollView[4];
    private final LinearLayout[] tabItems = new LinearLayout[4];
    private final Glyph[] tabGlyphs = new Glyph[4];
    private final TextView[] tabTexts = new TextView[4];
    private LinearLayout bar;
    private FrameLayout root;
    private int tab = TAB_HOME;
    private int animGen;
    /** 首次进入的 onResume 紧跟在 onCreate 之后，数据刚拉过，不必再来一次 */
    private boolean firstResume;
    /** 捐赠页：整页从右侧滑上来，盖住底栏 */
    private ScrollView donateScroll;
    private boolean donateOpen;
    private int insetTop;
    private int insetBottom;
    /** 关于页「检查更新」的副标题，检查结果回来后就地改，不整页重建 */
    private TextView updateSub;
    private boolean updateBusy;
    /** 本次打开已经弹过更新卡片：缓存先弹一次、联网回来又查到同一个版本时不要再弹 */
    private boolean updatePrompted;
    /** 上一次是真正离开了 App（onStop），不是被确认框盖了一下 */
    private boolean leftApp;
    /**
     * 下一次回到前台不要弹更新卡片。
     *
     * 这些场景都算「用户没打算打开 App，只是回来」：确认框关掉、跳浏览器看发行页、
     * 系统文件选择器选完文件。少了这个标记，每次点完确认框都会糊一张更新卡片上来。
     */
    static boolean suppressNextResume;

    /**
     * 上一次销毁是旋转 / 分屏这种配置变化。重建之后不算「打开软件」，
     * 不然转个屏幕就又把更新卡片弹一遍。
     */
    private static boolean configRecreated;
    private boolean skipOpenCheck;

    /** 名单弹层里的临时勾选，点「保存」才提交 */
    private final Set<String> pending = new HashSet<String>();

    // ---------------------------------------------------------------- 组件

    /** 卡片容器：24dp 圆角 + 渐变 */
    private LinearLayout cardBox() {
        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.setBackground(UiKit.card(this));
        return linearLayoutColumn;
    }

    private Toggle addSwitch(LinearLayout linearLayout, int i, String str, String str2, boolean z, final Toggle.Listener listener) {
        Toggle toggle = new Toggle(this);
        toggle.setChecked(z, false);
        toggle.setOnChangeListener(listener);
        linearLayout.addView(UiKit.settingRow(this, i, false, str, str2, toggle));
        return toggle;
    }

    /** 可点的名单行：左侧图标，中间文字（副标题可更新），右侧箭头 */
    private LinearLayout navCard(LinearLayout linearLayout, int i, int i2, String str, String str2, View.OnClickListener onClickListener) {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setMinimumHeight(UiKit.dp(this, 68.0f));
        linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 12.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 12.0f));
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 0.0f, 0), UiKit.alpha(UiKit.INK, 0.06f)));
        linearLayoutRow.addView(UiKit.badge(this, i, i2, UiKit.mix(UiKit.CARD, i2, 0.14f)));
        linearLayoutRow.addView(UiKit.gap(this, 14.0f));
        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.addView(UiKit.text(this, str, 15.0f, UiKit.INK, true));
        TextView textView = UiKit.text(this, str2, 11.5f, UiKit.INK3, false);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
        layoutParams.topMargin = UiKit.dp(this, 3.0f);
        linearLayoutColumn.addView(textView, layoutParams);
        linearLayoutRow.addView(linearLayoutColumn, new LinearLayout.LayoutParams(0, -2, 1.0f));
        if (str2 != null) {
            if (i == Glyph.CHECK) {
                this.allowSub = textView;
            } else if (i == Glyph.BAN) {
                this.denySub = textView;
            }
        }
        linearLayoutRow.addView(UiKit.chevron(this));
        linearLayoutRow.setOnClickListener(onClickListener);
        linearLayout.addView(linearLayoutRow);
        return linearLayoutRow;
    }

    /** 页面头部：大标题（可选右侧按钮）+ 一句说明 */
    private void header(LinearLayout linearLayout, String str, String str2, View view) {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setGravity(16);
        linearLayoutRow.addView(UiKit.title(this, str), new LinearLayout.LayoutParams(0, -2, 1.0f));
        if (view != null) {
            linearLayoutRow.addView(view, new LinearLayout.LayoutParams(UiKit.dp(this, 40.0f), UiKit.dp(this, 40.0f)));
        }
        linearLayout.addView(linearLayoutRow);
        if (str2 == null || str2.isEmpty()) {
            linearLayout.addView(UiKit.spacer(this, 16.0f));
            return;
        }
        linearLayout.addView(UiKit.spacer(this, 7.0f));
        linearLayout.addView(UiKit.text(this, str2, 12.5f, UiKit.INK3, false));
        linearLayout.addView(UiKit.spacer(this, 16.0f));
    }

    /** 右上角圆形图标按钮 */
    private FrameLayout iconButton(int i) {
        FrameLayout frameLayout = new FrameLayout(this);
        frameLayout.setBackground(UiKit.ripple(UiKit.tonal(this, 20.0f, 0), UiKit.alpha(UiKit.INK, 0.06f)));
        Glyph glyph = new Glyph(this, i, UiKit.INK2);
        int iDp = UiKit.dp(this, 19.0f);
        frameLayout.addView(glyph, new FrameLayout.LayoutParams(iDp, iDp, 17));
        return frameLayout;
    }

    /** 关于页的键值行 */
    private LinearLayout infoRow(String str, String str2) {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 14.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 14.0f));
        linearLayoutRow.addView(UiKit.text(this, str, 14.0f, UiKit.INK, false), new LinearLayout.LayoutParams(0, -2, 1.0f));
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
        layoutParams.leftMargin = UiKit.dp(this, 12.0f);
        linearLayoutRow.addView(UiKit.value(this, str2), layoutParams);
        return linearLayoutRow;
    }

    /** 上下堆叠的键值块（参考应用设备信息卡的样式：粗标题 + 灰值，无分隔线） */
    private LinearLayout infoBlock(String str, String str2) {
        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 13.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 13.0f));
        linearLayoutColumn.addView(UiKit.text(this, str, 15.0f, UiKit.INK, true));
        TextView textView = UiKit.text(this, str2, 12.5f, UiKit.INK3, false);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
        layoutParams.topMargin = UiKit.dp(this, 3.0f);
        linearLayoutColumn.addView(textView, layoutParams);
        return linearLayoutColumn;
    }

    /** 关于页的「检查更新」行：副标题随检查结果就地变化 */
    private LinearLayout updateRow() {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setMinimumHeight(UiKit.dp(this, 68.0f));
        linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 12.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 12.0f));
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 0.0f, 0), UiKit.alpha(UiKit.INK, 0.06f)));
        linearLayoutRow.addView(UiKit.badge(this, Glyph.REFRESH, UiKit.OK, UiKit.mix(UiKit.CARD, UiKit.OK, 0.14f)));
        linearLayoutRow.addView(UiKit.gap(this, 14.0f));
        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.addView(UiKit.text(this, "检查更新", 15.0f, UiKit.INK, true));
        this.updateSub = UiKit.text(this, updateSubtitle(), 11.5f, UiKit.INK3, false);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
        layoutParams.topMargin = UiKit.dp(this, 3.0f);
        linearLayoutColumn.addView(this.updateSub, layoutParams);
        linearLayoutRow.addView(linearLayoutColumn, new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutRow.addView(UiKit.chevron(this));
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                // 已知有新版就直接去下载页，省一次点击
                if (UpdateChecker.hasCachedUpdate(MainActivity.this)) {
                    String str = UpdateChecker.cachedUrl(MainActivity.this);
                    if (str != null && str.length() > 0 && openUrl(str)) {
                        return;
                    }
                }
                checkUpdate(true);
            }
        });
        return linearLayoutRow;
    }

    private boolean openUrl(String str) {
        try {
            // 去浏览器看一眼发行页，回来别再拿更新卡片糊人
            suppressNextResume = true;
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(str)));
            return true;
        } catch (Throwable unused) {
            return false;
        }
    }

    private String updateSubtitle() {
        int iLatest = UpdateChecker.cachedLatestCode(this);
        if (iLatest > 0 && iLatest > UpdateChecker.myVersionCode(this)) {
            String str = UpdateChecker.cachedLatestName(this);
            return "发现 v" + (str.length() > 0 ? str : String.valueOf(iLatest)) + "，点此查看";
        }
        if (UpdateChecker.lastChecked(this) > 0) {
            return "已是最新 · v" + versionName();
        }
        return "当前 v" + versionName();
    }

    private void setUpdateSub(String str) {
        if (this.updateSub != null) {
            this.updateSub.setText(str);
        }
    }

    /** manual = 用户主动点的：要显示「正在检查」和失败原因；自动检查失败就静默 */
    private void checkUpdate(final boolean manual) {
        if (this.updateBusy) {
            return;
        }
        this.updateBusy = true;
        if (manual) {
            setUpdateSub("正在检查…");
        }
        UpdateChecker.check(this, new UpdateChecker.Callback() {
            @Override
            public void onResult(final UpdateChecker.Result result) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        MainActivity.this.updateBusy = false;
                        if (!result.ok) {
                            setUpdateSub(manual ? "检查失败：" + result.error : updateSubtitle());
                            return;
                        }
                        if (result.hasUpdate) {
                            String str = result.latestName.length() > 0
                                    ? result.latestName : String.valueOf(result.latestCode);
                            setUpdateSub("发现 v" + str + "，点此查看");
                            if (manual && result.url.length() > 0) {
                                openUrl(result.url);
                            }
                        } else {
                            setUpdateSub("已是最新 · v" + versionName());
                        }
                    }
                });
            }
        });
    }

    /**
     * 打开 App 就自检：联网查一次，有新版本就弹卡片。
     * 不拿「上次查到的结果」提前弹 —— 缓存可能是升级前的旧结论，
     * 先糊一张 1.8.2 出来、联网又发现其实已经是最新，反而更怪。请求本身不到 1 KB。
     */
    private void autoCheckUpdate() {
        this.updatePrompted = false;
        UpdateChecker.checkOnOpen(this, new UpdateChecker.Callback() {
            @Override
            public void onResult(final UpdateChecker.Result result) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!result.ok) {
                            return;
                        }
                        setUpdateSub(updateSubtitle());
                        if (result.hasUpdate) {
                            promptUpdate(result.latestCode, result.latestName, result.note,
                                    result.url, result.urlAlt);
                        }
                    }
                });
            }
        });
    }

    /**
     * 发现新版后弹出的卡片。
     *
     * 每次打开 App 都会问一次（点「稍后」不记账）；同一次打开里只问一次，
     * 免得缓存弹一张、联网回来又弹一张。
     */
    private void promptUpdate(final int code, String name, String note, final String url,
                              final String urlAlt) {
        if (this.updatePrompted || isFinishing()) {
            return;
        }
        this.updatePrompted = true;
        String version = name == null || name.isEmpty() ? String.valueOf(code) : name;

        LinearLayout column = UiKit.column(this);
        LinearLayout.LayoutParams boxParams = new LinearLayout.LayoutParams(-1, -2);
        boxParams.leftMargin = UiKit.dp(this, 18.0f);
        boxParams.rightMargin = UiKit.dp(this, 18.0f);
        column.addView(updateNoteCard(note), boxParams);
        // GitHub 在国内经常打不开：备用下载不放按钮行（只有两个位置），
        // 做成卡片下面的一行小字，够用又不抢主按钮的注意力
        if (urlAlt != null && urlAlt.length() > 0) {
            TextView alt = UiKit.text(this, "GitHub 打不开？走备用下载页", 11.5f, UiKit.INK3, false);
            alt.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 4.0f),
                    UiKit.dp(this, 18.0f), UiKit.dp(this, 4.0f));
            alt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (!openUrl(urlAlt)) {
                        toast("打不开备用下载页");
                    }
                }
            });
            column.addView(alt, new LinearLayout.LayoutParams(-1, -2));
        }

        Sheet sheet = Sheet.make(this, "发现新版本 v" + version,
                "当前 v" + versionName() + " · 覆盖安装即可，规则和名单都不会丢");
        sheet.content(column);
        sheet.buttons("稍后", null, "立即更新", new Runnable() {
            @Override
            public void run() {
                if (!openUrl(url)) {
                    toast("打不开下载页，可在关于页手动检查");
                }
            }
        });
        sheet.cancelable(true);
        try {
            sheet.show();
        } catch (Throwable unused) {
            // 页面已经销毁 / 窗口 token 失效（比如正好在切后台）：更新提示失败就算了，不值得崩
        }
    }

    /** update.json 的 note 是「；」分隔的一行，拆成条目比一整段好读 */
    private LinearLayout updateNoteCard(String note) {
        LinearLayout card = cardBox();
        boolean empty = true;
        if (note != null) {
            for (String raw : note.split("[;；]")) {
                String line = raw.trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (!empty) {
                    card.addView(UiKit.divider(this, 18.0f));
                }
                TextView text = UiKit.text(this, line, 12.5f, UiKit.INK2, false);
                text.setPadding(UiKit.dp(this, 16.0f), UiKit.dp(this, 12.0f),
                        UiKit.dp(this, 16.0f), UiKit.dp(this, 12.0f));
                card.addView(text);
                empty = false;
            }
        }
        if (empty) {
            TextView text = UiKit.text(this, "更新内容见发行页", 12.5f, UiKit.INK3, false);
            text.setPadding(UiKit.dp(this, 16.0f), UiKit.dp(this, 12.0f),
                    UiKit.dp(this, 16.0f), UiKit.dp(this, 12.0f));
            card.addView(text);
        }
        return card;
    }

    private View hintCard(String str) {
        LinearLayout linearLayoutCard = cardBox();
        linearLayoutCard.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 16.0f));
        linearLayoutCard.addView(UiKit.text(this, str, 12.5f, UiKit.INK3, false));
        return linearLayoutCard;
    }

    // ---------------------------------------------------------------- 骨架

    private View build() {
        FrameLayout frameLayout = new FrameLayout(this);
        frameLayout.setBackgroundColor(UiKit.BG);
        frameLayout.setClipChildren(false);
        this.root = frameLayout;

        for (int i = 0; i < 4; i++) {
            ScrollView scrollView = new ScrollView(this);
            scrollView.setFillViewport(false);
            scrollView.setVerticalScrollBarEnabled(false);
            LinearLayout linearLayoutColumn = UiKit.column(this);
            scrollView.addView(linearLayoutColumn, new FrameLayout.LayoutParams(-1, -2));
            frameLayout.addView(scrollView, new FrameLayout.LayoutParams(-1, -1));
            scrollView.setVisibility(i == TAB_HOME ? 0 : 8);
            this.scrolls[i] = scrollView;
            this.pages[i] = linearLayoutColumn;
        }

        homePage();
        funcPage();
        settingsPage();
        aboutPage();

        this.bar = buildBar();
        FrameLayout.LayoutParams layoutParamsBar = new FrameLayout.LayoutParams(-1, -2, 80);
        frameLayout.addView(this.bar, layoutParamsBar);

        frameLayout.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets windowInsets) {
                int i = 0;
                int i2 = 0;
                try {
                    i = windowInsets.getInsets(WindowInsets.Type.statusBars()).top;
                    i2 = windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                } catch (Throwable unused) {
                    i = windowInsets.getSystemWindowInsetTop();
                    i2 = windowInsets.getSystemWindowInsetBottom();
                }
                for (int k = 0; k < 4; k++) {
                    pages[k].setPadding(UiKit.dp(MainActivity.this, 18.0f), i + UiKit.dp(MainActivity.this, 14.0f),
                            UiKit.dp(MainActivity.this, 18.0f), UiKit.dp(MainActivity.this, 78.0f) + i2);
                }
                MainActivity.this.insetTop = i;
                MainActivity.this.insetBottom = i2;
                if (MainActivity.this.donateScroll != null) {
                    MainActivity.this.donateScroll.setPadding(0, i, 0, i2);
                }
                setBarBottomMargin(i2);
                return windowInsets;
            }
        });
        frameLayout.requestApplyInsets();
        return frameLayout;
    }

    private void setBarBottomMargin(int i) {
        try {
            FrameLayout.LayoutParams layoutParams = (FrameLayout.LayoutParams) this.bar.getLayoutParams();
            layoutParams.bottomMargin = i;
            this.bar.setLayoutParams(layoutParams);
        } catch (Throwable unused) {
        }
    }

    /** 主页：注入状态 + 设备信息 + 捐赠入口（拦截与名单已移到「功能」页） */
    private void homePage() {
        LinearLayout linearLayout = this.pages[TAB_HOME];
        FrameLayout frameLayoutRefresh = iconButton(Glyph.REFRESH);
        frameLayoutRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                // 以前这里只重读本地镜像，系统侧新写的记录还在 /data/system 下没跟过来，
                // 点了「刷新」也看不到新记录。现在走一次真正的对账。
                MainActivity.this.pullNow(true);
                toast("已刷新");
            }
        });
        header(linearLayout, "主页", "跨应用跳转先经你确认；拦截开关、名单和记录都在「功能」页。", frameLayoutRefresh);

        this.statusBox = UiKit.column(this);
        linearLayout.addView(this.statusBox);

        linearLayout.addView(UiKit.spacer(this, 18.0f));
        LinearLayout linearLayoutCard = cardBox();
        linearLayoutCard.addView(infoBlock("设备名称", deviceName()));
        linearLayoutCard.addView(infoBlock("设备型号", safe(Build.MODEL)));
        linearLayoutCard.addView(infoBlock("系统版本", safe(Build.DISPLAY)));
        linearLayoutCard.addView(infoBlock("Android 版本", "Android " + safe(Build.VERSION.RELEASE) + "（SDK " + Build.VERSION.SDK_INT + "）"));
        linearLayout.addView(linearLayoutCard);

        linearLayout.addView(UiKit.spacer(this, 14.0f));
        LinearLayout linearLayoutCard2 = cardBox();
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setMinimumHeight(UiKit.dp(this, 72.0f));
        linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 13.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 13.0f));
        FrameLayout frameLayoutHeart = new FrameLayout(this);
        frameLayoutHeart.setBackground(UiKit.tonal(this, 12.0f, UiKit.mix(UiKit.CARD, UiKit.DANGER, 0.12f)));
        int iDp = UiKit.dp(this, 19.0f);
        frameLayoutHeart.addView(new Glyph(this, Glyph.HEART, UiKit.DANGER), new FrameLayout.LayoutParams(iDp, iDp, 17));
        linearLayoutRow.addView(frameLayoutHeart, new LinearLayout.LayoutParams(UiKit.dp(this, 36.0f), UiKit.dp(this, 36.0f)));
        linearLayoutRow.addView(UiKit.gap(this, 14.0f));
        linearLayoutRow.addView(UiKit.texts(this, "捐赠支持", "模块是免费的，觉得好用可以支持一下"), new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutRow.addView(UiKit.chevron(this));
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 0.0f, 0), UiKit.alpha(UiKit.INK, 0.06f)));
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openDonate();
            }
        });
        linearLayoutCard2.addView(linearLayoutRow);
        linearLayout.addView(linearLayoutCard2);
    }

    /** 功能页：拦截开关 + 名单 + 规则 + 记录 */
    private void funcPage() {
        LinearLayout linearLayout = this.pages[TAB_FUNC];
        header(linearLayout, "功能", "拦截开关、名单、规则和每一次拦截记录。", null);

        linearLayout.addView(UiKit.section(this, "拦截"));
        LinearLayout linearLayoutCard = cardBox();
        this.enableSwitch = addSwitch(linearLayoutCard, Glyph.SHIELD, "启用拦截", "关闭后立即放行，不再询问", this.rules.enabled, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                RulesRepo.setFlags(MainActivity.this, z, MainActivity.this.rules.logOnly, MainActivity.this.rules.keepLog);
                MainActivity.this.rules.enabled = z;
            }
        });
        linearLayoutCard.addView(UiKit.divider(this, 18.0f));
        this.logOnlySwitch = addSwitch(linearLayoutCard, Glyph.EYE, "仅记录，不拦截", "只写日志、不改道，用于观察真实跳转", this.rules.logOnly, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                RulesRepo.setFlags(MainActivity.this, MainActivity.this.rules.enabled, z, MainActivity.this.rules.keepLog);
                MainActivity.this.rules.logOnly = z;
            }
        });
        linearLayoutCard.addView(UiKit.divider(this, 18.0f));
        // 系统那道「XXX 想要打开 XXX」和我们的确认框是两套：不移除的话，用户点完我们的「确定」
        // 之后系统还会再问一次，看起来就像没生效。默认打开，让判定只由我们做一次。
        this.wakepathSwitch = addSwitch(linearLayoutCard, Glyph.SEAL, "移除系统跳转弹窗", "不再显示「XXX 想要打开 XXX」", this.rules.bypassWakepath, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                RulesRepo.setBypassWakepath(MainActivity.this, z);
                MainActivity.this.rules.bypassWakepath = z;
            }
        });
        linearLayout.addView(linearLayoutCard);

        linearLayout.addView(UiKit.section(this, "名单"));
        LinearLayout linearLayoutCard2 = cardBox();
        navCard(linearLayoutCard2, Glyph.CHECK, UiKit.OK, "放行名单", "这些应用发起跳转时不弹确认", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showAllowList();
            }
        });
        linearLayoutCard2.addView(UiKit.divider(this, 68.0f));
        navCard(linearLayoutCard2, Glyph.BAN, UiKit.DANGER, "黑名单", "这些应用不许跳到任何其他应用，也不弹确认", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showDenyList();
            }
        });
        linearLayout.addView(linearLayoutCard2);

        LinearLayout linearLayoutSectionRow = UiKit.row(this);
        TextView textViewSection = UiKit.section(this, "规则");
        this.ruleCountView = UiKit.text(this, "", 11.5f, UiKit.INK3, false);
        LinearLayout.LayoutParams layoutParamsSection = new LinearLayout.LayoutParams(-2, -2);
        layoutParamsSection.bottomMargin = UiKit.dp(this, 8.0f);
        layoutParamsSection.rightMargin = UiKit.dp(this, 6.0f);
        linearLayoutSectionRow.addView(textViewSection, new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutSectionRow.addView(this.ruleCountView, layoutParamsSection);
        LinearLayout.LayoutParams layoutParamsRow = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsRow.topMargin = UiKit.dp(this, 8.0f);
        linearLayout.addView(linearLayoutSectionRow, layoutParamsRow);
        LinearLayout linearLayoutColumn = UiKit.column(this);
        this.rulesBox = linearLayoutColumn;
        linearLayout.addView(linearLayoutColumn);

        LinearLayout linearLayoutSectionRow2 = UiKit.row(this);
        linearLayoutSectionRow2.addView(UiKit.section(this, "最近记录"), new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView textViewClear = UiKit.text(this, "清空", 11.5f, UiKit.ACCENT_INK, true);
        textViewClear.setPadding(UiKit.dp(this, 8.0f), 0, UiKit.dp(this, 6.0f), UiKit.dp(this, 8.0f));
        textViewClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                RulesRepo.clearLog(MainActivity.this);
                toast("已清空");
                refresh();
            }
        });
        linearLayoutSectionRow2.addView(textViewClear);
        LinearLayout.LayoutParams layoutParamsRow2 = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsRow2.topMargin = UiKit.dp(this, 22.0f);
        layoutParamsRow2.bottomMargin = UiKit.dp(this, 8.0f);
        linearLayout.addView(linearLayoutSectionRow2, layoutParamsRow2);
        LinearLayout linearLayoutColumn2 = UiKit.column(this);
        this.logBox = linearLayoutColumn2;
        linearLayout.addView(linearLayoutColumn2);
    }

    /** 设置页：记录与例外 */
    private void settingsPage() {
        LinearLayout linearLayout = this.pages[TAB_SET];
        header(linearLayout, "设置", "记录写什么、哪些跳转不必问。", null);

        linearLayout.addView(UiKit.section(this, "记录"));
        LinearLayout linearLayoutCard = cardBox();
        this.keepLogSwitch = addSwitch(linearLayoutCard, Glyph.LIST, "记录拦截日志", "关闭后不再产生新的拦截记录", this.rules.keepLog, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                RulesRepo.setFlags(MainActivity.this, MainActivity.this.rules.enabled, MainActivity.this.rules.logOnly, z);
                MainActivity.this.rules.keepLog = z;
                MainActivity.this.refresh();
            }
        });
        linearLayoutCard.addView(UiKit.divider(this, 18.0f));
        this.extrasSwitch = addSwitch(linearLayoutCard, Glyph.PAGE, "记录 extras（更慢）", "把 Intent 携带的参数名也记进日志，分享类跳转会变慢", this.rules.logExtras, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                MainActivity.this.rules.logExtras = z;
                RulesRepo.setLogExtras(MainActivity.this, z);
            }
        });
        linearLayout.addView(linearLayoutCard);

        linearLayout.addView(UiKit.section(this, "例外"));
        LinearLayout linearLayoutCard2 = cardBox();
        this.sysAppSwitch = addSwitch(linearLayoutCard2, Glyph.DEVICE, "系统应用自动放行", "关掉之后，系统应用之间的跳转也要问", this.rules.allowSystemApps, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                MainActivity.this.rules.allowSystemApps = z;
                RulesRepo.setAllowFlags(MainActivity.this, z, MainActivity.this.rules.allowPayment);
            }
        });
        linearLayoutCard2.addView(UiKit.divider(this, 18.0f));
        this.paySwitch = addSwitch(linearLayoutCard2, Glyph.BOLT, "支付应用免确认", "微信 / 支付宝支付往返直接放行，避免付款被打断", this.rules.allowPayment, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                MainActivity.this.rules.allowPayment = z;
                RulesRepo.setAllowFlags(MainActivity.this, MainActivity.this.rules.allowSystemApps, z);
            }
        });
        linearLayout.addView(linearLayoutCard2);

        linearLayout.addView(UiKit.section(this, "规则备份"));
        LinearLayout linearLayoutCard3 = cardBox();
        navCard(linearLayoutCard3, Glyph.EXPORT, UiKit.ACCENT, "导出规则", "把规则和名单存成一个 JSON 文件", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                exportRules();
            }
        });
        linearLayoutCard3.addView(UiKit.divider(this, 68.0f));
        navCard(linearLayoutCard3, Glyph.IMPORT, UiKit.OK, "导入规则", "从文件合并进来，不覆盖已有条目", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                importRules();
            }
        });
        linearLayout.addView(linearLayoutCard3);

        linearLayout.addView(UiKit.spacer(this, 18.0f));
        linearLayout.addView(hintCard("规则按「来源 / 目标 / 页面」三级匹配，黑名单优先级最高：名单里的应用发起的任何跳转都会被直接拦掉。"));
    }

    // ---------------------------------------------------------------- 规则备份

    /** 导出：交给系统文件选择器挑位置，App 自己不碰存储权限 */
    private void exportRules() {
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, RuleFile.fileName());
            suppressNextResume = true;
            startActivityForResult(intent, REQ_EXPORT);
        } catch (Throwable th) {
            toast("没有可用的文件选择器");
        }
    }

    /** 导入：类型放开成任意，各家文件管理器对 .json 的 MIME 认定不一致，锁死会选不中 */
    private void importRules() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            suppressNextResume = true;
            startActivityForResult(intent, REQ_IMPORT);
        } catch (Throwable th) {
            toast("没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_EXPORT) {
            writeRuleFile(uri);
        } else if (requestCode == REQ_IMPORT) {
            readRuleFile(uri);
        }
    }

    private void writeRuleFile(Uri uri) {
        String text = RuleFile.exportText(this);
        if (text == null || text.length() < 3) {
            toast("导出失败");
            return;
        }
        try {
            OutputStream out = getContentResolver().openOutputStream(uri, "wt");
            if (out == null) {
                toast("写入失败");
                return;
            }
            try {
                out.write(text.getBytes("UTF-8"));
                out.flush();
            } finally {
                out.close();
            }
            toast("已导出 " + this.rules.rules.size() + " 条规则");
        } catch (Throwable th) {
            toast("写入失败：" + th.getMessage());
        }
    }

    private void readRuleFile(Uri uri) {
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            int[] result = RuleFile.importText(this, RuleFile.readAll(in));
            this.rules = RulesRepo.load(this);
            refresh();
            if (result[0] == 0 && result[1] == 0) {
                toast("没有新内容，这些规则本机都已经有了");
            } else {
                toast("已导入 " + result[0] + " 条规则、"
                        + result[1] + " 个名单条目，现有 " + result[2] + " 条规则");
            }
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            toast(message == null || message.isEmpty() ? "导入失败" : message);
        } catch (Throwable th) {
            toast("读取失败：" + th.getMessage());
        }
    }

    /** 关于页：版本与署名 */
    private void aboutPage() {
        LinearLayout linearLayout = this.pages[TAB_ABOUT];
        header(linearLayout, "关于", "在系统框架里拦下跨应用跳转，先问过你再放行。", null);

        linearLayout.addView(UiKit.section(this, "信息"));
        LinearLayout linearLayoutCard = cardBox();
        linearLayoutCard.addView(infoRow("版本", "v" + versionName()));
        linearLayoutCard.addView(UiKit.divider(this, 18.0f));
        linearLayoutCard.addView(updateRow());
        linearLayoutCard.addView(UiKit.divider(this, 18.0f));
        linearLayoutCard.addView(infoRow("作者", "乐于吕Max"));
        linearLayoutCard.addView(UiKit.divider(this, 18.0f));
        linearLayoutCard.addView(infoRow("注入方式", "LSPosed · 系统框架"));
        linearLayoutCard.addView(UiKit.divider(this, 18.0f));
        linearLayoutCard.addView(infoRow("包名", getPackageName()));
        linearLayout.addView(linearLayoutCard);

        linearLayout.addView(UiKit.section(this, "作用范围"));
        LinearLayout linearLayoutCard2 = cardBox();
        linearLayoutCard2.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 16.0f));
        linearLayoutCard2.addView(UiKit.text(this, "在 LSPosed 里启用本模块，作用域勾选「系统框架」，然后重启手机。装好之后不需要再进这里，拦截在后台生效。", 12.5f, UiKit.INK2, false));
        linearLayout.addView(linearLayoutCard2);

        linearLayout.addView(UiKit.spacer(this, 26.0f));
        TextView textViewText2 = UiKit.text(this, "酷安：乐于吕Max", 11.5f, UiKit.INK3, false);
        textViewText2.setGravity(17);
        linearLayout.addView(textViewText2);
        linearLayout.addView(UiKit.spacer(this, 4.0f));
        TextView textViewText3 = UiKit.text(this, "v" + versionName() + " · 复刻增强版", 11.0f, UiKit.alpha(UiKit.INK3, 0.75f), false);
        textViewText3.setGravity(17);
        linearLayout.addView(textViewText3);
    }

    // ---------------------------------------------------------------- 底栏

    /** 底栏：贴底的扁平条（参考应用的样子），选中项图标与文字转为主文字色 */
    private LinearLayout buildBar() {
        LinearLayout linearLayout = UiKit.row(this);
        linearLayout.setGravity(16);
        linearLayout.setPadding(UiKit.dp(this, 6.0f), UiKit.dp(this, 7.0f), UiKit.dp(this, 6.0f), UiKit.dp(this, 9.0f));
        linearLayout.setBackground(UiKit.stroke(this, 0.0f, UiKit.CARD, UiKit.LINE_SOFT));
        for (int i = 0; i < 4; i++) {
            LinearLayout linearLayoutColumn = UiKit.column(this);
            linearLayoutColumn.setGravity(17);
            linearLayoutColumn.setPadding(0, UiKit.dp(this, 3.0f), 0, UiKit.dp(this, 3.0f));
            Glyph glyph = new Glyph(this, TAB_ICONS[i], UiKit.INK3);
            linearLayoutColumn.addView(glyph, new LinearLayout.LayoutParams(UiKit.dp(this, 23.0f), UiKit.dp(this, 23.0f)));
            TextView textView = UiKit.text(this, TAB_LABELS[i], 11.0f, UiKit.INK3, false);
            LinearLayout.LayoutParams layoutParamsText = new LinearLayout.LayoutParams(-2, -2);
            layoutParamsText.topMargin = UiKit.dp(this, 4.0f);
            linearLayoutColumn.addView(textView, layoutParamsText);
            final int i2 = i;
            linearLayoutColumn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    selectTab(i2);
                }
            });
            linearLayout.addView(linearLayoutColumn, new LinearLayout.LayoutParams(0, -2, 1.0f));
            this.tabItems[i] = linearLayoutColumn;
            this.tabGlyphs[i] = glyph;
            this.tabTexts[i] = textView;
        }
        selectTab(TAB_HOME);
        return linearLayout;
    }

    private void selectTab(int i) {
        int from = this.tab;
        this.tab = i;
        if (this.donateOpen) {
            closeDonate(false);
        }
        for (int k = 0; k < 4; k++) {
            boolean z = k == i;
            if (this.tabItems[k] == null) {
                continue;
            }
            this.tabGlyphs[k].setColor(z ? UiKit.INK : UiKit.INK3);
            this.tabTexts[k].setTextColor(z ? UiKit.INK : UiKit.INK3);
            this.tabTexts[k].setTypeface(Typeface.create(z ? "sans-serif-medium" : "sans-serif", 0));
        }
        slideTo(from, i);
    }

    /**
     * 页面切换的平移过渡：新页从点击方向的侧面滑入，旧页反向退一小段并淡出。
     * 首次布局前（宽度还是 0）直接切可见性，避免闪一下。
     */
    private void slideTo(int from, int to) {
        if (from == to || this.scrolls[to] == null) {
            return;
        }
        final View in = this.scrolls[to];
        final View out = this.scrolls[from];
        // 目标页此刻是 GONE，自身宽度还是 0，位移量取根容器宽度
        int w = this.root != null ? this.root.getWidth() : 0;

        if (w <= 0) {
            for (int k = 0; k < 4; k++) {
                if (this.scrolls[k] != null) {
                    this.scrolls[k].setVisibility(k == to ? 0 : 8);
                    this.scrolls[k].setTranslationX(0.0f);
                    this.scrolls[k].setAlpha(1.0f);
                }
            }
            return;
        }

        final int dir = to > from ? 1 : -1;
        // 每次切换都推进代号，上一轮遗留的「滑完隐藏」回调自动作废，
        // 否则快速连点时会把刚滑进来的页面又藏掉
        final int gen = ++this.animGen;

        // 无关页面：打断动画、复位、藏起来
        for (int k = 0; k < 4; k++) {
            View view = this.scrolls[k];
            if (view == null || view == in || view == out) {
                continue;
            }
            view.animate().cancel();
            view.setVisibility(8);
            view.setTranslationX(0.0f);
            view.setAlpha(1.0f);
        }

        if (out != null && out != in) {
            out.setVisibility(0);
            out.animate().translationX(-dir * w * 0.28f).alpha(0.0f)
                    .setDuration(240L)
                    .setInterpolator(new DecelerateInterpolator(1.7f))
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (gen != MainActivity.this.animGen) {
                                return;
                            }
                            out.setVisibility(8);
                            out.setTranslationX(0.0f);
                            out.setAlpha(1.0f);
                        }
                    }).start();
        }

        in.animate().cancel();
        in.setVisibility(0);
        in.setTranslationX(dir * w);
        in.setAlpha(0.35f);
        in.animate().translationX(0.0f).alpha(1.0f)
                .setDuration(290L)
                .setInterpolator(new DecelerateInterpolator(1.7f))
                .withEndAction(null)
                .start();
    }

    // ---------------------------------------------------------------- 捐赠页

    /** 捐赠页：整页从右侧滑入，盖住底栏；返回键或左上箭头退回 */
    private void openDonate() {
        if (this.donateScroll == null) {
            this.donateScroll = buildDonate();
            this.root.addView(this.donateScroll, new FrameLayout.LayoutParams(-1, -1));
        }
        if (this.donateOpen) {
            return;
        }
        this.donateOpen = true;
        ScrollView scrollView = this.donateScroll;
        scrollView.animate().cancel();
        scrollView.setVisibility(0);
        scrollView.setTranslationX(this.root.getWidth());
        scrollView.setAlpha(0.4f);
        scrollView.animate().translationX(0.0f).alpha(1.0f)
                .setDuration(290L).setInterpolator(new DecelerateInterpolator(1.7f)).start();
        this.bar.animate().cancel();
        this.bar.animate().alpha(0.0f).setDuration(200L).start();
    }

    private void closeDonate(boolean z) {
        if (!this.donateOpen || this.donateScroll == null) {
            return;
        }
        this.donateOpen = false;
        final ScrollView scrollView = this.donateScroll;
        scrollView.animate().cancel();
        if (!z) {
            scrollView.setVisibility(8);
            scrollView.setTranslationX(0.0f);
            scrollView.setAlpha(1.0f);
        } else {
            scrollView.animate().translationX(this.root.getWidth()).alpha(0.4f)
                    .setDuration(250L).setInterpolator(new DecelerateInterpolator(1.7f)).start();
            new Handler(getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!MainActivity.this.donateOpen) {
                        scrollView.setVisibility(8);
                        scrollView.setTranslationX(0.0f);
                        scrollView.setAlpha(1.0f);
                    }
                }
            }, 260L);
        }
        this.bar.animate().cancel();
        this.bar.animate().alpha(1.0f).setDuration(200L).start();
    }

    private ScrollView buildDonate() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(UiKit.BG);
        scrollView.setFillViewport(false);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setPadding(0, this.insetTop, 0, this.insetBottom);
        LinearLayout linearLayout = UiKit.column(this);
        linearLayout.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 12.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 30.0f));
        scrollView.addView(linearLayout, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout linearLayoutHead = UiKit.row(this);
        linearLayoutHead.setGravity(16);
        FrameLayout frameLayoutBack = iconButton(Glyph.ARROW);
        frameLayoutBack.setRotation(180.0f);
        frameLayoutBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                closeDonate(true);
            }
        });
        linearLayoutHead.addView(frameLayoutBack, new LinearLayout.LayoutParams(UiKit.dp(this, 40.0f), UiKit.dp(this, 40.0f)));
        TextView textViewTitle = UiKit.text(this, "捐赠支持", 17.0f, UiKit.INK, true);
        textViewTitle.setGravity(17);
        linearLayoutHead.addView(textViewTitle, new LinearLayout.LayoutParams(0, -2, 1.0f));
        View viewPlaceholder = new View(this);
        linearLayoutHead.addView(viewPlaceholder, new LinearLayout.LayoutParams(UiKit.dp(this, 40.0f), UiKit.dp(this, 40.0f)));
        linearLayout.addView(linearLayoutHead);
        linearLayout.addView(UiKit.spacer(this, 16.0f));

        LinearLayout linearLayoutCard = cardBox();
        linearLayoutCard.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 17.0f));
        linearLayoutCard.addView(UiKit.text(this, "感谢你的支持", 16.0f, UiKit.INK, true));
        TextView textViewBody = UiKit.text(this, "跳转拦截免费、没有广告也没有内购。你的支持会用在适配新的系统版本、维护规则和修 bug 上。", 13.0f, UiKit.INK2, false);
        LinearLayout.LayoutParams layoutParamsBody = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsBody.topMargin = UiKit.dp(this, 7.0f);
        linearLayoutCard.addView(textViewBody, layoutParamsBody);
        linearLayout.addView(linearLayoutCard);

        LinearLayout linearLayoutButtons = UiKit.row(this);
        LinearLayout.LayoutParams layoutParamsButtons = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsButtons.topMargin = UiKit.dp(this, 14.0f);
        linearLayout.addView(linearLayoutButtons, layoutParamsButtons);
        TextView textViewAfdian = UiKit.button(this, "爱发电（国内）", false);
        textViewAfdian.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openLink(DONATE_AFDIAN, "爱发电");
            }
        });
        TextView textViewKofi = UiKit.button(this, "Ko-fi（国际）", false);
        textViewKofi.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openLink(DONATE_KOFI, "Ko-fi");
            }
        });
        LinearLayout.LayoutParams layoutParamsLeft = new LinearLayout.LayoutParams(0, -2, 1.0f);
        layoutParamsLeft.rightMargin = UiKit.dp(this, 6.0f);
        LinearLayout.LayoutParams layoutParamsRight = new LinearLayout.LayoutParams(0, -2, 1.0f);
        layoutParamsRight.leftMargin = UiKit.dp(this, 6.0f);
        linearLayoutButtons.addView(textViewAfdian, layoutParamsLeft);
        linearLayoutButtons.addView(textViewKofi, layoutParamsRight);

        View viewQr = qrCard();
        if (viewQr != null) {
            LinearLayout.LayoutParams layoutParamsQr = new LinearLayout.LayoutParams(-1, -2);
            layoutParamsQr.topMargin = UiKit.dp(this, 14.0f);
            linearLayout.addView(viewQr, layoutParamsQr);
        }

        TextView textViewTip = UiKit.text(this, "捐赠完全自愿，不影响任何功能。", 11.5f, UiKit.INK3, false);
        textViewTip.setGravity(17);
        LinearLayout.LayoutParams layoutParamsTip = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsTip.topMargin = UiKit.dp(this, 18.0f);
        linearLayout.addView(textViewTip, layoutParamsTip);
        return scrollView;
    }

    /** 有 assets/donate_qr.png 才显示二维码卡 */
    private View qrCard() {
        android.graphics.Bitmap bitmap = null;
        try {
            java.io.InputStream inputStream = getAssets().open(DONATE_QR_ASSET);
            bitmap = BitmapFactory.decodeStream(inputStream);
            inputStream.close();
        } catch (Throwable unused) {
        }
        if (bitmap == null) {
            return null;
        }
        LinearLayout linearLayoutCard = cardBox();
        linearLayoutCard.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 16.0f));
        ImageView imageView = new ImageView(this);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setImageBitmap(bitmap);
        int iDp = Math.min(UiKit.dp(this, 220.0f), UiKit.screenWidth(this) - UiKit.dp(this, 84.0f));
        LinearLayout.LayoutParams layoutParamsImg = new LinearLayout.LayoutParams(iDp, iDp);
        layoutParamsImg.gravity = 17;
        linearLayoutCard.addView(imageView, layoutParamsImg);
        TextView textView = UiKit.text(this, "扫码支持", 12.0f, UiKit.INK3, false);
        textView.setGravity(17);
        LinearLayout.LayoutParams layoutParamsText = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsText.topMargin = UiKit.dp(this, 10.0f);
        linearLayoutCard.addView(textView, layoutParamsText);
        return linearLayoutCard;
    }

    private void openLink(String str, String str2) {
        if (str == null || str.isEmpty()) {
            toast(str2 + " 的链接还没配置");
            return;
        }
        try {
            suppressNextResume = true;
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(str)));
        } catch (Throwable th) {
            toast("打不开链接：" + th.getMessage());
        }
    }

    @Override
    public void onBackPressed() {
        if (this.donateOpen) {
            closeDonate(true);
            return;
        }
        super.onBackPressed();
    }

    private String deviceName() {
        String str = safe(Build.MANUFACTURER);
        if (str.isEmpty() || "—".equals(str)) {
            return safe(Build.MODEL);
        }
        return Character.toUpperCase(str.charAt(0)) + str.substring(1) + " " + safe(Build.DEVICE);
    }

    private String safe(String str) {
        return (str == null || str.isEmpty()) ? "—" : str;
    }

    // ---------------------------------------------------------------- 行

    private View logRow(final String[] strArr) {
        int i;
        String str;
        String str2 = strArr[4];
        if ("allow".equals(str2)) {
            i = UiKit.OK;
            str = "放行";
        } else if ("ask".equals(str2)) {
            i = UiKit.ACCENT_INK;
            str = "询问";
        } else {
            i = UiKit.DANGER;
            str = "拦截";
        }
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 12.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 12.0f));
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 0.0f, 0), UiKit.alpha(UiKit.INK, 0.05f)));

        View viewDot = new View(this);
        viewDot.setBackground(UiKit.tonal(this, 4.0f, i));
        LinearLayout.LayoutParams layoutParamsDot = new LinearLayout.LayoutParams(UiKit.dp(this, 7.0f), UiKit.dp(this, 7.0f));
        layoutParamsDot.rightMargin = UiKit.dp(this, 9.0f);
        layoutParamsDot.topMargin = UiKit.dp(this, 6.0f);
        linearLayoutRow.addView(viewDot, layoutParamsDot);

        LinearLayout linearLayoutColumn = UiKit.column(this);
        LinearLayout linearLayoutTop = UiKit.row(this);
        linearLayoutTop.addView(UiKit.text(this, str, 12.0f, i, true));
        linearLayoutTop.addView(UiKit.gap(this, 7.0f));
        linearLayoutTop.addView(UiKit.text(this, strArr[0], 11.0f, UiKit.INK3, false), new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutColumn.addView(linearLayoutTop);
        TextView textViewRoute = UiKit.text(this, shortName(strArr[1]) + "  →  " + shortName(strArr[2]), 13.5f, UiKit.INK, false);
        LinearLayout.LayoutParams layoutParamsRoute = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsRoute.topMargin = UiKit.dp(this, 4.0f);
        linearLayoutColumn.addView(textViewRoute, layoutParamsRoute);
        String str3 = strArr[3];
        StringBuilder sb = new StringBuilder();
        if (str3 != null && str3.length() > 0 && !"*".equals(str3)) {
            sb.append(str3);
        }
        String str4 = strArr[5];
        if (str4 != null && str4.length() > 0) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(str4);
        }
        final String actFull = actOf(strArr[2], strArr.length > 7 ? strArr[7] : "");
        if (actFull != null && !actFull.isEmpty()) {
            sb.append("  ·  ");
            sb.append(Rules.shortAct(actFull));
        }
        if (sb.length() > 0) {
            TextView textViewDetail = UiKit.text(this, sb.toString(), 11.0f, UiKit.INK3, false);
            textViewDetail.setSingleLine(true);
            textViewDetail.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams layoutParamsDetail = new LinearLayout.LayoutParams(-1, -2);
            layoutParamsDetail.topMargin = UiKit.dp(this, 3.0f);
            linearLayoutColumn.addView(textViewDetail, layoutParamsDetail);
        }
        linearLayoutRow.addView(linearLayoutColumn, new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutRow.addView(UiKit.chevron(this));
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showLogRuleDialog(strArr[1], strArr[2], actFull);
            }
        });
        return linearLayoutRow;
    }

    /** 日志里的 comp 可能是 "包名/.类名" 也可能是全类名，统一成规则里用的全类名 */
    private static String actOf(String str, String str2) {
        if (str2 == null || str2.isEmpty()) {
            return null;
        }
        int iIndexOf = str2.indexOf('/');
        if (iIndexOf <= 0) {
            return Rules.normalizeAct(str, str2);
        }
        return Rules.normalizeAct(str2.substring(0, iIndexOf), str2.substring(iIndexOf + 1));
    }

    private View ruleRow(final Rules.Rule rule) {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 13.0f), UiKit.dp(this, 14.0f), UiKit.dp(this, 13.0f));
        linearLayoutRow.addView(UiKit.badge(this, rule.allow ? Glyph.CHECK : Glyph.BAN,
                rule.allow ? UiKit.OK : UiKit.DANGER,
                rule.allow ? UiKit.OK_SOFT : UiKit.DANGER_SOFT));
        linearLayoutRow.addView(UiKit.gap(this, 14.0f));
        LinearLayout linearLayoutColumn = UiKit.column(this);
        TextView textViewTitle = UiKit.text(this, shortName(rule.src) + "  →  " + shortName(rule.dst), 14.0f, UiKit.INK, true);
        textViewTitle.setSingleLine(true);
        textViewTitle.setEllipsize(TextUtils.TruncateAt.END);
        linearLayoutColumn.addView(textViewTitle);
        String strScope = rule.isActRule() ? "仅 " + Rules.shortAct(rule.act) : "整个应用";
        if (rule.host != null && !"*".equals(rule.host)) {
            strScope = strScope + " · " + rule.host;
        }
        TextView textViewSub = UiKit.text(this, strScope, 11.5f, UiKit.INK3, false);
        LinearLayout.LayoutParams layoutParamsSub = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsSub.topMargin = UiKit.dp(this, 3.0f);
        linearLayoutColumn.addView(textViewSub, layoutParamsSub);
        linearLayoutRow.addView(linearLayoutColumn, new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView textViewAction = UiKit.text(this, rule.allow ? "允许" : "拦截", 12.0f, rule.allow ? UiKit.OK : UiKit.DANGER, true);
        textViewAction.setPadding(UiKit.dp(this, 8.0f), UiKit.dp(this, 6.0f), UiKit.dp(this, 4.0f), UiKit.dp(this, 6.0f));
        textViewAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                RulesRepo.delRule(MainActivity.this, rule);
                MainActivity.this.rules.rules.remove(rule);
                MainActivity.this.refresh();
            }
        });
        linearLayoutRow.addView(textViewAction);
        return linearLayoutRow;
    }

    // ---------------------------------------------------------------- 弹层

    private static final class Item {
        final String label;
        final String pkg;
        Drawable icon;

        Item(String str, String str2) {
            this.pkg = str;
            this.label = str2;
        }
    }

    /** 名单弹层：搜索框 + 应用列表，勾选后统一保存 */
    /** 桌面（HOME）应用集合：它们拉起别的应用属于用户自己的操作，不进名单 */
    private static Set<String> shellPackages(PackageManager packageManager) {
        HashSet<String> result = new HashSet<String>();
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> list = packageManager.queryIntentActivities(intent, 0);
            if (list != null) {
                for (ResolveInfo resolveInfo : list) {
                    if (resolveInfo != null && resolveInfo.activityInfo != null) {
                        result.add(resolveInfo.activityInfo.packageName);
                    }
                }
            }
        } catch (Throwable unused) {
        }
        return result;
    }

    private void showAppList(final boolean deny) {
        final ArrayList<Item> arrayList = new ArrayList<Item>();
        this.pending.clear();
        this.pending.addAll(deny ? this.rules.denyCallerPackages : this.rules.allowCallerPackages);
        try {
            PackageManager packageManager = getPackageManager();
            Set<String> shells = shellPackages(packageManager);
            for (ApplicationInfo applicationInfo : packageManager.getInstalledApplications(0)) {
                String pkg = applicationInfo.packageName;
                if (getPackageName().equals(pkg)) {
                    continue;
                }
                // 桌面和「安卓系统」发起的是用户自己在点，把它们放进名单没有意义：
                // 尤其黑名单，一旦误点，桌面上点任何图标都打不开，只能靠电脑救回来。
                // 已经在名单里的仍然显示，否则用户没法把它删掉。
                if (("android".equals(pkg) || shells.contains(pkg)) && !this.pending.contains(pkg)) {
                    continue;
                }
                String strValueOf;
                try {
                    strValueOf = String.valueOf(packageManager.getApplicationLabel(applicationInfo));
                } catch (Throwable unused) {
                    strValueOf = pkg;
                }
                arrayList.add(new Item(pkg, strValueOf));
            }
        } catch (Throwable unused2) {
        }
        Collections.sort(arrayList, new Comparator<Item>() {
            @Override
            public int compare(Item item, Item item2) {
                return item.label.compareToIgnoreCase(item2.label);
            }
        });

        // 搜索框
        LinearLayout linearLayoutSearch = UiKit.row(this);
        linearLayoutSearch.setBackground(UiKit.tonal(this, 18.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.055f)));
        linearLayoutSearch.setPadding(UiKit.dp(this, 14.0f), 0, UiKit.dp(this, 12.0f), 0);
        Glyph glyph = new Glyph(this, Glyph.SEARCH, UiKit.INK3);
        LinearLayout.LayoutParams layoutParamsSearch = new LinearLayout.LayoutParams(UiKit.dp(this, 17.0f), UiKit.dp(this, 17.0f));
        layoutParamsSearch.rightMargin = UiKit.dp(this, 9.0f);
        linearLayoutSearch.addView(glyph, layoutParamsSearch);
        final EditText editText = new EditText(this);
        editText.setHint("搜索应用名或包名");
        editText.setHintTextColor(UiKit.INK3);
        editText.setTextColor(UiKit.INK);
        editText.setTextSize(14.5f);
        editText.setSingleLine(true);
        editText.setBackground(null);
        editText.setPadding(0, UiKit.dp(this, 11.0f), 0, UiKit.dp(this, 11.0f));
        linearLayoutSearch.addView(editText, new LinearLayout.LayoutParams(0, -2, 1.0f));

        final ListView listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setSelector(new android.graphics.drawable.ColorDrawable(0));
        final AppAdapter appAdapter = new AppAdapter(arrayList);
        listView.setAdapter(appAdapter);

        LinearLayout linearLayoutColumn = UiKit.column(this);
        LinearLayout.LayoutParams layoutParamsBox = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsBox.leftMargin = UiKit.dp(this, 18.0f);
        layoutParamsBox.rightMargin = UiKit.dp(this, 18.0f);
        linearLayoutColumn.addView(linearLayoutSearch, layoutParamsBox);
        LinearLayout.LayoutParams layoutParamsList = new LinearLayout.LayoutParams(-1, UiKit.dp(this, 360.0f));
        layoutParamsList.topMargin = UiKit.dp(this, 6.0f);
        linearLayoutColumn.addView(listView, layoutParamsList);

        final Sheet sheet = Sheet.make(this,
                deny ? "黑名单" : "放行名单",
                deny ? "名单里的应用发起的任何跳转都直接拦掉，不再询问" : "名单里的应用发起跳转时不弹确认");
        sheet.content(linearLayoutColumn);
        sheet.buttons("取消", null, "保存", new Runnable() {
            @Override
            public void run() {
                commitList(deny);
            }
        });
        sheet.show();

        editText.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable editable) {
            }

            @Override
            public void beforeTextChanged(CharSequence charSequence, int i, int i2, int i3) {
            }

            @Override
            public void onTextChanged(CharSequence charSequence, int i, int i2, int i3) {
                appAdapter.filter(charSequence.toString());
            }
        });
    }

    private final class AppAdapter extends BaseAdapter {
        private final List<Item> all;
        private final List<Item> shown;
        private final HashMap<String, Drawable> icons = new HashMap<String, Drawable>();

        AppAdapter(List<Item> list) {
            this.all = list;
            this.shown = new ArrayList<Item>(list);
        }

        void filter(String str) {
            String strTrim = str == null ? "" : str.trim().toLowerCase();
            this.shown.clear();
            for (Item item : this.all) {
                if (strTrim.isEmpty() || item.label.toLowerCase().contains(strTrim) || item.pkg.toLowerCase().contains(strTrim)) {
                    this.shown.add(item);
                }
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return this.shown.size();
        }

        @Override
        public Item getItem(int i) {
            return this.shown.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int i, View view, android.view.ViewGroup viewGroup) {
            LinearLayout linearLayoutRow;
            if (view instanceof LinearLayout) {
                linearLayoutRow = (LinearLayout) view;
            } else {
                linearLayoutRow = UiKit.row(MainActivity.this);
                linearLayoutRow.setMinimumHeight(UiKit.dp(MainActivity.this, 52.0f));
                linearLayoutRow.setPadding(UiKit.dp(MainActivity.this, 4.0f), 0, UiKit.dp(MainActivity.this, 6.0f), 0);
                ImageView imageView = new ImageView(MainActivity.this);
                imageView.setId(101);
                linearLayoutRow.addView(imageView, new LinearLayout.LayoutParams(UiKit.dp(MainActivity.this, 30.0f), UiKit.dp(MainActivity.this, 30.0f)));
                linearLayoutRow.addView(UiKit.gap(MainActivity.this, 12.0f));
                TextView textView = UiKit.text(MainActivity.this, "", 14.5f, UiKit.INK, false);
                textView.setSingleLine(true);
                textView.setEllipsize(TextUtils.TruncateAt.END);
                linearLayoutRow.addView(textView, new LinearLayout.LayoutParams(0, -2, 1.0f));
                FrameLayout frameLayout = new FrameLayout(MainActivity.this);
                frameLayout.setId(102);
                linearLayoutRow.addView(frameLayout, new LinearLayout.LayoutParams(UiKit.dp(MainActivity.this, 22.0f), UiKit.dp(MainActivity.this, 22.0f)));
            }
            final Item item = getItem(i);
            ((TextView) linearLayoutRow.getChildAt(2)).setText(item.label);
            ImageView imageView2 = (ImageView) linearLayoutRow.findViewById(101);
            if (item.icon == null) {
                Drawable drawable = this.icons.get(item.pkg);
                if (drawable == null) {
                    try {
                        drawable = getPackageManager().getApplicationIcon(item.pkg);
                    } catch (Throwable unused) {
                        drawable = null;
                    }
                    this.icons.put(item.pkg, drawable);
                }
                item.icon = drawable;
            }
            imageView2.setImageDrawable(item.icon);
            boolean z = MainActivity.this.pending.contains(item.pkg);
            FrameLayout frameLayout2 = (FrameLayout) linearLayoutRow.findViewById(102);
            frameLayout2.removeAllViews();
            if (z) {
                frameLayout2.setBackground(UiKit.tonal(MainActivity.this, 11.0f, UiKit.ACCENT));
                Glyph glyph = new Glyph(MainActivity.this, Glyph.CHECK, UiKit.ON_ACCENT);
                frameLayout2.addView(glyph, new FrameLayout.LayoutParams(UiKit.dp(MainActivity.this, 14.0f), UiKit.dp(MainActivity.this, 14.0f), 17));
            } else {
                frameLayout2.setBackground(UiKit.stroke(MainActivity.this, 11.0f, 0, UiKit.LINE_STRONG));
            }
            linearLayoutRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view2) {
                    if (MainActivity.this.pending.contains(item.pkg)) {
                        MainActivity.this.pending.remove(item.pkg);
                    } else {
                        MainActivity.this.pending.add(item.pkg);
                    }
                    notifyDataSetChanged();
                }
            });
            return linearLayoutRow;
        }
    }

    /** 点一条记录：给这次跳转单独建规则 —— 拦这一页，同应用的其他跳转照旧 */
    private void showLogRuleDialog(final String str, final String str2, final String str3) {
        if (str == null || str.isEmpty() || str2 == null || str2.isEmpty()) {
            toast("这条记录没有目标应用，无法建规则");
            return;
        }
        final boolean zHasAct = str3 != null && !str3.isEmpty();
        LinearLayout linearLayoutColumn = UiKit.column(this);
        int iDp = UiKit.dp(this, 18.0f);
        linearLayoutColumn.setPadding(iDp, 0, iDp, UiKit.dp(this, 4.0f));
        Sheet sheet = Sheet.make(this, shortName(str) + "  →  " + shortName(str2),
                zHasAct ? "目标页面 · " + Rules.shortAct(str3) : "这条记录没有具体页面，只能按整个应用建规则");

        if (zHasAct) {
            linearLayoutColumn.addView(optionRow(Glyph.PAGE, "只拦这个页面", Rules.shortAct(str3), UiKit.DANGER, new Runnable() {
                @Override
                public void run() {
                    applyRule(str, str2, str3, false);
                }
            }));
            linearLayoutColumn.addView(UiKit.divider(this, 14.0f));
            linearLayoutColumn.addView(optionRow(Glyph.PAGE, "只放行这个页面", Rules.shortAct(str3), UiKit.OK, new Runnable() {
                @Override
                public void run() {
                    applyRule(str, str2, str3, true);
                }
            }));
            linearLayoutColumn.addView(UiKit.divider(this, 14.0f));
        }
        linearLayoutColumn.addView(optionRow(Glyph.BAN, "拦截整个应用", "来自 " + shortName(str) + " 的所有跳转", UiKit.DANGER, new Runnable() {
            @Override
            public void run() {
                applyRule(str, str2, "*", false);
            }
        }));
        linearLayoutColumn.addView(UiKit.divider(this, 14.0f));
        linearLayoutColumn.addView(optionRow(Glyph.CHECK, "放行整个应用", "来自 " + shortName(str) + " 的所有跳转", UiKit.OK, new Runnable() {
            @Override
            public void run() {
                applyRule(str, str2, "*", true);
            }
        }));
        sheet.content(linearLayoutColumn);
        sheet.buttons("取消", null, null, null);
        sheet.show();
    }

    private View optionRow(int i, String str, String str2, int i2, final Runnable runnable) {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(0, UiKit.dp(this, 13.0f), UiKit.dp(this, 4.0f), UiKit.dp(this, 13.0f));
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 14.0f, 0), UiKit.alpha(UiKit.INK, 0.05f)));
        linearLayoutRow.addView(UiKit.badge(this, i, i2, UiKit.mix(UiKit.CARD, i2, 0.14f)));
        linearLayoutRow.addView(UiKit.gap(this, 13.0f));
        linearLayoutRow.addView(UiKit.texts(this, str, str2), new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                runnable.run();
            }
        });
        return linearLayoutRow;
    }

    private void applyRule(String str, String str2, String str3, boolean z) {
        RulesRepo.addRule(this, str, str2, "*", str3, z);
        this.rules = RulesRepo.load(this);
        refresh();
        toast("已保存：" + ("*".equals(str3) ? "整个应用" : Rules.shortAct(str3)) + (z ? " 放行" : " 拦截"));
    }

    private void showAllowList() {
        showAppList(false);
    }

    private void showDenyList() {
        showAppList(true);
    }

    /** 提交名单：mode = "caller"（放行） / "deny"（黑名单），同一应用互斥，后设的赢 */
    private void commitList(boolean deny) {
        String strMode = deny ? "deny" : "caller";
        List<String> listCurrent = deny
                ? new ArrayList<String>(this.rules.denyCallerPackages)
                : new ArrayList<String>(this.rules.allowCallerPackages);
        for (String str : this.pending) {
            if (!listCurrent.contains(str)) {
                RulesRepo.setAllow(this, str, true, strMode);
            }
        }
        for (String str2 : listCurrent) {
            if (!this.pending.contains(str2)) {
                RulesRepo.setAllow(this, str2, false, strMode);
            }
        }
        // 互斥在另一边也要落实：进了黑名单就不能还留在放行名单，反之亦然
        List<String> listOther = deny ? this.rules.allowCallerPackages : this.rules.denyCallerPackages;
        for (String str3 : this.pending) {
            if (listOther.contains(str3)) {
                RulesRepo.setAllow(this, str3, false, deny ? "caller" : "deny");
            }
        }
        toast((deny ? "黑名单" : "放行名单") + "已更新，共 " + this.pending.size() + " 个");
        this.rules = RulesRepo.load(this);
        refresh();
    }

    // ---------------------------------------------------------------- 刷新

    /** 顶部状态卡：整块绿色（或红色）卡 + 右侧大水印勾，只回答「注入生效了没」 */
    private void updateStatus() {
        LinearLayout linearLayout = this.statusBox;
        if (linearLayout == null) {
            return;
        }
        linearLayout.removeAllViews();
        long jTs = HookStatus.ts(this);
        boolean z = jTs > 0 && System.currentTimeMillis() - jTs < 3600000L;
        int i = z ? UiKit.OK : UiKit.DANGER;

        FrameLayout frameLayout = new FrameLayout(this);
        android.graphics.drawable.GradientDrawable gradientDrawable = new android.graphics.drawable.GradientDrawable();
        gradientDrawable.setColor(z ? UiKit.OK_SOFT : UiKit.DANGER_SOFT);
        gradientDrawable.setCornerRadius(UiKit.dp(this, 26.0f));
        frameLayout.setBackground(gradientDrawable);
        try {
            frameLayout.setClipToOutline(true);
        } catch (Throwable unused) {
        }

        Glyph glyph = new Glyph(this, Glyph.SEAL, UiKit.alpha(i, z ? 0.20f : 0.16f));
        FrameLayout.LayoutParams layoutParamsSeal = new FrameLayout.LayoutParams(UiKit.dp(this, 152.0f), UiKit.dp(this, 152.0f), 21 | 80);
        layoutParamsSeal.rightMargin = UiKit.dp(this, -42.0f);
        layoutParamsSeal.bottomMargin = UiKit.dp(this, -46.0f);
        frameLayout.addView(glyph, layoutParamsSeal);

        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.setPadding(UiKit.dp(this, 20.0f), UiKit.dp(this, 17.0f), UiKit.dp(this, 20.0f), UiKit.dp(this, 19.0f));
        linearLayoutColumn.addView(UiKit.text(this, z ? "模块已激活" : "模块未激活", 21.0f, z ? UiKit.INK : UiKit.DANGER, true));

        String str = "v" + versionName() + (z ? " · 已处理 " + HookStatus.hits(this) + " 次跳转" : (jTs > 0 ? " · 心跳过期" : ""));
        TextView textView = UiKit.text(this, str, 12.5f, UiKit.INK2, false);
        LinearLayout.LayoutParams layoutParamsVer = new LinearLayout.LayoutParams(-2, -2);
        layoutParamsVer.topMargin = UiKit.dp(this, 5.0f);
        linearLayoutColumn.addView(textView, layoutParamsVer);

        TextView textViewName = UiKit.text(this, "跳转拦截", 15.0f, UiKit.INK, true);
        LinearLayout.LayoutParams layoutParamsName = new LinearLayout.LayoutParams(-2, -2);
        layoutParamsName.topMargin = UiKit.dp(this, 12.0f);
        linearLayoutColumn.addView(textViewName, layoutParamsName);

        frameLayout.addView(linearLayoutColumn, new FrameLayout.LayoutParams(-1, -2));
        linearLayout.addView(frameLayout);

        if (!z) {
            linearLayout.addView(UiKit.spacer(this, 10.0f));
            linearLayout.addView(hintCard("到 LSPosed 里启用本模块，作用域勾选「系统框架」，然后重启手机。"));
        }
    }

    private void refresh() {
        updateStatus();
        if (this.enableSwitch != null) {
            this.enableSwitch.setChecked(this.rules.enabled, false);
            this.logOnlySwitch.setChecked(this.rules.logOnly, false);
            this.wakepathSwitch.setChecked(this.rules.bypassWakepath, false);
            this.keepLogSwitch.setChecked(this.rules.keepLog, false);
            this.extrasSwitch.setChecked(this.rules.logExtras, false);
            this.sysAppSwitch.setChecked(this.rules.allowSystemApps, false);
            this.paySwitch.setChecked(this.rules.allowPayment, false);
        }
        if (this.allowSub != null) {
            this.allowSub.setText("已放行 " + this.rules.allowCallerPackages.size() + " 个应用发起的跳转");
        }
        if (this.denySub != null) {
            this.denySub.setText("已屏蔽 " + this.rules.denyCallerPackages.size() + " 个应用的全部跳转");
        }
        if (this.ruleCountView != null) {
            this.ruleCountView.setText(this.rules.rules.isEmpty() ? "暂无" : this.rules.rules.size() + " 条");
        }
        this.rulesBox.removeAllViews();
        if (this.rules.rules.isEmpty()) {
            this.rulesBox.addView(hintCard("还没有规则。点下面「最近记录」里的一条，可以直接给某个页面或整个应用建规则。"));
        } else {
            LinearLayout linearLayoutCard = cardBox();
            boolean z = true;
            for (Rules.Rule rule : this.rules.rules) {
                if (!z) {
                    linearLayoutCard.addView(UiKit.divider(this, 68.0f));
                }
                linearLayoutCard.addView(ruleRow(rule));
                z = false;
            }
            this.rulesBox.addView(linearLayoutCard);
        }
        this.logBox.removeAllViews();
        List<String[]> listTailLog = RulesRepo.tailLog(this, 30);
        if (listTailLog.isEmpty()) {
            this.logBox.addView(hintCard("暂无记录。"));
            return;
        }
        int size = this.logExpanded ? listTailLog.size() : Math.min(5, listTailLog.size());
        LinearLayout linearLayoutCard2 = cardBox();
        boolean z2 = true;
        for (int i = 0; i < size; i++) {
            if (!z2) {
                linearLayoutCard2.addView(UiKit.divider(this, 18.0f));
            }
            linearLayoutCard2.addView(logRow(listTailLog.get(i)));
            z2 = false;
        }
        if (!this.logExpanded && listTailLog.size() > 5) {
            linearLayoutCard2.addView(UiKit.divider(this, 18.0f));
            TextView textViewText = UiKit.text(this, "展开全部 " + listTailLog.size() + " 条", 12.5f, UiKit.ACCENT_INK, true);
            textViewText.setGravity(17);
            textViewText.setPadding(0, UiKit.dp(this, 13.0f), 0, UiKit.dp(this, 13.0f));
            textViewText.setBackground(UiKit.ripple(UiKit.tonal(this, 0.0f, 0), UiKit.alpha(UiKit.INK, 0.05f)));
            textViewText.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    MainActivity.this.logExpanded = true;
                    MainActivity.this.refresh();
                }
            });
            linearLayoutCard2.addView(textViewText);
        }
        this.logBox.addView(linearLayoutCard2);
    }

    private static String ago(long j) {
        long jCurrentTimeMillis = System.currentTimeMillis() - j;
        if (jCurrentTimeMillis < 0) {
            jCurrentTimeMillis = 0;
        }
        if (jCurrentTimeMillis < 60000) {
            return (jCurrentTimeMillis / 1000) + " 秒前";
        }
        if (jCurrentTimeMillis < 3600000) {
            return (jCurrentTimeMillis / 60000) + " 分钟前";
        }
        if (jCurrentTimeMillis < 86400000L) {
            return (jCurrentTimeMillis / 3600000) + " 小时前";
        }
        return (jCurrentTimeMillis / 86400000L) + " 天前";
    }

    private String shortName(String str) {
        if (str == null || str.isEmpty()) {
            return "系统";
        }
        if ("*".equals(str)) {
            return "任意应用";
        }
        try {
            PackageManager packageManager = getPackageManager();
            return packageManager.getApplicationLabel(packageManager.getApplicationInfo(str, 0)).toString();
        } catch (Throwable unused) {
            return str;
        }
    }

    private void toast(String str) {
        Toast.makeText(this, str, 0).show();
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable unused) {
            return "1.0";
        }
    }

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        this.skipOpenCheck = configRecreated;
        configRecreated = false;
        UiKit.init(this);
        try {
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(UiKit.BG));
            getWindow().setStatusBarColor(0);
            getWindow().setNavigationBarColor(0);
        } catch (Throwable unused) {
        }
        try {
            android.view.WindowInsetsController insetsController = getWindow().getInsetsController();
            if (insetsController != null) {
                // 深色底 → 白色状态栏图标；浅色底 → 黑色图标（8=状态栏, 16=导航栏）
                int i = UiKit.DARK ? 0 : 24;
                insetsController.setSystemBarsAppearance(i, 24);
            }
        } catch (Throwable unused2) {
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                getWindow().setDecorFitsSystemWindows(false);
            }
        } catch (Throwable unused3) {
        }
        this.rules = RulesRepo.load(this);
        setContentView(build());
        refresh();
        // 规则和历史都在 /data/system/appjump 下，App 侧只是一份镜像。这里先拉一次，
        // 补上冷启动那一刻 hook 刚写完、镜像还没跟上的时间差。
        pullNow();
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean skipPrompt = suppressNextResume;
        suppressNextResume = false;
        boolean reopened = this.leftApp;
        this.leftApp = false;
        if (!this.firstResume) {
            // 冷启动 / 新建实例：这次就是「打开软件」。旋转重建不算。
            this.firstResume = true;
            if (!this.skipOpenCheck) {
                autoCheckUpdate();
            }
            return;
        }
        // 从后台回来（确认框点完、或者去别的应用转了一圈）就补一次。
        // 以前只有 onCreate 会同步，进程一直活着时界面停在打开那一刻的数据，
        // 非得「停止应用再打开」才更新 —— 就是那个现象。
        pullNow();
        // 真正离开过 App 再回来（桌面点图标、从任务列表切回）就算一次「打开」；
        // 只是被确认框 / 文件选择器 / 浏览器盖了一下就不算。
        if (reopened && !skipPrompt) {
            autoCheckUpdate();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // 被确认框盖住也会 onStop（它跑在独立任务里），所以这只是「可能离开」，
        // 到底弹不弹还要看 suppressNextResume。
        if (!isFinishing()) {
            this.leftApp = true;
        }
    }

    @Override
    protected void onDestroy() {
        if (isChangingConfigurations()) {
            configRecreated = true;
        }
        super.onDestroy();
    }

    /** 后台对一次账，有变化才重画；滚动位置保持不变，别把人甩回列表顶部 */
    private void pullNow() {
        pullNow(false);
    }

    /** force = 用户主动点了「刷新」，不受节流限制 */
    private void pullNow(final boolean force) {
        final int tabIndex = this.tab;
        final ScrollView current = this.scrolls[tabIndex];
        final int scrollY = current == null ? 0 : current.getScrollY();
        LiveSync.pull(this, new Runnable() {
            @Override
            public void run() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        MainActivity.this.rules = RulesRepo.load(MainActivity.this);
                        MainActivity.this.refresh();
                        final ScrollView view = MainActivity.this.scrolls[tabIndex];
                        if (view != null && scrollY > 0) {
                            view.post(new Runnable() {
                                @Override
                                public void run() {
                                    view.scrollTo(0, scrollY);
                                }
                            });
                        }
                    }
                });
            }
        }, force);
    }
}
