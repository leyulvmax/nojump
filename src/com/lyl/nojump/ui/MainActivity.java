package com.lyl.nojump.ui;

import android.app.Activity;
import android.content.ContentValues;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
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
import com.lyl.nojump.core.DiagExport;
import com.lyl.nojump.core.Health;
import com.lyl.nojump.core.HookStatus;
import com.lyl.nojump.core.RuleAudit;
import com.lyl.nojump.core.Rules;
import com.lyl.nojump.core.UpdateChecker;
import com.lyl.nojump.data.GitHubAuth;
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

    /** 捐赠链接：填好之后「打开爱发电」才会跳转 */
    private static final String DONATE_AFDIAN = "https://afdian.com/a/leyulv";
    /**
     * 微信收款码：放进 assets/donate_qr.png 才会显示，缺了就整块不渲染。
     *
     * <p>微信赞赏没有可以跳转的网页，只能给码，所以这一路是「看图」而不是「跳链接」，
     * 和爱发电那个按钮不是一类东西，不放在同一行里。
     */
    private static final String DONATE_QR_ASSET = "donate_qr.png";

    private Toggle enableSwitch;
    private Toggle keepLogSwitch;
    private Toggle logOnlySwitch;
    private Toggle wakepathSwitch;
    private Toggle sysAppSwitch;
    private Toggle paySwitch;
    private Toggle extrasSwitch;
    private Toggle appBrandSwitch;
    private Toggle enhanceSwitch;
    private Toggle askAllSwitch;
    private LinearLayout logBox;
    /** 记录页当前看哪一栏：0 = 其他应用，1 = 系统应用被自动放行的 */
    private int logBucket;
    /** 记录默认只铺 5 条：30 条全展开会让整页很长，想看全的点「展开全部」 */
    private boolean logExpanded = false;
    private Rules rules;
    private LinearLayout rulesBox;
    /** 规则分组默认全收起：几十条平铺会滑到手指抽筋，点组名才展开 */
    private final Set<String> expandedGroups = new HashSet<String>();
    /** 规则弹层的内容区，用来跟着展开状态调高度 */
    private ScrollView rulesScroll;
    /** 刚点开/收起的组名：重画后把这一组滚回可见位置 */
    private String scrollGroup;
    private LinearLayout statusBox;
    /** 整页流光背景（四个页面共用一张，切 tab 时不动） */
    private FlowView flowBg;
    /** 固定顶栏：页面滚起来之后接住大标题，形成 LargeTitle 收缩效果 */
    private FrameLayout fixedBar;
    private TextView fixedTitle;
    /** 每个页面的大标题与副标题，滚动时按进度淡出、缩小 */
    private final TextView[] pageTitles = new TextView[4];
    private final TextView[] pageSubs = new TextView[4];
    private TextView allowSub;
    private TextView denySub;
    /** 「规则」入口行的副标题，显示条数 */
    private TextView ruleSub;

    private final LinearLayout[] pages = new LinearLayout[4];
    private final PageScroll[] scrolls = new PageScroll[4];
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
        // 行内的水波纹是矩形的，不裁一下会从卡片的圆角里漏出来，像四个小尖角
        try {
            linearLayoutColumn.setClipToOutline(true);
        } catch (Throwable unused) {
        }
        return linearLayoutColumn;
    }

    private Toggle addSwitch(LinearLayout linearLayout, int i, String str, String str2, boolean z, final Toggle.Listener listener) {
        final Toggle toggle = new Toggle(this);
        toggle.setChecked(z, false);
        toggle.setOnChangeListener(listener);
        LinearLayout linearLayoutRow = UiKit.settingRow(this, i, false, str, str2, toggle);
        // 整行可点：手指落在文字上也能切换，不用非得戳中右边那颗小开关
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 0.0f, 0),
                UiKit.alpha(UiKit.INK, 0.05f)));
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                toggle.performClick();
            }
        });
        linearLayout.addView(linearLayoutRow);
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
            } else if (i == Glyph.LIST) {
                this.ruleSub = textView;
            }
        }
        linearLayoutRow.addView(UiKit.chevron(this));
        linearLayoutRow.setOnClickListener(onClickListener);
        linearLayout.addView(linearLayoutRow);
        return linearLayoutRow;
    }

    /**
     * 页面头部：大标题（可选右侧按钮）+ 一句说明。
     *
     * 标题和说明都留了引用，滚动时由 syncLargeTitle 做缩小淡出 —— 收缩效果的
     * 另一半在固定顶栏，两边用同一个滚动进度驱动。
     */
    private void header(int iPage, LinearLayout linearLayout, String str, String str2, View view) {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setGravity(16);
        TextView textViewTitle = UiKit.title(this, str);
        // 缩放轴放在左边，收缩时不会往中间跑
        textViewTitle.setPivotX(0.0f);
        this.pageTitles[iPage] = textViewTitle;
        linearLayoutRow.addView(textViewTitle, new LinearLayout.LayoutParams(0, -2, 1.0f));
        if (view != null) {
            linearLayoutRow.addView(view, new LinearLayout.LayoutParams(UiKit.dp(this, 40.0f), UiKit.dp(this, 40.0f)));
        }
        linearLayout.addView(linearLayoutRow);
        if (str2 == null || str2.isEmpty()) {
            linearLayout.addView(UiKit.spacer(this, 16.0f));
            return;
        }
        linearLayout.addView(UiKit.spacer(this, 7.0f));
        TextView textViewSub = UiKit.text(this, str2, 12.5f, UiKit.INK3, false);
        this.pageSubs[iPage] = textViewSub;
        linearLayout.addView(textViewSub);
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

    /** 关于页的「导出日志」行：别人反馈问题时，一次把诊断材料凑齐 */
    private LinearLayout exportRow() {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setMinimumHeight(UiKit.dp(this, 68.0f));
        linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 12.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 12.0f));
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 0.0f, 0), UiKit.alpha(UiKit.INK, 0.06f)));
        linearLayoutRow.addView(UiKit.badge(this, Glyph.EXPORT, UiKit.ACCENT_INK, UiKit.mix(UiKit.CARD, UiKit.ACCENT, 0.14f)));
        linearLayoutRow.addView(UiKit.gap(this, 14.0f));
        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.addView(UiKit.text(this, "导出日志", 15.0f, UiKit.INK, true));
        LinearLayout.LayoutParams layoutParamsSub = new LinearLayout.LayoutParams(-2, -2);
        layoutParamsSub.topMargin = UiKit.dp(this, 3.0f);
        linearLayoutColumn.addView(UiKit.text(this, "版本、设备、最近诊断与记录，合成一个文本", 11.5f, UiKit.INK3, false), layoutParamsSub);
        linearLayoutRow.addView(linearLayoutColumn, new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutRow.addView(UiKit.chevron(this));
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                exportDiag();
            }
        });
        return linearLayoutRow;
    }

    /**
     * 收集诊断 → 写进下载目录 → 拉起分享。
     *
     * root 读 diag 要 fork 一次 su，几百毫秒起步，必须放后台线程；Toast 只能在主线程发，
     * 所以「正在收集」先在点击时给掉。
     */
    private void exportDiag() {
        toast("正在收集日志…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String strText = DiagExport.build(MainActivity.this);
                final String strName = DiagExport.fileName();
                final Uri uri = DiagExport.save(MainActivity.this, strText, strName);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (uri == null) {
                            toast("写入下载目录失败，请检查存储空间");
                            return;
                        }
                        toast("已保存到 下载/nojump/" + strName);
                        shareDiag(uri, strName);
                    }
                });
            }
        }).start();
    }

    private void shareDiag(Uri uri, String str) {
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.putExtra(Intent.EXTRA_SUBJECT, str);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "发送日志"));
        } catch (Throwable unused) {
            toast("已保存，可在文件管理的「下载/nojump」里找到");
        }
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

        // 整页流光：四个页面共用一张固定背景，切 tab 时背景不动。
        // 页面自己不留底色，卡片走 UiKit.GLASS 半透明，光就从卡片底下透上来。
        FlowView flowView = new FlowView(this);
        this.flowBg = flowView;
        // 铺满整屏时颗粒看不出来，只白白多一遍全屏混合
        flowView.setGrainEnabled(false);
        int[] iArr = flowPalette();
        flowView.setPalette(iArr[0], iArr[1], iArr[2], iArr[3], iArr[4]);
        frameLayout.addView(flowView, new FrameLayout.LayoutParams(-1, -1));

        for (int i = 0; i < 4; i++) {
            PageScroll pageScroll = new PageScroll(this);
            pageScroll.setFillViewport(false);
            pageScroll.setVerticalScrollBarEnabled(false);
            LinearLayout linearLayoutColumn = UiKit.column(this);
            pageScroll.addView(linearLayoutColumn, new FrameLayout.LayoutParams(-1, -2));
            frameLayout.addView(pageScroll, new FrameLayout.LayoutParams(-1, -1));
            pageScroll.setVisibility(i == TAB_HOME ? 0 : 8);
            final int iPage = i;
            pageScroll.setOnScroll(new PageScroll.OnScroll() {
                @Override
                public void onScroll(int y) {
                    syncLargeTitle(iPage, y);
                }
            });
            this.scrolls[i] = pageScroll;
            this.pages[i] = linearLayoutColumn;
        }

        homePage();
        funcPage();
        settingsPage();
        aboutPage();

        this.fixedBar = buildFixedBar();
        frameLayout.addView(this.fixedBar, new FrameLayout.LayoutParams(-1, UiKit.dp(this, 52.0f), 48));

        this.bar = buildBar();
        FrameLayout.LayoutParams layoutParamsBar = new FrameLayout.LayoutParams(-1, -2, 80);
        layoutParamsBar.leftMargin = UiKit.dp(this, 16.0f);
        layoutParamsBar.rightMargin = UiKit.dp(this, 16.0f);
        layoutParamsBar.bottomMargin = UiKit.dp(this, 10.0f);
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
                // 固定顶栏从状态栏顶上盖下来，别在状态栏和标题之间留一条缝
                if (MainActivity.this.fixedBar != null) {
                    MainActivity.this.fixedBar.setPadding(UiKit.dp(MainActivity.this, 20.0f), i,
                            UiKit.dp(MainActivity.this, 18.0f), 0);
                    ViewGroup.LayoutParams layoutParams = MainActivity.this.fixedBar.getLayoutParams();
                    layoutParams.height = i + UiKit.dp(MainActivity.this, 52.0f);
                    MainActivity.this.fixedBar.setLayoutParams(layoutParams);
                }
                setBarBottomMargin(i2);
                return windowInsets;
            }
        });
        frameLayout.requestApplyInsets();
        return frameLayout;
    }

    /** 固定顶栏：默认全透明，页面滚到一定程度才连背景带标题一起浮上来 */
    private FrameLayout buildFixedBar() {
        FrameLayout frameLayout = new FrameLayout(this);
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setColor(UiKit.alpha(UiKit.DARK ? 0xff101216 : 0xfff4f6f9,
                UiKit.DARK ? 0.90f : 0.86f));
        float fDp = UiKit.dp(this, 20.0f);
        gradientDrawable.setCornerRadii(new float[]{0.0f, 0.0f, 0.0f, 0.0f, fDp, fDp, fDp, fDp});
        frameLayout.setBackground(gradientDrawable);
        frameLayout.setAlpha(0.0f);
        frameLayout.setPadding(UiKit.dp(this, 20.0f), 0, UiKit.dp(this, 18.0f), 0);
        // 只是块"接住标题"的板子，别拦走底下内容的点击
        frameLayout.setClickable(false);

        this.fixedTitle = UiKit.text(this, TAB_LABELS[TAB_HOME], 15.5f, UiKit.INK, true);
        this.fixedTitle.setSingleLine(true);
        this.fixedTitle.setEllipsize(TextUtils.TruncateAt.END);
        frameLayout.addView(this.fixedTitle, new FrameLayout.LayoutParams(-2, -2, 19));
        return frameLayout;
    }

    /**
     * 顶部大标题收缩（LargeTitle）。
     *
     * 在页面滚动 0 → 92dp 的区间里，页面内的大标题按比例缩小、淡出，同时固定顶栏
     * 从全透明浮上来接住它；滚回顶部再反过来。用同一份进度，两边不会错位。
     * 只处理当前页 —— 另外三页的 ScrollView 也在，别顺手把它们的标题改掉。
     */
    private void syncLargeTitle(int iPage, int iScrollY) {
        if (iPage != this.tab) {
            return;
        }
        float f = Math.min(1.0f, Math.max(0.0f, iScrollY / (float) UiKit.dp(this, 92.0f)));
        if (this.fixedBar != null) {
            this.fixedBar.setAlpha(f);
        }
        TextView textViewTitle = this.pageTitles[iPage];
        if (textViewTitle != null) {
            textViewTitle.setAlpha(1.0f - f);
            float fScale = 1.0f - 0.10f * f;
            textViewTitle.setScaleX(fScale);
            textViewTitle.setScaleY(fScale);
        }
        TextView textViewSub = this.pageSubs[iPage];
        if (textViewSub != null) {
            // 副标题淡得比标题快：两行同时收会显得整块在缩
            textViewSub.setAlpha(1.0f - Math.min(1.0f, f * 1.5f));
        }
    }

    private void setBarBottomMargin(int i) {
        try {
            FrameLayout.LayoutParams layoutParams = (FrameLayout.LayoutParams) this.bar.getLayoutParams();
            // 胶囊是悬空的，导航栏之上再抬 10dp，别贴着屏幕边
            layoutParams.bottomMargin = i + UiKit.dp(this, 10.0f);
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
        header(TAB_HOME, linearLayout, "主页", "跨应用跳转先经你确认；拦截开关、名单和记录都在「功能」页。", frameLayoutRefresh);

        this.statusBox = UiKit.column(this);
        linearLayout.addView(this.statusBox);

        linearLayout.addView(UiKit.spacer(this, 14.0f));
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

    /** 功能页：拦截与例外开关 + 名单 + 规则（含在线规则包）+ 记录 */
    private void funcPage() {
        LinearLayout linearLayout = this.pages[TAB_FUNC];
        header(TAB_FUNC, linearLayout, "功能", "拦截与例外开关、名单、规则和规则包，以及每一次跳转记录。", null);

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

        // 「例外」原本在设置页，和「拦截」分在两个标签里，改一个判断要来回切页；
        // 挪到功能页紧挨着「拦截」，判定相关的开关就都在同一屏了。
        linearLayout.addView(UiKit.section(this, "例外"));
        LinearLayout linearLayoutCardEx = cardBox();
        this.sysAppSwitch = addSwitch(linearLayoutCardEx, Glyph.DEVICE, "系统应用自动放行", "关掉之后，系统应用之间的跳转也要问", this.rules.allowSystemApps, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                MainActivity.this.rules.allowSystemApps = z;
                RulesRepo.setAllowFlags(MainActivity.this, z, MainActivity.this.rules.allowPayment);
            }
        });
        linearLayoutCardEx.addView(UiKit.divider(this, 18.0f));
        this.paySwitch = addSwitch(linearLayoutCardEx, Glyph.BOLT, "支付应用免确认", "微信 / 支付宝支付往返直接放行，避免付款被打断", this.rules.allowPayment, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                MainActivity.this.rules.allowPayment = z;
                RulesRepo.setAllowFlags(MainActivity.this, MainActivity.this.rules.allowSystemApps, z);
            }
        });
        linearLayoutCardEx.addView(UiKit.divider(this, 18.0f));
        // 微信小程序唤起：外部 App 把指令交给微信后，微信在自己进程里起 AppBrandProcessProxyUI，
        // 调用方和目标都是 com.tencent.mm，普通跨应用判定完全看不到。这条只能靠组件名认。
        this.appBrandSwitch = addSwitch(linearLayoutCardEx, Glyph.PAGE, "微信小程序唤起确认", "外部应用想在微信里打开小程序时先问一句；微信内部自己点小程序不受影响", this.rules.askAppBrand, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                MainActivity.this.rules.askAppBrand = z;
                RulesRepo.setAskAppBrand(MainActivity.this, z);
            }
        });
        linearLayoutCardEx.addView(UiKit.divider(this, 18.0f));
        // 增强模式：广告 SDK 的展示页（穿山甲、优量汇这类）默认就拦，不依赖这个开关。
        // 这一项补的是「认不出广告特征」的那些：自研广告页、渠道定制页、插件化加载的页面，
        // 类名里不带 SDK 包名，只剩「另起一个窗口」这一个通用特征，见 Engine.isExtraWindow。
        this.enhanceSwitch = addSwitch(linearLayoutCardEx, Glyph.EYE, "增强模式：认不出的新窗口也问", "广告页默认就会拦；这里再补上认不出的——应用在自己里面另起一个窗口时也问一句。从通知、WebView 起页面的地方会多问几次，嫌烦就关掉", this.rules.enhance, new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                MainActivity.this.rules.enhance = z;
                RulesRepo.setEnhance(MainActivity.this, z);
            }
        });
        linearLayout.addView(linearLayoutCardEx);

        linearLayout.addView(UiKit.section(this, "名单"));
        LinearLayout linearLayoutCard2 = cardBox();
        navCard(linearLayoutCard2, Glyph.CHECK, UiKit.OK, "白名单", "这些应用发起跳转时不弹确认，直接放行", new View.OnClickListener() {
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

        // 规则可能几十条，平铺在功能页会把「最近记录」顶到很下面，滑半天看不到。
        // 改成和名单一样的入口行，点开进二级弹层看全部。
        linearLayout.addView(UiKit.section(this, "规则"));
        LinearLayout linearLayoutCard3 = cardBox();
        navCard(linearLayoutCard3, Glyph.LIST, UiKit.ACCENT, "规则", "按应用、按页面单独放行或拦截", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showRules();
            }
        });
        linearLayoutCard3.addView(UiKit.divider(this, 68.0f));
        // 图标不能用 LIST：navCard 按图标把副标题记进 ruleSub，refresh() 要往里写
        // 「已设置 N 条」，第二个 LIST 行会把它顶掉。PAGE 用在别的行也不会撞。
        navCard(linearLayoutCard3, Glyph.PAGE, UiKit.ACCENT, "规则中心", "拉取别人的规则包，或把自己的规则分享出去", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                RulesCenterPage.open(MainActivity.this, MainActivity.this.root,
                        MainActivity.this.insetTop, MainActivity.this.insetBottom);
            }
        });
        linearLayout.addView(linearLayoutCard3);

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

    /** 设置页：记录哪些内容、排查入口、临时工具与规则备份 */
    private void settingsPage() {
        LinearLayout linearLayout = this.pages[TAB_SET];
        header(TAB_SET, linearLayout, "设置", "记录写什么内容、调试开关和规则备份。", null);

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
        // 诊断模式不设开关：它是排查问题的唯一现场证据，一次误关就会让后续反馈全部失效。
        // 代价可控 —— 有界队列异步落盘（1MB 滚动），空闲时写线程完全挂起；
        // 与 keepLog 无关：它记的是「Hook 走到了哪一步」，不是拦截记录。
        linearLayout.addView(linearLayoutCard);

        linearLayout.addView(UiKit.section(this, "排查"));
        // 同一分组的多个入口共用一张卡片，行间用 divider 分开 —— 与「规则备份」那张一致。
        // 每行各建一个 cardBox 会变成两张独立圆角卡，视觉上像两个不相干的分组。
        LinearLayout linearLayoutCardDiag = cardBox();
        // 图标不能再用 LIST：refresh() 按图标认「规则」那一行，好把「已设置 N 条」写进它的
        // 副标题；诊断入口用同一个图标就会被顶掉，副标题变成「已设置 18 条」。
        navCard(linearLayoutCardDiag, Glyph.SEARCH, UiKit.ACCENT, "诊断记录", "看某次跳转进没进 Hook、被什么条件过滤", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                DiagPage.open(MainActivity.this, MainActivity.this.root,
                        MainActivity.this.insetTop, MainActivity.this.insetBottom);
            }
        });
        linearLayout.addView(linearLayoutCardDiag);

        // 「临时工具」从功能页挪过来：它是调试用的开关（开着时几乎每点一下都弹），
        // 天天用的功能页不该在第一屏放这个，跟「排查」放一起更合适。
        linearLayout.addView(UiKit.section(this, "临时工具"));
        LinearLayout linearLayoutCardAsk = cardBox();
        // 全部询问：跟增强模式不是一回事。
        // 增强模式只在「应用自己另起一个窗口」时补问，跨应用默认策略一点不动；
        // 这个模式反过来，把「本来要静默放行」的统统改成询问 —— 同应用翻页、系统应用、
        // 两个白名单都算。定位是临时工具：顺着弹框点进去就能存规则，攒完关掉。
        this.askAllSwitch = addSwitch(linearLayoutCardAsk, Glyph.SEARCH, "全部询问：什么跳转都问一句",
                "本来要静默放行的也停下来问——应用内部翻页、系统应用、白名单都算。"
                        + "用来快速给某个页面建规则：顺着弹框点进去，弹层里就能存成规则。"
                        + "开着的时候应用里几乎每点一下都会弹，攒完规则记得关掉；"
                        + "你存过的规则和黑名单照常优先，桌面启动、分享面板、支付往返不问",
                this.rules.askAll, new Toggle.Listener() {
                    @Override
                    public void onChange(boolean z) {
                        MainActivity.this.rules.askAll = z;
                        RulesRepo.setAskAll(MainActivity.this, z);
                        if (z) {
                            toast("已开启全部询问，用来快速写规则；建完记得关掉");
                        }
                    }
                });
        linearLayout.addView(linearLayoutCardAsk);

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
            // 每次导入都单独成组，名字按「导入规则1 / 2 / 3」往下排：
            // 跟文件名走的话，同一个文件导两次会并回一个组，几十条攒在一起没法整组开关
            String groupName = nextImportGroupName();
            String from = pickedFileName(uri);
            RuleFile.ImportResult result = RuleFile.importText(this, RuleFile.readAll(in), groupName);
            this.rules = RulesRepo.load(this);
            refresh();
            toast(importSummary(result, groupName, from));
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            toast(message == null || message.isEmpty() ? "导入失败" : message);
        } catch (IllegalStateException e) {
            // 合并成功但写盘失败：必须说「没生效」，不能报成读取失败
            String message = e.getMessage();
            toast(message == null || message.isEmpty() ? "导入没有生效" : message);
        } catch (Throwable th) {
            toast("读取失败：" + th.getMessage());
        }
    }

    /**
     * 导入结果的一句话摘要。
     *
     * <p>三种情况都要说清楚，尤其「条件一样、结论相反」：这种条目按既有约定保留本机判定，
     * 如果只说「已导入 N 条」，用户会以为自己那份拦截规则生效了，实际一条都没变。
     */
    private String importSummary(RuleFile.ImportResult result, String groupName, String from) {
        StringBuilder sb = new StringBuilder();
        if (result.changed()) {
            sb.append("已导入 ").append(result.addedRules).append(" 条规则到「")
                    .append(groupName).append("」");
            if (result.addedNames > 0) {
                sb.append("、").append(result.addedNames).append(" 个名单条目");
            }
            sb.append("，现有 ").append(result.totalRules).append(" 条");
        } else if (result.keptRules > 0 || result.conflicts > 0) {
            sb.append("没有新内容，这些规则本机都已经有了");
        } else {
            sb.append("没有可导入的规则");
        }
        if (result.conflicts > 0) {
            sb.append("；").append(result.conflicts).append(" 条和本机结论相反，保留了你原来的设定");
        }
        if (result.warning != null) {
            sb.append("；").append(result.warning);
        }
        if (from != null && result.changed()) {
            sb.append("（").append(from).append("）");
        }
        return sb.toString();
    }

    /** 下一组的名字：从「导入规则1」开始找第一个没被占用的序号 */
    private String nextImportGroupName() {
        int iNum = 1;
        // 组可能被用户改过名，所以不能只数「导入规则N」的最大值，得看名字是否真的空着
        while (this.rules.hasGroup("导入规则" + iNum)) {
            iNum++;
        }
        return "导入规则" + iNum;
    }

    /** 取 SAF 选中的文件名，去掉扩展名，只在提示里标明这批是从哪个文件来的 */
    private String pickedFileName(Uri uri) {
        String name = null;
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
            }
        } catch (Throwable unused) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable unused) {
                }
            }
        }
        if (name == null || name.isEmpty()) {
            name = uri.getLastPathSegment();
        }
        if (name == null || name.isEmpty()) {
            return null;
        }
        int iDot = name.lastIndexOf('.');
        if (iDot > 0) {
            name = name.substring(0, iDot);
        }
        return name;
    }

    /** 关于页：版本与署名 */
    private void aboutPage() {
        LinearLayout linearLayout = this.pages[TAB_ABOUT];
        header(TAB_ABOUT, linearLayout, "关于", "在系统框架里拦下跨应用跳转，先问过你再放行。", null);
        linearLayout.addView(flowCover());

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
        linearLayoutCard2.addView(UiKit.text(this, "在 LSPosed 里启用本模块，然后重启手机。本模块已声明推荐作用域「系统框架」，启用时会自动勾选；如果作用域列表是空的，手动勾一下再重启。装好之后不需要再进这里，拦截在后台生效。", 12.5f, UiKit.INK2, false));
        linearLayout.addView(linearLayoutCard2);

        linearLayout.addView(UiKit.section(this, "反馈"));
        LinearLayout linearLayoutCard3 = cardBox();
        linearLayoutCard3.addView(exportRow());
        linearLayout.addView(linearLayoutCard3);

        linearLayout.addView(UiKit.spacer(this, 26.0f));
        TextView textViewText2 = UiKit.text(this, "酷安：乐于吕Max", 11.5f, UiKit.INK3, false);
        textViewText2.setGravity(17);
        linearLayout.addView(textViewText2);
        linearLayout.addView(UiKit.spacer(this, 4.0f));
        TextView textViewText3 = UiKit.text(this, "v" + versionName() + " · 复刻增强版", 11.0f, UiKit.alpha(UiKit.INK3, 0.75f), false);
        textViewText3.setGravity(17);
        linearLayout.addView(textViewText3);
    }

    /**
     * 关于页顶部的流光封面：应用图标 + 名称 + 版本。
     *
     * 背景是四团缓慢游走的柔光（FlowView），卡片圆角裁切，文字直接压在光上。
     * 深浅色各算一套：浅色底淡、深色底浓，保证文字对比度不掉。
     */
    private View flowCover() {
        FrameLayout frameLayout = new FrameLayout(this);
        // 整页已经有流光了，封面再放一张会互相打架、字也发飘。
        // 这里改成主色对角渐变：一层实心的「色块」，和后面的玻璃卡片拉开层次。
        GradientDrawable gradientDrawable = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{
                UiKit.mix(UiKit.ACCENT, UiKit.BG, 0.16f),
                UiKit.mix(UiKit.ACCENT, UiKit.BG, 0.62f)});
        gradientDrawable.setCornerRadius(UiKit.dp(this, 26.0f));
        frameLayout.setBackground(gradientDrawable);
        frameLayout.setClipToOutline(true);

        int iInk = UiKit.ON_ACCENT;
        LinearLayout linearLayout = UiKit.column(this);
        linearLayout.setGravity(17);

        ImageView imageView = new ImageView(this);
        try {
            imageView.setImageDrawable(getPackageManager().getApplicationIcon(getPackageName()));
        } catch (Throwable unused) {
            // 拿不到图标就留一块空底，不影响布局
        }
        GradientDrawable gradientDrawable2 = new GradientDrawable();
        gradientDrawable2.setColor(UiKit.alpha(iInk, 0.18f));
        gradientDrawable2.setCornerRadius(UiKit.dp(this, 17.0f));
        imageView.setBackground(gradientDrawable2);
        imageView.setClipToOutline(true);
        linearLayout.addView(imageView, new LinearLayout.LayoutParams(UiKit.dp(this, 58.0f), UiKit.dp(this, 58.0f)));

        LinearLayout.LayoutParams layoutParamsName = new LinearLayout.LayoutParams(-2, -2);
        layoutParamsName.topMargin = UiKit.dp(this, 11.0f);
        linearLayout.addView(UiKit.text(this, "跳转拦截", 20.0f, iInk, true), layoutParamsName);

        LinearLayout.LayoutParams layoutParamsVer = new LinearLayout.LayoutParams(-2, -2);
        layoutParamsVer.topMargin = UiKit.dp(this, 4.0f);
        linearLayout.addView(UiKit.text(this, "v" + versionName() + " · LSPosed · 系统框架",
                11.5f, UiKit.alpha(iInk, 0.72f), false), layoutParamsVer);

        frameLayout.addView(linearLayout, new FrameLayout.LayoutParams(-2, -2, 17));

        LinearLayout.LayoutParams layoutParamsCard = new LinearLayout.LayoutParams(-1, UiKit.dp(this, 196.0f));
        layoutParamsCard.topMargin = UiKit.dp(this, 2.0f);
        layoutParamsCard.bottomMargin = UiKit.dp(this, 18.0f);
        frameLayout.setLayoutParams(layoutParamsCard);
        return frameLayout;
    }

    /** 流光配色：主色 + 暖 + 冷 + 粉，都往底色里兑，浅色淡、深色浓 */
    private int[] flowPalette() {
        boolean z = UiKit.DARK;
        int iAccent = UiKit.ACCENT;
        int iBase = z ? UiKit.mix(UiKit.BG, iAccent, 0.12f) : UiKit.mix(-1, iAccent, 0.05f);
        int iWarm = z ? 0xffff8f5e : 0xffffb27a;
        int iCool = z ? 0xff6f8bff : 0xff9ec2ff;
        int iPink = z ? 0xffff6f9c : 0xffffa9c6;
        // 浓度定过两轮：第一版淡到在浅色底上几乎看不出色，这一版把混色比例与 alpha 各抬一档，
        // 白底上能明确看到一团暖光、一团蓝光在走，但不至于压住卡片的字
        return new int[]{
                iBase,
                UiKit.alpha(UiKit.mix(iBase, iAccent, 0.80f), z ? 0.80f : 0.70f),
                UiKit.alpha(UiKit.mix(iBase, iWarm, 0.70f), z ? 0.64f : 0.60f),
                UiKit.alpha(UiKit.mix(iBase, iCool, 0.66f), z ? 0.56f : 0.54f),
                UiKit.alpha(UiKit.mix(iBase, iPink, 0.64f), z ? 0.48f : 0.50f),
        };
    }

    // ---------------------------------------------------------------- 底栏

    /** 底栏：贴底的扁平条（参考应用的样子），选中项图标与文字转为主文字色 */
    private LinearLayout buildBar() {
        LinearLayout linearLayout = UiKit.row(this);
        linearLayout.setGravity(16);
        linearLayout.setPadding(UiKit.dp(this, 6.0f), UiKit.dp(this, 8.0f), UiKit.dp(this, 6.0f), UiKit.dp(this, 8.0f));
        // 悬浮玻璃胶囊：贴在整页流光上，底色和卡片同一套 alpha，
        // 一条贴边的实心白条会把底下的光硬生生截断
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setColor(UiKit.alpha(UiKit.CARD, UiKit.DARK ? 0.86f : 0.90f));
        gradientDrawable.setCornerRadius(UiKit.dp(this, 26.0f));
        gradientDrawable.setStroke(Math.max(1, UiKit.dp(this, 0.8f)), UiKit.DARK ? 0x24ffffff : 0x66ffffff);
        linearLayout.setBackground(gradientDrawable);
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
        // 顶栏接的是「当前页」的标题和滚动进度：切过去时若那页已经滚了一半，
        // 顶栏要直接出现在对应高度，而不是从透明重新淡进来
        if (this.fixedTitle != null) {
            this.fixedTitle.setText(TAB_LABELS[i]);
        }
        syncLargeTitle(i, this.scrolls[i] == null ? 0 : this.scrolls[i].getScrollY());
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
        // 之前这里是 Ko-fi（国际），链接一直空着，点了只弹「还没配置」。
        // 国际通道现在用微信收款码，码就在下面那张卡里，不再占一个按钮位。
        linearLayoutButtons.addView(textViewAfdian, new LinearLayout.LayoutParams(-1, -2));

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

    /** 收款码只解一次，页面里的小图和放大弹窗共用同一份 */
    private android.graphics.Bitmap qrBitmap() {
        try {
            java.io.InputStream inputStream = getAssets().open(DONATE_QR_ASSET);
            android.graphics.Bitmap bitmap = BitmapFactory.decodeStream(inputStream);
            inputStream.close();
            return bitmap;
        } catch (Throwable unused) {
            return null;
        }
    }

    /** 有 assets/donate_qr.png 才显示二维码卡 */
    private View qrCard() {
        final android.graphics.Bitmap bitmap = qrBitmap();
        if (bitmap == null) {
            return null;
        }
        LinearLayout linearLayoutCard = cardBox();
        linearLayoutCard.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 16.0f), UiKit.dp(this, 18.0f), UiKit.dp(this, 16.0f));
        ImageView imageView = new ImageView(this);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setImageBitmap(bitmap);
        int iDp = Math.min(UiKit.dp(this, 220.0f), UiKit.screenWidth(this) - UiKit.dp(this, 84.0f));
        LinearLayout.LayoutParams layoutParamsImg = new LinearLayout.LayoutParams(iDp, iDp);
        layoutParamsImg.gravity = 17;
        imageView.setClickable(true);
        imageView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showQrSheet();
            }
        });
        linearLayoutCard.addView(imageView, layoutParamsImg);
        TextView textViewTitle = UiKit.text(this, "微信赞赏", 13.5f, UiKit.INK, true);
        textViewTitle.setGravity(17);
        LinearLayout.LayoutParams layoutParamsTitle = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsTitle.topMargin = UiKit.dp(this, 10.0f);
        linearLayoutCard.addView(textViewTitle, layoutParamsTitle);
        TextView textView = UiKit.text(this, "微信扫一扫即可，点二维码可放大", 11.5f, UiKit.INK3, false);
        textView.setGravity(17);
        LinearLayout.LayoutParams layoutParamsText = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsText.topMargin = UiKit.dp(this, 4.0f);
        linearLayoutCard.addView(textView, layoutParamsText);
        return linearLayoutCard;
    }

    /**
     * 放大看码。
     *
     * <p>自己这台手机扫不了自己的屏，这个弹窗真正的用处是「让旁边的人拿手机扫」和
     * 「存成图片发给别人」，所以除了放大，还给一个保存按钮。
     */
    private void showQrSheet() {
        final android.graphics.Bitmap bitmap = qrBitmap();
        if (bitmap == null) {
            toast("这个安装包里没带收款码");
            return;
        }
        Sheet sheet = Sheet.center(this, "微信赞赏", "金额随意，纯自愿");
        LinearLayout linearLayoutColumn = UiKit.column(this);
        int iDp = UiKit.dp(this, 20.0f);
        linearLayoutColumn.setPadding(iDp, 0, iDp, UiKit.dp(this, 2.0f));
        ImageView imageView = new ImageView(this);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setImageBitmap(bitmap);
        int iSide = Math.min(UiKit.dp(this, 300.0f), UiKit.screenWidth(this) - UiKit.dp(this, 96.0f));
        LinearLayout.LayoutParams layoutParamsImg = new LinearLayout.LayoutParams(iSide, iSide);
        layoutParamsImg.gravity = 17;
        linearLayoutColumn.addView(imageView, layoutParamsImg);
        TextView textViewTip = UiKit.text(this, "用自己的另一台设备扫，或者保存图片发给朋友代付。", 11.5f, UiKit.INK3, false);
        textViewTip.setGravity(17);
        LinearLayout.LayoutParams layoutParamsTip = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsTip.topMargin = UiKit.dp(this, 10.0f);
        linearLayoutColumn.addView(textViewTip, layoutParamsTip);
        sheet.content(linearLayoutColumn);
        sheet.buttons("关闭", null, "保存图片", new Runnable() {
            @Override
            public void run() {
                saveQr(bitmap);
            }
        }, false);
        sheet.show();
    }

    /** 存进相册：Android 10+ 走 MediaStore，不用任何存储权限（和诊断导出同一套做法） */
    private void saveQr(android.graphics.Bitmap bitmap) {
        OutputStream outputStream = null;
        try {
            ContentValues contentValues = new ContentValues();
            contentValues.put(MediaStore.MediaColumns.DISPLAY_NAME, "nojump-wx-qr.png");
            contentValues.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            contentValues.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/NoJump");
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues);
            if (uri == null) {
                toast("保存失败：系统不让往相册写");
                return;
            }
            outputStream = getContentResolver().openOutputStream(uri);
            if (outputStream == null) {
                toast("保存失败：拿不到写入流");
                return;
            }
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, outputStream);
            outputStream.flush();
            toast("已存到相册的 Pictures/NoJump");
        } catch (Throwable th) {
            toast("保存失败：" + th.getMessage());
        } finally {
            if (outputStream != null) {
                try {
                    outputStream.close();
                } catch (Throwable unused) {
                }
            }
        }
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
        // 二级页可能叠着（诊断 → 详情），一层层退
        if (SubPage.closeTop(this.root)) {
            return;
        }
        if (this.donateOpen) {
            closeDonate(true);
            return;
        }
        super.onBackPressed();
    }

    /** 诊断详情要往同一棵树上再叠一层，给它宿主和三块安全区 */
    FrameLayout rootView() {
        return this.root;
    }

    int insetTop() {
        return this.insetTop;
    }

    int insetBottom() {
        return this.insetBottom;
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
        // 同应用那条来源和目标相同，写成「酷安 → 酷安」等于没说。改成「酷安（同应用）」，
        // 和确认框里「酷安（广告页）/（新窗口）」的说法保持一致。
        TextView textViewRoute = UiKit.text(this, strArr[1].equals(strArr[2])
                ? shortName(strArr[1]) + "（同应用）"
                : shortName(strArr[1]) + "  →  " + shortName(strArr[2]), 13.5f, UiKit.INK, false);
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

    /**
     * 规则的标题：跨应用写成「A → B」，同应用写成「A（同应用）」。
     * 后者的来源和目标必然相同，硬写成「酷安 → 酷安」等于没说 —— 和记录页、
     * 确认框里「酷安（广告页）」的说法保持一致。
     */
    private String ruleTitle(Rules.Rule rule) {
        if (rule.src != null && rule.src.equals(rule.dst)) {
            return shortName(rule.src) + "（同应用）";
        }
        return shortName(rule.src) + "  →  " + shortName(rule.dst);
    }

    private View ruleRow(final Rules.Rule rule) {
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(UiKit.dp(this, 18.0f), UiKit.dp(this, 13.0f), UiKit.dp(this, 14.0f), UiKit.dp(this, 13.0f));
        linearLayoutRow.addView(UiKit.badge(this, rule.allow ? Glyph.CHECK : Glyph.BAN,
                rule.allow ? UiKit.OK : UiKit.DANGER,
                rule.allow ? UiKit.OK_SOFT : UiKit.DANGER_SOFT));
        linearLayoutRow.addView(UiKit.gap(this, 14.0f));
        LinearLayout linearLayoutColumn = UiKit.column(this);
        TextView textViewTitle = UiKit.text(this, ruleTitle(rule), 14.0f, UiKit.INK, true);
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
        linearLayoutRow.addView(textViewAction);
        // 整行可点开详情。之前只有右边那两个小字能删，既不像能点、也容易误删
        linearLayoutRow.setBackground(UiKit.ripple(UiKit.tonal(this, 0.0f, 0), UiKit.alpha(UiKit.INK, 0.05f)));
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showRuleDialog(rule);
            }
        });
        return linearLayoutRow;
    }

    /** 点一条规则：居中弹一张详情卡，删除是卡里单独的按钮，不再藏在右边的状态字上 */
    private void showRuleDialog(final Rules.Rule rule) {
        boolean zAct = rule.isActRule();
        boolean zSamePkg = rule.src != null && rule.src.equals(rule.dst);
        String strAction = rule.allow ? "允许" : "拦截";
        String strScope = zAct ? "仅 " + Rules.shortAct(rule.act) : "整个应用";
        Sheet sheet = Sheet.center(this, ruleTitle(rule),
                strAction + " · " + strScope);
        LinearLayout linearLayoutColumn = UiKit.column(this);
        int iDp = UiKit.dp(this, 20.0f);
        linearLayoutColumn.setPadding(iDp, 0, iDp, UiKit.dp(this, 2.0f));

        addRuleDetail(linearLayoutColumn, "动作", rule.allow ? "允许 · 直接放行" : "拦截 · 挡住这次跳转",
                rule.allow ? UiKit.OK : UiKit.DANGER);
        if (rule.host != null && !"*".equals(rule.host)) {
            addRuleDetail(linearLayoutColumn, "网站", rule.host, UiKit.INK);
        }
        // 同应用规则（记录页「同应用」栏里存出来的）来源和目标必然是同一个应用，
        // 写两行「来源 / 目标」等于同一串字说两遍，只留一行。
        if (zSamePkg) {
            addRuleDetail(linearLayoutColumn, "应用", pkgText(rule.src), UiKit.INK);
        } else {
            addRuleDetail(linearLayoutColumn, "来源", pkgText(rule.src), UiKit.INK);
            addRuleDetail(linearLayoutColumn, "目标", pkgText(rule.dst), UiKit.INK);
        }
        if (zAct) {
            // 全类名四五十个字符，右对齐会从中间硬折行（LaunchAct / ivity），单独占一行左对齐
            addRuleBlock(linearLayoutColumn, "页面 · " + Rules.shortAct(rule.act), rule.act);
        }
        if (rule.group != null && !rule.group.isEmpty()) {
            addRuleDetail(linearLayoutColumn, "分组", rule.group, UiKit.INK);
        }
        if (!this.rules.groupEnabled(rule.group)) {
            // 组停用时规则不生效，这里必须说清楚，否则用户会以为删了也没用
            addRuleDetail(linearLayoutColumn, "状态", "所在分组已停用，这条现在不生效", UiKit.INK3);
        }
        sheet.content(linearLayoutColumn);
        sheet.buttons("关闭", null, "删除这条规则", new Runnable() {
            @Override
            public void run() {
                RulesRepo.delRule(MainActivity.this, rule);
                MainActivity.this.rules.rules.remove(rule);
                MainActivity.this.refresh();
                MainActivity.this.toast("已删除这条规则");
            }
        }, true);
        sheet.show();
    }

    /** 详情卡里的一行：左边灰标签，右边值（包名这类长文本自己折行） */
    private void addRuleDetail(LinearLayout linearLayoutColumn, String strLabel, String strValue, int iColor) {
        if (linearLayoutColumn.getChildCount() > 0) {
            linearLayoutColumn.addView(UiKit.divider(this, 0.0f));
        }
        LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(0, UiKit.dp(this, 10.0f), 0, UiKit.dp(this, 10.0f));
        linearLayoutRow.addView(UiKit.text(this, strLabel, 12.0f, UiKit.INK3, false));
        linearLayoutRow.addView(UiKit.gap(this, 18.0f));
        TextView textViewValue = UiKit.text(this, strValue, 12.5f, iColor, false);
        textViewValue.setGravity(Gravity.END);
        linearLayoutRow.addView(textViewValue, new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutColumn.addView(linearLayoutRow);
    }

    /** 详情卡里的长文本行：标签在上、内容在下左对齐，可长按复制（类名、包名常要拿去搜） */
    private void addRuleBlock(LinearLayout linearLayoutColumn, String strLabel, String strValue) {
        if (linearLayoutColumn.getChildCount() > 0) {
            linearLayoutColumn.addView(UiKit.divider(this, 0.0f));
        }
        LinearLayout linearLayoutBox = UiKit.column(this);
        linearLayoutBox.setPadding(0, UiKit.dp(this, 10.0f), 0, UiKit.dp(this, 10.0f));
        linearLayoutBox.addView(UiKit.text(this, strLabel, 12.0f, UiKit.INK3, false));
        TextView textViewValue = UiKit.text(this, strValue, 11.5f, UiKit.INK2, false);
        textViewValue.setTextIsSelectable(true);
        LinearLayout.LayoutParams layoutParamsValue = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsValue.topMargin = UiKit.dp(this, 4.0f);
        linearLayoutBox.addView(textViewValue, layoutParamsValue);
        linearLayoutColumn.addView(linearLayoutBox);
    }

    /** 「应用名 + 包名」两行；名字就等于包名时只写一行，免得同一串出现两遍 */
    private String pkgText(String strPkg) {
        if (strPkg == null || strPkg.isEmpty()) {
            return "系统";
        }
        String strLabel = shortName(strPkg);
        if (strLabel.equals(strPkg)) {
            return strPkg;
        }
        return strLabel + "\n" + strPkg;
    }

    // ---------------------------------------------------------------- 弹层

    private static final class Item {
        final String label;
        final String pkg;

        Item(String str, String str2) {
            this.pkg = str;
            this.label = str2;
        }
    }

    /** 后台线程扫包：几百个应用逐个 loadLabel 要几百毫秒，放主线程就是「点了没反应」 */
    private ArrayList<Item> loadAppItems(Set<String> keep) {
        ArrayList<Item> arrayList = new ArrayList<Item>();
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
                if (("android".equals(pkg) || shells.contains(pkg)) && !keep.contains(pkg)) {
                    continue;
                }
                String strValueOf;
                try {
                    strValueOf = String.valueOf(applicationInfo.loadLabel(packageManager));
                } catch (Throwable unused) {
                    strValueOf = pkg;
                }
                if (strValueOf == null || strValueOf.trim().isEmpty()) {
                    strValueOf = pkg;
                }
                arrayList.add(new Item(pkg, strValueOf));
            }
            // 按中文习惯排：Collator 走拼音，「阿里」不会排到「百度」后面
            final java.text.Collator collator = java.text.Collator.getInstance(java.util.Locale.CHINA);
            Collections.sort(arrayList, new Comparator<Item>() {
                @Override
                public int compare(Item item, Item item2) {
                    int i = collator.compare(item.label, item2.label);
                    return i != 0 ? i : item.pkg.compareToIgnoreCase(item2.pkg);
                }
            });
        } catch (Throwable unused2) {
        }
        return arrayList;
    }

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

    /** 名单二级页：返回即丢弃，右上角「保存」才提交 */
    private void showAppList(final boolean deny) {
        this.pending.clear();
        this.pending.addAll(deny ? this.rules.denyCallerPackages : this.rules.allowCallerPackages);
        final AppAdapter appAdapter = new AppAdapter();

        final SubPage page = SubPage.open(this, this.root, this.insetTop, this.insetBottom,
                deny ? "黑名单" : "白名单",
                deny ? "这些应用发起的跳转一律直接拦掉，不再询问" : "这些应用发起跳转时不弹确认，直接放行");
        page.action("保存", UiKit.ACCENT, true, new Runnable() {
            @Override
            public void run() {
                commitList(deny);
                page.close();
            }
        });
        LinearLayout box = page.body();

        // 搜索框
        LinearLayout linearLayoutSearch = UiKit.row(this);
        linearLayoutSearch.setBackground(UiKit.tonal(this, 18.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.055f)));
        linearLayoutSearch.setPadding(UiKit.dp(this, 14.0f), 0, UiKit.dp(this, 12.0f), 0);
        Glyph glyphSearch = new Glyph(this, Glyph.SEARCH, UiKit.INK3);
        LinearLayout.LayoutParams layoutParamsSearch = new LinearLayout.LayoutParams(UiKit.dp(this, 17.0f), UiKit.dp(this, 17.0f));
        layoutParamsSearch.rightMargin = UiKit.dp(this, 9.0f);
        linearLayoutSearch.addView(glyphSearch, layoutParamsSearch);
        final EditText editText = new EditText(this);
        editText.setHint("搜索应用名或包名");
        editText.setHintTextColor(UiKit.INK3);
        editText.setTextColor(UiKit.INK);
        editText.setTextSize(14.5f);
        editText.setSingleLine(true);
        editText.setBackground(null);
        editText.setPadding(0, UiKit.dp(this, 11.0f), 0, UiKit.dp(this, 11.0f));
        linearLayoutSearch.addView(editText, new LinearLayout.LayoutParams(0, -2, 1.0f));
        LinearLayout.LayoutParams layoutParamsBox = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsBox.leftMargin = UiKit.dp(this, 18.0f);
        layoutParamsBox.rightMargin = UiKit.dp(this, 18.0f);
        layoutParamsBox.topMargin = UiKit.dp(this, 12.0f);
        box.addView(linearLayoutSearch, layoutParamsBox);

        final TextView countView = UiKit.text(this, "", 11.5f, UiKit.INK3, false);
        LinearLayout.LayoutParams layoutParamsCount = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsCount.leftMargin = UiKit.dp(this, 24.0f);
        layoutParamsCount.topMargin = UiKit.dp(this, 9.0f);
        box.addView(countView, layoutParamsCount);

        final ListView listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setSelector(new android.graphics.drawable.ColorDrawable(0));
        listView.setAdapter(appAdapter);
        listView.setPadding(0, UiKit.dp(this, 2.0f), 0, UiKit.dp(this, 6.0f));
        listView.setClipToPadding(false);

        // 扫包几百个应用要几百毫秒：先把页面滑上来，列表位置盖一层「正在读取」
        final TextView loadingView = UiKit.text(this, "正在读取应用列表…", 12.5f, UiKit.INK3, false);
        loadingView.setGravity(android.view.Gravity.CENTER);
        FrameLayout listBox = new FrameLayout(this);
        listBox.addView(listView, new FrameLayout.LayoutParams(-1, -1));
        listBox.addView(loadingView, new FrameLayout.LayoutParams(-1, -1));
        box.addView(listBox, new LinearLayout.LayoutParams(-1, 0, 1.0f));

        appAdapter.attach(countView, listView);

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

        final Set<String> keep = new HashSet<String>(this.pending);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final ArrayList<Item> items = loadAppItems(keep);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        loadingView.setVisibility(View.GONE);
                        appAdapter.setAll(items);
                    }
                });
            }
        }, "app-list").start();
    }


    /** 收起输入法：二级页被摘掉时焦点先丢，个别 ROM 不会自动收 */
    private void hideKeyboard() {
        try {
            InputMethodManager inputMethodManager = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            View view = getCurrentFocus();
            if (inputMethodManager != null && view != null) {
                inputMethodManager.hideSoftInputFromWindow(view.getWindowToken(), 0);
            }
        } catch (Throwable unused) {
        }
    }


    private final class AppAdapter extends BaseAdapter {
        private static final int TYPE_HEADER = 0;
        private static final int TYPE_APP = 1;
        private static final int ID_ICON = 101;
        private static final int ID_LABEL = 102;
        private static final int ID_CHECK = 103;
        private static final int ID_LINE = 104;

        private final List<Item> all = new ArrayList<Item>();
        private final List<Object> rows = new ArrayList<Object>();
        private final android.util.LruCache<String, Drawable> icons = new android.util.LruCache<String, Drawable>(96);
        // 背景 / 复选框只有「选中、未选」两种样式，存成字段：滚动时不再每次 new GradientDrawable
        private final Drawable bgSelected = UiKit.tonal(MainActivity.this, 16.0f, UiKit.ACCENT_SOFT);
        private final Drawable checkOn = UiKit.tonal(MainActivity.this, 13.0f, UiKit.ACCENT);
        private final Drawable checkOff = UiKit.stroke(MainActivity.this, 13.0f, 0, UiKit.LINE_STRONG);
        private String query = "";
        private TextView countView;
        private ListView listView;

        void attach(TextView textView, ListView listView2) {
            this.countView = textView;
            this.listView = listView2;
            updateCount();
        }

        void setAll(List<Item> list) {
            this.all.clear();
            this.all.addAll(list);
            rebuild();
            if (this.listView != null) {
                this.listView.setSelection(0);
            }
        }

        void filter(String str) {
            this.query = str == null ? "" : str.trim().toLowerCase();
            rebuild();
            if (this.listView != null) {
                this.listView.setSelection(0);
            }
        }

        private void rebuild() {
            this.rows.clear();
            ArrayList<Item> selected = new ArrayList<Item>();
            ArrayList<Item> others = new ArrayList<Item>();
            for (Item item : this.all) {
                if (!this.query.isEmpty()
                        && !item.label.toLowerCase().contains(this.query)
                        && !item.pkg.toLowerCase().contains(this.query)) {
                    continue;
                }
                if (MainActivity.this.pending.contains(item.pkg)) {
                    selected.add(item);
                } else {
                    others.add(item);
                }
            }
            if (!selected.isEmpty()) {
                this.rows.add("已选 " + selected.size());
                this.rows.addAll(selected);
            }
            if (!others.isEmpty()) {
                if (!selected.isEmpty()) {
                    this.rows.add("全部应用");
                }
                this.rows.addAll(others);
            }
            if (this.rows.isEmpty() && !this.all.isEmpty()) {
                this.rows.add("没有匹配的应用");
            }
            updateCount();
            notifyDataSetChanged();
        }

        private void updateCount() {
            if (this.countView == null) {
                return;
            }
            int i = MainActivity.this.pending.size();
            this.countView.setText(i == 0 ? "勾选后自动置顶，右上角保存生效" : "已选 " + i + " 个，右上角保存生效");
        }

        @Override
        public int getCount() {
            return this.rows.size();
        }

        @Override
        public Object getItem(int i) {
            return this.rows.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int i) {
            return this.rows.get(i) instanceof String ? TYPE_HEADER : TYPE_APP;
        }

        @Override
        public boolean isEnabled(int i) {
            return getItemViewType(i) == TYPE_APP;
        }

        @Override
        public View getView(int i, View view, android.view.ViewGroup viewGroup) {
            Object row = this.rows.get(i);
            if (row instanceof String) {
                TextView textView;
                if (view instanceof TextView) {
                    textView = (TextView) view;
                } else {
                    textView = UiKit.text(MainActivity.this, "", 12.0f, UiKit.INK3, true);
                    textView.setPadding(UiKit.dp(MainActivity.this, 12.0f), UiKit.dp(MainActivity.this, 18.0f),
                            UiKit.dp(MainActivity.this, 12.0f), UiKit.dp(MainActivity.this, 7.0f));
                }
                textView.setText((String) row);
                return textView;
            }

            LinearLayout cell;
            if (view instanceof LinearLayout && view.findViewById(ID_ICON) != null) {
                cell = (LinearLayout) view;
            } else {
                cell = UiKit.column(MainActivity.this);
                cell.setPadding(UiKit.dp(MainActivity.this, 6.0f), UiKit.dp(MainActivity.this, 1.0f),
                        UiKit.dp(MainActivity.this, 6.0f), 0);

                LinearLayout inner = UiKit.row(MainActivity.this);
                inner.setMinimumHeight(UiKit.dp(MainActivity.this, 58.0f));
                inner.setPadding(UiKit.dp(MainActivity.this, 10.0f), UiKit.dp(MainActivity.this, 5.0f),
                        UiKit.dp(MainActivity.this, 8.0f), UiKit.dp(MainActivity.this, 5.0f));
                inner.setGravity(android.view.Gravity.CENTER_VERTICAL);

                ImageView imageView = new ImageView(MainActivity.this);
                imageView.setId(ID_ICON);
                inner.addView(imageView, new LinearLayout.LayoutParams(
                        UiKit.dp(MainActivity.this, 38.0f), UiKit.dp(MainActivity.this, 38.0f)));

                TextView textView = UiKit.text(MainActivity.this, "", 14.5f, UiKit.INK, false);
                textView.setId(ID_LABEL);
                textView.setSingleLine(true);
                textView.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams layoutParamsLabel = new LinearLayout.LayoutParams(0, -2, 1.0f);
                layoutParamsLabel.leftMargin = UiKit.dp(MainActivity.this, 14.0f);
                inner.addView(textView, layoutParamsLabel);

                FrameLayout frameLayout = new FrameLayout(MainActivity.this);
                frameLayout.setId(ID_CHECK);
                inner.addView(frameLayout, new LinearLayout.LayoutParams(
                        UiKit.dp(MainActivity.this, 26.0f), UiKit.dp(MainActivity.this, 26.0f)));

                cell.addView(inner, new LinearLayout.LayoutParams(-1, -2));

                View line = new View(MainActivity.this);
                line.setId(ID_LINE);
                LinearLayout.LayoutParams layoutParamsLine = new LinearLayout.LayoutParams(-1, Math.max(1, UiKit.dp(MainActivity.this, 0.7f)));
                layoutParamsLine.leftMargin = UiKit.dp(MainActivity.this, 68.0f);
                cell.addView(line, layoutParamsLine);
            }

            final Item item = (Item) row;
            ((TextView) cell.findViewById(ID_LABEL)).setText(item.label);

            ImageView imageViewIcon = (ImageView) cell.findViewById(ID_ICON);
            Drawable drawable = this.icons.get(item.pkg);
            if (drawable == null) {
                try {
                    drawable = getPackageManager().getApplicationIcon(item.pkg);
                } catch (Throwable unused) {
                    drawable = null;
                }
                if (drawable != null) {
                    this.icons.put(item.pkg, drawable);
                }
            }
            imageViewIcon.setImageDrawable(drawable);

            boolean selected = MainActivity.this.pending.contains(item.pkg);
            LinearLayout inner2 = (LinearLayout) cell.getChildAt(0);
            inner2.setBackground(selected ? this.bgSelected : null);
            View line = cell.findViewById(ID_LINE);
            line.setVisibility(selected ? View.GONE : View.VISIBLE);
            line.setBackgroundColor(UiKit.LINE);

            FrameLayout frameLayoutCheck = (FrameLayout) cell.findViewById(ID_CHECK);
            frameLayoutCheck.removeAllViews();
            if (selected) {
                frameLayoutCheck.setBackground(this.checkOn);
                Glyph glyph = new Glyph(MainActivity.this, Glyph.CHECK, UiKit.ON_ACCENT);
                frameLayoutCheck.addView(glyph, new FrameLayout.LayoutParams(
                        UiKit.dp(MainActivity.this, 16.0f), UiKit.dp(MainActivity.this, 16.0f), 17));
            } else {
                frameLayoutCheck.setBackground(this.checkOff);
            }

            inner2.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view2) {
                    if (MainActivity.this.pending.contains(item.pkg)) {
                        MainActivity.this.pending.remove(item.pkg);
                    } else {
                        MainActivity.this.pending.add(item.pkg);
                    }
                    rebuild();
                }
            });
            return cell;
        }
    }

    /** 点一条记录：给这次跳转单独建规则 —— 拦这一页，同应用的其他跳转照旧 */
    private void showLogRuleDialog(final String str, final String str2, final String str3) {
        if (str == null || str.isEmpty() || str2 == null || str2.isEmpty()) {
            toast("这条记录没有目标应用，无法建规则");
            return;
        }
        // 小程序那一堆代理页/容器页折成一类，和确认框里存出来的规则保持一致
        final String strAct = Rules.canonicalAct(str3);
        final boolean zHasAct = strAct != null && !strAct.isEmpty();
        // 同应用内部的跳转：来源和目标相同。这里不给「整个应用」那两个选项 ——
        // 「拦掉酷安所有跳转」实际是把这个应用内部每一次翻页都拦死，等于把应用废了，
        // 用户点一下很难意识到后果。只留页面级规则，要拦哪个页面就拦哪个页面。
        final boolean zSamePkg = str.equals(str2);
        LinearLayout linearLayoutColumn = UiKit.column(this);
        int iDp = UiKit.dp(this, 18.0f);
        linearLayoutColumn.setPadding(iDp, 0, iDp, UiKit.dp(this, 4.0f));
        Sheet sheet = Sheet.make(this, zSamePkg
                        ? shortName(str) + "（同应用）"
                        : shortName(str) + "  →  " + shortName(str2),
                zHasAct ? "目标页面 · " + Rules.shortAct(strAct)
                        : (zSamePkg ? "这条记录没有具体页面，只能清掉记住的选择" : "这条记录没有具体页面，只能按整个应用建规则"));

        if (zHasAct) {
            linearLayoutColumn.addView(optionRow(Glyph.PAGE, "只拦这个页面", Rules.shortAct(strAct), UiKit.DANGER, new Runnable() {
                @Override
                public void run() {
                    applyRule(str, str2, strAct, false);
                }
            }));
            linearLayoutColumn.addView(UiKit.divider(this, 14.0f));
            linearLayoutColumn.addView(optionRow(Glyph.PAGE, "只放行这个页面", Rules.shortAct(strAct), UiKit.OK, new Runnable() {
                @Override
                public void run() {
                    applyRule(str, str2, strAct, true);
                }
            }));
            linearLayoutColumn.addView(UiKit.divider(this, 14.0f));
        }
        if (!zSamePkg) {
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
        } else if (!zHasAct) {
            linearLayoutColumn.addView(optionRow(Glyph.BAN, "没有可拦的页面", "同应用记录不给「整个应用」，会把这个应用内部所有跳转都拦死", UiKit.INK3, new Runnable() {
                @Override
                public void run() {
                }
            }));
        }
        // 「以后询问」放在最后：前四个都是「记住一个选择」，这个是「把记住的清掉」，
        // 排在会改变行为的那几个后面不容易点错。三栏（其他应用 / 系统应用 / 同应用）
        // 共用这一个弹层，所以哪一栏点进来都有。
        linearLayoutColumn.addView(UiKit.divider(this, 14.0f));
        linearLayoutColumn.addView(optionRow(Glyph.REFRESH, "以后询问", zHasAct
                ? "清掉这个页面记住的选择，下次重新问你"
                : "清掉这个应用记住的选择，下次重新问你", UiKit.ACCENT, new Runnable() {
            @Override
            public void run() {
                forgetRules(str, str2, zHasAct ? strAct : null);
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

    private void forgetRules(String str, String str2, String str3) {
        int iForgetRules = RulesRepo.forgetRules(this, str, str2, str3);
        this.rules = RulesRepo.load(this);
        refresh();
        toast(iForgetRules > 0
                ? "已清掉 " + iForgetRules + " 条规则，下次会重新问你"
                : "这里本来就没有规则，下次照样会问你");
    }

    private void applyRule(String str, String str2, String str3, boolean z) {
        String strAct = Rules.canonicalAct(str3);
        RulesRepo.addRule(this, str, str2, "*", strAct, z);
        this.rules = RulesRepo.load(this);
        refresh();
        toast("已保存：" + ("*".equals(strAct) ? "整个应用" : Rules.shortAct(strAct)) + (z ? " 放行" : " 拦截"));
    }

    private void showAllowList() {
        showAppList(false);
    }

    private void showDenyList() {
        showAppList(true);
    }

    /**
     * 规则页：整页二级界面，组可折叠。规则条数可以很多，平铺在功能页会把「最近记录」
     * 顶到很下面，所以整页搬进来，底栏仍然只有 4 个 tab。
     */
    private void showRules() {
        final SubPage page = SubPage.open(this, this.root, this.insetTop, this.insetBottom, "规则",
                "点组名展开或收起；点一条规则可以看详情、删掉它");

        LinearLayout linearLayoutColumn = UiKit.column(this);
        int iDp = UiKit.dp(this, 18.0f);
        linearLayoutColumn.setPadding(iDp, UiKit.dp(this, 8.0f), iDp, UiKit.dp(this, 18.0f));
        this.rulesBox = linearLayoutColumn;
        this.scrollGroup = null;

        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);
        scrollView.addView(linearLayoutColumn, new ScrollView.LayoutParams(-1, -2));
        page.body().addView(scrollView, new LinearLayout.LayoutParams(-1, 0, 1.0f));
        this.rulesScroll = scrollView;

        fillRules();
        page.onClose(new Runnable() {
            @Override
            public void run() {
                // 页面摘掉后旧容器还在内存里，refresh 不能继续往里塞控件
                MainActivity.this.rulesBox = null;
                MainActivity.this.rulesScroll = null;
            }
        });
    }

    /** 按「来源」归堆：空串是手动建的「自定义」，其余是导入时按文件名起的组 */
    private List<String> ruleGroupOrder(HashMap<String, List<Rules.Rule>> mapOut) {
        List<String> order = new ArrayList<String>();
        mapOut.clear();
        for (Rules.Rule rule : this.rules.rules) {
            String strGroup = rule.group == null ? "" : rule.group;
            if (!mapOut.containsKey(strGroup)) {
                mapOut.put(strGroup, new ArrayList<Rules.Rule>());
                order.add(strGroup);
            }
            mapOut.get(strGroup).add(rule);
        }
        // 自定义永远排最前，导入的按出现顺序跟在后面
        if (order.remove("")) {
            order.add(0, "");
        }
        return order;
    }


    /** 重画规则列表。弹层没开时 rulesBox 为 null，直接返回 */
    private void fillRules() {
        LinearLayout linearLayoutBox = this.rulesBox;
        if (linearLayoutBox == null) {
            return;
        }
        linearLayoutBox.removeAllViews();
        if (this.rules.rules.isEmpty()) {
            linearLayoutBox.addView(hintCard("还没有规则。在「最近记录」里点一条，可以直接给某个页面或整个应用建规则。"));
            return;
        }

        // 规则检查入口：只在「真有规则可能不生效」时出现。
        // 重复条目、整组停用这些用户自己知道的事不打扰 —— 弹一个永远挂着的提示，
        // 用户点两次没收获之后就再也不看了。
        List<RuleAudit.Note> audit = RuleAudit.scan(this.rules);
        int serious = RuleAudit.seriousCount(audit);
        if (serious > 0) {
            final List<RuleAudit.Note> notes = audit;
            LinearLayout linearLayoutCheck = cardBox();
            navCard(linearLayoutCheck, Glyph.SEAL, UiKit.DANGER, "规则检查",
                    "有 " + serious + " 处规则可能不生效，点开看原因",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View view) {
                            showAuditSheet(notes);
                        }
                    });
            linearLayoutBox.addView(linearLayoutCheck);
            linearLayoutBox.addView(UiKit.spacer(this, 10.0f));
        }

        HashMap<String, List<Rules.Rule>> groups = new HashMap<String, List<Rules.Rule>>();
        List<String> order = ruleGroupOrder(groups);

        View viewAnchor = null;
        for (String strGroup : order) {
            List<Rules.Rule> list = groups.get(strGroup);
            boolean zOpen = this.expandedGroups.contains(strGroup);
            View viewHeader = groupHeader(strGroup, list.size(), zOpen);
            linearLayoutBox.addView(viewHeader);
            if (strGroup.equals(this.scrollGroup)) {
                viewAnchor = viewHeader;
            }
            // 收起时整组不铺出来，只留标题行 —— 几十条规则平铺没人滑得动
            if (!zOpen) {
                continue;
            }
            LinearLayout linearLayoutCard = cardBox();
            boolean z = true;
            for (Rules.Rule rule : list) {
                if (!z) {
                    linearLayoutCard.addView(UiKit.divider(this, 68.0f));
                }
                linearLayoutCard.addView(ruleRow(rule));
                z = false;
            }
            // 整组停用时压暗，一眼能看出这批现在不生效
            if (!this.rules.groupEnabled(strGroup)) {
                linearLayoutCard.setAlpha(0.45f);
            }
            linearLayoutBox.addView(linearLayoutCard);
        }

        // 收起一组之后，视野还停在原来那半截，把这一组的标题拉回顶部
        if (viewAnchor != null) {
            final View viewTarget = viewAnchor;
            this.scrollGroup = null;
            viewTarget.post(new Runnable() {
                @Override
                public void run() {
                    if (MainActivity.this.rulesScroll == null) {
                        return;
                    }
                    MainActivity.this.rulesScroll.smoothScrollTo(0, viewTarget.getTop());
                }
            });
        }
    }

    /**
     * 规则检查详情。
     *
     * <p>只解释「哪条对哪条不生效」，没有任何操作按钮 —— 冲突往往是用户有意设置的
     * （整应用放行 + 某页面拦掉），给一个「一键修复」等于替他做决定。
     */
    private void showAuditSheet(List<RuleAudit.Note> notes) {
        Sheet sheet = Sheet.center(this, "规则检查",
                "说明规则之间怎么互相影响，不会改动任何规则");
        LinearLayout linearLayoutColumn = UiKit.column(this);
        int iDp = UiKit.dp(this, 20.0f);
        linearLayoutColumn.setPadding(iDp, 0, iDp, UiKit.dp(this, 2.0f));
        boolean zFirst = true;
        for (RuleAudit.Note note : notes) {
            if (!zFirst) {
                linearLayoutColumn.addView(UiKit.divider(this, 0.0f));
            }
            zFirst = false;
            linearLayoutColumn.addView(auditRow(note));
        }
        sheet.content(linearLayoutColumn);
        sheet.buttons("关闭", null, null, null);
        sheet.show();
    }

    /** 一条提示：分类 + 原因 + 涉及的那条规则 */
    private View auditRow(RuleAudit.Note note) {
        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.setPadding(0, UiKit.dp(this, 10.0f), 0, UiKit.dp(this, 10.0f));
        int iColor = (note.kind == RuleAudit.CONFLICT || note.kind == RuleAudit.SHADOWED
                || note.kind == RuleAudit.DEAD) ? UiKit.DANGER : UiKit.INK2;
        linearLayoutColumn.addView(UiKit.text(this, note.title, 13.5f, iColor, true));
        LinearLayout.LayoutParams layoutParamsDetail = new LinearLayout.LayoutParams(-1, -2);
        layoutParamsDetail.topMargin = UiKit.dp(this, 3.0f);
        linearLayoutColumn.addView(UiKit.text(this, note.detail, 11.5f, UiKit.INK3, false),
                layoutParamsDetail);
        if (note.index >= 0 && note.index < this.rules.rules.size()) {
            Rules.Rule rule = this.rules.rules.get(note.index);
            LinearLayout.LayoutParams layoutParamsRule = new LinearLayout.LayoutParams(-1, -2);
            layoutParamsRule.topMargin = UiKit.dp(this, 5.0f);
            linearLayoutColumn.addView(
                    UiKit.text(this, auditRuleLine(rule), 11.5f, UiKit.INK2, false),
                    layoutParamsRule);
        }
        return linearLayoutColumn;
    }

    /** 一条规则的单行摘要：来源 → 目标 · 范围 · 结论 */
    private String auditRuleLine(Rules.Rule rule) {
        String strScope = rule.isActRule() ? "仅 " + Rules.shortAct(rule.act) : "整个应用";
        if (rule.host != null && !"*".equals(rule.host)) {
            strScope = strScope + " · " + rule.host;
        }
        return rule.src + " → " + rule.dst + " · " + strScope + " · " + (rule.allow ? "允许" : "拦截");
    }

    /**
     * 分组标题行：三角 + 名字 + 条数，导入组右边带开关。整行可点，点一下展开或收起。
     * 自定义组没有开关 —— 它没有「整批来源」的概念，逐条删就是了。
     */
    private View groupHeader(final String strGroup, int iCount, boolean zOpen) {
        final LinearLayout linearLayoutRow = UiKit.row(this);
        linearLayoutRow.setPadding(UiKit.dp(this, 4.0f), UiKit.dp(this, 14.0f), UiKit.dp(this, 4.0f), UiKit.dp(this, 6.0f));
        boolean zEnabled = this.rules.groupEnabled(strGroup);
        String strName = strGroup.isEmpty() ? "自定义" : strGroup;

        // 收起时三角朝右，展开时转成朝下，和列表是否铺出来一致
        Glyph glyph = new Glyph(this, Glyph.CHEVRON, zEnabled ? UiKit.INK2 : UiKit.INK3);
        glyph.setRotation(zOpen ? 90.0f : 0.0f);
        LinearLayout.LayoutParams layoutParamsChevron = new LinearLayout.LayoutParams(
                UiKit.dp(this, 14.0f), UiKit.dp(this, 14.0f));
        layoutParamsChevron.rightMargin = UiKit.dp(this, 4.0f);
        layoutParamsChevron.gravity = 16;
        linearLayoutRow.addView(glyph, layoutParamsChevron);

        TextView textViewName = UiKit.text(this, strName, 12.5f,
                zEnabled ? UiKit.INK2 : UiKit.INK3, true);
        textViewName.setSingleLine(true);
        textViewName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        linearLayoutRow.addView(textViewName, new LinearLayout.LayoutParams(0, -2, 1.0f));

        TextView textViewCount = UiKit.text(this, iCount + " 条", 11.5f, UiKit.INK3, false);
        textViewCount.setPadding(UiKit.dp(this, 8.0f), 0, UiKit.dp(this, 2.0f), 0);
        linearLayoutRow.addView(textViewCount);

        // 导入组可以改名：「导入规则3」改成「贴吧跳转」这种，几十组里才认得出
        if (!strGroup.isEmpty()) {
            TextView textViewRename = UiKit.text(this, "改名", 11.5f, UiKit.ACCENT, false);
            textViewRename.setPadding(UiKit.dp(this, 10.0f), UiKit.dp(this, 6.0f),
                    UiKit.dp(this, 6.0f), UiKit.dp(this, 6.0f));
            textViewRename.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    renameGroupDialog(strGroup);
                }
            });
            linearLayoutRow.addView(textViewRename);
        }

        // 整行可点：手指落点比 13dp 的三角好找多了
        linearLayoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (MainActivity.this.expandedGroups.contains(strGroup)) {
                    MainActivity.this.expandedGroups.remove(strGroup);
                } else {
                    MainActivity.this.expandedGroups.add(strGroup);
                }
                MainActivity.this.scrollGroup = strGroup;
                MainActivity.this.fillRules();
            }
        });

        if (strGroup.isEmpty()) {
            return linearLayoutRow;
        }

        Toggle toggle = new Toggle(this);
        toggle.setChecked(zEnabled, false);
        toggle.setOnChangeListener(new Toggle.Listener() {
            @Override
            public void onChange(boolean z) {
                RulesRepo.setGroupEnabled(MainActivity.this, strGroup, z);
                MainActivity.this.rules = RulesRepo.load(MainActivity.this);
                // 等开关的滑动动画走完再重建列表，否则点了看不到反馈
                linearLayoutRow.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        MainActivity.this.refresh();
                    }
                }, 160L);
            }
        });
        LinearLayout.LayoutParams layoutParamsToggle = new LinearLayout.LayoutParams(
                UiKit.dp(this, 52.0f), UiKit.dp(this, 40.0f));
        layoutParamsToggle.leftMargin = UiKit.dp(this, 6.0f);
        linearLayoutRow.addView(toggle, layoutParamsToggle);
        return linearLayoutRow;
    }

    /** 给导入组改名：规则一条都不动，只换组名，整组开关和展开状态跟着走 */
    private void renameGroupDialog(final String strOld) {
        final EditText editText = new EditText(this);
        editText.setText(strOld);
        editText.setSelection(strOld.length());
        editText.setSingleLine(true);
        editText.setTextSize(15.0f);
        editText.setTextColor(UiKit.INK);
        editText.setHint("分组名");
        editText.setHintTextColor(UiKit.INK3);
        editText.setBackground(UiKit.tonal(this, 14.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.06f)));
        editText.setPadding(UiKit.dp(this, 14.0f), UiKit.dp(this, 12.0f),
                UiKit.dp(this, 14.0f), UiKit.dp(this, 12.0f));

        LinearLayout linearLayoutColumn = UiKit.column(this);
        int iPad = UiKit.dp(this, 18.0f);
        linearLayoutColumn.setPadding(iPad, 0, iPad, UiKit.dp(this, 4.0f));
        linearLayoutColumn.addView(editText, new LinearLayout.LayoutParams(-1, -2));
        TextView textViewHint = UiKit.text(this, "只改这一组的名字，规则内容不动；整组开关的状态会跟着新名字走。",
                11.5f, UiKit.INK3, false);
        textViewHint.setPadding(0, UiKit.dp(this, 10.0f), 0, 0);
        linearLayoutColumn.addView(textViewHint);

        final Sheet sheet = Sheet.make(this, "重命名分组", "改完在规则页按新名字显示");
        sheet.content(linearLayoutColumn);
        sheet.buttons("取消", null, "保存", new Runnable() {
            @Override
            public void run() {
                String strInput = editText.getText().toString().trim();
                if (strInput.isEmpty()) {
                    toast("名字不能为空");
                    return;
                }
                // 标题行放得下的长度，太长会被截成省略号
                final String strNew = strInput.length() > 24 ? strInput.substring(0, 24) : strInput;
                if (strNew.equals(strOld)) {
                    return;
                }
                if ("自定义".equals(strNew)) {
                    toast("「自定义」是手动建的规则那一组，换个名字吧");
                    return;
                }
                if (MainActivity.this.rules.hasGroup(strNew)) {
                    toast("已经有叫「" + strNew + "」的分组了");
                    return;
                }
                RulesRepo.renameGroup(MainActivity.this, strOld, strNew);
                MainActivity.this.rules = RulesRepo.load(MainActivity.this);
                if (MainActivity.this.expandedGroups.remove(strOld)) {
                    MainActivity.this.expandedGroups.add(strNew);
                }
                MainActivity.this.refresh();
                toast("已改名为「" + strNew + "」");
            }
        });
        sheet.show();
        // 改名总得打字，直接把键盘顶上来
        editText.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT);
                    }
                } catch (Throwable unused) {
                }
            }
        }, 180L);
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
        toast((deny ? "黑名单" : "白名单") + "已更新，共 " + this.pending.size() + " 个");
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
        // 心跳新鲜不等于「能用」：装配失败或已熔断时系统侧照样可能留下新鲜的时间戳
        // （上一次开机），那种情况下面还写着「已处理 N 次跳转」，等于骗人。
        // 所以首页这一句现在跟运行状态走：不可用就按未激活算。
        int iState = z ? HookStatus.state(this) : Health.UNKNOWN;
        boolean zDead = z && iState == Health.DEAD;
        boolean zOk = z && !zDead;
        int i = zOk ? UiKit.OK : UiKit.DANGER;

        FrameLayout frameLayout = new FrameLayout(this);
        android.graphics.drawable.GradientDrawable gradientDrawable = new android.graphics.drawable.GradientDrawable();
        gradientDrawable.setColor(zOk ? UiKit.OK_SOFT : UiKit.DANGER_SOFT);
        gradientDrawable.setCornerRadius(UiKit.dp(this, 26.0f));
        frameLayout.setBackground(gradientDrawable);
        try {
            frameLayout.setClipToOutline(true);
        } catch (Throwable unused) {
        }

        Glyph glyph = new Glyph(this, Glyph.SEAL, UiKit.alpha(i, zOk ? 0.20f : 0.16f));
        FrameLayout.LayoutParams layoutParamsSeal = new FrameLayout.LayoutParams(UiKit.dp(this, 152.0f), UiKit.dp(this, 152.0f), 21 | 80);
        layoutParamsSeal.rightMargin = UiKit.dp(this, -42.0f);
        layoutParamsSeal.bottomMargin = UiKit.dp(this, -46.0f);
        frameLayout.addView(glyph, layoutParamsSeal);

        LinearLayout linearLayoutColumn = UiKit.column(this);
        linearLayoutColumn.setPadding(UiKit.dp(this, 20.0f), UiKit.dp(this, 17.0f), UiKit.dp(this, 20.0f), UiKit.dp(this, 19.0f));
        linearLayoutColumn.addView(UiKit.text(this, zOk ? "模块已激活" : "模块未激活", 21.0f, zOk ? UiKit.INK : UiKit.DANGER, true));

        String strState = (iState == Health.OK || iState == Health.UNKNOWN) ? "" : " · " + Health.name(iState);
        String str = "v" + versionName()
                + (z ? " · 已处理 " + HookStatus.hits(this) + " 次跳转" + strState : (jTs > 0 ? " · 心跳过期" : ""));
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
            linearLayout.addView(hintCard("到 LSPosed 里启用本模块（推荐作用域「系统框架」会自动勾上），然后重启手机。"));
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
            // askAppBrand 以前漏了同步：导入规则后这行的开合状态会和实际值不一致
            this.appBrandSwitch.setChecked(this.rules.askAppBrand, false);
            if (this.enhanceSwitch != null) {
                this.enhanceSwitch.setChecked(this.rules.enhance, false);
            }
            if (this.askAllSwitch != null) {
                this.askAllSwitch.setChecked(this.rules.askAll, false);
            }
        }
        if (this.allowSub != null) {
            this.allowSub.setText("已放行 " + this.rules.allowCallerPackages.size() + " 个应用发起的跳转");
        }
        if (this.denySub != null) {
            this.denySub.setText("已屏蔽 " + this.rules.denyCallerPackages.size() + " 个应用的全部跳转");
        }
        if (this.ruleSub != null) {
            this.ruleSub.setText(this.rules.rules.isEmpty()
                    ? "未设置，跳转一律走确认框"
                    : "已设置 " + this.rules.rules.size() + " 条");
        }
        // 规则页没打开时 rulesBox 是空的，fillRules 直接返回
        fillRules();
        this.logBox.removeAllViews();
        // 分栏放在记录卡片上方，随 refresh 一起重建，选中态就不会和实际数据错位
        this.logBox.addView(logTabs());
        List<String[]> listTailLog = RulesRepo.tailLog(this, 30, this.logBucket);
        if (listTailLog.isEmpty()) {
            this.logBox.addView(hintCard(this.logBucket == 1
                    ? "还没有被自动放行的系统应用。装应用、跳商店、弹权限框这类走「系统应用放行」时，会记在这里。"
                    : this.logBucket == 2
                    ? "还没有同应用内部的跳转记录。应用里点进另一个页面、弹出广告页或小程序容器时，会记在这里。"
                    : "暂无记录。"));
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

    /** 记录分栏：跨应用（会弹框/被拦的）、系统应用自动放行、同应用内部的页面跳转 */
    private View logTabs() {
        LinearLayout linearLayoutRow = UiKit.row(this);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, -2);
        layoutParams.bottomMargin = UiKit.dp(this, 8.0f);
        linearLayoutRow.setLayoutParams(layoutParams);
        linearLayoutRow.addView(logTab("其他应用", 0), new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutRow.addView(UiKit.gap(this, 8.0f));
        linearLayoutRow.addView(logTab("系统应用", 1), new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayoutRow.addView(UiKit.gap(this, 8.0f));
        linearLayoutRow.addView(logTab("同应用", 2), new LinearLayout.LayoutParams(0, -2, 1.0f));
        return linearLayoutRow;
    }

    private View logTab(String str, final int i) {
        boolean z = this.logBucket == i;
        TextView textViewText = UiKit.text(this, str, 12.0f, z ? UiKit.ACCENT_INK : UiKit.INK3, z);
        textViewText.setGravity(17);
        textViewText.setPadding(0, UiKit.dp(this, 8.0f), 0, UiKit.dp(this, 8.0f));
        textViewText.setBackground(z
                ? UiKit.tonal(this, 12.0f, UiKit.ACCENT_SOFT)
                : UiKit.ripple(UiKit.tonal(this, 12.0f, 0), UiKit.alpha(UiKit.INK, 0.05f)));
        textViewText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (MainActivity.this.logBucket == i) {
                    return;
                }
                MainActivity.this.logBucket = i;
                // 切栏时把「展开全部」的状态收回去，否则另一栏一进来就是全展开
                MainActivity.this.logExpanded = false;
                MainActivity.this.refresh();
            }
        });
        return textViewText;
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
        // 从浏览器回来：上一次设备码流程可能还挂着（页面甚至整个进程被系统收走过）。
        // 这里用存下来的 device_code 补问一次，成了就直接落 token ——
        // 少了这一步，人明明在网页上点了 Authorize，回来还是「未登录」。
        GitHubAuth.resumePending(getApplicationContext(), true);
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
