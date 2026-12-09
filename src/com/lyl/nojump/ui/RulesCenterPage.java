package com.lyl.nojump.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.PackInstaller;
import com.lyl.nojump.data.PackIoAndroid;
import com.lyl.nojump.data.PackSpec;
import com.lyl.nojump.data.PackStore;
import com.lyl.nojump.data.RulesRemote;
import com.lyl.nojump.data.RulesRepo;

import java.util.ArrayList;
import java.util.List;

/**
 * 在线规则中心：拉取 + 上传。
 *
 * <p>页面就两块：上面是仓库里的包（点「拉取」装进本机，已装的显示「卸载」），
 * 下面是把本机规则打包发回仓库。没有别的概念要学。
 *
 * <p>几条实现上的硬约束，都是从真机踩出来的：
 * <ul>
 *   <li><b>网络和装包全在后台线程</b>：一次装包要发 N 条 Intent + 一次 SYNC，UI 线程会 ANR。</li>
 *   <li><b>必须是 SubPage</b>：这个包是二进制重打包的，二级页只能是同一棵 View 树里的子层；
 *       自己往 root 里塞裸 View，宿主 onBackPressed 认不出（只认 closeTop），返回会直接退到桌面。</li>
 *   <li><b>已装状态读 packs.json</b>，不用内存标记：重进页面要能反映真实状态。</li>
 * </ul>
 */
public final class RulesCenterPage {

    /** 上传 token 存这儿（只在本机 prefs 里，不上传、不进日志） */
    private static final String SP = "appjump_rules_center";
    private static final String K_TOKEN = "gh_token";
    private static final String K_AUTHOR = "author";

    private RulesCenterPage() {
    }

    public static void open(Activity act, FrameLayout root, int iTop, int iBottom) {
        if (act == null || root == null) {
            return;
        }
        new Page(act, SubPage.open(act, root, iTop, iBottom, "规则中心",
                "从仓库拉包装进本机，或者把本机规则打包发上去。")).build();
    }

    // ------------------------------------------------------------------

    /** 一个页面实例。做成对象是因为清单/列表/结果区互相要刷，闭包写起来比字段更绕。 */
    private static final class Page {

        private final Activity act;
        private final SubPage page;
        private final TextView status;
        private final TextView result;
        private final TextView upload;
        private final TextView tokenValue;
        private final LinearLayout listCard;

        private boolean loading;

        /** 最近一次取到的清单：搜索在本地过滤它，不再回源（清单就几十条） */
        private RulesRemote.Index last;

        Page(Activity act, SubPage page) {
            this.act = act;
            this.page = page;
            this.status = UiKit.text(act, "", 12.5f, UiKit.INK3, false);
            this.result = UiKit.text(act, "还没有操作。", 13.0f, UiKit.INK2, false);
            this.upload = UiKit.button(act, "上传本机规则", false);
            this.tokenValue = UiKit.text(act, tokenSummary(), 12.5f, UiKit.INK3, false);
            this.listCard = UiKit.column(act);
        }

        void build() {
            int side = UiKit.dp(act, 18.0f);
            ScrollView scroll = new ScrollView(act);
            scroll.setFillViewport(true);
            LinearLayout box = UiKit.column(act);
            box.setPadding(side, UiKit.dp(act, 10.0f), side, UiKit.dp(act, 20.0f));
            scroll.addView(box, new FrameLayout.LayoutParams(-1, -2));
            page.body().addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1.0f));

            result.setTextIsSelectable(true);
            listCard.setBackground(UiKit.card(act, 18.0f));

            box.addView(status, new LinearLayout.LayoutParams(-1, -2));

            box.addView(UiKit.section(act, "仓库里的包"), new LinearLayout.LayoutParams(-1, -2));

            // 搜索框：清单只有几十条，纯本地过滤。放在列表上方而不是标题栏，
            // 是因为它只作用于列表，不该让人以为能搜「本机规则」。
            LinearLayout searchBox = UiKit.row(act);
            searchBox.setBackground(UiKit.tonal(act, 18.0f,
                    UiKit.mix(UiKit.CARD, UiKit.INK, 0.055f)));
            searchBox.setPadding(UiKit.dp(act, 14.0f), 0, UiKit.dp(act, 12.0f), 0);
            Glyph searchIcon = new Glyph(act, Glyph.SEARCH, UiKit.INK3);
            LinearLayout.LayoutParams searchIconLp = new LinearLayout.LayoutParams(
                    UiKit.dp(act, 17.0f), UiKit.dp(act, 17.0f));
            searchIconLp.rightMargin = UiKit.dp(act, 9.0f);
            searchBox.addView(searchIcon, searchIconLp);
            final EditText search = new EditText(act);
            search.setHint("搜索包名、应用或说明");
            search.setHintTextColor(UiKit.INK3);
            search.setTextColor(UiKit.INK);
            search.setTextSize(14.5f);
            search.setSingleLine(true);
            search.setBackground(null);
            search.setPadding(0, UiKit.dp(act, 11.0f), 0, UiKit.dp(act, 11.0f));
            searchBox.addView(search, new LinearLayout.LayoutParams(0, -2, 1.0f));
            LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, -2);
            searchLp.topMargin = UiKit.dp(act, 10.0f);
            searchLp.bottomMargin = UiKit.dp(act, 8.0f);
            box.addView(searchBox, searchLp);
            search.addTextChangedListener(new android.text.TextWatcher() {
                @Override
                public void afterTextChanged(android.text.Editable s) {
                    renderList(s == null ? "" : s.toString());
                }

                @Override
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void onTextChanged(CharSequence s, int a, int b, int c) {
                }
            });

            box.addView(listCard, new LinearLayout.LayoutParams(-1, -2));

            box.addView(UiKit.section(act, "上传"), new LinearLayout.LayoutParams(-1, -2));
            LinearLayout upCard = UiKit.column(act);
            upCard.setBackground(UiKit.card(act, 18.0f));
            upCard.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f),
                    UiKit.dp(act, 16.0f), UiKit.dp(act, 4.0f));
            upCard.addView(UiKit.text(act,
                    "先挑要发出去的应用，再打包提交到仓库 rules/ 下 —— 本机规则不一定都想给别人。\n"
                            + "整应用规则（页面填 *）、放行规则、按域名过滤的规则放不进包，会在结果里列出来。",
                    12.5f, UiKit.INK3, false), new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(-1, -2);
            upLp.topMargin = UiKit.dp(act, 14.0f);
            upCard.addView(upload, upLp);

            // 没有写权限的人（绝大多数）走这条：包进剪贴板，打开 Issue 表单，粘贴提交。
            // 不给 token 就传不了 —— 那等于要求每个用户都是仓库协作者，不现实。
            final TextView submit = UiKit.button(act, "提交给别人合并（不需要写权限）", false);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
            subLp.topMargin = UiKit.dp(act, 10.0f);
            upCard.addView(submit, subLp);
            submit.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pickRules(true);
                }
            });

            // 分隔线自己的 LayoutParams 是 (MATCH_PARENT, 0.7dp)，这里不能再塞一个
            // WRAP_CONTENT 的进去 —— 一条没有内在高度的 View 在 ScrollView 里会被量成
            // 上千像素，把整张卡片撑满一屏。要给间距就用 topMargin，别动高度。
            View div = UiKit.divider(act, 0.0f);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                    -1, Math.max(1, UiKit.dp(act, 0.7f)));
            divLp.topMargin = UiKit.dp(act, 14.0f);
            upCard.addView(div, divLp);

            LinearLayout tokenRow = UiKit.settingRow(act, 0, true, "GitHub token",
                    "只存在本机，用来提交到仓库", tokenValue);
            tokenRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    askToken();
                }
            });
            upCard.addView(tokenRow, new LinearLayout.LayoutParams(-1, -2));

            // 下载源：默认三源自动回退；填了自建/局域网地址就优先问它。
            // 有这一行，自建镜像和"先在自己家电脑上试一遍"都不用改代码。
            final TextView sourceValue = UiKit.text(act, sourceSummary(), 12.5f, UiKit.INK3, false);
            // 自定义源可能很长：一行、末尾省略，否则它会把整行撑高（真机上见过一次
            // 输入法把一长串塞进来，卡片被拉成一屏多高）。
            sourceValue.setSingleLine(true);
            sourceValue.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sourceValue.setMaxWidth(UiKit.dp(act, 150.0f));
            LinearLayout sourceRow = UiKit.settingRow(act, 0, true, "下载源",
                    "默认 GitHub → jsDelivr → Gitee 自动回退", sourceValue);
            sourceRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    askSource(sourceValue);
                }
            });
            upCard.addView(sourceRow, new LinearLayout.LayoutParams(-1, -2));
            box.addView(upCard, new LinearLayout.LayoutParams(-1, -2));

            box.addView(UiKit.section(act, "结果"), new LinearLayout.LayoutParams(-1, -2));
            LinearLayout resCard = UiKit.column(act);
            resCard.setBackground(UiKit.card(act, 18.0f));
            resCard.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f),
                    UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f));
            resCard.addView(result, new LinearLayout.LayoutParams(-1, -2));
            box.addView(resCard, new LinearLayout.LayoutParams(-1, -2));

            upload.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pickRules(false);
                }
            });
            page.action("刷新", UiKit.ACCENT, true, new Runnable() {
                @Override
                public void run() {
                    refresh();
                }
            });

            refresh();
        }

        // ---------------- 清单 ----------------

        void refresh() {
            if (loading) {
                return;
            }
            loading = true;
            status.setText("正在取清单…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    RulesRemote.Index idx = null;
                    String err = null;
                    try {
                        idx = RulesRemote.fetchIndex(act);
                    } catch (Throwable th) {
                        err = msg(th);
                    }
                    final RulesRemote.Index got = idx;
                    final String failure = err;
                    act.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            if (got == null) {
                                status.setText("清单取不到：" + failure);
                                if (listCard.getChildCount() == 0) {
                                    showHint("仓库连不上时，本机规则照样能用；这里只是拿不到别人的包。");
                                }
                                return;
                            }
                            render(got);
                        }
                    });
                }
            }, "rules-index").start();
        }

        void render(RulesRemote.Index idx) {
            last = idx;
            renderList("");
        }

        /** 按搜索词重画列表。清单没变时只做过滤，不重新取网络。 */
        void renderList(String query) {
            // 清单还没取到：保留「正在取清单…」的提示，别让一次输入把它抹掉
            if (last == null) {
                return;
            }
            listCard.removeAllViews();
            final PackStore.Store meta = installed();
            final String q = query == null ? "" : query;
            int total = last.packs.size();
            int hit = 0;
            for (int i = 0; i < total; i++) {
                final RulesRemote.Entry e = last.packs.get(i);
                if (!hit(e, q)) {
                    continue;
                }
                if (hit > 0) {
                    listCard.addView(UiKit.divider(act, 16.0f));
                }
                hit++;
                final boolean installed = meta.find(e.id) != null;
                final TextView btn = installed
                        ? UiKit.pill(act, "卸载", UiKit.DANGER_SOFT, UiKit.DANGER)
                        : UiKit.pill(act, "拉取", UiKit.ACCENT_SOFT, UiKit.ACCENT_INK);
                // 第二行说清「这个包管哪个 App」：只有条数的话，几十个包全靠猜。
                String sub = e.subtitle() + "\n" + appsLine(e);
                LinearLayout row = UiKit.settingRow(act, 0, false,
                        e.name.length() == 0 ? e.id : e.name, sub, btn);
                listCard.addView(row, new LinearLayout.LayoutParams(-1, -2));
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        v.setEnabled(false);
                        if (installed) {
                            btn.setText("卸载中");
                            doUninstall(e, btn);
                        } else {
                            btn.setText("拉取中");
                            doInstall(e, btn);
                        }
                    }
                });
            }

            boolean searching = q.trim().length() > 0;
            if (total == 0) {
                status.setText("共 0 个包 · 来源 " + last.source);
                showHint("仓库里还没有包。把本机规则上传一个，这里就会出现。");
                return;
            }
            status.setText(searching
                    ? "找到 " + hit + " / " + total + " 个包 · 来源 " + last.source
                    : "共 " + total + " 个包 · 来源 " + last.source);
            if (hit == 0) {
                showHint("没有匹配的包。可以搜应用名（抖音）、包名（com.ss.*）或包名说明。");
            }
        }

        /**
         * 一条是否命中搜索词。
         *
         * <p>匹配范围包括「翻译后的应用名」：清单里存的是包名，用户记的是
         * 「抖音」而不是 {@code com.ss.android.ugc.aweme}，不翻译就等于搜不到。
         */
        boolean hit(RulesRemote.Entry e, String q) {
            if (RulesRemote.matches(e, q)) {
                return true;
            }
            for (int i = 0; i < e.apps.size(); i++) {
                if (RulesRemote.containsIgnoreCase(appLabel(e.apps.get(i)), q)) {
                    return true;
                }
            }
            return false;
        }

        /** 「作用于 抖音、酷狗 等 6 个应用」；旧清单没 apps 就明说未标注。 */
        String appsLine(RulesRemote.Entry e) {
            if (e.apps.isEmpty()) {
                return "未标注作用于哪个应用";
            }
            StringBuilder sb = new StringBuilder("作用于 ");
            int max = 3;
            for (int i = 0; i < e.apps.size() && i < max; i++) {
                if (i > 0) {
                    sb.append("、");
                }
                String label = appLabel(e.apps.get(i));
                sb.append(label != null ? label : shorten(e.apps.get(i)));
            }
            if (e.apps.size() > max) {
                sb.append(" 等 ").append(e.apps.size()).append(" 个应用");
            }
            return sb.toString();
        }

        /** 查不到应用名时显示包名：截短，否则 com.xxx.yyy.zzz 会把这一行撑满 */
        String shorten(String pkg) {
            if (pkg == null) {
                return "?";
            }
            return pkg.length() <= 22 ? pkg : pkg.substring(0, 20) + "…";
        }

        void showHint(String text) {
            TextView tv = UiKit.text(act, text, 13.0f, UiKit.INK3, false);
            tv.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 16.0f),
                    UiKit.dp(act, 16.0f), UiKit.dp(act, 16.0f));
            listCard.addView(tv, new LinearLayout.LayoutParams(-1, -2));
        }

        // ---------------- 拉取 / 卸载 ----------------

        void doInstall(final RulesRemote.Entry e, final TextView btn) {
            result.setText("正在下载「" + e.name + "」…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    try {
                        PackSpec.Parsed parsed = RulesRemote.download(act, e);
                        if (parsed.accepted.isEmpty()) {
                            text = "这个包里没有可用条目（全部被拒）。";
                        } else {
                            PackInstaller.Result r = PackInstaller.install(new PackIoAndroid(act),
                                    parsed, e.id, e.name.length() == 0 ? e.id : e.name,
                                    e.version <= 0 ? 1 : e.version, PackInstaller.nowStamp());
                            text = "「" + e.name + "」" + describe(r, false)
                                    + "\n接受 " + parsed.accepted.size() + " 条"
                                    + (parsed.rejected.isEmpty() ? "" : "，拒绝 " + parsed.rejected.size() + " 条");
                        }
                    } catch (Throwable th) {
                        text = "拉取失败：" + msg(th);
                    }
                    finish(text, btn);
                }
            }, "rules-install").start();
        }

        void doUninstall(final RulesRemote.Entry e, final TextView btn) {
            result.setText("正在卸载「" + e.name + "」…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    try {
                        PackInstaller.Result r = PackInstaller.uninstall(new PackIoAndroid(act),
                                e.id, PackInstaller.nowStamp());
                        text = "「" + e.name + "」" + describe(r, true);
                    } catch (Throwable th) {
                        text = "卸载失败：" + msg(th);
                    }
                    finish(text, btn);
                }
            }, "rules-uninstall").start();
        }

        void finish(final String text, final TextView btn) {
            act.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    result.setText(text);
                    btn.setEnabled(true);
                    refresh();
                }
            });
        }

        // ---------------- 上传 ----------------

        /**
         * 上传前先挑规则：按发起应用分组，勾选哪些发出去。
         *
         * <p><b>为什么要这一步</b>：本机规则是给人自己用的，里面往往有临时调试的、
         * 只对自己那几个 App 有意义的、或者涉及隐私的条目。以前一按就把整份规则传上去，
         * 等于默认"我有的都愿意公开"，这个默认不对。
         *
         * <p>默认勾选"能进包的组"：想全发的人按一下「下一步」就行，不想发的再取消。
         */
        void pickRules(final boolean submitMode) {
            final List<RulesRemote.SrcGroup> groups;
            try {
                Rules all = RulesRepo.load(act);
                groups = RulesRemote.groupBySrc(new ArrayList<Rules.Rule>(all.rules));
            } catch (Throwable th) {
                result.setText("读本机规则失败：" + msg(th));
                return;
            }
            if (groups.isEmpty()) {
                result.setText("本机还没有规则，没什么可发的。");
                return;
            }

            final java.util.LinkedHashSet<String> picked = new java.util.LinkedHashSet<String>();
            final LinearLayout col = UiKit.column(act);
            final TextView summary = UiKit.text(act, "", 12.5f, UiKit.INK3, false);

            final Runnable refresh = new Runnable() {
                @Override
                public void run() {
                    int rules = 0;
                    int usable = 0;
                    for (int i = 0; i < groups.size(); i++) {
                        RulesRemote.SrcGroup g = groups.get(i);
                        if (picked.contains(g.pkg)) {
                            rules += g.size();
                            usable += g.usable;
                        }
                    }
                    summary.setText("已选 " + picked.size() + " 个应用 · " + rules
                            + " 条规则，其中 " + usable + " 条能进包");
                }
            };

            final java.util.Map<String, TextView> pills =
                    new java.util.LinkedHashMap<String, TextView>();

            for (int i = 0; i < groups.size(); i++) {
                final RulesRemote.SrcGroup g = groups.get(i);
                final String title = appLabel(g.pkg);
                // 「多少条能发」必须排在最前：副标题只有一行，后面的会被省略号吃掉，
                // 而"这组一条都发不了"恰恰是用户最需要先看到的（真机上踩到过）。
                final StringBuilder sub = new StringBuilder();
                sub.append(g.size()).append(" 条");
                if (g.usable < g.size()) {
                    sub.append(" · 只能发 ").append(g.usable).append(" 条");
                }
                sub.append(" · 跳向 ").append(g.targets).append(" 个应用");
                if (title != null) {
                    sub.append("\n").append(g.pkg);
                }
                final TextView pill = UiKit.pill(act, "", 0, 0);
                pills.put(g.pkg, pill);
                final LinearLayout row = UiKit.settingRow(act, 0, false,
                        title == null ? g.pkg : title, sub.toString(), pill);
                if (i > 0) {
                    col.addView(UiKit.divider(act, 12.0f));
                }
                col.addView(row, new LinearLayout.LayoutParams(-1, -2));
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (picked.contains(g.pkg)) {
                            picked.remove(g.pkg);
                        } else {
                            picked.add(g.pkg);
                        }
                        paint(pill, picked.contains(g.pkg));
                        refresh.run();
                    }
                });
                paint(pill, false);
            }

            // 顶部：说明 + 两个批量操作
            LinearLayout head = UiKit.row(act);
            TextView allBtn = UiKit.pill(act, "全选能发的", UiKit.ACCENT_SOFT, UiKit.ACCENT_INK);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(-2, -2);
            aLp.rightMargin = UiKit.dp(act, 8.0f);
            head.addView(allBtn, aLp);
            TextView noneBtn = UiKit.pill(act, "清空", UiKit.CARD_HI, UiKit.INK2);
            head.addView(noneBtn, new LinearLayout.LayoutParams(-2, -2));
            allBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    for (int i = 0; i < groups.size(); i++) {
                        RulesRemote.SrcGroup g = groups.get(i);
                        if (g.usable > 0) {
                            picked.add(g.pkg);
                            paint(pills.get(g.pkg), true);
                        }
                    }
                    refresh.run();
                }
            });
            noneBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    picked.clear();
                    for (TextView pv : pills.values()) {
                        paint(pv, false);
                    }
                    refresh.run();
                }
            });

            LinearLayout body = UiKit.column(act);
            int pad = UiKit.dp(act, 18.0f);
            body.setPadding(pad, UiKit.dp(act, 8.0f), pad, UiKit.dp(act, 4.0f));
            body.addView(head, new LinearLayout.LayoutParams(-1, -2));
            body.addView(summary, top(10.0f));
            body.addView(col, top(4.0f));

            ScrollView sv = new ScrollView(act);
            sv.addView(body, new FrameLayout.LayoutParams(-1, -2));
            FrameLayout holder = new FrameLayout(act);
            int h = Math.min(UiKit.dp(act, 430.0f), (int) (UiKit.screenHeight(act) * 0.45f));
            holder.addView(sv, new FrameLayout.LayoutParams(-1, h));

            // 默认全选"能进包的"：想全发的人一下就到下一步，不想发的再取消。
            for (int i = 0; i < groups.size(); i++) {
                if (groups.get(i).usable > 0) {
                    picked.add(groups.get(i).pkg);
                    paint(pills.get(groups.get(i).pkg), true);
                }
            }
            refresh.run();

            final AlertDialog dlg = new AlertDialog.Builder(act)
                    .setTitle("要上传哪些应用的规则")
                    .setView(holder)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("下一步", null)
                    .create();
            dlg.show();
            dlg.getButton(DialogInterface.BUTTON_POSITIVE)
                    .setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            List<Rules.Rule> pool = new ArrayList<Rules.Rule>();
                            for (int i = 0; i < groups.size(); i++) {
                                RulesRemote.SrcGroup g = groups.get(i);
                                if (picked.contains(g.pkg)) {
                                    pool.addAll(g.rules);
                                }
                            }
                            if (pool.isEmpty()) {
                                Toast.makeText(act, "先选至少一个应用", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            dlg.dismiss();
                            askName(submitMode, pool);
                        }
                    });
        }

        /** 勾选框：用 pill 画，跟页面其它按钮同一套颜色，不依赖系统 CheckBox 主题 */
        void paint(TextView pill, boolean on) {
            if (pill == null) {
                return;
            }
            pill.setText(on ? "已选" : "选");
            pill.setTextColor(on ? UiKit.ACCENT_INK : UiKit.INK3);
            pill.setBackground(UiKit.tonal(act, on ? 1.0f : 0.55f,
                    on ? UiKit.ACCENT_SOFT : UiKit.LINE_SOFT));
        }

        /** 包名 → 应用名；查不到（已卸载/无权限）就返回 null，让人看到包名 */
        String appLabel(String pkg) {
            if (pkg == null || pkg.length() == 0
                    || RulesRemote.PKG_UNKNOWN.equals(pkg) || "*".equals(pkg)) {
                return null;
            }
            try {
                android.content.pm.PackageManager pm = act.getPackageManager();
                android.content.pm.ApplicationInfo ai =
                        pm.getApplicationInfo(pkg, 0);
                CharSequence label = pm.getApplicationLabel(ai);
                if (label != null && label.length() > 0) {
                    return label.toString();
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        void askName(final boolean submitMode, final List<Rules.Rule> pool) {
            final EditText input = new EditText(act);
            input.setHint("例如：波点广告拦截");
            input.setSingleLine(true);
            input.setTextSize(15.0f);
            new AlertDialog.Builder(act)
                    .setTitle("这个包叫什么")
                    .setView(input)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("打包", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            String name = input.getText() == null
                                    ? "" : input.getText().toString().trim();
                            if (name.length() == 0) {
                                Toast.makeText(act, "名称不能为空", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            if (submitMode) {
                                doSubmit(name, pool);
                            } else {
                                doUpload(name, pool);
                            }
                        }
                    })
                    .show();
        }

        void doUpload(final String name, final List<Rules.Rule> pool) {
            final String token = token();
            if (token.length() == 0) {
                result.setText("先填 GitHub token（上面「GitHub token」那一行），"
                        + "需要一个能写该仓库的 personal access token。");
                return;
            }
            upload.setEnabled(false);
            result.setText("正在打包并上传…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    try {
                        RulesRemote.Built built = RulesRemote.buildPack(name, author(),
                                RulesRemote.today(), pool);
                        if (built.accepted.isEmpty() || built.json.length() == 0) {
                            StringBuilder sb = new StringBuilder("没有可上传的规则。");
                            appendSkipped(sb, built, 6);
                            text = sb.toString();
                        } else {
                            RulesRemote.Entry e = new RulesRemote.Entry();
                            e.id = RulesRemote.slug(name);
                            e.name = name;
                            e.desc = "";
                            e.count = built.accepted.size();
                            e.apps.addAll(built.apps);
                            e.version = nextVersion(e.id);
                            e.updatedAt = RulesRemote.today();
                            StringBuilder sb = new StringBuilder(RulesRemote.upload(token, e, built.json));
                            if (!built.skipped.isEmpty()) {
                                sb.append("\n\n跳过 ").append(built.skipped.size()).append(" 条：");
                                appendSkipped(sb, built, 4);
                            }
                            text = sb.toString();
                        }
                    } catch (Throwable th) {
                        text = "上传失败：" + msg(th);
                    }
                    final String show = text;
                    act.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            result.setText(show);
                            upload.setEnabled(true);
                        }
                    });
                }
            }, "rules-upload").start();
        }

        /**
         * 没有写权限的通道：打包 → 复制到剪贴板 → 打开 Issue 表单，让人自己粘贴提交。
         *
         * <p>为什么要复制而不是自动填：包可能有几十 KB，URL 装不下；而 GitHub 的
         * Issue 表单又没法预填正文。剪贴板 + 一个空表单是这个约束下最短的路径。
         * 合并端由仓库里的 Action 校验后开 PR，维护者点一下合并 —— 不直接合 main，
         * 免得有人往所有人的规则里塞东西。
         */
        void doSubmit(final String name, final List<Rules.Rule> pool) {
            result.setText("正在打包…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    String pack = null;
                    try {
                        RulesRemote.Built built = RulesRemote.buildPack(name, author(),
                                RulesRemote.today(), pool);
                        if (built.accepted.isEmpty() || built.json.length() == 0) {
                            StringBuilder sb = new StringBuilder("没有可提交的规则。");
                            appendSkipped(sb, built, 6);
                            text = sb.toString();
                        } else {
                            pack = built.json;
                            StringBuilder sb = new StringBuilder();
                            sb.append("包（").append(built.accepted.size())
                                    .append(" 条）已复制到剪贴板。\n\n")
                                    .append("1. 在打开的页面里粘贴到「包内容」一栏\n")
                                    .append("2. 填一下包名，提交 Issue\n")
                                    .append("3. 维护者合并后，列表里就会出现\n\n")
                                    .append("（如果你自己就是仓库协作者，直接用上面的「上传本机规则」更快）");
                            if (!built.skipped.isEmpty()) {
                                sb.append("\n\n跳过 ").append(built.skipped.size()).append(" 条：");
                                appendSkipped(sb, built, 4);
                            }
                            text = sb.toString();
                        }
                    } catch (Throwable th) {
                        text = "打包失败：" + msg(th);
                    }
                    final String show = text;
                    final String payload = pack;
                    final String title = name;
                    act.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            result.setText(show);
                            if (payload != null) {
                                copy(payload);
                                openIssue(title);
                            }
                        }
                    });
                }
            }, "rules-submit").start();
        }

        void appendSkipped(StringBuilder sb, RulesRemote.Built built, int max) {
            int n = Math.min(max, built.skipped.size());
            for (int i = 0; i < n; i++) {
                sb.append("\n· ").append(built.skipped.get(i));
            }
            if (built.skipped.size() > n) {
                sb.append("\n· …还有 ").append(built.skipped.size() - n).append(" 条");
            }
        }

        // ---------------- 状态 / 存储 ----------------

        PackStore.Store installed() {
            try {
                return PackStore.fromJson(new PackIoAndroid(act).readMeta());
            } catch (Throwable th) {
                return new PackStore.Store();
            }
        }

        /** 同名包再传一次算更新：版本号 +1 */
        int nextVersion(String id) {
            try {
                PackStore.Pack p = installed().find(id);
                return p == null ? 1 : p.packVersion + 1;
            } catch (Throwable th) {
                return 1;
            }
        }

        SharedPreferences sp() {
            return act.getSharedPreferences(SP, 0);
        }

        String token() {
            return sp().getString(K_TOKEN, "");
        }

        String author() {
            return sp().getString(K_AUTHOR, "");
        }

        String tokenSummary() {
            String t = token();
            if (t.length() == 0) {
                return "未配置";
            }
            if (t.length() <= 10) {
                return "已配置";
            }
            return "已配置（" + t.substring(0, 4) + "…" + t.substring(t.length() - 4) + "）";
        }

        /** 只显示主机名：完整 URL 太长，行里放不下，也会被误读成"当前生效的完整地址" */
        String sourceSummary() {
            String custom = RulesRemote.customBase(act);
            if (custom.length() == 0) {
                return "默认三源";
            }
            try {
                return new java.net.URL(custom).getHost();
            } catch (Throwable th) {
                return "自定义";
            }
        }

        void askSource(final TextView value) {
            final EditText input = new EditText(act);
            input.setSingleLine(true);
            input.setHint("https://example.com/nojump/ （留空 = 默认三源）");
            input.setText(RulesRemote.customBase(act));
            new AlertDialog.Builder(act)
                    .setTitle("下载源")
                    .setMessage("填一个能访问到 rules/index.json 的前缀，例如自建镜像或局域网地址。"
                            + "\n留空就只用默认三个源。")
                    .setView(input)
                    .setNegativeButton("取消", null)
                    .setNeutralButton("恢复默认", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            sp().edit().remove(RulesRemote.K_BASE).apply();
                            value.setText(sourceSummary());
                            refresh();
                        }
                    })
                    .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            String b = input.getText() == null
                                    ? "" : input.getText().toString().trim();
                            sp().edit().putString(RulesRemote.K_BASE, b).apply();
                            value.setText(sourceSummary());
                            refresh();
                        }
                    })
                    .show();
        }

        void askToken() {
            final EditText input = new EditText(act);
            input.setSingleLine(true);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            input.setHint("ghp_… 或 github_pat_…");
            input.setText(token());
            new AlertDialog.Builder(act)
                    .setTitle("GitHub token")
                    .setMessage("需要该仓库的 contents:write 权限。只保存在本机，不会发到别处。")
                    .setView(input)
                    .setNegativeButton("取消", null)
                    .setNeutralButton("清空", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            sp().edit().remove(K_TOKEN).apply();
                            tokenValue.setText(tokenSummary());
                        }
                    })
                    .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            String t = input.getText() == null
                                    ? "" : input.getText().toString().trim();
                            sp().edit().putString(K_TOKEN, t).apply();
                            tokenValue.setText(tokenSummary());
                        }
                    })
                    .show();
        }

        void copy(String text) {
            try {
                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("nojump-pack", text));
                }
            } catch (Throwable th) {
                result.setText(result.getText() + "\n\n（复制到剪贴板失败，请手动导出包文件）");
            }
        }

        void openIssue(String name) {
            try {
                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(RulesRemote.issueUrl(name))));
            } catch (Throwable th) {
                result.setText(result.getText() + "\n\n（打不开浏览器，请手动访问 "
                        + RulesRemote.ISSUE_URL + "）");
            }
        }

        LinearLayout.LayoutParams top(float dp) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
            p.topMargin = UiKit.dp(act, dp);
            return p;
        }
    }

    // ------------------------------------------------------------------
    // 纯函数（单测覆盖）
    // ------------------------------------------------------------------

    /** 结果码 → 一句人话（§15.2 口径：调用层就是调用层） */
    static String describe(PackInstaller.Result r, boolean uninstall) {
        if (PackInstaller.R_DISPATCH_ATTEMPTED.equals(r.code)) {
            return (uninstall ? "已卸载" : "已装好") + " / 已派发（新增 " + r.added
                    + " 条，删除 " + r.removed + " 条）";
        }
        if (PackInstaller.R_LOCAL_ONLY.equals(r.code)) {
            return "只改了本机记录，没有要发给系统的指令";
        }
        if (PackInstaller.R_NO_CHANGE.equals(r.code)) {
            return "内容没变化";
        }
        if (PackInstaller.R_QUEUED.equals(r.code)
                || PackInstaller.R_APPLIED_AWAITING_BATCH.equals(r.code)) {
            return "指令排队中，下次启动会自动重放";
        }
        if (PackInstaller.R_ROLLED_BACK.equals(r.code)) {
            return "失败并已回滚，规则没变";
        }
        return r.code + (r.note == null || r.note.length() == 0 ? "" : "（" + r.note + "）");
    }

    private static String msg(Throwable th) {
        String m = th.getMessage();
        if (m == null || m.length() == 0) {
            m = th.getClass().getSimpleName();
        }
        return m;
    }
}
