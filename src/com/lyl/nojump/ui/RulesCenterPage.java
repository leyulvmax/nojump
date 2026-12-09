package com.lyl.nojump.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.GitHubAuth;
import com.lyl.nojump.data.PackInstaller;
import com.lyl.nojump.data.PackIoAndroid;
import com.lyl.nojump.data.PackSpec;
import com.lyl.nojump.data.PackStats;
import com.lyl.nojump.data.PackStore;
import com.lyl.nojump.data.RulesRemote;
import com.lyl.nojump.data.RulesRepo;

import java.util.ArrayList;
import java.util.List;

/**
 * 在线规则中心：拉取 + 提交。
 *
 * <p>页面就两块：上面是仓库里的包（点「拉取」装进本机，已装的显示「卸载」，
 * 带搜索框按包名/应用/说明本地过滤），下面是「打包并提交」——把本机规则打成包，
 * 在应用内直接建一条 Issue（需要先登录一次 GitHub），由仓库里的 Action 校验后自动入库。
 *
 * <p>没有「填 token 直接写仓库」那条路了：它要求每个用户都是仓库协作者，
 * 而绝大多数人只是想分享自己的规则。写仓库的能力留在 RulesRemote.upload 里，
 * 给自建源的人用，界面不暴露。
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

    /**
     * 这个页面的 prefs（作者名、下载源）。
     *
     * <p>以前这里还存过 GitHub token：那版本让 App 直接调 Contents API 写仓库，
     * 等于要求每个用户都是仓库协作者。现在只保留「提 Issue」一条通道，token 不再需要，
     * 连输入框一起删掉 —— 留着空输入框只会让人以为不填就发不出去。
     */
    private static final String SP = "appjump_rules_center";
    private static final String K_AUTHOR = "author";

    private RulesCenterPage() {
    }

    public static void open(Activity act, FrameLayout root, int iTop, int iBottom) {
        if (act == null || root == null) {
            return;
        }
        new Page(act, root, iTop, iBottom, SubPage.open(act, root, iTop, iBottom, "规则中心",
                "从仓库拉包装进本机；想分享自己的规则就走「打包并提交」。")).build();
    }

    // ------------------------------------------------------------------

    /** 一个页面实例。做成对象是因为清单/列表/结果区互相要刷，闭包写起来比字段更绕。 */
    private static final class Page {

        private final Activity act;
        /** 宿主容器 + 顶栏内边距：登录页要叠在同一棵树里，得从这里开 */
        private final FrameLayout root;
        private final int iTop;
        private final int iBottom;
        private final SubPage page;
        /** 「GitHub 账号」行右侧：未登录 / @login */
        private final TextView ghValue;
        /** 仓库信息右侧：包数量（搜索时是「匹配 N / M」） */
        private final TextView count;
        /** 仓库信息第二行：来源 / 取清单失败的原因 */
        private final TextView source;
        private final TextView result;
        private final LinearLayout listCard;

        private boolean loading;

        /** 最近一次取到的清单：搜索在本地过滤它，不再回源（清单就几十条） */
        private RulesRemote.Index last;

        /** 当前搜索词：列表要能因为别的原因重画（收录 / 刷新），不能把搜索框的状态丢掉 */
        private String query = "";

        /** 刚提交、还在等仓库收录的那个包（id / 名字）；收录后清空 */
        private String waitingId = "";
        private String waitingName = "";

        Page(Activity act, FrameLayout root, int iTop, int iBottom, SubPage page) {
            this.act = act;
            this.root = root;
            this.iTop = iTop;
            this.iBottom = iBottom;
            this.page = page;
            this.ghValue = UiKit.text(act, "", 12.5f, UiKit.INK3, false);
            // 数量做成小 chip：纯文字贴右边缘会显得像漏排的一个词
            this.count = UiKit.text(act, "", 11.5f, UiKit.INK3, true);
            this.count.setBackground(UiKit.tonal(act, 20.0f,
                    UiKit.mix(UiKit.CARD, UiKit.INK, 0.06f)));
            this.count.setPadding(UiKit.dp(act, 9.0f), UiKit.dp(act, 4.0f),
                    UiKit.dp(act, 9.0f), UiKit.dp(act, 4.0f));
            this.source = UiKit.text(act, "", 11.5f, UiKit.INK3, false);
            this.result = UiKit.text(act, "还没有操作。", 13.0f, UiKit.INK2, false);
            this.listCard = UiKit.column(act);
        }

        void build() {
            int side = UiKit.dp(act, 16.0f);
            ScrollView scroll = new ScrollView(act);
            scroll.setFillViewport(true);
            LinearLayout box = UiKit.column(act);
            box.setPadding(side, UiKit.dp(act, 8.0f), side, UiKit.dp(act, 18.0f));
            scroll.addView(box, new FrameLayout.LayoutParams(-1, -2));
            page.body().addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1.0f));

            result.setTextIsSelectable(true);

            // 登录可能在别处完成（登录页被系统收走、回前台补的一次轮询）：token 一落盘
            // 就把这一行刷新掉，不用退出去再进来才看到「已登录」
            GitHubAuth.setListener(new Runnable() {
                @Override
                public void run() {
                    refreshGh();
                }
            });
            page.onClose(new Runnable() {
                @Override
                public void run() {
                    GitHubAuth.setListener(null);
                }
            });

            // 登录可能在别处完成（登录页被系统收走、回前台补的一次轮询）：token 一落盘
            // 就把这一行刷新掉，不用退出去再进来才看到「已登录」
            GitHubAuth.setListener(new Runnable() {
                @Override
                public void run() {
                    refreshGh();
                }
            });
            page.onClose(new Runnable() {
                @Override
                public void run() {
                    GitHubAuth.setListener(null);
                }
            });

            // ---- 仓库信息：标题 + 数量一行，来源第二行 ----
            // 不做成卡片：这里只是标签和数字，包一层卡片会白占 40dp，还会把真正的
            // 主体（列表）往下挤。
            LinearLayout head = UiKit.row(act);
            head.setGravity(android.view.Gravity.CENTER_VERTICAL);
            head.setPadding(UiKit.dp(act, 6.0f), 0, UiKit.dp(act, 6.0f), 0);
            head.addView(label("仓库里的包"), new LinearLayout.LayoutParams(0, -2, 1.0f));
            head.addView(count, new LinearLayout.LayoutParams(-2, -2));
            box.addView(head, top(8.0f));

            LinearLayout.LayoutParams sourceLp = new LinearLayout.LayoutParams(-1, -2);
            sourceLp.topMargin = UiKit.dp(act, 2.0f);
            sourceLp.leftMargin = UiKit.dp(act, 6.0f);
            sourceLp.rightMargin = UiKit.dp(act, 6.0f);
            box.addView(source, sourceLp);

            // ---- 主体：搜索行 + 分隔线 + 包列表，一张卡 ----
            // 搜索和列表放同一张卡，是因为它只过滤这一个列表。分成两张卡会多出一道
            // 卡片缝，也会让人以为搜索还能搜「本机规则」。
            LinearLayout listOuter = UiKit.column(act);
            listOuter.setBackground(UiKit.card(act, 20.0f));
            LinearLayout.LayoutParams outerLp = new LinearLayout.LayoutParams(-1, -2);
            outerLp.topMargin = UiKit.dp(act, 10.0f);
            box.addView(listOuter, outerLp);

            LinearLayout searchBox = UiKit.row(act);
            searchBox.setGravity(android.view.Gravity.CENTER_VERTICAL);
            searchBox.setMinimumHeight(UiKit.dp(act, 48.0f));
            searchBox.setPadding(UiKit.dp(act, 15.0f), 0, UiKit.dp(act, 15.0f), 0);
            Glyph searchIcon = new Glyph(act, Glyph.SEARCH, UiKit.INK3);
            LinearLayout.LayoutParams searchIconLp = new LinearLayout.LayoutParams(
                    UiKit.dp(act, 17.0f), UiKit.dp(act, 17.0f));
            searchIconLp.rightMargin = UiKit.dp(act, 10.0f);
            searchBox.addView(searchIcon, searchIconLp);
            final EditText search = new EditText(act);
            search.setHint("搜索包名、应用或说明");
            search.setHintTextColor(UiKit.INK3);
            search.setTextColor(UiKit.INK);
            search.setTextSize(14.0f);
            search.setSingleLine(true);
            search.setBackground(null);
            search.setPadding(0, UiKit.dp(act, 12.0f), 0, UiKit.dp(act, 12.0f));
            searchBox.addView(search, new LinearLayout.LayoutParams(0, -2, 1.0f));
            listOuter.addView(searchBox, new LinearLayout.LayoutParams(-1, -2));
            // 这条线要全宽：内缩会留一个缺口，视觉上变成「搜索框一张卡 + 列表一张卡」
            listOuter.addView(UiKit.divider(act, 0.0f),
                    new LinearLayout.LayoutParams(-1, Math.max(1, UiKit.dp(act, 0.7f))));
            listOuter.addView(listCard, new LinearLayout.LayoutParams(-1, -2));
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

            // ---- 分享本机规则（第二重点）----
            box.addView(sectionLabel("分享本机规则"));
            LinearLayout upCard = UiKit.column(act);
            upCard.setBackground(UiKit.card(act, 20.0f));
            upCard.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 12.0f),
                    UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f));
            upCard.addView(UiKit.text(act,
                    "把本机规则打成包，提交到仓库 rules/ 下。整应用规则、按域名过滤的规则不进包；"
                            + "放行规则会一起打包，拉包的人安装前会先看到放行条数并确认。",
                    12.5f, UiKit.INK3, false), new LinearLayout.LayoutParams(-1, -2));
            // 提交只在应用内做：不跳浏览器、不碰剪贴板。代价是必须先登录一次，
            // 所以原因写在按钮上方 —— 点下去被拦到登录页时，人得知道这是在干什么。
            upCard.addView(UiKit.text(act,
                    "提交在应用内完成（不跳浏览器）。第一次要先在「GitHub 账号」里填 Client ID 登录一次，"
                            + "之后每次点这里都直接提交并自动等收录。",
                    11.5f, UiKit.alpha(UiKit.INK3, 0.9f), false), top(6.0f));

            // 账号这一行既是状态也是入口：没登录时点「打包并提交」会被送到这里，
            // 因为提交只在应用内做，而应用内提交必须有一个 token。
            LinearLayout accRow = UiKit.row(act);
            accRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            accRow.setMinimumHeight(UiKit.dp(act, 40.0f));
            accRow.setClickable(true);
            accRow.setBackground(UiKit.ripple(UiKit.tonal(act, 12.0f, 0),
                    UiKit.alpha(UiKit.INK, 0.06f)));
            accRow.addView(UiKit.text(act, "GitHub 账号", 13.5f, UiKit.INK, false),
                    new LinearLayout.LayoutParams(0, -2, 1.0f));
            accRow.addView(ghValue, new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams accChevLp = new LinearLayout.LayoutParams(
                    UiKit.dp(act, 14.0f), UiKit.dp(act, 14.0f));
            accChevLp.leftMargin = UiKit.dp(act, 6.0f);
            accRow.addView(new Glyph(act, Glyph.CHEVRON, UiKit.alpha(UiKit.INK3, 0.9f)), accChevLp);
            LinearLayout.LayoutParams accLp = new LinearLayout.LayoutParams(-1, -2);
            accLp.topMargin = UiKit.dp(act, 8.0f);
            upCard.addView(accRow, accLp);
            accRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    GitHubLoginPage.open(act, root, iTop, iBottom, new Runnable() {
                        @Override
                        public void run() {
                            refreshGh();
                        }
                    });
                }
            });

            final TextView submit = UiKit.button(act, "打包并提交", true);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
            subLp.topMargin = UiKit.dp(act, 10.0f);
            upCard.addView(submit, subLp);
            submit.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // 没登录就不往下走：先挑规则、打完包再告诉你「得登录」是最差的一种顺序
                    if (GitHubAuth.token(act).length() == 0) {
                        needLogin();
                        return;
                    }
                    pickRules();
                }
            });
            box.addView(upCard, new LinearLayout.LayoutParams(-1, -2));

            // ---- 下载源（辅助区域，单独一张卡）----
            final TextView sourceValue = UiKit.text(act, sourceSummary(), 12.5f, UiKit.INK3, false);
            // 自定义源可能很长：一行、末尾省略，否则它会把整行撑高（真机上见过一次
            // 输入法把一长串塞进来，卡片被拉成一屏多高）。
            sourceValue.setSingleLine(true);
            sourceValue.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sourceValue.setMaxWidth(UiKit.dp(act, 120.0f));
            LinearLayout srcRight = UiKit.row(act);
            srcRight.setGravity(android.view.Gravity.CENTER_VERTICAL);
            srcRight.addView(sourceValue, new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams chevronLp = new LinearLayout.LayoutParams(
                    UiKit.dp(act, 15.0f), UiKit.dp(act, 15.0f));
            chevronLp.leftMargin = UiKit.dp(act, 6.0f);
            srcRight.addView(new Glyph(act, Glyph.CHEVRON, UiKit.alpha(UiKit.INK3, 0.9f)), chevronLp);

            box.addView(sectionLabel("下载源"));
            LinearLayout srcCard = UiKit.column(act);
            srcCard.setBackground(UiKit.card(act, 20.0f));
            LinearLayout srcRow = UiKit.settingRow(act, 0, true, "当前下载源",
                    "默认 GitHub → jsDelivr → Gitee 自动回退", srcRight);
            srcRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    askSource(sourceValue);
                }
            });
            srcCard.addView(srcRow, new LinearLayout.LayoutParams(-1, -2));
            box.addView(srcCard, new LinearLayout.LayoutParams(-1, -2));

            // ---- 操作结果（辅助区域）----
            box.addView(sectionLabel("操作结果"));
            LinearLayout resCard = UiKit.column(act);
            resCard.setBackground(UiKit.card(act, 20.0f));
            resCard.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 13.0f),
                    UiKit.dp(act, 16.0f), UiKit.dp(act, 13.0f));
            resCard.addView(result, new LinearLayout.LayoutParams(-1, -2));
            box.addView(resCard, new LinearLayout.LayoutParams(-1, -2));

            refreshGh();

            page.action("刷新", UiKit.ACCENT, true, new Runnable() {
                @Override
                public void run() {
                    refresh();
                }
            });

            refresh();
        }

        /** 分组标题：小字加粗，不带外边距（要跟右侧数字同一行时用） */
        TextView label(CharSequence s) {
            TextView t = UiKit.text(act, s, 12.5f, UiKit.INK2, true);
            t.setLetterSpacing(0.01f);
            return t;
        }

        /**
         * 分组标题 + 自己的上下间距。
         *
         * <p>不能像以前那样 {@code box.addView(section, new LP(-1,-2))} —— 传进去的
         * LayoutParams 会盖掉 View 原有的 margin，UiKit.section 的 24dp 上间距就白设了。
         * 这里把 margin 设在返回的 View 上，调用方直接 addView(view) 不加参数。
         */
        TextView sectionLabel(CharSequence s) {
            TextView t = label(s);
            t.setPadding(UiKit.dp(act, 6.0f), 0, 0, 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = UiKit.dp(act, 20.0f);
            lp.bottomMargin = UiKit.dp(act, 8.0f);
            t.setLayoutParams(lp);
            return t;
        }

        // ---------------- 清单 ----------------

        void refresh() {
            refresh(false);
        }

        /**
         * @param quiet 提交后的自动检查用：不把右上角改成「正在取清单」，
         *              否则人只是提交了一个包，界面却像被重新加载了一次
         */
        void refresh(final boolean quiet) {
            if (loading) {
                return;
            }
            loading = true;
            if (!quiet) {
                setState("…", "正在取清单");
            }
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
                                setState("—", "取不到：" + failure);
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

        /**
         * 清单到手后顺手看一眼「刚提交的那个包到了没」：到了就把结果区的话改掉，
         * 免得人已经看到列表更新、结果区还停在「已提交 Issue #7」上。
         */
        void render(RulesRemote.Index idx) {
            last = idx;
            // 本地投过的那几个包，数字不能被还没汇总的 stats.json 拉回去
            PackStats.applyLocal(act, idx);
            resolveSubmitted(idx);
            renderList(query);
        }

        /** 提交过、还在等收录的那个包（id 由包名转 slug 得来，与仓库文件名同口径） */
        void resolveSubmitted(RulesRemote.Index idx) {
            if (waitingId.length() == 0) {
                return;
            }
            RulesRemote.Entry e = idx.find(waitingId);
            if (e == null || e.count <= 0) {
                return;
            }
            String name = waitingName;
            waitingId = "";
            waitingName = "";
            result.setText("「" + name + "」已收录（" + e.count + " 条），列表里已经能看到了。");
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
            this.query = q;
            // 排序复制一份再排（顺序规则在 RulesRemote.RANKING，那里能单测）
            List<RulesRemote.Entry> packs = RulesRemote.ranked(last.packs);
            int total = packs.size();
            int hit = 0;
            for (int i = 0; i < total; i++) {
                final RulesRemote.Entry e = packs.get(i);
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
                // 行内主操作要给足点击面积：默认 pill 只有 30dp 高、10dp 内边距，
                // 列表里连点两下容易打到旁边的文字上。
                btn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f);
                btn.setPadding(UiKit.dp(act, 14.0f), UiKit.dp(act, 7.0f),
                        UiKit.dp(act, 14.0f), UiKit.dp(act, 7.0f));
                btn.setMinHeight(UiKit.dp(act, 34.0f));
                listCard.addView(packRow(e, btn), new LinearLayout.LayoutParams(-1, -2));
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
                setState("0 个包", "来源 " + last.source);
                showHint("仓库里还没有包。把本机规则打包提交一个，这里就会出现。");
                return;
            }
            setState(searching ? "匹配 " + hit + " / " + total : total + " 个包",
                    "来源 " + last.source + (total > 1 ? " · 赞多的在前" : ""));
            if (hit == 0) {
                showHint("没有匹配的包。可以搜应用名（抖音）、包名（com.ss.*）或说明。");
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

        /** 仓库信息两段：右侧数量 + 第二行来源。取清单失败时第二行换成原因。 */
        void setState(CharSequence countText, CharSequence sourceText) {
            count.setText(countText);
            source.setText(sourceText);
        }

        /**
         * 一个包一行：名称 / 条数·版本·日期·作用于哪个应用 / 可选的说明 / 右侧按钮。
         *
         * <p>说明只给一行并截断：清单里的 desc 偶尔几十个字，全展开会把每行拉到三四行高，
         * 十几个包就看不见几个了。搜索仍按完整 desc 匹配，信息没丢。
         */
        LinearLayout packRow(RulesRemote.Entry e, TextView btn) {
            LinearLayout row = UiKit.row(act);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(UiKit.dp(act, 62.0f));
            row.setPadding(UiKit.dp(act, 15.0f), UiKit.dp(act, 11.0f),
                    UiKit.dp(act, 13.0f), UiKit.dp(act, 11.0f));

            LinearLayout col = UiKit.column(act);
            TextView name = UiKit.text(act,
                    e.name.length() == 0 ? e.id : e.name, 14.5f, UiKit.INK, true);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(name, new LinearLayout.LayoutParams(-1, -2));

            // 条数、日期、作用于哪个应用挤在一行：这三样是「要不要拉」的判断依据。
            TextView meta = UiKit.text(act, metaLine(e) + " · " + appsLine(e),
                    11.5f, UiKit.INK3, false);
            meta.setSingleLine(true);
            meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-1, -2);
            metaLp.topMargin = UiKit.dp(act, 3.0f);
            col.addView(meta, metaLp);

            if (e.desc != null && e.desc.length() > 0) {
                TextView desc = UiKit.text(act, e.desc, 11.5f,
                        UiKit.alpha(UiKit.INK3, 0.9f), false);
                desc.setSingleLine(true);
                desc.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
                descLp.topMargin = UiKit.dp(act, 2.0f);
                col.addView(desc, descLp);
            }

            if (e.issue > 0) {
                // 赞 / 我装了：数字来自 stats.json，投票＝给这个包的统计卡加一条 reaction。
                // 没有统计卡（issue=0）就不显示 —— 点了也没处记，不如不给按钮。
                LinearLayout votes = UiKit.row(act);
                votes.setGravity(android.view.Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams voteLp = new LinearLayout.LayoutParams(-1, -2);
                voteLp.topMargin = UiKit.dp(act, 6.0f);
                votes.addView(voteChip(e, false), new LinearLayout.LayoutParams(-2, -2));
                LinearLayout.LayoutParams instLp = new LinearLayout.LayoutParams(-2, -2);
                instLp.leftMargin = UiKit.dp(act, 8.0f);
                votes.addView(voteChip(e, true), instLp);
                col.addView(votes, voteLp);
            }

            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1.0f));
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-2, -2);
            btnLp.leftMargin = UiKit.dp(act, 10.0f);
            row.addView(btn, btnLp);
            return row;
        }

        // ---------------- 赞 / 我装了 ----------------

        /**
         * 一个小胶囊：没投过是灰底「赞 / 我装了」，投过是亮底「已赞 12 / 已装 34」。
         *
         * <p>两个都要用户主动点：reaction 是公开的，谁都能看到「某某账号装了这个包」，
         * 安装成功后自动上报等于替用户公开使用记录。
         */
        TextView voteChip(final RulesRemote.Entry e, final boolean install) {
            boolean on = install ? PackStats.installed(act, e.id) : PackStats.liked(act, e.id);
            TextView chip = UiKit.pill(act, voteText(e, install, on),
                    UiKit.LINE_SOFT, UiKit.INK3);
            chip.setPadding(UiKit.dp(act, 11.0f), UiKit.dp(act, 5.0f),
                    UiKit.dp(act, 11.0f), UiKit.dp(act, 5.0f));
            styleChip(chip, on, install);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    doVote(e, install, (TextView) v);
                }
            });
            return chip;
        }

        void styleChip(TextView chip, boolean on, boolean install) {
            int bg = on ? (install ? UiKit.OK_SOFT : UiKit.ACCENT_SOFT) : UiKit.LINE_SOFT;
            int fg = on ? (install ? UiKit.OK : UiKit.ACCENT_INK) : UiKit.INK3;
            chip.setTextColor(fg);
            chip.setBackground(UiKit.tonal(act, 20.0f, bg));
        }

        String voteText(RulesRemote.Entry e, boolean install, boolean on) {
            int n = install ? e.installs : e.likes;
            if (install) {
                return on ? "已装 " + n : n + " 人装了";
            }
            return on ? "已赞 " + n : n + " 赞";
        }

        /**
         * 投一票（再点一次是撤销）。
         *
         * <p>没登录直接送去登录页，不在这里半途失败 —— 与提交那条路保持一致。
         * 投完立刻回读卡上的真实条数，所以不用等下一次汇总（最长 3 小时）才看见数字变。
         */
        void doVote(final RulesRemote.Entry e, final boolean install, final TextView chip) {
            if (GitHubAuth.token(act).length() == 0) {
                needLogin();
                return;
            }
            chip.setEnabled(false);
            result.setText(install ? "正在记「我装了」…" : "正在记「赞」…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    try {
                        PackStats.vote(act, e, install);
                        boolean on = install ? PackStats.installed(act, e.id)
                                : PackStats.liked(act, e.id);
                        text = on
                                ? (install ? "已记上「我装了」。同一个账号只算一次。"
                                        : "已记上「赞」。同一个账号只算一次。")
                                : "已撤销。";
                    } catch (Throwable th) {
                        text = "没记上：" + msg(th);
                    }
                    final String out = text;
                    act.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            chip.setEnabled(true);
                            boolean on = install ? PackStats.installed(act, e.id)
                                    : PackStats.liked(act, e.id);
                            chip.setText(voteText(e, install, on));
                            styleChip(chip, on, install);
                            result.setText(out);
                        }
                    });
                }
            }, "rules-vote").start();
        }

        /** 「12 条 · 第 2 版 · 12/08」——不含 desc，desc 单独一行 */
        String metaLine(RulesRemote.Entry e) {            StringBuilder sb = new StringBuilder();
            sb.append(e.count).append(" 条");
            if (e.allowCount > 0) {
                sb.append(" · 含 ").append(e.allowCount).append(" 条放行");
            }
            if (e.version > 1) {
                sb.append(" · 第 ").append(e.version).append(" 版");
            }
            if (e.updatedAt != null && e.updatedAt.length() >= 10) {
                sb.append(" · ").append(e.updatedAt.substring(5, 10).replace('-', '/'));
            }
            return sb.toString();
        }

        /** 「作用于 抖音、酷狗 等 6 个应用」；旧清单没 apps 就明说未标注。 */
        String appsLine(RulesRemote.Entry e) {
            if (e.apps.isEmpty()) {
                return "应用未标注";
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
            tv.setPadding(UiKit.dp(act, 15.0f), UiKit.dp(act, 16.0f),
                    UiKit.dp(act, 15.0f), UiKit.dp(act, 16.0f));
            listCard.addView(tv, new LinearLayout.LayoutParams(-1, -2));
        }

        // ---------------- 拉取 / 卸载 ----------------

        /**
         * 拉包并安装。
         *
         * <p>2.2.6 起放行规则也能进包，所以这里多了一道确认：包里只要有一条
         * {@code allow=true}，就先停下来把条数说清楚再装。放行规则的后果是
         * 「这些跳转不再询问」，它比拦错更隐蔽 —— 拦错会立刻被发现，放错要等出事才知道。
         * 不含放行的包保持原来的一步到位，不额外打扰。
         */
        void doInstall(final RulesRemote.Entry e, final TextView btn) {
            result.setText("正在下载「" + e.name + "」…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    PackSpec.Parsed parsed;
                    try {
                        parsed = RulesRemote.download(act, e);
                    } catch (Throwable th) {
                        finish("拉取失败：" + msg(th), btn);
                        return;
                    }
                    if (parsed.accepted.isEmpty()) {
                        finish("这个包里没有可用条目（全部被拒）。", btn);
                        return;
                    }
                    final PackSpec.Parsed p = parsed;
                    final int allow = p.allowCount();
                    if (allow <= 0) {
                        installNow(e, p, btn);
                        return;
                    }
                    act.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            result.setText("「" + e.name + "」含 " + allow + " 条放行规则，等确认。");
                            new AlertDialog.Builder(act)
                                    .setTitle("这个包会放行 " + allow + " 个跳转")
                                    .setMessage("放行 = 命中这些页面时不再询问，直接打开。\n\n"
                                            + "包里 " + p.accepted.size() + " 条规则中有 " + allow
                                            + " 条是放行。只装信得过的来源；装完可以在"
                                            + "「功能 → 规则」里按组停用，或整包卸载。")
                                    .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface d, int which) {
                                            btn.setText("拉取");
                                            btn.setEnabled(true);
                                            result.setText("已取消，什么都没装。");
                                        }
                                    })
                                    .setPositiveButton("仍然安装", new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface d, int which) {
                                            btn.setText("安装中");
                                            installNow(e, p, btn);
                                        }
                                    })
                                    .show();
                        }
                    });
                }
            }, "rules-install").start();
        }

        /** 真正落盘的一段；确认框点「仍然安装」后也走这里，所以自己起线程。 */
        void installNow(final RulesRemote.Entry e, final PackSpec.Parsed parsed, final TextView btn) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    try {
                        PackInstaller.Result r = PackInstaller.install(new PackIoAndroid(act),
                                parsed, e.id, e.name.length() == 0 ? e.id : e.name,
                                e.version <= 0 ? 1 : e.version, PackInstaller.nowStamp());
                        text = "「" + e.name + "」" + describe(r, false)
                                + "\n接受 " + parsed.accepted.size() + " 条"
                                + (parsed.allowCount() > 0
                                ? "（其中放行 " + parsed.allowCount() + " 条）" : "")
                                + (parsed.rejected.isEmpty()
                                ? "" : "，拒绝 " + parsed.rejected.size() + " 条");
                    } catch (Throwable th) {
                        text = "安装失败：" + msg(th);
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
        void pickRules() {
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
                    .setTitle("要分享哪些应用的规则")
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
                            askName(pool);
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

        void askName(final List<Rules.Rule> pool) {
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
                            doSubmit(name, pool);
                        }
                    })
                    .show();
        }

        /**
         * 唯一的提交通道：调 GitHub API 建一条带 rules-pack 标签的 Issue，
         * 仓库里的 Action 校验后自动写进 main。
         *
         * <p>「复制到剪贴板 + 打开网页表单」那条兜底已经去掉了：它要求浏览器已登录、
         * 要人自己粘、还得自己判断成没成功，三步里任何一步都可能断。既然结果都落在
         * 同一个 Issue 上，不如把「登录一次」作为前提固定下来 —— 没登录就在入口拦住，
         * 直接把人送到登录页，而不是给一条看起来能用、实际半截的路。
         */
        void doSubmit(final String name, final List<Rules.Rule> pool) {
            result.setText("正在打包并提交…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    boolean ok = false;
                    try {
                        RulesRemote.Built built = RulesRemote.buildPack(name, author(),
                                RulesRemote.today(), pool);
                        if (built.accepted.isEmpty() || built.json.length() == 0) {
                            StringBuilder sb = new StringBuilder("没有可提交的规则。");
                            appendSkipped(sb, built, 6);
                            text = sb.toString();
                        } else {
                                StringBuilder sb = new StringBuilder();
                                int n = built.accepted.size();
                                int allowN = 0;
                                for (int i = 0; i < built.accepted.size(); i++) {
                                    if (built.accepted.get(i).allow) {
                                        allowN++;
                                    }
                                }
                                String apps = appsText(built.apps);
                            String body = GitHubAuth.issueBody(built.json, apps, n);

                            if (body.length() > GitHubAuth.MAX_BODY) {
                                sb.append("这个包太大了：正文 ").append(body.length())
                                        .append(" 字符，超过 Issue 上限 ").append(GitHubAuth.MAX_BODY)
                                        .append("。\n\n少勾几条再提交一次。");
                            } else {
                                try {
                                    // 不传标签：GitHub 只允许有 push 权限的人打标签，普通用户的
                                    // labels 会被静默丢弃。正文里的标记才是入口判据，标签由
                                    // Action 收录成功后自己补上（见 rules-pack.yml）。
                                    GitHubAuth.Issue issue = GitHubAuth.createIssue(GitHubAuth.token(act),
                                            RulesRemote.repoSlug(), "规则包：" + name, body, null);
                                    ok = true;
                                    sb.append("已提交 Issue #").append(issue.number).append("。\n\n")
                                            .append("仓库校验后自动入库，这里会自动刷新（十几秒到一分钟），")
                                            .append("不用手动点。\n\n")
                                            .append("这个包作用于：").append(apps)
                                            .append(allowN > 0
                                            ? "\n其中 " + allowN + " 条是放行规则（拉包的人会先看到提示再确认）。"
                                            : "");
                                } catch (Throwable th) {
                                    String m = msg(th);
                                    if (m.contains("登录已失效")) {
                                        GitHubAuth.clear(act);
                                        m = m + "，重新登录后再点一次";
                                    }
                                    sb.append("没交上去：").append(m).append("\n\n")
                                            .append("包还在，把上面的问题解决后再点一次「打包并提交」。\n\n")
                                            .append("这个包作用于：").append(apps);
                                }
                            }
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
                    final boolean submitted = ok;
                    final String pid = RulesRemote.slug(name);
                    final String pname = name;
                    act.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            result.setText(show);
                            refreshGh();
                            if (submitted) {
                                // 提交成功后盯着清单：三次查询覆盖「Action 排队 -> 写完清单」
                                // 这段最常见的窗口，人不用为了看结果反复点刷新。
                                waitingId = pid;
                                waitingName = pname;
                                scheduleCheck(15000L);
                                scheduleCheck(45000L);
                                scheduleCheck(90000L);
                            }
                        }
                    });
                }
            }, "rules-submit").start();
        }

        /** 收录检查：到点时清单里还没有这个包，就再拉一次（静默，不动右上角） */
        void scheduleCheck(long delay) {
            page.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (waitingId.length() == 0 || page.getParent() == null || loading) {
                        return;
                    }
                    refresh(true);
                }
            }, delay);
        }

        /** 没登录时的入口：不提交，直接把人送到登录页（Client ID 填完才走得下去） */
        void needLogin() {
            result.setText("提交在应用内完成，要先登录一次 GitHub。"
                    + "下面的页面里填 OAuth App 的 Client ID，按提示在浏览器输一次码；"
                    + "授权完回来再点「打包并提交」就不用再出去了。");
            GitHubLoginPage.open(act, root, iTop, iBottom, new Runnable() {
                @Override
                public void run() {
                    refreshGh();
                }
            });
        }

        /** 账号行之状态：登录了显示 @login（没有用户名就只说「已登录」） */
        void refreshGh() {
            boolean on = GitHubAuth.token(act).length() > 0;
            String login = GitHubAuth.login(act);
            if (!on) {
                ghValue.setText("未登录");
                ghValue.setTextColor(UiKit.INK3);
            } else {
                ghValue.setText(login.length() == 0 ? "已登录" : "@" + login);
                ghValue.setTextColor(UiKit.ACCENT_INK);
            }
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

        SharedPreferences sp() {
            return act.getSharedPreferences(SP, 0);
        }

        String author() {
            return sp().getString(K_AUTHOR, "");
        }

        /** 包作用于哪些应用：能查到应用名就用名字，查不到退回包名，一行放不下就省略 */
        String appsText(java.util.List<String> apps) {
            if (apps == null || apps.isEmpty()) {
                return "未标注";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < apps.size(); i++) {
                String pkg = apps.get(i);
                String label = appLabel(pkg);
                if (sb.length() > 0) {
                    sb.append("、");
                }
                sb.append(label == null ? pkg : label);
            }
            return sb.toString();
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
